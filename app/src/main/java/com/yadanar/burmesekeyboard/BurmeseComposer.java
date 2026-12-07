package com.yadanar.burmesekeyboard;

/**
 * Stateless Myanmar Unicode & ZawCode composition engine.
 * Converts each key tap against the trailing cursor context into exact
 * (deleteChars, commitText) edits so output is always canonical Myanmar Unicode
 * with zero state drift across cursor moves, suggestions, or voice input.
 */
final class BurmeseComposer {
    enum Mode { UNICODE, ZAWCODE }

    static final class Edit {
        final int deleteChars;
        final String commitText;

        Edit(int deleteChars, String commitText) {
            this.deleteChars = deleteChars;
            this.commitText = commitText;
        }
    }

    private static final String ZWNJ = "\u200C";
    private static final String UNBOUND_E = ZWNJ + "\u1031";
    private static final String UNBOUND_RA = ZWNJ + "\u103C";
    private static final String UNBOUND_RA_E = ZWNJ + "\u103C\u1031";
    private static final String KINZI = "\u1004\u103A\u1039";

    private BurmeseComposer() {}

    /**
     * Computes how many UTF-16 code units a single Backspace tap should remove before cursor,
     * ensuring hidden ZWNJ guards (inserted before standalone ေ / ြ) never orphan.
     */
    static int backspaceUnitCount(String beforeCursor) {
        if (beforeCursor == null || beforeCursor.isEmpty()) {
            return 1;
        }
        if (beforeCursor.endsWith(UNBOUND_RA_E)) {
            return UNBOUND_RA_E.length();
        }
        if (beforeCursor.endsWith(UNBOUND_E) || beforeCursor.endsWith(UNBOUND_RA)) {
            return 2;
        }
        int len = beforeCursor.length();
        if (len >= 2 && Character.isSurrogatePair(beforeCursor.charAt(len - 2), beforeCursor.charAt(len - 1))) {
            return 2;
        }
        return 1;
    }

    static Edit applyTap(Mode mode, String beforeCursor, String key) {
        if (key == null || key.isEmpty()) {
            return new Edit(0, "");
        }
        String before = beforeCursor != null ? beforeCursor : "";
        String segment = extractEditableTail(before);
        String updated = compose(mode != null ? mode : Mode.UNICODE, segment, key);
        int prefixLen = commonPrefixLength(segment, updated);
        int deleteChars = segment.length() - prefixLen;
        String commitText = updated.substring(prefixLen);
        return new Edit(deleteChars, commitText);
    }

    private static String extractEditableTail(String before) {
        int end = before.length();
        int minStart = Math.max(0, end - 16);
        int start = end;
        while (start > minStart) {
            char c = before.charAt(start - 1);
            boolean myanmarOrGuard = (c >= '\u1000' && c <= '\u109F' && c != '\u104A' && c != '\u104B')
                || c == '\u200C';
            if (!myanmarOrGuard) {
                break;
            }
            start--;
        }
        return before.substring(start, end);
    }

