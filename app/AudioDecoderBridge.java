package com.vishwa.tamildub.nativebridge;

import android.content.Context;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;

public final class AudioDecoderBridge {

    private static final int TIMEOUT_US = 10_000;

    public interface ProgressCallback {
        void onProgress(int percent, long processedMs, long totalMs);
    }

    private AudioDecoderBridge() {}

    public static File copyUriToCache(Context context, Uri uri, String targetName) throws IOException {
        File outFile = new File(context.getCacheDir(), targetName);
        try (InputStream in = context.getContentResolver().openInputStream(uri);
             FileOutputStream out = new FileOutputStream(outFile)) {
            if (in == null) {
                throw new IOException("Cannot open selected audio/video URI.");
            }
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
        }
        return outFile;
    }

    /**
     * Streams ANY duration audio/video track (even 2-3+ hour movies!) directly to a
     * mono 16-bit PCM WAV file on disk using constant ~2 MB RAM. No 360-second limit.
     * Supports dual-audio MKV/MP4: prefers English track if labeled, else first audio track.
     */
    public static long decodeToMonoWavFile(
            Context context,
            Uri sourceUri,
            File outWavFile,
            int targetSampleRate,
            AtomicBoolean cancelFlag,
            ProgressCallback progressCb
    ) throws IOException {
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec codec = null;
        StreamingWavIO.Writer wavWriter = null;
        try {
            extractor.setDataSource(context, sourceUri, null);
            int chosenTrack = -1;
            int firstAudioTrack = -1;
            MediaFormat chosenFmt = null;
            MediaFormat firstFmt = null;

            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat fmt = extractor.getTrackFormat(i);
                String mime = fmt.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    if (firstAudioTrack < 0) {
                        firstAudioTrack = i;
                        firstFmt = fmt;
                    }
                    String lang = fmt.containsKey(MediaFormat.KEY_LANGUAGE)
                            ? fmt.getString(MediaFormat.KEY_LANGUAGE) : "";
                    if (lang != null && (lang.equalsIgnoreCase("en") || lang.equalsIgnoreCase("eng")
                            || lang.toLowerCase().startsWith("en-"))) {
                        chosenTrack = i;
                        chosenFmt = fmt;
                        break;
                    }
                }
            }
            if (chosenTrack < 0) {
                chosenTrack = firstAudioTrack;
                chosenFmt = firstFmt;
            }
            if (chosenTrack < 0 || chosenFmt == null) {
                throw new IOException("No audio track found in selected file.");
            }

            long totalDurationUs = chosenFmt.containsKey(MediaFormat.KEY_DURATION)
                    ? chosenFmt.getLong(MediaFormat.KEY_DURATION) : 0L;
            long totalMs = totalDurationUs > 0 ? totalDurationUs / 1000L : 0L;

            extractor.selectTrack(chosenTrack);
            String mime = chosenFmt.getString(MediaFormat.KEY_MIME);
            if (mime == null) throw new IOException("Missing MIME type on audio track.");

