package com.yadanar.burmesekeyboard;

import java.text.Normalizer;
import java.util.Arrays;

final class DictationContext {
    static final int WINDOW = 24;
    static final DictationContext EMPTY = new DictationContext("", "");
    private static final int HISTORY = 5;
    private static final String STOP = "\n\r။.!?";

    final int[] before;
    final int[] after;

    DictationContext(CharSequence before, CharSequence after) {
        this.before = tokens(before, true);
        this.after = tokens(after, false);
    }

    boolean isEmpty() {
        return before.length == 0 && after.length == 0;
    }

    DictationContext afterSpeech(String text, boolean lastChunk) {
        return new DictationContext(tokens(text + " ", true), lastChunk ? after : new int[0]);
    }

    DictationContext firstChunk(boolean lastChunk) {
        return lastChunk ? this : new DictationContext(before, new int[0]);
    }

    private DictationContext(int[] before, int[] after) {
        this.before = before;
        this.after = after;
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