    private static String compose(Mode mode, String segment, String key) {
        boolean zawcode = mode == Mode.ZAWCODE;
        StringBuilder sb = new StringBuilder(segment);

        // Pre-base ေ:
        // - In ZAWCODE, always holds visually with ZWNJ until the following consonant binds it.
        // - In UNICODE, attaches immediately if preceded by an active consonant/medial cluster;
        //   otherwise holds with ZWNJ for anyone who types ေ first.
        if ("\u1031".equals(key)) {
            if (zawcode && sb.toString().endsWith(UNBOUND_E)) {
                sb.setLength(sb.length() - UNBOUND_E.length());
                return appendZawcodeConsonant(sb, '\u1017');
            }
            if (zawcode && sb.toString().endsWith(UNBOUND_RA)) {
                sb.append('\u1031');
                return sb.toString();
            }
            if (!zawcode && hasTrailingConsonantOrMedial(sb)) {
                sb.append('\u1031');
                return sb.toString();
            }
            sb.append(UNBOUND_E);
            return sb.toString();
        }

        // Visual pre-base ြ in ZawCode (always waits for following consonant; ြ+ြ -> ဲ).
        if (zawcode && "\u103C".equals(key)) {
            if (sb.toString().endsWith(UNBOUND_RA)) {
                sb.setLength(sb.length() - UNBOUND_RA.length());
                return appendScalar(sb, '\u1032', true);
            }
            if (sb.toString().endsWith(UNBOUND_E)) {
                sb.setLength(sb.length() - UNBOUND_E.length());
                sb.append(UNBOUND_RA_E);
                return sb.toString();
            }
            sb.append(UNBOUND_RA);
            return sb.toString();
        }

        // Direct multi-codepoint keys (such as ုံ, ော, င်္, ဏ္ဍ, ၎င်း).
        if (key.length() > 1) {
            if (KINZI.equals(key)) {
                return zawcode ? applyKinzi(sb) : sb.append(key).toString();
            }
            if (sb.toString().endsWith(UNBOUND_E) && isBaseConsonant(key.charAt(0))) {
                sb.setLength(sb.length() - UNBOUND_E.length());
                sb.append(key).append('\u1031');
                return sb.toString();
            }
            if (zawcode && (sb.toString().endsWith(UNBOUND_RA_E) || sb.toString().endsWith(UNBOUND_RA))
                    && isBaseConsonant(key.charAt(0))) {
                boolean hadE = sb.toString().endsWith(UNBOUND_RA_E);
                sb.setLength(sb.length() - (hadE ? UNBOUND_RA_E.length() : UNBOUND_RA.length()));
                sb.append(key).append('\u103C');
                if (hadE) sb.append('\u1031');
                return sb.toString();
            }
            sb.append(key);
            return sb.toString();
        }

        char ch = key.charAt(0);
        if (zawcode && convertZawcodeDigitLetter(ch) != ch
                && (sb.toString().endsWith(UNBOUND_E)
                    || sb.toString().endsWith(UNBOUND_RA)
                    || sb.toString().endsWith(UNBOUND_RA_E))) {
            return appendZawcodeConsonant(sb, convertZawcodeDigitLetter(ch));
        }
        if (zawcode && isBaseConsonant(ch)) {
            return appendZawcodeConsonant(sb, ch);
        }
        return appendScalar(sb, ch, zawcode);
    }

    private static String appendZawcodeConsonant(StringBuilder sb, char cons) {
        String cur = sb.toString();
        if (cur.endsWith(UNBOUND_RA_E)) {
            sb.setLength(sb.length() - UNBOUND_RA_E.length());
            char mapped = mapUnboundU(cons);
            if (mapped == '\u101E') {
                sb.append('\u1029').append('\u1031'); // ြ + ေ + သ -> ဩေ
            } else {
                sb.append(mapped).append('\u103C').append('\u1031');
            }
            return sb.toString();
        }
        if (cur.endsWith(UNBOUND_RA)) {
            sb.setLength(sb.length() - UNBOUND_RA.length());
            if (cons == '\u101E') {
                sb.append('\u1029'); // ြ + သ -> ဩ
            } else {
                sb.append(mapUnboundU(cons)).append('\u103C');
            }
            return sb.toString();
        }
        return appendScalar(sb, cons, true);
    }

    private static char mapUnboundU(char cons) {
        return cons == '\u1025' ? '\u1009' : cons;
    }

