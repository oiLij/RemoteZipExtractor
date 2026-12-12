package com.lijesh.remotezip;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class ZipEntryInfo {
    public static final Set<String> AUDIO_EXT = new HashSet<>(Arrays.asList(
            ".flac", ".mp3", ".m4a", ".aac", ".ogg", ".opus", ".wav",
            ".aiff", ".aif", ".wma", ".ape", ".alac", ".ac3", ".eac3",
            ".dts", ".thd", ".mid", ".midi"
    ));
    public static final Set<String> VIDEO_EXT = new HashSet<>(Arrays.asList(
            ".mkv", ".mp4", ".avi", ".mov", ".webm", ".m4v"
    ));
    public static final Set<String> IMAGE_EXT = new HashSet<>(Arrays.asList(
            ".jpg", ".jpeg", ".png", ".webp", ".gif", ".bmp", ".tif",
            ".tiff", ".heic", ".heif", ".avif"
    ));
    public static final Set<String> DOC_SUB_EXT = new HashSet<>(Arrays.asList(
            ".pdf", ".epub", ".txt", ".docx", ".xlsx", ".pptx",
            ".srt", ".ass", ".ssa", ".vtt", ".sub"
    ));

    private static final Pattern EPISODE_PATTERN = Pattern.compile("(?i)S\\d{1,2}E(\\d{1,3})");

    public final String filename;
    public final String baseName;
    public final long fileSize;
    public final long compressSize;
    public final long crc;
    public final int compressType; // 0 = STORE, 8 = DEFLATE
    public final long headerOffset;
    public final String entryKey;

    public boolean selected = false;
    public String localStatus = "NOT STARTED";

    public ZipEntryInfo(String filename, long fileSize, long compressSize,
                        long crc, int compressType, long headerOffset) {
        this.filename = filename;
        this.baseName = new File(filename).getName();
        this.fileSize = fileSize;
        this.compressSize = compressSize;
        this.crc = crc;
        this.compressType = compressType;
        this.headerOffset = headerOffset;
        this.entryKey = computeEntryKey(filename, fileSize, crc);
    }

    public String getExtension() {
        int dot = baseName.lastIndexOf('.');
        return dot >= 0 ? baseName.substring(dot).toLowerCase(Locale.ROOT) : "";
    }

    public String getCategory() {
        String ext = getExtension();
        if (AUDIO_EXT.contains(ext)) return "audio";
        if (VIDEO_EXT.contains(ext)) return "video";
        if (IMAGE_EXT.contains(ext)) return "images";
        if (DOC_SUB_EXT.contains(ext)) return "docs_subtitles";
        return "other";
    }

    public boolean isSupported() {
        return !getCategory().equals("other");
    }

    public File getTempDir(File destDir) {
        Matcher m = EPISODE_PATTERN.matcher(baseName);
        String folder = m.find()
                ? String.format(Locale.US, "ep%02d", Integer.parseInt(m.group(1)))
                : "ep_other_" + entryKey;
        return new File(new File(destDir, "Temporary Downloads"), folder);
    }

    private static String computeEntryKey(String name, long size, long crc) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            String payload = name + "\0" + size + "\0" + crc;
            byte[] hash = md.digest(payload.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                sb.append(String.format(Locale.US, "%02x", hash[i] & 0xff));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
