// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Nara contributors
// Modified for Burmese Voice Keyboard: bilingual Burmese + English CTC decoding, cross-script LM
// boundary reset (preventing forced Burmese transliteration of English words), fixed CTC repeat
// collapse on marks, calibrated log-softmax, and word-boundary completion.
package com.yadanar.burmesekeyboard;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

final class NaraDecoder {
    private static final int TOP = 18;
    private static final int BEAM = 24;
    private static final double ALPHA = 0.65;
    private static final double BURMESE_CHAR_BETA = 0.22;
    private static final double ENGLISH_CHAR_BETA = 0.28;
    private static final double ENGLISH_ENTRY_BONUS = 0.90;
    private static final double SPACE_BETA = 0.12;
    private static final double END_BOUNDARY_WEIGHT = 0.55;
    private static final double INACTIVE = Double.NEGATIVE_INFINITY;
    private static final double MAX_CONTEXT_BOOST = 2.5;

    private static final int SCRIPT_NONE = 0;
    private static final int SCRIPT_BURMESE = 1;
    private static final int SCRIPT_ENGLISH = 2;

    private final NaraLanguageModel lm;
    private final EnglishLexicon lexicon;
    private final String[] tokens;
    private final int[] tokenIds;
    private final int[] allowedIds;

    NaraDecoder(JSONObject metadata, ByteBuffer languageModel, EnglishLexicon lexicon)
            throws IOException, JSONException {
        this.lexicon = lexicon;
        if (metadata.getInt("blankId") != 0 || metadata.getInt("sampleRate") != 16_000
                || metadata.getInt("vocabSize") != 9865) {
            throw new IOException("Nara acoustic and decoder configuration do not match");
        }
        lm = new NaraLanguageModel(languageModel);
        JSONObject alphabet = metadata.getJSONObject("id2char");
        tokens = new String[metadata.getInt("vocabSize")];
        tokenIds = new int[tokens.length];
        List<Integer> valid = new ArrayList<>(160);
        valid.add(0); // CTC blank
        for (int i = 1; i < tokens.length; i++) {
            String key = Integer.toString(i);
            if (alphabet.has(key)) {
                String token = alphabet.getString(key);
                if (NaraSyllables.isSupportedBilingualToken(token) && lm.hasToken(token)) {
                    tokens[i] = token;
                    tokenIds[i] = lm.tokenId(token);
                    valid.add(i);
                }
            }
        }
        allowedIds = new int[valid.size()];
        for (int i = 0; i < valid.size(); i++) {
            allowedIds[i] = valid.get(i);
        }
    }

