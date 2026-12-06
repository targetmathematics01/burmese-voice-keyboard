// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Nara contributors
// Modified for Burmese Voice Keyboard: bilingual Burmese + English token validation and syllable rules.
package com.yadanar.burmesekeyboard;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

final class NaraSyllables {
    private static final String ONSET = "က-အဣဤဥဦဧဩဪ၌၍၎၏ဿ";
    private static final String MEDIALS = "ျြွှ";
    private static final char ASAT = '်';
    private static final char VIRAMA = '္';
    private static final Pattern POLICED = Pattern.compile("[" + ONSET + "ါာိီုူေဲံ့း္်ျြွှ]");
    private static final Pattern INVALID_MARKS = Pattern.compile(
        "([ါာိီုူေဲံ့းျြွှ်္])\\1|[ုူ]{2,}|[ိီ]{2,}|[ာါ]{2,}|[ေဲ]{2,}|်[" + ONSET + "]");
    private static final Pattern ASAT_CONTEXT = Pattern.compile("(?:[" + ONSET + "]["
        + MEDIALS + "]*|[ာါ])[့း]?်$");
    private static final Pattern NO_NUCLEUS = Pattern.compile("^[" + ONSET + "]["
        + MEDIALS + "]*်[့း]?$");
    private static final String WORD_RESET = " \t\n\r\u00A0\u200B။၊";

    static final class Tail {
        final String text;
        final boolean wordInitial;

        Tail(String text, boolean wordInitial) {
            this.text = text;
            this.wordInitial = wordInitial;
        }
    }

    private NaraSyllables() {}

    static boolean isSupportedBilingualToken(String token) {
        if (token == null || token.length() != 1) {
            return false;
        }
        char c = token.charAt(0);
        if (c == ' ' || isAsciiAlphaNum(c) || c == '\'' || c == '-') {
            return true;
        }
        if (c < 0x1000 || c > 0x104F) {
            return false;
        }
        // Exclude non-Burmese Mon/Shan code points inside U+1000..U+104F.
        return c != 0x1022 && c != 0x1028 && c != 0x1033 && c != 0x1034 && c != 0x1035;
    }

    static boolean isAsciiLetter(char c) {
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z');
    }

    static boolean isAsciiAlphaNum(char c) {
        return isAsciiLetter(c) || (c >= '0' && c <= '9');
    }

    static boolean isBurmeseScript(char c) {
        return c >= 0x1000 && c <= 0x104F;
    }

    static List<Tail> initial() {
        return Collections.singletonList(new Tail("", true));
    }

    static List<Tail> step(List<Tail> state, String token) {
        if (!isSupportedBilingualToken(token)) {
            return Collections.emptyList();
        }
        char ch = token.charAt(0);
        if (!POLICED.matcher(token).matches()) {
            boolean resetsWord = WORD_RESET.indexOf(ch) >= 0 || isAsciiAlphaNum(ch);
            return canFinish(state)
                ? Collections.singletonList(new Tail("", resetsWord))
                : Collections.emptyList();
        }
        List<Tail> next = new ArrayList<>(state.size() + 2);
        boolean startsWord = false;
        boolean followsSyllable = false;
        for (Tail tail : state) {
            String extended = tail.text + token;
            if (!tail.text.isEmpty() && feasible(extended)) {
                next.add(new Tail(extended, tail.wordInitial));
            }
            if (tail.text.isEmpty()) {
                startsWord |= tail.wordInitial;
                followsSyllable |= !tail.wordInitial;
            } else if (finished(tail)) {
                followsSyllable = true;
            }
        }
        if ((startsWord || followsSyllable) && feasible(token)) {
            if (startsWord) {
                next.add(new Tail(token, true));
            }
            if (followsSyllable) {
                next.add(new Tail(token, false));
            }
        }
        return next;
    }

    static boolean canFinish(List<Tail> state) {
        for (Tail tail : state) {
            if (tail.text.isEmpty() || finished(tail)) {
                return true;
            }
        }
        return false;
    }

    private static boolean finished(Tail tail) {
        return !tail.text.isEmpty() && tail.text.charAt(tail.text.length() - 1) != VIRAMA
            && (!tail.wordInitial || !NO_NUCLEUS.matcher(tail.text).matches());
    }

    private static boolean isOnset(char c) {
        return (c >= 'က' && c <= 'အ')
            || c == 'ဣ' || c == 'ဤ' || c == 'ဥ' || c == 'ဦ'
            || c == 'ဧ' || c == 'ဩ' || c == 'ဪ'
            || c == '၌' || c == '၍' || c == '၎' || c == '၏' || c == 'ဿ';
    }

    private static boolean feasible(String syllable) {
        if (syllable.length() > 12 || !isOnset(syllable.charAt(0))
                || INVALID_MARKS.matcher(syllable).find()) {
            return false;
        }
        int lastMedial = -1;
        int asats = 0;
        for (int i = 0; i < syllable.length(); i++) {
            char letter = syllable.charAt(i);
            if (letter == VIRAMA) {
                lastMedial = -1;
                continue;
            }
            int medial = MEDIALS.indexOf(letter);
            if (medial >= 0) {
                if (medial <= lastMedial) {
                    return false;
                }
                lastMedial = medial;
            }
            if (letter == ASAT && (++asats > 2
                    || !ASAT_CONTEXT.matcher(syllable.substring(0, i + 1)).find())) {
                return false;
            }
        }
        return true;
    }
}
