package com.parmesh.livetv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import okhttp3.Call;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;

import org.junit.Test;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.StringReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPOutputStream;

public class PlaylistSourceTest {
    private static final HttpUrl BASE = HttpUrl.get("https://example.com/group/list");

    private static Map<String, PlaylistSource.Entry> parse(String text) throws IOException {
        return PlaylistSource.parse(new BufferedReader(new StringReader(text)), BASE, "Live");
    }

    @Test
    public void xtreamProfilesUseSeparateFavoriteStoresAndEncodeCredentials() {
        for (String path : List.of("/iptv", "/iptv/")) {
            HttpUrl server = HttpUrl.get("https://example.com:8443" + path);
            var session = Jellyfin.Session.xtream("Living room", server, "user+1", "p&?/#%");
            assertTrue(session.direct());
            assertTrue(SessionStore.legacyXtream(session.playlist(), session.guide()));
            assertFalse(
                    SessionStore.legacyXtream(session.playlist() + "&group=kids", session.guide()));
            assertEquals("Living room", session.label());
            assertNotEquals(
                    session.user(),
                    Jellyfin.Session.xtream("Second", server, "other", "pw").user());
            HttpUrl playlist = HttpUrl.get(session.playlist()),
                    guide = HttpUrl.get(session.guide());
            assertEquals("/iptv/get.php", playlist.encodedPath());
            assertEquals("/iptv/xmltv.php", guide.encodedPath());
            for (HttpUrl url : List.of(playlist, guide)) {
                assertEquals(8443, url.port());
                assertEquals("user+1", url.queryParameter("username"));
                assertEquals("p&?/#%", url.queryParameter("password"));
            }
            assertEquals("m3u_plus", playlist.queryParameter("type"));
            assertEquals("ts", playlist.queryParameter("output"));
        }
    }

    @Test
    public void duplicateGuideIdsKeepSeparateChannelsAcrossReordering() throws IOException {
        String a = "#EXTINF:-1 tvg-id=\"news\",News East\neast.m3u8\n";
        String b = "#EXTINF:-1 tvg-id=\"news\",News West\nwest.m3u8\n";
        String other = "#EXTINF:-1,Other\no.ts\n";
        var first = parse("#EXTM3U\n" + a + other + b);
        assertEquals(
                List.of("News East", "Other", "News West"),
                first.values().stream().map(PlaylistSource.Entry::name).toList());
        assertEquals(first, parse("#EXTM3U\n" + b + other + a));
        assertTrue(
                first.values().stream()
                        .anyMatch(e -> e.url().equals(BASE.resolve("east.m3u8").toString())));
        assertFalse(first.containsKey("id:news"));
    }

    @Test
    public void hlsManifestIsOneChannelAndUsesManifestUrl() throws IOException {
        String data = "\uFEFF\r\n#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4,\nsegment.ts\n";
        var channels = parse(data);
        assertEquals(1, channels.size());
        assertEquals(BASE.toString(), channels.get("stream").url());
    }

    @Test
    public void titleCanContainQuotedTextThatLooksLikeAnAttribute() throws IOException {
        var rows =
                parse(
                        "#EXTM3U\n"
                            + "#EXTINF:-1 tvg-id=\"a\" group-title=\"TV, US\",News tvg-id=\"west\","
                            + " Live\n"
                            + "a.ts");
        assertEquals("News tvg-id=\"west\", Live", rows.get("id:a").name());
    }

    @Test
    public void plainM3uCanUseRelativePaths() throws IOException {
        assertEquals(
                BASE.resolve("news.ts").toString(),
                parse("news.ts\n").values().iterator().next().url());
    }

