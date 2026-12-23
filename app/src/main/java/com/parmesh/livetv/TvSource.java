package com.parmesh.livetv;

import okhttp3.Call;

import org.json.JSONException;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

interface TvSource {
    final class Cancel {
        private volatile boolean canceled;
        private final Set<Call> active = ConcurrentHashMap.newKeySet();

        boolean isCanceled() {
            return canceled || Thread.currentThread().isInterrupted();
        }

        void cancel() {
            canceled = true;
            for (Call call : active) {
                if (active.remove(call)) call.cancel();
            }
        }

        void attach(Call call) throws IOException {
            if (isCanceled()) {
                call.cancel();
                throw new IOException("Canceled");
            }
            active.add(call);
            if (isCanceled()) {
                active.remove(call);
                call.cancel();
                throw new IOException("Canceled");
            }
        }

        void clear(Call call) {
            active.remove(call);
        }
    }

    /** nextStart is -1 on the last page. total is -1 when the source omits the count. */
    record Page(List<Channels.Channel> channels, int nextStart, int total) {}

    Page channels(int start) throws IOException;

    void favorite(Channels.Channel channel, boolean value) throws IOException;

    boolean hasGuide(long time, int hours) throws IOException;

    Map<String, List<Channels.Program>> programs(List<String> ids, long time, int hours)
            throws IOException;

    Jellyfin.Stream open(
            Channels.Channel channel, boolean fallback, boolean inset, boolean recovering)
            throws IOException, JSONException;

    void close(Jellyfin.Stream stream);

    default void cancel() {}
}
