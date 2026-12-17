package com.yadanar.burmesekeyboard;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Bilingual English + Burmese searchable emoji catalog backed by assets/mboard/Emoji.tsv.
 * Base glyphs stay in the category and search lists. A glyph with one Fitzpatrick modifier
 * is kept on that base for skin-tone lookup. Glyphs with two or more modifiers are skipped.
 * Recently used emojis persist in SharedPreferences.
 */
final class EmojiCatalog {
    static final class Item {
        final String glyph;
        final String name;
        final String keywordsLower;
        final List<String> skinTones;

        Item(String glyph, String name, String keywordsLower) {
            this.glyph = glyph;
            this.name = name;
            this.keywordsLower = keywordsLower;
            this.skinTones = new ArrayList<>(5);
        }
    }

    static final class Category {
        final String icon;
        final String title;
        final List<Item> items;

        Category(String icon, String title, List<Item> items) {
            this.icon = icon;
            this.title = title;
            this.items = items;
        }
    }

    private static final String PREFS = "mboard_emoji";
    private static final String KEY_RECENTS = "recents";
    private static final int MAX_RECENTS = 21;

    private static final String[][] CATEGORY_DEFS = {
        {"Smileys & Emotion", "😀", "Smileys"},
        {"People & Body", "👋", "People"},
        {"Animals & Nature", "🐶", "Nature"},
        {"Food & Drink", "🍔", "Food"},
        {"Travel & Places", "✈️", "Travel"},
        {"Activities", "⚽", "Activities"},
        {"Objects", "💡", "Objects"},
        {"Symbols", "❤️", "Symbols"},
        {"Flags", "🏁", "Flags"},
    };

    private static final String[] DEFAULT_RECENTS = {
        "😂", "❤️", "😊", "🙏", "👍", "😭", "😍", "🔥", "🎉", "🥰", "😅", "✨", "👏", "💯"
    };

    private static final int SKIN_TONE_LIGHT = 0x1F3FB;
    private static final int SKIN_TONE_DARK = 0x1F3FF;
    private static final int MAX_SKIN_TONES = 5;

    private final List<Category> categories;
    private final List<Item> allItems;
    private final Map<String, String[]> skinToneVariants;
    private final List<String> recents;
    private final SharedPreferences prefs;

