package com.vishwa.tamildub.nativebridge;

import com.vishwa.tamildub.model.DubSegment;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Memory-safe 3-hour movie dubbing renderer:
 * Reads dialogue segments sequentially from JSONL, synthesizes Tamil speech via
 * offline Android TTS (or optional remote TTS), runs C DSP cinema character FX,
 * and mixes in 1-second windows directly to disk with envelope ducking + soft limiting.
 */
public final class StreamingMovieMixer {

    public interface LineSynthesizer {
        /** Writes raw Tamil TTS audio into outFile; returns true if successful. */
        boolean synthesize(DubSegment seg, File outFile, String[] errOut);
    }

    public interface ProgressCallback {
        void onProgress(int percent, int renderedLines, long mixedMs, long totalMs, String logMsg);
    }

    private static final class ActiveClip {
        final long startSample;
        final short[] pcm;
        ActiveClip(long startSample, short[] pcm) {
            this.startSample = startSample;
            this.pcm = pcm;
        }
    }

    private StreamingMovieMixer() {}

    public static int mixMovieFromJsonl(
            File sourceWav16k,
            File segmentsJsonl,
            File outDubWav16k,
            File tmpDir,
            int sampleRate,
            float bgDuckFactor,
            LineSynthesizer synthesizer,
            AtomicBoolean cancelFlag,
            ProgressCallback cb
    ) throws IOException {
        if (!tmpDir.exists()) tmpDir.mkdirs();
        File tmpSegRaw = new File(tmpDir, "seg_tts_raw.wav");

        try (StreamingWavIO.Reader bgReader = new StreamingWavIO.Reader(sourceWav16k, sampleRate);
             StreamingWavIO.Writer outWriter = new StreamingWavIO.Writer(outDubWav16k, sampleRate);
             BufferedReader segReader = new BufferedReader(new FileReader(segmentsJsonl))) {

            long totalSamples = bgReader.getTotalSamples();
            long totalMs = bgReader.getDurationMs();
            int windowSize = sampleRate; // 1-second streaming window
            short[] bgBuf = new short[windowSize];
            short[] voiceBuf = new short[windowSize];
            List<ActiveClip> activeClips = new ArrayList<>();

            long cursorSample = 0L;
            long lastVoiceEndSample = 0L;
            int renderedCount = 0;
            int failedCount = 0;
            String lastError = "";

            DubSegment pendingSeg = readNextSegment(segReader);

            while (cursorSample < totalSamples || !activeClips.isEmpty() || pendingSeg != null) {
                if (cancelFlag != null && cancelFlag.get()) {
                    throw new IOException("Cancelled by user.");
                }

                long windowEnd = cursorSample + windowSize;

                // Synthesize upcoming segments whose start falls within or before windowEnd + 0.5s
                while (pendingSeg != null
                        && ((pendingSeg.getStartMs() * (long) sampleRate) / 1000L) <= windowEnd + (sampleRate / 2)) {
                    String text = pendingSeg.getTamilText().trim();
                    if (text.isEmpty()) text = pendingSeg.getOriginalText().trim();
                    if (!text.isEmpty() && !text.startsWith("[")) {
                        String[] errBuf = new String[]{""};
                        boolean ok = synthesizer.synthesize(pendingSeg, tmpSegRaw, errBuf);
                        if (ok && tmpSegRaw.exists() && tmpSegRaw.length() > 44) {
                            try {
                                short[] rawPcm = AudioDecoderBridge.decodeFileToMonoPcm(tmpSegRaw, sampleRate, 45);
                                short[] shaped = NativeAudioDsp.applyCinemaVoiceFx(
                                        rawPcm,
                                        sampleRate,
                                        pendingSeg.getPitchFactor(),
                                        pendingSeg.getBassDb(),
                                        pendingSeg.getTrebleDb(),
                                        pendingSeg.getDrive(),
                                        pendingSeg.getReverbMix(),
                                        1.15f
                                );
                                applyFade(shaped, sampleRate);
                                short[] leveled = NativeAudioDsp.normalizeAndLimit(shaped, 0.88f);

                                long startS = (pendingSeg.getStartMs() * (long) sampleRate) / 1000L;
                                if (startS < lastVoiceEndSample) {
                                    startS = lastVoiceEndSample + (sampleRate * 50L / 1000L);
                                }
                                lastVoiceEndSample = startS + leveled.length;
                                activeClips.add(new ActiveClip(startS, leveled));
                                renderedCount++;
                            } catch (Exception e) {
                                failedCount++;
                                lastError = e.getMessage() == null ? "Decode failed" : e.getMessage();
                            }
                        } else {
                            failedCount++;
                            if (errBuf[0] != null && !errBuf[0].isEmpty()) lastError = errBuf[0];
                        }
                    }
                    pendingSeg = readNextSegment(segReader);

                    if (renderedCount == 0 && failedCount >= 5) {
                        throw new IOException("Tamil TTS failed on first 5 lines: " + lastError);
                    }
                }

                int bgLen = 0;
                if (cursorSample < totalSamples) {
                    bgLen = bgReader.readShortsAt(cursorSample, bgBuf, windowSize);
                }
                int outLen = bgLen;
                if (outLen <= 0 && !activeClips.isEmpty()) {
                    outLen = windowSize;
                }
                if (outLen <= 0) {
                    // Jump cleanly if only far-future pending segments remain
                    if (pendingSeg != null && cursorSample < totalSamples) {
                        continue;
                    }
                    break;
                }

                java.util.Arrays.fill(voiceBuf, 0, outLen, (short) 0);
                Iterator<ActiveClip> it = activeClips.iterator();
                while (it.hasNext()) {
                    ActiveClip clip = it.next();
                    long clipEnd = clip.startSample + clip.pcm.length;
                    if (clipEnd <= cursorSample) {
                        it.remove();
                        continue;
                    }
                    if (clip.startSample < cursorSample + outLen) {
                        long overlapStart = Math.max(cursorSample, clip.startSample);
                        long overlapEnd = Math.min(cursorSample + outLen, clipEnd);
                        for (long s = overlapStart; s < overlapEnd; s++) {
                            int vIdx = (int) (s - cursorSample);
                            int cIdx = (int) (s - clip.startSample);
                            int sum = voiceBuf[vIdx] + clip.pcm[cIdx];
                            voiceBuf[vIdx] = (short) Math.max(-32768, Math.min(32767, sum));
                        }
                    }
                }

                short[] bgSlice = (bgLen == outLen)
                        ? bgBuf
                        : (bgLen > 0 ? java.util.Arrays.copyOf(bgBuf, bgLen) : new short[0]);
                short[] vxSlice = (outLen == voiceBuf.length) ? voiceBuf : java.util.Arrays.copyOf(voiceBuf, outLen);

                short[] mixed = NativeAudioDsp.mixDubWithBackground(bgSlice, vxSlice, bgDuckFactor, 0.72f, sampleRate);
                short[] finalChunk = NativeAudioDsp.softLimit(mixed, 1.0f, 0.96f);
                outWriter.writeShorts(finalChunk, finalChunk.length);

                cursorSample += outLen;

                if (cb != null && (cursorSample % (sampleRate * 5L) == 0L || cursorSample >= totalSamples)) {
                    long mixedMs = (cursorSample * 1000L) / sampleRate;
                    int pct = totalSamples > 0 ? (int) Math.min(99L, (cursorSample * 100L) / totalSamples) : 0;
                    String note = (failedCount > 0 && renderedCount > 0)
                            ? ("Mixed " + renderedCount + " lines (" + failedCount + " skipped)")
                            : ("Mixed " + renderedCount + " Tamil lines");
                    cb.onProgress(pct, renderedCount, mixedMs, totalMs, note);
                }
            }

            if (renderedCount == 0) {
                throw new IOException("No Tamil speech was generated. " + lastError);
            }
            return renderedCount;
        } finally {
            tmpSegRaw.delete();
        }
    }

    private static DubSegment readNextSegment(BufferedReader br) {
        try {
            String line;
            while ((line = br.readLine()) != null) {
                String t = line.trim();
                if (t.isEmpty()) continue;
                return DubSegment.Companion.fromJson(new JSONObject(t));
            }
        } catch (Exception ignored) {}
        return null;
    }

    private static void applyFade(short[] pcm, int sampleRate) {
        int fade = Math.min(pcm.length / 4, (sampleRate * 10) / 1000);
        if (fade <= 1) return;
        for (int i = 0; i < fade; i++) {
            float w = (float) i / (float) fade;
            pcm[i] = (short) (pcm[i] * w);
            int tail = pcm.length - 1 - i;
            pcm[tail] = (short) (pcm[tail] * w);
        }
    }
}