    private static String appendScalar(StringBuilder sb, char ch, boolean zawcode) {
        String cur = sb.toString();
        int len = cur.length();

        // Bind trailing ZWNJ + ေ on base consonant.
        if (isBaseConsonant(ch)) {
            if (cur.endsWith(UNBOUND_E)) {
                sb.setLength(len - UNBOUND_E.length());
                sb.append(mapUnboundU(ch)).append('\u1031');
                return sb.toString();
            }
            // Pending stack (ZWNJ + ေ + base + ္) + C2 -> base + ္ + C2 + ေ
            if (len >= 4 && cur.charAt(len - 1) == '\u1039' && isBaseConsonant(cur.charAt(len - 2))
                    && cur.charAt(len - 3) == '\u1031' && cur.charAt(len - 4) == '\u200C') {
                char upper = cur.charAt(len - 2);
                sb.setLength(len - 4);
                sb.append(upper).append('\u1039').append(ch).append('\u1031');
                return sb.toString();
            }
            if (zawcode && ch == '\u1012' && len > 0 && cur.charAt(len - 1) == '\u1012') {
                // Double-tap ဒ + ဒ -> ဓ in ZawCode.kms
                sb.setCharAt(len - 1, '\u1013');
                return sb.toString();
            }
            sb.append(ch);
            return sb.toString();
        }

        // Virama (္) on C + ေ -> ZWNJ + ေ + C + ္ so stacked consonant inherits ေ.
        if (ch == '\u1039' && len >= 2 && cur.charAt(len - 1) == '\u1031'
                && isBaseConsonant(cur.charAt(len - 2))) {
            char base = cur.charAt(len - 2);
            sb.setLength(len - 2);
            sb.append(UNBOUND_E).append(base).append('\u1039');
            return sb.toString();
        }

        // Convert ZawCode numeric/letter twins (၀/၇/၈ -> ဝ/ရ/ဂ) when followed by Burmese signs/asat,
        // or [၀/၇/၈] + Consonant + ် (e.g. ၀ယ် -> ဝယ်, ၇င် -> ရင်, ၇က် -> ရက်).
        if (zawcode && len > 0 && isBurmeseSign(ch)) {
            char prev = cur.charAt(len - 1);
            char converted = convertZawcodeDigitLetter(prev);
            if (converted != prev) {
                sb.setCharAt(len - 1, converted);
                cur = sb.toString();
            } else if (ch == '\u103A' && len >= 2 && isBaseConsonant(prev)) {
                char convertedPrev2 = convertZawcodeDigitLetter(cur.charAt(len - 2));
                if (convertedPrev2 != cur.charAt(len - 2)) {
                    sb.setCharAt(len - 2, convertedPrev2);
                    cur = sb.toString();
                }
            }
        }
        // Special ၄ + င + ် + း -> ၎င်း
        if (zawcode && ch == '\u1038' && cur.endsWith("\u1044\u1004\u103A")) {
            sb.setLength(len - 3);
            sb.append("\u104E\u1004\u103A\u1038");
            return sb.toString();
        }
        // Special ဥ transformations (ဥ+ိ/ီ -> ဦ, ဥ+်/ာ/္ -> ဉ...)
        if (len > 0 && cur.charAt(len - 1) == '\u1025') {
            if (ch == '\u102D' || ch == '\u102E') {
                sb.setCharAt(len - 1, '\u1026');
                return sb.toString();
            }
            if ("\u103B\u103C\u103D\u103E\u1032\u102B\u102C\u1039\u103A".indexOf(ch) >= 0) {
                sb.setCharAt(len - 1, '\u1009');
                cur = sb.toString();
            }
        }

        // ZawCode double-tap shortcuts (without requiring Shift).
        if (zawcode && len > 0) {
            char prev = cur.charAt(len - 1);
            if (ch == '\u102D' && prev == '\u102D') {
                // ိ + ိ -> ီ (reorders cleanly if needed via recursive append)
                sb.setLength(len - 1);
                return appendScalar(sb, '\u102E', true);
            }
            if (ch == '\u103B' && prev == '\u103B') {
                sb.setLength(len - 1);
                return appendScalar(sb, '\u103E', true);
            }
            if (ch == '\u102B' && prev == '\u102B') {
                sb.setLength(len - 1);
                return appendScalar(sb, '\u103D', true);
            }
            if (ch == '\u1037' && prev == '\u1037') {
                sb.setLength(len - 1);
                return appendScalar(sb, '\u1036', true);
            }
            if (ch == '\u103A' && prev == '\u103A') {
                sb.setLength(len - 1);
                return applyKinzi(sb);
            }
            if (ch == '\u1038' && prev == '\u1038') {
                sb.setCharAt(len - 1, '\u102B');
                sb.append('\u103A');
                return sb.toString();
            }
        }

        // Apply canonical Unicode ordering within the active Myanmar cluster.
        int anchor = findClusterAnchor(cur);
        if (anchor < 0) {
            sb.append(ch);
            return sb.toString();
        }

        // ော/ါ + ် -> sealed word end or asat; allow medials to move before existing marks.
        boolean isMedial = ch >= '\u103B' && ch <= '\u103E';
        String cluster = cur.substring(anchor);
        boolean closed = cluster.contains("\u102B") || cluster.contains("\u102C")
            || cluster.contains("\u103A\u1037") || cluster.contains("\u1037\u103A");
        if (closed && !isMedial) {
            // Keep canonical ် + ့ -> ့ + ် ordering at closed syllable end.
            if (ch == '\u1037' && sb.charAt(sb.length() - 1) == '\u103A') {
                sb.insert(sb.length() - 1, ch);
            } else {
                sb.append(ch);
            }
            return normalizeEndingCombinations(sb);
        }

        // In UNICODE (mboard) mode, replace mutually exclusive active marks in the current run.
        if (!zawcode) {
            String conflicts = replacedMarksForUnicode(ch);
            if (conflicts != null) {
                int i = sb.length();
                while (i > anchor) {
                    char prev = sb.charAt(i - 1);
                    if (!isEditableMark(prev)) {
                        break;
                    }
                    if (conflicts.indexOf(prev) >= 0) {
                        sb.deleteCharAt(i - 1);
                    }
                    i--;
                }
            }
        }

        int insertAt = sb.length();
        while (insertAt > anchor) {
            char prev = sb.charAt(insertAt - 1);
            if (!movesBefore(ch, prev)) {
                break;
            }
            insertAt--;
        }
        sb.insert(insertAt, ch);
        return normalizeEndingCombinations(sb);
    }

