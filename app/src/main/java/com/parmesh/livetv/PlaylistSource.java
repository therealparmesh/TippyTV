package com.parmesh.livetv;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.util.JsonReader;
import android.util.Xml;

import androidx.lifecycle.ViewModel;

import okhttp3.Call;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.zip.GZIPInputStream;

final class PlaylistSource implements TvSource {
    static final long RECOVERY_REFRESH_MS = 30_000;
    static final long MAX_RECOVERY_REFRESH_MS = 15 * 60_000L;
    // Match one Guide page so descriptions stay fresh across the cache lifetime.
    private static final long GUIDE_TTL_MS = MainActivity.GUIDE_HOURS * 3_600_000L;
    // M3U text compresses roughly 5:1; align the streamed download cap with the 25 MiB cache.
    static final long MAX_PLAYLIST_BYTES = 5L * LineupCache.MAX_BYTES;
    static final int MAX_PLAYLIST_CHANNELS = 250_000;
    static final long MAX_GUIDE_BYTES = 256L * 1024 * 1024;
    // Guide rows show two 14sp lines (~120–160 chars); keep comfortable headroom before
    // ellipsizing.
    private static final int MAX_TITLE_CHARS = 120;
    private static final int MAX_DESCRIPTION_CHARS = 240;
    private static final OkHttpClient HTTP =
            new OkHttpClient.Builder()
                    .dns(LocalDns.SHARED)
                    .connectTimeout(15, TimeUnit.SECONDS)
                    .readTimeout(30, TimeUnit.SECONDS)
                    .callTimeout(10, TimeUnit.MINUTES)
                    .build();
    private static final Pattern RELATIVE_MEDIA =
            Pattern.compile("(?i)[^<>]+\\.(?:m3u8|ts|mp4|aac|mp3)(?:[?#].*)?");
    private static final Pattern ATTR = Pattern.compile("([\\w-]+)=(?:\"([^\"]*)\"|([^\\s,\"]+))");
    private static final Pattern XMLTV_STAMP =
            Pattern.compile(
                    "^(\\d{8,14})(?:\\s*([+-]\\d{2}:?\\d{2}|Z|UTC|GMT))?$",
                    Pattern.CASE_INSENSITIVE);
    private static final DateTimeFormatter STAMP =
            DateTimeFormatter.ofPattern("uuuuMMddHHmmss", Locale.ROOT)
                    .withResolverStyle(ResolverStyle.STRICT);
    private final Jellyfin.Session profile;
    private final SharedPreferences stars;
    private final Cancel lifetime = new Cancel();

    record Entry(
            String name,
            String number,
            String guide,
            String url,
            boolean adult,
            List<String> categories) {}

    private volatile Map<String, Entry> entries = Map.of();
    private final Object lineupLock = new Object();
    private volatile Map<String, Entry> lastDownload;
    private final RecoveryBackoff recoveryBackoff = new RecoveryBackoff();
    private Map<String, List<Channels.Program>> listings = Map.of();
    private volatile Set<String> guideIds = Set.of();
    private final GuideValidity guideValidity = new GuideValidity();
    private final Object guideLock = new Object();

    static final class RecoveryBackoff {
        private long delay = RECOVERY_REFRESH_MS;
        private long lastRefresh;
        private boolean hasRefreshed;

        synchronized boolean due(long now) {
            return !hasRefreshed || now - lastRefresh >= delay;
        }

        synchronized void record(long now, boolean recovering) {
            hasRefreshed = true;
            lastRefresh = now;
            delay = recovering ? Math.min(MAX_RECOVERY_REFRESH_MS, delay * 2) : RECOVERY_REFRESH_MS;
        }

        synchronized void reset() {
            delay = RECOVERY_REFRESH_MS;
        }
    }

    static final class GuideValidity {
        private final AtomicInteger invalidations = new AtomicInteger();
        private Set<String> loadedIds;
        private int loadedInvalidations;
        private long expires;

        void invalidate() {
            invalidations.incrementAndGet();
        }

        int stamp() {
            return invalidations.get();
        }

