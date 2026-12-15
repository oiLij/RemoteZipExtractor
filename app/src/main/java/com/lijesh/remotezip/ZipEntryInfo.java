package com.lijesh.remotezip;

import java.io.File;
import java.util.Comparator;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class ZipEntryInfo {
    public static final int SORT_EPISODE = 0;
    public static final int SORT_PART = 1;
    public static final int SORT_NUMBER = 2;
    public static final int SORT_NAME = 3;
    public static final int SORT_ORIGINAL = 4;
    public static final int SORT_MODE_COUNT = 5;

    private static final Pattern S_EP_PATTERN =
            Pattern.compile("(?i)\\bS(\\d{1,2})\\s*E(\\d{1,4})\\b");
    private static final Pattern EP_WORD_PATTERN =
            Pattern.compile("(?i)(?:^|[\\s._\\-\\[(])(?:ep?|episode)[.\\s_-]*(\\d{1,4})(?:$|[\\s._\\-\\])])");
    private static final Pattern DASH_EP_PATTERN =
            Pattern.compile("(?:^|\\s)[-#]\\s*(\\d{1,4})(?=$|[\\s._\\-\\[(])");
    private static final Pattern PART_PATTERN =
            Pattern.compile("(?i)(?:^|[\\s._\\-\\[(])(?:part|pt|cd|disc|disk|vol|volume)[.\\s_-]*(\\d{1,4})(?:$|[\\s._\\-\\])])");
    private static final Pattern TECH_TAG_PATTERN =
            Pattern.compile("(?i)\\b(?:2160p|1080p|720p|576p|480p|360p|4k|8k|10bit|8bit|12bit|x264|x265|h264|h265|hevc|avc|ddp5\\.1|ddp2\\.0|dd5\\.1|dd2\\.0|aac2\\.0|5\\.1|2\\.0|7\\.1)\\b");
    private static final Pattern NUM_TOKEN_PATTERN =
            Pattern.compile("(\\d+)");

    public final String filename;
    public final String baseName;
    public final String entryKey;
    public final int compressType;
    public final long crc;
    public final long compressSize;
    public final long fileSize;
    public final long localHeaderOffset;

    public int originalIndex = 0;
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

    public static String getSortLabel(int mode) {
        switch (mode) {
            case SORT_EPISODE:
                return "Sort: Episode";
            case SORT_PART:
                return "Sort: Part";
            case SORT_NUMBER:
                return "Sort: 001";
            case SORT_NAME:
                return "Sort: A–Z";
            case SORT_ORIGINAL:
                return "Sort: Original";
            default:
                return "Sort: Episode";
        }
    }

    public static Comparator<ZipEntryInfo> getComparator(int mode) {
        switch (mode) {
            case SORT_ORIGINAL:
                return (a, b) -> Integer.compare(a.originalIndex, b.originalIndex);
            case SORT_NAME:
                return (a, b) -> compareNatural(a.baseName, b.baseName);
            case SORT_PART:
                return (a, b) -> {
                    long pa = extractPartKey(a.baseName);
                    long pb = extractPartKey(b.baseName);
                    if (pa != pb) return Long.compare(pa, pb);
                    return compareNatural(a.baseName, b.baseName);
                };
            case SORT_NUMBER:
                return (a, b) -> {
                    long na = extractSequenceNumber(a.baseName);
                    long nb = extractSequenceNumber(b.baseName);
                    if (na != nb) return Long.compare(na, nb);
                    return compareNatural(a.baseName, b.baseName);
                };
            case SORT_EPISODE:
            default:
                return (a, b) -> {
                    long ea = extractEpisodeKey(a.baseName);
                    long eb = extractEpisodeKey(b.baseName);
                    if (ea != eb) return Long.compare(ea, eb);
                    return compareNatural(a.baseName, b.baseName);
                };
        }
    }

    private static String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return (dot > 0) ? name.substring(0, dot) : name;
    }

    private static long extractEpisodeKey(String baseName) {
        String stem = stripExtension(baseName);
        Matcher m = S_EP_PATTERN.matcher(stem);
        if (m.find()) {
            long season = Long.parseLong(m.group(1));
            long ep = Long.parseLong(m.group(2));
            return season * 10000L + ep;
        }
        m = EP_WORD_PATTERN.matcher(stem);
        if (m.find()) {
            return Long.parseLong(m.group(1));
        }
        m = DASH_EP_PATTERN.matcher(stem);
        if (m.find()) {
            return Long.parseLong(m.group(1));
        }
        return Long.MAX_VALUE;
    }

    private static long extractPartKey(String baseName) {
        String stem = stripExtension(baseName);
        Matcher m = PART_PATTERN.matcher(stem);
        if (m.find()) {
            return Long.parseLong(m.group(1));
        }
        return Long.MAX_VALUE;
    }

    private static long extractSequenceNumber(String baseName) {
        String stem = stripExtension(baseName);
        String cleaned = TECH_TAG_PATTERN.matcher(stem).replaceAll(" ");
        Matcher m = NUM_TOKEN_PATTERN.matcher(cleaned);
        if (m.find()) {
            return Long.parseLong(m.group(1));
        }
        return Long.MAX_VALUE;
    }

    public static int compareNatural(String a, String b) {
        int ia = 0, ib = 0;
        int la = a.length(), lb = b.length();
        while (ia < la && ib < lb) {
            char ca = a.charAt(ia);
            char cb = b.charAt(ib);
            if (Character.isDigit(ca) && Character.isDigit(cb)) {
                int startA = ia;
                while (ia < la && Character.isDigit(a.charAt(ia))) ia++;
                int startB = ib;
                while (ib < lb && Character.isDigit(b.charAt(ib))) ib++;

                String numA = stripLeadingZeros(a.substring(startA, ia));
                String numB = stripLeadingZeros(b.substring(startB, ib));
                if (numA.length() != numB.length()) {
                    return Integer.compare(numA.length(), numB.length());
                }
                int cmp = numA.compareTo(numB);
                if (cmp != 0) return cmp;
            } else {
                char lowerA = Character.toLowerCase(ca);
                char lowerB = Character.toLowerCase(cb);
                if (lowerA != lowerB) {
                    return Character.compare(lowerA, lowerB);
                }
                ia++;
                ib++;
            }
        }
        return Integer.compare(la - ia, lb - ib);
    }

    private static String stripLeadingZeros(String s) {
        int i = 0;
        while (i + 1 < s.length() && s.charAt(i) == '0') i++;
        return s.substring(i);
    }
}
