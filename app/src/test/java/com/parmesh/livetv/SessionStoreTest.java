package com.parmesh.livetv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.content.SharedPreferences;

import org.junit.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

public class SessionStoreTest {
    private static Jellyfin.Session account(String user) {
        return new Jellyfin.Session("https://tv.test", "token", user, "device");
    }

    @Test
    public void restoreRejectsUnusableSignInsAndIncompleteXtreamProfiles() {
        SessionStore.validateBackupProfile(account("user"));
        var broken = new Jellyfin.Session("https://tv.test", "bad\ntoken", "user", "device");
        assertThrows(
                IllegalArgumentException.class, () -> SessionStore.validateBackupProfile(broken));
        var playlist =
                new Jellyfin.Session(
                        "",
                        "",
                        "f117f990-0578-4e12-a7dd-66da96c9ff5c",
                        "",
                        "Home",
                        "https://tv.test/channels.m3u",
                        "",
                        true);
        assertThrows(
                IllegalArgumentException.class, () -> SessionStore.validateBackupProfile(playlist));
    }

    @Test
    public void staleSaveCannotOverrideNewerProfileAcrossActivityInstances() throws Exception {
        MemoryPrefs prefs = new MemoryPrefs();
        SessionStore oldActivityStore = new SessionStore(prefs);
        SessionStore newActivityStore = new SessionStore(prefs);
        var first = account("a");
        var second = account("b");
        String secondId = SessionStore.profileId(second);

        CountDownLatch newerHoldsLock = new CountDownLatch(1);
        CountDownLatch releaseNewer = new CountDownLatch(1);
        CountDownLatch staleChecked = new CountDownLatch(1);
        AtomicBoolean newerSaved = new AtomicBoolean();
        AtomicBoolean staleSaved = new AtomicBoolean(true);
        AtomicReference<Throwable> failure = new AtomicReference<>();

        Thread newer =
                new Thread(() -> {
                    try {
                        newerSaved.set(
                                newActivityStore.saveBlob(
                                        second,
                                        "iv:b",
                                        () -> {
                                            newerHoldsLock.countDown();
                                            try {
                                                assertTrue(releaseNewer.await(5, TimeUnit.SECONDS));
                                            } catch (InterruptedException e) {
                                                Thread.currentThread().interrupt();
                                                throw new RuntimeException(e);
                                            }
                                            return true;
                                        }));
                    } catch (Throwable t) {
                        failure.compareAndSet(null, t);
                    }
                });
        Thread stale =
                new Thread(() -> {
                    try {
                        staleSaved.set(
                                oldActivityStore.saveBlob(
                                        first,
                                        "iv:a",
                                        () -> {
                                            staleChecked.countDown();
                                            return !secondId.equals(newActivityStore.activeId());
                                        }));
                    } catch (Throwable t) {
                        failure.compareAndSet(null, t);
                    }
                });

        newer.start();
        assertTrue(newerHoldsLock.await(5, TimeUnit.SECONDS));
        stale.start();

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (stale.getState() != Thread.State.BLOCKED && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
        assertEquals(Thread.State.BLOCKED, stale.getState());
        assertEquals(1, staleChecked.getCount());

        releaseNewer.countDown();
        newer.join(5_000);
        stale.join(5_000);
        assertFalse(newer.isAlive());
        assertFalse(stale.isAlive());
        assertNull(failure.get());
        assertEquals(0, staleChecked.getCount());
        assertTrue(newerSaved.get());
        assertFalse(staleSaved.get());
        assertEquals(secondId, newActivityStore.activeId());
        assertEquals("iv:b", prefs.getString("profile." + secondId, null));
        assertNull(prefs.getString("profile." + SessionStore.profileId(first), null));
    }

    @Test
    public void activateAndRemoveAcrossInstancesNeverLeaveDanglingActiveProfile() throws Exception {
        MemoryPrefs prefs = new MemoryPrefs();
        SessionStore storeA = new SessionStore(prefs);
        SessionStore storeB = new SessionStore(prefs);
        var original = account("original");
        assertTrue(storeA.saveBlob(original, "iv:1", () -> true));

        for (int round = 0; round < 50; round++) {
            var session = account("race-" + round);
            String target = SessionStore.profileId(session);
            assertTrue(storeA.saveBlob(session, "iv:r", () -> true));
            assertTrue(storeA.activate(SessionStore.profileId(original)));

            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch go = new CountDownLatch(1);
            CountDownLatch done = new CountDownLatch(2);
            AtomicReference<Throwable> failure = new AtomicReference<>();

            Thread remover =
                    new Thread(() -> {
                        ready.countDown();
                        try {
                            assertTrue(go.await(5, TimeUnit.SECONDS));
                            storeA.removeId(target);
                        } catch (Throwable t) {
                            failure.compareAndSet(null, t);
                        } finally {
                            done.countDown();
                        }
                    });
            Thread activator =
                    new Thread(() -> {
                        ready.countDown();
                        try {
                            assertTrue(go.await(5, TimeUnit.SECONDS));
                            storeB.activate(target);
                        } catch (Throwable t) {
                            failure.compareAndSet(null, t);
                        } finally {
                            done.countDown();
                        }
                    });
            remover.start();
            activator.start();
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            go.countDown();
            assertTrue(done.await(5, TimeUnit.SECONDS));
            assertNull(failure.get());

            // Regardless of ordering, target is removed and active never points to target.
            assertFalse(prefs.contains("profile." + target));
            assertFalse(target.equals(storeB.activeId()));
        }
    }

    @Test
    public void concurrentDeviceCallsAcrossInstancesReturnSameUuid() throws Exception {
        MemoryPrefs prefs = new MemoryPrefs();
        SessionStore storeA = new SessionStore(prefs);
        SessionStore storeB = new SessionStore(prefs);

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(2);
        AtomicReference<String> idA = new AtomicReference<>();
        AtomicReference<String> idB = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();

        Runnable readA =
                () -> {
                    ready.countDown();
                    try {
                        assertTrue(go.await(5, TimeUnit.SECONDS));
                        idA.set(storeA.device());
                    } catch (Throwable t) {
                        failure.compareAndSet(null, t);
                    } finally {
                        done.countDown();
                    }
                };
        Runnable readB =
                () -> {
                    ready.countDown();
                    try {
                        assertTrue(go.await(5, TimeUnit.SECONDS));
                        idB.set(storeB.device());
                    } catch (Throwable t) {
                        failure.compareAndSet(null, t);
                    } finally {
                        done.countDown();
                    }
                };
        new Thread(readA).start();
        new Thread(readB).start();
        assertTrue(ready.await(5, TimeUnit.SECONDS));
        go.countDown();
        assertTrue(done.await(5, TimeUnit.SECONDS));
        assertNull(failure.get());
        assertEquals(idA.get(), idB.get());
    }

    private static final class MemoryPrefs implements SharedPreferences {
        private final Map<String, Object> values = new HashMap<>();

        @Override
        public synchronized Map<String, ?> getAll() {
            return new HashMap<>(values);
        }

        @Override
        public synchronized String getString(String key, String defValue) {
            Object v = values.get(key);
            return v instanceof String s ? s : defValue;
        }

        @Override
        public synchronized Set<String> getStringSet(String key, Set<String> defValues) {
            return defValues;
        }

        @Override
        public synchronized int getInt(String key, int defValue) {
            return defValue;
        }

        @Override
        public synchronized long getLong(String key, long defValue) {
            return defValue;
        }

        @Override
        public synchronized float getFloat(String key, float defValue) {
            return defValue;
        }

        @Override
        public synchronized boolean getBoolean(String key, boolean defValue) {
            return defValue;
        }

        @Override
        public synchronized boolean contains(String key) {
            return values.containsKey(key);
        }

        @Override
        public Editor edit() {
            return new Editor() {
                private final Map<String, Object> puts = new HashMap<>();
                private final Set<String> removals = new HashSet<>();
                private boolean clearAll;

                @Override
                public Editor putString(String key, String value) {
                    if (value == null) removals.add(key);
                    else puts.put(key, value);
                    return this;
                }

                @Override
                public Editor putStringSet(String key, Set<String> values) {
                    return this;
                }

                @Override
                public Editor putInt(String key, int value) {
                    return this;
                }

                @Override
                public Editor putLong(String key, long value) {
                    return this;
                }

                @Override
                public Editor putFloat(String key, float value) {
                    return this;
                }

                @Override
                public Editor putBoolean(String key, boolean value) {
                    return this;
                }

                @Override
                public Editor remove(String key) {
                    removals.add(key);
                    puts.remove(key);
                    return this;
                }

                @Override
                public Editor clear() {
                    clearAll = true;
                    puts.clear();
                    return this;
                }

                @Override
                public boolean commit() {
                    synchronized (MemoryPrefs.this) {
                        if (clearAll) values.clear();
                        for (String key : removals) values.remove(key);
                        values.putAll(puts);
                    }
                    return true;
                }

                @Override
                public void apply() {
                    commit();
                }
            };
        }

        @Override
        public void registerOnSharedPreferenceChangeListener(
                OnSharedPreferenceChangeListener listener) {}

        @Override
        public void unregisterOnSharedPreferenceChangeListener(
                OnSharedPreferenceChangeListener listener) {}
    }
}
