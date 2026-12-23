package com.parmesh.livetv;

import okhttp3.Call;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

final class Jellyfin implements TvSource {
    private static final MediaType JSON = MediaType.get("application/json");
    private static final RequestBody EMPTY = RequestBody.create(new byte[0], null);
    private static final OkHttpClient HTTP =
            new OkHttpClient.Builder()
                    .dns(LocalDns.SHARED)
                    .connectTimeout(6, TimeUnit.SECONDS)
                    .readTimeout(15, TimeUnit.SECONDS)
                    .callTimeout(24, TimeUnit.SECONDS)
                    .followRedirects(false)
                    .followSslRedirects(false)
                    .build();
    private static final OkHttpClient CLOSE_HTTP =
            HTTP.newBuilder()
                    .connectTimeout(2, TimeUnit.SECONDS)
                    .readTimeout(3, TimeUnit.SECONDS)
                    .callTimeout(4, TimeUnit.SECONDS)
                    .build();

    record Session(
            String server,
            String token,
            String user,
            String device,
            String name,
            String playlist,
            String guide,
            boolean xtream) {
        Session(String server, String token, String user, String device) {
            this(server, token, user, device, user, "", "", false);
        }

        static Session xtream(String name, HttpUrl base, String username, String password) {
            HttpUrl account =
                    base.newBuilder()
                            .addQueryParameter("username", username)
                            .addQueryParameter("password", password)
                            .build();
            String playlist =
                    account.newBuilder()
                            .addPathSegment("get.php")
                            .addQueryParameter("type", "m3u_plus")
                            .addQueryParameter("output", "ts")
                            .build()
                            .toString();
            String guide = account.newBuilder().addPathSegment("xmltv.php").build().toString();
            return new Session(
                    "", "", UUID.randomUUID().toString(), "", name, playlist, guide, true);
        }

        boolean direct() {
            return !playlist.isEmpty();
        }

        String label() {
            return direct() ? name : name + " · " + server;
        }
    }

    record Stream(
            HttpUrl url, String liveId, String playId, boolean compatible, String hostHeader) {
        Stream(HttpUrl url, String liveId, String playId, boolean compatible) {
            this(url, liveId, playId, compatible, "");
        }
    }

    record QuickConnect(String code, String secret) {}

    static final class HttpFailure extends IOException {
        final int status;

        HttpFailure(int status) {
            super("Jellyfin returned HTTP " + status);
            this.status = status;
        }
    }

    static final class NoCompatibleStream extends IOException {
        NoCompatibleStream() {
            super("No compatible stream for this channel.");
        }
    }

    final Session session;
    private final HttpUrl base;
    private final Cancel lifetime = new Cancel();

    Jellyfin(Session session) {
        this.session = session;
        this.base = serverUrl(session.server);
    }

    @Override
    public void cancel() {
        lifetime.cancel();
    }

    static HttpUrl serverUrl(String value) {
        String address = value.trim();
        if (!address.contains("://")) address = "http://" + address;
        HttpUrl url = HttpUrl.parse(address);
        if (url == null
                || !url.username().isEmpty()
                || !url.password().isEmpty()
                || url.query() != null
                || url.fragment() != null) {
            throw new IllegalArgumentException(
                    "Enter the Jellyfin server address, including its port if needed.");
        }
        return url;
    }

    private HttpUrl.Builder url(String path) {
        return base.newBuilder().addPathSegments(path);
    }

    private String authorization() {
        return "MediaBrowser Client=\"TippyTV\", Device=\"Android TV\", DeviceId=\""
                + session.device
                + "\", Version=\""
                + BuildConfig.VERSION_NAME
                + "\""
                + (session.token.isEmpty() ? "" : ", Token=\"" + session.token + "\"");
    }

    private static boolean sameOrigin(HttpUrl a, HttpUrl b) {
        return a.scheme().equals(b.scheme()) && a.host().equals(b.host()) && a.port() == b.port();
    }

