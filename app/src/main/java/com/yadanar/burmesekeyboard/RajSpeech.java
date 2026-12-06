package com.yadanar.burmesekeyboard;

import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.util.Locale;

/** JNI bridge to llama.cpp + mtmd running Raj-0.6B (Qwen3-ASR Burmese + English code-switching). */
final class RajSpeech implements AutoCloseable {
    private static final String TAG = "BurmeseDictation";
    private static volatile Boolean cpuSupported;
    private static volatile Boolean libraryLoaded;

    private long handle;
    private final int threads;

    static final class CancelToken implements AutoCloseable {
        private long ptr;

        CancelToken() {
            ptr = ensureLibrary() ? nativeAllocCancel() : 0L;
        }

        void cancel() {
            if (ptr != 0L) {
                nativeCancel(ptr);
            }
        }

        @Override
        public void close() {
            if (ptr != 0L) {
                nativeFreeCancel(ptr);
                ptr = 0L;
            }
        }
    }

    RajSpeech(File modelDir) throws IOException {
        if (!isCpuSupported()) {
            throw new IOException("Raj-0.6B requires ARM64 dotprod CPU support");
        }
        if (!ensureLibrary()) {
            throw new IOException("Could not load rajruntime native library");
        }
        File model = new File(modelDir, RajAssets.MODEL_FILE);
        File projector = new File(modelDir, RajAssets.PROJECTOR_FILE);
        if (!RajAssets.isDirectoryReady(modelDir)) {
            throw new IOException("Raj-0.6B weights are incomplete");
        }
        int cores = Runtime.getRuntime().availableProcessors();
        this.threads = Math.min(6, Math.max(4, cores / 2));
        this.handle = nativeOpen(model.getAbsolutePath(), projector.getAbsolutePath(), this.threads);
        if (this.handle == 0L) {
            throw new IOException("Failed to initialize Raj-0.6B");
        }
    }

    String transcribe(short[] pcm, CancelToken token) throws IOException {
        if (handle == 0L || pcm == null || pcm.length == 0) {
            return "";
        }
        // Raj/Qwen3-ASR expects linear normalized PCM in [-1.0, 1.0], matching AVAudioPCMBuffer.
        float[] audio = new float[pcm.length];
        for (int i = 0; i < pcm.length; i++) {
            audio[i] = pcm[i] / 32768.0f;
        }
        long cancelPtr = token != null ? token.ptr : 0L;
        String raw = nativeTranscribe(handle, audio, threads, cancelPtr);
        if (raw == null) {
            return "";
        }
        int tag = raw.indexOf("<asr_text>");
        String body = tag >= 0 ? raw.substring(tag + "<asr_text>".length()) : raw;
        return body.trim();
    }

    @Override
    public void close() {
        if (handle != 0L) {
            nativeClose(handle);
            handle = 0L;
        }
    }

    static boolean isCpuSupported() {
        if (cpuSupported != null) {
            return cpuSupported;
        }
        boolean supported = false;
        try (BufferedReader reader = new BufferedReader(new FileReader("/proc/cpuinfo"))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String lower = line.toLowerCase(Locale.ROOT);
                if (lower.startsWith("features") && lower.contains("asimddp")) {
                    supported = true;
                    break;
                }
            }
        } catch (IOException error) {
            Log.w(TAG, "Cannot inspect /proc/cpuinfo for dotprod", error);
        }
        cpuSupported = supported;
        return supported;
    }

    private static boolean ensureLibrary() {
        if (libraryLoaded != null) {
            return libraryLoaded;
        }
        try {
            System.loadLibrary("rajruntime");
            libraryLoaded = true;
        } catch (UnsatisfiedLinkError error) {
            Log.w(TAG, "librajruntime.so unavailable", error);
            libraryLoaded = false;
        }
        return libraryLoaded;
    }

    private static native long nativeOpen(String modelPath, String projectorPath, int threads) throws IOException;
    private static native void nativeClose(long handle);
    private static native long nativeAllocCancel();
    private static native void nativeCancel(long cancelPtr);
    private static native void nativeFreeCancel(long cancelPtr);
    private static native String nativeTranscribe(long handle, float[] pcm, int threads, long cancelPtr) throws IOException;
}
