#ifndef TAMILDUB_AUDIO_DSP_H
#define TAMILDUB_AUDIO_DSP_H

#include <stdint.h>

typedef struct {
    int start_ms;
    int end_ms;
} SpeechSegment;

/* Computes [rms, pitch_hz, zero_crossing_rate] over mono 16-bit PCM. */
void dsp_analyze_features(
    const int16_t *pcm,
    int num_samples,
    int sample_rate,
    float out_features[3]
);

/* Simple RMS Voice Activity Detector returning segment count (up to max_segments). */
int dsp_detect_segments(
    const int16_t *pcm,
    int num_samples,
    int sample_rate,
    float energy_threshold,
    int min_speech_ms,
    int min_silence_ms,
    SpeechSegment *out_segments,
    int max_segments
);

/*
 * Cinema voice FX pipeline:
 * dual-tap Hann pitch shifter -> low-shelf EQ -> high-shelf EQ -> soft saturation
 * -> 3-tap damped cinema room ambience -> gain clamp.
 */
void dsp_apply_cinema_fx(
    const int16_t *in_pcm,
    int16_t *out_pcm,
    int num_samples,
    int sample_rate,
    float pitch_factor,
    float bass_gain_db,
    float treble_gain_db,
    float drive,
    float reverb_mix,
    float output_gain
);

/* Smooth envelope-ducking mixer: lowers bg during active Tamil dialogue. */
void dsp_mix_with_ducking(
    const int16_t *bg_pcm,
    int bg_len,
    const int16_t *voice_pcm,
    int voice_len,
    float bg_duck_factor,
    float bg_normal_factor,
    int sample_rate,
    int16_t *out_pcm,
    int out_len
);

/* Soft-knee limiter + peak normalization (ideal for single voice segments). */
void dsp_normalize_and_limit(
    const int16_t *in_pcm,
    int16_t *out_pcm,
    int num_samples,
    float target_peak_ratio
);

/* Fixed-gain soft-knee limiter (no AGC pumping when streaming 2-3 hour movies). */
void dsp_soft_limit(
    const int16_t *in_pcm,
    int16_t *out_pcm,
    int num_samples,
    float makeup_gain,
    float ceiling
);

#endif
