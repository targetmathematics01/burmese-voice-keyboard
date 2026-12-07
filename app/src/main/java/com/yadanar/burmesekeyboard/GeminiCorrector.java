package com.yadanar.burmesekeyboard;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Optional, user-key-only context correction of dictation results with the Gemini API.
 * The key is never bundled: the user pastes their own key in SetupActivity and it stays in
 * this app's private SharedPreferences. Every failure (no network, unsupported location, quota,
 * timeout, odd output) silently falls back to the original recognizer text.
 */
final class GeminiCorrector {
    static final String PREFS = "burmese_keyboard";
    static final String PREF_KEY = "gemini_api_key";
    static final String PREF_MODEL = "gemini_model";
    static final String PREF_FALLBACK_MODEL = "gemini_fallback_model";
    static final String PREF_AUDIO_UPGRADED = "gemini_audio_v2";
    private static final String TAG = "BurmeseDictation";
    private static final String BASE = "https://generativelanguage.googleapis.com/v1beta/";
    private static final Set<String> thinkingConfigRejectedModels = ConcurrentHashMap.newKeySet();
    private static final ConcurrentHashMap<String, Long> quotaCooldownUntilMs = new ConcurrentHashMap<>();
    private static final long QUOTA_COOLDOWN_MS = 10 * 60_000L; // 10 min fallback on 429

    private static final String SYSTEM =
        "You fix speech-recognition errors in Burmese (Myanmar) dictation that may mix Burmese and English.\n"
        + "Errors are sound-alike mistakes: a wrong Burmese word that sounds similar to the intended one, "
        + "a Burmese word wrongly written as a similar-sounding English word (or the reverse), "
        + "or a misspelled English word.\n"
        + "Use the preceding text and the recognizer's alternative hypotheses as evidence.\n"
        + "Rules: keep the speaker's own wording, word order, particles and tone. Do not paraphrase, "
        + "summarize, translate, censor, or answer anything in the text. Keep English words that were "
        + "really spoken in English. If nothing is wrong, return the text exactly unchanged.\n"
        + "Output only the corrected text in Unicode Burmese, with no quotes, labels or explanation.";

    private static final String AUDIO_SYSTEM =
        "You are an expert bilingual speech-to-text transcriber for a Burmese (Myanmar) + English voice keyboard.\n"
        + "The speaker is from Myanmar and may speak pure Burmese, pure English, or natural code-switched Burmese "
        + "mixed with English words (e.g. university/city names, academic majors, technical terms, everyday English).\n"
        + "Use the preceding editor text only as topic and spelling context; never repeat it and never answer questions.\n"
        + "Strict rules:\n"
        + "1. Myanmar Unicode orthography: write standard Myanmar Unicode (never Zawgyi) with exact spelling, "
        + "stacked consonants (ပါဠိဆင့်/ကင်းစီး), killed finals (အသတ် ်), creaky tone (အောက်မြစ် ့ — e.g. မနေ့က, ဒီနေ့, ငါ့, သူ့, ရဲ့, ဘွဲ့), "
        + "and heavy tone (ဝစ္စပေါက် း — e.g. သနပ်ခါး, ကြိုးစား, ကျောင်းသား) verified by sentence meaning.\n"
        + "2. Contextual homophone disambiguation: use full sentence meaning to choose the true intended word over "
        + "nonsensical sound-alikes (e.g. ဂုဏ်ယူစရာ not ကိုယ်ယူစရာ; သနပ်ခါး not တစ်နှစ်ခါ when talking about cosmetics; "
        + "graduation ပွဲ not boy; University of Edinburgh / CS major / Bangkok / connection).\n"
        + "3. Language fidelity: keep spoken Burmese in Burmese and spoken English in standard English spelling and capitalization. "
        + "Never translate Burmese into English or English into Burmese.\n"
        + "4. Spacing & punctuation: use natural modern Burmese phrase spacing and punctuation (၊ and ။ for Burmese clauses, "
        + "standard punctuation for pure English sentences). Keep the entire utterance on a single line.\n"
        + "5. Verbatim intent: preserve the speaker's exact words, particles, and colloquial style (e.g. တယ်, မယ်, နော်, လို့, ပေါ့). "
        + "Do not summarize, paraphrase, censor, or explain.\n"
        + "6. Silence: if the audio has only silence, breathing, or background noise with no intelligible speech, output nothing.\n"
        + "Output ONLY the final transcribed text — no quotes, labels, timestamps, or markdown.";

