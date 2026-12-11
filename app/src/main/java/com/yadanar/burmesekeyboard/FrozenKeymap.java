package com.yadanar.burmesekeyboard;

/**
 * Exact 5-row Frozen Keyboard Myanmar layout, shifted rows, bottom-row consonants (ရ / ဟ / ယ),
 * and long-press Pali/patsint (နှစ်လုံးဆင့် / ပါဌ်ဆင့်) + alternate character mappings.
 */
final class FrozenKeymap {
    static final class KeySpec {
        final String commit;
        final String label;
        final String hint;
        final String[] alternates;

        KeySpec(String commit, String label, String hint, String... alternates) {
            this.commit = commit;
            this.label = label;
            this.hint = hint;
            this.alternates = alternates != null ? alternates : new String[0];
        }
    }

    // Frozen Keyboard 4 main rows (Row 4 has 7 keys between 1.5x Shift and 1.5x Backspace;
    // ရ, ဟ, ယ sit beside the Spacebar on Row 5 exactly as in Frozen Keyboard).
    private static final String[][] BURMESE_ROWS = {
        {"၁", "၂", "၃", "၄", "၅", "၆", "၇", "၈", "၉", "၀"},
        {"ဆ", "တ", "န", "မ", "အ", "ပ", "က", "င", "သ", "စ"},
        {"ေ", "ျ", "ိ", "်", "ါ", "့", "ြ", "ု", "ူ", "း"},
        {"ဖ", "ထ", "ခ", "လ", "ဘ", "ည", "ာ"}
    };

    private static final String[][] BURMESE_SHIFT_ROWS = {
        {"ဍ", "ဏ္ဍ", "ဋ", "၌", "ဩ", "ဪ", "၍", "ဂ", "ဝ", "၏"},
        {"ဣ", "ဤ", "ဥ", "ဦ", "ဧ", "ဿ", "ဏ", "၎င်း", "ဈ", "ဉ"},
        {"ဗ", "ှ", "ီ", "င်္", "ွ", "ံ", "ဲ", "ဒ", "ဓ", "ါ်"},
        {"ဇ", "ဌ", "ဃ", "ဠ", "ဎ", "ဦ", "္"}
    };

    private FrozenKeymap() {}

    static KeySpec[][] burmeseRows(boolean shift) {
        String[][] src = shift ? BURMESE_SHIFT_ROWS : BURMESE_ROWS;
        KeySpec[][] out = new KeySpec[src.length][];
        for (int r = 0; r < src.length; r++) {
            out[r] = new KeySpec[src[r].length];
            for (int c = 0; c < src[r].length; c++) {
                out[r][c] = specFor(src[r][c], shift);
            }
        }
        return out;
    }

    static KeySpec bottomLeftConsonant(boolean shift) {
        return shift ? specFor("ဂ", true) : specFor("ရ", false);
    }

    static KeySpec bottomRightConsonant1(boolean shift) {
        return shift ? specFor("၊", true) : specFor("ဟ", false);
    }

    static KeySpec bottomRightConsonant2(boolean shift) {
        return shift ? specFor("။", true) : specFor("ယ", false);
    }

    /** Formats a commit string for clean visual display on a key cap or popup cell. */
    static String displayLabel(String commit) {
        if (commit == null || commit.isEmpty()) {
            return "";
        }
        if ("\u1039".equals(commit)) {
            return "◌္";
        }
        if (commit.length() == 2 && commit.charAt(0) == '\u1039') {
            return "◌" + commit;
        }
        int cp = commit.codePointAt(0);
        // Only non-spacing marks (Mn) need a dotted-circle base; spacing marks (ေ, ါ, ာ, း) stand cleanly alone.
        if (commit.length() == 1 && isNonSpacingMyanmarMark(cp)) {
            return "◌" + commit;
        }
        return commit;
    }

    static boolean isNonSpacingMyanmarMark(int cp) {
        return (cp >= 0x102D && cp <= 0x1030)
            || cp == 0x1032
            || cp == 0x1036
            || cp == 0x1037
            || cp == 0x1039
            || cp == 0x103A
            || (cp >= 0x103B && cp <= 0x103E);
    }

    static KeySpec specFor(String commit, boolean shift) {
        String[] alts = alternatesFor(commit, shift);
        String hint = alts.length > 0 ? hintLabel(alts[0]) : null;
        return new KeySpec(commit, displayLabel(commit), hint, alts);
    }

    private static String hintLabel(String alt) {
        if (alt == null || alt.isEmpty()) {
            return null;
        }
        if ("\u1039".equals(alt)) {
            return "+္";
        }
        if (alt.length() == 2 && alt.charAt(0) == '\u1039') {
            return "◌" + alt;
        }
        int cp = alt.codePointAt(0);
        if (alt.length() == 1 && isNonSpacingMyanmarMark(cp)) {
            return "◌" + alt;
        }
        return alt;
    }

