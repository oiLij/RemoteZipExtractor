package com.lijesh.remotezip;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Environment;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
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
    private static final String KEY_WORKERS = "workers";
    private static final String KEY_CHUNK_SIZE_MB = "chunk_size_mb";
    private static final String KEY_RECENT_COMPLETED = "recent_completed_files";
    private static final String KEY_PARTIAL_FILE = "latest_partial_file";
    private static final String KEY_SAVED_SESSIONS = "saved_zip_sessions";
    private static final String KEY_ARCHIVE_HISTORY_PREFIX = "archive_history_";
    private static final Pattern CHUNK_PATTERN = Pattern.compile("(\\d{12})\\.(part|tmp)");

    public static class RecentItem {
        public final String name;
        public final long size;
        public final String folder;

        public RecentItem(String name, long size, String folder) {
            this.name = name;
            this.size = size;
            this.folder = folder;
        }
    }

    public static class PartialItem {
        public final String name;
        public final long savedBytes;
        public final long totalBytes;
        public final String folder;

        public PartialItem(String name, long savedBytes, long totalBytes, String folder) {
            this.name = name;
            this.savedBytes = savedBytes;
            this.totalBytes = totalBytes;
            this.folder = folder;
        }
    }

    public static class SavedSession {
        public final String title;
        public final String url;
        public final String baseDir;
        public final String subFolder;
        public final long archiveSize;
        public final int fileCount;
        public final String fingerprint;
        public final String lastCompletedName;
        public final String partialName;
        public final int partialPct;

        public SavedSession(String title, String url, String baseDir, String subFolder,
                            long archiveSize, int fileCount, String fingerprint,
                            String lastCompletedName, String partialName, int partialPct) {
            this.title = title;
            this.url = url;
            this.baseDir = baseDir;
            this.subFolder = subFolder;
            this.archiveSize = archiveSize;
            this.fileCount = fileCount;
            this.fingerprint = fingerprint;
            this.lastCompletedName = lastCompletedName;
            this.partialName = partialName;
            this.partialPct = partialPct;
        }
    }

    public static class ArchiveHistory {
        public final Set<String> completedBaseNames;
        public final String lastCompletedName;

        public ArchiveHistory(Set<String> completedBaseNames, String lastCompletedName) {
            this.completedBaseNames = completedBaseNames;
            this.lastCompletedName = lastCompletedName;
        }
    }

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

    public int getWorkers() {
        int w = prefs.getInt(KEY_WORKERS, ZipDownloadEngine.DEFAULT_WORKERS);
        return Math.max(1, Math.min(12, w));
    }

    public void saveWorkers(int workers) {
        int clamped = Math.max(1, Math.min(12, workers));
        prefs.edit().putInt(KEY_WORKERS, clamped).apply();
    }

    public int getChunkSizeMb() {
        int mb = prefs.getInt(KEY_CHUNK_SIZE_MB, 64);
        if (mb == 16 || mb == 32 || mb == 64 || mb == 128) return mb;
        return 64;
    }

    public void saveChunkSizeMb(int mb) {
        int valid = (mb == 16 || mb == 32 || mb == 64 || mb == 128) ? mb : 64;
        prefs.edit().putInt(KEY_CHUNK_SIZE_MB, valid).apply();
    }

    public long getChunkSizeBytes() {
        return getChunkSizeMb() * 1024L * 1024L;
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

    public void saveCurrentFingerprint(String fingerprint) {
        if (fingerprint != null && !fingerprint.isEmpty()) {
            prefs.edit().putString(KEY_PREV_FINGERPRINT, fingerprint).apply();
        }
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

    public void recordArchiveCompleted(String fingerprint, String baseName) {
        if (fingerprint == null || fingerprint.isEmpty() || baseName == null || baseName.trim().isEmpty()) {
            return;
        }
        String cleanName = baseName.trim();
        ArchiveHistory current = getArchiveHistory(fingerprint);
        Set<String> names = new HashSet<>(current.completedBaseNames);
        names.add(cleanName.toLowerCase(Locale.ROOT));

        try {
            JSONObject obj = new JSONObject();
            JSONArray arr = new JSONArray();
            for (String n : names) arr.put(n);
            obj.put("names", arr);
            obj.put("last", cleanName);
            prefs.edit().putString(KEY_ARCHIVE_HISTORY_PREFIX + fingerprint, obj.toString()).apply();
        } catch (Exception ignored) {
        }
        updateSessionProgress(fingerprint, cleanName, "", 0);
    }

    public ArchiveHistory getArchiveHistory(String fingerprint) {
        Set<String> names = new HashSet<>();
        String last = "";
        if (fingerprint == null || fingerprint.isEmpty()) {
            return new ArchiveHistory(names, last);
        }
        String raw = prefs.getString(KEY_ARCHIVE_HISTORY_PREFIX + fingerprint, "");
        if (!raw.isEmpty()) {
            try {
                JSONObject obj = new JSONObject(raw);
                JSONArray arr = obj.optJSONArray("names");
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        names.add(arr.getString(i).toLowerCase(Locale.ROOT));
                    }
                }
                last = obj.optString("last", "");
            } catch (Exception ignored) {
            }
        }
        return new ArchiveHistory(names, last);
    }

    public void updateSessionProgress(String fingerprint, String lastCompletedName, String partialName, int partialPct) {
        if (fingerprint == null || fingerprint.isEmpty()) return;
        List<SavedSession> existing = getSavedSessions();
        boolean changed = false;
        List<SavedSession> updated = new ArrayList<>();
        for (SavedSession s : existing) {
            if (fingerprint.equals(s.fingerprint)) {
                String newLast = (lastCompletedName != null && !lastCompletedName.isEmpty())
                        ? lastCompletedName : s.lastCompletedName;
                String newPartial = (partialName != null) ? partialName : s.partialName;
                int newPct = (partialName != null) ? partialPct : s.partialPct;
                if (lastCompletedName != null && !lastCompletedName.isEmpty()
                        && lastCompletedName.equalsIgnoreCase(newPartial)) {
                    newPartial = "";
                    newPct = 0;
                }
                updated.add(new SavedSession(
                        s.title, s.url, s.baseDir, s.subFolder,
                        s.archiveSize, s.fileCount, s.fingerprint,
                        newLast, newPartial, newPct
                ));
                changed = true;
            } else {
                updated.add(s);
            }
        }
        if (changed) {
            writeSavedSessions(updated);
        }
    }

    public void addSavedSession(String title, String url, String baseDir, String subFolder,
                                long archiveSize, int fileCount, String fingerprint) {
        if (url == null || url.trim().isEmpty()) return;
        String cleanTitle = (title != null && !title.trim().isEmpty()) ? title.trim() : "Remote ZIP";
        List<SavedSession> existing = getSavedSessions();

        String prevLast = "";
        String prevPartial = "";
        int prevPct = 0;
        for (SavedSession s : existing) {
            boolean sameFp = fingerprint != null && !fingerprint.isEmpty() && fingerprint.equals(s.fingerprint);
            boolean sameUrl = url.trim().equals(s.url);
            if (sameFp || sameUrl) {
                prevLast = s.lastCompletedName;
                prevPartial = s.partialName;
                prevPct = s.partialPct;
                break;
            }
        }
        if (prevLast.isEmpty() && fingerprint != null && !fingerprint.isEmpty()) {
            prevLast = getArchiveHistory(fingerprint).lastCompletedName;
        }

        List<SavedSession> updated = new ArrayList<>();
        updated.add(new SavedSession(
                cleanTitle,
                url.trim(),
                baseDir != null ? baseDir : getBaseDir().getAbsolutePath(),
                sanitizeFolderName(subFolder),
                archiveSize,
                fileCount,
                fingerprint != null ? fingerprint : "",
                prevLast,
                prevPartial,
                prevPct
        ));
        for (SavedSession s : existing) {
            boolean sameFp = fingerprint != null && !fingerprint.isEmpty() && fingerprint.equals(s.fingerprint);
            boolean sameUrl = url.trim().equals(s.url);
            if (!sameFp && !sameUrl) {
                updated.add(s);
            }
            if (updated.size() >= 5) break;
        }
        writeSavedSessions(updated);
    }

    public void removeSavedSession(int index) {
        List<SavedSession> existing = getSavedSessions();
        if (index >= 0 && index < existing.size()) {
            existing.remove(index);
            writeSavedSessions(existing);
        }
    }

    private void writeSavedSessions(List<SavedSession> sessions) {
        JSONArray arr = new JSONArray();
        for (SavedSession s : sessions) {
            try {
                JSONObject obj = new JSONObject();
                obj.put("title", s.title);
                obj.put("url", s.url);
                obj.put("baseDir", s.baseDir);
                obj.put("subFolder", s.subFolder);
                obj.put("archiveSize", s.archiveSize);
                obj.put("fileCount", s.fileCount);
                obj.put("fingerprint", s.fingerprint);
                obj.put("lastCompletedName", s.lastCompletedName);
                obj.put("partialName", s.partialName);
                obj.put("partialPct", s.partialPct);
                arr.put(obj);
            } catch (Exception ignored) {
            }
        }
        prefs.edit().putString(KEY_SAVED_SESSIONS, arr.toString()).apply();
    }

    public List<SavedSession> getSavedSessions() {
        List<SavedSession> list = new ArrayList<>();
        String raw = prefs.getString(KEY_SAVED_SESSIONS, "[]");
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length() && list.size() < 5; i++) {
                JSONObject obj = arr.getJSONObject(i);
                String url = obj.optString("url", "");
                if (!url.isEmpty()) {
                    list.add(new SavedSession(
                            obj.optString("title", "Remote ZIP"),
                            url,
                            obj.optString("baseDir", getBaseDir().getAbsolutePath()),
                            obj.optString("subFolder", ""),
                            obj.optLong("archiveSize", 0L),
                            obj.optInt("fileCount", 0),
                            obj.optString("fingerprint", ""),
                            obj.optString("lastCompletedName", ""),
                            obj.optString("partialName", ""),
                            obj.optInt("partialPct", 0)
                    ));
                }
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    public void clearSavedSessions() {
        prefs.edit().remove(KEY_SAVED_SESSIONS).apply();
    }

    public void addRecentCompleted(String name, long size, String folder) {
        if (name == null || name.trim().isEmpty()) return;
        String cleanName = name.trim();
        List<RecentItem> list = getRecentCompleted();
        List<RecentItem> updated = new ArrayList<>();
        updated.add(new RecentItem(cleanName, size, folder != null ? folder : ""));
        for (RecentItem item : list) {
            if (!item.name.equalsIgnoreCase(cleanName)) {
                updated.add(item);
            }
            if (updated.size() >= 4) break;
        }
        JSONArray arr = new JSONArray();
        for (RecentItem item : updated) {
            try {
                JSONObject obj = new JSONObject();
                obj.put("name", item.name);
                obj.put("size", item.size);
                obj.put("folder", item.folder);
                arr.put(obj);
            } catch (Exception ignored) {
            }
        }
        prefs.edit().putString(KEY_RECENT_COMPLETED, arr.toString()).apply();

        String activeFp = getPreviousFingerprint();
        if (!activeFp.isEmpty()) {
            recordArchiveCompleted(activeFp, cleanName);
        }

        PartialItem p = getPartialFile();
        if (p != null && p.name.equalsIgnoreCase(cleanName)) {
            clearPartialFile();
        }
    }

    public List<RecentItem> getRecentCompleted() {
        List<RecentItem> list = new ArrayList<>();
        String raw = prefs.getString(KEY_RECENT_COMPLETED, "[]");
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length() && list.size() < 4; i++) {
                JSONObject obj = arr.getJSONObject(i);
                String name = obj.optString("name", "");
                if (!name.isEmpty()) {
                    list.add(new RecentItem(
                            name,
                            obj.optLong("size", 0L),
                            obj.optString("folder", "")
                    ));
                }
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    public void savePartialFile(String name, long savedBytes, long totalBytes, String folder) {
        if (name == null || name.trim().isEmpty() || savedBytes <= 0 || savedBytes >= totalBytes) {
            return;
        }
        try {
            JSONObject obj = new JSONObject();
            obj.put("name", name.trim());
            obj.put("saved", savedBytes);
            obj.put("total", totalBytes);
            obj.put("folder", folder != null ? folder : "");
            prefs.edit().putString(KEY_PARTIAL_FILE, obj.toString()).apply();
        } catch (Exception ignored) {
        }
        String activeFp = getPreviousFingerprint();
        if (!activeFp.isEmpty() && totalBytes > 0) {
            int pct = (int) Math.min(100, (savedBytes * 100L) / totalBytes);
            updateSessionProgress(activeFp, null, name.trim(), pct);
        }
    }

    public PartialItem getPartialFile() {
        String raw = prefs.getString(KEY_PARTIAL_FILE, "");
        if (raw == null || raw.isEmpty()) return null;
        try {
            JSONObject obj = new JSONObject(raw);
            String name = obj.optString("name", "");
            long saved = obj.optLong("saved", 0L);
            long total = obj.optLong("total", 0L);
            if (!name.isEmpty() && saved > 0 && saved < total) {
                return new PartialItem(name, saved, total, obj.optString("folder", ""));
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    public void clearPartialFile() {
        prefs.edit().remove(KEY_PARTIAL_FILE).apply();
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

    public static long detectEffectiveChunkSize(File tempDir, long payloadSize, long defaultChunkSize) {
        if (tempDir != null && tempDir.isDirectory()) {
            File[] files = tempDir.listFiles();
            if (files != null) {
                for (File f : files) {
                    if (!f.isFile()) continue;
                    Matcher m = CHUNK_PATTERN.matcher(f.getName());
                    if (m.matches() && "part".equals(m.group(2))) {
                        long offset = Long.parseLong(m.group(1));
                        long len = f.length();
                        if (len > 0 && offset + len < payloadSize) {
                            return len;
                        }
                    }
                }
            }
        }
        return defaultChunkSize;
    }

    public static long getSavedChunkBytes(ZipEntryInfo item, File destDir, long defaultChunkSize) {
        long payloadSize = (item.compressType == 8) ? item.compressSize : item.fileSize;
        File tempDir = item.getTempDir(destDir);
        long chunkSize = detectEffectiveChunkSize(tempDir, payloadSize, defaultChunkSize);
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
                    long expected = Math.min(chunkSize, payloadSize - e.getKey());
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
        return savedBytes;
    }

    public static void scanLocalStatus(File destDir, List<ZipEntryInfo> entries, long defaultChunkSize) {
        scanLocalStatus(destDir, entries, defaultChunkSize, Collections.emptySet());
    }

    public static void scanLocalStatus(File destDir, List<ZipEntryInfo> entries, long defaultChunkSize,
                                       Set<String> completedHistoryNames) {
        for (ZipEntryInfo item : entries) {
            File target = new File(destDir, item.baseName);
            if (isValidFile(target, item)) {
                item.localStatus = "COMPLETED ✓";
                continue;
            }
            long payloadSize = (item.compressType == 8) ? item.compressSize : item.fileSize;
            long savedBytes = getSavedChunkBytes(item, destDir, defaultChunkSize);
            if (savedBytes > 0) {
                int pct = (int) Math.min(100, (savedBytes * 100L) / Math.max(1L, payloadSize));
                item.localStatus = String.format(Locale.US, "PARTIAL (~%d%%)", pct);
            } else if (completedHistoryNames != null
                    && completedHistoryNames.contains(item.baseName.toLowerCase(Locale.ROOT))) {
                item.localStatus = "WATCHED / DELETED ✓";
            } else {
                item.localStatus = "NOT STARTED";
            }
        }
    }
}
