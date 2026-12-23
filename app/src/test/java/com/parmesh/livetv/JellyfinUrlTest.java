package com.parmesh.livetv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import okhttp3.HttpUrl;

import org.junit.Test;

import java.io.IOException;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.util.List;

public class JellyfinUrlTest {
    @Test
    public void acceptsLocalHostsAndPreservesReverseProxyPaths() {
        assertEquals(
                "http://example.local:8097/",
                Jellyfin.serverUrl(" example.local:8097 ").toString());
        assertEquals(
                "/jellyfin/", Jellyfin.serverUrl("https://example.test/jellyfin/").encodedPath());
    }

    @Test
    public void rejectsCredentialsAndQueryInServerAddress() {
        assertThrows(
                IllegalArgumentException.class,
                () -> Jellyfin.serverUrl("http://user:pass@example.test"));
        assertThrows(
                IllegalArgumentException.class,
                () -> Jellyfin.serverUrl("http://example.test?token=x"));
    }

    @Test
    public void resolvesRelativePlaybackAgainstTheProxyDirectoryAndRejectsOtherOrigins()
            throws Exception {
        for (String suffix : new String[] {"/jellyfin", "/jellyfin/"}) {
            Jellyfin client =
                    new Jellyfin(
                            new Jellyfin.Session(
                                    "https://server.test:8097" + suffix,
                                    "token",
                                    "user",
                                    "device"));
            assertEquals(
                    "https://server.test:8097/jellyfin/video.ts?api_key=token",
                    client.playbackUrl("video.ts").toString());
            assertEquals(
                    "https://server.test:8097/jellyfin/videos/abc/master.m3u8?Static=false&api_key=token",
                    client.playbackUrl("/videos/abc/master.m3u8?Static=false").toString());
            assertEquals(
                    "https://server.test:8097/jellyfin/videos/abc/master.m3u8?Static=false&api_key=token",
                    client.playbackUrl("/jellyfin/videos/abc/master.m3u8?Static=false").toString());
            assertEquals(
                    "/jellyfin/jellyfin2/video.ts",
                    client.playbackUrl("/jellyfin2/video.ts").encodedPath());
            for (String remote :
                    new String[] {
                        "//provider.test/video.ts",
                        "http://server.test:8097/video.ts",
                        "https://server.test:8098/video.ts"
                    }) assertThrows(IOException.class, () -> client.playbackUrl(remote));
        }
    }

    @Test
    public void nativeHostHeaderPreservesVirtualHostWhenIpRewritten() {
        HttpUrl localDefault = HttpUrl.get("http://jellyfin.local/live.m3u8");
        HttpUrl localPort = HttpUrl.get("http://jellyfin.local:8096/live.m3u8");
        HttpUrl ipDefault = HttpUrl.get("http://10.0.0.5/live.m3u8");
        HttpUrl ipPort = HttpUrl.get("http://10.0.0.5:8096/live.m3u8");
        assertEquals("jellyfin.local", Jellyfin.nativeHostHeader(localDefault, ipDefault));
        assertEquals("jellyfin.local:8096", Jellyfin.nativeHostHeader(localPort, ipPort));
        assertEquals("", Jellyfin.nativeHostHeader(localDefault, localDefault));
    }

    @Test
    public void pickPlaybackHostSkipsScopedAndLinkLocalIpv6AndRejectsUnusableLists()
            throws Exception {
        InetAddress scopedLinkLocal =
                Inet6Address.getByAddress(
                        "server.local",
                        new byte[] {
                            (byte) 0xfe, (byte) 0x80, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1
                        },
                        1);
        InetAddress unscopedLinkLocal =
                Inet6Address.getByAddress(
                        "server.local",
                        new byte[] {
                            (byte) 0xfe, (byte) 0x80, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2
                        });
        InetAddress scopedGlobal =
                Inet6Address.getByAddress(
                        "server.local",
                        new byte[] {(byte) 0xfd, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 4},
                        2);
        InetAddress ipv4 = InetAddress.getByAddress(new byte[] {10, 0, 0, 5});
        InetAddress ula =
                Inet6Address.getByAddress(
                        new byte[] {(byte) 0xfd, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 5});

        assertEquals(
                "10.0.0.5",
                Jellyfin.pickPlaybackHost(
                        List.of(scopedLinkLocal, unscopedLinkLocal, scopedGlobal, ipv4)));
        assertEquals(
                ula.getHostAddress(),
                Jellyfin.pickPlaybackHost(List.of(scopedLinkLocal, unscopedLinkLocal, ula)));
        assertThrows(
                IOException.class,
                () ->
                        Jellyfin.pickPlaybackHost(
                                List.of(scopedLinkLocal, unscopedLinkLocal, scopedGlobal)));
        assertThrows(IOException.class, () -> Jellyfin.pickPlaybackHost(List.of()));
    }
}
