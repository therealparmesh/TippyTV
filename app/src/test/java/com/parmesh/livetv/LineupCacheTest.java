package com.parmesh.livetv;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public class LineupCacheTest {
    @Test
    public void staleDeleteCannotRemoveFileAfterNewOwnerClaimsSlot() {
        var slot = new LineupCache.FileSlot();
        long oldOwner = slot.claim();
        long current = slot.claim();
        AtomicBoolean filePresent = new AtomicBoolean(true);
        assertFalse(slot.runIfCurrent(oldOwner, () -> filePresent.set(false)));
        assertTrue(slot.isCurrent(current));
        assertTrue(filePresent.get());
    }

    @Test
    public void removeDeletesWhenStillCurrentAndWaitsForInFlightWrite() throws Exception {
        var slot = new LineupCache.FileSlot();
        long writerToken = slot.claim();

        CountDownLatch writerInsideLock = new CountDownLatch(1);
        CountDownLatch releaseWriter = new CountDownLatch(1);
        CountDownLatch cleanupFinished = new CountDownLatch(1);
        AtomicBoolean filePresent = new AtomicBoolean(false);
        AtomicBoolean deleted = new AtomicBoolean(false);

        Thread writer =
                new Thread(
                        () -> {
                            synchronized (slot) {
                                writerInsideLock.countDown();
                                try {
                                    assertTrue(releaseWriter.await(5, TimeUnit.SECONDS));
                                } catch (InterruptedException e) {
                                    Thread.currentThread().interrupt();
                                }
                                // Writer checks ownership right before committing.
                                if (slot.isCurrent(writerToken)) filePresent.set(true);
                            }
                        });
        writer.start();
        assertTrue(writerInsideLock.await(5, TimeUnit.SECONDS));

        // Caller removes the profile while writer still holds the I/O monitor.
        long removalToken = slot.claim();
        assertFalse(slot.isCurrent(writerToken));
        Thread cleanup =
                new Thread(
                        () -> {
                            try {
                                assertTrue(
                                        slot.runIfCurrent(
                                                removalToken,
                                                () -> {
                                                    filePresent.set(false);
                                                    deleted.set(true);
                                                }));
                            } finally {
                                cleanupFinished.countDown();
                            }
                        });
        cleanup.start();

        // Release writer; it observes staleness, skips commit, and cleanup runs next.
        releaseWriter.countDown();
        writer.join(5_000);
        assertTrue(cleanupFinished.await(5, TimeUnit.SECONDS));
        assertTrue(deleted.get());
        assertFalse(filePresent.get());
    }
}
