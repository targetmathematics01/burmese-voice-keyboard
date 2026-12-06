// SPDX-License-Identifier: Apache-2.0
// The audio preparation follows Nara SAR's transcribe.py (Nara contributors).
// Modified for Burmese Voice Keyboard: graph optimizations and Burmese text cleanup.
package com.yadanar.burmesekeyboard;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;

import android.content.res.AssetFileDescriptor;
import android.content.res.AssetManager;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.Collections;
import java.util.function.BooleanSupplier;

final class NaraSpeech implements AutoCloseable {
    private static final String ASSETS = "nara/";
    private static final int MAX_CHUNK = 160_000;
    private static final int MIN_CHUNK = 4_000;
    private static final int SEARCH_WINDOW = 32_000;
    private static final int ENERGY_WINDOW = 3_200;
    private static final int SEARCH_STEP = 320;

    private final OrtEnvironment environment;
    private final OrtSession acoustic;
    private final ByteBuffer model;
    private final NaraDecoder decoder;
    private final ContextualCorrector corrector;

    NaraSpeech(AssetManager assets) throws IOException, JSONException, OrtException {
        EnglishLexicon lexicon = new EnglishLexicon(assets.open(ASSETS + "english_lexicon.txt"));
        decoder = new NaraDecoder(readMetadata(assets), map(assets, "language.lm"), lexicon);
        corrector = new ContextualCorrector(lexicon);
        model = map(assets, "acoustic.onnx");
        environment = OrtEnvironment.getEnvironment();
        try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
            int cores = Runtime.getRuntime().availableProcessors();
            options.setIntraOpNumThreads(Math.min(4, Math.max(2, (cores + 1) / 2)));
            options.setInterOpNumThreads(1);
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
            options.setMemoryPatternOptimization(false);
            acoustic = environment.createSession(model, options);
        }
    }

    String transcribe(short[] pcm, DictationContext context, OrtSession.RunOptions options,
                      BooleanSupplier cancelled)
            throws OrtException {
        StringBuilder text = new StringBuilder();
        for (int start = 0; start < pcm.length && !cancelled.getAsBoolean();) {
            int end = chunkEnd(pcm, start);
            float[] audio = normalize(pcm, start, end);
            float[][] rows;
            try (OnnxTensor tensor = OnnxTensor.createTensor(environment,
                    FloatBuffer.wrap(audio), new long[]{1, audio.length});
                 OrtSession.Result result = acoustic.run(Collections.singletonMap("audio", tensor), options)) {
                rows = ((float[][][]) result.get(0).getValue())[0];
            }
            boolean lastChunk = end == pcm.length;
            DictationContext chunkContext = text.length() == 0 ? context.firstChunk(lastChunk)
                : context.afterSpeech(text.toString(), lastChunk);
            String part = cleanBurmese(decoder.decode(rows, chunkContext, cancelled));
            if (!part.isEmpty()) {
                if (text.length() > 0 && text.charAt(text.length() - 1) != ' ') {
                    text.append(' ');
                }
                text.append(part);
            }
            start = end;
        }
        return polishTranscript(text.toString(), context);
    }

    String polishTranscript(String raw, DictationContext context) {
        String normalized = cleanBurmese(Normalizer.normalize(raw == null ? "" : raw, Normalizer.Form.NFC));
        return corrector.correct(normalized, context);
    }

    static String cleanBurmese(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String restored = EnglishLoanwords.restore(raw);
        StringBuilder out = new StringBuilder(restored.length() + 8);
        boolean prevSpace = true;
        char prevChar = 0;
        for (int i = 0; i < restored.length(); i++) {
            char c = restored.charAt(i);
            if (c == ' ' || c == '\t' || c == '\u00A0') {
                if (!prevSpace) {
                    out.append(' ');
                    prevSpace = true;
                }
                continue;
            }
            if ((c == '၊' || c == '။') && out.length() > 0 && out.charAt(out.length() - 1) == ' ') {
                out.setLength(out.length() - 1);
            } else if (!prevSpace && prevChar != 0) {
                boolean prevLatin = NaraSyllables.isAsciiAlphaNum(prevChar);
                boolean currLatin = NaraSyllables.isAsciiAlphaNum(c);
                boolean prevMy = NaraSyllables.isBurmeseScript(prevChar) && prevChar != '၊' && prevChar != '။';
                boolean currMy = NaraSyllables.isBurmeseScript(c) && c != '၊' && c != '။';
                if ((prevLatin && currMy) || (prevMy && currLatin)) {
                    out.append(' ');
                }
            }
            out.append(c);
            prevChar = c;
            prevSpace = false;
        }
        if (out.length() > 0 && out.charAt(out.length() - 1) == ' ') {
            out.setLength(out.length() - 1);
        }
        return out.toString();
    }

    private static int chunkEnd(short[] pcm, int start) {
        int limit = Math.min(start + MAX_CHUNK, pcm.length);
        int end = limit;
        if (limit < pcm.length) {
            long lowest = Long.MAX_VALUE;
            for (int point = limit - SEARCH_WINDOW; point <= limit - ENERGY_WINDOW;
                    point += SEARCH_STEP) {
                long energy = 0;
                for (int i = point; i < point + ENERGY_WINDOW; i++) {
                    int value = pcm[i];
                    energy += (long) value * value;
                }
                if (energy < lowest) {
                    lowest = energy;
                    end = point + ENERGY_WINDOW / 2;
                }
            }
        }
        return pcm.length - end < MIN_CHUNK ? pcm.length : end;
    }

    private static float[] normalize(short[] pcm, int start, int end) {
        int length = end - start;
        double sum = 0;
        double squares = 0;
        for (int at = start; at < end; at++) {
            double value = pcm[at] / 32768.0;
            sum += value;
            squares += value * value;
        }
        double mean = sum / length;
        double variance = Math.max(0.0, squares / length - mean * mean);
        double standardDeviation = Math.sqrt(variance + 1e-5);
        float[] values = new float[Math.max(MIN_CHUNK, length)];
        for (int i = 0; i < length; i++) {
            double z = (pcm[i + start] / 32768.0 - mean) / standardDeviation;
            // Guard against isolated transient spikes compressing surrounding speech.
            if (z > 8.0) {
                z = 8.0;
            } else if (z < -8.0) {
                z = -8.0;
            }
            values[i] = (float) z;
        }
        return values;
    }

    private static JSONObject readMetadata(AssetManager assets) throws IOException, JSONException {
        try (InputStream input = assets.open(ASSETS + "sar.json");
                ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] block = new byte[8192];
            for (int count; (count = input.read(block)) != -1;) {
                output.write(block, 0, count);
            }
            return new JSONObject(new String(output.toByteArray(), StandardCharsets.UTF_8));
        }
    }

    private static ByteBuffer map(AssetManager assets, String name) throws IOException {
        try (AssetFileDescriptor descriptor = assets.openFd(ASSETS + name);
             FileInputStream stream = descriptor.createInputStream()) {
            return stream.getChannel().map(FileChannel.MapMode.READ_ONLY,
                descriptor.getStartOffset(), descriptor.getLength());
        }
    }

    @Override
    public void close() throws OrtException {
        acoustic.close();
    }
}
