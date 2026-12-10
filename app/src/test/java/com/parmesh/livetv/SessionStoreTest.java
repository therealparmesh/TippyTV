package com.parmesh.livetv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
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
    @Test
    public void staleSaveCannotOverrideNewerProfileAcrossActivityInstances() throws Exception {
        MemoryPrefs prefs = new MemoryPrefs();
        SessionStore oldActivityStore = new SessionStore(prefs);
        SessionStore newActivityStore = new SessionStore(prefs);
        assertTrue(
                newActivityStore.saveBlob(
                        "profile-b", "iv:b", "Profile B", "https://b.test", false, () -> true));

        CountDownLatch encryptionDone = new CountDownLatch(1);
        CountDownLatch allowCommit = new CountDownLatch(1);
        CountDownLatch saveFinished = new CountDownLatch(1);
        AtomicBoolean stillValid = new AtomicBoolean(true);
        AtomicBoolean saved = new AtomicBoolean(true);

        Thread staleSave =
                new Thread(
                        () -> {
                            try {
                                encryptionDone.countDown();
                                assertTrue(allowCommit.await(5, TimeUnit.SECONDS));
                                saved.set(
                                        oldActivityStore.saveBlob(
                                                "profile-a",
                                                "iv:a",
                                                "Profile A",
                                                "https://a.test",
                                                false,
                                                stillValid::get));
                            } catch (Exception e) {
                                throw new AssertionError(e);
                            } finally {
                                saveFinished.countDown();
                            }
                        });
        staleSave.start();
        assertTrue(encryptionDone.await(5, TimeUnit.SECONDS));

        // User switches profile or destroys the old activity before its save commits.
        stillValid.set(false);
        allowCommit.countDown();
        assertTrue(saveFinished.await(5, TimeUnit.SECONDS));

        assertFalse(saved.get());
        assertEquals("profile-b", newActivityStore.activeId());
        assertNull(prefs.getString("profile.profile-a", null));
    }

    @Test
    public void activateAndRemoveAcrossInstancesNeverLeaveDanglingActiveProfile() throws Exception {
        MemoryPrefs prefs = new MemoryPrefs();
        SessionStore storeA = new SessionStore(prefs);
        SessionStore storeB = new SessionStore(prefs);
        assertTrue(storeA.saveBlob("id-1", "iv:1", "One", "https://one.test", false, () -> true));
        assertTrue(storeA.saveBlob("id-2", "iv:2", "Two", "https://two.test", false, () -> true));

        for (int round = 0; round < 50; round++) {
            String target = "race-" + round;
            assertTrue(
                    storeA.saveBlob(target, "iv:r", "Race", "https://r.test", false, () -> true));
            assertTrue(storeA.activate("id-1"));

            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch go = new CountDownLatch(1);
            CountDownLatch done = new CountDownLatch(2);

            Thread remover =
                    new Thread(
                            () -> {
                                ready.countDown();
                                try {
                                    assertTrue(go.await(5, TimeUnit.SECONDS));
                                    storeA.removeId(target);
                                } catch (InterruptedException e) {
                                    Thread.currentThread().interrupt();
                                } finally {
                                    done.countDown();
                                }
                            });
            Thread activator =
                    new Thread(
                            () -> {
                                ready.countDown();
                                try {
                                    assertTrue(go.await(5, TimeUnit.SECONDS));
                                    storeB.activate(target);
                                } catch (InterruptedException e) {
                                    Thread.currentThread().interrupt();
                                } finally {
                                    done.countDown();
                                }
                            });
            remover.start();
            activator.start();
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            go.countDown();
            assertTrue(done.await(5, TimeUnit.SECONDS));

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

        Runnable readA =
                () -> {
                    ready.countDown();
                    try {
                        assertTrue(go.await(5, TimeUnit.SECONDS));
                        idA.set(storeA.device());
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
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
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        done.countDown();
                    }
                };
        new Thread(readA).start();
        new Thread(readB).start();
        assertTrue(ready.await(5, TimeUnit.SECONDS));
        go.countDown();
        assertTrue(done.await(5, TimeUnit.SECONDS));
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
