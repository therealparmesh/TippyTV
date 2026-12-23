package com.parmesh.livetv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;

public class LineupCacheTest {
    private static final TvSource SOURCE =
            new TvSource() {
                @Override
                public Page channels(int start) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public void favorite(Channels.Channel channel, boolean value) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public boolean hasGuide(long time, int hours) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public Map<String, List<Channels.Program>> programs(
                        List<String> ids, long time, int hours) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public Jellyfin.Stream open(
                        Channels.Channel channel,
                        boolean fallback,
                        boolean inset,
                        boolean recovering) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public void close(Jellyfin.Stream stream) {}
            };

    private static SecretKey testKey() throws Exception {
        KeyGenerator generator = KeyGenerator.getInstance("AES");
        generator.init(256);
        return generator.generateKey();
    }

    private static void deleteTree(Path dir) throws IOException {
        if (!Files.exists(dir)) return;
        try (var stream = Files.walk(dir)) {
            stream.sorted(Comparator.reverseOrder())
                    .forEach(path -> {
                        try {
                            Files.deleteIfExists(path);
                        } catch (IOException ignored) {
                        }
                    });
        }
    }

    private static final class TempStore implements LineupCache.Store {
        final Path base;
        final Path temp;
        final AtomicBoolean insideWrite = new AtomicBoolean();
        final AtomicInteger finishWriteCalls = new AtomicInteger();
        final AtomicInteger failWriteCalls = new AtomicInteger();
        final AtomicInteger deleteCalls = new AtomicInteger();
        volatile Runnable onStartWrite;
        volatile Runnable onDelete;

        TempStore(Path dir, String name) {
            base = dir.resolve(name);
            temp = dir.resolve(name + ".tmp");
        }

        @Override
        public boolean exists() {
            return Files.isRegularFile(base);
        }

        @Override
        public FileInputStream openRead() throws FileNotFoundException {
            return new FileInputStream(base.toFile());
        }

        @Override
        public FileOutputStream startWrite() throws IOException {
            insideWrite.set(true);
            Runnable hook = onStartWrite;
            if (hook != null) hook.run();
            return new FileOutputStream(temp.toFile());
        }

