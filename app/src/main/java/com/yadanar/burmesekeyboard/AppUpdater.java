package com.yadanar.burmesekeyboard;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.function.BooleanSupplier;

/**
 * Checks GitHub Releases (targetmathematics01/burmese-voice-keyboard) for newer APK versions,
 * downloads with Range resume + size/ZIP header verification, and launches the Android installer.
 */
final class AppUpdater {
    private static final String LATEST_RELEASE_API =
        "https://api.github.com/repos/targetmathematics01/burmese-voice-keyboard/releases/latest";
    private static final String ASSET_NAME = "Burmese-Voice-Keyboard.apk";

    interface ProgressListener {
        void onProgress(long downloadedBytes, long totalBytes);
    }

    static final class ReleaseInfo {
        final String tagName;
        final String version;
        final String notes;
        final String downloadUrl;
        final long sizeBytes;
        final boolean newer;

        ReleaseInfo(String tagName, String version, String notes,
                    String downloadUrl, long sizeBytes, boolean newer) {
            this.tagName = tagName;
            this.version = version;
            this.notes = notes;
            this.downloadUrl = downloadUrl;
            this.sizeBytes = sizeBytes;
            this.newer = newer;
        }
    }

    private AppUpdater() {}

    static String installedVersionName(Context context) {
        try {
            PackageInfo info = context.getPackageManager()
                .getPackageInfo(context.getPackageName(), 0);
            return info.versionName != null ? info.versionName : "0.0.0";
        } catch (PackageManager.NameNotFoundException e) {
            return "0.0.0";
        }
    }

