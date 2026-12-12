package com.lijesh.remotezip;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Environment;

import org.json.JSONArray;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.CRC32;

public class SettingsStore {
    private static final String PREFS_NAME = "remote_zip_settings";
    private static final String KEY_BASE_DIR = "base_dir";
    private static final String KEY_LAST_URL = "last_url";
    private static final String KEY_LAST_FOLDER = "last_folder";
    private static final String KEY_PREV_SELECTION = "previous_selection";
    private static final String KEY_PREV_FINGERPRINT = "previous_archive_fingerprint";
    private static final Pattern CHUNK_PATTERN = Pattern.compile("(\\d{12})\\.(part|tmp)");

    private final SharedPreferences prefs;

    public SettingsStore(Context context) {
        this.prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public static File getDefaultBaseDir() {
        File downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        return new File(new File(downloads, "ADM"), "ZIP Episodes");
    }

    public File getBaseDir() {
        String saved = prefs.getString(KEY_BASE_DIR, "");
        if (saved != null && !saved.trim().isEmpty()) {
            return new File(saved.trim());
        }
        return getDefaultBaseDir();
    }

    public void saveBaseDir(File dir) {
        if (dir != null) {
            prefs.edit().putString(KEY_BASE_DIR, dir.getAbsolutePath()).apply();
        }
    }

    public String getLastUrl() {
        return prefs.getString(KEY_LAST_URL, "");
    }

    public void saveLastUrl(String url) {
        prefs.edit().putString(KEY_LAST_URL, url != null ? url.trim() : "").apply();
    }

    public static String sanitizeFolderName(String raw) {
        if (raw == null) return "";
        String cleaned = raw.replaceAll("[^A-Za-z0-9._ -]+", "_");
        return cleaned.replaceAll("^[ ._]+|[ ._]+$", "");
    }

    public String getLastFolder() {
        return sanitizeFolderName(prefs.getString(KEY_LAST_FOLDER, ""));
    }

    public void saveLastFolder(String folder) {
        prefs.edit().putString(KEY_LAST_FOLDER, sanitizeFolderName(folder)).apply();
    }

    public File resolveOutputDir(String subFolder) {
        File base = getBaseDir();
        String cleanSub = sanitizeFolderName(subFolder);
        return cleanSub.isEmpty() ? base : new File(base, cleanSub);
    }

    public String getPreviousFingerprint() {
        return prefs.getString(KEY_PREV_FINGERPRINT, "");
    }

    public Set<String> getPreviousSelection(String currentFingerprint) {
        Set<String> result = new HashSet<>();
        if (currentFingerprint == null || !currentFingerprint.equals(getPreviousFingerprint())) {
            return result;
        }
        String raw = prefs.getString(KEY_PREV_SELECTION, "[]");
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                result.add(arr.getString(i));
            }
        } catch (Exception ignored) {
        }
        return result;
    }

    public void saveSelection(String url, String subFolder, String fingerprint, List<ZipEntryInfo> selected) {
        JSONArray arr = new JSONArray();
        for (ZipEntryInfo info : selected) {
            arr.put(info.entryKey);
        }
        prefs.edit()
                .putString(KEY_LAST_URL, url != null ? url.trim() : "")
                .putString(KEY_LAST_FOLDER, sanitizeFolderName(subFolder))
                .putString(KEY_PREV_FINGERPRINT, fingerprint)
                .putString(KEY_PREV_SELECTION, arr.toString())
                .apply();
    }

    public static long crc32File(File file) throws IOException {
        CRC32 crc = new CRC32();
        byte[] buf = new byte[4 * 1024 * 1024];
        try (FileInputStream fis = new FileInputStream(file)) {
            int read;
            while ((read = fis.read(buf)) != -1) {
                crc.update(buf, 0, read);
            }
        }
        return crc.getValue() & 0xFFFFFFFFL;
    }

    public static boolean isValidFile(File file, ZipEntryInfo info) {
        if (!file.isFile() || file.length() != info.fileSize) return false;
        try {
            return crc32File(file) == info.crc;
        } catch (IOException e) {
            return false;
        }
    }

    public static void scanLocalStatus(File destDir, List<ZipEntryInfo> entries) {
        for (ZipEntryInfo item : entries) {
            File target = new File(destDir, item.baseName);
            if (isValidFile(target, item)) {
                item.localStatus = "COMPLETED ✓";
                continue;
            }
            long payloadSize = (item.compressType == 8) ? item.compressSize : item.fileSize;
            File tempDir = item.getTempDir(destDir);
            long savedBytes = 0;
            if (tempDir.isDirectory()) {
                File[] files = tempDir.listFiles();
                if (files != null) {
                    Map<Long, File[]> byOffset = new HashMap<>();
                    for (File f : files) {
                        if (!f.isFile()) continue;
                        Matcher m = CHUNK_PATTERN.matcher(f.getName());
                        if (m.matches()) {
                            long offset = Long.parseLong(m.group(1));
                            if (offset >= 0 && offset < payloadSize) {
                                File[] pair = byOffset.computeIfAbsent(offset, k -> new File[2]);
                                if ("part".equals(m.group(2))) pair[0] = f;
                                else pair[1] = f;
                            }
                        }
                    }
                    for (Map.Entry<Long, File[]> e : byOffset.entrySet()) {
                        long expected = Math.min(ZipDownloadEngine.PART_SIZE, payloadSize - e.getKey());
                        File part = e.getValue()[0];
                        File tmp = e.getValue()[1];
                        if (part != null && part.length() == expected) {
                            savedBytes += expected;
                        } else if (tmp != null) {
                            savedBytes += Math.min(tmp.length(), expected);
                        } else if (part != null) {
                            savedBytes += Math.min(part.length(), expected);
                        }
                    }
                }
            }
            if (savedBytes > 0) {
                int pct = (int) Math.min(100, (savedBytes * 100L) / Math.max(1L, payloadSize));
                item.localStatus = String.format(Locale.US, "PARTIAL (~%d%%)", pct);
            } else {
                item.localStatus = "NOT STARTED";
            }
        }
    }
}
