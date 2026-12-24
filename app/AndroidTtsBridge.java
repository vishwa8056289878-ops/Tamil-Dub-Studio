package com.vishwa.tamildub.nativebridge;

import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;

import java.io.File;
import java.io.IOException;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Hardened offline Tamil TTS engine tailored for HyperOS / Xiaomi / Android 11-15:
 * - Falls back explicitly to Google Speech Services ("com.google.android.tts").
 * - Inspects getVoices() to pick an INSTALLED offline Tamil voice (!isNetworkConnectionRequired
 *   and no KEY_FEATURE_NOT_INSTALLED), without overwriting it via setLanguage() afterwards.
 * - Uses ParcelFileDescriptor on API 30+ to avoid file-path permission rejections.
 */
public final class AndroidTtsBridge {

    public static final String GOOGLE_TTS_PKG = "com.google.android.tts";

    private final Context appContext;
    private volatile TextToSpeech tts;
    private volatile Voice offlineTamilVoice;
    private volatile boolean initialized = false;
    private volatile boolean tamilAvailable = false;
    private volatile String activeEngine = "";
    private volatile String lastDiagnostic = "Not initialized yet.";

    public AndroidTtsBridge(Context context) {
        this.appContext = context.getApplicationContext();
    }

    public synchronized boolean ensureInitialized() {
        if (initialized && tts != null && tamilAvailable) return true;

        shutdownInternal();

        // Attempt 1: System default engine
        if (tryInitEngine(null)) {
            return true;
        }
        // Attempt 2: Explicitly bind Google Speech Recognition & Synthesis
        if (!GOOGLE_TTS_PKG.equals(activeEngine)) {
            shutdownInternal();
            if (tryInitEngine(GOOGLE_TTS_PKG)) {
                return true;
            }
        }
        initialized = true;
        return false;
    }

    private boolean tryInitEngine(String enginePkg) {
        CountDownLatch initLatch = new CountDownLatch(1);
        AtomicBoolean initOk = new AtomicBoolean(false);
        Handler main = new Handler(Looper.getMainLooper());
        main.post(() -> {
            TextToSpeech.OnInitListener listener = status -> {
                initOk.set(status == TextToSpeech.SUCCESS);
                initLatch.countDown();
            };
            tts = (enginePkg == null)
                    ? new TextToSpeech(appContext, listener)
                    : new TextToSpeech(appContext, listener, enginePkg);
        });

        try {
            if (!initLatch.await(10, TimeUnit.SECONDS)) {
                lastDiagnostic = "TTS init timed out for engine=" + (enginePkg == null ? "default" : enginePkg);
                return false;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }

        if (!initOk.get() || tts == null) {
            lastDiagnostic = "TTS engine failed to start: " + (enginePkg == null ? "default" : enginePkg);
            return false;
        }

        activeEngine = safeDefaultEngine(enginePkg);

        // Scan getVoices() for a genuinely offline + installed Tamil voice
        Voice bestLocal = null;
        Voice anyTamil = null;
        int taVoiceCount = 0;
        try {
            Set<Voice> voices = tts.getVoices();
            if (voices != null) {
                for (Voice v : voices) {
                    Locale loc = v.getLocale();
                    if (loc == null) continue;
                    String lang = loc.getLanguage();
                    if (!"ta".equalsIgnoreCase(lang) && !"tam".equalsIgnoreCase(lang)) continue;
                    taVoiceCount++;
                    Set<String> features = v.getFeatures();
                    boolean notInstalled = features != null
                            && features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED);
                    boolean needsNet = v.isNetworkConnectionRequired();
                    if (!needsNet && !notInstalled) {
                        if (bestLocal == null || "IN".equalsIgnoreCase(loc.getCountry())) {
                            bestLocal = v;
                        }
                    } else if (anyTamil == null) {
                        anyTamil = v;
                    }
                }
            }
        } catch (Exception ignored) {}

        if (bestLocal != null) {
            int setRes = tts.setVoice(bestLocal);
            if (setRes == TextToSpeech.SUCCESS) {
                offlineTamilVoice = bestLocal;
                tamilAvailable = true;
                initialized = true;
                lastDiagnostic = "READY offline voice=" + bestLocal.getName() + " engine=" + activeEngine;
                return true;
            }
        }

        // Fallback check via isLanguageAvailable (do not call if setVoice succeeded)
        Locale taIn = new Locale("ta", "IN");
        int avail = tts.isLanguageAvailable(taIn);
        if (avail >= TextToSpeech.LANG_AVAILABLE) {
            int setLang = tts.setLanguage(taIn);
            if (setLang >= TextToSpeech.LANG_AVAILABLE) {
                tamilAvailable = true;
                initialized = true;
                lastDiagnostic = "READY (locale fallback, taVoices=" + taVoiceCount
                        + ", avail=" + avail + ") engine=" + activeEngine;
                return true;
            }
        }

        String hint;
        if (anyTamil != null) {
            hint = "Tamil voice listed (" + anyTamil.getName()
                    + ") but voice data NOT downloaded/offline! Install Tamil (India) in Google Speech Services.";
        } else {
            hint = "No offline Tamil voice on engine=" + activeEngine
                    + " (taVoices=" + taVoiceCount + ", isLangAvail=" + avail + ").";
        }
        lastDiagnostic = hint;
        tamilAvailable = false;
        return false;
    }

