package com.lijesh.remotezip;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

public class RemoteZipReader {
    public static final int RETRIES = 8;
    private static final Pattern CONTENT_RANGE_PATTERN =
            Pattern.compile("bytes (\\d+)-(\\d+)/(\\d+|\\*)");

    public static class ArchiveIndex {
        public final long archiveSize;
        public final String fingerprint;
        public final List<ZipEntryInfo> entries;

        public ArchiveIndex(long archiveSize, String fingerprint, List<ZipEntryInfo> entries) {
            this.archiveSize = archiveSize;
            this.fingerprint = fingerprint;
            this.entries = entries;
        }
    }

    private final OkHttpClient client;

    public RemoteZipReader() {
        this.client = new OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(120, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build();
    }

    public OkHttpClient getClient() {
        return client;
    }

    /** 1-byte probe: verifies HTTP 206, ZIP magic byte 'P', and returns total archive size. */
    public long probeArchiveSize(String url) throws IOException {
        Request req = new Request.Builder()
                .url(url)
                .header("Range", "bytes=0-0")
                .header("Accept-Encoding", "identity")
                .build();
        try (Response resp = client.newCall(req).execute()) {
            if (resp.code() != 206) {
                throw new IOException("URL does not support byte ranges (HTTP " + resp.code() + ")");
            }
            String cr = resp.header("Content-Range", "").trim();
            Matcher m = CONTENT_RANGE_PATTERN.matcher(cr);
            if (!m.matches() || !"0".equals(m.group(1)) || !"0".equals(m.group(2)) || "*".equals(m.group(3))) {
                throw new IOException("Invalid Content-Range: " + cr);
            }
            byte[] first = resp.body() != null ? resp.body().bytes() : new byte[0];
            if (first.length < 1 || first[0] != 'P') {
                throw new IOException("Not a valid ZIP file (expired link or HTML page).");
            }
            return Long.parseLong(m.group(3));
        }
    }

    /** Fetches exact byte range with 8 retries + exponential backoff (matches Python request_range). */
    public byte[] requestRange(String url, long start, long end) throws IOException {
        long expected = end - start + 1;
        IOException lastError = null;
        for (int attempt = 0; attempt < RETRIES; attempt++) {
            try {
                Request req = new Request.Builder()
                        .url(url)
                        .header("Range", "bytes=" + start + "-" + end)
                        .header("Accept-Encoding", "identity")
                        .build();
                try (Response resp = client.newCall(req).execute()) {
                    if (resp.code() != 206) {
                        throw new IOException("HTTP " + resp.code() + ", expected 206");
                    }
                    String cr = resp.header("Content-Range", "").trim();
                    Matcher m = CONTENT_RANGE_PATTERN.matcher(cr);
                    if (!m.matches() || Long.parseLong(m.group(1)) != start || Long.parseLong(m.group(2)) != end) {
                        throw new IOException("Unexpected Content-Range: " + cr);
                    }
                    byte[] data = resp.body() != null ? resp.body().bytes() : new byte[0];
                    if (data.length != expected) {
                        throw new IOException("Short range: " + data.length + " / " + expected);
                    }
                    return data;
                }
            } catch (IOException e) {
                lastError = e;
                if (attempt + 1 < RETRIES) {
                    try {
                        Thread.sleep(Math.min((1L << attempt) * 1000L, 12000L));
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new IOException("Interrupted", ie);
                    }
                }
            }
        }
        throw new IOException("Range " + start + "-" + end + " failed: " + lastError);
    }

    /** Reads ZIP / ZIP64 Central Directory remotely and computes the archive SHA-256 fingerprint. */
    public ArchiveIndex readIndex(String url) throws IOException {
        long archiveSize = probeArchiveSize(url);
        long tailLen = Math.min(archiveSize, 65557L);
        long tailStart = archiveSize - tailLen;
        byte[] tail = requestRange(url, tailStart, archiveSize - 1);

        ByteBuffer tb = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN);
        int eocdPos = -1;
        for (int i = tail.length - 22; i >= 0; i--) {
            if (tb.getInt(i) == 0x06054b50) {
                eocdPos = i;
                break;
            }
        }
        if (eocdPos < 0) {
            throw new IOException("ZIP End of Central Directory not found.");
        }

        long cdSize = tb.getInt(eocdPos + 12) & 0xFFFFFFFFL;
        long cdOffset = tb.getInt(eocdPos + 16) & 0xFFFFFFFFL;

        // Handle ZIP64 archives (>4 GB)
        int locatorPos = eocdPos - 20;
        if (locatorPos >= 0 && tb.getInt(locatorPos) == 0x07064b50) {
            long zip64EocdOffset = tb.getLong(locatorPos + 8);
            byte[] z64Bytes = requestRange(url, zip64EocdOffset, zip64EocdOffset + 55);
            ByteBuffer z64 = ByteBuffer.wrap(z64Bytes).order(ByteOrder.LITTLE_ENDIAN);
            if (z64.getInt(0) != 0x06064b50) {
                throw new IOException("Invalid ZIP64 EOCD signature.");
            }
            cdSize = z64.getLong(40);
            cdOffset = z64.getLong(48);
        }

        byte[] cdBytes = requestRange(url, cdOffset, cdOffset + cdSize - 1);
        List<ZipEntryInfo> entries = parseCentralDirectory(cdBytes);
        Collections.sort(entries, Comparator.comparing(e -> e.filename.toLowerCase(Locale.ROOT)));

        String fingerprint = computeArchiveFingerprint(archiveSize, entries);
        return new ArchiveIndex(archiveSize, fingerprint, entries);
    }

