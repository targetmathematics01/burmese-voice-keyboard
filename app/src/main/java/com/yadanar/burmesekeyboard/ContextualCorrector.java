package com.yadanar.burmesekeyboard;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Checks the new transcript against nearby text before the speech segment is committed. */
final class ContextualCorrector {
    private static final int CLAUSE_WINDOW = 80;
    private static final int MAX_EDIT_LENGTH = 24;

    private static final Pattern STRAY_STOP = Pattern.compile(
        "(?<![A-Za-z0-9_@./-])([A-Za-z]{3,})[ \\t]+(တ|ဒ|တ်|ဒ်|က်|ပ်)(?=$|[ \\t။၊.!?,])");
    private static final Pattern CROSS_SCRIPT_STATUS = Pattern.compile(
        "(?<![\\u1039A-Za-z0-9_])(?:စတေး|စတေ|စတ|သတေ|သတ)[ \\t]+(?i:[dt][aeiuo][stz]?|t[ae]s|tus|tes|das|tat)(?![A-Za-z0-9_@/-])");
    private static final Pattern CROSS_SCRIPT_KEYBOARD = Pattern.compile(
        "(?<![\\u1039A-Za-z0-9_])(?:ကီး|ခီး)[ \\t]+(?i:bo(?:a?r?d|od)?|b[ou]t|borad)(?![A-Za-z0-9_@/-])");
    private static final Pattern CROSS_SCRIPT_ANDROID = Pattern.compile(
        "(?<![\\u1039A-Za-z0-9_])(?:အန်|အန်း)[ \\t]+(?i:dri?oi?d|droi?d)(?![A-Za-z0-9_@/-])");
    private static final Pattern CROSS_SCRIPT_TELEGRAM = Pattern.compile(
        "(?<![\\u1039A-Za-z0-9_])(?:တယ်လီ|တလီ)[ \\t]+(?i:gra[mn]|gram)(?![A-Za-z0-9_@/-])");
    private static final Pattern DIRECT_T_STATUS_VAR = Pattern.compile(
        "(?<![A-Za-z0-9_@./-])[TtDd][ \\t]+([Cc]hites|staytus|[Tt]ad[aeiu]s|[Ss][td][aeiu][td][aeiu]s|Status)(?![A-Za-z0-9_@/-])");
    private static final Pattern PALATAL_STATUS = Pattern.compile(
        "(?<![A-Za-z0-9_@./-])([Cc]h[aeiu]t[aeiu]s|stat[iu]s|staytus|[Ss][td][aeiu][td][aeiu]s|[Tt][aeiu]?[td][aeiu]s)(?![A-Za-z0-9_@/-])");
    private static final Pattern ISOLATED_STATES = Pattern.compile(
        "(?<![A-Za-z0-9_@./-])([Ss]tates)(?![A-Za-z0-9_@/-])");
    private static final Pattern ISOLATED_TD = Pattern.compile(
        "(?<![A-Za-z0-9_@./-])[TtDd](?![A-Za-z0-9_@./-])");
    private static final Pattern VOICE_KEYBOARD_VARIANT = Pattern.compile(
        "(?<![A-Za-z0-9_@./-])(?:ဘ[ \\t]*oys|b[ \\t]+oys|voys|vois|voise|voyce)"
        + "[ \\t]+(?i:keyboard|key[ \\t]+bo(?:a?r?d|od)?)(?![A-Za-z0-9_@/-])");
    private static final Pattern SPLIT_KEYBOARD = Pattern.compile(
        "(?i)(?<![A-Za-z0-9_@./-])key[ \\t]+bo(?:a?r?d|od)?(?![A-Za-z0-9_@/-])");
    private static final Pattern SPLIT_TECH = Pattern.compile(
        "(?i)(?<![A-Za-z0-9_@./-])(face[ \\t]+book|you[ \\t]+tube|git[ \\t]+hub|tik[ \\t]+tok|wi[ \\t]+fi)(?![A-Za-z0-9_@/-])");
    private static final Pattern ENGLISH_WORD = Pattern.compile(
        "(?<![A-Za-z0-9_])[A-Za-z]+(?:['-][A-Za-z]+)*(?![A-Za-z0-9_])");
    private static final Pattern KEYBOARD_ALIAS = Pattern.compile("keyboo?d|keybo|keybord|keyborad|keybard");
    private static final Pattern BURMESE_ROMANIZATION = Pattern.compile(
        ".*(?:aung|yaung|ein|anar|ngon|alay|kyaw|nyein|thandar|thura|thurein|kyiphyu|yadanar).*");
    private static final Pattern BURMESE_ONSET_ROMAN = Pattern.compile(
        "^(?:ky|gy|hm|hn|hl|ht|ny|my|py|by|ng|shw|zw|th[ui]).*");
    private static final Pattern ENGLISH_SUFFIX_HINT = Pattern.compile(
        ".*(?:tion|sion|ment|ness|able|ible|ing|ous|ive|ity|ize|ise|gram|roid|board|phone)$");

