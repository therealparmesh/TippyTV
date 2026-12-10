package com.parmesh.livetv;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public class LineupCacheTest {
    @Test
    public void staleDeleteCannotRemoveFileAfterNewOwnerClaimsSlot() throws Exception {
        var slot = new LineupCache.FileSlot();
        long firstOwner = slot.claim();
        long deleteToken = slot.claim();
        assertFalse(slot.isCurrent(firstOwner));

        CountDownLatch newOwnerClaimed = new CountDownLatch(1);
        CountDownLatch deleteFinished = new CountDownLatch(1);
        AtomicBoolean filePresent = new AtomicBoolean(false);
        AtomicBoolean staleDeleteRan = new AtomicBoolean(false);

        Thread staleCleanup =
                new Thread(
                        () -> {
                            try {
                                assertTrue(newOwnerClaimed.await(5, TimeUnit.SECONDS));
                                boolean ran =
                                        slot.runIfCurrent(
                                                deleteToken,
                                                () -> {
                                                    staleDeleteRan.set(true);
                                                    filePresent.set(false);
                                                });
                                assertFalse(ran);
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                            } finally {
                                deleteFinished.countDown();
                            }
                        });
        staleCleanup.start();

        // A recreated activity signs back into the same profile before staleCleanup acquires slot.
        long secondOwner = slot.claim();
        assertTrue(slot.runIfCurrent(secondOwner, () -> filePresent.set(true)));
        newOwnerClaimed.countDown();

        assertTrue(deleteFinished.await(5, TimeUnit.SECONDS));
        assertFalse(staleDeleteRan.get());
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
