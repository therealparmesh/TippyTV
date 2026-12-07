package com.parmesh.livetv;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class PlaybackTest {
    @Test
    public void retryScheduleStopsGrowingAtThirtySeconds() {
        long delay = 0;
        for (long expected : new long[] {2_500, 5_000, 10_000, 15_000, 30_000, 30_000}) {
            delay = Playback.nextRetryDelay(delay);
            assertEquals(expected, delay);
        }
    }

    @Test
    public void frameRateNormalizationAcceptsBroadcastRatesAndRejectsOutliers() {
        assertEquals(23.976f, MpvView.normalizeFrameRate(23.976), 0.001f);
        assertEquals(25f, MpvView.normalizeFrameRate(25.0), 0.001f);
        assertEquals(29.97f, MpvView.normalizeFrameRate(29.97), 0.001f);
        assertEquals(50f, MpvView.normalizeFrameRate(50.0), 0.001f);
        assertEquals(59.94f, MpvView.normalizeFrameRate(59.94), 0.001f);
        assertEquals(60f, MpvView.normalizeFrameRate(60.0), 0.001f);
        assertEquals(120f, MpvView.normalizeFrameRate(120.0), 0.001f);
        assertEquals(0f, MpvView.normalizeFrameRate(0.0), 0.001f);
        assertEquals(0f, MpvView.normalizeFrameRate(-25.0), 0.001f);
        assertEquals(0f, MpvView.normalizeFrameRate(10.0), 0.001f);
        assertEquals(0f, MpvView.normalizeFrameRate(1000.0), 0.001f);
        assertEquals(0f, MpvView.normalizeFrameRate(90_000.0), 0.001f);
        assertEquals(0f, MpvView.normalizeFrameRate(Double.NaN), 0.001f);
        assertEquals(0f, MpvView.normalizeFrameRate(Double.POSITIVE_INFINITY), 0.001f);
    }
}