    private static final Pattern NUMERAL_CLASSIFIER = Pattern.compile(
        "(?<!\\u1039)တ(ခုတည်း|ယောက်တည်း|ခါတည်း|ခုခု|ယောက်ယောက်|နေရာရာ|ကိုယ်လုံး"
        + "|ခု|ယောက်|ခါ|မျိုး|ကြိမ်|လုံး|ချက်|ပုဒ်|စောင်|အုပ်|နေ့|ည|လ|နှစ်|ပတ်"
        + "|နာရီ|မိနစ်|စက္ကန့်|ခဏ|ပိုင်း|ခြမ်း|ဝက်|ချို့|စုံ|ကောင်|ပင်|ပွင့်|ရွက်|ခွန်း"
        + "|လွှာ|ထပ်|ခန်း|အိမ်|နေရာ|ဘက်|ဖက်|ဆင့်)(?![\\u102b-\\u103e\\u1039\\u103a])");

    private static final Pattern PARTICLE = Pattern.compile("လည်း|ပဲ|ဘဲ|လဲ");
    private static final Pattern NEGATIVE_PREDICATE = Pattern.compile(
        "မ\\s*(?:ဟုတ်|လုပ်|ပြော|သွား|လာ|စား|သောက်|သုံး|ရှိ|သိ|မြင်|ကြည့်|ကြည့်"
        + "|တွေ့|ယူ|ပေး|ရ|ရေး|ရိုက်|ဖတ်|ကြား|နားလည်|နားထောင်|ထည့်|ထုတ်|ပြ|စောင့်|စောင့်"
        + "|ချင်|ဖြစ်|နိုင်|တတ်|ကောင်း|ကြိုက်|လွဲ|အိပ်|နား|ထိုင်|ရပ်|သင်|မေး|ဖြေ|ဖွင့်|ပိတ်"
        + "|ဝယ်|ရောင်း|ပြင်|စစ်|ဆက်|ခေါ်|ပြန်|ထား|တင်|ပို့|မီ)(?:\\s*(?:တော့|နိုင်|ချင်|ရ|ဘူး|ပေး|သေး)){0,3}\\s*$");
    private static final Pattern NON_NEGATIVE_MA_STEM = Pattern.compile(
        ".*(?:ဆရာမ|ညီမ|အစ်မ|အမ|မိန်းမ|သူမ|ကျွန်မ|ကျမ|မမ|ဗမာ|သမ|အမေ|မေမေ|သမီး)$");
    private static final Pattern NON_NEGATIVE_TAIL_END = Pattern.compile(
        ".*(?:တာ|သလို|လို|နဲ့|နှင့်|ကို|မှာ|က|မှ|အတွက်|ကြောင့်|မို့|တိုင်း|ချည်း|လောက်|တော့|သာ|ပဲ|ဘဲ|လဲ|လည်း|နေ့|နက်|န္တလေး)$");
    private static final Pattern POSTPOSITION_BEFORE_PAE = Pattern.compile(
        "(?:နဲ့|နှင့်|ကို|မှာ|က|မှ|လို|သလို|တာ|ချည်း|အတိုင်း|လောက်|သာ|ကြောင့်|မို့|အတွက်|တော့|တောင်|လည်း|ပဲ|ပြီး|နေ|ခဲ့|မယ့်|မယ်|တဲ့|သော)\\s*$");
    private static final Pattern FOCUS_PHRASE = Pattern.compile(
        "(?:ဒီလို|အဲလို|အဲ့လို|အဲဒီလို|အဲ့ဒီလို|ဒါ|အဲဒါ|အဲ့ဒါ|ဒီအတိုင်း|အဲဒီအတိုင်း|သူမ|သူ|ငါ|မင်း"
        + "|ကျွန်တော်|ကျွန်မ|ကျနော်|ကျမ|တစ်ခု|တစ်ယောက်|တစ်မျိုး|တစ်ခါ|ဒီမှာ|အဲဒီမှာ|ဒီနေ့|အခု)\\s*$");
    private static final Pattern DUCK_NOUN_TAIL = Pattern.compile("^(?:ဥ|သား|ကလေး|ကောင်|ခြံ|မွေး|ရိုင်း|ငန်း)");
    private static final Pattern QUESTION = Pattern.compile(
        "(?:ဘာ(?!သာ|မှ|ပဲ|တစ်ခုမှ)|ဘယ်(?!ဘက်ကမှ|သူမှ|သူမဆို|တော့မှ)|ဘယ်နှစ်|ဘယ်လို)"
        + "[^။၊.!?\\n\\r]{0,48}$");
    private static final Pattern POSTPOSITION_BEFORE_LAE = Pattern.compile(
        "(?:မှာ|ကို|နဲ့|နှင့်|မှ|အတွက်|ကြောင့်|တုန်းက|ထဲက|ပေါ်မှာ|အောက်မှာ|ကြားမှာ)\\s*$");
    private static final Pattern ADDITIVE_SUBJECT = Pattern.compile(
        "(?:ကျွန်တော်|ကျွန်မ|ကျနော်|ကျမ|သူမ|သူတို့|သူ|ငါတို့|ငါ|မင်းတို့|မင်း|ဒီဟာ|ဒါ|အဲဒါ|အဲ့ဒါ|ဆရာ|ဆရာမ)\\s*$");
    private static final Pattern ADDITIVE_PREDICATE = Pattern.compile(
        "^(?:မ)?(?:လာ|သွား|လုပ်|ပြော|သိ|ရှိ|မြင်|တွေ့|ကြိုက်|စား|ဖတ်|ရေး|ထည့်|ယူ|ပေး|ဖြစ်|ပါ|နားလည်|ကောင်း|လို|ဆိုင်|မှန်|လှ|များ)");
    private static final Pattern QUESTION_TAIL = Pattern.compile("^(?:ဆို|လို့|တဲ့|နော်|မသိ|[။၊.!?])");
    private static final Pattern OTHER_SUBJECT = Pattern.compile(
        "[^\\s]\\s+(?:ကျွန်တော်|ကျွန်မ|ကျနော်|ကျမ|သူမ|သူတို့|သူ|ငါတို့|ငါ|မင်းတို့|မင်း)\\s*$");

