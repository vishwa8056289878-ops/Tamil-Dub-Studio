package com.vishwa.tamildub.nativebridge;

import android.content.Context;

import com.chaquo.python.PyObject;
import com.chaquo.python.Python;
import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.nl.translate.TranslateLanguage;
import com.google.mlkit.nl.translate.Translation;
import com.google.mlkit.nl.translate.Translator;
import com.google.mlkit.nl.translate.TranslatorOptions;

import org.json.JSONArray;
import org.json.JSONObject;
import org.vosk.LibVosk;
import org.vosk.LogLevel;
import org.vosk.Model;
import org.vosk.Recognizer;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 100% pure offline full-movie English -> Tamil transcriber & voice caster.
 * Streams a 2-3+ hour mono 16 kHz WAV from disk through:
 *   Vosk STT (word timestamps) -> C DSP F0 pitch -> ML Kit EN->TA -> Python Voice Caster
 * Writes results incrementally to a JSONL file to keep RAM tiny regardless of movie length.
 */
public final class OfflineDubEngine {

    private static final int SAMPLE_RATE = 16000;
    private static final long RECREATE_REC_SAMPLES = SAMPLE_RATE * 600L; // Reset recognizer every 10 min

    public interface LineCallback {
        void onProgress(int percent, long processedMs, long totalMs, int lineCount, String lastLinePreview);
    }

    public static final class TranscribeResult {
        public final int lineCount;
        public final int speakerCount;
        public final String speakerMapJson;
        public final File jsonlFile;

        public TranscribeResult(int lineCount, int speakerCount, String speakerMapJson, File jsonlFile) {
            this.lineCount = lineCount;
            this.speakerCount = speakerCount;
            this.speakerMapJson = speakerMapJson;
            this.jsonlFile = jsonlFile;
        }
    }

    private OfflineDubEngine() {}

    public static TranscribeResult transcribeAndTranslateMovie(
            Context context,
            File sourceWav16k,
            File outJsonlFile,
            String overridesJson,
            AtomicBoolean cancelFlag,
            LineCallback cb
    ) throws Exception {
        if (!OfflineModelManager.isVoskReady(context)) {
            throw new IOException("Offline Vosk English model missing. Open Settings -> Download Offline Models first.");
        }

        LibVosk.setLogLevel(LogLevel.WARNINGS);

        TranslatorOptions opts = new TranslatorOptions.Builder()
                .setSourceLanguage(TranslateLanguage.ENGLISH)
                .setTargetLanguage(TranslateLanguage.TAMIL)
                .build();
        Translator translator = Translation.getClient(opts);

        PyObject engine = Python.getInstance().getModule("dub_engine");
        engine.callAttr("reset_stream_caster");

        File modelDir = OfflineModelManager.getVoskModelDir(context);
        Model model = new Model(modelDir.getAbsolutePath());
        Recognizer recognizer = null;

        try (StreamingWavIO.Reader reader = new StreamingWavIO.Reader(sourceWav16k, SAMPLE_RATE);
             BufferedWriter jsonlWriter = new BufferedWriter(new FileWriter(outJsonlFile, false))) {

            long totalSamples = reader.getTotalSamples();
            long totalMs = reader.getDurationMs();
            long cursor = 0L;
            long chunkBaseSample = 0L;
            long nextRecReset = RECREATE_REC_SAMPLES;

            short[] shortBuf = new short[2048];
            int lineIdx = 0;
            String speakerMapJson = "{}";
            int speakerCount = 0;
            long lastUiUpdate = 0L;

            recognizer = new Recognizer(model, SAMPLE_RATE);
            recognizer.setWords(true);

            while (cursor < totalSamples) {
                if (cancelFlag != null && cancelFlag.get()) {
                    throw new IOException("Cancelled by user.");
                }

                // Periodically flush & rebuild recognizer to prevent long-run Vosk slowdown on 2-3hr movies
                if (cursor >= nextRecReset) {
                    String finalJson = recognizer.getFinalResult();
                    int[] updated = handleUtterance(
                            finalJson, chunkBaseSample, reader, translator, engine,
                            overridesJson, lineIdx, jsonlWriter
                    );
                    if (updated != null) {
                        lineIdx = updated[0];
                        speakerCount = updated[1];
                    }
                    recognizer.close();
                    recognizer = new Recognizer(model, SAMPLE_RATE);
                    recognizer.setWords(true);
                    chunkBaseSample = cursor;
                    nextRecReset = cursor + RECREATE_REC_SAMPLES;
                }

                int read = reader.readShortsAt(cursor, shortBuf, shortBuf.length);
                if (read <= 0) break;

                if (recognizer.acceptWaveForm(shortBuf, read)) {
                    String resJson = recognizer.getResult();
                    int[] updated = handleUtterance(
                            resJson, chunkBaseSample, reader, translator, engine,
                            overridesJson, lineIdx, jsonlWriter
                    );
                    if (updated != null) {
                        lineIdx = updated[0];
                        speakerCount = updated[1];
                    }
                }
                cursor += read;

                long now = System.currentTimeMillis();
                if (cb != null && now - lastUiUpdate >= 600L) {
                    lastUiUpdate = now;
                    long procMs = (cursor * 1000L) / SAMPLE_RATE;
                    int pct = totalSamples > 0 ? (int) Math.min(99L, (cursor * 100L) / totalSamples) : 0;
                    cb.onProgress(pct, procMs, totalMs, lineIdx, "");
                }
            }

            if (recognizer != null) {
                String tail = recognizer.getFinalResult();
                int[] updated = handleUtterance(
                        tail, chunkBaseSample, reader, translator, engine,
                        overridesJson, lineIdx, jsonlWriter
                );
                if (updated != null) {
                    lineIdx = updated[0];
                    speakerCount = updated[1];
                }
            }

            speakerMapJson = engine.callAttr("get_stream_speaker_map").toString();
            jsonlWriter.flush();
            return new TranscribeResult(lineIdx, speakerCount, speakerMapJson, outJsonlFile);
        } finally {
            if (recognizer != null) {
                try { recognizer.close(); } catch (Exception ignored) {}
            }
            try { model.close(); } catch (Exception ignored) {}
            try { translator.close(); } catch (Exception ignored) {}
        }
    }

