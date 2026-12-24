package com.vishwa.tamildub.nativebridge;

import java.io.File;
import java.io.IOException;

public final class WavAudioWriter {

    private WavAudioWriter() {}

    public static void writeMono16BitWav(File file, short[] pcm, int sampleRate) throws IOException {
        try (StreamingWavIO.Writer writer = new StreamingWavIO.Writer(file, sampleRate)) {
            writer.writeShorts(pcm, pcm.length);
        }
    }
}