    HttpUrl playbackUrl(String address) throws IOException {
        String target = address.trim();
        String prefix = base.encodedPath();
        while (prefix.endsWith("/")) prefix = prefix.substring(0, prefix.length() - 1);
        if (!prefix.isEmpty()
                && target.startsWith("/")
                && !target.startsWith("//")
                && !target.equals(prefix)
                && !target.startsWith(prefix + "/")) {
            target = prefix + target;
        }
        // Treat a reverse proxy prefix as a directory even if the saved address omits its final
        // slash.
        HttpUrl baseDir =
                base.encodedPath().endsWith("/")
                        ? base
                        : base.newBuilder().addPathSegment("").build();
        HttpUrl endpoint = baseDir.resolve(target);
        if (endpoint == null || !sameOrigin(base, endpoint))
            throw new IOException("Invalid stream address.");
        return endpoint.newBuilder().setQueryParameter("api_key", session.token).build();
    }

    static String nativeHostHeader(HttpUrl original, HttpUrl resolved) {
        if (original.host().equals(resolved.host())) return "";
        String host = original.host();
        if (host.indexOf(',') >= 0 || host.indexOf('\r') >= 0 || host.indexOf('\n') >= 0) return "";
        return original.port() == HttpUrl.defaultPort(original.scheme())
                ? host
                : host + ":" + original.port();
    }

    static String pickPlaybackHost(List<InetAddress> addresses) throws IOException {
        for (InetAddress address : addresses) {
            if (address instanceof Inet6Address && address.isLinkLocalAddress()) continue;
            String host = address.getHostAddress();
            if (host.indexOf('%') < 0) return host;
        }
        throw new IOException("No usable stream address.");
    }

    static HttpUrl nativePlaybackUrl(HttpUrl endpoint) throws IOException {
        // Native playback uses platform DNS. Resolve HTTP .local hosts through our mDNS
        // resolver; keep HTTPS hostnames intact for certificate verification.
        if (endpoint.scheme().equals("http")
                && (endpoint.host().endsWith(".local") || endpoint.host().endsWith(".local."))) {
            endpoint =
                    endpoint.newBuilder()
                            .host(pickPlaybackHost(HTTP.dns().lookup(endpoint.host())))
                            .build();
        }
        return endpoint;
    }

    private JSONObject request(HttpUrl endpoint, String method, JSONObject body)
            throws IOException {
        return request(HTTP, endpoint, method, body, lifetime);
    }

    private JSONObject request(
            OkHttpClient client, HttpUrl endpoint, String method, JSONObject body, Cancel cancel)
            throws IOException {
        if (cancel != null && cancel.isCanceled()) throw new IOException("Canceled");
        RequestBody data =
                body != null
                        ? RequestBody.create(body.toString(), JSON)
                        : method.equals("POST") ? EMPTY : null;
        Request req =
                new Request.Builder()
                        .url(endpoint)
                        .header("Authorization", authorization())
                        .method(method, data)
                        .build();
        Call call = client.newCall(req);
        try {
            if (cancel != null) cancel.attach(call);
            try (Response response = call.execute()) {
                if (!response.isSuccessful()) throw new HttpFailure(response.code());
                String raw = response.body() == null ? "" : response.body().string();
                return raw.isBlank() ? new JSONObject() : new JSONObject(raw);
            } catch (JSONException malformed) {
                throw new IOException("Jellyfin returned an invalid response.");
            }
        } finally {
            if (cancel != null) cancel.clear(call);
        }
    }

    static Session login(String server, String user, String password, String device)
            throws IOException, JSONException {
        return login(server, user, password, device, null);
    }

    static Session login(String server, String user, String password, String device, Cancel cancel)
            throws IOException, JSONException {
        Jellyfin client = signInClient(server, device);
        return client.authenticate(
                "Users/AuthenticateByName",
                new JSONObject().put("Username", user).put("Pw", password),
                cancel);
    }

