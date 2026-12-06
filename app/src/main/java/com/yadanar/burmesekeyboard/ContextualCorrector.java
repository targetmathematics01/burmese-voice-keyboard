package com.yadanar.burmesekeyboard;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Checks the new transcript against nearby text before the speech segment is committed. */
final class ContextualCorrector {
    private static final int CLAUSE_WINDOW = 72;
    private static final int MAX_EDIT_LENGTH = 24;

    private static final Pattern STATUS_ALIAS = Pattern.compile(
        "(?i)(?<![A-Za-z0-9_@./-])T[ \\t]+(chites|status)(?![A-Za-z0-9_@/-])");
    private static final Pattern ISOLATED_STATES = Pattern.compile("^([Ss]tates)(?=[ \\t.!?။]*$)");
    private static final Pattern VOICE_KEYBOARD_VARIANT = Pattern.compile(
        "(?<![A-Za-z0-9_@./-])(?:ဘ[ \\t]*oys|b[ \\t]+oys|voys|vois|voise|voyce)"
        + "[ \\t]+(?i:keyboard|key[ \\t]+bo(?:ard|od|d)?)(?![A-Za-z0-9_@/-])");
    private static final Pattern ENGLISH_WORD = Pattern.compile(
        "(?<![A-Za-z0-9_])[A-Za-z]+(?:['-][A-Za-z]+)*(?![A-Za-z0-9_])");
    private static final Pattern KEYBOARD_ALIAS = Pattern.compile("keyboo?d|keybo");
    private static final Pattern SPLIT_KEYBOARD = Pattern.compile(
        "(?i)(?<![A-Za-z0-9_@./-])key[ \\t]+bo(?:ard|od|d)?(?![A-Za-z0-9_@/-])");
    private static final Pattern VOICE_PREFIX = Pattern.compile("(?i)\\bvoice[ \\t]*$");
    private static final Pattern ONE_THING = Pattern.compile("တခု");
    private static final Pattern PARTICLE = Pattern.compile("လည်း|ပဲ|ဘဲ|လဲ");

    private static final Pattern NEGATIVE_PREDICATE = Pattern.compile(
        "မ\\s*(?:ဟုတ်|လုပ်|ပြော|သွား|လာ|စား|သောက်|သုံး|ရှိ|သိ|မြင်|ကြည့်|ကြည့်"
        + "|တွေ့|ယူ|ပေး|ရ|ရေး|ရိုက်|ဖတ်|ကြား|နားလည်|နားထောင်|ထည့်|ထုတ်|ပြ|စောင့်|စောင့်"
        + "|ချင်|ဖြစ်|နိုင်|တတ်|ကောင်း|ကြိုက်|လွဲ|အိပ်|နား|ထိုင်|ရပ်|သင်|မေး|ဖြေ|ဖွင့်|ပိတ်"
        + "|ဝယ်|ရောင်း|ပြင်|စစ်|ဆက်|ခေါ်|ပြန်|ထား|တင်|ပို့|မီ)(?:\\s*(?:တော့|နိုင်|ချင်|ရ|ဘူး|ပေး|သေး)){0,3}\\s*$");
    private static final Pattern FOCUS_PHRASE = Pattern.compile(
        "(?:ဒီလို|အဲလို|အဲ့လို|အဲဒီလို|အဲ့ဒီလို|ဒါ|အဲဒါ|အဲ့ဒါ|ဒီအတိုင်း|အဲဒီအတိုင်း|သူမ|သူ|ငါ|မင်း"
        + "|ကျွန်တော်|ကျွန်မ|ကျနော်|ကျမ|တစ်ခု|တစ်ယောက်|တစ်မျိုး|တစ်ခါ|ဒီမှာ|အဲဒီမှာ|ဒီနေ့|အခု)\\s*$");
    private static final Pattern DUCK_NOUN_TAIL = Pattern.compile("^(?:ဥ|သား|ကလေး|ကောင်|ခြံ|မွေး|ရိုင်း|ငန်း)");
    private static final Pattern QUESTION = Pattern.compile(
        "(?:ဘာ(?!သာ|မှ|ပဲ)|ဘယ်(?!ဘက်ကမှ|သူမှ|သူမဆို|တော့မှ)|ဘယ်နှစ်|ဘယ်လို)"
        + "[^။၊.!?\\n\\r]{0,42}$");
    private static final Pattern ADDITIVE_SUBJECT = Pattern.compile(
        "(?:ကျွန်တော်|ကျွန်မ|ကျနော်|ကျမ|သူမ|သူတို့|သူ|ငါတို့|ငါ|မင်းတို့|မင်း|ဒီဟာ|ဒါ|အဲဒါ|အဲ့ဒါ|ဆရာ|ဆရာမ)\\s*$");
    private static final Pattern ADDITIVE_PREDICATE = Pattern.compile(
        "^(?:မ)?(?:လာ|သွား|လုပ်|ပြော|သိ|ရှိ|မြင်|တွေ့|ကြိုက်|စား|ဖတ်|ရေး|ထည့်|ယူ|ပေး|ဖြစ်|ပါ|နားလည်|ကောင်း|လို|ဆိုင်)");
    private static final Pattern QUESTION_TAIL = Pattern.compile("^(?:ဆို|လို့|တဲ့|နော်|မသိ|[။၊.!?])");
    private static final Pattern OTHER_SUBJECT = Pattern.compile(
        "[^\\s]\\s+(?:ကျွန်တော်|ကျွန်မ|ကျနော်|ကျမ|သူမ|သူတို့|သူ|ငါတို့|ငါ|မင်းတို့|မင်း)\\s*$");

    private final EnglishLexicon lexicon;

    ContextualCorrector(EnglishLexicon lexicon) {
        this.lexicon = lexicon;
    }