    @Test
    public void missingGuideStopUsesNextProgramInTimeOrder() {
        var row =
                new ArrayList<>(
                        List.of(
                                new Channels.Program("Next", 20, 30, ""),
                                new Channels.Program("Now", 10, -1, ""),
                                new Channels.Program("Unknown end", 30, -1, "")));
        var guide = new HashMap<String, List<Channels.Program>>();
        guide.put("scheduled", row);
        guide.put(
                "unusable",
                new ArrayList<>(List.of(new Channels.Program("Unknown end", 40, -1, ""))));
        PlaylistSource.finishGuide(guide);
        assertEquals(
                Map.of(
                        "scheduled",
                        List.of(
                                new Channels.Program("Now", 10, 20, ""),
                                new Channels.Program("Next", 20, 30, ""))),
                guide);
    }

    @Test
    public void m3uGroupDirectivesCarryForwardUntilReset() throws IOException {
        var entries =
                List.copyOf(
                        parse(
                                        "#EXTM3U\n"
                                                + "#EXTGRP:HD;XXX\n"
                                                + "#EXTINF:-1,East\n"
                                                + "a.ts\n"
                                                + "#EXTINF:-1,West\n"
                                                + "b.ts\n"
                                                + "#EXTINF:-1 group-title=\"General\",XXX"
                                                + "\n"
                                                + "c.ts\n"
                                                + "#EXTGRP:Adult\n"
                                                + "#EXTGRP:\n"
                                                + "#EXTINF:-1,News\n"
                                                + "d.ts\n"
                                                + "#EXTINF:-1 group-title=\"Adult\",Local\ne.ts")
                                .values());
        assertEquals(
                List.of(
                        List.of("HD", "XXX"),
                        List.of("HD", "XXX"),
                        List.of("General"),
                        List.of(),
                        List.of("Adult")),
                entries.stream().map(PlaylistSource.Entry::categories).toList());
        assertEquals(
                List.of(true, true, false, false, true),
                entries.stream().map(PlaylistSource.Entry::adult).toList());
    }

    @Test
    public void htmlResponseCannotReplaceTheLineup() {
        assertThrows(PlaylistSource.SourceFailure.class, () -> parse("<html>Unavailable</html>"));
        assertThrows(
                IOException.class,
                () -> parse("#EXTM3U\n#EXTINF:-1,News\nnews.m3u8\n<html>Unavailable</html>"));
        assertThrows(
                IOException.class,
                () -> parse("#EXTM3U\n#EXT-X-TARGETDURATION:4\n  <html>Unavailable</html>"));
    }

    @Test
    public void m3uSupportsCaseInsensitiveAndUnquotedAttributes() throws IOException {
        var rows = parse("#EXTM3U\n#EXTINF:-1 TVG-ID=\"ch1\" TVG-CHNO=42,Channel One\nstream.ts\n");
        assertTrue(rows.containsKey("id:ch1"));
        assertEquals("42", rows.get("id:ch1").number());
        assertEquals("Channel One", rows.get("id:ch1").name());
    }

    @Test
    public void m3uTrimsGuideIdAndChannelNumber() throws IOException {
        var rows =
                parse(
                        "#EXTM3U\n"
                                + "#EXTINF:-1 tvg-id=\" ch1 \" tvg-chno=\" 7A \",Channel Seven\n"
                                + "stream.ts\n");
        assertTrue(rows.containsKey("id:ch1"));
        assertEquals("ch1", rows.get("id:ch1").guide());
        assertEquals("7A", rows.get("id:ch1").number());
    }

