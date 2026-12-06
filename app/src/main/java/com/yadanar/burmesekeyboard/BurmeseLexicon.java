package com.yadanar.burmesekeyboard;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Offline 41,113-word Burmese lexicon, ICU spelling fixer, and phonological rime+onset index.
 * Repairs misheard non-existent Burmese syllable combinations (such as "မဇာတ်" -> "ပါးစပ်")
 * and supplies fast prefix completions for the suggestion bar.
 */
final class BurmeseLexicon {
    private static final Pattern TRAILING_CASE_PARTICLE = Pattern.compile(
        "^(.+?)(ကို|မှာ|ကနေ|က|နဲ့|နှင့်|မှ|တွေ|များ|တို့|လည်း|ပဲ|ဘဲ|လဲ|တော့|ပါ|တယ်|မယ်|ပြီ|ဘူး|လို့|ရင်|တာ|ခဲ့)$");
    private static final Set<String> NEGATIVE_COMMON_VERBS = new HashSet<>(Arrays.asList(
        "ဟုတ်", "လုပ်", "ပြော", "သွား", "လာ", "စား", "သောက်", "သုံး", "ရှိ", "သိ",
        "မြင်", "ကြည့်", "တွေ့", "ယူ", "ပေး", "ရ", "ရေး", "ရိုက်", "ဖတ်", "ကြား",
        "နားလည်", "နားထောင်", "ထည့်", "ထုတ်", "ပြ", "စောင့်", "ချင်", "ဖြစ်", "နိုင်", "တတ်",
        "ကောင်း", "ကြိုက်", "လွဲ", "အိပ်", "နား", "ထိုင်", "ရပ်", "သင်", "မေး", "ဖြေ",
        "ဖွင့်", "ပိတ်", "ဝယ်", "ရောင်း", "ပြင်", "စစ်", "ဆက်", "ခေါ်", "ပြန်", "ထား",
        "တင်", "ပို့", "မီ", "သေချာ", "နေ", "တူ", "မှန်", "မှား", "ကြောက်", "မေ့", "ပျော်", "ငို"
    ));

    private static final Map<Character, Character> BROAD_CLASS = new HashMap<>(48);
    static {
        for (char c : new char[]{'က', 'ခ', 'ဂ', 'ဃ'}) BROAD_CLASS.put(c, 'K');
        BROAD_CLASS.put('င', 'G');
        for (char c : new char[]{'စ', 'ဆ', 'ဇ', 'ဈ', 'ဿ'}) BROAD_CLASS.put(c, 'S');
        BROAD_CLASS.put('သ', 'X');
        for (char c : new char[]{'တ', 'ထ', 'ဒ', 'ဓ', 'ဋ', 'ဌ', 'ဍ', 'ဎ'}) BROAD_CLASS.put(c, 'T');
        for (char c : new char[]{'န', 'ဏ'}) BROAD_CLASS.put(c, 'N');
        for (char c : new char[]{'ဉ', 'ည'}) BROAD_CLASS.put(c, 'J');
        for (char c : new char[]{'ပ', 'ဖ', 'ဗ', 'ဘ', 'မ'}) BROAD_CLASS.put(c, 'P');
        for (char c : new char[]{'ယ', 'ရ'}) BROAD_CLASS.put(c, 'Y');
        for (char c : new char[]{'လ', 'ဠ'}) BROAD_CLASS.put(c, 'L');
        BROAD_CLASS.put('ဝ', 'W');
        BROAD_CLASS.put('ဟ', 'H');
        BROAD_CLASS.put('အ', 'A');
    }

    private final Set<String> words;
    private final Map<String, String> icuCorrections;
    private final Map<String, List<String>> byBroadSkeleton;
    private final Map<String, List<String>> byPrefix;
    private final Map<String, String[]> englishNextWords;