    String correct(String utterance, DictationContext context) {
        if (utterance.isEmpty()) {
            return utterance;
        }
        String before = context.rawBefore;
        String after = context.rawAfter;
        String status = statusPhrase(utterance, before, after);
        if (context.burmeseKeyboard && !adjacentEnglish(leftClause(before, "", 0), rightClause(after, "", 0))) {
            // In Burmese dictation an isolated "states" is a known acoustic variant of the app term.
            status = ISOLATED_STATES.matcher(status).replaceFirst("status");
        }
        String current = status;
        String restored = replace(current, VOICE_KEYBOARD_VARIANT,
            m -> isStructured(current, m.start(), m.end()) ? m.group() : "voice keyboard");
        String joined = replace(restored, SPLIT_KEYBOARD, m ->
            !isStructured(restored, m.start(), m.end())
                && VOICE_PREFIX.matcher(leftClause(before, restored, m.start())).find()
                ? matchCase(m.group(), "keyboard") : m.group());
        String english = correctEnglish(joined, before, after);
        String numerals = ONE_THING.matcher(english).replaceAll("တစ်ခု");
        return correctParticles(numerals, before, after);
    }

    private static String statusPhrase(String text, String before, String after) {
        return replace(text, STATUS_ALIAS, m -> {
            if (isStructured(text, m.start(), m.end())) {
                return m.group();
            }
            boolean burmese = nearBurmese(leftClause(before, text, m.start()))
                || nearBurmese(rightClause(after, text, m.end()));
            return m.group(1).equalsIgnoreCase("chites") || burmese ? "status" : m.group();
        });
    }

    private String correctEnglish(String text, String before, String after) {
        return replace(text, ENGLISH_WORD, match -> {
            String original = match.group();
            String word = original.toLowerCase(Locale.ROOT);
            if (isStructured(text, match.start(), match.end()) || original.equals(word.toUpperCase(Locale.ROOT))
                    || lexicon.contains(word)) {
                return original;
            }
            if (KEYBOARD_ALIAS.matcher(word).matches()) {
                return matchCase(original, "keyboard");
            }
            if (word.length() < 5 || word.length() > MAX_EDIT_LENGTH || !isLowerAsciiWord(word)
                    || !original.equals(word)) {
                return original;
            }
            String left = leftClause(before, text, match.start());
            String right = rightClause(after, text, match.end());
            return correctUnknown(word, adjacentEnglish(left, right));
        });
    }

    private String correctUnknown(String word, boolean inEnglishPhrase) {
        EnglishLexicon.Entry best = null;
        double bestScore = Double.NEGATIVE_INFINITY;
        double alternative = Double.NEGATIVE_INFINITY;
        Set<EnglishLexicon.Entry> candidates = new LinkedHashSet<>(
            Arrays.asList(lexicon.homophones(EnglishLexicon.phoneticCode(word))));
        if (inEnglishPhrase) {
            // A common letter transposition can have a different phonetic key (recieve / receive).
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
        }
        for (EnglishLexicon.Entry entry : candidates) {
            if (entry.lower.charAt(0) != word.charAt(0)
                    || Math.abs(entry.lower.length() - word.length()) > 2) {
                continue;
            }
            int distance = editDistance(word, entry.lower);
            if (distance > (inEnglishPhrase && word.length() >= 6 ? 2 : 1)) {
                continue;
            }
            double score = .75 * entry.logScore - 2.0 * distance;
            if (score > bestScore) {
                alternative = bestScore;
                bestScore = score;
                best = entry;
            } else {
                alternative = Math.max(alternative, score);
            }
        }
        return best != null && bestScore - alternative >= .65 ? best.surface : word;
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

    private static String correctParticles(String text, String before, String after) {
        return replace(text, PARTICLE, m -> {
            String left = leftClause(before, text, m.start());
            String right = rightClause(after, text, m.end());
            String following = right.trim();
            switch (m.group()) {
                case "ပဲ":
                    return NEGATIVE_PREDICATE.matcher(left).find() ? "ဘဲ" : m.group();
                case "ဘဲ":
                    boolean directNoun = !right.isEmpty() && !Character.isWhitespace(right.charAt(0))
                        && DUCK_NOUN_TAIL.matcher(right).find();
                    boolean endsPhrase = following.isEmpty() || Character.isWhitespace(right.charAt(0));
                    boolean strongFocus = left.matches(".*(?:ဒီလို|အဲလို|အဲ့လို|အဲဒီလို|အဲ့ဒီလို|ဒီအတိုင်း)\\s*$");
                    return !directNoun && !NEGATIVE_PREDICATE.matcher(left).find()
                        && FOCUS_PHRASE.matcher(left).find() && (endsPhrase || strongFocus) ? "ပဲ" : m.group();
                case "လည်း":
                    return QUESTION.matcher(left).find() && !OTHER_SUBJECT.matcher(left).find()
                        && (following.isEmpty() || QUESTION_TAIL.matcher(following).find()) ? "လဲ" : m.group();
                case "လဲ":
                    boolean fusedFall = !right.isEmpty() && !Character.isWhitespace(right.charAt(0))
                        && following.matches("^(?:ကျ|လှယ်|ပြောင်း|ချ|သွား).*");
                    return !fusedFall && !QUESTION.matcher(left).find() && ADDITIVE_SUBJECT.matcher(left).find()
                        && ADDITIVE_PREDICATE.matcher(following).find() ? "လည်း" : m.group();
                default:
                    return m.group();
            }
        });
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
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= '\u1000' && c <= '\u102a') {
                return true;
            }
        }
        return false;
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

    private static String matchCase(String original, String replacement) {
        if (Character.isUpperCase(original.charAt(0))) {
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
