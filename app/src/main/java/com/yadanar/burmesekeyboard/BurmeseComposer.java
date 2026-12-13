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
        if (beforeCursor.endsWith(UNBOUND_RA_E)
                || beforeCursor.endsWith(toDisplayGuard(UNBOUND_RA_E))) {
            return UNBOUND_RA_E.length();
        }
        if (beforeCursor.endsWith(UNBOUND_E) || beforeCursor.endsWith(UNBOUND_RA)
                || beforeCursor.endsWith(toDisplayGuard(UNBOUND_E))
                || beforeCursor.endsWith(toDisplayGuard(UNBOUND_RA))) {
            return 2;
        }
        int len = beforeCursor.length();
        if (len >= 2 && Character.isSurrogatePair(beforeCursor.charAt(len - 2), beforeCursor.charAt(len - 1))) {
            return 2;
        }
        return 1;
    }

    /**
     * Returns how many trailing UTF-16 units of an unbound pre-base ြ guard (ZWNJ/dotted-circle+ြ or +ြ+ေ)
     * should be stripped before committing whitespace, ၊, ။, or newline so an accidental edge tap
     * on ြ never leaves a stray ြ before punctuation or space.
     */
    static int trailingDanglingGuardLength(String beforeCursor) {
        if (beforeCursor == null || beforeCursor.isEmpty()) {
            return 0;
        }
        if (beforeCursor.endsWith(UNBOUND_RA_E)
                || beforeCursor.endsWith(toDisplayGuard(UNBOUND_RA_E))) {
            return UNBOUND_RA_E.length();
        }
        if (beforeCursor.endsWith(UNBOUND_RA)
                || beforeCursor.endsWith(toDisplayGuard(UNBOUND_RA))) {
            return UNBOUND_RA.length();
        }
        return 0;
    }

    /**
     * Returns the length of any trailing unbound pre-base guard in {@code text}:
     * {@code ZWNJ+ြ+ေ}, {@code ZWNJ+ြ}, {@code ZWNJ+ေ}, or pending {@code ZWNJ+ေ+C+္}.
     */
    static int trailingGuardLength(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        int len = text.length();
        if (text.endsWith(UNBOUND_RA_E)) {
            return UNBOUND_RA_E.length();
        }
        if (text.endsWith(UNBOUND_E) || text.endsWith(UNBOUND_RA)) {
            return 2;
        }
        if (len >= 4 && text.charAt(len - 1) == '\u1039' && isBaseConsonant(text.charAt(len - 2))
                && text.charAt(len - 3) == '\u1031' && text.charAt(len - 4) == '\u200C') {
            return 4;
        }
        return 0;
    }

    /** Converts internal pre-base guard markers into visible dotted-circle composing previews. */
    static String toDisplayGuard(String guard) {
        if (guard == null || guard.isEmpty()) {
            return "";
        }
        return guard.replace('\u200C', '\u25CC');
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

    static String extractEditableTail(String before) {
        int end = before.length();
        int minStart = Math.max(0, end - 24);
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

    static String compose(Mode mode, String segment, String key) {
        boolean zawcode = mode == Mode.ZAWCODE;

        if (KINZI.equals(key)) {
            StringBuilder sb = new StringBuilder(segment);
            return zawcode ? applyKinzi(sb) : sb.append(key).toString();
        }
        if ("\u104E\u1004\u103A\u1038".equals(key)) {
            return segment + key;
        }
        // Subscript / patsint long-press key ("\u1039" + C):
        // If there is no preceding consonant to stack onto, commit plain base consonant C
        // instead of an orphaned dotted-circle virama.
        if (key.length() == 2 && key.charAt(0) == '\u1039' && isBaseConsonant(key.charAt(1))) {
            if (!hasStackablePrecedingConsonant(segment)) {
                return composeSingle(mode, segment, key.charAt(1));
            }
            String afterVirama = composeSingle(mode, segment, '\u1039');
            return composeSingle(mode, afterVirama, key.charAt(1));
        }
        if (key.length() > 1) {
            String cur = segment;
            for (int i = 0; i < key.length(); i++) {
                cur = composeSingle(mode, cur, key.charAt(i));
            }
            return cur;
        }
        return composeSingle(mode, segment, key.charAt(0));
    }

    private static boolean hasStackablePrecedingConsonant(String segment) {
        if (segment == null || segment.isEmpty()) {
            return false;
        }
        int len = segment.length();
        char last = segment.charAt(len - 1);
        if (isBaseConsonant(last) || convertStandaloneZeroToWa(segment, len - 1)) {
            return true;
        }
        // Also allow stacking onto C + ေ (e.g. သနေ + ္ဓ -> သန္ဓေ).
        return last == '\u1031' && len >= 2 && isBaseConsonant(segment.charAt(len - 2));
    }

    private static String composeSingle(Mode mode, String segment, char ch) {
        boolean zawcode = mode == Mode.ZAWCODE;
        StringBuilder sb = new StringBuilder(segment);
        promoteStandaloneZeroBeforeMyanmar(sb, ch, zawcode);
        String cur = sb.toString();

        // Pre-base ေ (\u1031):
        if (ch == '\u1031') {
            if (zawcode && cur.endsWith(UNBOUND_E)) {
                sb.setLength(sb.length() - UNBOUND_E.length());
                return appendConsonantBindingPrebase(sb, '\u1017', true);
            }
            if (cur.endsWith(UNBOUND_RA_E)) {
                return cur;
            }
            if (!zawcode && cur.endsWith(UNBOUND_E)) {
                return cur;
            }
            if (cur.endsWith(UNBOUND_RA)) {
                sb.append('\u1031');
                return sb.toString();
            }
            if (!zawcode && hasTrailingConsonantOrMedial(sb)) {
                sb.append('\u1031');
                return sb.toString();
            }
            // Prevent duplicate ေ on a cluster that already ends with ေ in Unicode mode
            // unless typing a new syllable.
            sb.append(UNBOUND_E);
            return sb.toString();
        }

        // Medial Ra ြ (\u103C):
        // - In ZAWCODE: visual pre-base (ြ+ြ -> ဲ), EXCEPT if preceded by an open consonant
        //   with no vowels yet when user types logical C + ြ? Wait: in ZawCode C1 + ြ + C2 expects
        //   ြ to bind to C2, so ZawCode keeps UNBOUND_RA; in UNICODE, holds UNBOUND_RA whenever
        //   there is no open consonant cluster to attach to (start of word, after UNBOUND_E, or
        //   after a finished syllable that does not already carry ြ).
        if (ch == '\u103C') {
            if (zawcode) {
                if (cur.endsWith(UNBOUND_RA)) {
                    sb.setLength(sb.length() - UNBOUND_RA.length());
                    return appendScalar(sb, '\u1032', true);
                }
                if (cur.endsWith(UNBOUND_E)) {
                    sb.setLength(sb.length() - UNBOUND_E.length());
                    sb.append(UNBOUND_RA_E);
                    return sb.toString();
                }
                if (cur.endsWith(UNBOUND_RA_E)) {
                    return cur;
                }
                sb.append(UNBOUND_RA);
                return sb.toString();
            } else {
                if (cur.endsWith(UNBOUND_RA) || cur.endsWith(UNBOUND_RA_E)) {
                    return cur;
                }
                if (cur.endsWith(UNBOUND_E)) {
                    sb.setLength(sb.length() - UNBOUND_E.length());
                    sb.append(UNBOUND_RA_E);
                    return sb.toString();
                }
                // Bare orphan ြ or ေြ at segment start without base consonant
                if ("\u103C".equals(cur)) {
                    return UNBOUND_RA;
                }
                if ("\u1031\u103C".equals(cur) || "\u103C\u1031".equals(cur)) {
                    return UNBOUND_RA_E;
                }
                int marksStart = findClusterMarksStart(cur);
                if (marksStart < 0) {
                    sb.append(UNBOUND_RA);
                    return sb.toString();
                }
                // If current cluster already contains ြ (e.g. ပြ, ပြေ, ပြော), ignore duplicate/snagged ြ!
                if (cur.indexOf('\u103C', marksStart) >= 0) {
                    return cur;
                }
                // If previous syllable is already closed/completed (has vowel/tone/asat other than ေ or medials),
                // hold ြ as UNBOUND_RA for the upcoming consonant (e.g. စကား + ြ + ပ + ေ + ာ -> စကားပြော).
                if (isClusterClosedForPrebaseRa(cur, marksStart)) {
                    sb.append(UNBOUND_RA);
                    return sb.toString();
                }
            }
        }

        // Frozen Keyboard top-row ၀ (\u1040) typed as consonant Wa (\u101D) after pre-base ေ/ြ
        // or immediately after Myanmar letters (not after Myanmar digits ၀-၉).
        if (ch == '\u1040') {
            if (cur.endsWith(UNBOUND_E) || cur.endsWith(UNBOUND_RA) || cur.endsWith(UNBOUND_RA_E)
                    || shouldTreatIncomingZeroAsWa(cur)) {
                return appendConsonantBindingPrebase(sb, '\u101D', zawcode);
            }
        }

        if (zawcode && convertZawcodeDigitLetter(ch) != ch
                && (cur.endsWith(UNBOUND_E)
                    || cur.endsWith(UNBOUND_RA)
                    || cur.endsWith(UNBOUND_RA_E))) {
            return appendConsonantBindingPrebase(sb, convertZawcodeDigitLetter(ch), true);
        }
        if (isBaseConsonant(ch)) {
            return appendConsonantBindingPrebase(sb, ch, zawcode);
        }
        return appendScalar(sb, ch, zawcode);
    }

    /**
     * On Frozen Keyboard's 5-row layout, top-right '၀' (\u1040) doubles as consonant 'ဝ' (\u101D).
     * Keep '၀' as digit zero when standalone or preceded by Myanmar digits (၁၀, ၁၀၀, ၂၀၂၆),
     * and promote a standalone '၀' to 'ဝ' when followed by Myanmar letters/marks (ဝါ, ဝေ, ဝင်, ဝတ္ထု)
     * or when typed right after a Myanmar syllable (ဘဝ, သတ္တဝါ).
     */
    private static boolean convertStandaloneZeroToWa(String s, int zeroIdx) {
        if (zeroIdx < 0 || zeroIdx >= s.length() || s.charAt(zeroIdx) != '\u1040') {
            return false;
        }
        if (zeroIdx > 0) {
            char before = s.charAt(zeroIdx - 1);
            if (before >= '\u1040' && before <= '\u1049') {
                return false;
            }
        }
        return true;
    }

    private static boolean shouldTreatIncomingZeroAsWa(String cur) {
        if (cur.isEmpty()) {
            return false;
        }
        char prev = cur.charAt(cur.length() - 1);
        if (prev >= '\u1040' && prev <= '\u1049') {
            return false;
        }
        return (prev >= '\u1000' && prev <= '\u103F') || (prev >= '\u104C' && prev <= '\u1059');
    }

    private static void promoteStandaloneZeroBeforeMyanmar(StringBuilder sb, char incoming, boolean zawcode) {
        int len = sb.length();
        if (len == 0) {
            return;
        }
        boolean incomingIsMyanmarLetterOrSign = isBaseConsonant(incoming) || isBurmeseSign(incoming);
        if (!incomingIsMyanmarLetterOrSign) {
            return;
        }
        if (sb.charAt(len - 1) == '\u1040' && convertStandaloneZeroToWa(sb.toString(), len - 1)) {
            sb.setCharAt(len - 1, '\u101D');
        } else if (zawcode && isBurmeseSign(incoming)) {
            char prev = sb.charAt(len - 1);
            char converted = convertZawcodeDigitLetter(prev);
            if (converted != prev) {
                sb.setCharAt(len - 1, converted);
            }
        }
    }

    private static boolean isClusterClosedForPrebaseRa(String s, int marksStart) {
        for (int i = marksStart; i < s.length(); i++) {
            char c = s.charAt(i);
            // Allow attaching ြ onto consonant + optional medials + optional ေ/ာ/ါ
            // (so ပ+ေ+ြ+ာ and ပ+ေ+ာ+ြ both compose ပြော). If finalized with း/်/့/ံ/ိ/ီ/ု/ူ/ဲ,
            // treat ြ as pre-base UNBOUND_RA for the next consonant (e.g. စကား + ြ + ပ + ေ + ာ -> စကားပြော).
            if (c != '\u1031' && c != '\u102C' && c != '\u102B' && !(c >= '\u103B' && c <= '\u103E')) {
                return true;
            }
        }
        return false;
    }

    private static String appendConsonantBindingPrebase(StringBuilder sb, char cons, boolean zawcode) {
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
        // Rescue bare orphan leading ြ or ေြ if present at very start of editable tail
        if ("\u103C".equals(cur)) {
            sb.setLength(0);
            if (cons == '\u101E') {
                sb.append('\u1029');
            } else {
                sb.append(mapUnboundU(cons)).append('\u103C');
            }
            return sb.toString();
        }
        if ("\u1031\u103C".equals(cur) || "\u103C\u1031".equals(cur)) {
            sb.setLength(0);
            char mapped = mapUnboundU(cons);
            if (mapped == '\u101E') {
                sb.append('\u1029').append('\u1031');
            } else {
                sb.append(mapped).append('\u103C').append('\u1031');
            }
            return sb.toString();
        }
        return appendScalar(sb, cons, zawcode);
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
        int marksStart = findClusterMarksStart(cur);
        if (marksStart < 0) {
            // Do not allow orphaned virama at empty/non-letter boundary.
            if (ch == '\u1039') {
                return cur;
            }
            sb.append(ch);
            return sb.toString();
        }
        if (ch == '\u1039') {
            // Virama (္) stacks directly after a bare consonant (or C+ေ handled above).
            if (marksStart == sb.length()) {
                sb.append(ch);
            }
            return sb.toString();
        }

        // Prevent duplicate medials anywhere in the active syllable (even after ာ / ါ / း).
        boolean isMedial = ch >= '\u103B' && ch <= '\u103E';
        if (isMedial) {
            for (int k = sb.length() - 1; k >= marksStart; k--) {
                if (sb.charAt(k) == ch) {
                    sb.deleteCharAt(k);
                }
            }
        }

        String marks = sb.substring(marksStart);
        boolean closed = marks.contains("\u102B") || marks.contains("\u102C")
            || marks.contains("\u103A\u1037") || marks.contains("\u1037\u103A");
        if (closed && !isMedial) {
            if (!zawcode && marks.indexOf(ch) >= 0
                    && (ch == '\u102B' || ch == '\u102C' || ch == '\u1038'
                        || ch == '\u103A' || ch == '\u1037' || ch == '\u1036')) {
                return sb.toString();
            }
            // Keep canonical ် + ့ -> ့ + ် ordering at closed syllable end, and း always last.
            if (ch == '\u1037' && sb.charAt(sb.length() - 1) == '\u103A') {
                sb.insert(sb.length() - 1, ch);
            } else if (ch != '\u1038' && sb.charAt(sb.length() - 1) == '\u1038') {
                sb.insert(sb.length() - 1, ch);
            } else {
                sb.append(ch);
            }
            return normalizeEndingCombinations(sb);
        }

        // In UNICODE mode, replace mutually exclusive or duplicate marks across the whole active syllable.
        if (!zawcode) {
            String conflicts = replacedMarksForUnicode(ch);
            if (conflicts != null) {
                for (int i = sb.length(); i > marksStart; i--) {
                    char prev = sb.charAt(i - 1);
                    if (conflicts.indexOf(prev) >= 0) {
                        sb.deleteCharAt(i - 1);
                    }
                }
            }
        }

        int insertAt = sb.length();
        while (insertAt > marksStart) {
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
        int len = cur.length();
        int idx = len;
        while (idx > 0) {
            char c = cur.charAt(idx - 1);
            if (isClusterMark(c)) {
                idx--;
            } else {
                break;
            }
        }
        if (idx > 0 && isBaseConsonant(cur.charAt(idx - 1))) {
            int consPos = idx - 1;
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

    /**
     * Returns the index right after the active syllable's base/stacked consonant head
     * (so all medials, vowels, asat, and tones of the active syllable lie in s[marksStart..s.length())),
     * or -1 if no active Myanmar consonant cluster precedes the cursor.
     */
    private static int findClusterMarksStart(String s) {
        int i = s.length();
        while (i > 0 && isClusterMark(s.charAt(i - 1))) {
            i--;
        }
        if (i > 0 && isBaseConsonant(s.charAt(i - 1))) {
            return i;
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

    private static boolean isClusterMark(char c) {
        return isEditableMark(c) || c == '\u102B' || c == '\u102C' || c == '\u1038';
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
            case '\u1037':
            case '\u1038':
                return String.valueOf(incoming);
            case '\u102B':
            case '\u102C':
                return "\u102B\u102C";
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
            case '\u103B': return "\u103C\u103D\u103E\u1031\u102D\u102E\u102F\u1030\u1032\u1036\u1037\u102B\u102C\u103A\u1038".indexOf(previous) >= 0;
            case '\u103C': return "\u103D\u103E\u1031\u102D\u102E\u102F\u1030\u1032\u1036\u1037\u102B\u102C\u103A\u1038".indexOf(previous) >= 0;
            case '\u103D': return "\u103E\u1031\u102D\u102E\u102F\u1030\u1032\u1036\u1037\u102B\u102C\u103A\u1038".indexOf(previous) >= 0;
            case '\u103E': return "\u1031\u102D\u102E\u102F\u1030\u1032\u1036\u1037\u102B\u102C\u103A\u1038".indexOf(previous) >= 0;
            case '\u102D':
            case '\u102E': return "\u102F\u1030\u1036\u1037\u1038".indexOf(previous) >= 0;
            case '\u102F':
            case '\u1030': return "\u1032\u1036\u1037\u1038".indexOf(previous) >= 0;
            case '\u1032':
            case '\u1036': return previous == '\u1037' || previous == '\u1038';
            case '\u1037': return previous == '\u103A' || previous == '\u1038';
            case '\u103A': return "\u1031\u102F\u1030\u1038".indexOf(previous) >= 0;
            default: return false;
        }
    }

    static int commonPrefixLength(String a, String b) {
        int max = Math.min(a.length(), b.length());
        int i = 0;
        while (i < max && a.charAt(i) == b.charAt(i)) {
            i++;
        }
        return i;
    }
}
