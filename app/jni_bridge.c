#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include "audio_dsp.h"

JNIEXPORT jfloatArray JNICALL
Java_com_vishwa_tamildub_nativebridge_NativeAudioDsp_analyzePitchAndEnergy(
    JNIEnv *env,
    jclass clazz,
    jshortArray pcmArray,
    jint sampleRate
) {
    (void)clazz;
    jfloatArray res = (*env)->NewFloatArray(env, 3);
    float features[3] = {0.0f, 0.0f, 0.0f};
    if (pcmArray != NULL) {
        jsize len = (*env)->GetArrayLength(env, pcmArray);
        jshort *pcm = (*env)->GetShortArrayElements(env, pcmArray, NULL);
        if (pcm != NULL) {
            dsp_analyze_features((const int16_t *)pcm, (int)len, (int)sampleRate, features);
            (*env)->ReleaseShortArrayElements(env, pcmArray, pcm, JNI_ABORT);
        }
    }
    (*env)->SetFloatArrayRegion(env, res, 0, 3, features);
    return res;
}

JNIEXPORT jintArray JNICALL
Java_com_vishwa_tamildub_nativebridge_NativeAudioDsp_detectSpeechSegments(
    JNIEnv *env,
    jclass clazz,
    jshortArray pcmArray,
    jint sampleRate,
    jfloat energyThreshold,
    jint minSpeechMs,
    jint minSilenceMs
) {
    (void)clazz;
    if (pcmArray == NULL) {
        return (*env)->NewIntArray(env, 0);
    }
    jsize len = (*env)->GetArrayLength(env, pcmArray);
    jshort *pcm = (*env)->GetShortArrayElements(env, pcmArray, NULL);
    if (pcm == NULL) {
        return (*env)->NewIntArray(env, 0);
    }

    const int max_segs = 400;
    SpeechSegment *segs = (SpeechSegment *)calloc((size_t)max_segs, sizeof(SpeechSegment));
    if (segs == NULL) {
        (*env)->ReleaseShortArrayElements(env, pcmArray, pcm, JNI_ABORT);
        return (*env)->NewIntArray(env, 0);
    }

    int count = dsp_detect_segments(
        (const int16_t *)pcm, (int)len, (int)sampleRate,
        (float)energyThreshold, (int)minSpeechMs, (int)minSilenceMs,
        segs, max_segs
    );
    (*env)->ReleaseShortArrayElements(env, pcmArray, pcm, JNI_ABORT);

    jintArray out = (*env)->NewIntArray(env, count * 2);
    if (count > 0) {
        jint *flat = (jint *)malloc((size_t)(count * 2) * sizeof(jint));
        if (flat != NULL) {
            for (int i = 0; i < count; i++) {
                flat[i * 2] = segs[i].start_ms;
                flat[i * 2 + 1] = segs[i].end_ms;
            }
            (*env)->SetIntArrayRegion(env, out, 0, count * 2, flat);
            free(flat);
        }
    }
    free(segs);
    return out;
}

JNIEXPORT jshortArray JNICALL
Java_com_vishwa_tamildub_nativebridge_NativeAudioDsp_applyCinemaVoiceFx(
    JNIEnv *env,
    jclass clazz,
    jshortArray pcmArray,
    jint sampleRate,
    jfloat pitchFactor,
    jfloat bassGainDb,
    jfloat trebleGainDb,
    jfloat drive,
    jfloat reverbMix,
    jfloat outputGain
) {
    (void)clazz;
    if (pcmArray == NULL) {
        return (*env)->NewShortArray(env, 0);
    }
    jsize len = (*env)->GetArrayLength(env, pcmArray);
    jshort *in_pcm = (*env)->GetShortArrayElements(env, pcmArray, NULL);
    jshortArray out_arr = (*env)->NewShortArray(env, len);
    if (in_pcm == NULL || len <= 0) {
        if (in_pcm != NULL) (*env)->ReleaseShortArrayElements(env, pcmArray, in_pcm, JNI_ABORT);
        return out_arr;
    }

    int16_t *out_buf = (int16_t *)malloc((size_t)len * sizeof(int16_t));
    if (out_buf != NULL) {
        dsp_apply_cinema_fx(
            (const int16_t *)in_pcm, out_buf, (int)len, (int)sampleRate,
            (float)pitchFactor, (float)bassGainDb, (float)trebleGainDb,
            (float)drive, (float)reverbMix, (float)outputGain
        );
        (*env)->SetShortArrayRegion(env, out_arr, 0, len, (const jshort *)out_buf);
        free(out_buf);
    }
    (*env)->ReleaseShortArrayElements(env, pcmArray, in_pcm, JNI_ABORT);
    return out_arr;
}

