package com.vishwa.tamildub.nativebridge;

import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Disk-streaming 16-bit mono WAV reader & writer capable of 3+ hour movies
 * with minimal RAM (16 kHz mono 16-bit for 3 hours = ~345 MB on disk, well below 4 GB RIFF cap).
 */
public final class StreamingWavIO {

    public static final int WAV_HEADER_SIZE = 44;

    private StreamingWavIO() {}

    public static final class Writer implements Closeable {
        private final File file;
        private final int sampleRate;
        private final BufferedOutputStream out;
        private byte[] buf = new byte[16384];
        private long dataBytes = 0L;
        private boolean closed = false;

        public Writer(File file, int sampleRate) throws IOException {
            this.file = file;
            this.sampleRate = sampleRate;
            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            this.out = new BufferedOutputStream(new FileOutputStream(file), 65536);
            this.out.write(buildHeader(sampleRate, 0L));
        }

        public synchronized void writeShorts(short[] samples, int count) throws IOException {
            if (count <= 0) return;
            int needed = count * 2;
            if (buf.length < needed) {
                buf = new byte[needed];
            }
            for (int i = 0; i < count; i++) {
                short s = samples[i];
                buf[i * 2] = (byte) (s & 0xFF);
                buf[i * 2 + 1] = (byte) ((s >> 8) & 0xFF);
            }
            out.write(buf, 0, needed);
            dataBytes += needed;
        }

        public synchronized void writeSingleShort(short s) throws IOException {
            out.write(s & 0xFF);
            out.write((s >> 8) & 0xFF);
            dataBytes += 2;
        }

        public long getSampleCount() {
            return dataBytes / 2L;
        }

        @Override
        public synchronized void close() throws IOException {
            if (closed) return;
            closed = true;
            out.flush();
            out.close();
            try (RandomAccessFile raf = new RandomAccessFile(file, "rw")) {
                raf.seek(0L);
                raf.write(buildHeader(sampleRate, dataBytes));
            }
        }
    }

    public static final class Reader implements Closeable {
        private final RandomAccessFile raf;
        private final long totalSamples;
        private final int sampleRate;

        public Reader(File wavFile, int fallbackSampleRate) throws IOException {
            this.raf = new RandomAccessFile(wavFile, "r");
            if (wavFile.length() >= WAV_HEADER_SIZE) {
                byte[] hdr = new byte[WAV_HEADER_SIZE];
                raf.readFully(hdr);
                ByteBuffer bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN);
                int rate = bb.getInt(24);
                this.sampleRate = rate > 0 ? rate : fallbackSampleRate;
                this.totalSamples = Math.max(0L, (wavFile.length() - WAV_HEADER_SIZE) / 2L);
            } else {
                this.sampleRate = fallbackSampleRate;
                this.totalSamples = 0L;
            }
        }

        public long getTotalSamples() {
            return totalSamples;
        }

        public int getSampleRate() {
            return sampleRate;
        }

        public long getDurationMs() {
            return sampleRate > 0 ? (totalSamples * 1000L) / sampleRate : 0L;
        }

        public int readShortsAt(long startSample, short[] dst, int maxCount) throws IOException {
            if (startSample >= totalSamples || maxCount <= 0) return 0;
            int toRead = (int) Math.min(maxCount, totalSamples - startSample);
            raf.seek(WAV_HEADER_SIZE + startSample * 2L);
            byte[] raw = new byte[toRead * 2];
            int got = 0;
            while (got < raw.length) {
                int r = raf.read(raw, got, raw.length - got);
                if (r < 0) break;
                got += r;
            }
            int sampleGot = got / 2;
            for (int i = 0; i < sampleGot; i++) {
                int lo = raw[i * 2] & 0xFF;
                int hi = raw[i * 2 + 1];
                dst[i] = (short) ((hi << 8) | lo);
            }
            return sampleGot;
        }

        public float[] computeOverviewPeaks(int bars) throws IOException {
            float[] peaks = new float[Math.max(1, bars)];
            if (totalSamples <= 0) return peaks;
            long stride = Math.max(1L, totalSamples / bars);
            int probe = (int) Math.min(2048L, stride);
            short[] tmp = new short[probe];
            for (int b = 0; b < bars; b++) {
                long pos = b * stride;
                int n = readShortsAt(pos, tmp, probe);
                int maxAbs = 0;
                for (int i = 0; i < n; i++) {
                    int a = Math.abs(tmp[i]);
                    if (a > maxAbs) maxAbs = a;
                }
                peaks[b] = Math.min(1.0f, maxAbs / 32768.0f);
            }
            return peaks;
        }

        @Override
        public void close() throws IOException {
            raf.close();
        }
    }

    public static byte[] buildHeader(int sampleRate, long dataBytes) {
        long clampedData = Math.min(dataBytes, 0xFFFF_FFD0L);
        long totalSize = 36L + clampedData;
        byte[] header = new byte[WAV_HEADER_SIZE];
        ByteBuffer hb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        hb.put(new byte[]{'R', 'I', 'F', 'F'});
        hb.putInt((int) (totalSize & 0xFFFFFFFFL));
        hb.put(new byte[]{'W', 'A', 'V', 'E'});
        hb.put(new byte[]{'f', 'm', 't', ' '});
        hb.putInt(16);
        hb.putShort((short) 1);   // PCM
        hb.putShort((short) 1);   // Mono
        hb.putInt(sampleRate);
        hb.putInt(sampleRate * 2);
        hb.putShort((short) 2);
        hb.putShort((short) 16);
        hb.put(new byte[]{'d', 'a', 't', 'a'});
        hb.putInt((int) (clampedData & 0xFFFFFFFFL));
        return header;
    }
}
