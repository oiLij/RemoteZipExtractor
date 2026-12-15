package com.lijesh.remotezip;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

public class RemoteZipReader {
    private static final Pattern CONTENT_RANGE_PATTERN =
            Pattern.compile("bytes (\\d+)-(\\d+)/(\\d+|\\*)");

    public static class ArchiveIndex {
        public final long archiveSize;
        public final List<ZipEntryInfo> entries;
        public final String fingerprint;

        public ArchiveIndex(long archiveSize, List<ZipEntryInfo> entries, String fingerprint) {
            this.archiveSize = archiveSize;
            this.entries = entries;
            this.fingerprint = fingerprint;
        }
    }

    private final OkHttpClient client;

    public RemoteZipReader() {
        this.client = new OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build();
    }

    public OkHttpClient getClient() {
        return client;
    }

    public ArchiveIndex readIndex(String url) throws IOException {
        long archiveSize = probeArchiveSize(url);
        if (archiveSize < 22) {
            throw new IOException("File is too small to be a valid ZIP archive (" + archiveSize + " bytes)");
        }

        long tailLen = Math.min(archiveSize, 131072L);
        long tailStart = archiveSize - tailLen;
        byte[] tail = fetchRange(url, tailStart, archiveSize - 1);

        int eocdPos = -1;
        for (int i = tail.length - 22; i >= 0; i--) {
            if (getU32LE(tail, i) == 0x06054b50L) {
                eocdPos = i;
                break;
            }
        }
        if (eocdPos < 0) {
            throw new IOException("ZIP End of Central Directory (EOCD) not found");
        }

        long cdRecords = getU16LE(tail, eocdPos + 10);
        long cdSize = getU32LE(tail, eocdPos + 12);
        long cdOffset = getU32LE(tail, eocdPos + 16);

        boolean needsZip64 = (cdRecords == 0xFFFFL || cdSize == 0xFFFFFFFFL || cdOffset == 0xFFFFFFFFL);
        int locPos = eocdPos - 20;
        if (locPos >= 0 && getU32LE(tail, locPos) == 0x07064b50L) {
            long z64EocdOffset = getU64LE(tail, locPos + 8);
            byte[] z64;
            if (z64EocdOffset >= tailStart && (z64EocdOffset - tailStart + 56) <= tail.length) {
                int rel = (int) (z64EocdOffset - tailStart);
                z64 = new byte[56];
                System.arraycopy(tail, rel, z64, 0, 56);
            } else {
                z64 = fetchRange(url, z64EocdOffset, z64EocdOffset + 55);
            }
            if (getU32LE(z64, 0) != 0x06064b50L) {
                throw new IOException("Invalid ZIP64 EOCD signature");
            }
            cdRecords = getU64LE(z64, 32);
            cdSize = getU64LE(z64, 40);
            cdOffset = getU64LE(z64, 48);
        } else if (needsZip64) {
            throw new IOException("ZIP64 archive missing ZIP64 EOCD locator");
        }

        if (cdSize <= 0 || cdOffset < 0 || cdOffset + cdSize > archiveSize) {
            throw new IOException("Invalid Central Directory bounds");
        }

        byte[] cd = fetchRange(url, cdOffset, cdOffset + cdSize - 1);
        List<ZipEntryInfo> entries = new ArrayList<>();
        int pos = 0;

        while (pos + 46 <= cd.length) {
            long sig = getU32LE(cd, pos);
            if (sig != 0x02014b50L) {
                break;
            }

            int flags = getU16LE(cd, pos + 8);
            int compressType = getU16LE(cd, pos + 10);
            long crc = getU32LE(cd, pos + 16);
            long compressSize = getU32LE(cd, pos + 20);
            long fileSize = getU32LE(cd, pos + 24);
            int nameLen = getU16LE(cd, pos + 28);
            int extraLen = getU16LE(cd, pos + 30);
            int commentLen = getU16LE(cd, pos + 32);
            long localHeaderOffset = getU32LE(cd, pos + 42);

            int nextPos = pos + 46 + nameLen + extraLen + commentLen;
            if (nextPos > cd.length) {
                break;
            }

            boolean isUtf8 = (flags & 0x0800) != 0;
            String filename = new String(
                    cd, pos + 46, nameLen,
                    isUtf8 ? StandardCharsets.UTF_8 : StandardCharsets.ISO_8859_1
            );

            if (extraLen > 0 && (fileSize == 0xFFFFFFFFL || compressSize == 0xFFFFFFFFL || localHeaderOffset == 0xFFFFFFFFL)) {
                int ep = pos + 46 + nameLen;
                int extraEnd = ep + extraLen;
                while (ep + 4 <= extraEnd) {
                    int headerId = getU16LE(cd, ep);
                    int dataSize = getU16LE(cd, ep + 2);
                    int dataPos = ep + 4;
                    if (dataPos + dataSize > extraEnd) break;

                    if (headerId == 0x0001) {
                        int cursor = dataPos;
                        if (fileSize == 0xFFFFFFFFL && cursor + 8 <= dataPos + dataSize) {
                            fileSize = getU64LE(cd, cursor);
                            cursor += 8;
                        }
                        if (compressSize == 0xFFFFFFFFL && cursor + 8 <= dataPos + dataSize) {
                            compressSize = getU64LE(cd, cursor);
                            cursor += 8;
                        }
                        if (localHeaderOffset == 0xFFFFFFFFL && cursor + 8 <= dataPos + dataSize) {
                            localHeaderOffset = getU64LE(cd, cursor);
                        }
                        break;
                    }
                    ep = dataPos + dataSize;
                }
            }

                if (!filename.endsWith("/") && !filename.endsWith("\\")) {
                    ZipEntryInfo entry = new ZipEntryInfo(
                            filename, compressType, crc, compressSize, fileSize, localHeaderOffset
                    );
                    entry.originalIndex = entries.size();
                    entries.add(entry);
                }
 
            pos = nextPos;
        }

        String fingerprint = computeFingerprint(archiveSize, entries);
        return new ArchiveIndex(archiveSize, entries, fingerprint);
    }