    /** Resolves exact payload start byte by reading the 30-byte local header (PK\x03\x04). */
    public long resolveDataStart(String url, ZipEntryInfo info) throws IOException {
        byte[] hdr = requestRange(url, info.headerOffset, info.headerOffset + 29);
        ByteBuffer bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN);
        if (bb.getInt(0) != 0x04034b50) {
            throw new IOException("Invalid local ZIP header for " + info.baseName);
        }
        int nameLen = bb.getShort(26) & 0xFFFF;
        int extraLen = bb.getShort(28) & 0xFFFF;
        return info.headerOffset + 30L + nameLen + extraLen;
    }

    private List<ZipEntryInfo> parseCentralDirectory(byte[] cd) {
        List<ZipEntryInfo> list = new ArrayList<>();
        ByteBuffer bb = ByteBuffer.wrap(cd).order(ByteOrder.LITTLE_ENDIAN);
        int pos = 0;
        while (pos + 46 <= cd.length) {
            if (bb.getInt(pos) != 0x02014b50) break;
            int compressType = bb.getShort(pos + 10) & 0xFFFF;
            long crc = bb.getInt(pos + 16) & 0xFFFFFFFFL;
            long compSize = bb.getInt(pos + 20) & 0xFFFFFFFFL;
            long uncompSize = bb.getInt(pos + 24) & 0xFFFFFFFFL;
            int nameLen = bb.getShort(pos + 28) & 0xFFFF;
            int extraLen = bb.getShort(pos + 30) & 0xFFFF;
            int commentLen = bb.getShort(pos + 32) & 0xFFFF;
            long headerOffset = bb.getInt(pos + 42) & 0xFFFFFFFFL;

            String filename = new String(cd, pos + 46, nameLen, StandardCharsets.UTF_8);

            // Parse ZIP64 extra field (0x0001) if any 32-bit field is 0xFFFFFFFF
            int extraStart = pos + 46 + nameLen;
            int extraEnd = extraStart + extraLen;
            int ep = extraStart;
            while (ep + 4 <= extraEnd) {
                int headerId = bb.getShort(ep) & 0xFFFF;
                int dataSize = bb.getShort(ep + 2) & 0xFFFF;
                ep += 4;
                if (headerId == 0x0001 && ep + dataSize <= extraEnd) {
                    int zPos = ep;
                    if (uncompSize == 0xFFFFFFFFL && zPos + 8 <= ep + dataSize) {
                        uncompSize = bb.getLong(zPos);
                        zPos += 8;
                    }
                    if (compSize == 0xFFFFFFFFL && zPos + 8 <= ep + dataSize) {
                        compSize = bb.getLong(zPos);
                        zPos += 8;
                    }
                    if (headerOffset == 0xFFFFFFFFL && zPos + 8 <= ep + dataSize) {
                        headerOffset = bb.getLong(zPos);
                    }
                }
                ep += dataSize;
            }

            if (!filename.isEmpty() && !filename.endsWith("/")) {
                list.add(new ZipEntryInfo(filename, uncompSize, compSize, crc, compressType, headerOffset));
            }
            pos += 46 + nameLen + extraLen + commentLen;
        }
        return list;
    }

    private static String computeArchiveFingerprint(long archiveSize, List<ZipEntryInfo> entries) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(Long.toString(archiveSize).getBytes(StandardCharsets.US_ASCII));
            List<ZipEntryInfo> sorted = new ArrayList<>(entries);
            Collections.sort(sorted, (a, b) -> {
                int cmp = a.filename.toLowerCase(Locale.ROOT).compareTo(b.filename.toLowerCase(Locale.ROOT));
                return cmp != 0 ? cmp : Long.compare(a.headerOffset, b.headerOffset);
            });
            for (ZipEntryInfo item : sorted) {
                String row = item.filename + "\0" + item.fileSize + "\0" + item.crc + "\0"
                        + item.compressType + "\0" + item.headerOffset + "\n";
                md.update(row.getBytes(StandardCharsets.UTF_8));
            }
            byte[] hash = md.digest();
            StringBuilder sb = new StringBuilder(64);
            for (byte b : hash) {
                sb.append(String.format(Locale.US, "%02x", b & 0xff));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