    private String safeDefaultEngine(String requested) {
        if (requested != null) return requested;
        try {
            String e = tts != null ? tts.getDefaultEngine() : "";
            return e == null ? "" : e;
        } catch (Exception e) {
            return "";
        }
    }

    public boolean isTamilAvailable() {
        return tamilAvailable;
    }

    public String getDiagnostics() {
        return lastDiagnostic;
    }

    public synchronized boolean synthesizeToWav(
            String text, float pitch, float speechRate, File outFile, String[] errOut
    ) {
        if (!ensureInitialized() || tts == null) {
            if (errOut != null && errOut.length > 0) errOut[0] = lastDiagnostic;
            return false;
        }
        String clean = (text == null) ? "" : text.trim();
        if (clean.isEmpty()) {
            if (errOut != null && errOut.length > 0) errOut[0] = "Empty Tamil text.";
            return false;
        }

        // Re-assert chosen local offline voice so Android never silently swaps back
        if (offlineTamilVoice != null) {
            try { tts.setVoice(offlineTamilVoice); } catch (Exception ignored) {}
        }

        try {
            File parent = outFile.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            if (outFile.exists()) outFile.delete();
            outFile.createNewFile();
        } catch (IOException io) {
            if (errOut != null && errOut.length > 0) errOut[0] = "Temp file error: " + io.getMessage();
            return false;
        }

        String uttId = "dub_" + UUID.randomUUID().toString();
        CountDownLatch doneLatch = new CountDownLatch(1);
        AtomicBoolean ok = new AtomicBoolean(false);
        AtomicReference<String> errorRef = new AtomicReference<>("");

        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override
            public void onStart(String utteranceId) {}

            @Override
            public void onDone(String utteranceId) {
                if (uttId.equals(utteranceId)) {
                    ok.set(outFile.exists() && outFile.length() > 44);
                    doneLatch.countDown();
                }
            }

            @Override
            @Deprecated
            public void onError(String utteranceId) {
                if (uttId.equals(utteranceId)) {
                    errorRef.set("TTS synthesis error (unknown code).");
                    doneLatch.countDown();
                }
            }

            @Override
            public void onError(String utteranceId, int errorCode) {
                if (uttId.equals(utteranceId)) {
                    errorRef.set("TTS error " + errorCodeName(errorCode) + " (" + errorCode + ")");
                    doneLatch.countDown();
                }
            }
        });

        tts.setPitch(Math.max(0.5f, Math.min(1.6f, pitch)));
        tts.setSpeechRate(Math.max(0.6f, Math.min(1.5f, speechRate)));
        Bundle params = new Bundle();

        ParcelFileDescriptor pfd = null;
        int queued;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                pfd = ParcelFileDescriptor.open(
                        outFile,
                        ParcelFileDescriptor.MODE_CREATE
                                | ParcelFileDescriptor.MODE_TRUNCATE
                                | ParcelFileDescriptor.MODE_WRITE_ONLY
                );
                queued = tts.synthesizeToFile(clean, params, pfd, uttId);
            } else {
                queued = tts.synthesizeToFile(clean, params, outFile, uttId);
            }

            if (queued != TextToSpeech.SUCCESS) {
                if (errOut != null && errOut.length > 0) {
                    errOut[0] = "synthesizeToFile rejected (" + queued + ") | " + lastDiagnostic;
                }
                return false;
            }

            boolean finished = doneLatch.await(35, TimeUnit.SECONDS);
            if (!finished) {
                if (errOut != null && errOut.length > 0) {
                    errOut[0] = "TTS timed out after 35s | " + lastDiagnostic;
                }
                return false;
            }
        } catch (Exception e) {
            if (errOut != null && errOut.length > 0) errOut[0] = "TTS exception: " + e.getMessage();
            return false;
        } finally {
            if (pfd != null) {
                try { pfd.close(); } catch (IOException ignored) {}
            }
        }

        if (!ok.get() && errOut != null && errOut.length > 0) {
            String msg = errorRef.get();
            errOut[0] = (msg.isEmpty() ? "TTS wrote empty audio file." : msg) + " | " + lastDiagnostic;
        }
        return ok.get();
    }

    private static String errorCodeName(int code) {
        switch (code) {
            case TextToSpeech.ERROR_SYNTHESIS: return "ERROR_SYNTHESIS";
            case TextToSpeech.ERROR_SERVICE: return "ERROR_SERVICE";
            case TextToSpeech.ERROR_OUTPUT: return "ERROR_OUTPUT";
            case TextToSpeech.ERROR_NETWORK: return "ERROR_NETWORK";
            case TextToSpeech.ERROR_NETWORK_TIMEOUT: return "ERROR_NETWORK_TIMEOUT";
            case TextToSpeech.ERROR_INVALID_REQUEST: return "ERROR_INVALID_REQUEST";
            case TextToSpeech.ERROR_NOT_INSTALLED_YET: return "ERROR_NOT_INSTALLED_YET";
            default: return "ERROR";
        }
    }

    private void shutdownInternal() {
        if (tts != null) {
            try { tts.stop(); } catch (Exception ignored) {}
            try { tts.shutdown(); } catch (Exception ignored) {}
            tts = null;
        }
        offlineTamilVoice = null;
        tamilAvailable = false;
    }

    public synchronized void shutdown() {
        shutdownInternal();
        initialized = false;
    }
}
