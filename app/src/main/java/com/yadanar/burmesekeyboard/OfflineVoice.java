package com.yadanar.burmesekeyboard;

import android.content.Context;
import android.content.res.AssetManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;

import org.json.JSONException;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;

final class OfflineVoice {
    interface Listener {
        void onLevel(float level);
        void onSegmentText(String text);
        void onProcessing(int engineMessage);
        void onFinished(boolean producedText);
        void onError(int message);
    }

    static final class Session {
        private volatile boolean stopRequested;
        private volatile boolean cancelled;
        private OrtSession.RunOptions running;
        private RajSpeech.CancelToken rajCancel;

        void stop() {
            stopRequested = true;
        }

        synchronized void cancel() {
            cancelled = true;
            stopRequested = true;
            if (rajCancel != null) {
                rajCancel.cancel();
            }
            if (running != null) {
                try {
                    running.setTerminate(true);
                } catch (OrtException error) {
                    Log.w("BurmeseDictation", "Could not stop inference immediately", error);
                }
            }
        }

        synchronized OrtSession.RunOptions beginInference() throws OrtException {
            if (!cancelled) {
                running = new OrtSession.RunOptions();
            }
            return running;
        }

        synchronized void endInference() {
            if (running != null) {
                running.close();
                running = null;
            }
        }

        synchronized RajSpeech.CancelToken beginRajInference() {
            if (!cancelled) {
                rajCancel = new RajSpeech.CancelToken();
            }
            return rajCancel;
        }

        synchronized void endRajInference() {
            if (rajCancel != null) {
                rajCancel.close();
                rajCancel = null;
            }
        }
    }

    private static final int RATE = 16_000;
    private static final int FRAME = RATE / 50; // 320 samples (20 ms)
    private static final int STARTUP_SKIP_FRAMES = 3; // 60 ms tap/pop skip
    private static final int PRE_ROLL_FRAMES = 18; // 360 ms pre-speech buffer
    private static final int MIN_SPEECH_FRAMES = 3; // 60 ms onset confirmation
    private static final int MIN_VALID_PHRASE_SAMPLES = RATE / 5; // 200 ms minimum voiced speech
    private static final int PHRASE_SILENCE_FRAMES = 42; // 840 ms pause commits live phrase
    private static final int RETAINED_SILENCE_SAMPLES = RATE / 4; // 250 ms tail padding
    private static final int WAIT_INITIAL_SPEECH_FRAMES = 400; // 8.0 s initial wait
    private static final int WAIT_NEXT_PHRASE_FRAMES = 95; // +1.9 s after a committed phrase (~2.74 s total)
    private static final int MAX_PHRASE_SAMPLES = RATE * 10; // 10 s per streamed chunk
    private static final int MAX_SESSION_FRAMES = 3_000; // 60 s continuous session cap
    private static final long IDLE_RELEASE_MS = 120_000L;
    private static final short[] END_MARKER = new short[0];

    private final Context appContext;
    private final AssetManager assets;
    private final OnlineVoice online;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Runnable releaseIdleModel = () -> worker.execute(this::unloadModel);
    private VoicePolisher polisher;
    private NaraSpeech model;
    private RajSpeech raj;

    OfflineVoice(Context context) {
        this.appContext = context.getApplicationContext();
        this.assets = this.appContext.getAssets();
        this.online = new OnlineVoice(this.appContext);
    }

    enum EngineMode { GOOGLE_ONLINE, RAJ_OFFLINE, NARA_OFFLINE }

    EngineMode activeEngineHint() {
        if (online.isReadyToTry()) {
            return EngineMode.GOOGLE_ONLINE;
        }
        return RajSpeech.isCpuSupported() && RajAssets.findReadyDirectory(appContext) != null
            ? EngineMode.RAJ_OFFLINE : EngineMode.NARA_OFFLINE;
    }

    void registerNetworkListener(Runnable onChanged) {
        online.registerNetworkListener(onChanged);
    }

