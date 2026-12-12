package com.parmesh.livetv;

/** Track rendered frames for video and the audio clock for radio. */
final class PlaybackProgress {
    // Startup allows the network timeout and retries to finish; an established
    // picture gets a shorter grace period before reopening at the live edge.
    private static final long STARTUP_TIMEOUT_MS = 90_000;
    private static final long STALL_TIMEOUT_MS = 30_000;
    private long lastProgressAt;
    private double lastPosition = Double.NaN;
    private boolean advanced;
    private boolean video;

    PlaybackProgress(long now) {
        lastProgressAt = now;
    }

    boolean started() {
        return Double.isFinite(lastPosition);
    }

    boolean advanced() {
        return advanced;
    }

    boolean sample(long frames, double radioPosition, long now) {
        // A failed decoder can drop the video track while audio continues to advance.
        // Wait for motion before committing to video. Radio artwork can arrive before audio.
        if (frames > 1 && !Double.isFinite(radioPosition)) video = true;
        double position = video ? frames : radioPosition;
        if (!Double.isFinite(position)) return false;
        if (position != lastPosition) {
            if (Double.isFinite(lastPosition)) advanced = true;
            lastPosition = position;
            lastProgressAt = now;
        }
        return true;
    }

    boolean stalled(long now, boolean paused) {
        if (paused) lastProgressAt = now;
        return now - lastProgressAt >= (started() ? STALL_TIMEOUT_MS : STARTUP_TIMEOUT_MS);
    }
}