        boolean fresh(Set<String> wanted, int stamp, long elapsed) {
            return wanted == loadedIds && stamp == loadedInvalidations && elapsed < expires;
        }

        void reset() {
            loadedIds = null;
            expires = 0;
        }

        void markLoaded(Set<String> wanted, int stamp, long expiresAt) {
            loadedIds = wanted;
            loadedInvalidations = stamp;
            expires = expiresAt;
        }
    }

    // Setup can recreate the activity when switching profiles. Keep the validated lineup
    // only until the new profile consumes it, without putting it into saved instance state.
    public static final class CheckedPlaylist extends ViewModel {
        private Jellyfin.Session profile;
        private Map<String, Entry> entries;

        void set(Jellyfin.Session session, Map<String, Entry> channels) {
            profile = session;
            entries = channels;
        }

        Map<String, Entry> take(Jellyfin.Session session) {
            Map<String, Entry> channels = session.equals(profile) ? entries : null;
            profile = null;
            entries = null;
            return channels;
        }
    }

    private Map<String, Entry> initial;

    PlaylistSource(Context context, Jellyfin.Session profile, Map<String, Entry> initial) {
        this.initial = initial;
        this.profile = profile;
        stars = favorites(context, profile);
    }

    /** Local playlist favorites are keyed by channel ID with the channel name. */
    static SharedPreferences favorites(Context context, Jellyfin.Session profile) {
        return context.getSharedPreferences("stars-" + profile.user(), Context.MODE_PRIVATE);
    }

    /** Only these short, credential-free reasons can be shown during setup. */
    static final class SourceFailure extends IOException {
        final boolean fatal;

        SourceFailure(String reason) {
            this(reason, false);
        }

        SourceFailure(String reason, boolean fatal) {
            super(reason);
            this.fatal = fatal;
        }
    }

    private record ActiveResponse(Call call, Response response, Cancel cancel)
            implements AutoCloseable {
        @Override
        public void close() {
            try {
                response.close();
            } finally {
                if (cancel != null) cancel.clear(call);
            }
        }
    }

    private static ActiveResponse fetch(HttpUrl url, Cancel cancel) throws IOException {
        if (cancel != null && cancel.isCanceled()) throw new IOException("Canceled");
        Call call = HTTP.newCall(new Request.Builder().url(url).build());
        if (cancel != null) cancel.attach(call);
        boolean handedOff = false;
        try {
            Response r = call.execute();
            if (r.isSuccessful() && r.body() != null) {
                handedOff = true;
                return new ActiveResponse(call, r, cancel);
            }
            r.close();
            throw new SourceFailure("HTTP " + r.code(), r.code() == 401);
        } finally {
            if (!handedOff && cancel != null) cancel.clear(call);
        }
    }

    static String text(HttpUrl url, int limit, Cancel cancel) throws IOException {
        try (ActiveResponse active = fetch(url, cancel)) {
            Response r = active.response();
            if (r.body().source().request(limit + 1L))
                throw new SourceFailure("File is too large", true);
            return r.body().string();
        }
    }

    static Map<String, Entry> download(Jellyfin.Session profile, Cancel cancel) throws IOException {
        return download(profile, false, cancel);
    }

    private static Map<String, Entry> download(
            Jellyfin.Session profile, boolean hadCategories, Cancel cancel) throws IOException {
        HttpUrl playlist = HttpUrl.get(profile.playlist());
        if (profile.xtream()) {
            try {
                return xtreamChannels(
                        playlist,
                        playlist.queryParameter("username"),
                        playlist.queryParameter("password"),
                        hadCategories,
                        cancel);
            } catch (CategoryFailure incomplete) {
                throw incomplete;
            } catch (IOException unavailable) {
                if (unavailable instanceof SourceFailure failure && failure.fatal) throw failure;
                if (cancel != null && cancel.isCanceled()) throw unavailable;
                // Some providers expose only the M3U export.
            }
        }
        try (ActiveResponse active = fetch(playlist, cancel);
                InputStream decoded =
                        bounded(active.response().body().byteStream(), MAX_PLAYLIST_BYTES);
                BufferedReader reader =
                        new BufferedReader(
                                new InputStreamReader(decoded, StandardCharsets.UTF_8))) {
            return parse(reader, active.response().request().url(), profile.name());
        }
    }

