package com.lijesh.remotezip;

import java.io.File;
import java.util.Locale;

public class ZipEntryInfo {
    public final String filename;
    public final String baseName;
    public final String entryKey;
    public final int compressType;
    public final long crc;
    public final long compressSize;
    public final long fileSize;
    public final long localHeaderOffset;

    public boolean selected = false;
    public String localStatus = "NOT STARTED";

    public ZipEntryInfo(String filename, int compressType, long crc,
                        long compressSize, long fileSize, long localHeaderOffset) {
        this.filename = filename;
        int slash = Math.max(filename.lastIndexOf('/'), filename.lastIndexOf('\\'));
        this.baseName = (slash >= 0) ? filename.substring(slash + 1) : filename;
        this.entryKey = filename + "|" + localHeaderOffset + "|" + crc;
        this.compressType = compressType;
        this.crc = crc & 0xFFFFFFFFL;
        this.compressSize = compressSize;
        this.fileSize = fileSize;
        this.localHeaderOffset = localHeaderOffset;
    }

    public boolean isSupported() {
        return compressType == 0 || compressType == 8;
    }

    public String getCategory() {
        String lower = baseName.toLowerCase(Locale.ROOT);
        int dot = lower.lastIndexOf('.');
        String ext = (dot >= 0 && dot + 1 < lower.length()) ? lower.substring(dot + 1) : "";

        switch (ext) {
            case "mkv":
            case "mp4":
            case "avi":
            case "mov":
            case "wmv":
            case "flv":
            case "webm":
            case "m4v":
            case "ts":
            case "m2ts":
            case "mpg":
            case "mpeg":
            case "3gp":
                return "video";
            case "mp3":
            case "flac":
            case "aac":
            case "wav":
            case "ogg":
            case "m4a":
            case "opus":
            case "wma":
            case "alac":
                return "audio";
            case "jpg":
            case "jpeg":
            case "png":
            case "webp":
            case "gif":
            case "bmp":
            case "tiff":
            case "svg":
            case "heic":
                return "images";
            case "srt":
            case "ass":
            case "ssa":
            case "vtt":
            case "sub":
            case "idx":
            case "pdf":
            case "txt":
            case "nfo":
            case "md":
            case "epub":
            case "doc":
            case "docx":
                return "docs_subtitles";
            default:
                return "other";
        }
    }

    public File getTempDir(File destDir) {
        String safeName = baseName.replaceAll("[^A-Za-z0-9._-]+", "_");
        if (safeName.isEmpty()) {
            safeName = "entry_" + localHeaderOffset;
        }
        return new File(new File(destDir, "Temporary Downloads"),
                safeName + "_" + Long.toHexString(crc));
    }
}
