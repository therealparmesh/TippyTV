package com.parmesh.livetv;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import okhttp3.HttpUrl;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

final class SessionStore {
    private static final String KEY = "jellyfin-live-session";
    // SharedPreferences("session") is process-wide; coordinate mutations across activity instances.
    private static final Object LOCK = new Object();
    private static volatile SecretKey cachedKey;
    private final SharedPreferences prefs;

    SessionStore(Context context) {
        this(context.getSharedPreferences("session", Context.MODE_PRIVATE));
    }

    SessionStore(SharedPreferences prefs) {
        this.prefs = prefs;
    }

    String device() {
        synchronized (LOCK) {
            String device = prefs.getString("device", null);
            if (device == null) {
                device = UUID.randomUUID().toString();
                prefs.edit().putString("device", device).apply();
            }
            return device;
        }
    }

    String address() {
        return prefs.getString("server", "");
    }

    Jellyfin.Session read() {
        String active = prefs.getString("active", null);
        if (active != null) return readById(active);
        String token = prefs.getString("token", null);
        if (token == null) return null;
        try {
            Jellyfin.Session legacy =
                    new Jellyfin.Session(
                            address(),
                            decrypt(prefs.getString("iv", ""), token),
                            prefs.getString("user", ""),
                            device());
            if (!save(
                    legacy,
                    () ->
                            prefs.getString("active", null) == null
                                    && prefs.getString("token", null) != null)) {
                String current = prefs.getString("active", null);
                return current != null ? readById(current) : null;
            }
            return legacy;
        } catch (Exception unreadable) {
            return null;
        }
    }

    Jellyfin.Session readById(String id) {
        try {
            String[] blob = prefs.getString("profile." + id, "").split(":", 2);
            return session(new JSONArray(decrypt(blob[0], blob[1])));
        } catch (Exception unreadable) {
            return null;
        }
    }

    private Jellyfin.Session session(JSONArray a) throws JSONException {
        String playlist = a.getString(4);
        String guide = a.getString(5);
        return new Jellyfin.Session(
                a.getString(0),
                a.getString(1),
                a.getString(2),
                a.length() > 6 ? a.getString(6) : device(),
                a.getString(3),
                playlist,
                guide,
                a.length() > 7 ? a.getBoolean(7) : legacyXtream(playlist, guide));
    }

    private static JSONArray fields(Jellyfin.Session session) {
        return new JSONArray()
                .put(session.server())
                .put(session.token())
                .put(session.user())
                .put(session.name())
                .put(session.playlist())
                .put(session.guide())
                .put(session.device())
                .put(session.xtream());
    }

    /** Profiles and playlist favorites for a phone backup. The active profile goes last. */
    JSONArray backup(Context context) throws JSONException, IOException {
        List<String> ids = ids();
        String active = activeId();
        if (ids.remove(active)) ids.add(active);
        JSONArray profiles = new JSONArray();
        for (String id : ids) {
            Jellyfin.Session session = readById(id);
            if (session == null) throw new IOException("Unreadable profile");
            profiles.put(
                    new JSONObject()
                            .put("profile", fields(session))
                            .put(
                                    "favorites",
                                    session.direct()
                                            ? new JSONObject(
                                                    PlaylistSource.favorites(context, session)
                                                            .getAll())
                                            : new JSONObject()));
        }
        if (profiles.length() == 0) throw new IOException("No profiles to back up");
        return profiles;
    }

    /** Validate and encrypt the whole backup before making any profile active. */
    Jellyfin.Session restore(Context context, JSONArray profiles, BooleanSupplier stillValid)
            throws Exception {
        SharedPreferences.Editor accounts = prefs.edit();
        List<SharedPreferences.Editor> favorites = new ArrayList<>();
        Jellyfin.Session active = null;
        for (int i = 0; i < profiles.length(); i++) {
            if (!stillValid.getAsBoolean()) return null;
            JSONObject entry = profiles.getJSONObject(i);
            JSONArray fields = entry.getJSONArray("profile");
            if (fields.length() != 8) throw new JSONException("Invalid profile");
            for (int n = 0; n < 7; n++)
                if (!(fields.get(n) instanceof String)) throw new JSONException("Invalid field");
            if (!(fields.get(7) instanceof Boolean)) throw new JSONException("Invalid source");
            Jellyfin.Session session = session(fields);
            validateBackupProfile(session);
            JSONObject stars = entry.getJSONObject("favorites");
            if (session.direct()) {
                SharedPreferences.Editor edit = PlaylistSource.favorites(context, session).edit();
                for (Iterator<String> keys = stars.keys(); keys.hasNext(); ) {
                    String id = keys.next();
                    if (!(stars.get(id) instanceof String))
                        throw new JSONException("Invalid favorite");
                    edit.putString(id, stars.getString(id));
                }
                favorites.add(edit);
            }
            putProfile(accounts, session, encrypt(session));
            active = session;
        }
        synchronized (LOCK) {
            if (active == null || !stillValid.getAsBoolean()) return null;
            if (!accounts.commit()) throw new IOException("Could not restore profiles.");
            for (SharedPreferences.Editor edit : favorites) edit.apply();
        }
        return active;
    }

