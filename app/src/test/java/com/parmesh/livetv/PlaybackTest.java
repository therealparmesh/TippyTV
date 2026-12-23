package com.parmesh.livetv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.media.AudioManager;

import org.junit.Test;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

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

    @Test
    public void shouldReopenOnResumeCoversActivePlayerAndRetryWait() {
        assertTrue(Playback.shouldReopenOnResume(true, Playback.Status.LIVE));
        assertTrue(Playback.shouldReopenOnResume(true, Playback.Status.BUFFERING));
        assertTrue(Playback.shouldReopenOnResume(false, Playback.Status.RETRY_WAIT));
        assertFalse(Playback.shouldReopenOnResume(false, Playback.Status.TUNING));
        assertFalse(Playback.shouldReopenOnResume(false, Playback.Status.PREPARING));
        assertFalse(Playback.shouldReopenOnResume(false, Playback.Status.IDLE));
    }

    @Test
    public void staleAudioFocusCallbacksAfterAbandonOrDestroyCannotCorruptState() {
        AtomicInteger requests = new AtomicInteger();
        AtomicInteger abandons = new AtomicInteger();
        AtomicLong registration = new AtomicLong();
        var focus =
                new Playback.AudioFocusState(
                        id -> {
                            registration.set(id);
                            requests.incrementAndGet();
                            return true;
                        },
                        abandons::incrementAndGet);

        // Initial grant.
        assertTrue(focus.ensure());
        assertEquals(1, requests.get());
        assertTrue(focus.ensure());
        assertEquals(1, requests.get());

        // Duck -> unduck keeps focus without re-requesting.
        assertEquals(
                Playback.AudioFocusState.Action.DUCK,
                focus.onChange(
                        registration.get(), AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK, true));
        assertTrue(focus.ducked());
        assertTrue(focus.ensure());
        assertEquals(1, requests.get());
        assertEquals(
                Playback.AudioFocusState.Action.UNDUCK,
                focus.onChange(registration.get(), AudioManager.AUDIOFOCUS_GAIN, true));
        assertFalse(focus.ducked());

        // Abandoning focus must suppress late GAIN and CAN_DUCK callbacks.
        long abandoned = registration.get();
        focus.abandon();
        assertEquals(1, abandons.get());
        assertEquals(
                Playback.AudioFocusState.Action.NONE,
                focus.onChange(registration.get(), AudioManager.AUDIOFOCUS_GAIN, false));
        assertEquals(
                Playback.AudioFocusState.Action.NONE,
                focus.onChange(
                        registration.get(),
                        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK,
                        false));
        assertFalse(focus.ducked());
        // Next playback must actually re-request focus from AudioManager.
        assertTrue(focus.ensure());
        assertEquals(2, requests.get());
        assertEquals(
                Playback.AudioFocusState.Action.NONE,
                focus.onChange(abandoned, AudioManager.AUDIOFOCUS_LOSS, true));
        assertEquals(1, abandons.get());

        // Transient loss pauses and resumes on GAIN unless cleared or abandoned.
        assertEquals(
                Playback.AudioFocusState.Action.PAUSE,
                focus.onChange(registration.get(), AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, true));
        assertEquals(
                Playback.AudioFocusState.Action.RESUME,
                focus.onChange(registration.get(), AudioManager.AUDIOFOCUS_GAIN, false));
        assertEquals(
                Playback.AudioFocusState.Action.PAUSE,
                focus.onChange(registration.get(), AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, true));
        focus.clearResume();
        assertEquals(
                Playback.AudioFocusState.Action.UNDUCK,
                focus.onChange(registration.get(), AudioManager.AUDIOFOCUS_GAIN, false));

        // Permanent loss abandons and ignores subsequent stale callbacks.
        assertEquals(
                Playback.AudioFocusState.Action.PAUSE,
                focus.onChange(registration.get(), AudioManager.AUDIOFOCUS_LOSS, true));
        assertEquals(2, abandons.get());
        assertEquals(
                Playback.AudioFocusState.Action.NONE,
                focus.onChange(registration.get(), AudioManager.AUDIOFOCUS_GAIN, false));

        // Destroyed focus controller rejects new requests and ignores callbacks.
        assertTrue(focus.ensure());
        focus.markDestroyed();
        assertFalse(focus.ensure());
        assertEquals(
                Playback.AudioFocusState.Action.NONE,
                focus.onChange(registration.get(), AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, true));
    }
}
