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
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;

final class OfflineVoice {
    interface Listener {
        void onLevel(float level);
        /** Live, not-yet-final text to show underlined while the user is still speaking. */
        void onPartialText(String text);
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
        private OnlineVoice.DirectMicSession directMic;
        private GeminiCorrector.StreamHandle geminiStream;

        synchronized void attachGeminiStream(GeminiCorrector.StreamHandle stream) {
            if (cancelled) {
                if (stream != null) {
                    stream.cancel();
                }
                return;
            }
            this.geminiStream = stream;
        }

        synchronized void detachGeminiStream(GeminiCorrector.StreamHandle stream) {
            if (this.geminiStream == stream) {
                this.geminiStream = null;
            }
        }

        synchronized void attachDirectMic(OnlineVoice.DirectMicSession session) {
            if (cancelled) {
                if (session != null) {
                    session.cancel();
                }
                return;
            }
            this.directMic = session;
            if (stopRequested && session != null) {
                session.stop();
            }
        }

        void stop() {
            stopRequested = true;
            OnlineVoice.DirectMicSession dm;
            synchronized (this) {
                dm = directMic;
            }
            if (dm != null) {
                dm.stop();
            }
        }

        synchronized void cancel() {
            cancelled = true;
            stopRequested = true;
            if (geminiStream != null) {
                geminiStream.cancel();
                geminiStream = null;
            }
            if (directMic != null) {
                directMic.cancel();
                directMic = null;
            }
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
    private static final int PRE_ROLL_FRAMES = 22; // 440 ms pre-speech buffer
    private static final int MIN_SPEECH_FRAMES = 3; // 60 ms onset confirmation
    private static final int MIN_VALID_PHRASE_SAMPLES = RATE / 5; // 200 ms minimum voiced speech
    private static final int SHORT_PHRASE_SILENCE_FRAMES = 38; // < 4 s phrase: 0.76 s pause ends it (> 400 ms tail)
    private static final int MID_PHRASE_SILENCE_FRAMES = 28; // 4-8 s phrase: 0.56 s pause
    private static final int LONG_PHRASE_SILENCE_FRAMES = 24; // > 8 s phrase: 0.48 s pause (safely > 400 ms tail)
    private static final int SOFT_PHRASE_SAMPLES = RATE * 8; // > 8 s: commit cleanly on 120 ms gap
    private static final int RETAINED_SILENCE_SAMPLES = RATE * 2 / 5; // 400 ms tail padding
    private static final int WAIT_INITIAL_SPEECH_FRAMES = 400; // 8.0 s initial wait
    private static final int WAIT_NEXT_PHRASE_FRAMES = 75; // +1.5 s after a committed phrase
    private static final int MAX_PHRASE_SAMPLES = RATE * 18; // hard cap; continues seamlessly into next phrase
    private static final int MAX_SESSION_FRAMES = 3_000; // 60 s continuous session cap
    private static final long IDLE_RELEASE_MS = 120_000L;

    /** One captured phrase: full raw PCM (for Raj/Nara) plus its live Google session (if any). */
    private static final class CapturedSegment {
        final short[] pcm;
        final int voicedSamples;
        final OnlineVoice.LiveSession liveOnline;

        CapturedSegment(short[] pcm, int voicedSamples, OnlineVoice.LiveSession liveOnline) {
            this.pcm = pcm;
            this.voicedSamples = voicedSamples;
            this.liveOnline = liveOnline;
        }
    }

    private static final CapturedSegment END_SEGMENT = new CapturedSegment(new short[0], 0, null);

    private final Context appContext;
    private final AssetManager assets;
    private final OnlineVoice online;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService warmupWorker = Executors.newSingleThreadExecutor();
    private final Runnable releaseIdleModel = () -> worker.execute(this::unloadModel);
    private VoicePolisher polisher;
    private NaraSpeech model;
    private RajSpeech raj;

    OfflineVoice(Context context) {
        this.appContext = context.getApplicationContext();
        this.assets = this.appContext.getAssets();
        this.online = new OnlineVoice(this.appContext);
    }

    enum EngineMode { GEMINI_ONLINE, GOOGLE_ONLINE, RAJ_OFFLINE, NARA_OFFLINE }

    private boolean isGeminiConfigured() {
        android.content.SharedPreferences prefs =
            appContext.getSharedPreferences(GeminiCorrector.PREFS, Context.MODE_PRIVATE);
        return !prefs.getString(GeminiCorrector.PREF_KEY, "").isEmpty()
            && !prefs.getString(GeminiCorrector.PREF_MODEL, "").isEmpty();
    }

    EngineMode activeEngineHint() {
        if (isGeminiConfigured() && online.isOnlineValidated()) {
            return EngineMode.GEMINI_ONLINE;
        }
        if (online.isDirectMicReady()) {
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
        if (!warmupWorker.isShutdown()) {
            warmupWorker.execute(() -> {
                try {
                    ensurePolisher();
                    if (online.isOnlineValidated() && isGeminiConfigured()) {
                        android.content.SharedPreferences prefs =
                            appContext.getSharedPreferences(GeminiCorrector.PREFS, Context.MODE_PRIVATE);
                        GeminiCorrector.upgradeAudioModelsIfNeeded(prefs);
                        GeminiCorrector.preconnect(prefs.getString(GeminiCorrector.PREF_KEY, ""));
                    }
                    // Keep heavyweight local models unloaded while online voice is active;
                    // pre-warm Raj/Nara immediately when offline so local dictation is instant.
                    if (!online.isDirectMicReady() && !isGeminiConfigured()) {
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
        final DictationContext liveContext = initialContext != null ? initialContext : DictationContext.EMPTY;

        // Mode B (Online + no Gemini key): Gboard-style direct microphone SpeechRecognizer
        // (zero AudioRecord, zero pipe, native noise filter & continuous segments).
        if (!isGeminiConfigured() && online.isDirectMicReady()) {
            final DictationContext[] rolling = {liveContext};
            OnlineVoice.DirectMicSession dm = online.startDirectMicSession(liveContext,
                new OnlineVoice.DirectListener() {
                    @Override
                    public void onLevel(float level) {
                        if (!session.cancelled) {
                            listener.onLevel(level);
                        }
                    }

                    @Override
                    public void onPartial(String text) {
                        if (!session.cancelled) {
                            listener.onPartialText(MixedSpeechFixer.fix(text));
                        }
                    }

                    @Override
                    public void onSegment(String text) {
                        if (session.cancelled || text == null || text.trim().isEmpty()) {
                            return;
                        }
                        String fixed = MixedSpeechFixer.fix(text);
                        VoicePolisher p = polisher;
                        String out = p != null ? p.polish(fixed, rolling[0]).trim() : fixed.trim();
                        if (hasRecognizedText(out)) {
                            rolling[0] = rolling[0].afterSpeech(out, true);
                            Log.i("BurmeseDictation", "Voice route: Google Direct Mic");
                            listener.onSegmentText(out);
                        }
                    }

                    @Override
                    public void onFinished(boolean producedText) {
                        if (!session.cancelled) {
                            listener.onFinished(producedText);
                        }
                    }

                    @Override
                    public void onError(OnlineVoice.DirectError error) {
                        if (!session.cancelled) {
                            int msg = error == OnlineVoice.DirectError.EMPTY ? R.string.voice_empty
                                : error == OnlineVoice.DirectError.FAILED ? R.string.voice_failed
                                : R.string.voice_no_text;
                            listener.onError(msg);
                        }
                    }
                });
            if (dm != null) {
                session.attachDirectMic(dm);
                return session;
            }
        }

        // Mode A (Online + Gemini key: direct WAV/AAC audio to Gemini) or Mode C (Offline: Raj/Nara).
        final boolean useGeminiAudio = isGeminiConfigured() && online.isOnlineValidated();
        BlockingQueue<CapturedSegment> segments = new LinkedBlockingQueue<>();
        final boolean[] captureFailed = {false};
        final boolean[] hadAudioFrames = {false};

        Thread captureThread = new Thread(() -> {
            try {
                captureLoop(session, segments, hadAudioFrames, listener, liveContext, !useGeminiAudio);
            } catch (RuntimeException error) {
                captureFailed[0] = true;
                if (!session.cancelled) {
                    Log.e("BurmeseDictation", "Microphone capture failed", error);
                }
            } finally {
                segments.offer(END_SEGMENT);
            }
        }, "BurmeseVoiceCapture");
        captureThread.setPriority(Thread.MAX_PRIORITY - 1);
        captureThread.start();

        worker.execute(() -> {
            try {
                transcribeSegments(session, initialContext, segments, captureFailed, hadAudioFrames,
                    useGeminiAudio, listener);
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
        warmupWorker.shutdown();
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
                                    BlockingQueue<CapturedSegment> segments, boolean[] captureFailed,
                                    boolean[] hadAudioFrames, boolean useGeminiAudio, Listener listener)
            throws IOException, JSONException, OrtException {
        try {
            transcribeSegmentsInner(session, initialContext, segments, captureFailed, hadAudioFrames,
                useGeminiAudio, listener);
        } finally {
            // Never leak live Google sessions left in the queue on cancel / exception.
            CapturedSegment leftover;
            while ((leftover = segments.poll()) != null) {
                if (leftover.liveOnline != null) {
                    leftover.liveOnline.cancel();
                }
            }
        }
    }

    private void transcribeSegmentsInner(Session session, DictationContext initialContext,
                                         BlockingQueue<CapturedSegment> segments, boolean[] captureFailed,
                                         boolean[] hadAudioFrames, boolean useGeminiAudio, Listener listener)
            throws IOException, JSONException, OrtException {
        if (!useGeminiAudio) {
            ensurePolisher();
        }
        DictationContext rollingContext = initialContext != null ? initialContext : DictationContext.EMPTY;
        boolean producedAnyText = false;
        boolean sawAnySegment = false;

        while (!session.cancelled) {
            CapturedSegment seg;
            try {
                seg = segments.take();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
            if (seg == END_SEGMENT) {
                break;
            }
            short[] audio = seg.pcm;
            sawAnySegment = true;
            if (session.stopRequested) {
                post(session, () -> listener.onProcessing(processingLabelFor(activeEngineHint())));
            }
            String text = null;
            boolean geminiHeardSilence = false;
            boolean geminiSentForSegment = false;
            File rajDir = RajSpeech.isCpuSupported() ? RajAssets.findReadyDirectory(appContext) : null;
            boolean hasRaj = rajDir != null;

            // 0. Online + Gemini key: stream compressed AAC audio directly to Gemini Flash
            //    (thinking capped per speed mode, automatic Flash-Lite fallback on 429).
            if (useGeminiAudio && !session.cancelled && online.isOnlineValidated()) {
                android.content.SharedPreferences prefs =
                    appContext.getSharedPreferences(GeminiCorrector.PREFS, Context.MODE_PRIVATE);
                String gKey = prefs.getString(GeminiCorrector.PREF_KEY, "");
                String gModel = prefs.getString(GeminiCorrector.PREF_MODEL, "");
                String gFallback = prefs.getString(GeminiCorrector.PREF_FALLBACK_MODEL, "");
                String gSpeed = prefs.getString(GeminiCorrector.PREF_SPEED_MODE, GeminiCorrector.SPEED_BALANCED);
                if (!gKey.isEmpty() && !gModel.isEmpty()) {
                    geminiSentForSegment = true;
                    post(session, () -> listener.onProcessing(R.string.voice_processing_gemini));
                    long t0 = System.currentTimeMillis();
                    GeminiCorrector.StreamHandle streamHandle = new GeminiCorrector.StreamHandle();
                    session.attachGeminiStream(streamHandle);
                    String rawGemini;
                    try {
                        rawGemini = GeminiCorrector.transcribeAudioStreaming(
                            gKey, gModel, gFallback, gSpeed, rollingContext.rawBefore,
                            audio, RATE, rollingContext.burmeseKeyboard, 10_000, streamHandle,
                            partial -> post(session, () -> listener.onPartialText(partial)),
                            () -> session.cancelled);
                    } finally {
                        session.detachGeminiStream(streamHandle);
                    }
                    if (session.cancelled) {
                        return;
                    }
                    long ms = System.currentTimeMillis() - t0;
                    if (rawGemini != null) {
                        if (rawGemini.isEmpty()) {
                            geminiHeardSilence = true;
                            Log.i("BurmeseDictation", "Gemini Direct Audio (" + ms + " ms): [silence]");
                        } else {
                            ensurePolisher();
                            String polished = polisher.polish(MixedSpeechFixer.fix(rawGemini), rollingContext).trim();
                            if (hasRecognizedText(polished)) {
                                text = polished;
                                Log.i("BurmeseDictation", "Voice route: Gemini Direct Audio ("
                                    + ms + " ms): " + text);
                            }
                        }
                    }
                }
            }

            if (session.cancelled) {
                return;
            }
            boolean allowFallbackAi = !geminiSentForSegment;
            if (!hasRecognizedText(text) && !geminiHeardSilence) {
                ensurePolisher();
            }

            // 1. Online fallback (only if Gemini Audio unavailable/failed): Google SpeechRecognizer.
            if (!hasRecognizedText(text) && !geminiHeardSilence && !session.cancelled
                    && (seg.liveOnline != null || online.isReadyToTry())) {
                post(session, () -> listener.onProcessing(R.string.voice_processing_google));
                String onlineRaw = null;
                boolean incomplete = false;
                List<String> alternatives = null;
                if (seg.liveOnline != null) {
                    OnlineVoice.RecognitionOutcome outcome = seg.liveOnline.awaitResult(() -> session.cancelled);
                    boolean networkFailure = false;
                    if (outcome != null) {
                        onlineRaw = outcome.text;
                        incomplete = outcome.incomplete;
                        networkFailure = outcome.networkFailure;
                        alternatives = outcome.alternatives;
                        if (onlineRaw == null && !hasRaj && outcome.partial != null) {
                            // Without Raj, an unfinalized Google partial still beats Nara SAR.
                            onlineRaw = outcome.partial;
                        }
                    }
                    if (onlineRaw == null && !rollingContext.burmeseKeyboard && !networkFailure
                            && !hasRaj && online.isReadyToTry() && !session.cancelled) {
                        onlineRaw = online.transcribeEnglish(audio, rollingContext, () -> session.cancelled);
                        incomplete = false;
                    }
                } else {
                    boolean allowEnglishFallback = !rollingContext.burmeseKeyboard;
                    onlineRaw = online.transcribeSegment(
                        audio, rollingContext, allowEnglishFallback, () -> session.cancelled);
                }
                if (onlineRaw != null && !session.cancelled) {
                    if (hasRaj && incomplete) {
                        Log.i("BurmeseDictation", "OnlineVoice result incomplete (" + onlineRaw
                            + "), routing full audio to Raj AI");
                    } else if (hasRaj && OnlineVoice.isLikelyTruncated(onlineRaw, seg.voicedSamples)) {
                        Log.i("BurmeseDictation", "OnlineVoice output likely truncated (" + onlineRaw
                            + " for " + (seg.voicedSamples / (float) RATE) + "s voiced), routing full audio to Raj AI");
                    } else if (onlineRaw.contains("***") && hasRaj) {
                        Log.i("BurmeseDictation", "OnlineVoice masked word detected, routing to Raj AI");
                    } else if (hasRaj && rollingContext.burmeseKeyboard
                            && !OnlineVoice.containsBurmeseScript(onlineRaw)) {
                        Log.i("BurmeseDictation",
                            "OnlineVoice returned non-Burmese text on Burmese layout ("
                            + onlineRaw + "), routing to bilingual Raj AI");
                    } else {
                        String fixed = allowFallbackAi
                            ? aiCorrect(rollingContext, MixedSpeechFixer.fix(onlineRaw), alternatives)
                            : MixedSpeechFixer.fix(onlineRaw);
                        String polished = polisher.polish(fixed, rollingContext).trim();
                        if (hasRecognizedText(polished)) {
                            text = polished;
                            Log.i("BurmeseDictation", "Voice route: Google Online");
                        }
                    }
                }
            }
            // 2. Offline, code-switched fallback, or Google empty/error fallback: local Raj-0.6B LLM.
            //    Long audio is cut at pauses into <= 9 s pieces: Raj's cost grows much faster than
            //    linearly with length (33 s took ~100 s), and each piece is shown as soon as it's ready.
            boolean committedPieces = false;
            if (!hasRecognizedText(text) && !geminiHeardSilence && hasRaj && !session.cancelled) {
                post(session, () -> listener.onProcessing(R.string.voice_processing_raj));
                try {
                    ensureRaj(rajDir);
                    List<short[]> pieces = PcmSplitter.split(audio, 5f, 9f);
                    for (int p = 0; p < pieces.size() && !session.cancelled; p++) {
                        RajSpeech.CancelToken token = session.beginRajInference();
                        if (token == null) {
                            break;
                        }
                        String rawRaj;
                        try {
                            rawRaj = raj.transcribe(AudioConditioner.normalizeSpeech(pieces.get(p)), token);
                        } finally {
                            session.endRajInference();
                        }
                        Log.i("BurmeseDictation", "Raj piece " + (p + 1) + "/" + pieces.size()
                            + " (" + (pieces.get(p).length / (float) RATE) + "s): " + rawRaj);
                        if (!hasRecognizedText(rawRaj) || session.cancelled) {
                            continue;
                        }
                        String candidateText = allowFallbackAi
                            ? aiCorrect(rollingContext, MixedSpeechFixer.fix(rawRaj), null)
                            : MixedSpeechFixer.fix(rawRaj);
                        String piece = polisher.polish(candidateText, rollingContext).trim();
                        if (!hasRecognizedText(piece)) {
                            continue;
                        }
                        if (pieces.size() == 1) {
                            text = piece;
                        } else {
                            committedPieces = true;
                            producedAnyText = true;
                            rollingContext = rollingContext.afterSpeech(piece, true);
                            final String committedPiece = piece;
                            post(session, () -> listener.onSegmentText(committedPiece));
                        }
                    }
                    if (hasRecognizedText(text) || committedPieces) {
                        Log.i("BurmeseDictation", "Voice route: Raj Offline LLM (pieces=" + pieces.size() + ")");
                    }
                } catch (IOException | RuntimeException | LinkageError error) {
                    Log.w("BurmeseDictation", "Raj inference fallback to Nara", error);
                }
            }
            // 3. Final offline fallback: bundled Nara SAR ONNX.
            if (!hasRecognizedText(text) && !geminiHeardSilence && !committedPieces && !session.cancelled) {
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

    /**
     * Optional Gemini context correction (only with the user's own key, only when online).
     * Any failure or a > 3.5 s wait keeps the recognizer text unchanged.
     */
    private String aiCorrect(DictationContext ctx, String text, List<String> alternatives) {
        if (text == null || text.trim().isEmpty()) {
            return text;
        }
        android.content.SharedPreferences prefs =
            appContext.getSharedPreferences(GeminiCorrector.PREFS, Context.MODE_PRIVATE);
        String key = prefs.getString(GeminiCorrector.PREF_KEY, "");
        String model = prefs.getString(GeminiCorrector.PREF_MODEL, "");
        if (key.isEmpty() || model.isEmpty() || !online.isReadyToTry()) {
            return text;
        }
        long t0 = System.currentTimeMillis();
        String fixed = GeminiCorrector.correct(key, model, ctx != null ? ctx.rawBefore : "",
            text, alternatives, 2_200);
        long ms = System.currentTimeMillis() - t0;
        if (fixed == null) {
            Log.i("BurmeseDictation", "Gemini unavailable (" + ms + " ms), kept: " + text);
            return text;
        }
        Log.i("BurmeseDictation", "Gemini " + (fixed.equals(text) ? "kept" : "fixed")
            + " (" + ms + " ms): " + text + (fixed.equals(text) ? "" : " -> " + fixed));
        return fixed;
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

    private void captureLoop(Session session, BlockingQueue<CapturedSegment> segments,
                             boolean[] hadVoiceAttempt, Listener listener, DictationContext liveContext,
                             boolean useLiveGooglePipe) {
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
            streamPhrases(mic, session, segments, hadVoiceAttempt, listener, liveContext, useLiveGooglePipe);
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

    private void streamPhrases(AudioRecord mic, Session session, BlockingQueue<CapturedSegment> segments,
                               boolean[] hadVoiceAttempt, Listener listener, DictationContext liveContext,
                               boolean useLiveGooglePipe) {
        OnlineVoice.LiveSession[] activeLive = {null};
        try {
            streamPhrasesInner(mic, session, segments, hadVoiceAttempt, listener, liveContext,
                useLiveGooglePipe, activeLive);
        } finally {
            if (activeLive[0] != null) {
                activeLive[0].cancel();
                activeLive[0] = null;
            }
        }
    }

    private void streamPhrasesInner(AudioRecord mic, Session session, BlockingQueue<CapturedSegment> segments,
                                    boolean[] hadVoiceAttempt, Listener listener, DictationContext liveContext,
                                    boolean useLiveGooglePipe, OnlineVoice.LiveSession[] activeLive) {
        short[] rawFrame = new short[FRAME];
        int voicedSamplesInPhrase = 0;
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

            // Always keep the latest 440 ms in the ring so a phrase that starts right after a
            // committed one still gets its (silent) lead-in.
            System.arraycopy(rawFrame, 0, preRoll[preRollIndex], 0, FRAME);
            preRollIndex = (preRollIndex + 1) % PRE_ROLL_FRAMES;

            if (!inSpeech) {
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
                        voicedSamplesInPhrase = MIN_SPEECH_FRAMES * FRAME;
                        // Open a live Google session only when live pipe mode is requested.
                        if (useLiveGooglePipe && online.isReadyToTry()) {
                            activeLive[0] = openLive(session, liveContext, listener);
                            if (activeLive[0] != null) {
                                for (int k = 0; k < preRollFilled; k++) {
                                    activeLive[0].writeFrame(preRoll[(startSlot + k) % PRE_ROLL_FRAMES], FRAME);
                                }
                            }
                        }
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
                if (activeLive[0] != null) {
                    activeLive[0].writeFrame(rawFrame, read);
                }
                if (voiced) {
                    silenceFrames = 0;
                    lastVoiceEndInPhrase = phraseLen;
                    voicedSamplesInPhrase += read;
                } else {
                    silenceFrames++;
                    if (speechRms < noiseFloor) {
                        noiseFloor = Math.max(18f, noiseFloor * 0.94f + speechRms * 0.06f);
                    }
                }

                // Adaptive phrase end (like Gboard): the longer the phrase, the shorter the pause
                // needed to commit it, so long talks are sent in quick ~5-12 s pieces instead of
                // one 30 s blob that Google times out on and Raj needs minutes for.
                float phraseSec = phraseLen / (float) RATE;
                int requiredSilence = phraseSec < 4f ? SHORT_PHRASE_SILENCE_FRAMES
                    : phraseSec < 8f ? MID_PHRASE_SILENCE_FRAMES : LONG_PHRASE_SILENCE_FRAMES;
                boolean pauseComplete = silenceFrames >= requiredSilence;
                boolean maxChunkReached = phraseLen >= SOFT_PHRASE_SAMPLES && silenceFrames >= 6;
                boolean bufferFull = phraseLen >= MAX_PHRASE_SAMPLES;
                if (pauseComplete || maxChunkReached || bufferFull) {
                    int endSample = Math.min(phraseLen, lastVoiceEndInPhrase + RETAINED_SILENCE_SAMPLES);
                    Log.i("BurmeseDictation", "Phrase commit reason="
                        + (pauseComplete ? "pause" : maxChunkReached ? "softCap" : "hardCap")
                        + " len=" + phraseSec + "s voiced="
                        + (voicedSamplesInPhrase / (float) RATE) + "s");
                    OnlineVoice.LiveSession live = activeLive[0];
                    activeLive[0] = null;
                    if (endSample >= MIN_VALID_PHRASE_SAMPLES) {
                        if (live != null) {
                            live.finishInput(Math.max(8, 26 - silenceFrames));
                        }
                        segments.offer(new CapturedSegment(
                            Arrays.copyOf(phraseBuffer, endSample), voicedSamplesInPhrase, live));
                        committedAnySegment = true;
                    } else if (live != null) {
                        live.cancel();
                    }
                    boolean stillTalking = bufferFull && silenceFrames < 3;
                    voicedSamplesInPhrase = 0;
                    consecutiveVoice = 0;
                    phraseLen = 0;
                    // Only silent frames may seed the next phrase's lead-in (no duplicated words).
                    preRollFilled = Math.min(silenceFrames, PRE_ROLL_FRAMES);
                    silenceFrames = 0;
                    if (stillTalking) {
                        // Hard cap hit mid-word: continue seamlessly into a new phrase.
                        inSpeech = true;
                        preRollFilled = 0;
                        lastVoiceEndInPhrase = 0;
                        if (useLiveGooglePipe && online.isReadyToTry()) {
                            activeLive[0] = openLive(session, liveContext, listener);
                        }
                    } else {
                        inSpeech = false;
                    }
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
            Log.i("BurmeseDictation", "Phrase commit reason="
                + (session.stopRequested ? "stopTapped" : "sessionEnd")
                + " len=" + (phraseLen / (float) RATE) + "s voiced="
                + (voicedSamplesInPhrase / (float) RATE) + "s silenceFrames=" + silenceFrames);
            OnlineVoice.LiveSession live = activeLive[0];
            activeLive[0] = null;
            if (live != null) {
                // Stop tapped mid-speech: stream up to ~520 ms of real-time silence so the last word
                // is never clipped by EOF before Google finalizes.
                live.finishInput(Math.max(8, 26 - silenceFrames));
            }
            segments.offer(new CapturedSegment(
                Arrays.copyOf(phraseBuffer, endSample), voicedSamplesInPhrase, live));
        }
        if (session.stopRequested || !segments.isEmpty()) {
            post(session, () -> listener.onProcessing(processingLabelFor(activeEngineHint())));
        }
    }

    private OnlineVoice.LiveSession openLive(Session session, DictationContext liveContext, Listener listener) {
        return online.startLiveSession("my-MM", liveContext, partial -> {
            if (!session.cancelled) {
                listener.onPartialText(MixedSpeechFixer.fix(partial));
            }
        });
    }

    private static int processingLabelFor(EngineMode mode) {
        switch (mode) {
            case GEMINI_ONLINE: return R.string.voice_processing_gemini;
            case GOOGLE_ONLINE: return R.string.voice_processing_google;
            case RAJ_OFFLINE: return R.string.voice_processing_raj;
            default: return R.string.voice_processing_nara;
        }
    }
}