    static void validateBackupProfile(Jellyfin.Session session) {
        if (session.direct()) {
            UUID.fromString(session.user());
            HttpUrl.get(session.playlist());
            if (!session.guide().isEmpty()) HttpUrl.get(session.guide());
            if (!session.server().isEmpty()
                    || !session.token().isEmpty()
                    || session.name().isBlank()
                    || (session.xtream() && !legacyXtream(session.playlist(), session.guide())))
                throw new IllegalArgumentException("Invalid playlist profile");
        } else {
            Jellyfin.serverUrl(session.server());
            if (session.xtream()
                    || !session.guide().isEmpty()
                    || session.user().isBlank()
                    || !validHeaderValue(session.token())
                    || !validHeaderValue(session.device()))
                throw new IllegalArgumentException("Invalid Jellyfin sign-in");
        }
    }

    // Jellyfin quotes these values in the Authorization header.
    private static boolean validHeaderValue(String value) {
        if (value.isBlank()) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 32 || c > 126 || c == '"') return false;
        }
        return true;
    }

    // Earlier releases stored only URLs. Match the exact pair generated by Xtream setup.
    static boolean legacyXtream(String playlist, String guide) {
        HttpUrl url = HttpUrl.parse(playlist);
        if (url == null || !"get.php".equals(url.pathSegments().get(url.pathSize() - 1)))
            return false;
        String user = url.queryParameter("username");
        String password = url.queryParameter("password");
        if (user == null || password == null) return false;
        Jellyfin.Session generated = Jellyfin.Session.xtream("", url.resolve("."), user, password);
        return playlist.equals(generated.playlist()) && guide.equals(generated.guide());
    }

    private String decrypt(String iv, String data) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(
                Cipher.DECRYPT_MODE,
                key(),
                new GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)));
        return new String(
                cipher.doFinal(Base64.decode(data, Base64.NO_WRAP)), StandardCharsets.UTF_8);
    }

    List<String> ids() {
        return prefs.getAll().keySet().stream()
                .filter(k -> k.startsWith("profile."))
                .map(k -> k.substring(8))
                .sorted(Comparator.comparing(this::label))
                .collect(Collectors.toCollection(ArrayList::new));
    }

    String label(String id) {
        return prefs.getString("label." + id, "Profile");
    }

    String activeId() {
        return prefs.getString("active", "");
    }

    boolean activate(String id) {
        synchronized (LOCK) {
            if (!prefs.contains("profile." + id)) return false;
            prefs.edit().putString("active", id).apply();
            return true;
        }
    }

    static String profileId(Jellyfin.Session session) {
        return UUID.nameUUIDFromBytes(
                        (session.server() + "\n" + session.user()).getBytes(StandardCharsets.UTF_8))
                .toString();
    }

    void save(Jellyfin.Session session) throws Exception {
        save(session, () -> true);
    }

    boolean save(Jellyfin.Session session, BooleanSupplier stillValid) throws Exception {
        return saveBlob(session, encrypt(session), stillValid);
    }

    private static String encrypt(Jellyfin.Session session) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key());
        return Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP)
                + ":"
                + Base64.encodeToString(
                        cipher.doFinal(fields(session).toString().getBytes(StandardCharsets.UTF_8)),
                        Base64.NO_WRAP);
    }

    boolean saveBlob(Jellyfin.Session session, String blob, BooleanSupplier stillValid)
            throws IOException {
        synchronized (LOCK) {
            if (!stillValid.getAsBoolean()) return false;
            SharedPreferences.Editor edit = prefs.edit();
            putProfile(edit, session, blob);
            if (!edit.commit()) throw new IOException("Could not save profile.");
            return true;
        }
    }

    private static void putProfile(
            SharedPreferences.Editor edit, Jellyfin.Session session, String blob) {
        String id = profileId(session);
        edit.putString("profile." + id, blob)
                .putString("label." + id, session.label())
                .putString("active", id)
                .remove("token")
                .remove("user")
                .remove("iv");
        if (!session.direct()) edit.putString("server", session.server());
    }

    void clear(Context context, Jellyfin.Session session) {
        synchronized (LOCK) {
            if (session.direct()) PlaylistSource.favorites(context, session).edit().clear().apply();
            removeId(profileId(session));
        }
    }

    void removeId(String id) {
        synchronized (LOCK) {
            SharedPreferences.Editor edit =
                    prefs.edit().remove("profile." + id).remove("label." + id);
            if (id.equals(activeId())) edit.remove("active");
            edit.apply();
        }
    }

    static SecretKey key() throws Exception {
        SecretKey existing = cachedKey;
        if (existing != null) return existing;
        synchronized (SessionStore.class) {
            if (cachedKey != null) return cachedKey;
            KeyStore store = KeyStore.getInstance("AndroidKeyStore");
            store.load(null);
            if (store.getKey(KEY, null) instanceof SecretKey key) {
                cachedKey = key;
                return key;
            }
            KeyGenerator generator =
                    KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            generator.init(
                    new KeyGenParameterSpec.Builder(
                                    KEY,
                                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                            .build());
            SecretKey generated = generator.generateKey();
            cachedKey = generated;
            return generated;
        }
    }
}