    static InputStream bounded(InputStream raw, long limit) throws IOException {
        InputStream limited = new LimitedInputStream(raw, limit);
        try {
            return new LimitedInputStream(maybeGzip(limited), limit);
        } catch (IOException | RuntimeException failure) {
            limited.close();
            throw failure;
        }
    }

    static final class LimitedInputStream extends FilterInputStream {
        private final long limit;
        private long count;

        LimitedInputStream(InputStream in, long limit) {
            super(in);
            this.limit = limit;
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b != -1 && ++count > limit) throw new SourceFailure("File is too large", true);
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = super.read(b, off, len);
            if (n > 0) {
                count += n;
                if (count > limit) throw new SourceFailure("File is too large", true);
            }
            return n;
        }
    }

    private static Map<String, Entry> xtreamChannels(
            HttpUrl playlist, String user, String password, boolean hadCategories, Cancel cancel)
            throws IOException {
        HttpUrl endpoint =
                playlist.resolve("player_api.php")
                        .newBuilder()
                        .addQueryParameter("username", user)
                        .addQueryParameter("password", password)
                        .addQueryParameter("action", "get_live_streams")
                        .build();
        // Fetch categories before opening get_live_streams so single-connection providers never
        // see overlapping requests, and stream channels directly in a single pass.
        Map<String, String> categories = liveCategories(endpoint, hadCategories, cancel);
        Map<String, List<String>> singletonGroups = new HashMap<>(categories.size() * 2);
        Map<String, Boolean> adultGroups = new HashMap<>(categories.size() * 2);
        categories.forEach((cid, group) -> {
            singletonGroups.put(cid, List.of(group));
            adultGroups.put(cid, Channels.adultGroup(group));
        });
        HttpUrl streamBase =
                playlist.resolve("live/")
                        .newBuilder()
                        .addPathSegment(user)
                        .addPathSegment(password)
                        .build();
        List<Entry> channels = new ArrayList<>();
        try (ActiveResponse active = fetch(endpoint, cancel);
                InputStream decoded =
                        bounded(active.response().body().byteStream(), MAX_PLAYLIST_BYTES);
                JsonReader json =
                        new JsonReader(new InputStreamReader(decoded, StandardCharsets.UTF_8))) {
            json.beginArray();
            while (json.hasNext()) {
                String id = "";
                String name = "";
                String number = "";
                String epg = "";
                String category = "";
                List<String> extra = null;
                boolean adult = false;
                json.beginObject();
                while (json.hasNext()) {
                    String field = json.nextName();
                    switch (json.peek()) {
                        case STRING, NUMBER -> {
                            switch (field) {
                                case "category_id" -> category = json.nextString();
                                case "stream_id" -> id = json.nextString();
                                case "name" -> name = json.nextString();
                                case "num" -> number = json.nextString().trim();
                                case "epg_channel_id" -> epg = json.nextString().trim();
                                case "is_adult" -> {
                                    String flag = json.nextString();
                                    adult = "1".equals(flag) || "true".equalsIgnoreCase(flag);
                                }
                                default -> json.skipValue();
                            }
                        }
                        case BEGIN_ARRAY -> {
                            if ("category_ids".equals(field)) {
                                json.beginArray();
                                while (json.hasNext()) {
                                    switch (json.peek()) {
                                        case STRING, NUMBER -> {
                                            String cid = json.nextString();
                                            if (!cid.isBlank()) {
                                                if (extra == null) extra = new ArrayList<>(2);
                                                if (!extra.contains(cid)) extra.add(cid);
                                            }
                                        }
                                        default -> json.skipValue();
                                    }
                                }
                                json.endArray();
                            } else json.skipValue();
                        }
                        case BOOLEAN -> {
                            if ("is_adult".equals(field)) adult = json.nextBoolean();
                            else json.skipValue();
                        }
                        default -> json.skipValue();
                    }
                }
                json.endObject();
                if (id.isBlank() || name.isBlank()) continue;
                List<String> groups = List.of();
                if (extra == null || extra.isEmpty()) {
                    List<String> single = singletonGroups.get(category);
                    if (single != null) {
                        groups = single;
                        adult |= Boolean.TRUE.equals(adultGroups.get(category));
                    }
                } else {
                    List<String> combined = new ArrayList<>(extra.size() + 1);
                    if (!category.isBlank()) {
                        String g = categories.get(category);
                        if (g != null) {
                            combined.add(g);
                            adult |= Boolean.TRUE.equals(adultGroups.get(category));
                        }
                    }
                    for (String cid : extra) {
                        String g = categories.get(cid);
                        if (g != null && !combined.contains(g)) {
                            combined.add(g);
                            adult |= Boolean.TRUE.equals(adultGroups.get(cid));
                        }
                    }
                    groups =
                            combined.isEmpty()
                                    ? List.of()
                                    : combined.size() == 1
                                            ? List.of(combined.get(0))
                                            : List.copyOf(combined);
                }
                if (channels.size() >= MAX_PLAYLIST_CHANNELS)
                    throw new SourceFailure("Playlist has too many channels", true);
                channels.add(
                        new Entry(
                                name,
                                number,
                                epg,
                                streamBase
                                        .newBuilder()
                                        .addPathSegment(id + ".ts")
                                        .build()
                                        .toString(),
                                adult,
                                groups));
            }
            json.endArray();
        } catch (IllegalStateException malformed) {
            throw new IOException("Invalid Xtream channel list.", malformed);
        }
        if (channels.isEmpty()) throw new SourceFailure("Xtream returned no live channels");
        return indexChannels(channels);
    }

    private static final class CategoryFailure extends IOException {
        CategoryFailure(Exception cause) {
            super("Could not refresh Xtream categories.", cause);
        }
    }

    private static Map<String, String> liveCategories(
            HttpUrl endpoint, boolean hadCategories, Cancel cancel) throws IOException {
        HttpUrl url =
                endpoint.newBuilder().setQueryParameter("action", "get_live_categories").build();
        try {
            JSONArray categories = new JSONArray(text(url, 2_000_000, cancel));
            Map<String, String> ids = new HashMap<>();
            for (int i = 0; i < categories.length(); i++) {
                JSONObject category = categories.optJSONObject(i);
                if (category == null
                        || category.isNull("category_name")
                        || category.isNull("category_id")) continue;
                String id = category.optString("category_id");
                String name = category.optString("category_name").trim();
                if (!id.isBlank() && !name.isEmpty()) ids.put(id, name);
            }
            if (ids.isEmpty() && categories.length() != 0)
                throw new JSONException("Invalid Xtream categories");
            return ids;
        } catch (IOException | JSONException unavailable) {
            if (cancel != null && cancel.isCanceled())
                throw new IOException("Canceled", unavailable);
            // Some providers never supply categories. Preserve a previously categorized lineup on
            // failure.
            if (hadCategories) throw new CategoryFailure(unavailable);
            return Map.of();
        }
    }

    static Map<String, Entry> parse(BufferedReader reader, HttpUrl base, String profileName)
            throws IOException {
        return parse(reader, base, profileName, MAX_PLAYLIST_CHANNELS);
    }

    static Map<String, Entry> parse(
            BufferedReader reader, HttpUrl base, String profileName, int maxChannels)
            throws IOException {
        boolean started = false;
        boolean extended = false;
        boolean hls = false;
        String name = "";
        String number = "";
        String guide = "";
        List<Entry> channels = new ArrayList<>();
        Map<String, List<String>> singletonGroups = new HashMap<>();
        String group = "";
        String entryGroup = "";
        for (String line; (line = reader.readLine()) != null; ) {
            if (!started) {
                if (line.startsWith("\uFEFF")) line = line.substring(1);
                line = line.trim();
                if (line.isEmpty()) continue;
                started = true;
                extended = line.startsWith("#EXTM3U");
            } else {
                line = line.trim();
            }
            if (line.startsWith("<")) throw new SourceFailure("This file isn’t a playlist");
            if (extended
                    && (line.startsWith("#EXT-X-STREAM-INF:")
                            || line.startsWith("#EXT-X-TARGETDURATION:"))) {
                hls = true;
                continue;
            }
            if (hls) continue;
            if (line.startsWith("#EXTINF:")) {
                boolean quoted = false;
                int comma = 0;
                for (; comma < line.length(); comma++) {
                    char c = line.charAt(comma);
                    if (c == '"') quoted = !quoted;
                    if (!quoted && c == ',') break;
                }
                Matcher attrs = ATTR.matcher(line).region(0, comma);
                guide = "";
                number = "";
                entryGroup = "";
                while (attrs.find()) {
                    String key = attrs.group(1);
                    String value = attrs.group(2) != null ? attrs.group(2) : attrs.group(3);
                    if (key.equalsIgnoreCase("group-title")) {
                        group = "";
                        entryGroup = value.trim();
                    }
                    if (key.equalsIgnoreCase("tvg-id")) guide = value.trim();
                    if (key.equalsIgnoreCase("tvg-chno")) number = value.trim();
                }
                name = comma == line.length() ? "" : line.substring(comma + 1).trim();
            } else if (line.regionMatches(true, 0, "#EXTGRP:", 0, 8)) {
                group = line.substring(8).trim();
            } else if (!line.isEmpty() && !line.startsWith("#")) {
                HttpUrl url = HttpUrl.parse(line);
                if (url == null
                        && (extended
                                || line.startsWith("/")
                                || line.startsWith("./")
                                || RELATIVE_MEDIA.matcher(line).matches()))
                    url = base.resolve(line);
                if (url != null) {
                    String label = name.isEmpty() ? url.host() : name;
                    String labelGroup = entryGroup.isEmpty() ? group : entryGroup;
                    List<String> groups =
                            labelGroup.isEmpty()
                                    ? List.of()
                                    : labelGroup.indexOf(';') < 0
                                            ? singletonGroups.computeIfAbsent(labelGroup, List::of)
                                            : Arrays.stream(labelGroup.split(";"))
                                                    .map(String::trim)
                                                    .filter(g -> !g.isEmpty())
                                                    .distinct()
                                                    .collect(Collectors.toList());
                    Entry entry =
                            new Entry(
                                    label,
                                    number,
                                    guide,
                                    url.toString(),
                                    Channels.adultGroup(entryGroup) || Channels.adultGroup(group),
                                    groups);
                    if (channels.size() >= maxChannels)
                        throw new SourceFailure("Playlist has too many channels", true);
                    channels.add(entry);
                }
                entryGroup = "";
                name = "";
                number = "";
                guide = "";
            }
        }
        if (hls)
            return Map.of(
                    "stream", new Entry(profileName, "", "", base.toString(), false, List.of()));
        if (channels.isEmpty()) throw new SourceFailure("Playlist contains no playable channels");
        return indexChannels(channels);
    }

    private static Map<String, Entry> indexChannels(List<Entry> channels) {
        Set<String> seen = new HashSet<>();
        Set<String> ambiguous = new HashSet<>();
        for (Entry entry : channels) {
            String guide = entry.guide();
            if (!guide.isEmpty() && !seen.add(guide)) ambiguous.add(guide);
        }
        Map<String, Entry> indexed = new LinkedHashMap<>();
        for (Entry entry : channels) {
            String guide = entry.guide();
            indexed.put(
                    guide.isEmpty() || ambiguous.contains(guide)
                            ? fingerprint(entry)
                            : "id:" + guide,
                    entry);
        }
        return indexed;
    }

    private static String fingerprint(Entry e) {
        return "url:"
                + UUID.nameUUIDFromBytes(
                        (e.name() + "\n" + e.url()).getBytes(StandardCharsets.UTF_8));
    }

    public Page channels(int start) throws IOException {
        Map<String, Entry> loaded = initial != null ? initial : refresh(false);
        initial = null;
        return new Page(channelList(loaded), -1, loaded.size());
    }

    private Map<String, Entry> refresh(boolean recovering) throws IOException {
        synchronized (lineupLock) {
            if (recovering && !recoveryBackoff.due(SystemClock.elapsedRealtime()))
                return lastDownload;
            try {
                lastDownload =
                        download(
                                profile,
                                profile.xtream()
                                        && entries.values().stream()
                                                .anyMatch(e -> !e.categories().isEmpty()),
                                lifetime);
                return lastDownload;
            } finally {
                recoveryBackoff.record(SystemClock.elapsedRealtime(), recovering);
            }
        }
    }

    Entry entry(String id) {
        return entries.get(id);
    }

    List<Channels.Channel> channelList(Map<String, Entry> loaded) {
        Map<String, ?> favorites = stars.getAll();
        Set<String> ids = new HashSet<>();
        List<Channels.Channel> channels = new ArrayList<>(loaded.size());
        loaded.forEach((id, entry) -> {
            if (!profile.guide().isEmpty() && !entry.guide().isEmpty()) ids.add(entry.guide());
            channels.add(
                    new Channels.Channel(
                            id,
                            entry.name(),
                            entry.number(),
                            entry.name().equals(favorites.get(id)),
                            entry.adult(),
                            entry.categories()));
        });
        entries = loaded;
        if (!ids.equals(guideIds)) guideIds = ids;
        return channels;
    }

    public Jellyfin.Stream open(
            Channels.Channel channel, boolean fallback, boolean inset, boolean recovering)
            throws IOException {
        if (recovering) {
            try {
                refresh(true);
            } catch (IOException unavailable) {
                // A playlist outage can leave its stream URLs working.
            }
        } else {
            recoveryBackoff.reset();
        }
        Map<String, Entry> lineup = lastDownload;
        if (lineup == null) lineup = entries;
        Entry e = lineup.get(channel.id());
        if (e == null && channel.id().startsWith("url:")) {
            Entry matched = null;
            int matches = 0;
            for (Entry candidate : lineup.values()) {
                if (candidate.name().equals(channel.name())
                        && candidate.adult() == channel.adult()) {
                    matched = candidate;
                    if (++matches > 1) break;
                }
            }
            if (matches == 1) e = matched;
        }
        if (e == null || !e.name().equals(channel.name()) || e.adult() != channel.adult())
            throw new IllegalStateException("Channel changed. Refresh the channel list.");
        HttpUrl original = HttpUrl.get(e.url());
        HttpUrl resolved = Jellyfin.nativePlaybackUrl(original);
        return new Jellyfin.Stream(
                resolved, "", "", false, Jellyfin.nativeHostHeader(original, resolved));
    }

    public void close(Jellyfin.Stream stream) {}

    @Override
    public void cancel() {
        lifetime.cancel();
    }

    public void favorite(Channels.Channel channel, boolean on) throws IOException {
        String id = channel.id();
        Entry entry = entries.get(id);
        if (entry == null || !entry.name().equals(channel.name()))
            throw new IOException("Channel is unavailable.");
        SharedPreferences.Editor edit = stars.edit();
        if (on) edit.putString(id, entry.name());
        else edit.remove(id);
        edit.apply();
    }

    static long timestamp(String value) {
        if (value == null) return -1;
        try {
            Matcher match = XMLTV_STAMP.matcher(value.trim());
            if (!match.matches()) return -1;
            String digits = match.group(1);
            if (digits.length() % 2 != 0) return -1;
            String zone = match.group(2);
            ZoneOffset offset =
                    zone == null
                                    || zone.equalsIgnoreCase("UTC")
                                    || zone.equalsIgnoreCase("GMT")
                                    || zone.equalsIgnoreCase("Z")
                            ? ZoneOffset.UTC
                            : ZoneOffset.of(zone);
            return LocalDateTime.parse(digits + "000000".substring(digits.length() - 8), STAMP)
                    .toInstant(offset)
                    .toEpochMilli();
        } catch (RuntimeException invalid) {
            return -1;
        }
    }

    void invalidateGuide() {
        guideValidity.invalidate();
    }

    private static String trimTo(String text, int max) {
        String trimmed = text.trim();
        if (trimmed.length() <= max) return trimmed;
        int end = max - 1;
        if (Character.isHighSurrogate(trimmed.charAt(end - 1))) end--;
        return trimmed.substring(0, end) + "…";
    }

    static final class GuideBudget {
        private final long now;
        private final long guideWindowMs;
        private final long nearHorizon;
        private final int maxPrograms;
        private final long maxChars;
        private int horizonDays = MainActivity.GUIDE_DAYS;
        private long horizon;
        private long remainingDescChars;
        private int totalPrograms;
        private long totalChars;
        final Map<String, List<Channels.Program>> rows = new HashMap<>();

        GuideBudget(long now, int maxPrograms, long maxChars, long maxDescChars) {
            this.now = now;
            this.guideWindowMs = MainActivity.GUIDE_HOURS * 3_600_000L;
            this.nearHorizon = now + GUIDE_TTL_MS + guideWindowMs;
            this.horizon = now + MainActivity.GUIDE_DAYS * 86_400_000L;
            this.maxPrograms = Math.max(0, maxPrograms);
            this.maxChars = Math.max(0, maxChars);
            this.remainingDescChars = Math.max(0, maxDescChars);
        }

        boolean full() {
            return horizonDays == 0 && (totalPrograms >= maxPrograms || totalChars >= maxChars);
        }

        boolean near(long start, long stop) {
            return start >= 0
                    && start < nearHorizon
                    && (stop == -1 ? start >= now - guideWindowMs : stop > now);
        }

        boolean accepts(long start, long stop) {
            if (full() || start < 0 || start >= horizon) return false;
            return stop == -1
                    ? start >= now - 86_400_000L
                    : stop > now - 3_600_000L && stop > start;
        }

        boolean wantsDescription(long start, long stop) {
            return remainingDescChars > 0 && near(start, stop);
        }

        private void shrink(int neededChars) {
            while (horizonDays > 0
                    && (totalPrograms >= maxPrograms || totalChars + neededChars > maxChars)) {
                horizon = --horizonDays == 0 ? nearHorizon : now + horizonDays * 86_400_000L;
                for (var it = rows.values().iterator(); it.hasNext(); ) {
                    List<Channels.Program> list = it.next();
                    list.removeIf(p -> {
                        if (p.start() < horizon) return false;
                        totalPrograms--;
                        totalChars -= p.title().length() + p.description().length();
                        return true;
                    });
                    if (list.isEmpty()) it.remove();
                }
            }
        }

        boolean add(String channel, String rawTitle, long start, long stop, String rawDesc) {
            if (channel == null || !accepts(start, stop)) return false;
            String title = trimTo(rawTitle, MAX_TITLE_CHARS);
            if (title.isEmpty()) return false;
            int titleChars = title.length();
            shrink(titleChars);
            if (start >= horizon
                    || totalPrograms >= maxPrograms
                    || totalChars + titleChars > maxChars) return false;
            String desc = "";
            if (wantsDescription(start, stop) && rawDesc != null) {
                String candidate = trimTo(rawDesc, MAX_DESCRIPTION_CHARS);
                if (!candidate.isEmpty()
                        && candidate.length() <= remainingDescChars
                        && totalChars + titleChars + candidate.length() <= maxChars) {
                    desc = candidate;
                    remainingDescChars -= desc.length();
                }
            }
            rows.computeIfAbsent(channel, k -> new ArrayList<>())
                    .add(new Channels.Program(title, start, stop, desc));
            totalPrograms++;
            totalChars += titleChars + desc.length();
            return true;
        }
    }

    private void guide() throws IOException {
        if (profile.guide().isEmpty()) return;
        long now = System.currentTimeMillis();
        Set<String> wanted = guideIds;
        long elapsed = SystemClock.elapsedRealtime();
        int stamp = guideValidity.stamp();
        if (guideValidity.fresh(wanted, stamp, elapsed)) return;
        // Release the previous guide before parsing a replacement so peak heap does not double.
        listings = Map.of();
        guideValidity.reset();
        long maxMemory = Runtime.getRuntime().maxMemory();
        int maxPrograms = (int) Math.min(250_000L, Math.max(10_000L, maxMemory / 2_048L));
        // Bound retained programs and title/description chars to a small fraction of JVM max heap,
        // trimming the furthest days first when a large XMLTV exceeds the budget.
        GuideBudget budget = new GuideBudget(now, maxPrograms, maxMemory / 64L, maxMemory / 200L);
        if (!wanted.isEmpty())
            try (ActiveResponse active = fetch(HttpUrl.get(profile.guide()), lifetime);
                    InputStream input =
                            bounded(active.response().body().byteStream(), MAX_GUIDE_BYTES)) {
                XmlPullParser xml = Xml.newPullParser();
                xml.setInput(input, null);
                xml.nextTag();
                xml.require(XmlPullParser.START_TAG, null, "tv");
                String channel = null;
                String title = "";
                String desc = "";
                long start = 0;
                long stop = 0;
                for (int event;
                        !budget.full() && (event = xml.next()) != XmlPullParser.END_DOCUMENT; ) {
                    if (event == XmlPullParser.START_TAG && xml.getName().equals("programme")) {
                        String rawChannel = xml.getAttributeValue(null, "channel");
                        channel = rawChannel == null ? null : rawChannel.trim();
                        if (channel == null || !wanted.contains(channel)) {
                            channel = null;
                            continue;
                        }
                        start = timestamp(xml.getAttributeValue(null, "start"));
                        stop = timestamp(xml.getAttributeValue(null, "stop"));
                        if (!budget.accepts(start, stop)) {
                            channel = null;
                            continue;
                        }
                        title = "";
                        desc = "";
                    } else if (event == XmlPullParser.START_TAG
                            && channel != null
                            && title.isEmpty()
                            && xml.getName().equals("title")) {
                        title = xml.nextText();
                    } else if (event == XmlPullParser.START_TAG
                            && channel != null
                            && desc.isEmpty()
                            && budget.wantsDescription(start, stop)
                            && xml.getName().equals("desc")) {
                        desc = xml.nextText();
                    } else if (event == XmlPullParser.END_TAG
                            && xml.getName().equals("programme")) {
                        if (channel != null) budget.add(channel, title, start, stop, desc);
                        channel = null;
                    }
                }
            } catch (XmlPullParserException e) {
                throw new IOException("Could not read program guide.", e);
            }
        finishGuide(budget.rows);
        listings = budget.rows;
        guideValidity.markLoaded(wanted, stamp, SystemClock.elapsedRealtime() + GUIDE_TTL_MS);
    }

    static InputStream maybeGzip(InputStream stream) throws IOException {
        BufferedInputStream raw = new BufferedInputStream(stream, 65536);
        raw.mark(2);
        boolean gzip = raw.read() == 31 && raw.read() == 139;
        raw.reset();
        return gzip ? new GZIPInputStream(raw, 65536) : raw;
    }

    static void finishGuide(Map<String, List<Channels.Program>> rows) {
        for (List<Channels.Program> row : rows.values()) {
            row.sort(Comparator.comparingLong(Channels.Program::start));
            // XMLTV permits an omitted stop. The next program supplies its boundary.
            for (int i = 0; i + 1 < row.size(); i++) {
                Channels.Program p = row.get(i);
                if (p.end() < 0)
                    row.set(
                            i,
                            new Channels.Program(
                                    p.title(), p.start(), row.get(i + 1).start(), p.description()));
            }
            row.removeIf(p -> p.end() <= p.start());
        }
        rows.values().removeIf(List::isEmpty);
    }

    public boolean hasGuide(long time, int hours) throws IOException {
        synchronized (guideLock) {
            guide();
            return !listings.isEmpty();
        }
    }

    public Map<String, List<Channels.Program>> programs(List<String> ids, long time, int hours)
            throws IOException {
        Map<String, List<Channels.Program>> snapshot;
        synchronized (guideLock) {
            guide();
            snapshot = listings;
        }
        Map<String, List<Channels.Program>> rows = new HashMap<>();
        for (String id : ids) {
            Entry e = entries.get(id);
            List<Channels.Program> row = new ArrayList<>();
            if (e != null)
                for (Channels.Program item : snapshot.getOrDefault(e.guide(), List.of())) {
                    if (item.start() >= time + hours * 3_600_000L) break;
                    if (item.end() > time) row.add(item);
                }
            rows.put(id, row);
        }
        return rows;
    }
}
