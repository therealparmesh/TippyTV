package com.parmesh.livetv;

import android.content.Context;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import androidx.media.AudioAttributesCompat;
import androidx.media.AudioFocusRequestCompat;
import androidx.media.AudioManagerCompat;

import java.io.IOException;
import java.io.PrintWriter;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongPredicate;

final class Playback {
    private static final long STATUS_POLL_MS = 500;
    private static final long MAX_RETRY_MS = 30_000;
    private static final long STABLE_PLAYBACK_MS = 15_000;
    private static final long[] RETRY_DELAYS_MS = {2_500, 5_000, 10_000, 15_000, MAX_RETRY_MS};

    enum Status {
        IDLE(0),
        TUNING(R.string.tuning),
        COMPATIBLE(R.string.trying_compatible),
        PREPARING(R.string.preparing_playback),
        WAITING_VIDEO(R.string.waiting_video),
        BUFFERING(R.string.buffering),
        RETRY_WAIT(R.string.waiting_reconnect),
        RECONNECTING(R.string.reconnecting),
        LIVE(R.string.live),
        LIVE_COMPATIBLE(R.string.live_compatible),
        PAUSED(R.string.paused),
        TUNE_FAILED(R.string.tune_failed),
        STREAM_FAILED(R.string.stream_failed);

        final int label;

        Status(int label) {
            this.label = label;
        }

        boolean live() {
            return this == LIVE || this == LIVE_COMPATIBLE;
        }

        boolean failed() {
            return this == TUNE_FAILED || this == STREAM_FAILED;
        }
    }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Context context;
    private final Runnable swapped;
    private final AudioManager audio;
    private AudioFocusRequestCompat audioFocus;
    private final AudioFocusState focus;
    private boolean fullscreen;
    private boolean destroyed;
    private final Runnable changed;
    private Slot primary;
    private Slot secondary;

    static final class AudioFocusState {
        enum Action {
            NONE,
            RESUME,
            PAUSE,
            DUCK,
            UNDUCK
        }

        private final LongPredicate requestFocus;
        private final Runnable abandonFocus;
        private long generation;
        private boolean requested;
        private boolean hasFocus;
        private boolean ducked;
        private boolean resumeOnGain;
        private boolean destroyed;

        AudioFocusState(LongPredicate requestFocus, Runnable abandonFocus) {
            this.requestFocus = requestFocus;
            this.abandonFocus = abandonFocus;
        }

        boolean ducked() {
            return ducked;
        }

        void clearResume() {
            resumeOnGain = false;
        }

        boolean ensure() {
            if (destroyed) return false;
            if (hasFocus) return true;
            boolean granted = requestFocus.test(generation);
            if (granted) {
                requested = true;
                hasFocus = true;
                ducked = false;
            }
            return granted;
        }

        void abandon() {
            if (!requested) return;
            generation++;
            requested = false;
            hasFocus = false;
            ducked = false;
            resumeOnGain = false;
            abandonFocus.run();
        }

        void markDestroyed() {
            destroyed = true;
            requested = false;
            hasFocus = false;
            ducked = false;
            resumeOnGain = false;
        }