    BurmeseLexicon(InputStream wordsStream, InputStream correctionsStream, InputStream nextWordsStream)
            throws IOException {
        Set<String> loadedWords = new HashSet<>(56_000);
        Map<String, List<String>> skeletons = new HashMap<>(44_000);
        Map<String, List<String>> prefixes = new HashMap<>(16_000);

        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(wordsStream, StandardCharsets.UTF_8), 32_768)) {
            String line;
            while ((line = reader.readLine()) != null) {
                String w = Normalizer.normalize(line.trim(), Normalizer.Form.NFC);
                if (w.isEmpty()) {
                    continue;
                }
                loadedWords.add(w);
                if (w.length() >= 4) {
                    skeletons.computeIfAbsent(broadSkeleton(w), k -> new ArrayList<>(2)).add(w);
                }
                if (w.length() >= 2) {
                    int maxPrefix = Math.min(4, w.length());
                    for (int p = 1; p <= maxPrefix; p++) {
                        String pref = w.substring(0, p);
                        List<String> bucket = prefixes.computeIfAbsent(pref, k -> new ArrayList<>(4));
                        if (bucket.size() < 8) {
                            bucket.add(w);
                        }
                    }
                }
            }
        }

        Map<String, String> icuMap = new LinkedHashMap<>();
        if (correctionsStream != null) {
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(correctionsStream, StandardCharsets.UTF_8), 4_096)) {
                String line;
                while ((line = reader.readLine()) != null) {
                    String trimmed = line.trim();
                    if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                        continue;
                    }
                    int tab = trimmed.indexOf('\t');
                    if (tab > 0 && tab + 1 < trimmed.length()) {
                        String bad = trimmed.substring(0, tab).trim();
                        String good = Normalizer.normalize(trimmed.substring(tab + 1).trim(), Normalizer.Form.NFC);
                        if (!bad.isEmpty() && !good.isEmpty()) {
                            icuMap.put(bad, good);
                        }
                    }
                }
            }
        }

        Map<String, String[]> nextMap = new HashMap<>(12_000);
        if (nextWordsStream != null) {
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(nextWordsStream, StandardCharsets.UTF_8), 16_384)) {
                String line;
                while ((line = reader.readLine()) != null) {
                    int tab = line.indexOf('\t');
                    if (tab <= 0 || tab + 1 >= line.length()) {
                        continue;
                    }
                    String key = line.substring(0, tab).trim().toLowerCase(Locale.ROOT);
                    String[] cands = line.substring(tab + 1).split("\t");
                    if (!key.isEmpty() && cands.length > 0) {
                        nextMap.put(key, cands);
                    }
                }
            }
        }

        this.words = loadedWords;
        this.icuCorrections = icuMap;
        this.byBroadSkeleton = skeletons;
        this.byPrefix = prefixes;
        this.englishNextWords = nextMap;
    }

    boolean contains(String word) {
        return words.contains(word);
    }

    String applyKnownCorrections(String text) {
        if (text == null || text.isEmpty() || icuCorrections.isEmpty()) {
            return text;
        }
        String result = text;
        for (Map.Entry<String, String> entry : icuCorrections.entrySet()) {
            if (result.contains(entry.getKey())) {
                result = result.replace(entry.getKey(), entry.getValue());
            }
        }
        return result;
    }

    String correctOovToken(String token, String rightClause) {
        if (token == null || token.length() < 4 || contains(token)) {
            return token;
        }
        String suffix = "";
        String stem = token;
        Matcher m = TRAILING_CASE_PARTICLE.matcher(token);
        if (m.matches()) {
            String candidateStem = m.group(1);
            String candidateSuffix = m.group(2);
            if (candidateStem.length() < 4 || contains(candidateStem)
                    || isProtectedBurmeseToken(candidateStem, rightClause)) {
                return token;
            }
            stem = candidateStem;
            suffix = candidateSuffix;
        }
        if (stem.length() < 4 || contains(stem) || isProtectedBurmeseToken(stem, rightClause)) {
            return token;
        }

        List<String> candidates = byBroadSkeleton.get(broadSkeleton(stem));
        if (candidates == null || candidates.isEmpty() || candidates.size() > 3) {
            return token;
        }
        String best = pickCanonicalCandidate(stem, candidates);
        return best != null ? best + suffix : token;
    }

    List<String> suggestPrefix(String prefix, int limit) {
        if (prefix == null || prefix.isEmpty()) {
            return Collections.emptyList();
        }
        String normalized = Normalizer.normalize(prefix, Normalizer.Form.NFC);
        List<String> out = new ArrayList<>(limit);
        if (contains(normalized)) {
            out.add(normalized);
        }
        String lookupKey = normalized.length() > 4 ? normalized.substring(0, 4) : normalized;
        List<String> bucket = byPrefix.get(lookupKey);
        if (bucket != null) {
            for (String w : bucket) {
                if (out.size() >= limit) {
                    break;
                }
                if (w.startsWith(normalized) && !out.contains(w)) {
                    out.add(w);
                }
            }
        }
        if (out.size() < limit && normalized.length() >= 2) {
            for (String w : words) {
                if (w.startsWith(normalized) && !out.contains(w)) {
                    out.add(w);
                    if (out.size() >= limit) {
                        break;
                    }
                }
            }
        }
        return out;
    }

    List<String> suggestEnglishNext(String prevTwoWordsLower, String prevWordLower, int limit) {
        List<String> out = new ArrayList<>(limit);
        if (prevTwoWordsLower != null) {
            String[] cands = englishNextWords.get(prevTwoWordsLower);
            if (cands != null) {
                for (String c : cands) {
                    if (out.size() < limit && !out.contains(c)) {
                        out.add(c);
                    }
                }
            }
        }
        if (out.size() < limit && prevWordLower != null) {
            String[] cands = englishNextWords.get(prevWordLower);
            if (cands != null) {
                for (String c : cands) {
                    if (out.size() < limit && !out.contains(c)) {
                        out.add(c);
                    }
                }
            }
        }
        return out;
    }

    private boolean isProtectedBurmeseToken(String stem, String rightClause) {
        // Protect negative verbs ("မသွား", "မသေချာ") and verb/clause suffixes.
        if (stem.startsWith("မ")) {
            if (stem.length() < 5) {
                return true;
            }
            String rest = stem.substring(1);
            if (NEGATIVE_COMMON_VERBS.contains(rest)) {
                return true;
            }
            String trimmedRight = rightClause != null ? rightClause.trim() : "";
            if (trimmedRight.matches("^(?:ဘူး|နဲ့|နှင့်|တယ်|မယ်|ပြီ|ဘဲ|ပဲ|လို့|ရင်|တာ|နေ|ချင်|နိုင်|တတ်).*")) {
                return true;
            }
        }
        // Protect explicit numeral compounds ("တစ်ခု...") and pure numerals.
        if (stem.startsWith("တစ်") || stem.charAt(0) >= '\u1040' && stem.charAt(0) <= '\u1049') {
            return true;
        }
        return false;
    }

    private static String pickCanonicalCandidate(String input, List<String> candidates) {
        if (candidates.size() == 1) {
            String only = candidates.get(0);
            return safePhoneticDistance(input, only) ? only : null;
        }
        String best = null;
        int bestScore = Integer.MIN_VALUE;
        for (String cand : candidates) {
            if (!safePhoneticDistance(input, cand)) {
                continue;
            }
            // Prefer well-formed full spellings (e.g. "ပါးစပ်" over shortened "ပစပ်")
            // and shared ending rimes.
            int score = cand.length() * 2;
            if (cand.endsWith(input.substring(Math.max(0, input.length() - 2)))) {
                score += 3;
            }
            if (cand.contains("\u102c") || cand.contains("\u1038")) {
                score += 2;
            }
            if (score > bestScore) {
                bestScore = score;
                best = cand;
            }
        }
        return best;
    }

    private static boolean safePhoneticDistance(String a, String b) {
        // Guard length delta and require identical syllable anchor count via broad skeleton match.
        return Math.abs(a.length() - b.length()) <= 2;
    }

    static String broadSkeleton(String word) {
        // Strip non-final creaky/heavy tone marks only (keep final syllable visarga/aukmyit intact).
        StringBuilder toneNorm = new StringBuilder(word.length());
        for (int i = 0; i < word.length(); i++) {
            char ch = word.charAt(i);
            if ((ch == '\u1037' || ch == '\u1038') && i < word.length() - 1) {
                continue;
            }
            toneNorm.append(ch);
        }
        String s = toneNorm.toString();
        s = s.replace("ာတ်", "တ်").replace("ါတ်", "တ်")
             .replace("ာပ်", "တ်").replace("ါပ်", "တ်")
             .replace("ပ်", "တ်").replace("ဒ်", "တ်").replace("ဓ်", "တ်").replace("ဗ်", "တ်")
             .replace("ာန်", "န်").replace("ာမ်", "န်").replace("မ်", "န်").replace("ံ", "န်");

        StringBuilder stripped = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if ((ch == 'ာ' || ch == 'ါ') && i + 1 < s.length()
                    && s.charAt(i + 1) >= '\u1000' && s.charAt(i + 1) <= '\u1021') {
                continue;
            }
            stripped.append(ch);
        }

        StringBuilder out = new StringBuilder(stripped.length());
        for (int i = 0; i < stripped.length(); i++) {
            char ch = stripped.charAt(i);
            if (ch == 'ါ') ch = 'ာ';
            else if (ch == 'ီ') ch = 'ိ';
            else if (ch == 'ူ') ch = 'ု';
            else if (ch == 'ဲ') ch = 'ေ';
            Character mapped = BROAD_CLASS.get(ch);
            out.append(mapped != null ? mapped : ch);
        }
        return out.toString();
    }
}
