package com.yadanar.burmesekeyboard;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.media.AudioFormat;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.speech.RecognitionListener;
import android.speech.RecognitionPart;
import android.speech.RecognitionService;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.util.Log;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/**
 * Zero-API-key, zero-toggle hybrid recognizer that streams live microphone PCM audio in real time
 * to Android's built-in SpeechRecognizer (matching Gboard's 1.0x streaming cadence so utterances
 * are never truncated) and yields back to offline Raj-0.6B / Nara SAR on any error or incomplete
 * response.
 */
final class OnlineVoice {
    private static final String TAG = "BurmeseDictation";
    private static final String GOOGLE_TTS_PKG = "com.google.android.tts";
    private static final String GOOGLE_TTS_CLS =
        "com.google.android.apps.speech.tts.googletts.service.GoogleTTSRecognitionService";
    private static final String EXTRA_UNSTABLE_TEXT = "android.speech.extra.UNSTABLE_TEXT";
    private static final String EXTRA_LEGACY_UNSTABLE_TEXT =
        "com.google.android.voicesearch.UNSTABLE_TEXT";
    private static final int SAMPLE_RATE = 16_000;
    private static final int LIVE_FRAME_BYTES = (SAMPLE_RATE / 50) * 2; // 20 ms = 640 bytes
    private static final int LIVE_AWAIT_TIMEOUT_MS = 6_000;
    private static final int PIPE_TIMEOUT_MS = 5_200;
    private static final int LEADING_SILENCE_SAMPLES = SAMPLE_RATE * 4 / 25; // 160 ms lead-in pad
    private static final int TRAILING_SILENCE_SAMPLES = SAMPLE_RATE / 2; // 500 ms EOS pad
    private static final int CHUNK_PACE_MS = 85; // near-1.0x realtime pacing for 100 ms chunks
    private static final byte[] EOF_PACKET = new byte[0];

    static final class RecognitionOutcome {
        final String text;
        final boolean incomplete;
        final boolean networkFailure;
        final String partial;
        final List<String> alternatives;

        RecognitionOutcome(String text, boolean incomplete, boolean networkFailure, String partial,
                           List<String> alternatives) {
            this.text = text;
            this.incomplete = incomplete;
            this.networkFailure = networkFailure;
            this.partial = partial;
            this.alternatives = alternatives != null ? alternatives : Collections.emptyList();
        }
    }

    interface PartialCallback {
        /** Called on the main thread with the best live text so far (finalized segments + partial). */
        void onPartial(String text);
    }

    final class LiveSession {
        private final String locale;
        private final DictationContext context;
        private final PartialCallback partialCallback;
        private final ParcelFileDescriptor readSide;
        private final ParcelFileDescriptor writeSide;
        private final CountDownLatch prevRelease;
        private final CountDownLatch releaseLatch;
        private final BlockingQueue<byte[]> queue = new LinkedBlockingQueue<>(750);
        private final CountDownLatch readyForAudio = new CountDownLatch(1);
        private final CountDownLatch done = new CountDownLatch(1);
        private final AtomicBoolean inputClosed = new AtomicBoolean(false);
        private final AtomicBoolean cancelled = new AtomicBoolean(false);
        private final AtomicBoolean finished = new AtomicBoolean(false);
        private final AtomicBoolean incomplete = new AtomicBoolean(false);
        private final AtomicBoolean networkFailure = new AtomicBoolean(false);
        private final AtomicInteger tailSilenceFrames = new AtomicInteger(12);
        private final AtomicReference<String> bestResult = new AtomicReference<>(null);
        private final AtomicReference<String> partialResult = new AtomicReference<>(null);
        private final List<String> segmentTexts = Collections.synchronizedList(new ArrayList<>());
        private final List<String> firstSegmentHyps = Collections.synchronizedList(new ArrayList<>());
        private final AtomicReference<SpeechRecognizer> activeRef = new AtomicReference<>(null);

        LiveSession(String locale, DictationContext context,
                    ParcelFileDescriptor readSide, ParcelFileDescriptor writeSide,
                    CountDownLatch prevRelease, CountDownLatch releaseLatch,
                    PartialCallback partialCallback) {
            this.locale = locale;
            this.context = context;
            this.partialCallback = partialCallback;
            this.readSide = readSide;
            this.writeSide = writeSide;
            this.prevRelease = prevRelease;
            this.releaseLatch = releaseLatch;
        }

        void start() {
            Thread writer = new Thread(this::runPipeLoop, "OnlineVoiceLivePipe");
            writer.start();
        }

        void writeFrame(short[] pcmFrame, int sampleCount) {
            if (pcmFrame == null || sampleCount <= 0 || inputClosed.get() || cancelled.get()) {
                return;
            }
            int n = Math.min(sampleCount, pcmFrame.length);
            byte[] bytes = new byte[n * 2];
            for (int i = 0; i < n; i++) {
                short s = pcmFrame[i];
                bytes[i * 2] = (byte) (s & 0xff);
                bytes[i * 2 + 1] = (byte) ((s >>> 8) & 0xff);
            }
            if (!queue.offer(bytes)) {
                queue.poll();
                queue.offer(bytes);
            }
        }

        void finishInput(int extraSilenceFrames) {
            tailSilenceFrames.set(Math.max(8, extraSilenceFrames));
            if (inputClosed.compareAndSet(false, true)) {
                while (!queue.offer(EOF_PACKET)) {
                    queue.poll();
                }
            }
        }

        void cancel() {
            if (cancelled.compareAndSet(false, true)) {
                inputClosed.set(true);
                readyForAudio.countDown();
                queue.clear();
                queue.offer(EOF_PACKET);
                closeQuietly(writeSide);
                main.post(() -> finishSession());
            }
        }