        @Override
        public void finishWrite(FileOutputStream stream) {
            try {
                stream.close();
                try {
                    Files.move(
                            temp,
                            base,
                            StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException fallback) {
                    Files.move(temp, base, StandardCopyOption.REPLACE_EXISTING);
                }
                finishWriteCalls.incrementAndGet();
            } catch (IOException e) {
                throw new RuntimeException(e);
            } finally {
                insideWrite.set(false);
            }
        }

        @Override
        public void failWrite(FileOutputStream stream) {
            try {
                stream.close();
            } catch (IOException ignored) {
            }
            try {
                Files.deleteIfExists(temp);
            } catch (IOException ignored) {
            } finally {
                failWriteCalls.incrementAndGet();
                insideWrite.set(false);
            }
        }

        @Override
        public void delete() {
            deleteCalls.incrementAndGet();
            Runnable hook = onDelete;
            if (hook != null) hook.run();
            try {
                Files.deleteIfExists(base);
                Files.deleteIfExists(temp);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }
    }

    @Test
    public void staleDeleteCannotRemoveFileAfterNewOwnerClaimsSlot() throws Exception {
        Path dir = Files.createTempDirectory("lineup-cache-test-");
        String name = "lineup-v1-" + UUID.randomUUID();
        try {
            SecretKey key = testKey();
            var ch1 = new Channels.Channel("1", "One", "1", false, false, List.of("News"));
            var ch2 = new Channels.Channel("2", "Two", "2", true, false, List.of("Sports"));

            TempStore store1 = new TempStore(dir, name);
            LineupCache owner1 = new LineupCache(store1, name, () -> key);
            owner1.write(List.of(ch1), SOURCE);
            assertTrue(Files.exists(store1.base));
            assertEquals(List.of(ch1), owner1.read(SOURCE));

            TempStore store2 = new TempStore(dir, name);
            LineupCache owner2 = new LineupCache(store2, name, () -> key);

            // Superseded owner's delayed close(true) and write() must leave owner2's file intact.
            owner1.close(true);
            LineupCache.awaitCleanup();
            assertEquals(0, store1.deleteCalls.get());
            assertTrue(Files.exists(store2.base));
            assertEquals(List.of(ch1), owner2.read(SOURCE));

            owner1.write(List.of(ch2), SOURCE);
            assertEquals(List.of(ch1), owner2.read(SOURCE));

            // Static remove() claims the latest slot and removes the file.
            LineupCache.remove(store2, name);
            LineupCache.awaitCleanup();
            assertEquals(1, store2.deleteCalls.get());
            assertFalse(Files.exists(store2.base));
        } finally {
            LineupCache.awaitCleanup();
            LineupCache.SLOTS.remove(name);
            deleteTree(dir);
        }
    }

    @Test
    public void removeDeletesWhenStillCurrentAndWaitsForInFlightWrite() throws Exception {
        Path dir = Files.createTempDirectory("lineup-cache-test-");
        String name = "lineup-v1-" + UUID.randomUUID();
        try {
            SecretKey key = testKey();
            var initial = List.of(new Channels.Channel("1", "One", "1", false, false, List.of()));
            var updated = List.of(new Channels.Channel("2", "Two", "2", false, false, List.of()));

            TempStore writerStore = new TempStore(dir, name);
            LineupCache owner = new LineupCache(writerStore, name, () -> key);
            owner.write(initial, SOURCE);
            assertTrue(Files.exists(writerStore.base));

            CountDownLatch writerInsideSlot = new CountDownLatch(1);
            CountDownLatch releaseWriter = new CountDownLatch(1);
            CountDownLatch deleteFinished = new CountDownLatch(1);
            AtomicBoolean writerActiveDuringDelete = new AtomicBoolean();
            AtomicReference<Throwable> failure = new AtomicReference<>();

            writerStore.onStartWrite =
                    () -> {
                        writerInsideSlot.countDown();
                        try {
                            if (!releaseWriter.await(5, TimeUnit.SECONDS))
                                throw new AssertionError("Timed out waiting to release writer");
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw new RuntimeException(e);
                        }
                    };

            TempStore removalStore = new TempStore(dir, name);
            removalStore.onDelete =
                    () -> {
                        writerActiveDuringDelete.set(writerStore.insideWrite.get());
                        deleteFinished.countDown();
                    };

            Thread writer =
                    new Thread(() -> {
                        try {
                            owner.write(updated, SOURCE);
                        } catch (Throwable t) {
                            failure.compareAndSet(null, t);
                        }
                    });
            writer.start();
            assertTrue(writerInsideSlot.await(5, TimeUnit.SECONDS));

            // Remove claims a newer epoch while writer holds the slot monitor.
            LineupCache.remove(removalStore, name);
            assertFalse(deleteFinished.await(150, TimeUnit.MILLISECONDS));
            assertTrue(Files.exists(writerStore.base));

            // Releasing writer lets it detect staleness, failWrite, and unblock cleanup.
            releaseWriter.countDown();
            writer.join(5_000);
            assertFalse(writer.isAlive());
            LineupCache.awaitCleanup();
            assertNull(failure.get());
            assertEquals(0, deleteFinished.getCount());
            assertFalse(writerActiveDuringDelete.get());
            assertEquals(1, writerStore.finishWriteCalls.get());
            assertEquals(1, writerStore.failWriteCalls.get());
            assertEquals(1, removalStore.deleteCalls.get());
            assertFalse(Files.exists(writerStore.base));
        } finally {
            LineupCache.awaitCleanup();
            LineupCache.SLOTS.remove(name);
            deleteTree(dir);
        }
    }

    @Test
    public void closeRemoveWaitsForInFlightWriteAndDeletesFile() throws Exception {
        Path dir = Files.createTempDirectory("lineup-cache-test-");
        String name = "lineup-v1-" + UUID.randomUUID();
        try {
            SecretKey key = testKey();
            var initial = List.of(new Channels.Channel("1", "One", "1", false, false, List.of()));
            var updated = List.of(new Channels.Channel("2", "Two", "2", false, false, List.of()));

            TempStore store = new TempStore(dir, name);
            LineupCache owner = new LineupCache(store, name, () -> key);
            owner.write(initial, SOURCE);
            assertTrue(Files.exists(store.base));

            CountDownLatch writerInsideSlot = new CountDownLatch(1);
            CountDownLatch releaseWriter = new CountDownLatch(1);
            CountDownLatch deleteFinished = new CountDownLatch(1);
            AtomicBoolean writerActiveDuringDelete = new AtomicBoolean();
            AtomicReference<Throwable> failure = new AtomicReference<>();

            store.onStartWrite =
                    () -> {
                        writerInsideSlot.countDown();
                        try {
                            if (!releaseWriter.await(5, TimeUnit.SECONDS))
                                throw new AssertionError("Timed out waiting to release writer");
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw new RuntimeException(e);
                        }
                    };
            store.onDelete =
                    () -> {
                        writerActiveDuringDelete.set(store.insideWrite.get());
                        deleteFinished.countDown();
                    };

            Thread writer =
                    new Thread(() -> {
                        try {
                            owner.write(updated, SOURCE);
                        } catch (Throwable t) {
                            failure.compareAndSet(null, t);
                        }
                    });
            writer.start();
            assertTrue(writerInsideSlot.await(5, TimeUnit.SECONDS));

            owner.close(true);
            assertFalse(deleteFinished.await(150, TimeUnit.MILLISECONDS));
            assertTrue(Files.exists(store.base));

            releaseWriter.countDown();
            writer.join(5_000);
            assertFalse(writer.isAlive());
            LineupCache.awaitCleanup();
            assertNull(failure.get());
            assertEquals(0, deleteFinished.getCount());
            assertFalse(writerActiveDuringDelete.get());
            assertEquals(1, store.deleteCalls.get());
            assertFalse(Files.exists(store.base));
        } finally {
            LineupCache.awaitCleanup();
            LineupCache.SLOTS.remove(name);
            deleteTree(dir);
        }
    }
}