    String decode(float[][] logits, DictationContext context, BooleanSupplier cancelled) {
        SeedState seed = seedHistory(context);
        Candidate empty = new Candidate("", 0, 0, seed.history, NaraSyllables.initial(),
                                        -1, seed.script, EnglishLexicon.ROOT, 0);
        empty.blank = 0;
        List<Candidate> active = new ArrayList<>(BEAM);
        active.add(empty);

        int topCount = Math.min(TOP, allowedIds.length);
        int[] ids = new int[topCount];
        double[] logProbs = new double[topCount];

        for (float[] row : logits) {
            if (cancelled.getAsBoolean()) {
                return "";
            }
            if (row.length != tokens.length) {
                throw new IllegalArgumentException("Unexpected Nara acoustic output");
            }
            double logZ = computeLogZAndTop(row, ids, logProbs, topCount);
            double blankLogProb = (double) row[0] - logZ;

            Map<String, Candidate> next = new LinkedHashMap<>(BEAM * 3);
            for (Candidate current : active) {
                double total = addLogScores(current.blank, current.letter);

                // Always propagate CTC blank transition even if blank is outside top-K.
                Candidate stayBlank = next.computeIfAbsent(current.text, key -> current.copy());
                stayBlank.blank = addLogScores(stayBlank.blank, total + blankLogProb);

                for (int i = 0; i < topCount; i++) {
                    int id = ids[i];
                    if (id == 0) {
                        continue;
                    }
                    double probability = logProbs[i];
                    String token = tokens[id];
                    if (token == null) {
                        continue;
                    }
                    char ch = token.charAt(0);

                    // Collapse leading or consecutive spaces without fragmenting hypotheses.
                    if (ch == ' ' && (current.text.isEmpty() || current.text.endsWith(" "))) {
                        Candidate dest = next.computeIfAbsent(current.text, key -> current.copy());
                        dest.letter = addLogScores(dest.letter, total + probability);
                        continue;
                    }

                    boolean repeat = current.lastTokenId == id || current.text.endsWith(token);

                    // 1. CTC self-loop collapse: emitting the same token without an intervening blank
                    // keeps the same output text & syllable state.
                    if (repeat && current.letter != INACTIVE) {
                        Candidate same = next.computeIfAbsent(current.text, key -> current.copy());
                        same.letter = addLogScores(same.letter, current.letter + probability);
                    }

                    // 2. Extending the transcript with a new character requires blank if repeated.
                    double source = repeat ? current.blank : total;
                    if (source == INACTIVE) {
                        continue;
                    }

                    // Only allow English apostrophe/hyphen directly after an ASCII letter or digit.
                    if (ch == '\'' || ch == '-') {
                        if (current.text.isEmpty()
                                || !NaraSyllables.isAsciiAlphaNum(current.text.charAt(current.text.length() - 1))) {
                            continue;
                        }
                    }

                    List<NaraSyllables.Tail> state = NaraSyllables.step(current.syllables, token);
                    if (state.isEmpty()) {
                        continue;
                    }

                    String extended = current.text + token;
                    Candidate dest = next.get(extended);
                    if (dest == null) {
                        int tokScript = tokenScript(ch);
                        long baseHistory = current.history;
                        // Reset LM history to word-start '▁' across Burmese <-> English script switches
                        // so 6-gram cross-script backoffs never force Burmese transliteration of English words.
                        if (tokScript != SCRIPT_NONE && current.script != SCRIPT_NONE
                                && tokScript != current.script) {
                            baseHistory = lm.initial;
                        }
                        long history = lm.append(baseHistory, tokenIds[id]);
                        double stepBonus = ch == ' ' ? SPACE_BETA
                            : (tokScript == SCRIPT_ENGLISH ? ENGLISH_CHAR_BETA : BURMESE_CHAR_BETA);
                        // Award English word-entry bonus only upon confirming letter #2 so 1-char Latin noise (e.g. "T")
                        // cannot outscore multi-character Burmese syllables like "ဒီ".
                        boolean confirmingEnglishWord = current.englishLength == 1
                            && NaraSyllables.isAsciiLetter(ch);
                        if (confirmingEnglishWord) {
                            stepBonus += ENGLISH_ENTRY_BONUS;
                        }
                        boolean wordLetter = NaraSyllables.isAsciiLetter(ch)
                            || (current.englishLength > 0 && (ch == '\'' || ch == '-'));
                        int englishLength = wordLetter ? current.englishLength + 1 : 0;
                        int englishNode = wordLetter ? lexicon.step(current.englishNode, ch)
                            : EnglishLexicon.ROOT;
                        if (wordLetter && current.englishLength >= 2
                                && current.englishNode >= 0 && englishNode < 0) {
                            stepBonus -= .3;
                        } else if (!wordLetter && current.englishLength > 0) {
                            stepBonus += wordScore(current, context, tokScript == SCRIPT_BURMESE);
                        }
                        int nextScript = tokScript != SCRIPT_NONE ? tokScript : current.script;
                        dest = new Candidate(extended, current.language + lm.score(history),
                                             current.bonus + stepBonus, lm.retainHistory(history),
                                             state, id, nextScript, englishNode, englishLength);
                        next.put(extended, dest);
                    }
                    dest.letter = addLogScores(dest.letter, source + probability);
                }
            }
            if (next.isEmpty()) {
                return "";
            }
            List<Candidate> ranked = new ArrayList<>(next.values());
            for (Candidate candidate : ranked) {
                candidate.rank = addLogScores(candidate.blank, candidate.letter)
                    + ALPHA * candidate.language + candidate.bonus;
            }
            ranked.sort((a, b) -> Double.compare(b.rank, a.rank));
            active = ranked.subList(0, Math.min(BEAM, ranked.size()));
        }
        return chooseFinal(active, context);
    }

    private static int tokenScript(char ch) {
        if (NaraSyllables.isAsciiAlphaNum(ch) || ch == '\'' || ch == '-') {
            return SCRIPT_ENGLISH;
        }
        if (NaraSyllables.isBurmeseScript(ch)) {
            return SCRIPT_BURMESE;
        }
        return SCRIPT_NONE;
    }