    private static String normalizeEndingCombinations(StringBuilder sb) {
        String s = sb.toString();
        if (s.endsWith("\u1005\u103B")) {
            return s.substring(0, s.length() - 2) + "\u1008"; // စ + ျ -> ဈ
        }
        if (s.endsWith("\u1005\u103B\u1031")) {
            return s.substring(0, s.length() - 3) + "\u1008\u1031";
        }
        if (s.endsWith("\u101E\u103C")) {
            return s.substring(0, s.length() - 2) + "\u1029"; // သ + ြ -> ဩ
        }
        if (s.endsWith("\u1029\u1031\u102C\u103A")) {
            return s.substring(0, s.length() - 4) + "\u102A"; // ဩော် -> ဪ
        }
        return s;
    }

    private static String applyKinzi(StringBuilder sb) {
        String cur = sb.toString();
        // If trailing င + ် already exists right before kinzi tap, replace it? Wait: if preceded by syllable C + ...,
        // hop KINZI (င်္) before the current base consonant (+ stacked consonants).
        int len = cur.length();
        int idx = len;
        // Walk backwards across trailing tone/vowel/medial marks to locate the consonant carrying this kinzi.
        while (idx > 0) {
            char c = cur.charAt(idx - 1);
            if (isEditableMark(c) || c == '\u102B' || c == '\u102C' || c == '\u1038') {
                idx--;
            } else {
                break;
            }
        }
        if (idx > 0 && isBaseConsonant(cur.charAt(idx - 1))) {
            int consPos = idx - 1;
            // Include stacked consonant chain (C1 + ္ + C2) if present.
            while (consPos >= 2 && cur.charAt(consPos - 1) == '\u1039'
                    && isBaseConsonant(cur.charAt(consPos - 2))) {
                consPos -= 2;
            }
            sb.insert(consPos, KINZI);
            return sb.toString();
        }
        sb.append(KINZI);
        return sb.toString();
    }