    static Jellyfin signInClient(String server, String device) {
        return new Jellyfin(new Session(server, "", "", device));
    }

    QuickConnect startQuickConnect() throws IOException, JSONException {
        return startQuickConnect(lifetime);
    }

    QuickConnect startQuickConnect(Cancel cancel) throws IOException, JSONException {
        JSONObject result =
                request(HTTP, url("QuickConnect/Initiate").build(), "POST", null, cancel);
        String code = result.getString("Code"), secret = result.getString("Secret");
        if (code.isBlank() || secret.isBlank())
            throw new IOException("Jellyfin returned an incomplete Quick Connect request.");
        return new QuickConnect(code, secret);
    }

    boolean quickConnectAuthorized(QuickConnect attempt) throws IOException {
        return quickConnectAuthorized(attempt, lifetime);
    }

    boolean quickConnectAuthorized(QuickConnect attempt, Cancel cancel) throws IOException {
        return request(
                        HTTP,
                        url("QuickConnect/Connect")
                                .addQueryParameter("secret", attempt.secret())
                                .build(),
                        "GET",
                        null,
                        cancel)
                .optBoolean("Authenticated");
    }

    Session finishQuickConnect(QuickConnect attempt) throws IOException, JSONException {
        return finishQuickConnect(attempt, lifetime);
    }

    Session finishQuickConnect(QuickConnect attempt, Cancel cancel)
            throws IOException, JSONException {
        return authenticate(
                "Users/AuthenticateWithQuickConnect",
                new JSONObject().put("Secret", attempt.secret()),
                cancel);
    }

    private Session authenticate(String endpoint, JSONObject body, Cancel cancel)
            throws IOException, JSONException {
        JSONObject result = request(HTTP, url(endpoint).build(), "POST", body, cancel);
        String token = result.getString("AccessToken");
        JSONObject user = result.getJSONObject("User");
        String userId = user.getString("Id");
        if (token.isBlank() || userId.isBlank())
            throw new IOException("Jellyfin returned an incomplete sign-in.");
        String userName = str(user, "Name");
        if (userName.isBlank()) userName = userId;
        return new Session(
                base.toString(), token, userId, session.device(), userName, "", "", false);
    }

    private static boolean adultGroup(JSONArray labels) {
        if (labels != null)
            for (int i = 0; i < labels.length(); i++) {
                if (Channels.adultGroup(labels.optString(i))) return true;
            }
        return false;
    }