    private static final Pattern ISOLATED_STRESS = Pattern.compile(
        "(?<![A-Za-z0-9_@./-])([Ss]tress)(?![A-Za-z0-9_@/-])");
    private static final Pattern STATUS_POST_CONTEXT = Pattern.compile(
        "(?i)(?:voice\\s+keyboard|keyboard|facebook|status|တင်|ရေး|ဖတ်|ဒီ\\s*$)");
    private static final Pattern STRESS_HEALTH_TAIL = Pattern.compile(
        "^(?:များ|ပိ|ယူ|ပြေ|လျှော့|ဖြစ်|ဝင်|ခံ)");
    private static final Pattern BURMESE_TOKEN = Pattern.compile("[\\u1000-\\u104f]{4,}");

    private final EnglishLexicon lexicon;
    private final BurmeseLexicon burmeseLexicon;

    ContextualCorrector(EnglishLexicon lexicon) {
        this(lexicon, null);
    }

    ContextualCorrector(EnglishLexicon lexicon, BurmeseLexicon burmeseLexicon) {
        this.lexicon = lexicon;
        this.burmeseLexicon = burmeseLexicon;
    }

    String correct(String utterance, DictationContext context) {
        if (utterance.isEmpty()) {
            return utterance;
        }
        String before = context != null ? context.rawBefore : "";
        String after = context != null ? context.rawAfter : "";
        boolean burmeseMode = context == null || context.burmeseKeyboard;

        String icuFixed = burmeseLexicon != null ? burmeseLexicon.applyKnownCorrections(utterance) : utterance;
        String fused = absorbStrayStops(icuFixed, before, after);
        String phrases = correctPhrases(fused, before, after, burmeseMode);
        String demonstratives = convertStrayDemonstrative(phrases, before, after);
        String stressFixed = correctContextualStress(demonstratives, before, after);
        String english = correctEnglish(stressFixed, before, after);
        String numerals = correctNumerals(english);
        String particles = correctParticles(numerals, before, after);
        return burmeseLexicon != null ? correctBurmeseOov(particles, after) : particles;
    }

    private static String correctContextualStress(String text, String before, String after) {
        return replace(text, ISOLATED_STRESS, m -> {
            if (isStructured(text, m.start(), m.end())) {
                return m.group();
            }
            String left = leftClause(before, text, m.start());
            String right = rightClause(after, text, m.end());
            if (STRESS_HEALTH_TAIL.matcher(right.trim()).find()) {
                return m.group();
            }
            String nearby = left + " " + right;
            boolean hasStatusCue = STATUS_POST_CONTEXT.matcher(nearby).find()
                || (before != null && STATUS_POST_CONTEXT.matcher(before).find());
            boolean hasDemonstrative = left.matches(".*(?:ဒီ|အဲဒီ|အဲ့ဒီ)\\s*$");
            boolean actionCue = nearby.matches(".*(?i)(?:voice\\s+keyboard|keyboard|facebook|status|တင်|ရေး).*");
            return (hasDemonstrative && actionCue) || (hasDemonstrative && right.trim().startsWith("ကို"))
                ? (hasStatusCue ? "Status" : m.group())
                : m.group();
        });
    }

    private String correctBurmeseOov(String text, String after) {
        return replace(text, BURMESE_TOKEN, m -> {
            String right = rightClause(after, text, m.end());
            return burmeseLexicon.correctOovToken(m.group(), right);
        });
    }