    private static int findClusterAnchor(String s) {
        for (int i = s.length() - 1; i >= 0; i--) {
            char c = s.charAt(i);
            if (isBaseConsonant(c)) {
                // Step back over stacked virama chain C1 + ္ + C2.
                if (i >= 2 && s.charAt(i - 1) == '\u1039' && isBaseConsonant(s.charAt(i - 2))) {
                    continue;
                }
                return i;
            }
            if (!isEditableMark(c) && c != '\u102B' && c != '\u102C' && c != '\u1038') {
                return -1;
            }
        }
        return -1;
    }

    private static boolean hasTrailingConsonantOrMedial(StringBuilder sb) {
        int i = sb.length();
        while (i > 0) {
            char c = sb.charAt(i - 1);
            if (c >= '\u103B' && c <= '\u103E') {
                i--;
            } else {
                return isBaseConsonant(c);
            }
        }
        return false;
    }

    private static boolean isBaseConsonant(char c) {
        return (c >= '\u1000' && c <= '\u102A') || c == '\u103F';
    }

    private static boolean isBurmeseSign(char c) {
        return (c >= '\u102B' && c <= '\u103E') || c == '\u103A';
    }

    private static char convertZawcodeDigitLetter(char prev) {
        switch (prev) {
            case '\u1040': return '\u101D'; // ၀ -> ဝ
            case '\u1047': return '\u101B'; // ၇ -> ရ
            case '\u1048': return '\u1002'; // ၈ -> ဂ
            default: return prev;
        }
    }

    private static boolean isEditableMark(char c) {
        return "\u103B\u103C\u103D\u103E\u102D\u102E\u102F\u1030\u1032\u1036\u1037\u1031\u103A"
            .indexOf(c) >= 0;
    }

    private static String replacedMarksForUnicode(char incoming) {
        switch (incoming) {
            case '\u103B':
            case '\u103C':
            case '\u103D':
            case '\u103E':
                return String.valueOf(incoming);
            case '\u102D':
            case '\u102E':
                return "\u102D\u102E\u1032\u103A";
            case '\u102F':
            case '\u1030':
                return "\u102F\u1030";
            case '\u1032':
            case '\u103A':
                return "\u102D\u102E\u1032\u1036\u103A";
            case '\u1036':
                return "\u1032\u1036\u103A";
            default:
                return null;
        }
    }

    private static boolean movesBefore(char incoming, char previous) {
        switch (incoming) {
            case '\u103B': return "\u103C\u103D\u103E\u1031\u102D\u102E\u102F\u1030\u1032\u1036\u1037\u102B\u102C".indexOf(previous) >= 0;
            case '\u103C': return "\u103D\u103E\u1031\u102D\u102E\u102F\u1030\u1032\u1036\u1037\u102B\u102C".indexOf(previous) >= 0;
            case '\u103D': return "\u103E\u1031\u102D\u102E\u102F\u1030\u1032\u1036\u1037\u102B\u102C".indexOf(previous) >= 0;
            case '\u103E': return "\u1031\u102D\u102E\u102F\u1030\u1032\u1036\u1037\u102B\u102C\u103A".indexOf(previous) >= 0;
            case '\u102D':
            case '\u102E': return "\u102F\u1030\u1036\u1037".indexOf(previous) >= 0;
            case '\u102F':
            case '\u1030': return "\u1032\u1036\u1037".indexOf(previous) >= 0;
            case '\u1032':
            case '\u1036': return previous == '\u1037';
            case '\u1037': return previous == '\u103A';
            case '\u103A': return "\u1031\u102F\u1030".indexOf(previous) >= 0;
            default: return false;
        }
    }

    private static int commonPrefixLength(String a, String b) {
        int max = Math.min(a.length(), b.length());
        int i = 0;
        while (i < max && a.charAt(i) == b.charAt(i)) {
            i++;
        }
        return i;
    }
}
