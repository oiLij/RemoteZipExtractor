package com.lijesh.remotezip;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import java.util.zip.Inflater;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

public class ZipDownloadEngine {
    public static final long DEFAULT_PART_SIZE = 64L * 1024 * 1024;
    public static final int DEFAULT_WORKERS = 6;
    public static final int RETRIES = 8;
    public static final int READ_SIZE = 1024 * 1024;

    private static final Pattern CONTENT_RANGE_PATTERN =
            Pattern.compile("bytes (\\d+)-(\\d+)/(\\d+|\\*)");

    public static class ProgressState {
        public double speedBytesPerSec;
        public int activeWorkers;
        public int configuredWorkers;
        public int currentIndex;
        public int totalFiles;
        public String currentFilename;
        public long currentBytes;
        public long currentTotalBytes;
        public long elapsedMs;
        public long etaSec;
        public int chunksDone;
        public int chunksTotal;
        public int verifiedCount;
        public long verifiedBytes;
        public long seasonTotalBytes;
        public String lastFinished;
        public String status;
        public boolean paused;
        public boolean expiredLink;
    }

    public interface Listener {
        void onProgress(ProgressState state);
        default void onFileVerified(ZipEntryInfo info) {}
        void onComplete(int totalVerified);
        void onError(String message);
        void onCancelled();
    }

    private static class ChunkRange {
        final long start;
        final long end;
        final File partFile;
        final File tmpFile;

        ChunkRange(long start, long end, File partFile) {
            this.start = start;
            this.end = end;
            this.partFile = partFile;
            String name = partFile.getName();
            this.tmpFile = new File(partFile.getParentFile(), name.replace(".part", ".tmp"));
        }

        long expectedSize() {
            return end - start + 1;
        }
    }

    private final RemoteZipReader reader;
    private final OkHttpClient client;
    private final int workerCount;
    private final long defaultChunkSize;
    private final AtomicBoolean paused = new AtomicBoolean(false);
    private final AtomicBoolean expiredLink = new AtomicBoolean(false);
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private volatile String currentUrl;

    public ZipDownloadEngine(RemoteZipReader reader, int workerCount, long defaultChunkSize) {
        this.reader = reader;
        this.client = reader.getClient();
        this.workerCount = Math.max(1, Math.min(12, workerCount));
        this.defaultChunkSize = defaultChunkSize > 0 ? defaultChunkSize : DEFAULT_PART_SIZE;
    }

    public void updateUrl(String newUrl) {
        if (newUrl != null && !newUrl.trim().isEmpty()) {
            this.currentUrl = newUrl.trim();
            this.expiredLink.set(false);
            this.paused.set(false);
        }
    }

    public void setPaused(boolean pause) {
        paused.set(pause);
        if (!pause) {
            expiredLink.set(false);
        }
    }

    public boolean isPaused() {
        return paused.get();
    }

    public void cancel() {
        cancelled.set(true);
        paused.set(false);
        expiredLink.set(false);
    }