    public long resolveDataStart(String url, ZipEntryInfo info) throws IOException {
        byte[] lh = fetchRange(url, info.localHeaderOffset, info.localHeaderOffset + 29);
        if (getU32LE(lh, 0) != 0x04034b50L) {
            throw new IOException("Invalid Local File Header signature for " + info.baseName);
        }
        int nameLen = getU16LE(lh, 26);
        int extraLen = getU16LE(lh, 28);
        return info.localHeaderOffset + 30L + nameLen + extraLen;
    }

    private long probeArchiveSize(String url) throws IOException {
        Request req = new Request.Builder()
                .url(url)
                .header("Range", "bytes=0-0")
                .header("Accept-Encoding", "identity")
                .build();
        try (Response resp = client.newCall(req).execute()) {
            int code = resp.code();
            if (code == 206) {
                String cr = resp.header("Content-Range", "").trim();
                Matcher m = CONTENT_RANGE_PATTERN.matcher(cr);
                if (m.matches() && !"*".equals(m.group(3))) {
                    return Long.parseLong(m.group(3));
                }
                throw new IOException("Server returned 206 without total size in Content-Range: " + cr);
            }
            if (code == 200) {
                throw new IOException("Server does not support HTTP Range requests (returned 200)");
            }
            throw new IOException("HTTP " + code + " probing archive");
        }
    }

    private byte[] fetchRange(String url, long start, long end) throws IOException {
        int expected = (int) (end - start + 1);
        Request req = new Request.Builder()
                .url(url)
                .header("Range", "bytes=" + start + "-" + end)
                .header("Accept-Encoding", "identity")
                .build();
        try (Response resp = client.newCall(req).execute()) {
            int code = resp.code();
            if (code != 206) {
                throw new IOException("HTTP " + code + " reading range " + start + "-" + end);
            }
            if (resp.body() == null) {
                throw new IOException("Empty response body");
            }
            try (InputStream in = resp.body().byteStream();
                 ByteArrayOutputStream out = new ByteArrayOutputStream(expected)) {
                byte[] buf = new byte[16384];
                int read;
                while ((read = in.read(buf)) != -1) {
                    out.write(buf, 0, read);
                }
                byte[] result = out.toByteArray();
                if (result.length < expected) {
                    throw new IOException("Short read: got " + result.length + " of " + expected + " bytes");
                }
                return result;
            }
        }
    }

    private static String computeFingerprint(long archiveSize, List<ZipEntryInfo> entries) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(Long.toString(archiveSize).getBytes(StandardCharsets.UTF_8));
            for (ZipEntryInfo e : entries) {
                String line = "|" + e.entryKey + "|" + e.fileSize + "|" + e.compressSize + "|" + e.compressType;
                md.update(line.getBytes(StandardCharsets.UTF_8));
            }
            byte[] digest = md.digest();
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(String.format(Locale.US, "%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            return archiveSize + "_" + entries.size();
        }
    }

    private static int getU16LE(byte[] buf, int offset) {
        return (buf[offset] & 0xFF) | ((buf[offset + 1] & 0xFF) << 8);
    }

    private static long getU32LE(byte[] buf, int offset) {
        return (buf[offset] & 0xFFL)
                | ((buf[offset + 1] & 0xFFL) << 8)
                | ((buf[offset + 2] & 0xFFL) << 16)
                | ((buf[offset + 3] & 0xFFL) << 24);
    }

    private static long getU64LE(byte[] buf, int offset) {
        return ByteBuffer.wrap(buf, offset, 8).order(ByteOrder.LITTLE_ENDIAN).getLong();
    }
}