        Action onChange(long request, int change, boolean currentlyPlaying) {
            if (destroyed || !requested || request != generation) return Action.NONE;
            if (change == AudioManager.AUDIOFOCUS_GAIN) {
                hasFocus = true;
                ducked = false;
                boolean resume = resumeOnGain;
                resumeOnGain = false;
                return resume ? Action.RESUME : Action.UNDUCK;
            }
            if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
                    || change == AudioManager.AUDIOFOCUS_LOSS) {
                if (change == AudioManager.AUDIOFOCUS_LOSS) {
                    abandon();
                } else {
                    resumeOnGain = currentlyPlaying || resumeOnGain;
                    hasFocus = false;
                    ducked = false;
                }
                return Action.PAUSE;
            }
            if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
                ducked = true;
                return Action.DUCK;
            }
            return Action.NONE;
        }
    }

    private final class Slot {
        final MpvView surface;

        Slot(MpvView surface) {
            this.surface = surface;
        }

        final ExecutorService tuner = Executors.newSingleThreadExecutor();
        volatile long generation;
        TvSource api;
        Jellyfin.Stream stream;
        volatile MpvPlayer player;
        Channels.Channel channel;
        Status status = Status.IDLE;
        boolean fallback;
        boolean refreshPlaylistOnRetry;
        boolean hasPlayed;
        boolean playWhenReady = true;
        long reconnectDelay;
        long statusSince;
        long retryAt;
        Runnable progressCheck;
        final Runnable reconnect = () -> request(this, api, channel, fallback, true);

        boolean active() {
            return channel != null && !status.failed();
        }
    }

    Playback(
            Context context,
            MpvView mainView,
            MpvView insetView,
            Runnable changed,
            Runnable swapped) {
        this.context = context.getApplicationContext();
        this.swapped = swapped;
        audio = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        focus = new AudioFocusState(this::requestFocus, this::releaseFocus);
        primary = new Slot(mainView);
        secondary = new Slot(insetView);
        this.changed = changed;
    }

    private boolean requestFocus(long generation) {
        if (audioFocus == null) {
            audioFocus =
                    new AudioFocusRequestCompat.Builder(AudioManagerCompat.AUDIOFOCUS_GAIN)
                            .setAudioAttributes(
                                    new AudioAttributesCompat.Builder()
                                            .setUsage(AudioAttributesCompat.USAGE_MEDIA)
                                            .setContentType(
                                                    AudioAttributesCompat.CONTENT_TYPE_MOVIE)
                                            .build())
                            .setOnAudioFocusChangeListener(
                                    change -> audioFocusChanged(generation, change))
                            .build();
        }
        return AudioManagerCompat.requestAudioFocus(audio, audioFocus)
                == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    }

    private void releaseFocus() {
        AudioManagerCompat.abandonAudioFocusRequest(audio, audioFocus);
        audioFocus = null;
    }

    private void audioFocusChanged(long generation, int change) {
        if (destroyed) return;
        switch (focus.onChange(generation, change, primary.playWhenReady)) {
            case RESUME -> {
                setPlaying(true);
                configure(primary);
            }
            case UNDUCK -> configure(primary);
            case PAUSE -> {
                primary.playWhenReady = false;
                if (primary.player != null) primary.player.setPaused(true);
                updateRecovery(primary);
                changed.run();
            }
            case DUCK -> {
                if (primary.player != null) primary.player.volume(20);
            }
            case NONE -> {}
        }
    }

    void setFullscreen(boolean fullscreen) {
        if (destroyed || this.fullscreen == fullscreen) return;
        this.fullscreen = fullscreen;
        primary.surface.frameRate(
                primary.player != null
                        ? targetFrameRate(fullscreen, true, primary.player.fps())
                        : 0);
    }

    Channels.Channel primary() {
        return primary.channel;
    }

    Channels.Channel secondary() {
        return secondary.channel;
    }

    Status primaryStatus() {
        return status(primary);
    }

    Status secondaryStatus() {
        return status(secondary);
    }

    private Status status(Slot slot) {
        return slot.active() && !slot.playWhenReady ? Status.PAUSED : slot.status;
    }

    String primaryDetail() {
        return detail(primary);
    }

    String secondaryDetail() {
        return detail(secondary);
    }

    private String detail(Slot slot) {
        Status status = status(slot);
        if (status == Status.IDLE) return "";
        long now = SystemClock.elapsedRealtime();
        if (status == Status.RETRY_WAIT)
            return context.getString(
                    R.string.retry_countdown, Math.max(0, slot.retryAt - now) / 1000.0);
        if (status.live() || status.failed() || status == Status.PAUSED)
            return context.getString(status.label);
        long elapsed = Math.max(0, now - slot.statusSince) / 1000;
        if (status == Status.BUFFERING && slot.player != null) {
            double buffered = slot.player.buffered();
            if (Double.isFinite(buffered) && buffered >= 0)
                return context.getString(R.string.buffering_detail, buffered, elapsed);
        }
        return context.getString(
                R.string.loading_elapsed, context.getString(status.label), elapsed);
    }

    boolean canPause() {
        return primary.active();
    }

    void setPlaying(boolean playing) {
        if (destroyed || !canPause()) return;
        focus.clearResume();
        if (playing && !focus.ensure()) return;
        boolean wasPlaying = primary.playWhenReady;
        primary.playWhenReady = playing;
        if (playing && !wasPlaying && primary.player != null) {
            // Reopen at the live edge rather than replaying data buffered before pause.
            request(primary, primary.api, primary.channel, primary.fallback);
        } else {
            if (!playing && primary.player != null) primary.player.setPaused(true);
            updateRecovery(primary);
            changed.run();
        }
        if (!playing) focus.abandon();
    }

    boolean hasVideo() {
        return (primary.active() && primary.playWhenReady)
                || (secondary.active() && secondary.playWhenReady);
    }

    boolean primaryFallback() {
        return primary.fallback;
    }

    boolean secondaryFallback() {
        return secondary.fallback;
    }

    void retry(boolean inset) {
        if (destroyed) return;
        Slot slot = inset ? secondary : primary;
        if (slot.api == null || slot.channel == null) return;
        if (!inset) focus.clearResume();
        slot.playWhenReady = true;
        request(slot, slot.api, slot.channel, slot.fallback);
    }

    void tune(TvSource api, Channels.Channel channel, boolean inset) {
        tune(api, channel, inset, false, false);
    }

    void tune(
            TvSource api,
            Channels.Channel channel,
            boolean inset,
            boolean paused,
            boolean fallback) {
        if (destroyed) return;
        Slot target = inset ? secondary : primary;
        Slot other = inset ? primary : secondary;
        if (other.channel != null && other.channel.id().equals(channel.id())) {
            if (other.active()) {
                if (!inset) swap();
                return;
            }
            if (inset) {
                tune(api, channel, false, paused, fallback);
                return;
            }
            stop(other);
        }
        if (target.active()
                && target.channel.id().equals(channel.id())
                && target.fallback == fallback) {
            if (!target.playWhenReady && !paused) {
                if (target == primary) {
                    setPlaying(true);
                } else {
                    target.playWhenReady = true;
                    if (target.player != null) {
                        request(target, target.api, target.channel, target.fallback);
                    } else {
                        updateRecovery(target);
                        changed.run();
                    }
                }
            }
            return;
        }
        if (!inset) focus.clearResume();
        target.playWhenReady = !paused;
        request(target, api, channel, fallback);
    }

    void tuneCompatible(TvSource api, Channels.Channel channel) {
        if (destroyed) return;
        if (secondary.channel != null && secondary.channel.id().equals(channel.id()))
            stop(secondary);
        focus.clearResume();
        primary.playWhenReady = true;
        request(primary, api, channel, true);
    }

    private void request(Slot slot, TvSource api, Channels.Channel channel, boolean fallback) {
        request(slot, api, channel, fallback, false);
    }

    private void request(
            Slot slot,
            TvSource api,
            Channels.Channel channel,
            boolean fallback,
            boolean recovering) {
        if (destroyed) return;
        long generation = ++slot.generation;
        slot.statusSince = SystemClock.elapsedRealtime();
        if (!recovering) {
            slot.reconnectDelay = 0;
            slot.refreshPlaylistOnRetry = false;
            slot.hasPlayed = false;
        }
        boolean refreshSource =
                recovering && (!(api instanceof PlaylistSource) || slot.refreshPlaylistOnRetry);
        detach(slot);
        slot.api = api;
        slot.channel = channel;
        slot.fallback = fallback;
        slot.status =
                recovering ? Status.RECONNECTING : fallback ? Status.COMPATIBLE : Status.TUNING;
        changed.run();
        boolean small = slot == secondary;
        slot.tuner.execute(
                () -> {
                    if (slot.generation != generation) return;
                    Jellyfin.Stream opened;
                    try {
                        opened = api.open(channel, fallback, small, refreshSource);
                    } catch (Exception error) {
                        ui.post(
                                () -> {
                                    if (slot.generation != generation) return;
                                    if (!fallback && error instanceof Jellyfin.NoCompatibleStream) {
                                        request(slot, api, channel, true, recovering);
                                    } else if (recovering
                                            && error instanceof IOException
                                            && !(error instanceof Jellyfin.NoCompatibleStream)
                                            && (!(error instanceof Jellyfin.HttpFailure http)
                                                    || http.status == 408
                                                    || http.status == 429
                                                    || http.status >= 500)) {
                                        reconnectLater(slot, MAX_RETRY_MS);
                                    } else {
                                        slot.status = Status.TUNE_FAILED;
                                        if (slot == primary) focus.abandon();
                                        changed.run();
                                    }
                                });
                        return;
                    }
                    if (slot.generation != generation) {
                        api.close(opened);
                        return;
                    }
                    ui.post(
                            () -> {
                                if (slot.generation != generation) {
                                    slot.tuner.execute(() -> api.close(opened));
                                    return;
                                }
                                try {
                                    start(slot, opened, generation);
                                } catch (RuntimeException error) {
                                    streamFailed(slot);
                                }
                            });
                });
    }

    private void start(Slot slot, Jellyfin.Stream stream, long generation) {
        slot.stream = stream;
        slot.status = Status.PREPARING;
        slot.statusSince = SystemClock.elapsedRealtime();
        changed.run();
        slot.surface.open(target -> {
            if (slot.generation != generation) return;
            target.retain();
            boolean hasPlayed = slot.hasPlayed;
            slot.tuner.execute(() -> {
                MpvPlayer opened;
                try {
                    opened = new MpvPlayer(context, target, stream, hasPlayed);
                } catch (IOException | RuntimeException | LinkageError error) {
                    target.release();
                    Log.e("TippyMpv", "Player initialization failed", error);
                    ui.post(() -> {
                        if (slot.generation == generation) streamFailed(slot);
                    });
                    return;
                }
                boolean stale;
                synchronized (slot) {
                    stale = slot.generation != generation;
                    if (!stale) slot.player = opened;
                }
                if (stale) {
                    opened.close();
                    return;
                }
                ui.post(() -> monitor(slot, opened, generation, stream.compatible()));
            });
        });
    }

    private void monitor(Slot slot, MpvPlayer opened, long generation, boolean compatible) {
        MpvView surface = slot.surface;
        if (slot.generation != generation) return;
        if (slot == primary && slot.playWhenReady && !focus.ensure()) slot.playWhenReady = false;
        long firstFrame = surface.frames;
        configure(slot);
        opened.setPaused(!slot.playWhenReady);
        PlaybackProgress progress = new PlaybackProgress(SystemClock.elapsedRealtime());
        slot.progressCheck =
                new Runnable() {
                    @Override
                    public void run() {
                        if (slot.generation != generation) return;
                        int state = opened.state();
                        surface.aspect(opened.aspect());
                        surface.frameRate(
                                targetFrameRate(fullscreen, slot == primary, opened.fps()));
                        long now = SystemClock.elapsedRealtime();
                        double position = opened.radioPosition();
                        if (!Double.isFinite(position) && surface.frames > firstFrame)
                            position = surface.frames;
                        boolean live =
                                (state & 4) != 0
                                        && (state & 2) == 0
                                        && Double.isFinite(position);
                        if (live) progress.sample(position, now);
                        if ((state & 1) != 0) {
                            if ((state & 8) != 0) {
                                if (!slot.fallback && slot.api instanceof Jellyfin)
                                    request(slot, slot.api, slot.channel, true, false);
                                else streamFailed(slot);
                            } else {
                                // After playback, reconnect to the known URL first. Refresh
                                // the playlist only if an attempt fails before it can play.
                                slot.refreshPlaylistOnRetry =
                                        slot.api instanceof PlaylistSource && !progress.started();
                                reconnectLater(slot, 0);
                            }
                            return;
                        }
                        if (progress.stalled(now, !slot.playWhenReady)) {
                            if (progress.started()) {
                                slot.refreshPlaylistOnRetry = false;
                                request(slot, slot.api, slot.channel, slot.fallback, true);
                            } else if (slot.api instanceof PlaylistSource
                                    && !slot.refreshPlaylistOnRetry) {
                                slot.refreshPlaylistOnRetry = true;
                                reconnectLater(slot, 0);
                            } else {
                                streamFailed(slot);
                            }
                            return;
                        }
                        if (live
                                && slot.playWhenReady
                                && progress.advanced()
                                && !slot.hasPlayed) {
                            // Let mpv use the larger cushion for any subsequent underrun.
                            slot.hasPlayed = true;
                            opened.useRecoveryBuffer();
                        }
                        Status next =
                                live
                                        ? compatible ? Status.LIVE_COMPATIBLE : Status.LIVE
                                        : (state & 2) != 0 || opened.buffered() > 0
                                                ? Status.BUFFERING
                                                : Status.WAITING_VIDEO;
                        if (slot.status != next) {
                            slot.status = next;
                            slot.statusSince = now;
                            changed.run();
                        } else if (next.live()
                                && slot.reconnectDelay > 0
                                && now - slot.statusSince >= STABLE_PLAYBACK_MS) {
                            slot.reconnectDelay = 0;
                        }
                        ui.postDelayed(this, STATUS_POLL_MS);
                    }
                };
        slot.progressCheck.run();
    }

    static long nextRetryDelay(long previous) {
        for (long delay : RETRY_DELAYS_MS) if (delay > previous) return delay;
        return MAX_RETRY_MS;
    }

    static int targetVolume(boolean muted, boolean ducked) {
        return muted ? 0 : ducked ? 20 : 100;
    }

    static double targetFrameRate(boolean fullscreen, boolean primary, double fps) {
        return fullscreen && primary ? fps : 0;
    }

    private void reconnectLater(Slot slot, long delay) {
        if (destroyed || slot.status == Status.RETRY_WAIT) return;
        ++slot.generation;
        detach(slot);
        slot.reconnectDelay = Math.max(delay, nextRetryDelay(slot.reconnectDelay));
        slot.status = Status.RETRY_WAIT;
        updateRecovery(slot);
        changed.run();
    }

    private void updateRecovery(Slot slot) {
        ui.removeCallbacks(slot.reconnect);
        // Buffering alone is not a failure. Reopen after an error or end-of-stream.
        if (slot.status == Status.RETRY_WAIT && slot.playWhenReady) {
            slot.retryAt = SystemClock.elapsedRealtime() + slot.reconnectDelay;
            ui.postDelayed(slot.reconnect, slot.reconnectDelay);
        }
    }

    private void streamFailed(Slot slot) {
        ++slot.generation;
        detach(slot);
        slot.status = Status.STREAM_FAILED;
        if (slot == primary) focus.abandon();
        changed.run();
    }

    private void configure(Slot slot) {
        if (slot.player != null) {
            boolean muted = slot == secondary;
            slot.player.setMuted(muted);
            slot.player.volume(targetVolume(muted, focus.ducked()));
            slot.surface.frameRate(targetFrameRate(fullscreen, !muted, slot.player.fps()));
        } else {
            slot.surface.frameRate(0);
        }
    }

    void swap() {
        if (destroyed || secondary.channel == null) return;
        focus.clearResume();
        Slot old = primary;
        primary = secondary;
        secondary = old;
        if (secondary.active() && !secondary.playWhenReady) {
            secondary.playWhenReady = true;
            if (secondary.player != null)
                request(secondary, secondary.api, secondary.channel, secondary.fallback);
            else updateRecovery(secondary);
        }
        configure(secondary);
        swapped.run();
        if (primary.active() && primary.playWhenReady) {
            if (!focus.ensure()) setPlaying(false);
        } else {
            focus.abandon();
        }
        configure(primary);
        changed.run();
    }

    private void detach(Slot slot) {
        ui.removeCallbacks(slot.reconnect);
        if (slot.progressCheck != null) ui.removeCallbacks(slot.progressCheck);
        slot.progressCheck = null;
        slot.surface.clear();
        MpvPlayer oldPlayer;
        synchronized (slot) {
            oldPlayer = slot.player;
            slot.player = null;
        }
        if (oldPlayer != null) {
            oldPlayer.setMuted(true);
            oldPlayer.volume(0);
            // Teardown must finish before this slot opens another tuner/decoder.
            slot.tuner.execute(oldPlayer::close);
        }
        Jellyfin.Stream old = slot.stream;
        slot.stream = null;
        TvSource source = slot.api;
        if (old != null) slot.tuner.execute(() -> source.close(old));
    }

    private void stop(Slot slot) {
        ++slot.generation;
        detach(slot);
        slot.channel = null;
        slot.status = Status.IDLE;
    }

    void stopInset() {
        if (destroyed) return;
        stop(secondary);
        changed.run();
    }

    void stopAll() {
        if (destroyed) return;
        stop(primary);
        stop(secondary);
        focus.abandon();
        changed.run();
    }

    void reconcileChannels(List<Channels.Channel> channels) {
        if (destroyed || (primary.channel == null && secondary.channel == null)) return;
        reconcile(primary, channels);
        reconcile(secondary, channels);
        if (primary.channel != null) changed.run();
        else if (secondary.channel != null) swap();
        else {
            focus.abandon();
            changed.run();
        }
    }

    private void reconcile(Slot slot, List<Channels.Channel> channels) {
        if (slot.channel == null) return;
        int position = Channels.indexOf(channels, slot.channel.id());
        if (position < 0
                || slot.api instanceof PlaylistSource
                        && !slot.channel.name().equals(channels.get(position).name())) stop(slot);
        else slot.channel = channels.get(position);
    }

    void dump(PrintWriter writer) {
        for (Slot slot : List.of(primary, secondary)) {
            MpvPlayer active = slot.player;
            writer.println(
                    "TippyMPV "
                            + (slot == primary ? "main" : "inset")
                            + " status="
                            + status(slot)
                            + " generation="
                            + slot.generation
                            + " frames="
                            + slot.surface.frames
                            + (active == null ? "" : " " + active.diagnostics()));
        }
    }

    void destroy(Runnable afterClose) {
        if (destroyed) return;
        stopAll();
        destroyed = true;
        focus.markDestroyed();
        AtomicInteger remaining = new AtomicInteger(2);
        Runnable closed =
                () -> {
                    if (remaining.decrementAndGet() == 0) {
                        if (afterClose != null) afterClose.run();
                    }
                };
        closeTuner(primary, closed);
        closeTuner(secondary, closed);
    }

    private void closeTuner(Slot slot, Runnable closed) {
        // A finished open can already have posted its stream handoff to the UI.
        // Give that handoff time to queue its release before shutting down the tuner.
        slot.tuner.execute(() ->
                ui.post(() -> {
                    slot.tuner.execute(closed);
                    slot.tuner.shutdown();
                }));
    }
}