    void warmUp() {
        online.probeSupportAsync();
        main.removeCallbacks(releaseIdleModel);
        if (!worker.isShutdown()) {
            worker.execute(() -> {
                try {
                    ensurePolisher();
                    // Keep heavyweight local models unloaded while Google online voice is active;
                    // pre-warm Raj/Nara immediately when offline so local dictation is instant.
                    if (!online.isReadyToTry()) {
                        File rajDir = RajSpeech.isCpuSupported() ? RajAssets.findReadyDirectory(appContext) : null;
                        if (rajDir != null) {
                            ensureRaj(rajDir);
                        } else {
                            ensureModel();
                        }
                    }
                } catch (IOException | JSONException | OrtException | RuntimeException | LinkageError error) {
                    Log.w("BurmeseDictation", "Warm-up skipped", error);
                }
            });
            main.postDelayed(releaseIdleModel, IDLE_RELEASE_MS);
        }
    }

    Session start(DictationContext initialContext, Listener listener) {
        main.removeCallbacks(releaseIdleModel);
        Session session = new Session();
        BlockingQueue<short[]> segments = new LinkedBlockingQueue<>();
        final boolean[] captureFailed = {false};
        final boolean[] hadAudioFrames = {false};

        Thread captureThread = new Thread(() -> {
            try {
                captureLoop(session, segments, hadAudioFrames, listener);
            } catch (RuntimeException error) {
                captureFailed[0] = true;
                if (!session.cancelled) {
                    Log.e("BurmeseDictation", "Microphone capture failed", error);
                }
            } finally {
                segments.offer(END_MARKER);
            }
        }, "BurmeseVoiceCapture");
        captureThread.setPriority(Thread.MAX_PRIORITY - 1);
        captureThread.start();

        worker.execute(() -> {
            try {
                transcribeSegments(session, initialContext, segments, captureFailed, hadAudioFrames, listener);
            } catch (IOException | JSONException | OrtException | RuntimeException | LinkageError error) {
                session.stop();
                if (!session.cancelled) {
                    Log.e("BurmeseDictation", "Voice input failed", error);
                }
                post(session, () -> listener.onError(R.string.voice_failed));
            } finally {
                main.post(() -> {
                    main.removeCallbacks(releaseIdleModel);
                    if (!worker.isShutdown()) {
                        main.postDelayed(releaseIdleModel, IDLE_RELEASE_MS);
                    }
                });
            }
        });
        return session;
    }

    void close() {
        online.unregisterNetworkListener();
        main.removeCallbacks(releaseIdleModel);
        worker.execute(this::unloadModel);
        worker.shutdown();
    }

    synchronized VoicePolisher getPolisher() {
        if (polisher == null) {
            try {
                polisher = new VoicePolisher(assets);
            } catch (IOException ignored) {}
        }
        return polisher;
    }

    private synchronized void ensurePolisher() throws IOException {
        if (polisher == null) {
            polisher = new VoicePolisher(assets);
        }
    }

    private void ensureModel() throws IOException, JSONException, OrtException {
        ensurePolisher();
        if (model == null) {
            model = new NaraSpeech(assets, polisher);
        }
    }

    private void ensureRaj(File dir) throws IOException {
        ensurePolisher();
        if (raj == null) {
            raj = new RajSpeech(dir);
        }
    }

