package com.yadanar.burmesekeyboard;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure JVM-testable rules for {@link BurmeseSpellCheckerService}.
 * Prevents Android's system spell checker from marking Myanmar words (or mixed Myanmar/English
 * tokens) with red underlines and SuggestionSpan auto-select popups when cursoring.
 */
final class BurmeseSpellCheckerRules {
    static final class Slice {
        final int offset;
        final int length;

        Slice(int offset, int length) {
            this.offset = offset;
            this.length = length;
        }
    }

    private BurmeseSpellCheckerRules() {}

    static boolean containsBurmeseScript(CharSequence text) {
        if (text == null) {
            return false;
        }
        int len = text.length();
        for (int i = 0; i < len; i++) {
            if (isAnyMyanmarCodeUnit(text.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    static boolean isAnyMyanmarCodeUnit(char c) {
        // Myanmar (U+1000..U+109F), Myanmar Extended-A (U+AA60..U+AA7F), Extended-B (U+A9E0..U+A9FF)
        return (c >= 0x1000 && c <= 0x109F)
            || (c >= 0xAA60 && c <= 0xAA7F)
            || (c >= 0xA9E0 && c <= 0xA9FF);
    }

    /**
     * Splits input text into non-whitespace slices so sentence-level spell-check requests
     * mark every Burmese and mixed token cleanly as valid without underlining or selecting.
     */
    static List<Slice> splitTokenSlices(CharSequence text) {
        List<Slice> slices = new ArrayList<>();
        if (text == null) {
            return slices;
        }
        int len = text.length();
        int start = -1;
        for (int i = 0; i < len; i++) {
            boolean space = Character.isWhitespace(text.charAt(i));
            if (!space && start < 0) {
                start = i;
            } else if (space && start >= 0) {
                slices.add(new Slice(start, i - start));
                start = -1;
            }
        }
        if (start >= 0) {
            slices.add(new Slice(start, len - start));
        }
        return slices;
    }
}
