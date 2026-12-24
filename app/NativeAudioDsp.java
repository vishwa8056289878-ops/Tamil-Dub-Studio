package com.vishwa.tamildub.nativebridge;

public final class NativeAudioDsp {
    static {
        System.loadLibrary("tamildub_dsp");
    }

    private NativeAudioDsp() {}

    public static native float[] analyzePitchAndEnergy(short[] pcm, int sampleRate);

    public static native int[] detectSpeechSegments(
            short[] pcm,
            int sampleRate,
            float energyThreshold,
            int minSpeechMs,
            int minSilenceMs
    );

    public static native short[] applyCinemaVoiceFx(
            short[] pcm,
            int sampleRate,
            float pitchFactor,
            float bassGainDb,
            float trebleGainDb,
            float drive,
            float reverbMix,
            float outputGain
    );

    public static native short[] mixDubWithBackground(
            short[] bgPcm,
            short[] voiceOverlayPcm,
            float bgDuckFactor,
            float bgNormalFactor,
            int sampleRate
    );

    public static native short[] normalizeAndLimit(short[] pcm, float targetPeakRatio);

    public static native short[] softLimit(short[] pcm, float makeupGain, float ceiling);
}