    private void transcribeSegments(Session session, DictationContext initialContext,
                                    BlockingQueue<short[]> segments, boolean[] captureFailed,
                                    boolean[] hadAudioFrames, Listener listener)
            throws IOException, JSONException, OrtException {
        ensurePolisher();
        DictationContext rollingContext = initialContext != null ? initialContext : DictationContext.EMPTY;
        boolean producedAnyText = false;
        boolean sawAnySegment = false;

        while (!session.cancelled) {
            short[] audio;
            try {
                audio = segments.take();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
            if (audio == END_MARKER) {
                break;
            }
            sawAnySegment = true;
            if (session.stopRequested) {
                post(session, () -> listener.onProcessing(processingLabelFor(activeEngineHint())));
            }
            String text = null;
            File rajDir = RajSpeech.isCpuSupported() ? RajAssets.findReadyDirectory(appContext) : null;
            boolean hasRaj = rajDir != null;
            // 1. Online: use Google SpeechRecognizer first for low-latency cloud transcription.
            if (!session.cancelled && online.isReadyToTry()) {
                post(session, () -> listener.onProcessing(R.string.voice_processing_google));
                boolean allowEnglishFallback = !rollingContext.burmeseKeyboard;
                String onlineRaw = online.transcribeSegment(
                    audio, rollingContext, allowEnglishFallback, () -> session.cancelled);
                if (onlineRaw != null && !session.cancelled) {
                    if (onlineRaw.contains("***") && hasRaj) {
                        Log.i("BurmeseDictation", "OnlineVoice masked word detected, routing to Raj AI");
                    } else if (hasRaj && rollingContext.burmeseKeyboard
                            && !OnlineVoice.containsBurmeseScript(onlineRaw)) {
                        Log.i("BurmeseDictation",
                            "OnlineVoice returned non-Burmese text on Burmese layout ("
                            + onlineRaw + "), routing to bilingual Raj AI");
                    } else {
                        String polished = polisher.polish(onlineRaw, rollingContext).trim();
                        if (hasRecognizedText(polished)) {
                            text = polished;
                            Log.i("BurmeseDictation", "Voice route: Google Online");
                        }
                    }
                }
            }
            // 2. Offline, code-switched fallback, or Google empty/error fallback: local Raj-0.6B LLM.
            if (!hasRecognizedText(text) && hasRaj && !session.cancelled) {
                post(session, () -> listener.onProcessing(R.string.voice_processing_raj));
                try {
                    ensureRaj(rajDir);
                    RajSpeech.CancelToken token = session.beginRajInference();
                    if (token != null) {
                        try {
                            String rawRaj = raj.transcribe(audio, token);
                            if (hasRecognizedText(rawRaj) && !session.cancelled) {
                                text = polisher.polish(rawRaj, rollingContext).trim();
                                Log.i("BurmeseDictation", "Voice route: Raj Offline LLM");
                            }
                        } finally {
                            session.endRajInference();
                        }
                    }
                } catch (IOException | RuntimeException | LinkageError error) {
                    Log.w("BurmeseDictation", "Raj inference fallback to Nara", error);
                }
            }
            // 3. Final offline fallback: bundled Nara SAR ONNX.
            if (!hasRecognizedText(text) && !session.cancelled) {
                post(session, () -> listener.onProcessing(R.string.voice_processing_nara));
                ensureModel();
                OrtSession.RunOptions options = session.beginInference();
                if (options == null) {
                    return;
                }
                try {
                    text = model.transcribe(audio, rollingContext, options, () -> session.cancelled).trim();
                    if (hasRecognizedText(text)) {
                        Log.i("BurmeseDictation", "Voice route: Nara Offline SAR");
                    }
                } finally {
                    session.endInference();
                }
            }
            if (session.cancelled) {
                return;
            }
            if (hasRecognizedText(text)) {
                producedAnyText = true;
                rollingContext = rollingContext.afterSpeech(text, true);
                final String committed = text;
                post(session, () -> listener.onSegmentText(committed));
            }
        }

        if (session.cancelled) {
            return;
        }
        if (captureFailed[0] && !producedAnyText) {
            post(session, () -> listener.onError(R.string.voice_failed));
            return;
        }
        if (!producedAnyText) {
            int msg = sawAnySegment || hadAudioFrames[0] ? R.string.voice_no_text : R.string.voice_empty;
            post(session, () -> listener.onError(msg));
            return;
        }
        final boolean ok = producedAnyText;
        post(session, () -> listener.onFinished(ok));
    }

    private static boolean hasRecognizedText(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        return text.codePoints().anyMatch(cp ->
            (cp >= 0x1000 && cp <= 0x102A)
            || (cp >= 0x1040 && cp <= 0x1049)
            || (cp >= 'A' && cp <= 'Z')
            || (cp >= 'a' && cp <= 'z')
            || (cp >= '0' && cp <= '9'));
    }

    private void post(Session session, Runnable callback) {
        main.post(() -> {
            if (!session.cancelled) {
                callback.run();
            }
        });
    }

    private void unloadModel() {
        if (raj != null) {
            try {
                raj.close();
            } catch (RuntimeException error) {
                Log.w("BurmeseDictation", "Could not release Raj speech session", error);
            } finally {
                raj = null;
            }
        }
        if (model != null) {
            try {
                model.close();
            } catch (OrtException error) {
                Log.w("BurmeseDictation", "Could not release offline speech session", error);
            } finally {
                model = null;
            }
        }
    }

    private void captureLoop(Session session, BlockingQueue<short[]> segments,
                             boolean[] hadVoiceAttempt, Listener listener) {
        int minBytes = AudioRecord.getMinBufferSize(
            RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (minBytes <= 0) {
            throw new IllegalStateException("No 16 kHz microphone input");
        }
        AudioRecord mic = new AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            .setAudioFormat(new AudioFormat.Builder()
                .setSampleRate(RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .build())
            .setBufferSizeInBytes(Math.max(minBytes, FRAME * 2 * 16))
            .build();

        try {
            mic.startRecording();
            if (mic.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                throw new IllegalStateException("Microphone failed to start");
            }
            streamPhrases(mic, session, segments, hadVoiceAttempt, listener);
        } finally {
            try {
                if (mic.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                    mic.stop();
                }
            } finally {
                mic.release();
            }
        }
    }

    private void streamPhrases(AudioRecord mic, Session session, BlockingQueue<short[]> segments,
                               boolean[] hadVoiceAttempt, Listener listener) {
        short[] rawFrame = new short[FRAME];
        short[][] preRoll = new short[PRE_ROLL_FRAMES][FRAME];
        int preRollIndex = 0;
        int preRollFilled = 0;

        short[] phraseBuffer = new short[MAX_PHRASE_SAMPLES + FRAME * PRE_ROLL_FRAMES];
        int phraseLen = 0;
        int lastVoiceEndInPhrase = 0;

        boolean inSpeech = false;
        boolean committedAnySegment = false;
        int consecutiveVoice = 0;
        int silenceFrames = 0;
        int totalFrames = 0;

        // 60 Hz 1st-order high-pass filter state: alpha = exp(-2*pi*60/16000) ≈ 0.9767
        double hpPrevX = 0.0;
        double hpPrevY = 0.0;
        double preEmphPrev = 0.0;

        float noiseFloor = -1f;
        float smoothLevel = 0f;

        while (totalFrames < MAX_SESSION_FRAMES && !session.stopRequested && !session.cancelled) {
            int read = mic.read(rawFrame, 0, FRAME, AudioRecord.READ_BLOCKING);
            if (read <= 0) {
                throw new IllegalStateException("Microphone read failed (" + read + ")");
            }
            if (read < FRAME) {
                Arrays.fill(rawFrame, read, FRAME, (short) 0);
            }

            // Compute 60 Hz HPF + pre-emphasis strictly for VAD/meter so initial plosive bursts
            // ("ပ", "တ", "က", "စ") are preserved in clean raw PCM for speech decoders.
            double speechBandSq = 0.0;
            for (int i = 0; i < read; i++) {
                double x = rawFrame[i];
                double y = 0.9767 * (hpPrevY + x - hpPrevX);
                hpPrevX = x;
                hpPrevY = y;

                double emph = y - 0.95 * preEmphPrev;
                preEmphPrev = y;
                speechBandSq += emph * emph;
            }

            totalFrames++;
            if (totalFrames <= STARTUP_SKIP_FRAMES) {
                continue;
            }

            float speechRms = (float) Math.sqrt(speechBandSq / read);
            if (noiseFloor < 0f) {
                noiseFloor = Math.max(22f, Math.min(400f, speechRms));
            }

            // UI level meter update every ~40 ms
            float normLevel = Math.min(1f, Math.max(0f,
                (speechRms - noiseFloor) / Math.max(120f, noiseFloor * 4.5f)));
            smoothLevel = smoothLevel * 0.6f + normLevel * 0.4f;
            if ((totalFrames & 1) == 0) {
                final float lv = smoothLevel;
                post(session, () -> listener.onLevel(lv));
            }

            double onsetThreshold = Math.max(42.0, noiseFloor * 2.15);
            double sustainThreshold = Math.max(30.0, noiseFloor * 1.60);
            boolean voiced = speechRms >= (inSpeech ? sustainThreshold : onsetThreshold);

            if (!inSpeech) {
                // Save clean raw frame into pre-roll circular buffer
                System.arraycopy(rawFrame, 0, preRoll[preRollIndex], 0, FRAME);
                preRollIndex = (preRollIndex + 1) % PRE_ROLL_FRAMES;
                if (preRollFilled < PRE_ROLL_FRAMES) {
                    preRollFilled++;
                }

                if (voiced) {
                    consecutiveVoice++;
                    if (consecutiveVoice >= MIN_SPEECH_FRAMES) {
                        inSpeech = true;
                        hadVoiceAttempt[0] = true;
                        silenceFrames = 0;
                        phraseLen = 0;
                        // Prepend pre-roll so soft word-initial Burmese consonants are never clipped!
                        int startSlot = (preRollIndex - preRollFilled + PRE_ROLL_FRAMES) % PRE_ROLL_FRAMES;
                        for (int k = 0; k < preRollFilled; k++) {
                            short[] slot = preRoll[(startSlot + k) % PRE_ROLL_FRAMES];
                            System.arraycopy(slot, 0, phraseBuffer, phraseLen, FRAME);
                            phraseLen += FRAME;
                        }
                        lastVoiceEndInPhrase = phraseLen;
                    }
                } else {
                    consecutiveVoice = Math.max(0, consecutiveVoice - 1);
                    silenceFrames++;
                    float alpha = speechRms < noiseFloor ? 0.10f : 0.02f;
                    noiseFloor = Math.max(18f, Math.min(550f, noiseFloor * (1f - alpha) + speechRms * alpha));

                    int maxWait = committedAnySegment ? WAIT_NEXT_PHRASE_FRAMES : WAIT_INITIAL_SPEECH_FRAMES;
                    if (silenceFrames >= maxWait) {
                        break;
                    }
                }
            } else {
                if (phraseLen + read <= phraseBuffer.length) {
                    System.arraycopy(rawFrame, 0, phraseBuffer, phraseLen, read);
                    phraseLen += read;
                }
                if (voiced) {
                    silenceFrames = 0;
                    lastVoiceEndInPhrase = phraseLen;
                } else {
                    silenceFrames++;
                    if (speechRms < noiseFloor) {
                        noiseFloor = Math.max(18f, noiseFloor * 0.94f + speechRms * 0.06f);
                    }
                }

                boolean pauseComplete = silenceFrames >= PHRASE_SILENCE_FRAMES;
                boolean maxChunkReached = phraseLen >= MAX_PHRASE_SAMPLES && silenceFrames >= 6;
                if (pauseComplete || maxChunkReached || phraseLen >= phraseBuffer.length - FRAME) {
                    int endSample = Math.min(phraseLen, lastVoiceEndInPhrase + RETAINED_SILENCE_SAMPLES);
                    if (endSample >= MIN_VALID_PHRASE_SAMPLES) {
                        segments.offer(Arrays.copyOf(phraseBuffer, endSample));
                        committedAnySegment = true;
                    }
                    inSpeech = false;
                    consecutiveVoice = 0;
                    silenceFrames = 0;
                    phraseLen = 0;
                    preRollFilled = 0;
                }
            }
        }

        post(session, () -> listener.onLevel(0f));
        if (session.cancelled) {
            return;
        }
        if (inSpeech && phraseLen >= MIN_VALID_PHRASE_SAMPLES) {
            // Trim final 40 ms if user tapped the screen button to stop, avoiding tap click.
            int safeEnd = session.stopRequested ? Math.max(MIN_VALID_PHRASE_SAMPLES, phraseLen - FRAME * 2) : phraseLen;
            int endSample = Math.min(safeEnd, lastVoiceEndInPhrase + RETAINED_SILENCE_SAMPLES);
            segments.offer(Arrays.copyOf(phraseBuffer, endSample));
        }
        if (session.stopRequested || !segments.isEmpty()) {
            post(session, () -> listener.onProcessing(processingLabelFor(activeEngineHint())));
        }
    }

    private static int processingLabelFor(EngineMode mode) {
        switch (mode) {
            case GOOGLE_ONLINE: return R.string.voice_processing_google;
            case RAJ_OFFLINE: return R.string.voice_processing_raj;
            default: return R.string.voice_processing_nara;
        }
    }
}