    public void downloadAll(String url, File destDir, List<ZipEntryInfo> selected, Listener listener) {
        this.currentUrl = url;
        try {
            Set<String> seenNames = new HashSet<>();
            for (ZipEntryInfo info : selected) {
                String lower = info.baseName.toLowerCase(Locale.ROOT);
                if (!seenNames.add(lower)) {
                    throw new IOException("Duplicate basename in selection: " + info.baseName);
                }
            }

            if (!destDir.exists() && !destDir.mkdirs()) {
                throw new IOException("Cannot create output folder: " + destDir.getAbsolutePath());
            }

            long seasonTotal = 0;
            int verifiedCount = 0;
            long verifiedBytes = 0;
            String lastFinished = null;

            for (ZipEntryInfo info : selected) {
                seasonTotal += info.fileSize;
                File target = new File(destDir, info.baseName);
                if (SettingsStore.isValidFile(target, info)) {
                    verifiedCount++;
                    verifiedBytes += info.fileSize;
                    lastFinished = info.baseName;
                }
            }

            for (int idx = 0; idx < selected.size(); idx++) {
                if (cancelled.get()) {
                    listener.onCancelled();
                    return;
                }

                ZipEntryInfo info = selected.get(idx);
                File target = new File(destDir, info.baseName);
                if (SettingsStore.isValidFile(target, info)) {
                    continue;
                }

                if (info.compressType != 0 && info.compressType != 8) {
                    throw new IOException("Unsupported ZIP compression method " + info.compressType + " for " + info.baseName);
                }

                long payloadSize = (info.compressType == 8) ? info.compressSize : info.fileSize;
                long dataStart;
                while (true) {
                    if (cancelled.get()) {
                        listener.onCancelled();
                        return;
                    }
                    try {
                        dataStart = reader.resolveDataStart(this.currentUrl, info);
                        break;
                    } catch (IOException headerErr) {
                        String msg = headerErr.getMessage() != null ? headerErr.getMessage() : "";
                        if (msg.contains("HTTP 401") || msg.contains("HTTP 403") || msg.contains("HTTP 410")) {
                            expiredLink.set(true);
                            paused.set(true);
                            ProgressState expState = new ProgressState();
                            expState.configuredWorkers = workerCount;
                            expState.currentIndex = idx + 1;
                            expState.totalFiles = selected.size();
                            expState.currentFilename = info.baseName;
                            expState.currentTotalBytes = payloadSize;
                            expState.verifiedCount = verifiedCount;
                            expState.verifiedBytes = verifiedBytes;
                            expState.seasonTotalBytes = seasonTotal;
                            expState.lastFinished = lastFinished;
                            expState.paused = true;
                            expState.expiredLink = true;
                            expState.status = "Link expired — tap Update Expired Link";
                            listener.onProgress(expState);
                            waitIfPaused();
                        } else {
                            throw headerErr;
                        }
                    }
                }

                File tempDir = info.getTempDir(destDir);
                if (!tempDir.exists() && !tempDir.mkdirs()) {
                    throw new IOException("Cannot create temp folder: " + tempDir.getAbsolutePath());
                }

                long effectivePartSize = SettingsStore.detectEffectiveChunkSize(tempDir, payloadSize, defaultChunkSize);

                List<ChunkRange> ranges = new ArrayList<>();
                for (long offset = 0; offset < payloadSize; offset += effectivePartSize) {
                    long len = Math.min(effectivePartSize, payloadSize - offset);
                    File partFile = new File(tempDir, String.format(Locale.US, "%012d.part", offset));
                    ranges.add(new ChunkRange(dataStart + offset, dataStart + offset + len - 1, partFile));
                }

                long startedMs = System.currentTimeMillis();
                long lastTickMs = startedMs;
                long lastBytes = countChunkBytes(ranges);
                double speed = 0.0;

                ExecutorService pool = Executors.newFixedThreadPool(workerCount);
                AtomicInteger activeWorkers = new AtomicInteger(0);
                List<Future<?>> futures = new ArrayList<>();

                for (ChunkRange range : ranges) {
                    futures.add(pool.submit(() -> {
                        activeWorkers.incrementAndGet();
                        try {
                            downloadChunk(range);
                        } finally {
                            activeWorkers.decrementAndGet();
                        }
                        return null;
                    }));
                }

                try {
                    while (true) {
                        if (cancelled.get()) {
                            pool.shutdownNow();
                            listener.onCancelled();
                            return;
                        }

                        int doneCount = 0;
                        for (Future<?> f : futures) {
                            if (f.isDone()) {
                                doneCount++;
                                f.get();
                            }
                        }

                        long now = System.currentTimeMillis();
                        long current = countChunkBytes(ranges);
                        double dt = (now - lastTickMs) / 1000.0;
                        if (dt >= 0.4) {
                            double inst = paused.get() ? 0.0 : Math.max(0, current - lastBytes) / dt;
                            speed = (speed == 0.0) ? inst : (speed * 0.65 + inst * 0.35);
                            lastBytes = current;
                            lastTickMs = now;
                        }

                        boolean isExpired = expiredLink.get();
                        boolean isPaused = paused.get();

                        ProgressState ps = new ProgressState();
                        ps.speedBytesPerSec = isPaused ? 0.0 : speed;
                        ps.activeWorkers = isPaused ? 0 : activeWorkers.get();
                        ps.configuredWorkers = workerCount;
                        ps.currentIndex = idx + 1;
                        ps.totalFiles = selected.size();
                        ps.currentFilename = info.baseName;
                        ps.currentBytes = current;
                        ps.currentTotalBytes = payloadSize;
                        ps.elapsedMs = now - startedMs;
                        ps.etaSec = (ps.speedBytesPerSec > 0)
                                ? (long) ((payloadSize - current) / ps.speedBytesPerSec) : -1;
                        ps.chunksDone = doneCount;
                        ps.chunksTotal = ranges.size();
                        ps.verifiedCount = verifiedCount;
                        ps.verifiedBytes = verifiedBytes;
                        ps.seasonTotalBytes = seasonTotal;
                        ps.lastFinished = lastFinished;
                        ps.paused = isPaused;
                        ps.expiredLink = isExpired;
                        if (isExpired) {
                            ps.status = "Link expired — tap Update Expired Link";
                        } else if (isPaused) {
                            ps.status = "Paused";
                        } else {
                            ps.status = (info.compressType == 8 ? "Downloading compressed" : "Downloading");
                        }
                        listener.onProgress(ps);

                        if (doneCount == futures.size()) break;
                        Thread.sleep(500);
                    }
                } catch (ExecutionException ee) {
                    pool.shutdownNow();
                    Throwable cause = ee.getCause() != null ? ee.getCause() : ee;
                    throw new IOException(cause.getMessage(), cause);
                } finally {
                    pool.shutdown();
                }

                if (cancelled.get()) {
                    listener.onCancelled();
                    return;
                }

                ProgressState verifyState = new ProgressState();
                verifyState.configuredWorkers = workerCount;
                verifyState.currentIndex = idx + 1;
                verifyState.totalFiles = selected.size();
                verifyState.currentFilename = info.baseName;
                verifyState.currentBytes = payloadSize;
                verifyState.currentTotalBytes = payloadSize;
                verifyState.chunksDone = ranges.size();
                verifyState.chunksTotal = ranges.size();
                verifyState.verifiedCount = verifiedCount;
                verifyState.verifiedBytes = verifiedBytes;
                verifyState.seasonTotalBytes = seasonTotal;
                verifyState.lastFinished = lastFinished;
                verifyState.status = (info.compressType == 8)
                        ? "Decompressing & verifying CRC32..." : "Assembling & verifying CRC32...";
                listener.onProgress(verifyState);

                File assembling = new File(destDir, info.baseName + ".assembling");
                try {
                    long actualCrc;
                    long written;
                    if (info.compressType == 8) {
                        long[] res = decompressAndCrc(ranges, assembling);
                        written = res[0];
                        actualCrc = res[1];
                    } else {
                        long[] res = assembleStoreAndCrc(ranges, assembling);
                        written = res[0];
                        actualCrc = res[1];
                    }

                    if (written != info.fileSize) {
                        throw new IOException("Size mismatch for " + info.baseName + ": " + written + " != " + info.fileSize);
                    }
                    if (actualCrc != info.crc) {
                        throw new IOException(String.format(Locale.US,
                                "CRC32 mismatch for %s: expected %08x, got %08x", info.baseName, info.crc, actualCrc));
                    }

                    if (target.exists() && !target.delete()) {
                        throw new IOException("Could not replace existing file: " + target.getName());
                    }
                    if (!assembling.renameTo(target)) {
                        throw new IOException("Failed to rename assembled file to " + target.getName());
                    }

                    deleteRecursive(tempDir);
                    File parentTemp = new File(destDir, "Temporary Downloads");
                    String[] remaining = parentTemp.list();
                    if (remaining != null && remaining.length == 0) {
                        parentTemp.delete();
                    }
                } catch (Exception e) {
                    assembling.delete();
                    throw e;
                }

                verifiedCount++;
                verifiedBytes += info.fileSize;
                lastFinished = info.baseName;
                listener.onFileVerified(info);
            }

            listener.onComplete(verifiedCount);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            listener.onCancelled();
        } catch (Exception e) {
            listener.onError(e.getMessage() != null ? e.getMessage() : e.toString());
        }
    }

