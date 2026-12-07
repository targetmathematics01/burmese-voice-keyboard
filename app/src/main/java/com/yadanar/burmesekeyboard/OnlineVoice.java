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
import android.speech.RecognitionService;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.util.Log;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/**
 * Zero-API-key, zero-toggle hybrid recognizer that streams captured PCM audio to Android's
 * built-in SpeechRecognizer (auto-routing between Burmese and English without any toggle)
 * and yields immediately back to offline Nara SAR on any network or empty response.
 */
final class OnlineVoice {
    private static final String TAG = "BurmeseDictation";
    private static final String GOOGLE_TTS_PKG = "com.google.android.tts";
    private static final String GOOGLE_TTS_CLS =
        "com.google.android.apps.speech.tts.googletts.service.GoogleTTSRecognitionService";
    private static final int SAMPLE_RATE = 16_000;
    private static final int PIPE_TIMEOUT_MS = 4_000;
    private static final int TRAILING_SILENCE_SAMPLES = SAMPLE_RATE * 2 / 5; // 400 ms EOS pad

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
     * Automatically tries primary locale then alternate locale ("en-US" <-> "my-MM") if the
     * first locale returns an empty transcript, with zero user toggles.
     */
    String transcribeSegment(short[] pcm, DictationContext context, BooleanSupplier cancelled) {
        if (!isReadyToTry() || pcm == null || pcm.length == 0 || cancelled.getAsBoolean()) {
            return null;
        }
        String primary = inferPreferredLocale(context);
        String secondary = "en-US".equals(primary) ? "my-MM" : "en-US";
        boolean[] abortFallback = {false};

        String result = recognizeWithLocale(primary, pcm, context, cancelled, abortFallback);
        if (result == null && !abortFallback[0] && isReadyToTry() && !cancelled.getAsBoolean()) {
            result = recognizeWithLocale(secondary, pcm, context, cancelled, new boolean[]{false});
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
        final AtomicReference<String> bestResult = new AtomicReference<>(null);
        final AtomicReference<String> partialResult = new AtomicReference<>(null);
        final AtomicReference<SpeechRecognizer> activeRef = new AtomicReference<>(null);

        final Thread writerThread = new Thread(() -> streamPcm(writeSide, pcm, cancelled), "OnlineVoicePipe");
        writerThread.start();

        main.post(() -> {
            if (cancelled.getAsBoolean()) {
                closeQuietly(readSide);
                done.countDown();
                return;
            }
            SpeechRecognizer recognizer = createRecognizer();
            if (recognizer == null) {
                closeQuietly(readSide);
                done.countDown();
                return;
            }
            activeRef.set(recognizer);
            recognizer.setRecognitionListener(new RecognitionListener() {
                @Override public void onReadyForSpeech(Bundle params) {}
                @Override public void onBeginningOfSpeech() {}
                @Override public void onRmsChanged(float rmsdB) {}
                @Override public void onBufferReceived(byte[] buffer) {}
                @Override public void onEndOfSpeech() {}
                @Override public void onEvent(int eventType, Bundle params) {}

                @Override
                public void onPartialResults(Bundle partialResults) {
                    String text = firstNonEmptyMatch(partialResults);
                    if (text != null) {
                        partialResult.set(text);
                    }
                }

                @Override
                public void onResults(Bundle results) {
                    ArrayList<String> matches = results != null
                        ? results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) : null;
                    float[] scores = results != null
                        ? results.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES) : null;
                    String text = firstNonEmptyMatch(results);
                    Log.i(TAG, "OnlineVoice[" + locale + "] matches=" + matches
                        + " scores=" + (scores != null ? Arrays.toString(scores) : "null")
                        + " partial=" + partialResult.get());
                    bestResult.set(text != null ? text : partialResult.get());
                    cleanupRecognizer(recognizer, readSide, activeRef);
                    done.countDown();
                }

                @Override
                public void onError(int error) {
                    Log.w(TAG, "OnlineVoice[" + locale + "] error=" + error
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
                    if (bestResult.get() == null && partialResult.get() != null
                            && (error == SpeechRecognizer.ERROR_NO_MATCH
                                || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)) {
                        bestResult.set(partialResult.get());
                    }
                    cleanupRecognizer(recognizer, readSide, activeRef);
                    done.countDown();
                }
            });

            try {
                Intent intent = buildIntent(locale, context);
                intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, readSide);
                intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, SAMPLE_RATE);
                intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1);
                intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT);
                recognizer.startListening(intent);
            } catch (RuntimeException error) {
                Log.w(TAG, "OnlineVoice startListening failed", error);
                abortSecondary[0] = true;
                cleanupRecognizer(recognizer, readSide, activeRef);
                done.countDown();
            }
        });

        try {
            long timeoutMs = Math.min(7_500L, PIPE_TIMEOUT_MS + (pcm.length * 350L) / SAMPLE_RATE);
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
                main.post(() -> cleanupRecognizer(activeRef.get(), readSide, activeRef));
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            main.post(() -> cleanupRecognizer(activeRef.get(), readSide, activeRef));
            return null;
        } finally {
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

        if (Build.VERSION.SDK_INT >= 33) {
            ArrayList<String> biasing = buildBiasingStrings(context);
            if (!biasing.isEmpty()) {
                intent.putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, biasing);
            }
        }
        return intent;
    }

    private static String inferPreferredLocale(DictationContext context) {
        if (context == null || context.burmeseKeyboard) {
            return "my-MM";
        }
        for (int i = 0; i < context.rawBefore.length(); i++) {
            if (NaraSyllables.isBurmeseScript(context.rawBefore.charAt(i))) {
                return "my-MM";
            }
        }
        return "en-US";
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

    private static void streamPcm(ParcelFileDescriptor writeSide, short[] pcm, BooleanSupplier cancelled) {
        byte[] chunk = new byte[3200];
        try (OutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(writeSide)) {
            int offset = 0;
            while (offset < pcm.length && !cancelled.getAsBoolean()) {
                int samples = Math.min(chunk.length / 2, pcm.length - offset);
                for (int i = 0; i < samples; i++) {
                    short s = pcm[offset + i];
                    chunk[i * 2] = (byte) (s & 0xff);
                    chunk[i * 2 + 1] = (byte) ((s >>> 8) & 0xff);
                }
                out.write(chunk, 0, samples * 2);
                offset += samples;
            }
            if (!cancelled.getAsBoolean()) {
                Arrays.fill(chunk, (byte) 0);
                int remainingSilence = TRAILING_SILENCE_SAMPLES * 2;
                while (remainingSilence > 0 && !cancelled.getAsBoolean()) {
                    int n = Math.min(chunk.length, remainingSilence);
                    out.write(chunk, 0, n);
                    remainingSilence -= n;
                }
            }
            out.flush();
        } catch (IOException ignored) {
            // Broken pipe is expected if recognizer canceled or finished early.
        }
    }

    private static String firstNonEmptyMatch(Bundle bundle) {
        if (bundle == null) {
            return null;
        }
        ArrayList<String> matches = bundle.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        if (matches == null || matches.isEmpty()) {
            return null;
        }
        for (String match : matches) {
            if (match != null && !match.trim().isEmpty()) {
                return match.trim();
            }
        }
        return null;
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
