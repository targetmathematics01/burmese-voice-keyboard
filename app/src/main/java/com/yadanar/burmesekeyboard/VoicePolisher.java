package com.yadanar.burmesekeyboard;

import android.content.res.AssetManager;

import java.io.IOException;
import java.text.Normalizer;

/** Lightweight ~2 MB shared text polisher (EnglishLexicon + ContextualCorrector) for all ASR engines. */
final class VoicePolisher {
    final EnglishLexicon lexicon;
    private final ContextualCorrector corrector;

    VoicePolisher(AssetManager assets) throws IOException {
        this.lexicon = new EnglishLexicon(assets.open("nara/english_lexicon.txt"));
        this.corrector = new ContextualCorrector(this.lexicon);
    }

    String polish(String raw, DictationContext context) {
        String normalized = NaraSpeech.cleanBurmese(
            Normalizer.normalize(raw == null ? "" : raw, Normalizer.Form.NFC));
        return corrector.correct(normalized, context);
    }
}
