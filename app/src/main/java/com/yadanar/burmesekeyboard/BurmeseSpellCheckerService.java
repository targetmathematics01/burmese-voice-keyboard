package com.yadanar.burmesekeyboard;

import android.service.textservice.SpellCheckerService;
import android.view.textservice.SentenceSuggestionsInfo;
import android.view.textservice.SuggestionsInfo;
import android.view.textservice.TextInfo;

import java.util.List;

/**
 * Optional Myanmar-safe system spell-checker service.
 * Marks Burmese and mixed Myanmar+English text as valid so Android TextViews never draw
 * English red underlines or trigger word-selecting SuggestionSpan popups on cursor taps.
 */
public final class BurmeseSpellCheckerService extends SpellCheckerService {
    private static final String[] EMPTY_SUGGESTIONS = new String[0];

    @Override
    public Session createSession() {
        return new BurmeseSession();
    }

    private static SuggestionsInfo validSuggestionInfo(int cookie, int sequence) {
        SuggestionsInfo info = new SuggestionsInfo(
            SuggestionsInfo.RESULT_ATTR_IN_THE_DICTIONARY, EMPTY_SUGGESTIONS);
        info.setCookieAndSequence(cookie, sequence);
        return info;
    }

    private static SentenceSuggestionsInfo emptySentenceResult() {
        return new SentenceSuggestionsInfo(new SuggestionsInfo[0], new int[0], new int[0]);
    }

    private static SentenceSuggestionsInfo buildSentenceResult(TextInfo item) {
        if (item == null) {
            return emptySentenceResult();
        }
        CharSequence raw = item.getCharSequence();
        if (raw == null) {
            raw = item.getText();
        }
        if (raw == null || raw.length() == 0) {
            return emptySentenceResult();
        }
        int cookie = item.getCookie();
        int sequence = item.getSequence();
        List<BurmeseSpellCheckerRules.Slice> slices = BurmeseSpellCheckerRules.splitTokenSlices(raw);
        if (slices.isEmpty()) {
            return new SentenceSuggestionsInfo(
                new SuggestionsInfo[]{validSuggestionInfo(cookie, sequence)},
                new int[]{0},
                new int[]{raw.length()});
        }
        int count = slices.size();
        SuggestionsInfo[] infos = new SuggestionsInfo[count];
        int[] offsets = new int[count];
        int[] lengths = new int[count];
        for (int i = 0; i < count; i++) {
            BurmeseSpellCheckerRules.Slice slice = slices.get(i);
            infos[i] = validSuggestionInfo(cookie, sequence);
            offsets[i] = slice.offset;
            lengths[i] = slice.length;
        }
        return new SentenceSuggestionsInfo(infos, offsets, lengths);
    }

    private static final class BurmeseSession extends Session {
        @Override
        public void onCreate() {}

        @Override
        public SuggestionsInfo onGetSuggestions(TextInfo textInfo, int suggestionsLimit) {
            if (textInfo == null) {
                return new SuggestionsInfo(
                    SuggestionsInfo.RESULT_ATTR_IN_THE_DICTIONARY, EMPTY_SUGGESTIONS);
            }
            return validSuggestionInfo(textInfo.getCookie(), textInfo.getSequence());
        }

        @Override
        public SentenceSuggestionsInfo[] onGetSentenceSuggestionsMultiple(
                TextInfo[] textInfos, int suggestionsLimit) {
            if (textInfos == null) {
                return new SentenceSuggestionsInfo[0];
            }
            SentenceSuggestionsInfo[] results = new SentenceSuggestionsInfo[textInfos.length];
            for (int i = 0; i < textInfos.length; i++) {
                results[i] = buildSentenceResult(textInfos[i]);
            }
            return results;
        }
    }
}
