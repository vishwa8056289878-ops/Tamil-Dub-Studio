package com.vishwa.tamildub.nativebridge;

import android.content.Context;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.common.model.DownloadConditions;
import com.google.mlkit.common.model.RemoteModelManager;
import com.google.mlkit.nl.translate.TranslateLanguage;
import com.google.mlkit.nl.translate.TranslateRemoteModel;
import com.google.mlkit.nl.translate.Translation;
import com.google.mlkit.nl.translate.Translator;
import com.google.mlkit.nl.translate.TranslatorOptions;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Manages the two one-time offline model packs (~70 MB total):
 * 1) Vosk English STT model (~40 MB zip -> filesDir/vosk-model-en)
 * 2) Google ML Kit On-Device EN -> TA Translation model (~30 MB)
 * Once installed, movie dubbing runs with Wi-Fi and mobile data turned completely OFF.
 */
public final class OfflineModelManager {

    public static final String VOSK_MODEL_URL =
            "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip";
    private static final String VOSK_DIR_NAME = "vosk-model-en";

    public interface StatusCallback {
        void onProgress(String message, int percent);
    }

    private OfflineModelManager() {}

    public static File getVoskModelDir(Context context) {
        File internal = new File(context.getFilesDir(), VOSK_DIR_NAME);
        if (isValidVoskDir(internal)) return internal;
        File ext = context.getExternalFilesDir(null);
        if (ext != null) {
            File extDir = new File(ext, VOSK_DIR_NAME);
            if (isValidVoskDir(extDir)) return extDir;
        }
        return internal;
    }

    public static boolean isVoskReady(Context context) {
        return isValidVoskDir(getVoskModelDir(context));
    }

    private static boolean isValidVoskDir(File dir) {
        if (dir == null || !dir.isDirectory()) return false;
        File am = new File(dir, "am");
        File conf = new File(dir, "conf");
        return am.isDirectory() && conf.isDirectory();
    }

    public static boolean isMlKitTamilReady() {
        try {
            TranslateRemoteModel taModel = new TranslateRemoteModel.Builder(TranslateLanguage.TAMIL).build();
            return Boolean.TRUE.equals(
                    Tasks.await(RemoteModelManager.getInstance().isModelDownloaded(taModel), 10, TimeUnit.SECONDS)
            );
        } catch (Exception e) {
            return false;
        }
    }

    public static void downloadAllOfflineModels(Context context, StatusCallback cb) throws Exception {
        if (!isVoskReady(context)) {
            downloadAndExtractVosk(context, cb);
        } else if (cb != null) {
            cb.onProgress("Vosk English STT model already installed.", 55);
        }

        if (cb != null) cb.onProgress("Downloading ML Kit English->Tamil offline pack (~30 MB)...", 65);
        TranslatorOptions opts = new TranslatorOptions.Builder()
                .setSourceLanguage(TranslateLanguage.ENGLISH)
                .setTargetLanguage(TranslateLanguage.TAMIL)
                .build();
        Translator translator = Translation.getClient(opts);
        try {
            DownloadConditions cond = new DownloadConditions.Builder().build();
            Tasks.await(translator.downloadModelIfNeeded(cond), 5, TimeUnit.MINUTES);
        } finally {
            translator.close();
        }
        if (cb != null) cb.onProgress("All offline models ready! Airplane-mode dubbing unlocked.", 100);
    }

    private static void downloadAndExtractVosk(Context context, StatusCallback cb) throws IOException {
        File zipFile = new File(context.getCacheDir(), "vosk_en_small.zip");
        File targetDir = new File(context.getFilesDir(), VOSK_DIR_NAME);
        File tmpExtract = new File(context.getCacheDir(), "vosk_extract_tmp");

        if (cb != null) cb.onProgress("Downloading Vosk English STT model (~40 MB)...", 5);
        HttpURLConnection conn = (HttpURLConnection) new URL(VOSK_MODEL_URL).openConnection();
        conn.setInstanceFollowRedirects(true);
        conn.setConnectTimeout(20_000);
        conn.setReadTimeout(60_000);
        int code = conn.getResponseCode();
        if (code != HttpURLConnection.HTTP_OK) {
            throw new IOException("Vosk download failed with HTTP " + code);
        }

        long total = conn.getContentLengthLong();
        try (InputStream in = new BufferedInputStream(conn.getInputStream());
             FileOutputStream out = new FileOutputStream(zipFile)) {
            byte[] buf = new byte[32 * 1024];
            long read = 0L;
            int n;
            int lastPct = 0;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
                read += n;
                if (total > 0 && cb != null) {
                    int pct = 5 + (int) ((read * 40L) / total);
                    if (pct != lastPct) {
                        lastPct = pct;
                        cb.onProgress("Downloading Vosk English STT: " + (read / (1024 * 1024)) + " MB", pct);
                    }
                }
            }
        } finally {
            conn.disconnect();
        }

        if (cb != null) cb.onProgress("Extracting Vosk English STT model...", 48);
        deleteRecursively(tmpExtract);
        if (!tmpExtract.mkdirs()) throw new IOException("Cannot create extract directory.");

        String tmpCanonical = tmpExtract.getCanonicalPath() + File.separator;
        try (ZipInputStream zis = new ZipInputStream(new BufferedInputStream(new java.io.FileInputStream(zipFile)))) {
            ZipEntry entry;
            byte[] buf = new byte[32 * 1024];
            while ((entry = zis.getNextEntry()) != null) {
                File outFile = new File(tmpExtract, entry.getName());
                if (!outFile.getCanonicalPath().startsWith(tmpCanonical)) {
                    throw new IOException("Blocked unsafe zip entry: " + entry.getName());
                }
                if (entry.isDirectory()) {
                    outFile.mkdirs();
                } else {
                    File parent = outFile.getParentFile();
                    if (parent != null && !parent.exists()) parent.mkdirs();
                    try (FileOutputStream fos = new FileOutputStream(outFile)) {
                        int n;
                        while ((n = zis.read(buf)) != -1) fos.write(buf, 0, n);
                    }
                }
                zis.closeEntry();
            }
        }

        // Move the single inner extracted folder to filesDir/vosk-model-en
        File[] children = tmpExtract.listFiles();
        File rootModel = tmpExtract;
        if (children != null && children.length == 1 && children[0].isDirectory()) {
            rootModel = children[0];
        }
        if (!isValidVoskDir(rootModel)) {
            throw new IOException("Extracted Vosk model directory is incomplete.");
        }
        deleteRecursively(targetDir);
        if (!rootModel.renameTo(targetDir)) {
            copyRecursively(rootModel, targetDir);
        }
        deleteRecursively(tmpExtract);
        zipFile.delete();
        if (cb != null) cb.onProgress("Vosk English STT installed.", 56);
    }

    private static void copyRecursively(File src, File dst) throws IOException {
        if (src.isDirectory()) {
            if (!dst.exists()) dst.mkdirs();
            File[] items = src.listFiles();
            if (items != null) {
                for (File item : items) {
                    copyRecursively(item, new File(dst, item.getName()));
                }
            }
        } else {
            try (InputStream in = new java.io.FileInputStream(src);
                 FileOutputStream out = new FileOutputStream(dst)) {
                byte[] buf = new byte[32 * 1024];
                int n;
                while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            }
        }
    }

    private static void deleteRecursively(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] list = f.listFiles();
            if (list != null) {
                for (File c : list) deleteRecursively(c);
            }
        }
        f.delete();
    }
}