JNIEXPORT jshortArray JNICALL
Java_com_vishwa_tamildub_nativebridge_NativeAudioDsp_mixDubWithBackground(
    JNIEnv *env,
    jclass clazz,
    jshortArray bgArray,
    jshortArray voiceArray,
    jfloat bgDuckFactor,
    jfloat bgNormalFactor,
    jint sampleRate
) {
    (void)clazz;
    jsize bg_len = (bgArray != NULL) ? (*env)->GetArrayLength(env, bgArray) : 0;
    jsize vx_len = (voiceArray != NULL) ? (*env)->GetArrayLength(env, voiceArray) : 0;
    jsize out_len = (bg_len > vx_len) ? bg_len : vx_len;

    jshortArray out_arr = (*env)->NewShortArray(env, out_len);
    if (out_len <= 0) return out_arr;

    jshort *bg = (bgArray != NULL) ? (*env)->GetShortArrayElements(env, bgArray, NULL) : NULL;
    jshort *vx = (voiceArray != NULL) ? (*env)->GetShortArrayElements(env, voiceArray, NULL) : NULL;

    int16_t *out_buf = (int16_t *)malloc((size_t)out_len * sizeof(int16_t));
    if (out_buf != NULL) {
        dsp_mix_with_ducking(
            (const int16_t *)bg, (int)bg_len,
            (const int16_t *)vx, (int)vx_len,
            (float)bgDuckFactor, (float)bgNormalFactor,
            (int)sampleRate, out_buf, (int)out_len
        );
        (*env)->SetShortArrayRegion(env, out_arr, 0, out_len, (const jshort *)out_buf);
        free(out_buf);
    }

    if (bg != NULL) (*env)->ReleaseShortArrayElements(env, bgArray, bg, JNI_ABORT);
    if (vx != NULL) (*env)->ReleaseShortArrayElements(env, voiceArray, vx, JNI_ABORT);
    return out_arr;
}

JNIEXPORT jshortArray JNICALL
Java_com_vishwa_tamildub_nativebridge_NativeAudioDsp_normalizeAndLimit(
    JNIEnv *env,
    jclass clazz,
    jshortArray pcmArray,
    jfloat targetPeakRatio
) {
    (void)clazz;
    if (pcmArray == NULL) {
        return (*env)->NewShortArray(env, 0);
    }
    jsize len = (*env)->GetArrayLength(env, pcmArray);
    jshort *in_pcm = (*env)->GetShortArrayElements(env, pcmArray, NULL);
    jshortArray out_arr = (*env)->NewShortArray(env, len);
    if (in_pcm == NULL || len <= 0) {
        if (in_pcm != NULL) (*env)->ReleaseShortArrayElements(env, pcmArray, in_pcm, JNI_ABORT);
        return out_arr;
    }

    int16_t *out_buf = (int16_t *)malloc((size_t)len * sizeof(int16_t));
    if (out_buf != NULL) {
        dsp_normalize_and_limit(
            (const int16_t *)in_pcm, out_buf, (int)len, (float)targetPeakRatio
        );
        (*env)->SetShortArrayRegion(env, out_arr, 0, len, (const jshort *)out_buf);
        free(out_buf);
    }
    (*env)->ReleaseShortArrayElements(env, pcmArray, in_pcm, JNI_ABORT);
    return out_arr;
}

JNIEXPORT jshortArray JNICALL
Java_com_vishwa_tamildub_nativebridge_NativeAudioDsp_softLimit(
    JNIEnv *env,
    jclass clazz,
    jshortArray pcmArray,
    jfloat makeupGain,
    jfloat ceiling
) {
    (void)clazz;
    if (pcmArray == NULL) {
        return (*env)->NewShortArray(env, 0);
    }
    jsize len = (*env)->GetArrayLength(env, pcmArray);
    jshort *in_pcm = (*env)->GetShortArrayElements(env, pcmArray, NULL);
    jshortArray out_arr = (*env)->NewShortArray(env, len);
    if (in_pcm == NULL || len <= 0) {
        if (in_pcm != NULL) (*env)->ReleaseShortArrayElements(env, pcmArray, in_pcm, JNI_ABORT);
        return out_arr;
    }

    int16_t *out_buf = (int16_t *)malloc((size_t)len * sizeof(int16_t));
    if (out_buf != NULL) {
        dsp_soft_limit(
            (const int16_t *)in_pcm, out_buf, (int)len, (float)makeupGain, (float)ceiling
        );
        (*env)->SetShortArrayRegion(env, out_arr, 0, len, (const jshort *)out_buf);
        free(out_buf);
    }
    (*env)->ReleaseShortArrayElements(env, pcmArray, in_pcm, JNI_ABORT);
    return out_arr;
}