    private SeedState seedHistory(DictationContext context) {
        long state = lm.initial;
        int script = SCRIPT_NONE;
        if (context == null || context.before.length == 0) {
            return new SeedState(state, script);
        }
        for (int codePoint : context.before) {
            if (Character.charCount(codePoint) == 1) {
                char ch = (char) codePoint;
                int s = tokenScript(ch);
                if (s != SCRIPT_NONE && script != SCRIPT_NONE && s != script) {
                    state = lm.initial;
                }
                if (s != SCRIPT_NONE) {
                    script = s;
                }
            }
            state = advance(state, codePoint);
        }
        return new SeedState(state, script);
    }

    private String chooseFinal(List<Candidate> active, DictationContext context) {
        Candidate best = null;
        double bestFinalScore = INACTIVE;

        for (Candidate candidate : active) {
            if (!NaraSyllables.canFinish(candidate.syllables)) {
                continue;
            }
            double score = finalRank(candidate, context);
            if (best == null || score > bestFinalScore) {
                best = candidate;
                bestFinalScore = score;
            }
        }
        return best != null ? best.text : active.get(0).text;
    }

    private double finalRank(Candidate candidate, DictationContext context) {
        String trimmed = candidate.text.trim();
        if (trimmed.isEmpty()) {
            return candidate.rank;
        }
        double rank = candidate.rank + wordScore(candidate, context, false)
            - straySingleLatinPenalty(trimmed);
        if (context != null && context.after.length != 0) {
            long continuation = candidate.history;
            int prevScript = candidate.script;
            double afterScore = 0;
            for (int codePoint : context.after) {
                if (Character.charCount(codePoint) == 1) {
                    int s = tokenScript((char) codePoint);
                    if (s != SCRIPT_NONE && prevScript != SCRIPT_NONE && s != prevScript) {
                        continuation = lm.initial;
                    }
                    if (s != SCRIPT_NONE) {
                        prevScript = s;
                    }
                }
                long extended = lm.append(continuation, modelId(codePoint));
                afterScore += lm.score(extended);
                continuation = lm.retainHistory(extended);
            }
            return rank + Math.max(-MAX_CONTEXT_BOOST,
                Math.min(MAX_CONTEXT_BOOST, ALPHA * afterScore));
        }
        char last = trimmed.charAt(trimmed.length() - 1);
        if (last != '။' && last != '၊' && last != '\'' && last != '-') {
            long ended = lm.append(candidate.history, lm.wordBoundary);
            double endBoundaryScore = lm.score(ended);
            return rank + END_BOUNDARY_WEIGHT * endBoundaryScore;
        }
        if (last == '\'' || last == '-') {
            return rank - 2.0;
        }
        return rank;
    }

    private double wordScore(Candidate candidate, DictationContext context, boolean followedByBurmese) {
        int length = candidate.englishLength;
        if (length == 0) {
            return 0;
        }
        if (length == 1) {
            char letter = candidate.text.charAt(candidate.text.length() - 1);
            boolean burmeseAdjacent = followedByBurmese
                || nearBurmese(candidate.text, candidate.text.length() - 1)
                || (context != null && (nearBurmese(context.rawBefore, context.rawBefore.length())
                                       || nextToBurmese(context.rawAfter)));
            if ((letter == 'T' || letter == 't' || letter == 'D' || letter == 'd') && burmeseAdjacent) {
                return -2.10;
            }
            if (burmeseAdjacent) {
                return -1.45;
            }
            if (letter != 'I' && letter != 'a' && letter != 'A') {
                return -0.95;
            }
            return 0;
        }
        EnglishLexicon.Entry word = lexicon.entryAt(candidate.englishNode);
        if (word != null) {
            return Math.max(.35, Math.min(.95, .62 + .1 * (word.logScore + 6.0)));
        }
        // Penalize truncated English Trie prefixes harder than genuine OOV names.
        if (candidate.englishNode >= 0) {
            return -1.35;
        }
        int wordStart = candidate.text.length() - length;
        boolean capitalized = wordStart >= 0 && wordStart < candidate.text.length()
            && Character.isUpperCase(candidate.text.charAt(wordStart));
        return capitalized ? 0.0 : -0.20;
    }