    private String absorbStrayStops(String text, String before, String after) {
        return replace(text, STRAY_STOP, m -> {
            if (isStructured(text, m.start(), m.end())) {
                return m.group();
            }
            String original = m.group(1);
            String lower = original.toLowerCase(Locale.ROOT);
            if (isAllCaps(original) || hasInternalUpperCase(original) || lexicon.contains(lower)) {
                return m.group();
            }
            String stop = m.group(2);
            String left = leftClause(before, text, m.start());
            String right = rightClause(after, text, m.end());
            Set<String> contextWords = collectEnglishContextWords(left, right, before, after);
            String previousWord = previousAsciiWord(left);

            EnglishLexicon.Entry bestExact = null;
            double bestScore = Double.NEGATIVE_INFINITY;
            for (String tail : stopTails(stop)) {
                String joined = lower + tail;
                EnglishLexicon.Entry entry = lexicon.lookup(joined);
                if (entry != null) {
                    double score = entry.logScore + contextBoost(entry.lower, previousWord, contextWords);
                    if (score > bestScore) {
                        bestScore = score;
                        bestExact = entry;
                    }
                }
            }
            if (bestExact != null) {
                return formatReplacement(original, bestExact.surface);
            }
            String[] shortTails = stopTails(stop);
            String bestGuess = null;
            double bestGuessScore = Double.NEGATIVE_INFINITY;
            for (int i = 0; i < Math.min(3, shortTails.length); i++) {
                String probe = lower + shortTails[i];
                MatchCandidate cand = findBestLexiconMatch(
                    probe, original, false, adjacentEnglish(left, right), previousWord, contextWords);
                if (cand != null && cand.score > bestGuessScore) {
                    bestGuessScore = cand.score;
                    bestGuess = cand.surface;
                }
            }
            return bestGuess != null ? bestGuess : m.group();
        });
    }

    private static String[] stopTails(String stop) {
        switch (stop) {
            case "တ":
            case "ဒ":
            case "တ်":
            case "ဒ်":
                return new String[] { "d", "t", "rd", "rt", "ad", "at", "ed", "de", "te", "ard", "art" };
            case "က်":
                return new String[] { "k", "c", "ck", "ke", "ak", "ek", "rk" };
            case "ပ်":
                return new String[] { "p", "pe", "ap", "ep" };
            default:
                return new String[0];
        }
    }

    private String correctPhrases(String text, String before, String after, boolean burmeseMode) {
        String step0a = replace(text, CROSS_SCRIPT_STATUS,
            m -> isStructured(text, m.start(), m.end()) ? m.group() : "Status");
        String step0b = replace(step0a, CROSS_SCRIPT_KEYBOARD,
            m -> isStructured(step0a, m.start(), m.end()) ? m.group() : "keyboard");
        String step0c = replace(step0b, CROSS_SCRIPT_ANDROID,
            m -> isStructured(step0b, m.start(), m.end()) ? m.group() : "Android");
        String step0d = replace(step0c, CROSS_SCRIPT_TELEGRAM,
            m -> isStructured(step0c, m.start(), m.end()) ? m.group() : "Telegram");

        String step1 = replace(step0d, VOICE_KEYBOARD_VARIANT,
            m -> isStructured(step0d, m.start(), m.end()) ? m.group() : "voice keyboard");

        String step2 = replace(step1, SPLIT_KEYBOARD, m ->
            isStructured(step1, m.start(), m.end()) ? m.group() : matchCase(m.group(), "keyboard"));

        String step3 = replace(step2, SPLIT_TECH, m -> {
            if (isStructured(step2, m.start(), m.end())) {
                return m.group();
            }
            String joined = m.group().replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
            EnglishLexicon.Entry entry = lexicon.lookup(joined);
            return entry != null ? entry.surface : m.group();
        });

        String step4 = replace(step3, DIRECT_T_STATUS_VAR,
            m -> isStructured(step3, m.start(), m.end()) ? m.group() : "ဒီ Status");

        String step5 = replace(step4, PALATAL_STATUS, m -> {
            String token = m.group(1);
            String lower = token.toLowerCase(Locale.ROOT);
            if (isStructured(step4, m.start(), m.end())) {
                return m.group();
            }
            // Keep valid lexicon words (such as "status", "tides", "chutes") untouched here.
            if (lexicon.contains(lower)) {
                return m.group();
            }
            String left = leftClause(before, step4, m.start());
            String right = rightClause(after, step4, m.end());
            if (left.matches(".*(?i)\\b(?:Mr|Ko|Ma|U|Daw|Dr)\\s+$")) {
                return m.group();
            }
            boolean hasSignal = burmeseMode
                || nearBurmese(left)
                || nearBurmese(right)
                || left.matches(".*(?i)(?:^|\\s)[td]\\s*$");
            return hasSignal ? "Status" : m.group();
        });

        return replace(step5, ISOLATED_STATES, m -> {
            if (isStructured(step5, m.start(), m.end()) || !burmeseMode) {
                return m.group();
            }
            String left = leftClause(before, step5, m.start());
            String right = rightClause(after, step5, m.end());
            if (left.matches(".*(?i)\\b(?:united|member|other|several|many|fifty|50)\\s+$")) {
                return m.group();
            }
            boolean isolated = !adjacentEnglish(left, right) && !nearEnglishClause(left, right);
            boolean burmeseStatusCue = nearBurmese(left) || nearBurmese(right) || step5.trim().equalsIgnoreCase("states");
            return isolated && burmeseStatusCue ? "Status" : m.group();
        });
    }

