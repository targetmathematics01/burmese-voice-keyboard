package com.yadanar.burmesekeyboard;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Compact, zero-allocation Prefix Trie and Non-Rhotic Phonetic Index over ~27k modern English words.
 * Guides CTC beam search away from truncated prefixes ("keybo") and non-words ("keybood", "Chites")
 * and powers fast offline contextual spell-correction.
 */
final class EnglishLexicon {
    static final int ROOT = 0;
    private static final int ALPHABET = 28; // a-z (0..25), '\'' (26), '-' (27)
    private static final int MAX_INDEXED_LEN = 24;

    static final class Entry {
        final String lower;
        final String surface;
        final float logScore;
        final String phonetic;

        Entry(String lower, String surface, float logScore, String phonetic) {
            this.lower = lower;
            this.surface = surface;
            this.logScore = logScore;
            this.phonetic = phonetic;
        }
    }

    private final int[] children;
    private final int[] wordAtNode;
    private final Entry[] entries;
    private final Map<String, Entry> byLower;
    private final Entry[][] byLength;
    private final Map<String, Entry[]> byPhonetic;
    private static final Entry[] NO_ENTRIES = new Entry[0];

    EnglishLexicon(InputStream stream) throws IOException {
        List<Entry> loaded = new ArrayList<>(28_000);
        Map<String, Entry> map = new HashMap<>(36_000);
        @SuppressWarnings("unchecked")
        List<Entry>[] buckets = new List[MAX_INDEXED_LEN + 1];
        for (int i = 0; i <= MAX_INDEXED_LEN; i++) {
            buckets[i] = new ArrayList<>();
        }

        // Dynamic primitive Trie builder
        int capacity = 96_000;
        int[] trie = new int[capacity * ALPHABET];
        Arrays.fill(trie, -1);
        int[] nodeWord = new int[capacity];
        Arrays.fill(nodeWord, -1);
        int nodeCount = 1; // 0 = ROOT

        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(stream, StandardCharsets.UTF_8), 16_384)) {
            String line;
            while ((line = reader.readLine()) != null) {
                int tab = line.indexOf('\t');
                if (tab <= 0) {
                    continue;
                }
                String surface = line.substring(0, tab).trim();
                if (surface.isEmpty()) {
                    continue;
                }
                float score;
                try {
                    score = Float.parseFloat(line.substring(tab + 1).trim());
                } catch (NumberFormatException ignored) {
                    continue;
                }
                String lower = surface.toLowerCase(Locale.ROOT);
                if (map.containsKey(lower)) {
                    continue;
                }
                Entry entry = new Entry(lower, surface, score, phoneticCode(lower));
                int entryIdx = loaded.size();
                loaded.add(entry);
                map.put(lower, entry);
                if (lower.length() <= MAX_INDEXED_LEN) {
                    buckets[lower.length()].add(entry);
                }

                int cur = ROOT;
                boolean validChars = true;
                for (int i = 0; i < lower.length(); i++) {
                    int slot = charSlot(lower.charAt(i));
                    if (slot < 0) {
                        validChars = false;
                        break;
                    }
                    int next = trie[cur * ALPHABET + slot];
                    if (next < 0) {
                        if (nodeCount == capacity) {
                            int newCap = capacity + (capacity >> 1);
                            int[] nextTrie = Arrays.copyOf(trie, newCap * ALPHABET);
                            Arrays.fill(nextTrie, capacity * ALPHABET, newCap * ALPHABET, -1);
                            trie = nextTrie;
                            int[] nextWord = Arrays.copyOf(nodeWord, newCap);
                            Arrays.fill(nextWord, capacity, newCap, -1);
                            nodeWord = nextWord;
                            capacity = newCap;
                        }
                        next = nodeCount++;
                        trie[cur * ALPHABET + slot] = next;
                    }
                    cur = next;
                }
                if (validChars) {
                    nodeWord[cur] = entryIdx;
                }
            }
        }

        this.children = Arrays.copyOf(trie, nodeCount * ALPHABET);
        this.wordAtNode = Arrays.copyOf(nodeWord, nodeCount);
        this.entries = loaded.toArray(new Entry[0]);
        this.byLower = map;
        Map<String, List<Entry>> phonetics = new HashMap<>();
        for (Entry entry : entries) {
            if (!entry.phonetic.isEmpty()) {
                phonetics.computeIfAbsent(entry.phonetic, ignored -> new ArrayList<>()).add(entry);
            }
        }
        this.byPhonetic = new HashMap<>(phonetics.size());
        for (Map.Entry<String, List<Entry>> index : phonetics.entrySet()) {
            byPhonetic.put(index.getKey(), index.getValue().toArray(new Entry[0]));
        }
        this.byLength = new Entry[MAX_INDEXED_LEN + 1][];
        for (int i = 0; i <= MAX_INDEXED_LEN; i++) {
            this.byLength[i] = buckets[i].toArray(new Entry[0]);
        }
    }

    int step(int node, char ch) {
        if (node < 0) {
            return -1;
        }
        int slot = charSlot(ch);
        if (slot < 0) {
            return -1;
        }
        return children[node * ALPHABET + slot];
    }

    boolean isWord(int node) {
        return node >= 0 && wordAtNode[node] >= 0;
    }

    Entry entryAt(int node) {
        if (node < 0) {
            return null;
        }
        int idx = wordAtNode[node];
        return idx >= 0 ? entries[idx] : null;
    }

    Entry lookup(String word) {
        if (word == null || word.isEmpty()) {
            return null;
        }
        return byLower.get(word.toLowerCase(Locale.ROOT));
    }

    boolean contains(String word) {
        return lookup(word) != null;
    }

    Entry[] entriesOfLength(int len) {
        if (len < 0 || len > MAX_INDEXED_LEN) {
            return new Entry[0];
        }
        return byLength[len];
    }

    Entry[] homophones(String code) {
        return byPhonetic.getOrDefault(code, NO_ENTRIES);
    }

    private static int charSlot(char ch) {
        if (ch >= 'a' && ch <= 'z') {
            return ch - 'a';
        }
        if (ch >= 'A' && ch <= 'Z') {
            return ch - 'A';
        }
        if (ch == '\'') {
            return 26;
        }
        if (ch == '-') {
            return 27;
        }
        return -1;
    }

    /**
     * Computes a compact non-rhotic phonetic code tailored for Myanmar/British English speech:
     * normalizes silent post-vocalic 'r' ("keyboard" == "keybood" == "keybod"), digraphs ("ph"->"f",
     * "ch"->"C", "sh"->"S", "x"->"ks"), unstressed "-us"/"-es" endings, and silent trailing 'e'.
     */
    static String phoneticCode(String word) {
        if (word == null || word.isEmpty()) {
            return "";
        }
        StringBuilder clean = new StringBuilder(word.length() + 2);
        for (int i = 0; i < word.length(); i++) {
            char c = word.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                clean.append((char) (c + 32));
            } else if (c >= 'a' && c <= 'z') {
                clean.append(c);
            }
        }
        if (clean.length() == 0) {
            return "";
        }
        String s = clean.toString();
        s = s.replace("qu", "kw").replace("x", "ks").replace("ph", "f");
        if (s.startsWith("kn") && s.length() > 2) {
            s = s.substring(1);
        } else if (s.startsWith("wr") && s.length() > 2) {
            s = s.substring(1);
        } else if (s.startsWith("wh") && s.length() > 2) {
            s = "w" + s.substring(2);
        }
        s = s.replace("tch", "C").replace("ch", "C").replace("sh", "S")
             .replace("dg", "j").replace("ck", "k");

        StringBuilder softC = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == 'c') {
                char next = i + 1 < s.length() ? s.charAt(i + 1) : 0;
                softC.append(next == 'e' || next == 'i' || next == 'y' ? 's' : 'k');
            } else if (c == 'q') {
                softC.append('k');
            } else {
                softC.append(c);
            }
        }
        s = softC.toString();

        // Non-rhotic vowel + r normalizations
        s = s.replace("oar", "o").replace("oor", "o").replace("our", "o")
             .replace("ear", "i").replace("eer", "i")
             .replace("air", "e").replace("are", "e")
             .replace("or", "o").replace("ar", "a")
             .replace("er", "a").replace("ir", "a").replace("ur", "a")
             .replace("aw", "o").replace("au", "o").replace("oo", "o").replace("oa", "o")
             .replace("ee", "i").replace("ea", "i").replace("ie", "i")
             .replace("ai", "e").replace("ay", "e");

        // Strip silent post-vocalic 'r' before consonant or word-end
        StringBuilder noPostR = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == 'r' && i > 0 && isAsciiVowel(s.charAt(i - 1))) {
                boolean beforeVowel = i + 1 < s.length() && isAsciiVowel(s.charAt(i + 1));
                if (!beforeVowel) {
                    continue;
                }
            }
            noPostR.append(c);
        }
        s = noPostR.toString();

        // Normalize unstressed final -us/-es/-is/-as/-os -> -es on multi-syllable words
        int len = s.length();
        if (len >= 4 && s.charAt(len - 1) == 's' && isAsciiVowel(s.charAt(len - 2))) {
            s = s.substring(0, len - 2) + "es";
        } else if (len > 2 && s.charAt(len - 1) == 'e') {
            s = s.substring(0, len - 1);
        }

        // Collapse consecutive duplicate characters
        StringBuilder dedup = new StringBuilder(s.length());
        char prev = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != prev) {
                dedup.append(c);
                prev = c;
            }
        }
        return dedup.toString();
    }

    List<String> suggestPrefix(String rawPrefix, int limit) {
        if (rawPrefix == null || rawPrefix.length() < 2) {
            return java.util.Collections.emptyList();
        }
        String p = rawPrefix.toLowerCase(Locale.ROOT);
        List<Entry> matches = new ArrayList<>(limit * 2);
        int maxLen = Math.min(MAX_INDEXED_LEN, p.length() + 9);
        for (int len = p.length(); len <= maxLen; len++) {
            Entry[] bucket = byLength[len];
            if (bucket == null) {
                continue;
            }
            for (Entry e : bucket) {
                if (e.lower.startsWith(p)) {
                    matches.add(e);
                }
            }
        }
        matches.sort((a, b) -> Float.compare(b.logScore, a.logScore));
        List<String> out = new ArrayList<>(Math.min(limit, matches.size()));
        for (int i = 0; i < matches.size() && out.size() < limit; i++) {
            String s = matches.get(i).surface;
            if (!out.contains(s)) {
                out.add(s);
            }
        }
        return out;
    }

    static boolean isAsciiVowel(char c) {
        return c == 'a' || c == 'e' || c == 'i' || c == 'o' || c == 'u' || c == 'y';
    }
}