    private static boolean nearBurmese(String text, int end) {
        int start = Math.max(0, end - 20);
        for (int i = end - 1; i >= start; i--) {
            char c = text.charAt(i);
            if (c == '။' || c == '.' || c == '!' || c == '?' || c == '\n' || c == '\r') {
                return false;
            }
            if (NaraSyllables.isBurmeseScript(c) && c != '၊') {
                return true;
            }
        }
        return false;
    }

    private static boolean nextToBurmese(String text) {
        String next = text.trim();
        return !next.isEmpty() && next.charAt(0) >= '\u1000' && next.charAt(0) <= '\u102a';
    }

    private static double straySingleLatinPenalty(String text) {
        // Penalize isolated 1-char lowercase Latin noise glued directly onto Burmese (e.g. "aတွင်").
        double penalty = 0.0;
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (NaraSyllables.isAsciiLetter(c)) {
                int start = i;
                while (i < text.length() && (NaraSyllables.isAsciiAlphaNum(text.charAt(i))
                        || text.charAt(i) == '\'' || text.charAt(i) == '-')) {
                    i++;
                }
                int len = i - start;
                boolean gluedToBurmese = (start > 0 && NaraSyllables.isBurmeseScript(text.charAt(start - 1)))
                    || (i < text.length() && NaraSyllables.isBurmeseScript(text.charAt(i)));
                if (len == 1 && c >= 'a' && c <= 'z' && gluedToBurmese) {
                    penalty += 2.5;
                }
            } else {
                i++;
            }
        }
        return penalty;
    }

    private int modelId(int codePoint) {
        return lm.tokenId(new String(Character.toChars(codePoint)));
    }

    private long advance(long state, int codePoint) {
        String ch = new String(Character.toChars(codePoint));
        if (!lm.hasToken(ch)) {
            return state;
        }
        return lm.retainHistory(lm.append(state, lm.tokenId(ch)));
    }

    private double computeLogZAndTop(float[] row, int[] ids, double[] logProbs, int topCount) {
        for (int i = 0; i < topCount; i++) {
            ids[i] = 0;
            logProbs[i] = INACTIVE;
        }
        float maxLogit = Float.NEGATIVE_INFINITY;
        for (int id : allowedIds) {
            float value = row[id];
            if (!Float.isFinite(value)) {
                throw new IllegalArgumentException("Non-finite Nara acoustic scores");
            }
            if (value > maxLogit) {
                maxLogit = value;
            }
            if (value <= logProbs[topCount - 1]) {
                continue;
            }
            int place = topCount - 1;
            while (place > 0 && value > logProbs[place - 1]) {
                ids[place] = ids[place - 1];
                logProbs[place] = logProbs[place - 1];
                place--;
            }
            ids[place] = id;
            logProbs[place] = value;
        }
        double sumExp = 0.0;
        for (int id : allowedIds) {
            sumExp += Math.exp((double) row[id] - maxLogit);
        }
        double logZ = maxLogit + Math.log(sumExp);
        for (int i = 0; i < topCount; i++) {
            if (logProbs[i] != INACTIVE) {
                logProbs[i] -= logZ;
            }
        }
        return logZ;
    }

    private static double addLogScores(double a, double b) {
        if (a == INACTIVE || b == INACTIVE) {
            return Math.max(a, b);
        }
        return Math.max(a, b) + Math.log1p(Math.exp(-Math.abs(a - b)));
    }

    private static final class SeedState {
        final long history;
        final int script;

        SeedState(long history, int script) {
            this.history = history;
            this.script = script;
        }
    }

    private static final class Candidate {
        final String text;
        final double language;
        final double bonus;
        final long history;
        final List<NaraSyllables.Tail> syllables;
        final int lastTokenId;
        final int script;
        final int englishNode;
        final int englishLength;
        double blank = INACTIVE;
        double letter = INACTIVE;
        double rank;

        Candidate(String text, double language, double bonus, long history,
                  List<NaraSyllables.Tail> syllables, int lastTokenId, int script,
                  int englishNode, int englishLength) {
            this.text = text;
            this.language = language;
            this.bonus = bonus;
            this.history = history;
            this.syllables = syllables;
            this.lastTokenId = lastTokenId;
            this.script = script;
            this.englishNode = englishNode;
            this.englishLength = englishLength;
        }

        Candidate copy() {
            return new Candidate(text, language, bonus, history, syllables, lastTokenId, script,
                                 englishNode, englishLength);
        }
    }
}