    private static String[] alternatesFor(String key, boolean shift) {
        switch (key) {
            // Row 1: Myanmar digits -> Frozen Shift/Pali symbols & patsint stacks
            case "၁": return new String[]{"ဍ", "ဍ္ဍ", "1"};
            case "၂": return new String[]{"ဏ္ဍ", "ဎ", "ဍ္ဎ", "2"};
            case "၃": return new String[]{"ဋ", "ဋ္ဌ", "ဋ္ဋ", "3"};
            case "၄": return new String[]{"၎င်း", "၌", "4"};
            case "၅": return new String[]{"ဩ", "ဪ", "5"};
            case "၆": return new String[]{"၍", "6"};
            case "၇": return new String[]{"ရ", "7"};
            case "၈": return new String[]{"ဂ", "\u1039\u1002", "8"};
            case "၉": return new String[]{"ဝ", "9"};
            case "၀": return new String[]{"ဝ", "၏", "0"};

            // Row 2: Primary consonants -> long-press patsint (နှစ်လုံးဆင့် / ပါဌ်ဆင့်)
            case "ဆ": return new String[]{"\u1039\u1006"};                       // ္ဆ (ပုစ္ဆာ)
            case "တ": return new String[]{"\u1039\u1010", "\u1039\u1011", "ဋ္ဋ"}; // ္တ (မေတ္တာ, မန္တလေး)
            case "န": return new String[]{"\u1039\u1014", "ဏ", "\u1039\u100F"};  // ္န (စန္ဒာ)
            case "မ": return new String[]{"\u1039\u1019", "ဤ"};                  // ္မ (ဓမ္မ, ကမ္မ)
            case "အ": return new String[]{"ဣ", "ဤ", "ဥ", "ဦ", "ဧ"};
            case "ပ": return new String[]{"\u1039\u1015"};                       // ္ပ (သိပ္ပံ)
            case "က": return new String[]{"\u1039\u1000"};                       // ္က (တက္ကသိုလ်, စက္ကူ)
            case "င": return new String[]{"\u1004\u103A\u1039", "\u1039\u1004", "ဏ"}; // င်္ (မင်္ဂလာ)
            case "သ": return new String[]{"ဿ", "ဩ", "ဪ"};                       // ဿ (ပြဿနာ)
            case "စ": return new String[]{"\u1039\u1005", "ဈ", "\u1039\u1008"};  // ္စ (သစ္စာ, ပစ္စည်း)

            // Row 3: Vowels, medials & signs -> long-press paired shifted marks/consonants
            case "ေ": return new String[]{"ဗ", "\u1039\u1017"};
            case "ျ": return new String[]{"\u103E"};                             // ှ
            case "ိ": return new String[]{"\u102E", "\u102D\u1036"};             // ီ, ိံ
            case "်": return new String[]{"\u1039", "\u1004\u103A\u1039"};       // ္ (ပဆင့်), င်္
            case "ါ": return new String[]{"\u103D", "\u102B\u103A"};             // ွ, ါ်
            case "့": return new String[]{"\u1036"};                             // ံ
            case "ြ": return new String[]{"\u1032", "\u103D"};                   // ဲ, ွ
            case "ု": return new String[]{"ဒ", "\u1039\u1012", "\u102F\u1036"};  // ဒ, ္ဒ, ုံ
            case "ူ": return new String[]{"ဓ", "\u1039\u1013"};                  // ဓ, ္ဓ (ဗုဒ္ဓ)
            case "း": return new String[]{"\u102B\u103A", "၊", "။"};            // ါ်, ၊, ။

            // Row 4: Lower consonants -> long-press patsint
            case "ဖ": return new String[]{"\u1039\u1016", "ဇ", "\u1039\u1007"};  // ္ဖ
            case "ထ": return new String[]{"\u1039\u1011", "ဌ", "\u1039\u100C"};  // ္ထ (ဝတ္ထု), ္ဌ (ဥက္ကဋ္ဌ)
            case "ခ": return new String[]{"\u1039\u1001", "ဃ", "\u1039\u1003"};  // ္ခ (ဒုက္ခ), ္ဃ
            case "လ": return new String[]{"\u1039\u101C", "ဠ", "\u1039\u1020"};  // ္လ (ပလ္လင်)
            case "ဘ": return new String[]{"\u1039\u1018", "ဗ", "\u1039\u1017"};  // ္ဘ (ကမ္ဘာ)
            case "ည": return new String[]{"ဉ", "\u1039\u100A", "\u1039\u1009"};  // ဉ, ္ည
            case "ာ": return new String[]{"\u102B", "\u102B\u103A"};             // ါ, ါ်

            // Row 5 (Bottom row flanking Spacebar): ရ, ဟ, ယ
            case "ရ": return new String[]{"ဂ", "\u1039\u1002", "၍", "၎င်း"};
            case "ဟ": return new String[]{"၊", "ဧ"};
            case "ယ": return new String[]{"။", "ဝ", "\u1039\u101A"};

            // Shifted consonants -> long-press patsint
            case "ဍ": return new String[]{"\u1039\u100D", "ဍ္ဍ", "ဍ္ဎ"};
            case "ဋ": return new String[]{"\u1039\u100B", "ဋ္ဌ", "ဋ္ဋ"};
            case "ဂ": return new String[]{"\u1039\u1002"};
            case "ဏ": return new String[]{"\u1039\u100F", "ဏ္ဍ"};
            case "ဈ": return new String[]{"\u1039\u1008"};
            case "ဉ": return new String[]{"\u1039\u1009", "ဦ"};
            case "ဗ": return new String[]{"\u1039\u1017"};
            case "ဒ": return new String[]{"\u1039\u1012", "\u1039\u1013"};
            case "ဓ": return new String[]{"\u1039\u1013"};
            case "ဇ": return new String[]{"\u1039\u1007"};
            case "ဌ": return new String[]{"\u1039\u100C", "ဋ္ဌ"};
            case "ဃ": return new String[]{"\u1039\u1003"};
            case "ဠ": return new String[]{"\u1039\u1020"};
            case "ဎ": return new String[]{"\u1039\u100E", "ဍ္ဎ"};
            case "င်္": return new String[]{"\u1039"};
            case "\u1039": return new String[]{"\u1004\u103A\u1039"};
            case "၊": return new String[]{"။", ","};
            case "။": return new String[]{"၊", "."};
            default:
                return new String[0];
        }
    }
}