    private static String convertStrayDemonstrative(String text, String before, String after) {
        return replace(text, ISOLATED_TD, m -> {
            int start = m.start();
            int end = m.end();
            if (isStructured(text, start, end)) {
                return m.group();
            }
            // Protect hyphenated or affixed tokens (e.g., "T-shirt", "D.C.", "V2").
            if ((start > 0 && isLetterOrDashOrDigit(text.charAt(start - 1)))
                    || (end < text.length() && isLetterOrDashOrDigit(text.charAt(end)))) {
                return m.group();
            }
            String left = leftClause(before, text, start);
            String right = rightClause(after, text, end);
            String trimmedLeft = left.trim();
            String trimmedRight = right.trim();

            // Protect English labels/codes such as "Vitamin D", "Grade D", "T shirt", "A B D".
            if (trimmedLeft.matches(".*\\b[A-Za-z0-9]+$") || trimmedRight.matches("^(?i:shirts?)\\b.*")
                    || trimmedRight.matches("^[A-Za-z](?:\\b|$).*")) {
                return m.group();
            }
            boolean burmeseContext = nearBurmese(left) || nearBurmese(right);
            return burmeseContext ? "ဒီ" : m.group();
        });
    }

    private static boolean isLetterOrDashOrDigit(char ch) {
        return Character.isLetterOrDigit(ch) || ch == '-' || ch == '.' || ch == '/' || ch == '\'';
    }

    private String correctEnglish(String text, String before, String after) {
        return replace(text, ENGLISH_WORD, match -> {
            String original = match.group();
            String word = original.toLowerCase(Locale.ROOT);
            if (isStructured(text, match.start(), match.end())
                    || word.length() < 5
                    || word.length() > MAX_EDIT_LENGTH
                    || !isLowerAsciiWord(word)
                    || isAllCaps(original)
                    || hasInternalUpperCase(original)
                    || lexicon.contains(word)) {
                return original;
            }
            if (KEYBOARD_ALIAS.matcher(word).matches()) {
                return formatReplacement(original, "keyboard");
            }
            boolean capitalized = Character.isUpperCase(original.charAt(0));
            if (isLikelyBurmeseRomanization(word, capitalized)) {
                return original;
            }
            String left = leftClause(before, text, match.start());
            String right = rightClause(after, text, match.end());
            Set<String> contextWords = collectEnglishContextWords(left, right, before, after);
            String previousWord = previousAsciiWord(left);
            MatchCandidate best = findBestLexiconMatch(
                word, original, capitalized, adjacentEnglish(left, right), previousWord, contextWords);
            return best != null ? best.surface : original;
        });
    }

