package com.parmesh.livetv;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PlaybackProgressTest {
    @Test
    public void startupHasABoundedGracePeriod() {
        PlaybackProgress progress = new PlaybackProgress(0);
        assertFalse(progress.stalled(35_000, false));
        assertFalse(progress.started());
        assertTrue(progress.stalled(90_000, false));
        assertFalse(progress.stalled(120_000, true));
        assertFalse(progress.stalled(120_001, false));
        assertFalse(progress.sample(0, Double.NaN, 120_001));
        assertTrue(progress.sample(0, 0, 120_002));
        assertTrue(progress.started());
        assertFalse(progress.stalled(120_003, false));
    }

    @Test
    public void continuedAudioAfterVideoLossDoesNotMaskStall() {
        PlaybackProgress progress = new PlaybackProgress(0);
        progress.sample(100, Double.NaN, 0);
        for (int now = 5_000; now < 30_000; now += 5_000) {
            progress.sample(100, now / 1000.0, now);
            assertFalse(progress.stalled(now, false));
        }
        assertTrue(progress.stalled(30_000, false));
    }

    @Test
    public void radioWithStaticArtworkUsesTheAudioClock() {
        PlaybackProgress progress = new PlaybackProgress(0);
        progress.sample(1, Double.NaN, 0);
        assertTrue(progress.sample(1, 0, 500));
        assertTrue(progress.sample(1, 25, 25_000));
        assertTrue(progress.advanced());
        assertFalse(progress.stalled(30_000, false));
    }

    @Test
    public void progressingFramesAndPausePreventRecovery() {
        PlaybackProgress progress = new PlaybackProgress(0);
        assertFalse(progress.advanced());
        progress.sample(100, Double.NaN, 0);
        assertFalse(progress.advanced());
        progress.sample(100, Double.NaN, 500);
        assertFalse(progress.advanced());
        progress.sample(200, Double.NaN, 25_000);
        assertTrue(progress.advanced());
        assertFalse(progress.stalled(30_000, false));
        assertFalse(progress.stalled(90_000, true));
        assertFalse(progress.stalled(95_000, false));
        assertTrue(progress.stalled(120_000, false));
        progress.sample(0, Double.NaN, 120_001); // A reset frame counter is valid progress.
        assertFalse(progress.stalled(120_002, false));
    }
}