    static ReleaseInfo checkLatest(Context context) throws IOException {
        String current = installedVersionName(context);
        HttpURLConnection conn = openConnection(LATEST_RELEASE_API, 0L, 0, true);
        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IOException("GitHub API HTTP " + code);
            }
            String jsonText;
            try (InputStream in = new BufferedInputStream(conn.getInputStream(), 16_384)) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) != -1) {
                    out.write(buf, 0, n);
                }
                jsonText = new String(out.toByteArray(), StandardCharsets.UTF_8);
            }
            JSONObject root = new JSONObject(jsonText);
            String tag = root.optString("tag_name", "").trim();
            String remoteVer = cleanVersion(tag);
            if (remoteVer.isEmpty()) {
                throw new IOException("Invalid release tag");
            }
            String body = root.optString("body", "").trim();
            JSONArray assets = root.optJSONArray("assets");
            String url = null;
            long size = 0L;
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject asset = assets.optJSONObject(i);
                    if (asset == null) {
                        continue;
                    }
                    String name = asset.optString("name", "");
                    if (ASSET_NAME.equals(name) || (url == null && name.endsWith(".apk"))) {
                        url = asset.optString("browser_download_url", "");
                        size = asset.optLong("size", 0L);
                        if (ASSET_NAME.equals(name)) {
                            break;
                        }
                    }
                }
            }
            if (url == null || url.isEmpty()) {
                throw new IOException("No APK asset in release " + tag);
            }
            boolean newer = compareVersions(remoteVer, cleanVersion(current)) > 0;
            return new ReleaseInfo(tag, remoteVer, body, url, size, newer);
        } catch (JSONException e) {
            throw new IOException("Malformed GitHub release JSON", e);
        } finally {
            conn.disconnect();
        }
    }

    static File cachedApkFor(Context context, ReleaseInfo release) {
        File dir = UpdateApkProvider.updatesDir(context);
        String safeVer = release.version.replaceAll("[^0-9A-Za-z._-]", "_");
        File target = new File(dir, "Burmese-Voice-Keyboard-" + safeVer + ".apk");
        if (target.isFile() && isValidApkFile(target, release.sizeBytes)) {
            return target;
        }
        return null;
    }

    static File downloadApk(Context context, ReleaseInfo release,
                            BooleanSupplier cancelled, ProgressListener listener) throws IOException {
        File dir = UpdateApkProvider.updatesDir(context);
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("Cannot create update cache directory");
        }
        String safeVer = release.version.replaceAll("[^0-9A-Za-z._-]", "_");
        String finalName = "Burmese-Voice-Keyboard-" + safeVer + ".apk";
        File dest = new File(dir, finalName);

        // Clean stale APKs from older versions first so cache never bloats.
        File[] oldFiles = dir.listFiles();
        if (oldFiles != null) {
            for (File f : oldFiles) {
                String n = f.getName();
                if (!n.equals(finalName) && !n.equals(finalName + ".part")) {
                    f.delete();
                }
            }
        }

        if (dest.isFile() && isValidApkFile(dest, release.sizeBytes)) {
            if (listener != null) {
                listener.onProgress(dest.length(), dest.length());
            }
            return dest;
        }

        File part = new File(dir, finalName + ".part");
        long expected = release.sizeBytes;
        long existing = (part.isFile() && (expected <= 0 || part.length() < expected))
            ? part.length() : 0L;
        if (existing == 0L && part.exists()) {
            part.delete();
        }

        HttpURLConnection conn = openConnection(release.downloadUrl, existing, 0, false);
        try {
            int code = conn.getResponseCode();
            if (code == 416 || (existing > 0 && code != HttpURLConnection.HTTP_PARTIAL)) {
                conn.disconnect();
                if (part.exists()) {
                    part.delete();
                }
                existing = 0L;
                conn = openConnection(release.downloadUrl, 0L, 0, false);
                code = conn.getResponseCode();
            }
            if (code < 200 || code >= 300) {
                throw new IOException("HTTP " + code + " downloading APK");
            }

            long contentLen = conn.getContentLengthLong();
            long total = expected > 0 ? expected
                : (contentLen > 0 ? existing + contentLen : 0L);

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
                    if (listener != null && (downloaded - lastUi >= 262_144L || downloaded == total)) {
                        lastUi = downloaded;
                        listener.onProgress(downloaded, total);
                    }
                }
                out.getFD().sync();
            }
        } finally {
            conn.disconnect();
        }

        if (!isValidApkFile(part, expected)) {
            part.delete();
            throw new IOException("Downloaded APK failed integrity check");
        }
        if (dest.exists() && !dest.delete()) {
            throw new IOException("Cannot replace cached update APK");
        }
        if (!part.renameTo(dest)) {
            throw new IOException("Cannot finalize update APK");
        }
        if (listener != null) {
            listener.onProgress(dest.length(), dest.length());
        }
        return dest;
    }

    static Intent createInstallIntent(File apkFile) {
        Intent install = new Intent(Intent.ACTION_VIEW);
        install.setDataAndType(UpdateApkProvider.uriForFile(apkFile),
            "application/vnd.android.package-archive");
        install.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        return install;
    }

    static String formatSizeMb(long bytes) {
        if (bytes <= 0) {
            return "";
        }
        return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
    }

    static String cleanVersion(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim();
        int idx = 0;
        while (idx < s.length() && !Character.isDigit(s.charAt(idx))) {
            idx++;
        }
        return idx < s.length() ? s.substring(idx) : "";
    }

    static int compareVersions(String a, String b) {
        String[] pa = a.split("[^0-9]+");
        String[] pb = b.split("[^0-9]+");
        int max = Math.max(pa.length, pb.length);
        for (int i = 0; i < max; i++) {
            int va = (i < pa.length && !pa[i].isEmpty()) ? parsePart(pa[i]) : 0;
            int vb = (i < pb.length && !pb[i].isEmpty()) ? parsePart(pb[i]) : 0;
            if (va != vb) {
                return Integer.compare(va, vb);
            }
        }
        return 0;
    }

    private static int parsePart(String digits) {
        try {
            return Integer.parseInt(digits);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static boolean isValidApkFile(File file, long expectedBytes) {
        if (file == null || !file.isFile() || file.length() < 1024L) {
            return false;
        }
        if (expectedBytes > 0 && file.length() != expectedBytes) {
            return false;
        }
        byte[] header = new byte[4];
        try (FileInputStream in = new FileInputStream(file)) {
            if (in.read(header) != 4) {
                return false;
            }
        } catch (IOException e) {
            return false;
        }
        // ZIP / APK local file header magic: PK\x03\x04
        return header[0] == 0x50 && header[1] == 0x4B && header[2] == 0x03 && header[3] == 0x04;
    }

    private static HttpURLConnection openConnection(String urlStr, long rangeStart,
                                                    int redirects, boolean jsonApi) throws IOException {
        if (redirects > 6) {
            throw new IOException("Too many redirects");
        }
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setInstanceFollowRedirects(false);
        conn.setConnectTimeout(15_000);
        conn.setReadTimeout(30_000);
        conn.setRequestProperty("User-Agent", "BurmeseVoiceKeyboard-Updater");
        if (jsonApi) {
            conn.setRequestProperty("Accept", "application/vnd.github+json");
        }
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
            return openConnection(new URL(new URL(urlStr), location).toString(),
                rangeStart, redirects + 1, false);
        }
        return conn;
    }
}
