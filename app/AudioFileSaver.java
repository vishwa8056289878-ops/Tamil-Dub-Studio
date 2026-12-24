package com.vishwa.tamildub.nativebridge;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;

public final class AudioFileSaver {

    public static final String FOLDER_NAME = "TamilDubStudio";

    private AudioFileSaver() {}

    public static String saveWavToMusic(Context context, File sourceWav, String displayName)
            throws IOException {
        if (!displayName.endsWith(".wav")) {
            displayName = displayName + ".wav";
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentResolver resolver = context.getContentResolver();
            ContentValues values = new ContentValues();
            values.put(MediaStore.Audio.Media.DISPLAY_NAME, displayName);
            values.put(MediaStore.Audio.Media.MIME_TYPE, "audio/wav");
            values.put(MediaStore.Audio.Media.RELATIVE_PATH,
                    Environment.DIRECTORY_MUSIC + "/" + FOLDER_NAME);
            values.put(MediaStore.Audio.Media.IS_PENDING, 1);

            Uri uri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values);
            if (uri == null) {
                throw new IOException("MediaStore returned null URI.");
            }
            try (OutputStream out = resolver.openOutputStream(uri);
                 FileInputStream in = new FileInputStream(sourceWav)) {
                if (out == null) throw new IOException("Unable to open MediaStore output stream.");
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) != -1) {
                    out.write(buf, 0, n);
                }
            } catch (IOException e) {
                resolver.delete(uri, null, null);
                throw e;
            }
            values.clear();
            values.put(MediaStore.Audio.Media.IS_PENDING, 0);
            resolver.update(uri, values, null, null);
            return "Music/" + FOLDER_NAME + "/" + displayName;
        } else {
            File dir = new File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
                    FOLDER_NAME
            );
            if (!dir.exists() && !dir.mkdirs()) {
                throw new IOException("Could not create folder: " + dir.getAbsolutePath());
            }
            File dst = new File(dir, displayName);
            try (FileInputStream in = new FileInputStream(sourceWav);
                 FileOutputStream out = new FileOutputStream(dst)) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) != -1) {
                    out.write(buf, 0, n);
                }
            }
            return dst.getAbsolutePath();
        }
    }
}