    private static int[] handleUtterance(
            String voskJson,
            long chunkBaseSample,
            StreamingWavIO.Reader reader,
            Translator translator,
            PyObject engine,
            String overridesJson,
            int currentIdx,
            BufferedWriter writer
    ) {
        if (voskJson == null || voskJson.trim().isEmpty()) return null;
        try {
            JSONObject obj = new JSONObject(voskJson);
            String enText = obj.optString("text", "").trim();
            if (enText.isEmpty() || enText.length() < 2) return null;

            double chunkBaseSec = (double) chunkBaseSample / (double) SAMPLE_RATE;
            double startSec = chunkBaseSec;
            double endSec = chunkBaseSec + 1.5;

            JSONArray words = obj.optJSONArray("result");
            if (words != null && words.length() > 0) {
                JSONObject first = words.optJSONObject(0);
                JSONObject last = words.optJSONObject(words.length() - 1);
                if (first != null && last != null) {
                    startSec = chunkBaseSec + first.optDouble("start", 0.0);
                    endSec = chunkBaseSec + last.optDouble("end", first.optDouble("start", 0.0) + 1.0);
                }
            }
            long startMs = Math.max(0L, Math.round(startSec * 1000.0));
            long endMs = Math.max(startMs + 300L, Math.round(endSec * 1000.0));

            // Analyze speaker pitch (F0) on just this utterance slice via native C DSP
            long startSample = (startMs * SAMPLE_RATE) / 1000L;
            int sliceLen = (int) Math.min(SAMPLE_RATE * 10L, ((endMs - startMs) * SAMPLE_RATE) / 1000L);
            float f0 = 0.0f;
            if (sliceLen >= SAMPLE_RATE / 4) {
                short[] slice = new short[sliceLen];
                int got = reader.readShortsAt(startSample, slice, sliceLen);
                if (got >= SAMPLE_RATE / 4) {
                    short[] trim = (got == sliceLen) ? slice : java.util.Arrays.copyOf(slice, got);
                    float[] feat = NativeAudioDsp.analyzePitchAndEnergy(trim, SAMPLE_RATE);
                    f0 = feat[1];
                }
            }

            // Offline ML Kit English -> Tamil translation
            String tamilText = enText;
            try {
                tamilText = Tasks.await(translator.translate(enText), 20, TimeUnit.SECONDS).trim();
            } catch (Exception ignored) {
                // Keep English fallback if ML Kit pack missing so TTS is never silently blank
            }

            String assignedStr = engine.callAttr(
                    "cast_stream_segment",
                    currentIdx,
                    startMs,
                    endMs,
                    enText,
                    tamilText,
                    (double) f0,
                    overridesJson == null ? "{}" : overridesJson
            ).toString();

            JSONObject res = new JSONObject(assignedStr);
            JSONObject segObj = res.getJSONObject("segment");
            int spkCount = res.optInt("speaker_count", 1);

            writer.write(segObj.toString());
            writer.newLine();
            return new int[]{currentIdx + 1, spkCount};
        } catch (Exception e) {
            return null;
        }
    }
}