    EmojiCatalog(Context context) throws IOException {
        this.prefs = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        this.recents = loadRecents(this.prefs);

        Map<String, List<Item>> grouped = new LinkedHashMap<>();
        for (String[] def : CATEGORY_DEFS) {
            grouped.put(def[0], new ArrayList<>());
        }
        List<Item> flat = new ArrayList<>(2048);
        Item lastBaseItem = null;

        try (InputStream in = context.getAssets().open("mboard/Emoji.tsv");
             BufferedReader reader = new BufferedReader(
                 new InputStreamReader(in, StandardCharsets.UTF_8), 32_768)) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty()) {
                    continue;
                }
                String[] parts = line.split("\t");
                if (parts.length < 4) {
                    continue;
                }
                String cat = parts[0];
                String glyph = parts[1];
                int toneCount = skinToneModifierCount(glyph);
                if (toneCount >= 2) {
                    continue;
                }
                if (toneCount == 1) {
                    if (lastBaseItem != null) {
                        attachSkinTone(lastBaseItem, glyph);
                    }
                    continue;
                }
                String name = parts[2];
                String kw = (name + " | " + parts[3]).toLowerCase(Locale.ROOT);
                Item item = new Item(glyph, name, kw);
                List<Item> bucket = grouped.get(cat);
                if (bucket != null) {
                    bucket.add(item);
                }
                flat.add(item);
                lastBaseItem = item;
            }
        }

        List<Category> built = new ArrayList<>(CATEGORY_DEFS.length);
        for (String[] def : CATEGORY_DEFS) {
            built.add(new Category(def[1], def[2], Collections.unmodifiableList(grouped.get(def[0]))));
        }
        this.categories = Collections.unmodifiableList(built);
        this.allItems = Collections.unmodifiableList(flat);
        this.skinToneVariants = buildSkinToneVariants(flat);
    }

    List<Category> categories() {
        return categories;
    }

    /**
     * Fitzpatrick variants for {@code glyph}, or null when it has none.
     * The array is {@code [base, light, medium-light, medium, medium-dark, dark]}.
     * Base and each single-tone variant share the same array.
     */
    String[] skinToneVariants(String glyph) {
        if (glyph == null) {
            return null;
        }
        String[] variants = skinToneVariants.get(glyph);
        if (variants == null || variants.length < 2) {
            return null;
        }
        return variants;
    }

    synchronized List<String> recents() {
        return new ArrayList<>(recents);
    }

    synchronized void recordUsed(String glyph) {
        if (glyph == null || glyph.isEmpty()) {
            return;
        }
        recents.remove(glyph);
        recents.add(0, glyph);
        if (recents.size() > MAX_RECENTS) {
            recents.subList(MAX_RECENTS, recents.size()).clear();
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < recents.size(); i++) {
            if (i > 0) sb.append('\t');
            sb.append(recents.get(i));
        }
        prefs.edit().putString(KEY_RECENTS, sb.toString()).apply();
    }

    List<String> search(String rawQuery, int limit) {
        if (rawQuery == null) {
            return Collections.emptyList();
        }
        String q = rawQuery.trim().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) {
            return recents();
        }
        List<String> exactWord = new ArrayList<>(limit);
        List<String> partial = new ArrayList<>(limit);
        for (Item item : allItems) {
            if (item.name.toLowerCase(Locale.ROOT).startsWith(q)) {
                exactWord.add(item.glyph);
                if (exactWord.size() >= limit) {
                    break;
                }
            } else if (item.keywordsLower.contains(q)) {
                partial.add(item.glyph);
            }
        }
        for (String g : partial) {
            if (exactWord.size() >= limit) {
                break;
            }
            if (!exactWord.contains(g)) {
                exactWord.add(g);
            }
        }
        return exactWord;
    }

    private static int skinToneModifierCount(String glyph) {
        int count = 0;
        for (int i = 0; i < glyph.length(); ) {
            int cp = glyph.codePointAt(i);
            if (cp >= SKIN_TONE_LIGHT && cp <= SKIN_TONE_DARK) {
                count++;
            }
            i += Character.charCount(cp);
        }
        return count;
    }

    /** Slot 1..5 for a glyph that has exactly one Fitzpatrick modifier, otherwise -1. */
    private static int skinToneSlot(String glyph) {
        int slot = -1;
        int count = 0;
        for (int i = 0; i < glyph.length(); ) {
            int cp = glyph.codePointAt(i);
            if (cp >= SKIN_TONE_LIGHT && cp <= SKIN_TONE_DARK) {
                count++;
                if (count > 1) {
                    return -1;
                }
                slot = cp - SKIN_TONE_LIGHT + 1;
            }
            i += Character.charCount(cp);
        }
        return count == 1 ? slot : -1;
    }

    private static void attachSkinTone(Item base, String glyph) {
        List<String> tones = base.skinTones;
        if (tones.size() >= MAX_SKIN_TONES || tones.contains(glyph)) {
            return;
        }
        tones.add(glyph);
    }

    private static Map<String, String[]> buildSkinToneVariants(List<Item> items) {
        Map<String, String[]> map = new LinkedHashMap<>();
        for (Item item : items) {
            if (item.skinTones.isEmpty()) {
                continue;
            }
            String[] ordered = new String[6];
            ordered[0] = item.glyph;
            int filled = 1;
            for (String variant : item.skinTones) {
                int slot = skinToneSlot(variant);
                if (slot >= 1 && slot <= MAX_SKIN_TONES && ordered[slot] == null) {
                    ordered[slot] = variant;
                    filled++;
                }
            }
            if (filled < 2) {
                continue;
            }
            String[] variants = new String[filled];
            int idx = 0;
            for (String v : ordered) {
                if (v != null) {
                    variants[idx++] = v;
                }
            }
            map.put(item.glyph, variants);
            for (String variant : item.skinTones) {
                map.put(variant, variants);
            }
        }
        return Collections.unmodifiableMap(map);
    }

    private static List<String> loadRecents(SharedPreferences prefs) {
        String saved = prefs.getString(KEY_RECENTS, "");
        List<String> list = new ArrayList<>(MAX_RECENTS);
        if (!saved.isEmpty()) {
            for (String g : saved.split("\t")) {
                if (!g.isEmpty()) {
                    list.add(g);
                }
            }
        }
        if (list.isEmpty()) {
            list.addAll(Arrays.asList(DEFAULT_RECENTS));
        }
        return list;
    }
}