        RecognitionOutcome awaitResult(BooleanSupplier externalCancel) {
            finishInput(tailSilenceFrames.get());
            try {
                long deadline = System.currentTimeMillis() + LIVE_AWAIT_TIMEOUT_MS;
                while (System.currentTimeMillis() < deadline) {
                    if (cancelled.get() || (externalCancel != null && externalCancel.getAsBoolean())) {
                        cancel();
                        return null;
                    }
                    if (done.await(80, TimeUnit.MILLISECONDS)) {
                        break;
                    }
                }
                if (done.getCount() > 0) {
                    Log.w(TAG, "OnlineVoice[" + locale + "] live session timed out");
                    incomplete.set(true);
                    String segmented = joinSegments(segmentTexts);
                    if (bestResult.get() == null && !segmented.isEmpty()) {
                        bestResult.set(segmented);
                    }
                    main.post(this::finishSession);
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                cancel();
                return null;
            } finally {
                readyForAudio.countDown();
                closeQuietly(writeSide);
            }
            if (cancelled.get()) {
                return null;
            }
            String out = bestResult.get();
            String clean = out != null && !out.trim().isEmpty() ? out.trim() : null;
            String partial = partialResult.get();
            String cleanPartial = partial != null && !partial.trim().isEmpty() ? partial.trim() : null;
            return new RecognitionOutcome(clean, incomplete.get(), networkFailure.get(), cleanPartial,
                segmentTexts.size() == 1 ? new ArrayList<>(firstSegmentHyps) : null);
        }

        private void finishSession() {
            if (finished.compareAndSet(false, true)) {
                try {
                    cleanupRecognizer(activeRef.get(), readSide, activeRef);
                } finally {
                    releaseLatch.countDown();
                    done.countDown();
                }
            } else {
                releaseLatch.countDown();
                done.countDown();
            }
        }

        private void publishPartial() {
            if (partialCallback == null || cancelled.get() || finished.get()) {
                return;
            }
            String segmented = joinSegments(segmentTexts);
            String partial = partialResult.get();
            String shown = segmented;
            if (partial != null && !partial.trim().isEmpty()) {
                shown = shown.isEmpty() ? partial.trim() : shown + " " + partial.trim();
            }
            if (!shown.isEmpty()) {
                try {
                    partialCallback.onPartial(shown);
                } catch (RuntimeException ignored) {}
            }
        }

        private void runPipeLoop() {
            if (prevRelease != null) {
                try {
                    // Let the previous recognizer fully release so Google never reports BUSY;
                    // mic frames keep queueing meanwhile and are caught up afterwards.
                    prevRelease.await(1_500, TimeUnit.MILLISECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    cancel();
                    return;
                }
            }
            main.post(this::startRecognizerOnMain);

            byte[] zeroFrame = new byte[LIVE_FRAME_BYTES];
            try (OutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(writeSide)) {
                for (int i = 0; i < 6 && !cancelled.get(); i++) {
                    out.write(zeroFrame);
                }
                out.flush();

                try {
                    readyForAudio.await(180, TimeUnit.MILLISECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }

                long clockStartMs = System.currentTimeMillis();
                long bytesStreamed = 0L;

                while (!cancelled.get()) {
                    byte[] pkt;
                    try {
                        pkt = queue.poll(100, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    if (pkt == null) {
                        if (done.getCount() == 0) {
                            break;
                        }
                        continue;
                    }
                    if (pkt == EOF_PACKET) {
                        break;
                    }
                    out.write(pkt);
                    out.flush();
                    bytesStreamed += pkt.length;
                    if (queue.size() > 3 && !cancelled.get()) {
                        sleepQuietly(6);
                    }
                }

                if (!cancelled.get()) {
                    int tailFrames = tailSilenceFrames.get();
                    for (int i = 0; i < tailFrames && !cancelled.get() && done.getCount() > 0; i++) {
                        out.write(zeroFrame);
                        out.flush();
                        bytesStreamed += zeroFrame.length;
                        if (i + 1 < tailFrames) {
                            sleepQuietly(20);
                        }
                    }
                    long audioDurationMs = (bytesStreamed * 1000L) / (SAMPLE_RATE * 2L);
                    long elapsedMs = Math.max(0L, System.currentTimeMillis() - clockStartMs);
                    long drainWaitMs = Math.min(900L, Math.max(260L, (audioDurationMs - elapsedMs) + 240L));
                    try {
                        done.await(drainWaitMs, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                }
            } catch (IOException ignored) {
                // Expected if recognizer closes readSide early.
            }
        }

        private void startRecognizerOnMain() {
            if (cancelled.get()) {
                readyForAudio.countDown();
                finishSession();
                return;
            }
            SpeechRecognizer recognizer = createRecognizer();
            if (recognizer == null) {
                networkFailure.set(true);
                readyForAudio.countDown();
                finishSession();
                return;
            }
            activeRef.set(recognizer);
            recognizer.setRecognitionListener(new RecognitionListener() {
                @Override
                public void onReadyForSpeech(Bundle params) {
                    readyForAudio.countDown();
                }

                @Override public void onBeginningOfSpeech() {}
                @Override public void onRmsChanged(float rmsdB) {}
                @Override public void onBufferReceived(byte[] buffer) {}
                @Override public void onEndOfSpeech() {}
                @Override public void onEvent(int eventType, Bundle params) {}

                @Override
                public void onPartialResults(Bundle partialResults) {
                    String text = extractPartialText(partialResults);
                    if (text != null && !text.isEmpty()) {
                        String prev = partialResult.get();
                        if ("my-MM".equals(locale) && containsBurmeseScript(prev)
                                && !containsBurmeseScript(text)) {
                            return;
                        }
                        partialResult.set(text);
                        publishPartial();
                    }
                }

                @Override
                public void onSegmentResults(Bundle segmentResults) {
                    List<String> hyps = extractHypotheses(segmentResults);
                    String chosen = chooseBestHypothesis(locale, hyps);
                    Log.i(TAG, "OnlineVoice[" + locale + "] liveSegment keys=" + keysOf(segmentResults)
                        + " hyps=" + hyps + " chosen=" + chosen);
                    if (chosen != null && !chosen.isEmpty()) {
                        if (segmentTexts.isEmpty()) {
                            firstSegmentHyps.addAll(hyps);
                        }
                        segmentTexts.add(chosen);
                        partialResult.set(null);
                        publishPartial();
                    }
                }

                @Override
                public void onEndOfSegmentedSession() {
                    String segmented = joinSegments(segmentTexts);
                    String chosen = !segmented.isEmpty() ? segmented : partialResult.get();
                    Log.i(TAG, "OnlineVoice[" + locale + "] liveEndSegmented segments=" + segmentTexts
                        + " partial=" + partialResult.get() + " chosen=" + chosen);
                    if (chosen != null && !chosen.trim().isEmpty()) {
                        bestResult.compareAndSet(null, chosen.trim());
                    }
                    finishSession();
                }

                @Override
                public void onResults(Bundle results) {
                    List<String> hyps = extractHypotheses(results);
                    String direct = chooseBestHypothesis(locale, hyps);
                    String segmented = joinSegments(segmentTexts);
                    String chosen = mergeSegmentAndDirect(locale, segmented, direct, partialResult.get());
                    Log.i(TAG, "OnlineVoice[" + locale + "] liveResults keys=" + keysOf(results)
                        + " hyps=" + hyps + " segments=" + segmentTexts
                        + " partial=" + partialResult.get() + " chosen=" + chosen);
                    if (chosen != null && !chosen.isEmpty()) {
                        bestResult.set(chosen);
                    }
                    finishSession();
                }

                @Override
                public void onError(int error) {
                    readyForAudio.countDown();
                    String segmented = joinSegments(segmentTexts);
                    Log.w(TAG, "OnlineVoice[" + locale + "] liveError=" + error
                        + " segments=" + segmentTexts
                        + " partial=" + partialResult.get());
                    if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                        pipeSupported = false;
                    }
                    if (error == SpeechRecognizer.ERROR_NETWORK
                            || error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT
                            || error == SpeechRecognizer.ERROR_SERVER
                            || error == SpeechRecognizer.ERROR_SERVER_DISCONNECTED
                            || error == SpeechRecognizer.ERROR_AUDIO
                            || error == SpeechRecognizer.ERROR_CLIENT
                            || error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                        networkFailure.set(true);
                    }
                    // Never promote unfinalized partial text on error=7 / error=6 as complete output;
                    // flag incomplete=true so full PCM routes cleanly to Raj-0.6B when installed.
                    incomplete.set(true);
                    if (bestResult.get() == null && !segmented.isEmpty()) {
                        bestResult.set(segmented);
                    }
                    finishSession();
                }
            });

            try {
                Intent intent = buildIntent(locale, context);
                intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, readSide);
                intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, SAMPLE_RATE);
                intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1);
                intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT);
                if (Build.VERSION.SDK_INT >= 33) {
                    intent.putExtra(
                        RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE);
                }
                recognizer.startListening(intent);
            } catch (RuntimeException error) {
                readyForAudio.countDown();
                Log.w(TAG, "OnlineVoice live startListening failed", error);
                networkFailure.set(true);
                incomplete.set(true);
                finishSession();
            }
        }
    }

    enum DirectError { NONE, EMPTY, NO_TEXT, FAILED }

    interface DirectListener {
        void onLevel(float level);
        void onPartial(String text);
        void onSegment(String text);
        void onFinished(boolean producedText);
        void onError(DirectError error);
    }

    /**
     * Direct-microphone SpeechRecognizer session (Gboard-style: zero AudioRecord, zero pipe,
     * native AGC/noise-suppression, live partials, continuous segmented results, and API 34
     * Burmese+English language detection with automatic safe fallback).
     */
    final class DirectMicSession {
        private final DictationContext context;
        private final DirectListener listener;
        private final String primaryLocale;
        private final String secondaryLocale;
        private final AtomicBoolean stopRequested = new AtomicBoolean(false);
        private final AtomicBoolean cancelled = new AtomicBoolean(false);
        private final AtomicBoolean finished = new AtomicBoolean(false);
        private final AtomicReference<SpeechRecognizer> activeRef = new AtomicReference<>(null);
        private final CountDownLatch releaseLatch;
        private boolean producedAnyText;
        private boolean heardSpeech;
        private String lastPartial;
        private int retryCount;
        private Runnable stopTimeoutTask;

        DirectMicSession(DictationContext context, DirectListener listener, CountDownLatch releaseLatch) {
            this.context = context != null ? context : DictationContext.EMPTY;
            this.listener = listener;
            boolean burmese = this.context.burmeseKeyboard;
            this.primaryLocale = burmese ? "my-MM" : "en-US";
            this.secondaryLocale = burmese ? "en-US" : "my-MM";
            this.releaseLatch = releaseLatch;
        }

        void start() {
            main.post(this::startRecognizerOnMain);
        }

        void stop() {
            if (stopRequested.compareAndSet(false, true)) {
                main.post(() -> {
                    if (cancelled.get() || finished.get()) {
                        return;
                    }
                    SpeechRecognizer r = activeRef.get();
                    if (r != null) {
                        try {
                            r.stopListening();
                        } catch (RuntimeException ignored) {}
                    }
                    stopTimeoutTask = () -> {
                        if (!cancelled.get() && !finished.get()) {
                            Log.w(TAG, "OnlineVoice directMic stop timeout");
                            if (lastPartial != null && !lastPartial.trim().isEmpty()) {
                                String fallback = lastPartial.trim();
                                lastPartial = null;
                                producedAnyText = true;
                                listener.onSegment(fallback);
                            }
                            finishDirect(producedAnyText, producedAnyText ? DirectError.NONE
                                : (heardSpeech ? DirectError.NO_TEXT : DirectError.EMPTY));
                        }
                    };
                    main.postDelayed(stopTimeoutTask, 4_000L);
                });
            }
        }

        void cancel() {
            if (cancelled.compareAndSet(false, true)) {
                stopRequested.set(true);
                main.post(() -> {
                    if (stopTimeoutTask != null) {
                        main.removeCallbacks(stopTimeoutTask);
                        stopTimeoutTask = null;
                    }
                    SpeechRecognizer r = activeRef.getAndSet(null);
                    if (r != null) {
                        try {
                            r.cancel();
                        } catch (RuntimeException ignored) {}
                        try {
                            r.destroy();
                        } catch (RuntimeException ignored) {}
                    }
                    finished.set(true);
                    releaseLatch.countDown();
                });
            }
        }

        private void finishDirect(boolean ok, DirectError error) {
            if (!finished.compareAndSet(false, true)) {
                return;
            }
            if (stopTimeoutTask != null) {
                main.removeCallbacks(stopTimeoutTask);
                stopTimeoutTask = null;
            }
            SpeechRecognizer r = activeRef.getAndSet(null);
            if (r != null) {
                try {
                    r.destroy();
                } catch (RuntimeException ignored) {}
            }
            releaseLatch.countDown();
            if (cancelled.get()) {
                return;
            }
            listener.onLevel(0f);
            if (ok) {
                listener.onFinished(true);
            } else {
                listener.onError(error != null && error != DirectError.NONE ? error : DirectError.NO_TEXT);
            }
        }

        private void startRecognizerOnMain() {
            if (cancelled.get() || finished.get()) {
                releaseLatch.countDown();
                return;
            }
            SpeechRecognizer old = activeRef.getAndSet(null);
            if (old != null) {
                try {
                    old.destroy();
                } catch (RuntimeException ignored) {}
            }
            SpeechRecognizer recognizer = createRecognizer();
            if (recognizer == null) {
                finishDirect(false, DirectError.FAILED);
                return;
            }
            activeRef.set(recognizer);
            final boolean usedLangDetect = Build.VERSION.SDK_INT >= 34 && langDetectSupported;
            final boolean usedSegmented = Build.VERSION.SDK_INT >= 33 && segmentedMicSupported;

            recognizer.setRecognitionListener(new RecognitionListener() {
                @Override public void onReadyForSpeech(Bundle params) {}

                @Override
                public void onBeginningOfSpeech() {
                    heardSpeech = true;
                }

                @Override
                public void onRmsChanged(float rmsdB) {
                    if (!cancelled.get() && !finished.get() && !stopRequested.get()) {
                        float lv = Math.min(1f, Math.max(0f, (rmsdB + 2f) / 12f));
                        listener.onLevel(lv);
                    }
                }

                @Override public void onBufferReceived(byte[] buffer) {}
                @Override public void onEndOfSpeech() {}
                @Override public void onEvent(int eventType, Bundle params) {}

                @Override
                public void onPartialResults(Bundle partialResults) {
                    if (cancelled.get() || finished.get()) {
                        return;
                    }
                    String text = extractPartialText(partialResults);
                    if (text != null && !text.isEmpty()) {
                        heardSpeech = true;
                        lastPartial = text;
                        listener.onPartial(text);
                    }
                }

                @Override
                public void onSegmentResults(Bundle segmentResults) {
                    if (cancelled.get() || finished.get()) {
                        return;
                    }
                    List<String> hyps = extractHypotheses(segmentResults);
                    String chosen = chooseBestHypothesis(primaryLocale, hyps);
                    Log.i(TAG, "OnlineVoice[direct/" + primaryLocale + "] segment hyps=" + hyps
                        + " chosen=" + chosen);
                    if (chosen != null && !chosen.isEmpty()) {
                        heardSpeech = true;
                        producedAnyText = true;
                        lastPartial = null;
                        listener.onSegment(chosen);
                    }
                }

                @Override
                public void onEndOfSegmentedSession() {
                    if (cancelled.get() || finished.get()) {
                        return;
                    }
                    Log.i(TAG, "OnlineVoice[direct/" + primaryLocale + "] endSegmented produced="
                        + producedAnyText + " partial=" + lastPartial);
                    if (lastPartial != null && !lastPartial.trim().isEmpty()) {
                        String tail = lastPartial.trim();
                        lastPartial = null;
                        producedAnyText = true;
                        listener.onSegment(tail);
                    }
                    finishDirect(producedAnyText, heardSpeech ? DirectError.NO_TEXT : DirectError.EMPTY);
                }

                @Override
                public void onResults(Bundle results) {
                    if (cancelled.get() || finished.get()) {
                        return;
                    }
                    List<String> hyps = extractHypotheses(results);
                    String chosen = chooseBestHypothesis(primaryLocale, hyps);
                    Log.i(TAG, "OnlineVoice[direct/" + primaryLocale + "] results hyps=" + hyps
                        + " chosen=" + chosen);
                    if (chosen != null && !chosen.isEmpty()) {
                        producedAnyText = true;
                        lastPartial = null;
                        listener.onSegment(chosen);
                    } else if (lastPartial != null && !lastPartial.trim().isEmpty()) {
                        String tail = lastPartial.trim();
                        lastPartial = null;
                        producedAnyText = true;
                        listener.onSegment(tail);
                    }
                    finishDirect(producedAnyText, heardSpeech ? DirectError.NO_TEXT : DirectError.EMPTY);
                }

                @Override
                public void onError(int error) {
                    if (cancelled.get() || finished.get()) {
                        return;
                    }
                    Log.w(TAG, "OnlineVoice[direct/" + primaryLocale + "] error=" + error
                        + " produced=" + producedAnyText + " partial=" + lastPartial
                        + " langDetect=" + usedLangDetect + " seg=" + usedSegmented);
                    if (!producedAnyText && retryCount < 2
                            && (error == SpeechRecognizer.ERROR_CLIENT
                                || error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED
                                || error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)) {
                        if (usedLangDetect) {
                            langDetectSupported = false;
                            retryCount++;
                            startRecognizerOnMain();
                            return;
                        }
                        if (usedSegmented) {
                            segmentedMicSupported = false;
                            retryCount++;
                            startRecognizerOnMain();
                            return;
                        }
                    }
                    if (producedAnyText) {
                        if (lastPartial != null && !lastPartial.trim().isEmpty()
                                && (error == SpeechRecognizer.ERROR_NO_MATCH
                                    || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)) {
                            String tail = lastPartial.trim();
                            lastPartial = null;
                            listener.onSegment(tail);
                        }
                        finishDirect(true, DirectError.NONE);
                        return;
                    }
                    if (lastPartial != null && !lastPartial.trim().isEmpty()
                            && (error == SpeechRecognizer.ERROR_NO_MATCH
                                || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)) {
                        String tail = lastPartial.trim();
                        lastPartial = null;
                        producedAnyText = true;
                        listener.onSegment(tail);
                        finishDirect(true, DirectError.NONE);
                        return;
                    }
                    DirectError err = (error == SpeechRecognizer.ERROR_NO_MATCH
                            || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
                        ? (heardSpeech ? DirectError.NO_TEXT : DirectError.EMPTY)
                        : DirectError.FAILED;
                    finishDirect(false, err);
                }
            });

            try {
                Intent intent = buildIntent(primaryLocale, context);
                if (usedLangDetect) {
                    intent.putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION, true);
                    intent.putStringArrayListExtra(
                        RecognizerIntent.EXTRA_LANGUAGE_DETECTION_ALLOWED_LANGUAGES,
                        new ArrayList<>(Arrays.asList(primaryLocale, secondaryLocale)));
                }
                if (usedSegmented) {
                    // GoogleTTSRecognitionService reads these with Intent.getIntExtra() — passing Long
                    // throws ClassCastException internally and causes it to ignore EXTRA_SEGMENTED_SESSION!
                    intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 4000);
                    intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1500);
                    intent.putExtra(
                        RecognizerIntent.EXTRA_SEGMENTED_SESSION,
                        RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS);
                }
                Log.i(TAG, "OnlineVoice directMic start locale=" + primaryLocale
                    + " langDetect=" + usedLangDetect + " segmented=" + usedSegmented);
                recognizer.startListening(intent);
            } catch (RuntimeException error) {
                Log.w(TAG, "OnlineVoice directMic startListening failed", error);
                finishDirect(false, DirectError.FAILED);
            }
        }
    }