    private MatchCandidate findBestLexiconMatch(String word, String original, boolean capitalized,
                                                boolean inEnglishPhrase, String previousWord,
                                                Set<String> contextWords) {
        Set<EnglishLexicon.Entry> candidates = new LinkedHashSet<>();
        for (EnglishLexicon.Entry h : lexicon.homophones(EnglishLexicon.phoneticCode(word))) {
            candidates.add(h);
        }
        // Check adjacent transpositions directly (e.g., "Andriod" -> "Android").
        char[] letters = word.toCharArray();
        for (int i = 1; i < letters.length; i++) {
            char first = letters[i - 1];
            letters[i - 1] = letters[i];
            letters[i] = first;
            EnglishLexicon.Entry transposed = lexicon.lookup(new String(letters));
            if (transposed != null) {
                candidates.add(transposed);
            }
            letters[i] = letters[i - 1];
            letters[i - 1] = first;
        }

        int maxDist = capitalized ? 1 : (word.length() >= 6 ? 2 : 1);
        int wordMask = charMask(word);
        int minLen = Math.max(3, word.length() - maxDist);
        int maxLen = Math.min(MAX_EDIT_LENGTH, word.length() + maxDist);
        char firstChar = word.charAt(0);
        for (int len = minLen; len <= maxLen; len++) {
            EnglishLexicon.Entry[] bucket = lexicon.entriesOfLength(len);
            if (bucket == null) {
                continue;
            }
            for (EnglishLexicon.Entry entry : bucket) {
                if (entry.lower.charAt(0) != firstChar) {
                    continue;
                }
                if (Integer.bitCount(wordMask ^ charMask(entry.lower)) <= maxDist * 2 + 1) {
                    candidates.add(entry);
                }
            }
        }

        EnglishLexicon.Entry best = null;
        double bestScore = Double.NEGATIVE_INFINITY;
        double secondBestScore = Double.NEGATIVE_INFINITY;
        int bestDist = Integer.MAX_VALUE;
        int secondDist = Integer.MAX_VALUE;

        for (EnglishLexicon.Entry entry : candidates) {
            if (entry.lower.charAt(0) != firstChar || Math.abs(entry.lower.length() - word.length()) > maxDist) {
                continue;
            }
            // Never overwrite an unknown capitalized proper name (e.g., "Sofia") with a lowercase noun ("sofa").
            if (capitalized && !Character.isUpperCase(entry.surface.charAt(0))) {
                continue;
            }
            int distance = editDistance(word, entry.lower);
            if (distance > maxDist) {
                continue;
            }
            if (capitalized && distance > 1) {
                continue;
            }
            int prefixLen = sharedPrefix(word, entry.lower);
            double prefixBonus = prefixLen >= 4 ? 0.45 : (prefixLen >= 3 ? 0.2 : 0.0);
            double score = 0.75 * entry.logScore - 2.2 * distance + prefixBonus
                + contextBoost(entry.lower, previousWord, contextWords)
                + (inEnglishPhrase ? 0.15 : 0.0);

            if (score > bestScore) {
                secondBestScore = bestScore;
                secondDist = bestDist;
                bestScore = score;
                bestDist = distance;
                best = entry;
            } else if (score > secondBestScore) {
                secondBestScore = score;
                secondDist = distance;
            }
        }
        if (best == null) {
            return null;
        }
        double minScore = capitalized ? -7.4 : -9.2;
        boolean clearWin = (bestScore - secondBestScore >= 0.45) || (secondDist > bestDist);
        if (bestScore >= minScore && clearWin) {
            return new MatchCandidate(formatReplacement(original, best.surface), bestScore);
        }
        return null;
    }

    private static double contextBoost(String candidateLower, String previousWord, Set<String> contextWords) {
        double boost = 0.0;
        if (contextWords.contains(candidateLower)) {
            boost += 1.8;
        }
        if ("voice".equals(previousWord)) {
            if ("keyboard".equals(candidateLower)) {
                boost += 1.6;
            } else if ("message".equals(candidateLower) || "mail".equals(candidateLower)
                    || "chat".equals(candidateLower) || "note".equals(candidateLower)) {
                boost += 0.8;
            }
        } else if ("android".equals(previousWord) || "ios".equals(previousWord)) {
            if ("keyboard".equals(candidateLower) || "status".equals(candidateLower)
                    || "phone".equals(candidateLower) || "system".equals(candidateLower)
                    || "version".equals(candidateLower)) {
                boost += 0.9;
            }
        }
        return boost;
    }

    private static Set<String> collectEnglishContextWords(String left, String right,
                                                          String before, String after) {
        Set<String> words = new LinkedHashSet<>();
        addAsciiWords(words, before);
        addAsciiWords(words, left);
        addAsciiWords(words, right);
        addAsciiWords(words, after);
        return words;
    }

    private static void addAsciiWords(Set<String> dest, String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        Matcher m = ENGLISH_WORD.matcher(text);
        while (m.find()) {
            String w = m.group().toLowerCase(Locale.ROOT);
            if (w.length() >= 3) {
                dest.add(w);
            }
        }
    }

    private static String previousAsciiWord(String left) {
        String trimmed = left.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        int end = trimmed.length();
        int start = end;
        while (start > 0 && NaraSyllables.isAsciiLetter(trimmed.charAt(start - 1))) {
            start--;
        }
        return start < end ? trimmed.substring(start, end).toLowerCase(Locale.ROOT) : "";
    }

    private static String formatReplacement(String original, String surface) {
        if (surface.isEmpty()) {
            return surface;
        }
        if (Character.isUpperCase(surface.charAt(0))) {
            return surface;
        }
        return matchCase(original, surface);
    }

    private boolean adjacentEnglish(String left, String right) {
        Matcher l = ENGLISH_WORD.matcher(left);
        boolean before = false;
        while (l.find()) {
            if (left.substring(l.end()).trim().isEmpty()) {
                before = lexicon.contains(l.group());
            }
        }
        Matcher r = ENGLISH_WORD.matcher(right);
        return before || (r.find() && right.substring(0, r.start()).trim().isEmpty()
            && lexicon.contains(r.group()));
    }

    private static boolean nearEnglishClause(String left, String right) {
        Matcher l = ENGLISH_WORD.matcher(left);
        int englishCount = 0;
        while (l.find()) {
            englishCount++;
        }
        Matcher r = ENGLISH_WORD.matcher(right);
        while (r.find()) {
            englishCount++;
        }
        return englishCount >= 2;
    }

