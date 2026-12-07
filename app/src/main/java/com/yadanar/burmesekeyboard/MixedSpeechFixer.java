package com.yadanar.burmesekeyboard;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Repairs systematic Google my-MM code-switching mishears in mixed Burmese + English dictation,
 * e.g. the Burmese word "ပွဲ" (event / ceremony) being emitted as the English word "boy"
 * right after an English event noun ("graduation ပွဲ" -> "gradition boy").
 */
final class MixedSpeechFixer {
    private static final String EVENT_WORDS =
        "graduation|graduations|gradition|graduration|gratuation|graduate|grad|convocation"
        + "|wedding|birthday|award|awards|prize|prizegiving|sport|sports|music|concert|fashion"
        + "|opening|closing|ceremony|farewell|welcome|party|festival|exhibition|football"
        + "|match|final|finals|show|launch|anniversary|reunion|seminar|competition|contest"
        + "|school|parents|talent|cultural|charity|donation|orientation|freshers|fresher"
        + "|christmas|thadingyut|thingyan|tazaungdaing|annual|speech|debate|quiz|marathon";

    private static final String PWE_MISHEARS = "boy|boys|bwe|pwe|pway|bway|poi|poy|bwi|pwi";

    // "<English event noun> boy" -> "<English event noun> ပွဲ"
    private static final Pattern EVENT_PWE = Pattern.compile(
        "(?i)(?<![A-Za-z])(" + EVENT_WORDS + ")\\s*(?:" + PWE_MISHEARS + ")(?![A-Za-z])");

    // "boy" / "pwe" immediately followed by strongly event-specific Burmese words
    // (ကျင်းပ = hold an event, သဘင် = festival, တော် = royal/grand, ကြည့် = watch).
    private static final Pattern PWE_BEFORE_EVENT_VERB = Pattern.compile(
        "(?i)(?<![A-Za-z])(?:" + PWE_MISHEARS + ")(?![A-Za-z])\\s*(?=ကျင်းပ|သဘင်|တော်|ကြည့်|ဈေး)");

    private static final Pattern GRADUATION_TYPOS = Pattern.compile(
        "(?i)(?<![A-Za-z])(?:gradition|graduration|gratuation|graduaton)(?![A-Za-z])");

    private MixedSpeechFixer() {}

    static String fix(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String out = GRADUATION_TYPOS.matcher(text).replaceAll("graduation");
        Matcher m = EVENT_PWE.matcher(out);
        out = m.replaceAll("$1 ပွဲ");
        out = PWE_BEFORE_EVENT_VERB.matcher(out).replaceAll("ပွဲ");
        return out;
    }
}
