package com.yadanar.burmesekeyboard;

import java.text.Normalizer;
import java.util.Arrays;

final class DictationContext {
    static final int WINDOW = 24;
    static final int CONTEXT_BEFORE_CHARS = 320;
    static final int CONTEXT_AFTER_CHARS = 120;
    static final DictationContext EMPTY = new DictationContext("", "");
    private static final int HISTORY = 5;
    private static final String STOP = "\n\r။.!?";

    final int[] before;
    final int[] after;
    final String rawBefore;
    final String rawAfter;
    final boolean burmeseKeyboard;

    DictationContext(CharSequence before, CharSequence after) {
        this.rawBefore = trimSpan(before, CONTEXT_BEFORE_CHARS, true);
        this.rawAfter = trimSpan(after, CONTEXT_AFTER_CHARS, false);
        this.before = tokens(this.rawBefore, true);
        this.after = tokens(this.rawAfter, false);
        this.burmeseKeyboard = false;
    }

    boolean isEmpty() {
        return before.length == 0 && after.length == 0
            && rawBefore.isEmpty() && rawAfter.isEmpty();
    }

    DictationContext afterSpeech(String text, boolean lastChunk) {
        String combined = rawBefore.isEmpty() ? text : (rawBefore + " " + text);
        String trimmedBefore = trimSpan(combined, CONTEXT_BEFORE_CHARS, true);
        return new DictationContext(
            tokens(text + " ", true),
            lastChunk ? after : new int[0],
            trimmedBefore,
            lastChunk ? rawAfter : "",
            burmeseKeyboard);
    }

    DictationContext firstChunk(boolean lastChunk) {
        return lastChunk ? this : new DictationContext(before, new int[0], rawBefore, "", burmeseKeyboard);
    }

    DictationContext withBurmeseKeyboard(boolean selected) {
        return selected == burmeseKeyboard ? this
            : new DictationContext(before, after, rawBefore, rawAfter, selected);
    }

    private DictationContext(int[] before, int[] after, String rawBefore, String rawAfter,
                             boolean burmeseKeyboard) {
        this.before = before;
        this.after = after;
        this.rawBefore = rawBefore;
        this.rawAfter = rawAfter;
        this.burmeseKeyboard = burmeseKeyboard;
    }

    private static String trimSpan(CharSequence seq, int maxChars, boolean tail) {
        if (seq == null || seq.length() == 0) {
            return "";
        }
        int len = seq.length();
        CharSequence sub = len <= maxChars ? seq
            : (tail ? seq.subSequence(len - maxChars, len) : seq.subSequence(0, maxChars));
        return Normalizer.normalize(sub, Normalizer.Form.NFC);
    }

    static boolean hasBoundary(String text) {
        return text.chars().anyMatch(letter -> STOP.indexOf(letter) >= 0);
    }

    static int[] tokens(CharSequence text, boolean tail) {
        if (text == null || text.length() == 0) {
            return new int[0];
        }
        int start = tail ? Math.max(0, text.length() - WINDOW) : 0;
        int end = tail ? text.length() : Math.min(WINDOW, text.length());
        String nfc = Normalizer.normalize(text.subSequence(start, end), Normalizer.Form.NFC);
        if (tail) {
            for (int i = nfc.length() - 1; i >= 0; i--) {
                if (STOP.indexOf(nfc.charAt(i)) >= 0) {
                    nfc = nfc.substring(i + 1);
                    break;
                }
            }
        } else {
            for (int i = 0; i < nfc.length(); i++) {
                if (STOP.indexOf(nfc.charAt(i)) >= 0) {
                    nfc = nfc.substring(0, i);
                    break;
                }
            }
        }
        int[] points = nfc.codePoints().filter(point -> point < 0xD800 || point > 0xDFFF).toArray();
        if (points.length == 0 || nfc.trim().isEmpty()) {
            return new int[0];
        }
        int first = tail ? Math.max(0, points.length - HISTORY) : 0;
        return Arrays.copyOfRange(points, first, Math.min(points.length, first + HISTORY));
    }
}