    private static String correctNumerals(String text) {
        return replace(text, NUMERAL_CLASSIFIER, m -> "တစ်" + m.group(1));
    }

    private static String correctParticles(String text, String before, String after) {
        return replace(text, PARTICLE, m -> {
            String left = leftClause(before, text, m.start());
            String right = rightClause(after, text, m.end());
            String following = right.trim();
            switch (m.group()) {
                case "ပဲ":
                    return isNegativeVerbClause(left) ? "ဘဲ" : m.group();
                case "ဘဲ": {
                    boolean directNoun = !right.isEmpty() && !Character.isWhitespace(right.charAt(0))
                        && DUCK_NOUN_TAIL.matcher(right).find();
                    boolean endsPhrase = following.isEmpty() || Character.isWhitespace(right.charAt(0));
                    boolean strongFocus = left.matches(".*(?:ဒီလို|အဲလို|အဲ့လို|အဲဒီလို|အဲ့ဒီလို|ဒီအတိုင်း)\\s*$");
                    boolean postposition = POSTPOSITION_BEFORE_PAE.matcher(left).find();
                    return !directNoun && !isNegativeVerbClause(left)
                        && (postposition || (FOCUS_PHRASE.matcher(left).find() && (endsPhrase || strongFocus)))
                        ? "ပဲ" : m.group();
                }
                case "လည်း":
                    return QUESTION.matcher(left).find() && !OTHER_SUBJECT.matcher(left).find()
                        && (following.isEmpty() || QUESTION_TAIL.matcher(following).find()) ? "လဲ" : m.group();
                case "လဲ": {
                    boolean fusedFall = !right.isEmpty() && !Character.isWhitespace(right.charAt(0))
                        && following.matches("^(?:ကျ|လှယ်|ပြောင်း|ချ|သွား|လျောင်း|နေ|မယ်).*");
                    if (fusedFall || QUESTION.matcher(left).find() || following.startsWith("?")) {
                        return m.group();
                    }
                    boolean postposition = POSTPOSITION_BEFORE_LAE.matcher(left).find();
                    boolean subject = ADDITIVE_SUBJECT.matcher(left).find()
                        && (following.isEmpty() || ADDITIVE_PREDICATE.matcher(following).find()
                            || !QUESTION_TAIL.matcher(following).find());
                    return postposition || subject ? "လည်း" : m.group();
                }
                default:
                    return m.group();
            }
        });
    }

    private static boolean isNegativeVerbClause(String left) {
        if (NEGATIVE_PREDICATE.matcher(left).find()) {
            return true;
        }
        String trimmed = left.trim();
        if (trimmed.length() < 2) {
            return false;
        }
        int limit = Math.max(0, trimmed.length() - 28);
        for (int i = trimmed.length() - 2; i >= limit; i--) {
            if (trimmed.charAt(i) != '\u1019') {
                continue;
            }
            if (i + 1 < trimmed.length() && isBurmeseCombining(trimmed.charAt(i + 1))) {
                continue;
            }
            if (i > 0) {
                char prev = trimmed.charAt(i - 1);
                String upToPrev = trimmed.substring(0, i);
                boolean validBoundaryBeforeMa = Character.isWhitespace(prev)
                    || prev < '\u1000'
                    || upToPrev.matches(".*(?:သူ|ငါ|မင်း|ဒါ|ကို|မှာ|က|နဲ့|နှင့်|တောင်|လည်း|ပြီး|လူ|စိတ်)$");
                if (!validBoundaryBeforeMa || upToPrev.endsWith("ပေ")) {
                    continue;
                }
            }
            String prefixAndMa = trimmed.substring(0, i + 1);
            if (NON_NEGATIVE_MA_STEM.matcher(prefixAndMa).find()) {
                continue;
            }
            String stem = trimmed.substring(i + 1).trim();
            if (stem.isEmpty() || stem.length() > 24 || stem.startsWith("ယ့်") || !containsBurmeseLetter(stem)) {
                continue;
            }
            if (NON_NEGATIVE_TAIL_END.matcher(stem).find()) {
                return false;
            }
            boolean cleanVerbStem = true;
            for (int j = 0; j < stem.length(); j++) {
                char c = stem.charAt(j);
                if (c < '\u1000' || c > '\u104f') {
                    cleanVerbStem = false;
                    break;
                }
            }
            if (cleanVerbStem) {
                return true;
            }
        }
        return false;
    }

    private static boolean isBurmeseCombining(char ch) {
        return (ch >= '\u102b' && ch <= '\u103e') || ch == '\u1039' || ch == '\u103a';
    }

