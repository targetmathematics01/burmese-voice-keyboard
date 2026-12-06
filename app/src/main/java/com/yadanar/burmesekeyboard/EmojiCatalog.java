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
 * Filters duplicate skin-tone variants and persists recently used emojis in SharedPreferences.
 */
final class EmojiCatalog {
    static final class Item {
        final String glyph;
        final String name;
        final String keywordsLower;

        Item(String glyph, String name, String keywordsLower) {
            this.glyph = glyph;
            this.name = name;
            this.keywordsLower = keywordsLower;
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

    private final List<Category> categories;
    private final List<Item> allItems;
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
                if (hasSkinToneModifier(glyph)) {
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
            }
        }

        List<Category> built = new ArrayList<>(CATEGORY_DEFS.length);
        for (String[] def : CATEGORY_DEFS) {
            built.add(new Category(def[1], def[2], Collections.unmodifiableList(grouped.get(def[0]))));
        }
        this.categories = Collections.unmodifiableList(built);
        this.allItems = Collections.unmodifiableList(flat);
    }

    List<Category> categories() {
        return categories;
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

    private static boolean hasSkinToneModifier(String glyph) {
        for (int i = 0; i < glyph.length(); ) {
            int cp = glyph.codePointAt(i);
            if (cp >= 0x1F3FB && cp <= 0x1F3FF) {
                return true;
            }
            i += Character.charCount(cp);
        }
        return false;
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