    static final class TestResult {
        final boolean ok;
        final String model;
        final String fallbackModel;
        final String message;

        TestResult(boolean ok, String model, String message) {
            this(ok, model, null, message);
        }

        TestResult(boolean ok, String model, String fallbackModel, String message) {
            this.ok = ok;
            this.model = model;
            this.fallbackModel = fallbackModel;
            this.message = message;
        }
    }

    private static final class HttpResult {
        final int code;
        final String body;

        HttpResult(int code, String body) {
            this.code = code;
            this.body = body;
        }
    }

    private GeminiCorrector() {}

    static String sanitizeKey(String apiKey) {
        if (apiKey == null) {
            return "";
        }
        return apiKey.replaceAll("[\\s\\u200B-\\u200D\\uFEFF\"'`]+", "");
    }

    private static boolean isAsciiPrintableKey(String key) {
        if (key.isEmpty()) {
            return false;
        }
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            if (c < 0x21 || c > 0x7E) {
                return false;
            }
        }
        return true;
    }

    /** Picks a fast text model available to this key and proves a real request works from here. */
    static TestResult test(String apiKey) {
        String key = sanitizeKey(apiKey);
        if (key.isEmpty()) {
            return new TestResult(false, null, "API key ဗလာ ဖြစ်နေပါသည်");
        }
        if (!isAsciiPrintableKey(key)) {
            return new TestResult(false, null, "API key ထဲတွင် မမှန်သော စာလုံးများ ပါနေပါသည်");
        }
        try {
            HttpResult list = request("GET", BASE + "models?pageSize=200", key, null, 10_000);
            if (list.code != 200) {
                String msg = explain(list);
                Log.w(TAG, "Gemini test [list] HTTP " + list.code + ": " + snippet(list.body));
                return new TestResult(false, null, msg);
            }
            JSONObject listJson = new JSONObject(list.body);
            // Prefer full Flash first for highest Burmese+English audio accuracy, with Flash-Lite as fallback.
            List<String> candidates = pickAudioModels(listJson, 5);
            String liteFallback = pickModel(listJson);
            if (candidates.isEmpty()) {
                return new TestResult(false, null, "အသုံးပြုနိုင်သော Gemini Flash model မတွေ့ပါ");
            }
            String lastError = null;
            for (String model : candidates) {
                try {
                    long t0 = System.currentTimeMillis();
                    String fixed = correctOrThrow(
                        key, model, "", "ကလေးတွေ စာမေးပွဲအောင်တာ ကိုယ်ယူစရာပါ", null, 15_000);
                    long ms = System.currentTimeMillis() - t0;
                    String fb = (liteFallback != null && !liteFallback.equals(model)) ? liteFallback : null;
                    Log.i(TAG, "Gemini test OK model=" + model + " fallback=" + fb + " ms=" + ms);
                    return new TestResult(true, model, fb, model + " · " + ms + " ms\n" + fixed);
                } catch (GeminiException error) {
                    Log.w(TAG, "Gemini test [" + model + "] failed: " + error.getMessage());
                    lastError = model + "\n" + error.getMessage();
                    if (error.fatal) {
                        return new TestResult(false, null, error.getMessage());
                    }
                }
            }
            return new TestResult(false, null, lastError != null ? lastError : "Gemini စမ်းသပ်မှု မအောင်မြင်ပါ");
        } catch (IOException error) {
            Log.w(TAG, "Gemini test network error: " + error.getMessage());
            return new TestResult(false, null, "Network error: " + error.getMessage());
        } catch (JSONException error) {
            Log.w(TAG, "Gemini test JSON error: " + error.getMessage());
            return new TestResult(false, null, "Unexpected reply: " + error.getMessage());
        }
    }

    /**
     * One-time seamless upgrade for keys saved in v0.5.17-v0.5.19 (which defaulted to flash-lite):
     * promotes PREF_MODEL to full Flash for higher Burmese+English audio accuracy while keeping
     * flash-lite as PREF_FALLBACK_MODEL on 429 quota limits.
     */
    static void upgradeAudioModelsIfNeeded(android.content.SharedPreferences prefs) {
        if (prefs == null || prefs.getBoolean(PREF_AUDIO_UPGRADED, false)) {
            return;
        }
        String key = sanitizeKey(prefs.getString(PREF_KEY, ""));
        String current = prefs.getString(PREF_MODEL, "");
        if (key.isEmpty() || current.isEmpty()) {
            return;
        }
        try {
            HttpResult list = request("GET", BASE + "models?pageSize=200", key, null, 8_000);
            if (list.code == 200) {
                JSONObject json = new JSONObject(list.body);
                List<String> audioModels = pickAudioModels(json, 3);
                String lite = pickModel(json);
                String primary = !audioModels.isEmpty() ? audioModels.get(0) : current;
                String fallback = (lite != null && !lite.equals(primary)) ? lite : current;
                prefs.edit()
                    .putString(PREF_MODEL, primary)
                    .putString(PREF_FALLBACK_MODEL, fallback)
                    .putBoolean(PREF_AUDIO_UPGRADED, true)
                    .apply();
                Log.i(TAG, "Gemini audio models upgraded primary=" + primary + " fallback=" + fallback);
            }
        } catch (IOException | JSONException ignored) {
            // Will retry next time when network is stable.
        }
    }

    /**
     * Transcribes 16-bit mono PCM audio directly with Gemini multimodal audio input (compressed AAC
     * ~3.5 KB/s with WAV fallback, peak-normalized speech, full Flash primary + Flash-Lite fallback).
     * Returns transcribed text, empty string if Gemini heard only silence, or null on API/network error.
     */
    static String transcribeAudio(String apiKey, String model, String context,
                                  short[] pcm, int sampleRate, boolean burmesePrimary, int timeoutMs) {
        return transcribeAudio(apiKey, model, null, context, pcm, sampleRate, burmesePrimary, timeoutMs);
    }

    static String transcribeAudio(String apiKey, String model, String fallbackModel, String context,
                                  short[] pcm, int sampleRate, boolean burmesePrimary, int timeoutMs) {
        String key = sanitizeKey(apiKey);
        if (key.isEmpty() || !isAsciiPrintableKey(key) || model == null || pcm == null || pcm.length == 0) {
            return null;
        }
        long encodeStart = System.currentTimeMillis();
        AudioConditioner.EncodedAudio encoded = AudioConditioner.encodeForCloud(pcm, sampleRate);
        long encodeMs = System.currentTimeMillis() - encodeStart;
        String b64 = Base64.getEncoder().encodeToString(encoded.bytes);
        Log.i(TAG, "Gemini audio payload mime=" + encoded.mimeType + " bytes=" + encoded.bytes.length
            + " pcmSec=" + String.format(java.util.Locale.ROOT, "%.2f", pcm.length / (float) sampleRate)
            + " encodeMs=" + encodeMs);

        StringBuilder prompt = new StringBuilder();
        if (context != null && !context.trim().isEmpty()) {
            String c = context.trim();
            if (c.length() > 350) {
                c = c.substring(c.length() - 350);
            }
            prompt.append("Preceding text in editor (for topic/spelling context only; do NOT repeat): ")
                .append(c).append('\n');
        }
        prompt.append(burmesePrimary
            ? "Keyboard mode: Burmese (Myanmar) primary, with possible English words or full English sentences.\n"
            : "Keyboard mode: English primary, with possible Burmese (Myanmar) words or sentences.\n");
        prompt.append("Transcribe the spoken audio verbatim with accurate Burmese tone marks and English spelling:");

        List<String> order = new ArrayList<>(2);
        Long cooldownUntil = quotaCooldownUntilMs.get(model);
        boolean primaryCoolingDown = cooldownUntil != null && cooldownUntil > System.currentTimeMillis();
        if (!primaryCoolingDown) {
            order.add(model);
        }
        if (fallbackModel != null && !fallbackModel.isEmpty() && !fallbackModel.equals(model)) {
            order.add(fallbackModel);
        }
        if (order.isEmpty()) {
            order.add(model);
        }

        for (String targetModel : order) {
            String result = transcribeWithSingleModel(key, targetModel, prompt.toString(),
                encoded.mimeType, b64, timeoutMs);
            if (result != null) {
                return result;
            }
        }
        return null;
    }

    private static String transcribeWithSingleModel(String key, String model, String prompt,
                                                    String mimeType, String audioBase64, int timeoutMs) {
        try {
            boolean withThinkingCfg = !thinkingConfigRejectedModels.contains(model)
                && audioThinkingConfigFor(model) != null;
            HttpResult res = request("POST", BASE + model + ":generateContent", key,
                audioBody(model, prompt, mimeType, audioBase64, withThinkingCfg), timeoutMs);
            if (res.code == 400 && withThinkingCfg && !isKeyOrLocationError(res)) {
                Log.w(TAG, "Gemini audio HTTP 400 with thinkingConfig on " + model
                    + " (" + snippet(res.body) + "), retrying without thinkingConfig");
                thinkingConfigRejectedModels.add(model);
                res = request("POST", BASE + model + ":generateContent", key,
                    audioBody(model, prompt, mimeType, audioBase64, false), timeoutMs);
            }
            if (res.code == 429) {
                quotaCooldownUntilMs.put(model, System.currentTimeMillis() + QUOTA_COOLDOWN_MS);
                Log.w(TAG, "Gemini audio [" + model + "] HTTP 429 quota hit, cooling down 10m");
                return null;
            }
            if (res.code != 200) {
                Log.w(TAG, "Gemini audio [" + model + "] HTTP " + res.code + ": " + snippet(res.body));
                return null;
            }
            String out = parseCandidateText(res.body);
            String cleaned = cleanAudioTranscript(out);
            if (isSilencePlaceholder(cleaned)) {
                return "";
            }
            return cleaned;
        } catch (GeminiException | IOException | JSONException error) {
            Log.w(TAG, "Gemini audio [" + model + "] failed: " + error.getMessage());
            return null;
        }
    }

    static byte[] encodeWav(short[] pcm, int sampleRate) {
        int dataBytes = pcm.length * 2;
        int chunkSize = 36 + dataBytes;
        int byteRate = sampleRate * 2;
        byte[] wav = new byte[44 + dataBytes];
        wav[0] = 'R'; wav[1] = 'I'; wav[2] = 'F'; wav[3] = 'F';
        putIntLE(wav, 4, chunkSize);
        wav[8] = 'W'; wav[9] = 'A'; wav[10] = 'V'; wav[11] = 'E';
        wav[12] = 'f'; wav[13] = 'm'; wav[14] = 't'; wav[15] = ' ';
        putIntLE(wav, 16, 16); // PCM subchunk size
        putShortLE(wav, 20, 1); // PCM format
        putShortLE(wav, 22, 1); // mono
        putIntLE(wav, 24, sampleRate);
        putIntLE(wav, 28, byteRate);
        putShortLE(wav, 32, 2); // block align
        putShortLE(wav, 34, 16); // bits per sample
        wav[36] = 'd'; wav[37] = 'a'; wav[38] = 't'; wav[39] = 'a';
        putIntLE(wav, 40, dataBytes);
        for (int i = 0; i < pcm.length; i++) {
            short s = pcm[i];
            wav[44 + i * 2] = (byte) (s & 0xff);
            wav[44 + i * 2 + 1] = (byte) ((s >>> 8) & 0xff);
        }
        return wav;
    }

    private static void putIntLE(byte[] buf, int off, int val) {
        buf[off] = (byte) (val & 0xff);
        buf[off + 1] = (byte) ((val >>> 8) & 0xff);
        buf[off + 2] = (byte) ((val >>> 16) & 0xff);
        buf[off + 3] = (byte) ((val >>> 24) & 0xff);
    }

    private static void putShortLE(byte[] buf, int off, int val) {
        buf[off] = (byte) (val & 0xff);
        buf[off + 1] = (byte) ((val >>> 8) & 0xff);
    }

    private static boolean isSilencePlaceholder(String s) {
        if (s == null || s.isEmpty()) {
            return true;
        }
        String lower = s.toLowerCase(java.util.Locale.ROOT).trim();
        return lower.equals("[silence]") || lower.equals("(silence)")
            || lower.equals("[no speech]") || lower.equals("(no speech)")
            || lower.equals("[blank_audio]") || lower.equals("silence");
    }

    private static String audioBody(String model, String prompt, String mimeType, String audioBase64,
                                    boolean withThinkingCfg) throws JSONException {
        JSONObject generation = new JSONObject()
            .put("temperature", 0)
            .put("maxOutputTokens", 1024);
        if (withThinkingCfg) {
            JSONObject tc = audioThinkingConfigFor(model);
            if (tc != null) {
                generation.put("thinkingConfig", tc);
            }
        }
        JSONArray parts = new JSONArray()
            .put(new JSONObject().put("inlineData", new JSONObject()
                .put("mimeType", mimeType)
                .put("data", audioBase64)))
            .put(new JSONObject().put("text", prompt));
        return new JSONObject()
            .put("systemInstruction", new JSONObject()
                .put("parts", new JSONArray().put(new JSONObject().put("text", AUDIO_SYSTEM))))
            .put("contents", new JSONArray().put(new JSONObject()
                .put("role", "user")
                .put("parts", parts)))
            .put("generationConfig", generation)
            .toString();
    }

    private static String parseCandidateText(String responseBody) throws JSONException, GeminiException {
        JSONObject json = new JSONObject(responseBody);
        JSONArray candidates = json.optJSONArray("candidates");
        if (candidates == null || candidates.length() == 0) {
            throw new GeminiException("No candidates", false);
        }
        JSONObject content = candidates.getJSONObject(0).optJSONObject("content");
        JSONArray parts = content != null ? content.optJSONArray("parts") : null;
        StringBuilder out = new StringBuilder();
        if (parts != null) {
            for (int i = 0; i < parts.length(); i++) {
                JSONObject part = parts.getJSONObject(i);
                if (!part.optBoolean("thought", false)) {
                    out.append(part.optString("text", ""));
                }
            }
        }
        return out.toString();
    }

    /** Returns the corrected text, or null to keep the original (any failure, timeout or odd output). */
    static String correct(String apiKey, String model, String context, String text,
                          List<String> alternatives, int timeoutMs) {
        String key = sanitizeKey(apiKey);
        if (key.isEmpty() || !isAsciiPrintableKey(key) || model == null || text == null || text.trim().isEmpty()) {
            return null;
        }
        try {
            String out = correctOrThrow(key, model, context, text, alternatives, timeoutMs);
            return plausible(text, out) ? out : null;
        } catch (GeminiException | IOException | JSONException error) {
            Log.w(TAG, "Gemini correction skipped: " + error.getMessage());
            return null;
        }
    }

    private static final class GeminiException extends Exception {
        final boolean fatal;

        GeminiException(String message, boolean fatal) {
            super(message);
            this.fatal = fatal;
        }
    }

    private static String correctOrThrow(String key, String model, String context, String text,
                                         List<String> alternatives, int timeoutMs)
            throws IOException, JSONException, GeminiException {
        StringBuilder prompt = new StringBuilder();
        if (context != null && !context.trim().isEmpty()) {
            String c = context.trim();
            if (c.length() > 300) {
                c = c.substring(c.length() - 300);
            }
            prompt.append("Preceding text (context only, do not output): ").append(c).append('\n');
        }
        prompt.append("Recognizer output: ").append(text.trim()).append('\n');
        if (alternatives != null && alternatives.size() > 1) {
            prompt.append("Recognizer alternatives: ");
            for (int i = 0; i < alternatives.size() && i < 5; i++) {
                if (i > 0) {
                    prompt.append(" | ");
                }
                prompt.append(alternatives.get(i));
            }
            prompt.append('\n');
        }
        prompt.append("Corrected text:");

        boolean withThinkingCfg = !thinkingConfigRejectedModels.contains(model)
            && thinkingConfigFor(model) != null;
        HttpResult res = request("POST", BASE + model + ":generateContent", key,
            body(model, prompt.toString(), withThinkingCfg), timeoutMs);
        if (res.code == 400 && withThinkingCfg && !isKeyOrLocationError(res)) {
            Log.w(TAG, "Gemini HTTP 400 with thinkingConfig on " + model
                + " (" + snippet(res.body) + "), retrying without thinkingConfig");
            thinkingConfigRejectedModels.add(model);
            res = request("POST", BASE + model + ":generateContent", key,
                body(model, prompt.toString(), false), timeoutMs);
        }
        if (res.code != 200) {
            Log.w(TAG, "Gemini generateContent [" + model + "] HTTP " + res.code + ": " + snippet(res.body));
            throw new GeminiException(explain(res), isKeyOrLocationError(res));
        }
        return clean(parseCandidateText(res.body));
    }

    /**
     * Light reasoning budget for audio transcription so Gemini resolves Burmese tones (မနေ့က vs မနေက),
     * homophones (ဂုဏ်ယူစရာ, သနပ်ခါး), and Myanmar-accented English proper nouns from sentence context.
     */
    static JSONObject audioThinkingConfigFor(String model) throws JSONException {
        if (model == null) {
            return null;
        }
        String lower = model.toLowerCase(java.util.Locale.ROOT);
        Matcher v = MODEL_VERSION.matcher(lower);
        if (!v.find()) {
            return null;
        }
        int major = Integer.parseInt(v.group(1));
        int minor = v.group(2) != null ? Integer.parseInt(v.group(2)) : 0;
        if (major >= 3) {
            return new JSONObject().put("thinkingLevel", lower.contains("flash-lite") ? "MINIMAL" : "LOW");
        }
        if (major == 2 && minor >= 5) {
            return new JSONObject().put("thinkingBudget", lower.contains("flash-lite") ? 0 : 256);
        }
        return null;
    }

    static JSONObject thinkingConfigFor(String model) throws JSONException {
        if (model == null) {
            return null;
        }
        Matcher v = MODEL_VERSION.matcher(model.toLowerCase(java.util.Locale.ROOT));
        if (!v.find()) {
            return null;
        }
        int major = Integer.parseInt(v.group(1));
        int minor = v.group(2) != null ? Integer.parseInt(v.group(2)) : 0;
        if (major >= 3) {
            return new JSONObject().put("thinkingLevel", "MINIMAL");
        }
        if (major == 2 && minor >= 5) {
            return new JSONObject().put("thinkingBudget", 0);
        }
        return null;
    }

    private static String body(String model, String prompt, boolean withThinkingCfg) throws JSONException {
        JSONObject generation = new JSONObject()
            .put("temperature", 0)
            .put("maxOutputTokens", 1024);
        if (withThinkingCfg) {
            JSONObject tc = thinkingConfigFor(model);
            if (tc != null) {
                generation.put("thinkingConfig", tc);
            }
        }
        return new JSONObject()
            .put("systemInstruction", new JSONObject()
                .put("parts", new JSONArray().put(new JSONObject().put("text", SYSTEM))))
            .put("contents", new JSONArray().put(new JSONObject()
                .put("role", "user")
                .put("parts", new JSONArray().put(new JSONObject().put("text", prompt)))))
            .put("generationConfig", generation)
            .toString();
    }

    private static HttpResult request(String method, String url, String key, String json, int timeoutMs)
            throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        try {
            conn.setRequestMethod(method);
            conn.setConnectTimeout(Math.min(timeoutMs, 8_000));
            conn.setReadTimeout(timeoutMs);
            conn.setRequestProperty("x-goog-api-key", key); // header, never in the URL/logs
            if (json != null) {
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
                conn.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(bytes);
                }
            }
            int code = conn.getResponseCode();
            InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            return new HttpResult(code, in != null ? readAll(in) : "");
        } finally {
            conn.disconnect();
        }
    }

    private static String readAll(InputStream in) throws IOException {
        try (InputStream stream = in) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] block = new byte[8192];
            for (int n; (n = stream.read(block)) != -1; ) {
                bytes.write(block, 0, n);
            }
            return new String(bytes.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static boolean isKeyOrLocationError(HttpResult res) {
        if (res.code == 401 || res.code == 403) {
            return true;
        }
        String lower = res.body != null ? res.body.toLowerCase(java.util.Locale.ROOT) : "";
        return lower.contains("location is not supported")
            || lower.contains("api key not valid")
            || lower.contains("api_key_invalid");
    }

    private static String snippet(String s) {
        if (s == null) {
            return "";
        }
        String clean = s.replace('\n', ' ').replace('\r', ' ').trim();
        return clean.length() > 300 ? clean.substring(0, 300) + "..." : clean;
    }

    private static String explain(HttpResult res) {
        String msg = "";
        try {
            JSONObject err = new JSONObject(res.body).optJSONObject("error");
            if (err != null) {
                msg = err.optString("message", "");
            }
        } catch (JSONException ignored) {}
        String lower = msg.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("location is not supported")) {
            return "ဒီနေရာ (နိုင်ငံ) မှ Gemini API သုံးခွင့် မရှိပါ (User location is not supported)";
        }
        if (res.code == 400 && (lower.contains("api key not valid") || lower.contains("api_key_invalid"))
                || res.code == 401 || res.code == 403) {
            return "API key မမှန်ပါ / ခွင့်မပြုပါ (" + res.code + ")";
        }
        if (res.code == 429) {
            return "အခမဲ့ quota ပြည့်သွားပါပြီ (429)";
        }
        return "HTTP " + res.code + (msg.isEmpty() ? "" : ": " + msg);
    }

    private static final Pattern MODEL_VERSION = Pattern.compile("gemini-(\\d+)(?:\\.(\\d+))?-");

    private static final class RankedModel {
        final String name;
        final double rank;

        RankedModel(String name, double rank) {
            this.name = name;
            this.rank = rank;
        }
    }

    /** Prefers the newest stable *flash-lite* text model, then *flash*; skips tts/image/live/preview when possible. */
    static String pickModel(JSONObject list) {
        List<String> models = pickModels(list, 1);
        return models.isEmpty() ? null : models.get(0);
    }

    static List<String> pickModels(JSONObject list, int limit) {
        return rankFlashModels(list, limit, true);
    }

    /** Ranks full *flash* models ahead of *flash-lite* for higher Burmese+English audio accuracy. */
    static List<String> pickAudioModels(JSONObject list, int limit) {
        return rankFlashModels(list, limit, false);
    }

    private static List<String> rankFlashModels(JSONObject list, int limit, boolean preferLite) {
        JSONArray models = list != null ? list.optJSONArray("models") : null;
        if (models == null || limit <= 0) {
            return Collections.emptyList();
        }
        List<RankedModel> ranked = new ArrayList<>();
        for (int i = 0; i < models.length(); i++) {
            JSONObject m = models.optJSONObject(i);
            if (m == null) {
                continue;
            }
            String name = m.optString("name", "");
            JSONArray methods = m.optJSONArray("supportedGenerationMethods");
            boolean canGenerate = false;
            if (methods != null) {
                for (int k = 0; k < methods.length(); k++) {
                    canGenerate |= "generateContent".equals(methods.optString(k));
                }
            }
            String lower = name.toLowerCase(java.util.Locale.ROOT);
            if (!canGenerate || !lower.startsWith("models/gemini-") || !lower.contains("flash")
                    || lower.contains("tts") || lower.contains("image") || lower.contains("live")
                    || lower.contains("audio") || lower.contains("embedding")
                    || lower.contains("thinking") || lower.contains("exp")
                    || lower.contains("robotics") || lower.contains("computer")
                    || lower.contains("customtools") || lower.contains("deep-research")) {
                continue;
            }
            double rank = 0;
            Matcher v = MODEL_VERSION.matcher(lower);
            if (v.find()) {
                rank += Integer.parseInt(v.group(1))
                    + (v.group(2) != null ? Integer.parseInt(v.group(2)) / 10.0 : 0);
            }
            boolean isLite = lower.contains("flash-lite");
            if (preferLite ? isLite : !isLite) {
                rank += 100;
            }
            if (!lower.contains("preview")) {
                rank += 50;
            }
            if (lower.endsWith("-latest")) {
                rank -= 1;
            }
            ranked.add(new RankedModel(name, rank));
        }
        Collections.sort(ranked, (a, b) -> Double.compare(b.rank, a.rank));
        List<String> out = new ArrayList<>(Math.min(limit, ranked.size()));
        for (int i = 0; i < ranked.size() && out.size() < limit; i++) {
            out.add(ranked.get(i).name);
        }
        return out;
    }

    static String cleanAudioTranscript(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.startsWith("Transcript:")) {
            s = s.substring("Transcript:".length()).trim();
        } else if (s.startsWith("Transcription:")) {
            s = s.substring("Transcription:".length()).trim();
        }
        if (s.length() >= 2 && (s.startsWith("\"") && s.endsWith("\"")
                || s.startsWith("“") && s.endsWith("”"))) {
            s = s.substring(1, s.length() - 1).trim();
        }
        // Collapse accidental newlines into spaces instead of truncating multi-sentence transcripts!
        return s.replaceAll("\\s*\\n+\\s*", " ").trim();
    }

    static String clean(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.startsWith("Corrected text:")) {
            s = s.substring("Corrected text:".length()).trim();
        }
        if (s.length() >= 2 && (s.startsWith("\"") && s.endsWith("\"")
                || s.startsWith("“") && s.endsWith("”"))) {
            s = s.substring(1, s.length() - 1).trim();
        }
        int nl = s.indexOf('\n');
        if (nl > 0) {
            s = s.substring(0, nl).trim();
        }
        return s;
    }

    /** Rejects answers that are clearly not a light correction (rewrites, chatty replies, empties). */
    static boolean plausible(String original, String corrected) {
        if (corrected == null || corrected.isEmpty()) {
            return false;
        }
        int a = original.codePointCount(0, original.length());
        int b = corrected.codePointCount(0, corrected.length());
        return b >= a * 0.6 && b <= a * 1.6 + 4;
    }
}