    private static boolean containsBurmeseLetter(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= '\u1000' && c <= '\u102a') {
                return true;
            }
        }
        return false;
    }

    private static String leftClause(String before, String text, int index) {
        String adjacent = before + text.substring(Math.max(0, index - CLAUSE_WINDOW), index);
        int start = Math.max(0, adjacent.length() - CLAUSE_WINDOW);
        for (int i = adjacent.length() - 1; i >= start; i--) {
            if (boundary(adjacent.charAt(i))) {
                return adjacent.substring(i + 1);
            }
        }
        return adjacent.substring(start);
    }

    private static String rightClause(String after, String text, int index) {
        int limit = Math.min(text.length(), index + CLAUSE_WINDOW);
        String adjacent = text.substring(index, limit) + (limit == text.length() ? after : "");
        int end = Math.min(adjacent.length(), CLAUSE_WINDOW);
        for (int i = 0; i < end; i++) {
            if (boundary(adjacent.charAt(i))) {
                return adjacent.substring(0, i);
            }
        }
        return adjacent.substring(0, end);
    }

    private static boolean boundary(char c) {
        return "။၊.!?\r\n;".indexOf(c) >= 0;
    }

    private static boolean nearBurmese(String text) {
        return containsBurmeseLetter(text);
    }

    private static boolean isStructured(String text, int start, int end) {
        int left = start;
        int right = end;
        while (left > 0 && text.charAt(left - 1) < 128 && !Character.isWhitespace(text.charAt(left - 1))) {
            left--;
        }
        while (right < text.length() && text.charAt(right) < 128 && !Character.isWhitespace(text.charAt(right))) {
            right++;
        }
        String segment = text.substring(left, right);
        return segment.indexOf('@') >= 0 || segment.indexOf('/') >= 0 || segment.indexOf('_') >= 0
            || segment.matches(".*[A-Za-z0-9]\\.[A-Za-z0-9].*");
    }

    private static boolean isLowerAsciiWord(String word) {
        for (int i = 0; i < word.length(); i++) {
            if (word.charAt(i) < 'a' || word.charAt(i) > 'z') {
                return false;
            }
        }
        return true;
    }

    private static boolean isAllCaps(String word) {
        return word.equals(word.toUpperCase(Locale.ROOT));
    }

    private static boolean hasInternalUpperCase(String word) {
        for (int i = 1; i < word.length(); i++) {
            if (Character.isUpperCase(word.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isLikelyBurmeseRomanization(String lowerWord, boolean capitalized) {
        if (BURMESE_ROMANIZATION.matcher(lowerWord).matches()) {
            return true;
        }
        return capitalized
            && BURMESE_ONSET_ROMAN.matcher(lowerWord).matches()
            && !ENGLISH_SUFFIX_HINT.matcher(lowerWord).matches();
    }

    private static int charMask(String word) {
        int mask = 0;
        for (int i = 0; i < word.length(); i++) {
            char c = word.charAt(i);
            if (c >= 'a' && c <= 'z') {
                mask |= 1 << (c - 'a');
            }
        }
        return mask;
    }

    private static int sharedPrefix(String a, String b) {
        int limit = Math.min(a.length(), b.length());
        int i = 0;
        while (i < limit && a.charAt(i) == b.charAt(i)) {
            i++;
        }
        return i;
    }

    private static String matchCase(String original, String replacement) {
        if (!original.isEmpty() && Character.isUpperCase(original.charAt(0))) {
            return Character.toUpperCase(replacement.charAt(0)) + replacement.substring(1);
        }
        return replacement;
    }

    private static int editDistance(String a, String b) {
        int[][] distances = new int[a.length() + 1][b.length() + 1];
        for (int i = 0; i <= a.length(); i++) distances[i][0] = i;
        for (int j = 0; j <= b.length(); j++) distances[0][j] = j;
        for (int i = 1; i <= a.length(); i++) {
            for (int j = 1; j <= b.length(); j++) {
                int substitution = distances[i - 1][j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1);
                distances[i][j] = Math.min(substitution,
                    Math.min(distances[i - 1][j] + 1, distances[i][j - 1] + 1));
                if (i > 1 && j > 1 && a.charAt(i - 1) == b.charAt(j - 2)
                        && a.charAt(i - 2) == b.charAt(j - 1)) {
                    distances[i][j] = Math.min(distances[i][j], distances[i - 2][j - 2] + 1);
                }
            }
        }
        return distances[a.length()][b.length()];
    }

    private static final class MatchCandidate {
        final String surface;
        final double score;

        MatchCandidate(String surface, double score) {
            this.surface = surface;
            this.score = score;
        }
    }

    private interface Replacement {
        String forMatch(Matcher match);
    }

    private static String replace(String text, Pattern pattern, Replacement replacement) {
        Matcher matcher = pattern.matcher(text);
        StringBuilder output = new StringBuilder(text.length());
        int previous = 0;
        while (matcher.find()) {
            output.append(text, previous, matcher.start()).append(replacement.forMatch(matcher));
            previous = matcher.end();
        }
        return output.append(text, previous, text.length()).toString();
    }
}
