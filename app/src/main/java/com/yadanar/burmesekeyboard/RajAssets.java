package com.yadanar.burmesekeyboard;

import android.content.Context;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.function.BooleanSupplier;

/** Manages optional offline Raj-0.6B (Qwen3-ASR Burmese+English) GGUF files on device storage. */
final class RajAssets {
    static final String MODEL_FILE = "Raj-0.6B-Q8_0.gguf";
    static final String PROJECTOR_FILE = "mmproj-Raj-0.6B-Q8_0.gguf";
    static final long MODEL_BYTES = 639_442_816L;
    static final long PROJECTOR_BYTES = 207_941_216L;
    static final long TOTAL_BYTES = MODEL_BYTES + PROJECTOR_BYTES;

    private static final String MODEL_SHA256 =
        "eb8b09623dcd0e6d135c7f119e8504b66edbeeacd5f961c014ac76974fc3b70a";
    private static final String PROJECTOR_SHA256 =
        "a940a9645e849d1456c0c6e6297e902907794d8422014759f3d28593904fcab9";

    private static final String BASE_URL =
        "https://huggingface.co/aungzaythant/Raj-0.6B/resolve/0cfeee59d7d9145aef1669d3691145dd39418d29/gguf/";

    interface ProgressListener {
        void onProgress(long downloadedBytes, long totalBytes);
    }

    private RajAssets() {}

    static File findReadyDirectory(Context context) {
        File ext = context.getExternalFilesDir("raj");
        if (isDirectoryReady(ext)) {
            return ext;
        }
        File internal = new File(context.getFilesDir(), "raj");
        if (isDirectoryReady(internal)) {
            return internal;
        }
        return null;
    }

    static boolean isDirectoryReady(File dir) {
        if (dir == null || !dir.isDirectory()) {
            return false;
        }
        File model = new File(dir, MODEL_FILE);
        File proj = new File(dir, PROJECTOR_FILE);
        return model.isFile() && model.length() == MODEL_BYTES
            && proj.isFile() && proj.length() == PROJECTOR_BYTES;
    }

    static File targetDirectory(Context context) {
        File internal = new File(context.getFilesDir(), "raj");
        if (internal.exists() || internal.mkdirs()) {
            return internal;
        }
        File ext = context.getExternalFilesDir("raj");
        if (ext != null && (ext.exists() || ext.mkdirs())) {
            return ext;
        }
        return internal;
    }

    static void downloadAndVerify(Context context, BooleanSupplier cancelled, ProgressListener listener)
            throws IOException {
        File dir = targetDirectory(context);
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("Cannot create Raj storage folder");
        }
        downloadOne(new File(dir, PROJECTOR_FILE), PROJECTOR_FILE, PROJECTOR_BYTES, PROJECTOR_SHA256,
            0L, cancelled, listener);
        downloadOne(new File(dir, MODEL_FILE), MODEL_FILE, MODEL_BYTES, MODEL_SHA256,
            PROJECTOR_BYTES, cancelled, listener);
    }

    private static void downloadOne(File dest, String remoteName, long expectedBytes, String expectedSha256,
                                    long baseCompleted, BooleanSupplier cancelled, ProgressListener listener)
            throws IOException {
        if (dest.isFile() && dest.length() == expectedBytes && sha256(dest).equals(expectedSha256)) {
            if (listener != null) {
                listener.onProgress(baseCompleted + expectedBytes, TOTAL_BYTES);
            }
            return;
        }

        File part = new File(dest.getParentFile(), remoteName + ".part");
        long existing = part.isFile() && part.length() < expectedBytes ? part.length() : 0L;
        HttpURLConnection conn = openConnection(BASE_URL + remoteName, existing, 0);
        try {
            int code = conn.getResponseCode();
            if (code == 416 || (existing > 0 && code != HttpURLConnection.HTTP_PARTIAL)) {
                conn.disconnect();
                if (part.exists()) {
                    part.delete();
                }
                existing = 0L;
                conn = openConnection(BASE_URL + remoteName, 0L, 0);
                code = conn.getResponseCode();
            }
            if (code < 200 || code >= 300) {
                throw new IOException("HTTP " + code + " downloading " + remoteName);
            }

            try (InputStream in = new BufferedInputStream(conn.getInputStream(), 65_536);
                 FileOutputStream out = new FileOutputStream(part, existing > 0)) {
                byte[] buf = new byte[65_536];
                long downloaded = existing;
                long lastUi = 0L;
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (cancelled.getAsBoolean()) {
                        throw new IOException("Cancelled");
                    }
                    out.write(buf, 0, n);
                    downloaded += n;
                    long now = System.currentTimeMillis();
                    if (listener != null && now - lastUi >= 200L) {
                        lastUi = now;
                        listener.onProgress(baseCompleted + Math.min(expectedBytes, downloaded), TOTAL_BYTES);
                    }
                }
            }
        } finally {
            conn.disconnect();
        }

        if (part.length() != expectedBytes || !sha256(part).equals(expectedSha256)) {
            part.delete();
            throw new IOException("Checksum verification failed for " + remoteName);
        }
        if (dest.exists()) {
            dest.delete();
        }
        if (!part.renameTo(dest)) {
            throw new IOException("Cannot finalize " + remoteName);
        }
        if (listener != null) {
            listener.onProgress(baseCompleted + expectedBytes, TOTAL_BYTES);
        }
    }

    private static HttpURLConnection openConnection(String urlStr, long rangeStart, int redirects)
            throws IOException {
        if (redirects > 5) {
            throw new IOException("Too many redirects");
        }
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setInstanceFollowRedirects(false);
        conn.setConnectTimeout(15_000);
        conn.setReadTimeout(30_000);
        if (rangeStart > 0) {
            conn.setRequestProperty("Range", "bytes=" + rangeStart + "-");
        }
        int code = conn.getResponseCode();
        if (code == HttpURLConnection.HTTP_MOVED_PERM
                || code == HttpURLConnection.HTTP_MOVED_TEMP
                || code == HttpURLConnection.HTTP_SEE_OTHER
                || code == 307 || code == 308) {
            String location = conn.getHeaderField("Location");
            conn.disconnect();
            if (location == null || location.isEmpty()) {
                throw new IOException("Redirect without Location");
            }
            return openConnection(new URL(new URL(urlStr), location).toString(), rangeStart, redirects + 1);
        }
        return conn;
    }

    private static String sha256(File file) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            try (InputStream in = new BufferedInputStream(new FileInputStream(file), 65_536)) {
                byte[] buf = new byte[65_536];
                int n;
                while ((n = in.read(buf)) != -1) {
                    md.update(buf, 0, n);
                }
            }
            byte[] digest = md.digest();
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(String.format(Locale.ROOT, "%02x", b & 0xff));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException error) {
            throw new IOException("SHA-256 unavailable", error);
        }
    }
}