    public Page channels(int start) throws IOException {
        int limit = 256;
        JSONObject result =
                request(
                        url("LiveTv/Channels")
                                .addQueryParameter("fields", "Genres,Tags")
                                .addQueryParameter("userId", session.user)
                                .addQueryParameter("startIndex", "" + start)
                                .addQueryParameter("limit", "" + limit)
                                .addQueryParameter("enableImages", "false")
                                .addQueryParameter("addCurrentProgram", "false")
                                .addQueryParameter("enableUserData", "true")
                                .addQueryParameter("sortBy", "SortName")
                                .build(),
                        "GET",
                        null);
        JSONArray items = result.optJSONArray("Items");
        if (items == null) throw new IOException("Jellyfin returned an invalid channel page.");
        List<Channels.Channel> channels = new ArrayList<>(items.length());
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null || str(item, "Id").isBlank())
                throw new IOException("Jellyfin returned a channel without an ID.");
            JSONObject userData = item.optJSONObject("UserData");
            String name = str(item, "Name");
            List<String> groups = new ArrayList<>();
            JSONArray genres = item.optJSONArray("Genres");
            if (genres != null)
                for (int g = 0; g < genres.length(); g++) {
                    if (genres.opt(g) instanceof String genre
                            && !genre.isBlank()
                            && !groups.contains(genre.trim())) groups.add(genre.trim());
                }
            channels.add(
                    new Channels.Channel(
                            str(item, "Id"),
                            name.isBlank() ? "Untitled channel" : name,
                            str(item, "ChannelNumber").isBlank()
                                    ? str(item, "Number")
                                    : str(item, "ChannelNumber"),
                            userData != null && userData.optBoolean("IsFavorite"),
                            adultGroup(item.optJSONArray("Genres"))
                                    || adultGroup(item.optJSONArray("Tags")),
                            groups));
        }
        int next = start + items.length();
        int total = result.optInt("TotalRecordCount", -1);
        if (items.length() == 0 && next < total)
            throw new IOException("Jellyfin returned an incomplete channel list.");
        boolean more = total >= 0 ? next < total : items.length() >= limit;
        return new Page(channels, more ? next : -1, total);
    }

    public void favorite(Channels.Channel channel, boolean value) throws IOException {
        request(
                url("Users")
                        .addPathSegment(session.user)
                        .addPathSegment("FavoriteItems")
                        .addPathSegment(channel.id())
                        .build(),
                value ? "POST" : "DELETE",
                null);
    }

    void logout() throws IOException {
        request(HTTP, url("Sessions/Logout").build(), "POST", null, null);
    }

    private HttpUrl.Builder guideQuery(long time, int hours) {
        return url("LiveTv/Programs")
                .addQueryParameter("userId", session.user)
                .addQueryParameter("minEndDate", Instant.ofEpochMilli(time).toString())
                .addQueryParameter(
                        "maxStartDate", Instant.ofEpochMilli(time + hours * 3_600_000L).toString())
                .addQueryParameter("enableImages", "false")
                .addQueryParameter("enableUserData", "false")
                .addQueryParameter("enableTotalRecordCount", "false");
    }

    private static JSONArray guideItems(JSONObject page) throws IOException {
        JSONArray items = page.optJSONArray("Items");
        if (items == null) throw new IOException("Jellyfin returned an invalid guide response.");
        return items;
    }

    public boolean hasGuide(long time, int hours) throws IOException {
        JSONArray items =
                guideItems(
                        request(
                                guideQuery(time, hours).addQueryParameter("limit", "1").build(),
                                "GET",
                                null));
        return items.length() != 0;
    }

    public Map<String, List<Channels.Program>> programs(List<String> ids, long time, int hours)
            throws IOException {
        Map<String, List<Channels.Program>> programs = new HashMap<>();
        for (String id : ids) programs.put(id, new ArrayList<>());
        if (ids.isEmpty()) return programs;
        int pageSize = 160;
        int start = 0;
        String lastBoundary = null;
        while (true) {
            JSONObject page =
                    request(
                            guideQuery(time, hours)
                                    .setQueryParameter("enableTotalRecordCount", "true")
                                    .addQueryParameter("channelIds", String.join(",", ids))
                                    .addQueryParameter("sortBy", "StartDate")
                                    .addQueryParameter("sortOrder", "Ascending")
                                    .addQueryParameter("startIndex", Integer.toString(start))
                                    .addQueryParameter("limit", Integer.toString(pageSize))
                                    .build(),
                            "GET",
                            null);
            JSONArray items = guideItems(page);
            if (items.length() == 0) break;
            String boundary = items.optString(items.length() - 1);
            if (boundary.equals(lastBoundary))
                throw new IOException("Jellyfin repeated a guide page.");
            lastBoundary = boundary;
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.optJSONObject(i);
                if (item == null) continue;
                List<Channels.Program> row = programs.get(str(item, "ChannelId"));
                long begin = Channels.timestamp(str(item, "StartDate"));
                long end = Channels.timestamp(str(item, "EndDate"));
                if (row != null && begin >= 0 && end > begin) {
                    row.add(
                            new Channels.Program(
                                    str(item, "Name"), begin, end, str(item, "Overview").trim()));
                }
            }
            start += items.length();
            int total = page.optInt("TotalRecordCount", -1);
            if (total > 0 ? start >= total : items.length() < pageSize) break;
        }
        programs.replaceAll((id, row) -> Channels.sortedPrograms(row));
        return programs;
    }

    public Stream open(
            Channels.Channel channel, boolean fallback, boolean inset, boolean recovering)
            throws IOException, JSONException {
        int bitrate = fallback ? (inset ? 2_000_000 : 6_000_000) : 200_000_000;
        int audioChannels = fallback ? 2 : 8;
        JSONObject hls =
                new JSONObject()
                        .put("Type", "Video")
                        .put("Container", "ts")
                        .put("Protocol", "hls")
                        .put("Context", "Streaming")
                        .put("VideoCodec", fallback ? "h264" : "h264,hevc,mpeg2video")
                        .put("AudioCodec", fallback ? "aac" : "aac,ac3,eac3,mp3,mp2")
                        .put("MaxAudioChannels", Integer.toString(audioChannels))
                        .put("MinSegments", 2);
        // Let Jellyfin own the provider connection and negotiate HLS, including stream copy.
        JSONObject body =
                new JSONObject()
                        .put("UserId", session.user)
                        .put("AutoOpenLiveStream", true)
                        .put("EnableDirectPlay", false)
                        .put("EnableDirectStream", true)
                        .put("EnableTranscoding", fallback)
                        .put("AllowVideoStreamCopy", !fallback)
                        .put("AllowAudioStreamCopy", !fallback)
                        .put("MaxStreamingBitrate", bitrate)
                        .put("MaxAudioChannels", audioChannels)
                        .put(
                                "DeviceProfile",
                                new JSONObject()
                                        .put("Name", "TippyTV")
                                        .put("MaxStreamingBitrate", bitrate)
                                        .put("TranscodingProfiles", new JSONArray().put(hls)));
        JSONObject result =
                request(
                        url("Items")
                                .addPathSegment(channel.id())
                                .addPathSegment("PlaybackInfo")
                                .build(),
                        "POST",
                        body);
        JSONArray sources = result.optJSONArray("MediaSources");
        JSONObject source = sources == null ? null : sources.optJSONObject(0);
        if (source == null) throw new NoCompatibleStream();
        String liveId = str(source, "LiveStreamId");
        String playId = str(result, "PlaySessionId");
        try {
            String address = str(source, "TranscodingUrl");
            if (address.isBlank()) throw new NoCompatibleStream();
            HttpUrl original = playbackUrl(address);
            HttpUrl resolved = nativePlaybackUrl(original);
            return new Stream(
                    resolved, liveId, playId, fallback, nativeHostHeader(original, resolved));
        } catch (IOException | IllegalArgumentException invalid) {
            close(new Stream(base, liveId, playId, fallback));
            if (invalid instanceof IOException io) throw io;
            throw new IOException("Invalid stream address.", invalid);
        }
    }

    public void close(Stream stream) {
        if (!stream.playId.isBlank()) {
            try {
                request(
                        CLOSE_HTTP,
                        url("Videos/ActiveEncodings")
                                .addQueryParameter("deviceId", session.device)
                                .addQueryParameter("playSessionId", stream.playId)
                                .build(),
                        "DELETE",
                        null,
                        null);
            } catch (IOException ignored) {
                /* Remuxer or encoder may already have stopped. */
            }
        }
        if (!stream.liveId.isBlank()) {
            try {
                request(
                        CLOSE_HTTP,
                        url("LiveStreams/Close")
                                .addQueryParameter("liveStreamId", stream.liveId)
                                .build(),
                        "POST",
                        null,
                        null);
            } catch (IOException ignored) {
                /* Server can expire a disconnected tuner. */
            }
        }
    }

    private static String str(JSONObject item, String key) {
        return item.isNull(key) ? "" : item.optString(key, "");
    }
}
