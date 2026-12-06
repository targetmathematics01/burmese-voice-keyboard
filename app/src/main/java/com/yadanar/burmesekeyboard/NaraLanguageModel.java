// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Nara contributors
// Modified for Burmese Voice Keyboard: word-boundary initial state, primitive cache, vocab check.
package com.yadanar.burmesekeyboard;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

final class NaraLanguageModel {
    private static final int ORDER = 6;
    private static final long HISTORY_START = 1L << 40;
    private static final long ABSENT = 0x7ff8000000000000L;
    private static final int CACHE_BITS = 16;
    private static final int CACHE_SIZE = 1 << CACHE_BITS;
    private static final int CACHE_MASK = CACHE_SIZE - 1;

    private final ByteBuffer data;
    private final int[] offsets = new int[ORDER + 1];
    private final int[] counts = new int[ORDER + 1];
    private final Map<String, Integer> dictionary = new HashMap<>();
    private final long[] cacheKeys = new long[CACHE_SIZE];
    private final long[] cacheValues = new long[CACHE_SIZE];
    final long initial;
    final int wordBoundary;
    private final int unknown;

    NaraLanguageModel(ByteBuffer bytes) throws IOException, JSONException {
        data = bytes.order(ByteOrder.LITTLE_ENDIAN);
        byte[] header = new byte[8];
        data.get(header);
        if (!"NARALM01".equals(new String(header, StandardCharsets.US_ASCII))) {
            throw new IOException("Invalid Nara language model");
        }
        int headerSize = data.getInt();
        if (headerSize <= 0 || headerSize > data.remaining()) {
            throw new IOException("Invalid Nara language model header");
        }
        byte[] encoded = new byte[headerSize];
        data.get(encoded);
        int first = data.position();
        JSONObject manifest = new JSONObject(new String(encoded, StandardCharsets.UTF_8));
        JSONArray vocab = manifest.getJSONArray("vocab");
        JSONArray blocks = manifest.getJSONArray("blocks");
        if (manifest.getInt("keyWidth") != 1 || vocab.length() > 256 || blocks.length() != ORDER) {
            throw new IOException("Unsupported Nara language model format");
        }
        for (int i = 0; i < vocab.length(); i++) {
            dictionary.put(vocab.getString(i), i);
        }
        if (!dictionary.containsKey("<s>") || !dictionary.containsKey("<unk>")
                || !dictionary.containsKey("▁")) {
            throw new IOException("Missing Nara language model tokens");
        }
        unknown = dictionary.get("<unk>");
        wordBoundary = dictionary.get("▁");
        // Nara's ARPA tables encode word starts with SentencePiece '▁' rather than '<s>'.
        initial = (1L << 8) | wordBoundary;
        Arrays.fill(cacheKeys, Long.MIN_VALUE);
        for (int order = 1; order <= ORDER; order++) {
            JSONObject block = blocks.getJSONObject(order - 1);
            long offset = first + block.getLong("offset");
            int count = block.getInt("count");
            if (offset < first || count < 0 || offset + (long) count * (order + 8) > data.limit()) {
                throw new IOException("Invalid Nara language model table");
            }
            offsets[order] = (int) offset;
            counts[order] = count;
        }
    }

    boolean hasToken(String token) {
        String key = " ".equals(token) ? "▁" : token;
        return dictionary.containsKey(key);
    }

    int tokenId(String token) {
        String key = " ".equals(token) ? "▁" : token;
        Integer id = dictionary.get(key);
        return id != null ? id : unknown;
    }

    long append(long state, int id) {
        return (state << 8) | id;
    }

    long retainHistory(long extended) {
        return extended >= (HISTORY_START << 8)
            ? HISTORY_START | (extended & (HISTORY_START - 1)) : extended;
    }

    double score(long extended) {
        int order = (63 - Long.numberOfLeadingZeros(extended)) / 8;
        double backoff = 0;
        for (; order > 0; order--) {
            long probability = lookup(extended, order);
            if (probability != ABSENT) {
                return backoff + Float.intBitsToFloat((int) probability);
            }
            if (order > 1) {
                long context = lookup(extended >>> 8, order - 1);
                if (context != ABSENT) {
                    backoff += Float.intBitsToFloat((int) (context >>> 32));
                }
            }
        }
        throw new IllegalStateException("Missing Nara unigram");
    }

    private long lookup(long value, int order) {
        long marker = 1L << (order * 8);
        long key = value & (marker - 1);
        long cacheKey = key | marker;
        int slot = mix(cacheKey) & CACHE_MASK;
        if (cacheKeys[slot] == cacheKey) {
            return cacheValues[slot];
        }
        int low = 0;
        int high = counts[order];
        long result = ABSENT;
        while (low < high) {
            int middle = (low + high) >>> 1;
            int entry = offsets[order] + middle * (order + 8);
            long candidate = Long.reverseBytes(data.getLong(entry)) >>> ((8 - order) * 8);
            if (candidate < key) {
                low = middle + 1;
            } else if (candidate > key) {
                high = middle;
            } else {
                result = data.getLong(entry + order);
                break;
            }
        }
        cacheKeys[slot] = cacheKey;
        cacheValues[slot] = result;
        return result;
    }

    private static int mix(long z) {
        z = (z ^ (z >>> 30)) * 0xbf58476d1ce4e5b9L;
        z = (z ^ (z >>> 27)) * 0x94d049bb133111ebL;
        return (int) (z ^ (z >>> 31));
    }
}
