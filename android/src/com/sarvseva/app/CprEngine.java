package com.sarvseva.app;

import android.content.Context;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.speech.tts.TextToSpeech;

import java.util.Locale;

/**
 * The 30:2 count, kept where Android cannot throttle it.
 *
 * The WebView metronome stops the moment the screen sleeps or the app goes to
 * the background, which is most of a real resuscitation. This engine runs the
 * same count off a Handler driven by uptime, inside a foreground service, so
 * the beat, the spoken numbers and the two-breath pause survive a dark screen.
 * The page still owns the words on screen; this owns the clock and the sound.
 */
final class CprEngine {

    interface Listener {
        void onBeat(int beat, int cycle);
        void onBreath(int cycle);
        void onResumed();
        void onStopped();
    }

    static final long BEAT_MS = 60000L / 110L;
    static final long BREATH_MS = 6000L;

    private static final String[] NUMBERS_EN = {
            "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
            "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen",
            "eighteen", "nineteen", "twenty", "twenty-one", "twenty-two", "twenty-three",
            "twenty-four", "twenty-five", "twenty-six", "twenty-seven", "twenty-eight",
            "twenty-nine", "thirty"
    };
    private static final String[] NUMBERS_HI = {
            "एक", "दो", "तीन", "चार", "पाँच", "छह", "सात", "आठ", "नौ", "दस",
            "ग्यारह", "बारह", "तेरह", "चौदह", "पंद्रह", "सोलह", "सत्रह", "अठारह", "उन्नीस", "बीस",
            "इक्कीस", "बाईस", "तेईस", "चौबीस", "पच्चीस", "छब्बीस", "सत्ताईस", "अट्ठाईस",
            "उनतीस", "तीस"
    };

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Listener listener;
    private ToneGenerator tones;
    private TextToSpeech tts;
    private boolean speaking = false;
    private String locale = "en";

    private boolean running = false;
    private boolean paused = false;
    private int beat = 0;
    private int cycle = 1;
    private long nextBeatAt = 0;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!running || paused) return;
            long now = SystemClock.uptimeMillis();
            if (now < nextBeatAt) {
                handler.postDelayed(this, nextBeatAt - now);
                return;
            }
            advance();
            // Schedule against the start stamp so a slow frame cannot make the
            // rate drift; skip ahead if we ever fall far behind.
            nextBeatAt += BEAT_MS;
            long delay = nextBeatAt - SystemClock.uptimeMillis();
            if (delay < 0) {
                nextBeatAt = SystemClock.uptimeMillis();
                delay = 0;
            }
            handler.postDelayed(this, delay);
        }
    };

    private final Runnable resumeTask = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            paused = false;
            if (listener != null) listener.onResumed();
            nextBeatAt = SystemClock.uptimeMillis();
            handler.post(tick);
        }
    };

    CprEngine(Context context, Listener listener) {
        this.listener = listener;
        try {
            tones = new ToneGenerator(AudioManager.STREAM_MUSIC, 90);
        } catch (Throwable ignored) {
            tones = null;
        }
        try {
            tts = new TextToSpeech(context.getApplicationContext(), status -> {
                if (tts == null) return;
                if (status != TextToSpeech.SUCCESS) {
                    android.util.Log.w("SarvSeva", "no speech engine; the count stays audible");
                    return;
                }
                Locale want = "hi".equals(locale) ? new Locale("hi", "IN") : new Locale("en", "IN");
                try {
                    if (tts.isLanguageAvailable(want) >= TextToSpeech.LANG_AVAILABLE) {
                        tts.setLanguage(want);
                    } else {
                        tts.setLanguage(Locale.US);
                    }
                    speaking = true;
                } catch (Throwable err) {
                    speaking = false;
                }
            });
        } catch (Throwable ignored) {
            tts = null;
        }
    }

    void setLocale(String locale) {
        if (locale == null || locale.equals(this.locale)) return;
        this.locale = locale;
        if (tts != null) {
            try {
                Locale want = "hi".equals(locale) ? new Locale("hi", "IN") : new Locale("en", "IN");
                tts.setLanguage(tts.isLanguageAvailable(want) >= TextToSpeech.LANG_AVAILABLE ? want : Locale.US);
            } catch (Throwable ignored) {
                // keep whatever voice we have
            }
        }
    }

    boolean isRunning() {
        return running;
    }

    void start(String locale) {
        this.locale = locale == null ? "en" : locale;
        handler.removeCallbacksAndMessages(null);
        running = true;
        paused = false;
        beat = 0;
        cycle = 1;
        nextBeatAt = SystemClock.uptimeMillis();
        handler.post(tick);
    }

    /** The breath pause ends on a tap, or on this timeout if nobody taps. */
    void continueNow() {
        if (!running || !paused) return;
        handler.removeCallbacks(resumeTask);
        resumeTask.run();
    }

    void stop() {
        handler.removeCallbacksAndMessages(null);
        boolean was = running;
        running = false;
        paused = false;
        beat = 0;
        cycle = 1;
        if (tts != null) {
            try {
                tts.stop();
            } catch (Throwable ignored) {
                // nothing to stop
            }
        }
        if (was && listener != null) listener.onStopped();
    }

    void shutdown() {
        handler.removeCallbacksAndMessages(null);
        running = false;
        if (tones != null) {
            try {
                tones.release();
            } catch (Throwable ignored) {
                // already gone
            }
            tones = null;
        }
        if (tts != null) {
            try {
                tts.stop();
                tts.shutdown();
            } catch (Throwable ignored) {
                // already gone
            }
            tts = null;
        }
    }

    private void advance() {
        if (beat >= 30) {
            beat = 0;
            cycle += 1;
            paused = true;
            tone(ToneGenerator.TONE_PROP_BEEP2, 160);
            say("hi".equals(locale) ? "दो साँस" : "two breaths", true);
            if (listener != null) listener.onBreath(cycle);
            handler.postDelayed(resumeTask, BREATH_MS);
            return;
        }
        beat += 1;
        tone(ToneGenerator.TONE_PROP_BEEP, 50);
        String[] words = "hi".equals(locale) ? NUMBERS_HI : NUMBERS_EN;
        say(words[Math.min(beat, words.length) - 1], false);
        if (listener != null) listener.onBeat(beat, cycle);
    }

    private void tone(int type, int ms) {
        if (tones == null) return;
        try {
            tones.startTone(type, ms);
        } catch (Throwable ignored) {
            // a missing tone must never stop the count
        }
    }

    private void say(String text, boolean interrupt) {
        if (!speaking || tts == null) return;
        try {
            tts.speak(text, interrupt ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD, null, "cpr");
        } catch (Throwable ignored) {
            // speech is a bonus; the beat still carries the rhythm
        }
    }
}