    private static byte[] gzip(byte[] data) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(out)) {
            gzip.write(data);
        }
        return out.toByteArray();
    }

    private static void drain(InputStream in) throws IOException {
        byte[] buf = new byte[8192];
        while (in.read(buf) != -1) {
            // Drain stream to enforce byte limits.
        }
    }

    private static InputStream repeating(byte[] pattern, long totalBytes) {
        return new InputStream() {
            private long remaining = totalBytes;
            private int index;

            @Override
            public int read() {
                if (remaining == 0) return -1;
                remaining--;
                int b = pattern[index] & 0xff;
                index = (index + 1) % pattern.length;
                return b;
            }

            @Override
            public int read(byte[] b, int off, int len) {
                if (remaining == 0) return -1;
                int count = (int) Math.min(remaining, len);
                for (int i = 0; i < count; i++) {
                    b[off + i] = pattern[index];
                    index = (index + 1) % pattern.length;
                }
                remaining -= count;
                return count;
            }
        };
    }

    @Test
    public void guideStreamCapRejectsOversizedRawAndGzippedStreams() throws Exception {
        assertEquals(256L * 1024 * 1024, PlaylistSource.MAX_GUIDE_BYTES);
        long limit = 1024;
        byte[] exactRaw = new byte[(int) limit];
        try (InputStream decoded =
                PlaylistSource.bounded(new ByteArrayInputStream(exactRaw), limit)) {
            drain(decoded);
        }
        byte[] exactGzip = gzip(exactRaw);
        assertTrue(exactGzip.length < limit);
        try (InputStream decoded =
                PlaylistSource.bounded(new ByteArrayInputStream(exactGzip), limit)) {
            drain(decoded);
        }
        // Raw overflow via both single-byte read() and bulk read(byte[], int, int).
        PlaylistSource.SourceFailure singleByte =
                assertThrows(
                        PlaylistSource.SourceFailure.class,
                        () -> {
                            try (InputStream raw =
                                    new PlaylistSource.LimitedInputStream(
                                            new ByteArrayInputStream(new byte[(int) limit + 1]),
                                            limit)) {
                                while (raw.read() != -1) {
                                    // Read one byte at a time.
                                }
                            }
                        });
        assertTrue(singleByte.fatal);
        PlaylistSource.SourceFailure bulk =
                assertThrows(
                        PlaylistSource.SourceFailure.class,
                        () -> {
                            try (InputStream decoded =
                                    PlaylistSource.bounded(
                                            new ByteArrayInputStream(new byte[(int) limit + 1]),
                                            limit)) {
                                drain(decoded);
                            }
                        });
        assertTrue(bulk.fatal);
        // Gzip bomb fits well under limit compressed, but overflows when decompressed.
        byte[] oversizedGzip = gzip(new byte[(int) limit * 4]);
        assertTrue(oversizedGzip.length < limit);
        PlaylistSource.SourceFailure gzipBomb =
                assertThrows(
                        PlaylistSource.SourceFailure.class,
                        () -> {
                            try (InputStream decoded =
                                    PlaylistSource.bounded(
                                            new ByteArrayInputStream(oversizedGzip), limit)) {
                                drain(decoded);
                            }
                        });
        assertTrue(gzipBomb.fatal);
    }

    @Test
    public void playlistStreamCapRejectsOversizedXtreamJson() {
        assertEquals(5L * LineupCache.MAX_BYTES, PlaylistSource.MAX_PLAYLIST_BYTES);
        byte[] jsonChunk =
                "{\"stream_id\":\"1\",\"name\":\"Live\",\"epg_channel_id\":\"ch1\"},"
                        .getBytes(StandardCharsets.UTF_8);
        PlaylistSource.SourceFailure overflow =
                assertThrows(
                        PlaylistSource.SourceFailure.class,
                        () -> {
                            try (InputStream decoded =
                                    PlaylistSource.bounded(
                                            repeating(
                                                    jsonChunk,
                                                    PlaylistSource.MAX_PLAYLIST_BYTES + 1),
                                            PlaylistSource.MAX_PLAYLIST_BYTES)) {
                                drain(decoded);
                            }
                        });
        assertTrue(overflow.fatal);
    }

    @Test
    public void parseEnforcesMaxPlaylistChannels() throws IOException {
        assertEquals(250_000, PlaylistSource.MAX_PLAYLIST_CHANNELS);
        String three =
                "#EXTM3U\n"
                        + "#EXTINF:-1,One\nhttp://example.com/1.ts\n"
                        + "#EXTINF:-1,Two\nhttp://example.com/2.ts\n"
                        + "#EXTINF:-1,Three\nhttp://example.com/3.ts\n";
        assertEquals(
                3,
                PlaylistSource.parse(new BufferedReader(new StringReader(three)), BASE, "Live", 3)
                        .size());
        PlaylistSource.SourceFailure overflow =
                assertThrows(
                        PlaylistSource.SourceFailure.class,
                        () ->
                                PlaylistSource.parse(
                                        new BufferedReader(new StringReader(three)),
                                        BASE,
                                        "Live",
                                        2));
        assertTrue(overflow.fatal);
        assertEquals("Playlist has too many channels", overflow.getMessage());
    }

    @Test
    public void downloadDoesNotFallBackOnHttp401ButFallsBackOnHttp404() throws Exception {
        AtomicInteger apiStatus = new AtomicInteger(401);
        AtomicBoolean stopping = new AtomicBoolean();
        List<String> paths = new CopyOnWriteArrayList<>();
        byte[] m3u =
                "#EXTM3U\n#EXTINF:-1,Fallback\nhttp://example.com/live.ts\n"
                        .getBytes(StandardCharsets.UTF_8);
        try (ServerSocket server = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))) {
            Thread loop =
                    new Thread(() -> {
                        while (!stopping.get()) {
                            try (Socket socket = server.accept();
                                    BufferedReader in =
                                            new BufferedReader(
                                                    new InputStreamReader(
                                                            socket.getInputStream(),
                                                            StandardCharsets.US_ASCII));
                                    OutputStream out = socket.getOutputStream()) {
                                String line = in.readLine();
                                if (line == null) continue;
                                String target = line.split(" ")[1];
                                int query = target.indexOf('?');
                                String path = query >= 0 ? target.substring(0, query) : target;
                                paths.add(path);
                                while ((line = in.readLine()) != null && !line.isEmpty()) {
                                    // Drain request headers.
                                }
                                if ("/get.php".equals(path)) {
                                    out.write(
                                            ("HTTP/1.1 200 OK\r\nContent-Length: "
                                                            + m3u.length
                                                            + "\r\nConnection: close\r\n"
                                                            + "\r\n")
                                                    .getBytes(StandardCharsets.US_ASCII));
                                    out.write(m3u);
                                } else {
                                    int status = apiStatus.get();
                                    out.write(
                                            ("HTTP/1.1 "
                                                            + status
                                                            + " Error\r\nContent-Length: 0"
                                                            + "\r\nConnection: close\r\n"
                                                            + "\r\n")
                                                    .getBytes(StandardCharsets.US_ASCII));
                                }
                                out.flush();
                            } catch (IOException ignored) {
                                // Server socket closed during teardown.
                            }
                        }
                    });
            loop.start();
            try {
                HttpUrl base = HttpUrl.get("http://127.0.0.1:" + server.getLocalPort() + "/");
                Jellyfin.Session session = Jellyfin.Session.xtream("Test", base, "user", "pass");

                PlaylistSource.SourceFailure rejected =
                        assertThrows(
                                PlaylistSource.SourceFailure.class,
                                () -> PlaylistSource.download(session, null));
                assertTrue(rejected.fatal);
                assertEquals("HTTP 401", rejected.getMessage());
                assertFalse(paths.contains("/get.php"));

                paths.clear();
                apiStatus.set(404);
                var fallback = PlaylistSource.download(session, null);
                assertTrue(paths.contains("/get.php"));
                assertEquals(1, fallback.size());
                assertEquals("Fallback", fallback.values().iterator().next().name());
            } finally {
                stopping.set(true);
                server.close();
                loop.join(2_000);
            }
        }
    }

    @Test
    public void xmltvTimestampSupportsNamedZonesAndSpacelessOffsets() {
        assertEquals(0L, PlaylistSource.timestamp("19700101000000 +0000"));
        assertEquals(0L, PlaylistSource.timestamp("19700101000000 UTC"));
        assertEquals(0L, PlaylistSource.timestamp("19700101000000 GMT"));
        assertEquals(0L, PlaylistSource.timestamp("19700101000000+0000"));
        assertEquals(0L, PlaylistSource.timestamp("19700101000000Z"));
        assertEquals(1_000L, PlaylistSource.timestamp("19700101010001+0100"));
        assertEquals(-1L, PlaylistSource.timestamp("not-a-timestamp"));
        assertEquals(-1L, PlaylistSource.timestamp("20250229090000 UTC"));
        assertEquals(-1L, PlaylistSource.timestamp("20250228240000 UTC"));
    }

    @Test
    public void guideBudgetTrimsFurthestDaysFirstAndEnforcesCharCaps() {
        long now = 1_700_000_000_000L;
        long hour = 3_600_000L;
        long day = 24 * hour;
        var budget = new PlaylistSource.GuideBudget(now, 3, 200, 60);
        // Outside past/future windows are rejected.
        assertFalse(budget.add("ch1", "Old", now - 3 * hour, now - 2 * hour, "desc"));
        assertFalse(
                budget.add(
                        "ch1",
                        "Too far",
                        now + (MainActivity.GUIDE_DAYS + 1L) * day,
                        now + (MainActivity.GUIDE_DAYS + 1L) * day + hour,
                        "desc"));
        // Fill the cap with near + day 1 + day 5 on channel 1.
        assertTrue(budget.add("ch1", "Now 1", now, now + hour, "Live 1"));
        assertTrue(budget.add("ch1", "Day 1", now + day + hour, now + day + 2 * hour, "ignored"));
        assertTrue(budget.add("ch1", "Day 5", now + 5 * day, now + 5 * day + hour, "ignored"));
        // Channel 2's near-term program trims day 5 while preserving day 1 and near-term rows.
        assertTrue(budget.add("ch2", "Now 2", now, now + hour, "Live 2"));
        assertEquals(2, budget.rows.get("ch1").size());
        assertEquals("Day 1", budget.rows.get("ch1").get(1).title());
        assertEquals("", budget.rows.get("ch1").get(1).description());
        assertEquals("Live 2", budget.rows.get("ch2").get(0).description());
        // Channel 3's near-term program trims day 1 so every channel keeps its near-term listing.
        assertTrue(budget.add("ch3", "Now 3", now, now + hour, "Live 3"));
        assertEquals(1, budget.rows.get("ch1").size());
        assertFalse(budget.add("ch4", "Now 4", now, now + hour, "Live 4"));
        assertTrue(budget.full());

        var limited = new PlaylistSource.GuideBudget(now, 2, 100, 4);
        assertTrue(limited.add("ch1", "News", now, now + hour, "Too long"));
        assertTrue(limited.add("ch2", "Sport", now, now + hour, "Live"));
        assertEquals("", limited.rows.get("ch1").get(0).description());
        assertEquals("Live", limited.rows.get("ch2").get(0).description());

        var longTitle = new PlaylistSource.GuideBudget(now, 1, 120, 0);
        String prefix = "A".repeat(118);
        assertTrue(longTitle.add("ch1", prefix + "📺 News", now, now + hour, ""));
        assertEquals(prefix + "…", longTitle.rows.get("ch1").get(0).title());

        // Char cap drops description when only the title fits, and rejects once title exceeds cap.
        var tight = new PlaylistSource.GuideBudget(now, 10, 12, 100);
        assertTrue(tight.add("ch1", "TitleOne", now, now + hour, "Long description"));
        assertEquals("", tight.rows.get("ch1").get(0).description());
        assertFalse(tight.add("ch1", "TitleTwo", now + hour, now + 2 * hour, ""));
    }

    @Test
    public void gistApiUrlParsesPinnedAndUnpinnedPages() throws IOException {
        assertEquals(
                "https://api.github.com/gists/abcdef1234",
                PlaylistSetup.gistApiUrl(HttpUrl.get("https://gist.github.com/user/abcdef1234"))
                        .toString());
        assertEquals(
                "https://api.github.com/gists/abcdef1234/9876fedc",
                PlaylistSetup.gistApiUrl(
                                HttpUrl.get("https://gist.github.com/user/abcdef1234/9876fedc"))
                        .toString());
        assertThrows(
                IOException.class,
                () ->
                        PlaylistSetup.gistApiUrl(
                                HttpUrl.get("https://gist.github.com/user/not-hex")));
    }

    @Test
    public void cancelTokensAreIsolatedAndPreservePreAttachCancellation() throws Exception {
        OkHttpClient client = new OkHttpClient();
        var first = new TvSource.Cancel();
        var second = new TvSource.Cancel();
        Call preCanceled = client.newCall(new Request.Builder().url(BASE).build());
        Call callA = client.newCall(new Request.Builder().url(BASE).build());
        Call callB = client.newCall(new Request.Builder().url(BASE).build());

        // Pre-attach cancellation rejects immediately and cancels the call.
        first.cancel();
        assertThrows(IOException.class, () -> first.attach(preCanceled));
        assertTrue(preCanceled.isCanceled());

        // Cancelling or clearing first never affects second's attached calls.
        second.attach(callA);
        second.attach(callB);
        first.clear(callA);
        first.cancel();
        assertFalse(callA.isCanceled());
        assertFalse(callB.isCanceled());
        assertFalse(second.isCanceled());

        // Clearing callA detaches only callA; cancelling second still cancels callB.
        second.clear(callA);
        second.cancel();
        assertFalse(callA.isCanceled());
        assertTrue(callB.isCanceled());
        assertTrue(second.isCanceled());
    }

    @Test
    public void guideInvalidationDuringLoadAlwaysForcesReload() {
        var validity = new PlaylistSource.GuideValidity();
        Set<String> ids = Set.of("ch1");

        // Initial load marks guide fresh until t=1000.
        int initialStamp = validity.stamp();
        assertFalse(validity.fresh(ids, initialStamp, 100));
        validity.markLoaded(ids, initialStamp, 1_000);
        assertTrue(validity.fresh(ids, validity.stamp(), 500));

        // Even though markLoaded sets a future expiry, an invalidation makes the stamp stale.
        int inFlightStamp = validity.stamp();
        validity.reset();
        validity.invalidate();
        validity.markLoaded(ids, inFlightStamp, 5_000);
        assertFalse(validity.fresh(ids, validity.stamp(), 600));

        // A subsequent load with the latest stamp becomes fresh again.
        int nextStamp = validity.stamp();
        validity.markLoaded(ids, nextStamp, 5_000);
        assertTrue(validity.fresh(ids, validity.stamp(), 600));
    }

    @Test
    public void recoveryRefreshBacksOffToCapAndResetsOnNormalActivity() {
        var backoff = new PlaylistSource.RecoveryBackoff();
        long t = 1_000L;
        assertTrue(backoff.due(t));

        // Normal download starts cooldown at 30s.
        backoff.record(t, false);
        assertFalse(backoff.due(t + PlaylistSource.RECOVERY_REFRESH_MS - 1));
        t += PlaylistSource.RECOVERY_REFRESH_MS;
        assertTrue(backoff.due(t));

        // Repeated recovery refreshes double the cooldown until the 15-minute cap.
        long expected = PlaylistSource.RECOVERY_REFRESH_MS;
        for (int i = 0; i < 8; i++) {
            backoff.record(t, true);
            expected = Math.min(PlaylistSource.MAX_RECOVERY_REFRESH_MS, expected * 2);
            assertFalse(backoff.due(t + expected - 1));
            t += expected;
            assertTrue(backoff.due(t));
        }
        assertEquals(PlaylistSource.MAX_RECOVERY_REFRESH_MS, expected);

        // Normal tune resets delay back to 30s without bypassing the minimum cooldown since last
        // refresh.
        backoff.record(t, true);
        backoff.reset();
        assertFalse(backoff.due(t + PlaylistSource.RECOVERY_REFRESH_MS - 1));
        assertTrue(backoff.due(t + PlaylistSource.RECOVERY_REFRESH_MS));
    }
}
