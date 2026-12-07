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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/**
 * Zero-API-key, zero-toggle hybrid recognizer that streams captured PCM audio to Android's
 * built-in SpeechRecognizer (auto-routing between Burmese and English without any toggle)
 * and yields immediately back to offline Raj-0.6B / Nara SAR on any network or empty response.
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
    private static final int PIPE_TIMEOUT_MS = 4_500;
    private static final int LEADING_SILENCE_SAMPLES = SAMPLE_RATE * 4 / 25; // 160 ms lead-in pad
    private static final int TRAILING_SILENCE_SAMPLES = SAMPLE_RATE * 2 / 5; // 400 ms EOS pad
    private static final int CHUNK_PACE_MS = 18; // ~5.5x realtime pacing for 100 ms chunks

    private final Context appContext;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ComponentName preferredService;
    private volatile boolean pipeSupported = Build.VERSION.SDK_INT >= 33;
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

    boolean isReadyToTry() {
        return Build.VERSION.SDK_INT >= 33
            && pipeSupported
            && isOnlineValidated()
            && SpeechRecognizer.isRecognitionAvailable(appContext);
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

        final CountDownLatch done = new CountDownLatch(1);
        final CountDownLatch readyForAudio = new CountDownLatch(1);
        final AtomicBoolean finished = new AtomicBoolean(false);
        final AtomicReference<String> bestResult = new AtomicReference<>(null);
        final AtomicReference<String> partialResult = new AtomicReference<>(null);
        final List<String> segmentTexts = Collections.synchronizedList(new ArrayList<>());
        final AtomicReference<SpeechRecognizer> activeRef = new AtomicReference<>(null);

        final Thread writerThread = new Thread(
            () -> streamPcm(writeSide, pcm, readyForAudio, cancelled), "OnlineVoicePipe");
        writerThread.start();

        main.post(() -> {
            if (cancelled.getAsBoolean()) {
                readyForAudio.countDown();
                closeQuietly(readSide);
                done.countDown();
                return;
            }
            SpeechRecognizer recognizer = createRecognizer();
            if (recognizer == null) {
                readyForAudio.countDown();
                closeQuietly(readSide);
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
                                && (error == SpeechRecognizer.ERROR_NO_MATCH
                                    || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)) {
                            bestResult.set(partialResult.get());
                        }
                    }
                    if (finished.compareAndSet(false, true)) {
                        cleanupRecognizer(recognizer, readSide, activeRef);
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
                    done.countDown();
                }
            }
        });

        try {
            long timeoutMs = Math.min(9_000L, PIPE_TIMEOUT_MS + (pcm.length * 550L) / SAMPLE_RATE);
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (System.currentTimeMillis() < deadline) {
                if (cancelled.getAsBoolean()) {
                    main.post(() -> cleanupRecognizer(activeRef.get(), readSide, activeRef));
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
                main.post(() -> cleanupRecognizer(activeRef.get(), readSide, activeRef));
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            main.post(() -> cleanupRecognizer(activeRef.get(), readSide, activeRef));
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
                                  CountDownLatch readyForAudio, BooleanSupplier cancelled) {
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
            }
            out.flush();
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
        ArrayList<String> matches = bundle.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        if (matches != null) {
            for (String m : matches) {
                if (m != null && !m.trim().isEmpty()) {
                    out.add(m.trim());
                }
            }
        }
        if (out.isEmpty()) {
            String[] arr = bundle.getStringArray(SpeechRecognizer.RESULTS_RECOGNITION);
            if (arr != null) {
                for (String m : arr) {
                    if (m != null && !m.trim().isEmpty()) {
                        out.add(m.trim());
                    }
                }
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
        ArrayList<String> list = bundle.getStringArrayList(key);
        if (list != null) {
            for (String item : list) {
                if (item != null && !item.trim().isEmpty()) {
                    return item.trim();
                }
            }
        }
        CharSequence single = bundle.getCharSequence(key);
        if (single != null && !single.toString().trim().isEmpty()) {
            return single.toString().trim();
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

    private static String keysOf(Bundle bundle) {
        if (bundle == null) {
            return "null";
        }
        try {
            Set<String> keys = bundle.keySet();
            return keys != null ? keys.toString() : "[]";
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