            int srcRate = chosenFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)
                    ? chosenFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) : targetSampleRate;
            int srcChannels = chosenFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                    ? Math.max(1, chosenFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)) : 1;
            int pcmEncoding = AudioFormat.ENCODING_PCM_16BIT;

            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(chosenFmt, null, null, 0);
            codec.start();

            wavWriter = new StreamingWavIO.Writer(outWavFile, targetSampleRate);
            short[] chunkBuf = new short[16384];
            int chunkPos = 0;

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            boolean outputDone = false;
            double resamplePhase = 0.0;
            float prevSample = 0.0f;
            boolean hasPrev = false;
            long lastReportMs = 0L;

            while (!outputDone) {
                if (cancelFlag != null && cancelFlag.get()) {
                    throw new IOException("Cancelled by user.");
                }

                if (!inputDone) {
                    int inIndex = codec.dequeueInputBuffer(TIMEOUT_US);
                    if (inIndex >= 0) {
                        ByteBuffer inBuf = codec.getInputBuffer(inIndex);
                        if (inBuf != null) {
                            int sampleSize = extractor.readSampleData(inBuf, 0);
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(
                                        inIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                );
                                inputDone = true;
                            } else {
                                long pts = extractor.getSampleTime();
                                codec.queueInputBuffer(inIndex, 0, sampleSize, pts, 0);
                                extractor.advance();
                            }
                        }
                    }
                }

                int outIndex = codec.dequeueOutputBuffer(info, TIMEOUT_US);
                if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat outFmt = codec.getOutputFormat();
                    if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        srcRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    }
                    if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        srcChannels = Math.max(1, outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT));
                    }
                    if (outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                        pcmEncoding = outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING);
                    }
                } else if (outIndex >= 0) {
                    ByteBuffer outBuf = codec.getOutputBuffer(outIndex);
                    if (outBuf != null && info.size > 0) {
                        outBuf.position(info.offset);
                        outBuf.limit(info.offset + info.size);
                        outBuf.order(ByteOrder.LITTLE_ENDIAN);

                        boolean isFloat = (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT);
                        int bytesPerSample = isFloat ? 4 : 2;
                        int frameCount = info.size / (bytesPerSample * srcChannels);

                        for (int f = 0; f < frameCount; f++) {
                            float acc = 0.0f;
                            for (int c = 0; c < srcChannels; c++) {
                                acc += isFloat ? outBuf.getFloat() : (outBuf.getShort() / 32768.0f);
                            }
                            float mono = acc / srcChannels;

                            if (srcRate == targetSampleRate) {
                                chunkBuf[chunkPos++] = floatToShort(mono);
                                if (chunkPos >= chunkBuf.length) {
                                    wavWriter.writeShorts(chunkBuf, chunkPos);
                                    chunkPos = 0;
                                }
                            } else {
                                double step = (double) srcRate / (double) targetSampleRate;
                                if (!hasPrev) {
                                    prevSample = mono;
                                    hasPrev = true;
                                } else {
                                    while (resamplePhase <= 1.0) {
                                        float interp = (float) (prevSample + (mono - prevSample) * resamplePhase);
                                        chunkBuf[chunkPos++] = floatToShort(interp);
                                        if (chunkPos >= chunkBuf.length) {
                                            wavWriter.writeShorts(chunkBuf, chunkPos);
                                            chunkPos = 0;
                                        }
                                        resamplePhase += step;
                                    }
                                    resamplePhase -= 1.0;
                                    prevSample = mono;
                                }
                            }
                        }

                        long nowMs = System.currentTimeMillis();
                        if (progressCb != null && nowMs - lastReportMs >= 450L) {
                            lastReportMs = nowMs;
                            long processedMs = (wavWriter.getSampleCount() * 1000L) / targetSampleRate;
                            int pct = totalMs > 0
                                    ? (int) Math.min(99L, (processedMs * 100L) / totalMs) : 0;
                            progressCb.onProgress(pct, processedMs, totalMs);
                        }
                    }

                    codec.releaseOutputBuffer(outIndex, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true;
                    }
                }
            }

            if (chunkPos > 0) {
                wavWriter.writeShorts(chunkBuf, chunkPos);
            }
            long totalSamples = wavWriter.getSampleCount();
            wavWriter.close();
            wavWriter = null;
            return (totalSamples * 1000L) / targetSampleRate;
        } finally {
            if (wavWriter != null) {
                try { wavWriter.close(); } catch (Exception ignored) {}
            }
            if (codec != null) {
                try { codec.stop(); } catch (Exception ignored) {}
                try { codec.release(); } catch (Exception ignored) {}
            }
            extractor.release();
        }
    }

    /** Short in-memory decoder strictly for TTS segment clips (< 60s). */
    public static short[] decodeFileToMonoPcm(File audioFile, int targetSampleRate, int maxSeconds)
            throws IOException {
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec codec = null;
        try {
            extractor.setDataSource(audioFile.getAbsolutePath());
            int audioTrack = -1;
            MediaFormat inputFormat = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat fmt = extractor.getTrackFormat(i);
                String mime = fmt.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    audioTrack = i;
                    inputFormat = fmt;
                    break;
                }
            }
            if (audioTrack < 0 || inputFormat == null) {
                throw new IOException("No audio track found in file: " + audioFile.getName());
            }

            extractor.selectTrack(audioTrack);
            String mime = inputFormat.getString(MediaFormat.KEY_MIME);
            if (mime == null) throw new IOException("Missing MIME type on audio track.");

            int srcRate = inputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)
                    ? inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE) : targetSampleRate;
            int srcChannels = inputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                    ? Math.max(1, inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)) : 1;
            int pcmEncoding = AudioFormat.ENCODING_PCM_16BIT;

            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(inputFormat, null, null, 0);
            codec.start();

            long maxSamples = maxSeconds > 0 ? (long) targetSampleRate * maxSeconds : Long.MAX_VALUE;
            ShortBufferList outSamples = new ShortBufferList(targetSampleRate * 4);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            boolean outputDone = false;
            double resamplePhase = 0.0;
            float prevSample = 0.0f;
            boolean hasPrev = false;

            while (!outputDone) {
                if (!inputDone) {
                    int inIndex = codec.dequeueInputBuffer(TIMEOUT_US);
                    if (inIndex >= 0) {
                        ByteBuffer inBuf = codec.getInputBuffer(inIndex);
                        if (inBuf != null) {
                            int sampleSize = extractor.readSampleData(inBuf, 0);
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(
                                        inIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                );
                                inputDone = true;
                            } else {
                                codec.queueInputBuffer(inIndex, 0, sampleSize, extractor.getSampleTime(), 0);
                                extractor.advance();
                            }
                        }
                    }
                }
                int outIndex = codec.dequeueOutputBuffer(info, TIMEOUT_US);
                if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat outFmt = codec.getOutputFormat();
                    if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        srcRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    }
                    if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        srcChannels = Math.max(1, outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT));
                    }
                    if (outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                        pcmEncoding = outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING);
                    }
                } else if (outIndex >= 0) {
                    ByteBuffer outBuf = codec.getOutputBuffer(outIndex);
                    if (outBuf != null && info.size > 0) {
                        outBuf.position(info.offset);
                        outBuf.limit(info.offset + info.size);
                        outBuf.order(ByteOrder.LITTLE_ENDIAN);
                        boolean isFloat = (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT);
                        int bytesPerSample = isFloat ? 4 : 2;
                        int frameCount = info.size / (bytesPerSample * srcChannels);

                        for (int f = 0; f < frameCount; f++) {
                            float acc = 0.0f;
                            for (int c = 0; c < srcChannels; c++) {
                                acc += isFloat ? outBuf.getFloat() : (outBuf.getShort() / 32768.0f);
                            }
                            float mono = acc / srcChannels;
                            if (srcRate == targetSampleRate) {
                                if (outSamples.size >= maxSamples) { outputDone = true; break; }
                                outSamples.add(floatToShort(mono));
                            } else {
                                double step = (double) srcRate / (double) targetSampleRate;
                                if (!hasPrev) { prevSample = mono; hasPrev = true; continue; }
                                while (resamplePhase <= 1.0 && outSamples.size < maxSamples) {
                                    float interp = (float) (prevSample + (mono - prevSample) * resamplePhase);
                                    outSamples.add(floatToShort(interp));
                                    resamplePhase += step;
                                }
                                resamplePhase -= 1.0;
                                prevSample = mono;
                                if (outSamples.size >= maxSamples) { outputDone = true; break; }
                            }
                        }
                    }
                    codec.releaseOutputBuffer(outIndex, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true;
                    }
                }
            }
            return outSamples.toArray();
        } finally {
            if (codec != null) {
                try { codec.stop(); } catch (Exception ignored) {}
                try { codec.release(); } catch (Exception ignored) {}
            }
            extractor.release();
        }
    }

    private static short floatToShort(float v) {
        float clamped = Math.max(-1.0f, Math.min(1.0f, v));
        return (short) Math.round(clamped * 32767.0f);
    }

    private static final class ShortBufferList {
        short[] data;
        int size = 0;

        ShortBufferList(int initialCapacity) {
            this.data = new short[Math.max(1024, initialCapacity)];
        }

        void add(short s) {
            if (size == data.length) {
                data = Arrays.copyOf(data, data.length + Math.max(4096, data.length / 2));
            }
            data[size++] = s;
        }

        short[] toArray() {
            return Arrays.copyOf(data, size);
        }
    }
}
