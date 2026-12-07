package com.parmesh.livetv;

import android.content.Context;
import android.view.Surface;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;

/** One libmpv handle per picture. Creation/destruction run on the owning slot's worker. */
final class MpvPlayer {
    private static final String START_BUFFER_SECONDS = "2.5";
    private static final String RECOVERY_BUFFER_SECONDS = "5";

    static {
        System.loadLibrary("tippympv");
    }

    private static boolean initialized;
    private final long handle;
    private final MpvView.Target target;

    private static synchronized String prepare(Context context) throws IOException {
        File cert = new File(context.getFilesDir(), "mpv-ca.pem");
        if (!initialized) {
            try (InputStream input = context.getAssets().open("cacert.pem");
                    FileOutputStream output = new FileOutputStream(cert)) {
                byte[] bytes = new byte[8192];
                int count;
                while ((count = input.read(bytes)) != -1) output.write(bytes, 0, count);
            }
            environment(context.getApplicationContext());
            initialized = true;
        }
        return cert.getAbsolutePath();
    }

    MpvPlayer(Context context, MpvView.Target target, Jellyfin.Stream stream, boolean hasPlayed)
            throws IOException {
        this.target = target;
        handle =
                create(
                        target.surface,
                        stream.url().toString(),
                        "TippyTV/" + BuildConfig.VERSION_NAME,
                        prepare(context),
                        hasPlayed ? RECOVERY_BUFFER_SECONDS : START_BUFFER_SECONDS,
                        stream.hostHeader());
    }

    double aspect() {
        return aspect(handle);
    }

    double fps() {
        return fps(handle);
    }

    double radioPosition() {
        return radioPosition(handle);
    }

    double buffered() {
        return buffered(handle);
    }

    int state() {
        return poll(handle);
    }

    String diagnostics() {
        return snapshot(handle);
    }

    void setPaused(boolean paused) {
        property(handle, "pause", paused ? "yes" : "no");
    }

    void useRecoveryBuffer() {
        property(handle, "options/cache-pause-wait", RECOVERY_BUFFER_SECONDS);
    }

    void setMuted(boolean muted) {
        property(handle, "mute", muted ? "yes" : "no");
    }

    void volume(int volume) {
        property(handle, "volume", Integer.toString(volume));
    }

    void close() {
        try {
            destroy(handle);
        } finally {
            target.release();
        }
    }

    private static native void environment(Context context);

    private static native long create(
            Surface surface,
            String url,
            String agent,
            String ca,
            String bufferSeconds,
            String hostHeader);

    private static native double aspect(long handle);

    private static native double fps(long handle);

    private static native double radioPosition(long handle);

    private static native double buffered(long handle);

    private static native int poll(long handle);

    private static native String snapshot(long handle);

    private static native void property(long handle, String name, String value);

    private static native void destroy(long handle);
}
