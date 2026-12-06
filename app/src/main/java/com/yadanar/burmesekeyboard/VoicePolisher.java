package com.yadanar.burmesekeyboard;

import android.content.res.AssetManager;

import java.io.IOException;
import java.io.InputStream;
import java.text.Normalizer;

/** Lightweight ~7 MB shared text polisher (EnglishLexicon + BurmeseLexicon + ContextualCorrector). */
final class VoicePolisher {
    final EnglishLexicon english;
    final BurmeseLexicon burmese;
    private final ContextualCorrector corrector;

    VoicePolisher(AssetManager assets) throws IOException {
        this.english = new EnglishLexicon(assets.open("nara/english_lexicon.txt"));
        BurmeseLexicon myLex = null;
        try (InputStream w = assets.open("mboard/BurmeseWords.txt");
             InputStream c = assets.open("mboard/corrections.tsv");
             InputStream n = assets.open("mboard/EnglishNextWords.tsv")) {
            myLex = new BurmeseLexicon(w, c, n);
        } catch (IOException ignored) {
            // Optional Burmese lexicon fallback if assets absent in minimal test builds.
        }
        this.burmese = myLex;
        this.corrector = new ContextualCorrector(this.english, this.burmese);
    }

    String polish(String raw, DictationContext context) {
        String normalized = NaraSpeech.cleanBurmese(
            Normalizer.normalize(raw == null ? "" : raw, Normalizer.Form.NFC));
        return corrector.correct(normalized, context);
    }
}
