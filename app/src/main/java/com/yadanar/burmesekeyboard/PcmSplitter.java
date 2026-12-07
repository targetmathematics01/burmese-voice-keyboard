package com.yadanar.burmesekeyboard;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Splits long 16 kHz PCM at its quietest moments so slow offline models only see short pieces. */
final class PcmSplitter {
    private static final int RATE = 16_000;
    private static final int WINDOW = RATE / 10; // 100 ms energy window
    private static final int HOP = RATE / 50; // 20 ms search step

    private PcmSplitter() {}

    /**
     * Returns pieces of at most {@code maxSec}, each cut inside the [minSec, maxSec] window at the
     * point with the lowest 100 ms energy (a pause between words), never mid-word when avoidable.
     */
    static List<short[]> split(short[] pcm, float minSec, float maxSec) {
        List<short[]> out = new ArrayList<>();
        if (pcm == null || pcm.length == 0) {
            return out;
        }
        int minLen = (int) (minSec * RATE);
        int maxLen = (int) (maxSec * RATE);
        int start = 0;
        while (pcm.length - start > maxLen) {
            int from = start + minLen;
            int to = Math.min(pcm.length - WINDOW, start + maxLen - WINDOW);
            int bestCut = start + maxLen;
            double bestEnergy = Double.MAX_VALUE;
            for (int pos = from; pos <= to; pos += HOP) {
                double energy = 0;
                for (int i = pos; i < pos + WINDOW; i++) {
                    double s = pcm[i];
                    energy += s * s;
                }
                if (energy < bestEnergy) {
                    bestEnergy = energy;
                    bestCut = pos + WINDOW / 2;
                }
            }
            out.add(Arrays.copyOfRange(pcm, start, bestCut));
            start = bestCut;
        }
        // Avoid a tiny trailing crumb: merge a < 1.2 s tail into the previous piece.
        if (!out.isEmpty() && pcm.length - start < (int) (1.2f * RATE)) {
            short[] last = out.remove(out.size() - 1);
            int lastStart = start - last.length;
            out.add(Arrays.copyOfRange(pcm, lastStart, pcm.length));
        } else {
            out.add(Arrays.copyOfRange(pcm, start, pcm.length));
        }
        return out;
    }
}