    private final Context appContext;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ComponentName preferredService;
    private final AtomicReference<CountDownLatch> lastSessionReleased = new AtomicReference<>(null);
    private volatile boolean pipeSupported = Build.VERSION.SDK_INT >= 33;
    private volatile boolean langDetectSupported = Build.VERSION.SDK_INT >= 34;
    private volatile boolean segmentedMicSupported = Build.VERSION.SDK_INT >= 33;
    private volatile boolean checkedSupport;
    private ConnectivityManager.NetworkCallback networkCallback;

    OnlineVoice(Context context) {
        this.appContext = context.getApplicationContext();
        this.preferredService = resolvePreferredService(this.appContext);
    }

    synchronized void registerNetworkListener(Runnable onChanged) {
        if (networkCallback != null || onChanged == null) {
            return;
        }
        try {
            ConnectivityManager cm = appContext.getSystemService(ConnectivityManager.class);
            if (cm == null) {
                return;
            }
            networkCallback = new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    main.post(onChanged);
                }

                @Override
                public void onLost(Network network) {
                    main.post(onChanged);
                }

                @Override
                public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                    main.post(onChanged);
                }
            };
            cm.registerDefaultNetworkCallback(networkCallback);
        } catch (RuntimeException ignored) {
            networkCallback = null;
        }
    }

    synchronized void unregisterNetworkListener() {
        if (networkCallback == null) {
            return;
        }
        try {
            ConnectivityManager cm = appContext.getSystemService(ConnectivityManager.class);
            if (cm != null) {
                cm.unregisterNetworkCallback(networkCallback);
            }
        } catch (RuntimeException ignored) {
        } finally {
            networkCallback = null;
        }
    }

    void probeSupportAsync() {
        if (Build.VERSION.SDK_INT < 33 || checkedSupport) {
            return;
        }
        checkedSupport = true;
        main.post(() -> {
            if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
                pipeSupported = false;
                return;
            }
            SpeechRecognizer probe = createRecognizer();
            if (probe == null) {
                pipeSupported = false;
                return;
            }
            try {
                Intent probeIntent = buildIntent("en-US", DictationContext.EMPTY);
                probe.checkRecognitionSupport(probeIntent, appContext.getMainExecutor(),
                    new android.speech.RecognitionSupportCallback() {
                        @Override
                        public void onSupportResult(android.speech.RecognitionSupport support) {
                            Log.i(TAG, "OnlineSpeech[en-US] online=" + support.getOnlineLanguages()
                                + " installed=" + support.getInstalledOnDeviceLanguages()
                                + " service=" + preferredService);
                            probe.destroy();
                        }

                        @Override
                        public void onError(int error) {
                            Log.w(TAG, "OnlineSpeech support probe error=" + error);
                            probe.destroy();
                        }
                    });
            } catch (RuntimeException error) {
                Log.w(TAG, "OnlineSpeech probe skipped", error);
                try {
                    probe.destroy();
                } catch (RuntimeException ignored) {}
            }
        });
    }

    boolean isDirectMicReady() {
        return isOnlineValidated() && SpeechRecognizer.isRecognitionAvailable(appContext);
    }

    DirectMicSession startDirectMicSession(DictationContext context, DirectListener listener) {
        if (!isDirectMicReady() || listener == null) {
            return null;
        }
        CountDownLatch releaseLatch = new CountDownLatch(1);
        lastSessionReleased.set(releaseLatch);
        DirectMicSession session = new DirectMicSession(context, listener, releaseLatch);
        session.start();
        return session;
    }

    boolean isReadyToTry() {
        return Build.VERSION.SDK_INT >= 33
            && pipeSupported
            && isOnlineValidated()
            && SpeechRecognizer.isRecognitionAvailable(appContext);
    }

    LiveSession startLiveSession(String locale, DictationContext context) {
        return startLiveSession(locale, context, null);
    }

    LiveSession startLiveSession(String locale, DictationContext context, PartialCallback partialCallback) {
        if (!isReadyToTry()) {
            return null;
        }
        ParcelFileDescriptor[] pipe;
        try {
            pipe = ParcelFileDescriptor.createPipe();
        } catch (IOException error) {
            Log.w(TAG, "Online live pipe creation failed", error);
            return null;
        }
        CountDownLatch releaseLatch = new CountDownLatch(1);
        CountDownLatch prev = lastSessionReleased.getAndSet(releaseLatch);
        LiveSession session = new LiveSession(
            locale, context != null ? context : DictationContext.EMPTY,
            pipe[0], pipe[1], prev, releaseLatch, partialCallback);
        session.start();
        return session;
    }

    /**
     * Streams a pre-captured speech segment to Android SpeechRecognizer.
     * Always tries Burmese ("my-MM") first; only retries English-only ("en-US") when
     * allowEnglishFallback is true (e.g. EN keymap active), preventing "en-US" from turning
     * Burmese or mixed Burmese+English speech into bogus English words.
     */
    String transcribeSegment(short[] pcm, DictationContext context, BooleanSupplier cancelled) {
        return transcribeSegment(pcm, context, context == null || !context.burmeseKeyboard, cancelled);
    }

    String transcribeSegment(short[] pcm, DictationContext context,
                             boolean allowEnglishFallback, BooleanSupplier cancelled) {
        if (!isReadyToTry() || pcm == null || pcm.length == 0 || cancelled.getAsBoolean()) {
            return null;
        }
        boolean[] abortFallback = {false};

        String result = recognizeWithLocale("my-MM", pcm, context, cancelled, abortFallback);
        if (result == null && allowEnglishFallback && !abortFallback[0]
                && isReadyToTry() && !cancelled.getAsBoolean()) {
            result = recognizeWithLocale("en-US", pcm, context, cancelled, new boolean[]{false});
        }
        return result;
    }

    /** English-only retry used when a live my-MM session produced nothing on the EN keymap. */
    String transcribeEnglish(short[] pcm, DictationContext context, BooleanSupplier cancelled) {
        if (!isReadyToTry() || pcm == null || pcm.length == 0 || cancelled.getAsBoolean()) {
            return null;
        }
        return recognizeWithLocale("en-US", pcm, context, cancelled, new boolean[]{false});
    }

    private String recognizeWithLocale(String locale, short[] pcm, DictationContext context,
                                       BooleanSupplier cancelled, boolean[] abortSecondary) {
        ParcelFileDescriptor[] pipe;
        try {
            pipe = ParcelFileDescriptor.createPipe();
        } catch (IOException error) {
            Log.w(TAG, "Online pipe creation failed", error);
            return null;
        }
        final ParcelFileDescriptor readSide = pipe[0];
        final ParcelFileDescriptor writeSide = pipe[1];

        final CountDownLatch releaseLatch = new CountDownLatch(1);
        final CountDownLatch prevRelease = lastSessionReleased.getAndSet(releaseLatch);
        final CountDownLatch done = new CountDownLatch(1);
        final CountDownLatch readyForAudio = new CountDownLatch(1);
        final AtomicBoolean finished = new AtomicBoolean(false);
        final AtomicReference<String> bestResult = new AtomicReference<>(null);
        final AtomicReference<String> partialResult = new AtomicReference<>(null);
        final List<String> segmentTexts = Collections.synchronizedList(new ArrayList<>());
        final AtomicReference<SpeechRecognizer> activeRef = new AtomicReference<>(null);

        final Thread writerThread = new Thread(
            () -> streamPcm(writeSide, pcm, prevRelease, readyForAudio, done, cancelled), "OnlineVoicePipe");
        writerThread.start();

        main.post(() -> {
            if (cancelled.getAsBoolean()) {
                readyForAudio.countDown();
                closeQuietly(readSide);
                releaseLatch.countDown();
                done.countDown();
                return;
            }
            SpeechRecognizer recognizer = createRecognizer();
            if (recognizer == null) {
                readyForAudio.countDown();
                closeQuietly(readSide);
                releaseLatch.countDown();
                done.countDown();
                return;
            }
            activeRef.set(recognizer);
            recognizer.setRecognitionListener(new RecognitionListener() {
                @Override
                public void onReadyForSpeech(Bundle params) {
                    readyForAudio.countDown();
                }

                @Override public void onBeginningOfSpeech() {}
                @Override public void onRmsChanged(float rmsdB) {}
                @Override public void onBufferReceived(byte[] buffer) {}
                @Override public void onEndOfSpeech() {}
                @Override public void onEvent(int eventType, Bundle params) {}

                @Override
                public void onPartialResults(Bundle partialResults) {
                    String text = extractPartialText(partialResults);
                    if (text != null && !text.isEmpty()) {
                        String prev = partialResult.get();
                        if ("my-MM".equals(locale) && containsBurmeseScript(prev)
                                && !containsBurmeseScript(text)) {
                            return;
                        }
                        partialResult.set(text);
                    }
                }

                @Override
                public void onSegmentResults(Bundle segmentResults) {
                    List<String> hyps = extractHypotheses(segmentResults);
                    String chosen = chooseBestHypothesis(locale, hyps);
                    Log.i(TAG, "OnlineVoice[" + locale + "] segment keys=" + keysOf(segmentResults)
                        + " hyps=" + hyps + " chosen=" + chosen);
                    if (chosen != null && !chosen.isEmpty()) {
                        segmentTexts.add(chosen);
                        partialResult.set(null);
                    }
                }

                @Override
                public void onEndOfSegmentedSession() {
                    String segmented = joinSegments(segmentTexts);
                    String chosen = !segmented.isEmpty() ? segmented : partialResult.get();
                    Log.i(TAG, "OnlineVoice[" + locale + "] endSegmented segments=" + segmentTexts
                        + " partial=" + partialResult.get() + " chosen=" + chosen);
                    if (chosen != null && !chosen.trim().isEmpty()) {
                        bestResult.compareAndSet(null, chosen.trim());
                    }
                    if (finished.compareAndSet(false, true)) {
                        cleanupRecognizer(recognizer, readSide, activeRef);
                        releaseLatch.countDown();
                        done.countDown();
                    }
                }

                @Override
                public void onResults(Bundle results) {
                    List<String> hyps = extractHypotheses(results);
                    float[] scores = results != null
                        ? results.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES) : null;
                    String direct = chooseBestHypothesis(locale, hyps);
                    String segmented = joinSegments(segmentTexts);
                    String chosen = mergeSegmentAndDirect(locale, segmented, direct, partialResult.get());
                    Log.i(TAG, "OnlineVoice[" + locale + "] results keys=" + keysOf(results)
                        + " hyps=" + hyps
                        + " scores=" + (scores != null ? Arrays.toString(scores) : "null")
                        + " segments=" + segmentTexts
                        + " partial=" + partialResult.get()
                        + " chosen=" + chosen);
                    if (chosen != null && !chosen.isEmpty()) {
                        bestResult.set(chosen);
                    }
                    if (finished.compareAndSet(false, true)) {
                        cleanupRecognizer(recognizer, readSide, activeRef);
                        releaseLatch.countDown();
                        done.countDown();
                    }
                }

                @Override
                public void onError(int error) {
                    readyForAudio.countDown();
                    String segmented = joinSegments(segmentTexts);
                    Log.w(TAG, "OnlineVoice[" + locale + "] error=" + error
                        + " segments=" + segmentTexts
                        + " partial=" + partialResult.get());
                    if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                        pipeSupported = false;
                    }
                    if (error == SpeechRecognizer.ERROR_NETWORK
                            || error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT
                            || error == SpeechRecognizer.ERROR_SERVER
                            || error == SpeechRecognizer.ERROR_SERVER_DISCONNECTED
                            || error == SpeechRecognizer.ERROR_AUDIO
                            || error == SpeechRecognizer.ERROR_CLIENT
                            || error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                        abortSecondary[0] = true;
                    }
                    if (bestResult.get() == null) {
                        if (!segmented.isEmpty()) {
                            bestResult.set(segmented);
                        } else if (partialResult.get() != null
                                && !isLikelyTruncated(partialResult.get(), pcm.length)
                                && (error == SpeechRecognizer.ERROR_NO_MATCH
                                    || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)) {
                            bestResult.set(partialResult.get());
                        }
                    }
                    if (finished.compareAndSet(false, true)) {
                        cleanupRecognizer(recognizer, readSide, activeRef);
                        releaseLatch.countDown();
                        done.countDown();
                    }
                }
            });

            try {
                Intent intent = buildIntent(locale, context);
                intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, readSide);
                intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, SAMPLE_RATE);
                intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1);
                intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT);
                if (Build.VERSION.SDK_INT >= 33) {
                    intent.putExtra(
                        RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE);
                }
                recognizer.startListening(intent);
            } catch (RuntimeException error) {
                readyForAudio.countDown();
                Log.w(TAG, "OnlineVoice startListening failed", error);
                abortSecondary[0] = true;
                if (finished.compareAndSet(false, true)) {
                    cleanupRecognizer(recognizer, readSide, activeRef);
                    releaseLatch.countDown();
                    done.countDown();
                }
            }
        });

        try {
            long timeoutMs = Math.min(18_000L, PIPE_TIMEOUT_MS + (pcm.length * 1150L) / SAMPLE_RATE);
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (System.currentTimeMillis() < deadline) {
                if (cancelled.getAsBoolean()) {
                    main.post(() -> {
                        cleanupRecognizer(activeRef.get(), readSide, activeRef);
                        releaseLatch.countDown();
                    });
                    return null;
                }
                if (done.await(80, TimeUnit.MILLISECONDS)) {
                    break;
                }
            }
            if (done.getCount() > 0) {
                Log.w(TAG, "OnlineVoice[" + locale + "] timed out");
                String segmented = joinSegments(segmentTexts);
                if (bestResult.get() == null && !segmented.isEmpty()) {
                    bestResult.set(segmented);
                }
                main.post(() -> {
                    cleanupRecognizer(activeRef.get(), readSide, activeRef);
                    releaseLatch.countDown();
                });
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            main.post(() -> {
                cleanupRecognizer(activeRef.get(), readSide, activeRef);
                releaseLatch.countDown();
            });
            return null;
        } finally {
            readyForAudio.countDown();
            closeQuietly(writeSide);
        }

        String out = bestResult.get();
        return out != null && !out.trim().isEmpty() ? out.trim() : null;
    }

    private Intent buildIntent(String locale, DictationContext context) {
        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, locale);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, locale);
        intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5);

        // Only attach ASCII biasing strings on English requests; feeding Latin biasing strings
        // into my-MM causes Google's S3 decoder to transcribe Burmese/mixed speech as English words.
        if (Build.VERSION.SDK_INT >= 33 && !"my-MM".equals(locale)) {
            ArrayList<String> biasing = buildBiasingStrings(context);
            if (!biasing.isEmpty()) {
                intent.putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, biasing);
            }
        }
        return intent;
    }

    private static ArrayList<String> buildBiasingStrings(DictationContext context) {
        ArrayList<String> list = new ArrayList<>(Arrays.asList(
            "Status", "voice keyboard", "Android", "Telegram", "Facebook", "GitHub", "YouTube", "WiFi"));
        if (context != null && !context.rawBefore.isEmpty()) {
            String[] tokens = context.rawBefore.split("[^A-Za-z0-9'-]+");
            for (String token : tokens) {
                if (token.length() >= 3 && list.size() < 24 && !list.contains(token)) {
                    list.add(token);
                }
            }
        }
        return list;
    }

    private SpeechRecognizer createRecognizer() {
        try {
            if (preferredService != null) {
                return SpeechRecognizer.createSpeechRecognizer(appContext, preferredService);
            }
            return SpeechRecognizer.createSpeechRecognizer(appContext);
        } catch (RuntimeException error) {
            try {
                return SpeechRecognizer.createSpeechRecognizer(appContext);
            } catch (RuntimeException fallbackError) {
                return null;
            }
        }
    }

    private boolean isOnlineValidated() {
        try {
            ConnectivityManager cm = appContext.getSystemService(ConnectivityManager.class);
            if (cm == null) {
                return false;
            }
            Network active = cm.getActiveNetwork();
            if (active == null) {
                return false;
            }
            NetworkCapabilities caps = cm.getNetworkCapabilities(active);
            return caps != null
                && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private static ComponentName resolvePreferredService(Context context) {
        PackageManager pm = context.getPackageManager();
        ComponentName googleTts = new ComponentName(GOOGLE_TTS_PKG, GOOGLE_TTS_CLS);
        List<ResolveInfo> services = pm.queryIntentServices(
            new Intent(RecognitionService.SERVICE_INTERFACE), 0);
        for (ResolveInfo info : services) {
            if (info.serviceInfo != null && GOOGLE_TTS_PKG.equals(info.serviceInfo.packageName)) {
                return new ComponentName(info.serviceInfo.packageName, info.serviceInfo.name);
            }
        }
        return googleTts;
    }

    private static void streamPcm(ParcelFileDescriptor writeSide, short[] pcm,
                                  CountDownLatch prevRelease, CountDownLatch readyForAudio,
                                  CountDownLatch done, BooleanSupplier cancelled) {
        if (prevRelease != null) {
            try {
                prevRelease.await(300, TimeUnit.MILLISECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        byte[] chunk = new byte[3200]; // 100 ms @ 16 kHz 16-bit mono
        try (OutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(writeSide)) {
            Arrays.fill(chunk, (byte) 0);
            int leadRemaining = LEADING_SILENCE_SAMPLES * 2;
            while (leadRemaining > 0 && !cancelled.getAsBoolean()) {
                int n = Math.min(chunk.length, leadRemaining);
                out.write(chunk, 0, n);
                leadRemaining -= n;
            }
            out.flush();

            try {
                readyForAudio.await(250, TimeUnit.MILLISECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }

            int offset = 0;
            int chunkIndex = 0;
            while (offset < pcm.length && !cancelled.getAsBoolean()) {
                int samples = Math.min(chunk.length / 2, pcm.length - offset);
                for (int i = 0; i < samples; i++) {
                    short s = pcm[offset + i];
                    chunk[i * 2] = (byte) (s & 0xff);
                    chunk[i * 2 + 1] = (byte) ((s >>> 8) & 0xff);
                }
                out.write(chunk, 0, samples * 2);
                out.flush();
                offset += samples;
                chunkIndex++;
                if (chunkIndex > 2 && offset < pcm.length && !cancelled.getAsBoolean()) {
                    sleepQuietly(CHUNK_PACE_MS);
                }
            }
            if (!cancelled.getAsBoolean()) {
                Arrays.fill(chunk, (byte) 0);
                int remainingSilence = TRAILING_SILENCE_SAMPLES * 2;
                while (remainingSilence > 0 && !cancelled.getAsBoolean()) {
                    int n = Math.min(chunk.length, remainingSilence);
                    out.write(chunk, 0, n);
                    out.flush();
                    remainingSilence -= n;
                    if (remainingSilence > 0 && !cancelled.getAsBoolean()) {
                        sleepQuietly(CHUNK_PACE_MS);
                    }
                }
                out.flush();
                try {
                    done.await(300, TimeUnit.MILLISECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        } catch (IOException ignored) {
            // Broken pipe is expected if recognizer canceled or finished early.
        }
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static List<String> extractHypotheses(Bundle bundle) {
        if (bundle == null) {
            return Collections.emptyList();
        }
        List<String> out = new ArrayList<>();
        Object raw = bundle.get(SpeechRecognizer.RESULTS_RECOGNITION);
        if (raw instanceof List<?>) {
            for (Object item : (List<?>) raw) {
                if (item != null) {
                    String s = item.toString().trim();
                    if (!s.isEmpty()) {
                        out.add(s);
                    }
                }
            }
        } else if (raw instanceof String[]) {
            for (String m : (String[]) raw) {
                if (m != null && !m.trim().isEmpty()) {
                    out.add(m.trim());
                }
            }
        } else if (raw instanceof CharSequence) {
            String s = raw.toString().trim();
            if (!s.isEmpty()) {
                out.add(s);
            }
        }
        if (out.isEmpty() && Build.VERSION.SDK_INT >= 34) {
            try {
                ArrayList<RecognitionPart> parts = bundle.getParcelableArrayList(
                    SpeechRecognizer.RECOGNITION_PARTS, RecognitionPart.class);
                if (parts != null && !parts.isEmpty()) {
                    StringBuilder sb = new StringBuilder();
                    for (RecognitionPart part : parts) {
                        if (part == null) {
                            continue;
                        }
                        String piece = part.getFormattedText() != null && !part.getFormattedText().isEmpty()
                            ? part.getFormattedText() : part.getRawText();
                        if (piece == null || piece.isEmpty()) {
                            continue;
                        }
                        if (sb.length() > 0 && !Character.isWhitespace(sb.charAt(sb.length() - 1))
                                && !Character.isWhitespace(piece.charAt(0))) {
                            sb.append(' ');
                        }
                        sb.append(piece);
                    }
                    String joined = sb.toString().trim();
                    if (!joined.isEmpty()) {
                        out.add(joined);
                    }
                }
            } catch (RuntimeException ignored) {}
        }
        return out;
    }

    private static String extractPartialText(Bundle bundle) {
        if (bundle == null) {
            return null;
        }
        String stable = firstFromKey(bundle, SpeechRecognizer.RESULTS_RECOGNITION);
        String unstable = firstFromKey(bundle, EXTRA_UNSTABLE_TEXT);
        if (unstable == null) {
            unstable = firstFromKey(bundle, EXTRA_LEGACY_UNSTABLE_TEXT);
        }
        if (stable != null && unstable != null) {
            return (stable + " " + unstable).trim();
        }
        return stable != null ? stable : unstable;
    }

    private static String firstFromKey(Bundle bundle, String key) {
        Object raw = bundle.get(key);
        if (raw instanceof List<?>) {
            for (Object item : (List<?>) raw) {
                if (item != null) {
                    String s = item.toString().trim();
                    if (!s.isEmpty()) {
                        return s;
                    }
                }
            }
        } else if (raw instanceof String[]) {
            for (String item : (String[]) raw) {
                if (item != null && !item.trim().isEmpty()) {
                    return item.trim();
                }
            }
        } else if (raw instanceof CharSequence) {
            String s = raw.toString().trim();
            if (!s.isEmpty()) {
                return s;
            }
        }
        return null;
    }

    static String chooseBestHypothesis(String locale, List<String> hypotheses) {
        if (hypotheses == null || hypotheses.isEmpty()) {
            return null;
        }
        String firstNonEmpty = null;
        for (String h : hypotheses) {
            if (h == null) {
                continue;
            }
            String trimmed = h.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (firstNonEmpty == null) {
                firstNonEmpty = trimmed;
            }
            if ("my-MM".equals(locale) && containsBurmeseScript(trimmed)) {
                return trimmed;
            }
        }
        return firstNonEmpty;
    }

    static String mergeSegmentAndDirect(String locale, String segmented, String direct, String partial) {
        String seg = segmented != null ? segmented.trim() : "";
        String dir = direct != null ? direct.trim() : "";
        if (!seg.isEmpty() && !dir.isEmpty()) {
            if (dir.contains(seg)) {
                return dir;
            }
            if (seg.contains(dir)) {
                return seg;
            }
            if ("my-MM".equals(locale)) {
                boolean segBurmese = containsBurmeseScript(seg);
                boolean dirBurmese = containsBurmeseScript(dir);
                if (segBurmese && !dirBurmese) {
                    return seg;
                }
                if (!segBurmese && dirBurmese) {
                    return dir;
                }
            }
            return (seg + " " + dir).trim();
        }
        if (!seg.isEmpty()) {
            return seg;
        }
        if (!dir.isEmpty()) {
            return dir;
        }
        return partial != null && !partial.trim().isEmpty() ? partial.trim() : null;
    }

    private static String joinSegments(List<String> segments) {
        if (segments == null || segments.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        synchronized (segments) {
            for (String seg : segments) {
                if (seg == null || seg.trim().isEmpty()) {
                    continue;
                }
                if (sb.length() > 0) {
                    sb.append(' ');
                }
                sb.append(seg.trim());
            }
        }
        return sb.toString();
    }

    static boolean containsBurmeseScript(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        return text.codePoints().anyMatch(cp ->
            (cp >= 0x1000 && cp <= 0x102A)
            || cp == 0x103F
            || (cp >= 0x1040 && cp <= 0x1049)
            || (cp >= 0x104E && cp <= 0x109F)
            || (cp >= 0xAA60 && cp <= 0xAA7F)
            || (cp >= 0xA9E0 && cp <= 0xA9FF));
    }

    static boolean isLikelyTruncated(String text, int voicedSamples) {
        if (text == null || text.trim().isEmpty()) {
            return true;
        }
        float voicedSec = voicedSamples / (float) SAMPLE_RATE;
        if (voicedSec < 2.8f) {
            return false;
        }
        int nonSpaceChars = (int) text.codePoints()
            .filter(cp -> !Character.isWhitespace(cp))
            .count();
        int minExpected = Math.max(8, (int) Math.floor(voicedSec * 3.4f));
        return nonSpaceChars < minExpected;
    }

    private static String keysOf(Bundle bundle) {
        if (bundle == null) {
            return "null";
        }
        try {
            Set<String> keys = bundle.keySet();
            return keys != null ? new ArrayList<>(keys).toString() : "[]";
        } catch (RuntimeException ignored) {
            return "[?]";
        }
    }

    private static void cleanupRecognizer(SpeechRecognizer recognizer, ParcelFileDescriptor readSide,
                                          AtomicReference<SpeechRecognizer> activeRef) {
        closeQuietly(readSide);
        if (recognizer != null) {
            activeRef.compareAndSet(recognizer, null);
            try {
                recognizer.destroy();
            } catch (RuntimeException ignored) {}
        }
    }

    private static void closeQuietly(ParcelFileDescriptor fd) {
        if (fd != null) {
            try {
                fd.close();
            } catch (IOException ignored) {}
        }
    }
}