    private void downloadChunk(ChunkRange range) throws IOException {
        long expected = range.expectedSize();
        if (range.partFile.isFile() && range.partFile.length() == expected) {
            return;
        }
        downloadRangeResumable(range.start, range.end, range.tmpFile);
        if (!range.tmpFile.isFile() || range.tmpFile.length() != expected) {
            throw new IOException("Chunk size mismatch: " + range.tmpFile.getName());
        }
        if (range.partFile.exists()) range.partFile.delete();
        if (!range.tmpFile.renameTo(range.partFile)) {
            throw new IOException("Failed to finalize chunk: " + range.partFile.getName());
        }
    }

    private void downloadRangeResumable(long start, long end, File path) throws IOException {
        long total = end - start + 1;
        IOException lastError = null;

        for (int attempt = 0; attempt < RETRIES; attempt++) {
            waitIfPaused();
            if (cancelled.get()) throw new IOException("Cancelled");

            long existing = path.exists() ? path.length() : 0;
            if (existing > total) {
                path.delete();
                existing = 0;
            }
            if (existing == total) return;

            long reqStart = start + existing;
            String activeUrl = this.currentUrl;
            try {
                Request req = new Request.Builder()
                        .url(activeUrl)
                        .header("Range", "bytes=" + reqStart + "-" + end)
                        .header("Accept-Encoding", "identity")
                        .build();
                try (Response resp = client.newCall(req).execute()) {
                    int code = resp.code();
                    if (code == 401 || code == 403 || code == 410) {
                        expiredLink.set(true);
                        paused.set(true);
                        attempt--;
                        continue;
                    }
                    if (code != 206) {
                        throw new IOException("HTTP " + code + ", expected 206");
                    }
                    String cr = resp.header("Content-Range", "").trim();
                    Matcher m = CONTENT_RANGE_PATTERN.matcher(cr);
                    if (!m.matches() || Long.parseLong(m.group(1)) != reqStart || Long.parseLong(m.group(2)) != end) {
                        throw new IOException("Unexpected Content-Range: " + cr);
                    }
                    if (resp.body() == null) throw new IOException("Empty response body");

                    try (InputStream in = resp.body().byteStream();
                         FileOutputStream out = new FileOutputStream(path, existing > 0)) {
                        byte[] buf = new byte[READ_SIZE];
                        int read;
                        while ((read = in.read(buf)) != -1) {
                            if (cancelled.get()) return;
                            out.write(buf, 0, read);
                            waitIfPaused();
                        }
                    }
                }
                if (path.length() != total) {
                    throw new IOException("Chunk size " + path.length() + ", expected " + total);
                }
                return;
            } catch (IOException e) {
                if (cancelled.get()) return;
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
        throw new IOException("Chunk " + start + "-" + end + " failed after " + RETRIES + " attempts: " + lastError);
    }

    private void waitIfPaused() {
        while (paused.get() && !cancelled.get()) {
            try {
                Thread.sleep(150);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private long[] assembleStoreAndCrc(List<ChunkRange> ranges, File outFile) throws IOException {
        CRC32 crc = new CRC32();
        long written = 0;
        byte[] buf = new byte[4 * 1024 * 1024];
        try (FileOutputStream out = new FileOutputStream(outFile)) {
            for (ChunkRange range : ranges) {
                try (FileInputStream in = new FileInputStream(range.partFile)) {
                    int read;
                    while ((read = in.read(buf)) != -1) {
                        out.write(buf, 0, read);
                        crc.update(buf, 0, read);
                        written += read;
                    }
                }
                range.partFile.delete();
            }
        }
        return new long[]{written, crc.getValue() & 0xFFFFFFFFL};
    }

    private long[] decompressAndCrc(List<ChunkRange> ranges, File outFile) throws Exception {
        CRC32 crc = new CRC32();
        long written = 0;
        Inflater inflater = new Inflater(true);
        byte[] inBuf = new byte[READ_SIZE];
        byte[] outBuf = new byte[READ_SIZE];
        try (FileOutputStream out = new FileOutputStream(outFile)) {
            for (ChunkRange range : ranges) {
                try (FileInputStream in = new FileInputStream(range.partFile)) {
                    int read;
                    while ((read = in.read(inBuf)) != -1) {
                        inflater.setInput(inBuf, 0, read);
                        while (!inflater.needsInput()) {
                            int count = inflater.inflate(outBuf);
                            if (count > 0) {
                                out.write(outBuf, 0, count);
                                crc.update(outBuf, 0, count);
                                written += count;
                            } else if (inflater.finished() || inflater.needsDictionary()) {
                                break;
                            }
                        }
                    }
                }
                range.partFile.delete();
            }
            while (!inflater.finished()) {
                int count = inflater.inflate(outBuf);
                if (count > 0) {
                    out.write(outBuf, 0, count);
                    crc.update(outBuf, 0, count);
                    written += count;
                } else {
                    break;
                }
            }
        } finally {
            inflater.end();
        }
        return new long[]{written, crc.getValue() & 0xFFFFFFFFL};
    }

    private static long countChunkBytes(List<ChunkRange> ranges) {
        long total = 0;
        for (ChunkRange r : ranges) {
            long expected = r.expectedSize();
            if (r.partFile.isFile() && r.partFile.length() == expected) {
                total += expected;
            } else if (r.tmpFile.isFile()) {
                total += Math.min(r.tmpFile.length(), expected);
            } else if (r.partFile.isFile()) {
                total += Math.min(r.partFile.length(), expected);
            }
        }
        return total;
    }

    private static void deleteRecursive(File file) {
        if (file == null || !file.exists()) return;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File c : children) deleteRecursive(c);
            }
        }
        file.delete();
    }
}
