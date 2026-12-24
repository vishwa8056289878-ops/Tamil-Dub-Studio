#include "audio_dsp.h"

#include <math.h>
#include <stdlib.h>
#include <string.h>

#ifndef M_PI
#define M_PI 3.14159265358979323846
#endif

static inline int16_t clamp_i16(float v) {
    if (v > 32767.0f) return 32767;
    if (v < -32768.0f) return -32768;
    return (int16_t)lrintf(v);
}

static inline float clamp_f(float v, float lo, float hi) {
    if (v < lo) return lo;
    if (v > hi) return hi;
    return v;
}

typedef struct {
    float b0, b1, b2, a1, a2;
    float x1, x2, y1, y2;
} Biquad;

static void biquad_low_shelf(Biquad *bq, float fs, float fc, float gain_db) {
    memset(bq, 0, sizeof(Biquad));
    float A = powf(10.0f, gain_db / 40.0f);
    float w0 = 2.0f * (float)M_PI * fc / fs;
    float cw = cosf(w0);
    float sw = sinf(w0);
    float sqrtA = sqrtf(A);
    float alpha = (sw * 0.5f) * sqrtf(2.0f);

    float b0 = A * ((A + 1.0f) - (A - 1.0f) * cw + 2.0f * sqrtA * alpha);
    float b1 = 2.0f * A * ((A - 1.0f) - (A + 1.0f) * cw);
    float b2 = A * ((A + 1.0f) - (A - 1.0f) * cw - 2.0f * sqrtA * alpha);
    float a0 = (A + 1.0f) + (A - 1.0f) * cw + 2.0f * sqrtA * alpha;
    float a1 = -2.0f * ((A - 1.0f) + (A + 1.0f) * cw);
    float a2 = (A + 1.0f) + (A - 1.0f) * cw - 2.0f * sqrtA * alpha;

    bq->b0 = b0 / a0;
    bq->b1 = b1 / a0;
    bq->b2 = b2 / a0;
    bq->a1 = a1 / a0;
    bq->a2 = a2 / a0;
}

static void biquad_high_shelf(Biquad *bq, float fs, float fc, float gain_db) {
    memset(bq, 0, sizeof(Biquad));
    float A = powf(10.0f, gain_db / 40.0f);
    float w0 = 2.0f * (float)M_PI * fc / fs;
    float cw = cosf(w0);
    float sw = sinf(w0);
    float sqrtA = sqrtf(A);
    float alpha = (sw * 0.5f) * sqrtf(2.0f);

    float b0 = A * ((A + 1.0f) + (A - 1.0f) * cw + 2.0f * sqrtA * alpha);
    float b1 = -2.0f * A * ((A - 1.0f) + (A + 1.0f) * cw);
    float b2 = A * ((A + 1.0f) + (A - 1.0f) * cw - 2.0f * sqrtA * alpha);
    float a0 = (A + 1.0f) - (A - 1.0f) * cw + 2.0f * sqrtA * alpha;
    float a1 = 2.0f * ((A - 1.0f) - (A + 1.0f) * cw);
    float a2 = (A + 1.0f) - (A - 1.0f) * cw - 2.0f * sqrtA * alpha;

    bq->b0 = b0 / a0;
    bq->b1 = b1 / a0;
    bq->b2 = b2 / a0;
    bq->a1 = a1 / a0;
    bq->a2 = a2 / a0;
}

static inline float biquad_tick(Biquad *bq, float x) {
    float y = bq->b0 * x + bq->b1 * bq->x1 + bq->b2 * bq->x2
              - bq->a1 * bq->y1 - bq->a2 * bq->y2;
    bq->x2 = bq->x1;
    bq->x1 = x;
    bq->y2 = bq->y1;
    bq->y1 = y;
    return y;
}

void dsp_analyze_features(
    const int16_t *pcm,
    int num_samples,
    int sample_rate,
    float out_features[3]
) {
    out_features[0] = 0.0f;
    out_features[1] = 0.0f;
    out_features[2] = 0.0f;
    if (!pcm || num_samples <= 0 || sample_rate <= 0) return;

    double sum_sq = 0.0;
    int zero_cross = 0;
    for (int i = 0; i < num_samples; i++) {
        float s = (float)pcm[i] / 32768.0f;
        sum_sq += (double)s * (double)s;
        if (i > 0) {
            if ((pcm[i] >= 0 && pcm[i - 1] < 0) || (pcm[i] < 0 && pcm[i - 1] >= 0)) {
                zero_cross++;
            }
        }
    }
    float rms = (float)sqrt(sum_sq / (double)num_samples);
    float zcr = (float)zero_cross / (float)num_samples;

    /* Normalized autocorrelation pitch estimator over 40 ms frames (75 Hz - 350 Hz). */
    int frame_len = (sample_rate * 40) / 1000;
    int hop = frame_len / 2;
    int min_lag = sample_rate / 350;
    int max_lag = sample_rate / 75;
    if (min_lag < 2) min_lag = 2;
    if (max_lag >= frame_len) max_lag = frame_len - 1;

    float pitch_sum = 0.0f;
    int voiced_count = 0;

    if (num_samples >= frame_len && max_lag > min_lag) {
        for (int start = 0; start + frame_len <= num_samples; start += hop) {
            float e0 = 0.0f;
            for (int i = 0; i < frame_len; i++) {
                float s = (float)pcm[start + i] / 32768.0f;
                e0 += s * s;
            }
            float frame_rms = sqrtf(e0 / (float)frame_len);
            if (frame_rms < 0.015f) continue;

            float best_corr = 0.0f;
            int best_lag = 0;
            for (int lag = min_lag; lag <= max_lag; lag++) {
                float corr = 0.0f;
                float norm_a = 0.0f;
                float norm_b = 0.0f;
                int limit = frame_len - lag;
                for (int i = 0; i < limit; i += 2) {
                    float a = (float)pcm[start + i] / 32768.0f;
                    float b = (float)pcm[start + i + lag] / 32768.0f;
                    corr += a * b;
                    norm_a += a * a;
                    norm_b += b * b;
                }
                float denom = sqrtf(norm_a * norm_b) + 1e-9f;
                float ncorr = corr / denom;
                if (ncorr > best_corr) {
                    best_corr = ncorr;
                    best_lag = lag;
                }
            }
            if (best_corr > 0.42f && best_lag > 0) {
                pitch_sum += (float)sample_rate / (float)best_lag;
                voiced_count++;
            }
        }
    }

    out_features[0] = rms;
    out_features[1] = (voiced_count > 0) ? (pitch_sum / (float)voiced_count) : 0.0f;
    out_features[2] = zcr;
}

int dsp_detect_segments(
    const int16_t *pcm,
    int num_samples,
    int sample_rate,
    float energy_threshold,
    int min_speech_ms,
    int min_silence_ms,
    SpeechSegment *out_segments,
    int max_segments
) {
    if (!pcm || !out_segments || num_samples <= 0 || sample_rate <= 0 || max_segments <= 0) {
        return 0;
    }

    int frame_ms = 25;
    int frame_len = (sample_rate * frame_ms) / 1000;
    if (frame_len <= 0) return 0;

    int num_frames = (num_samples + frame_len - 1) / frame_len;
    uint8_t *active = (uint8_t *)calloc((size_t)num_frames, 1);
    if (!active) return 0;

    for (int f = 0; f < num_frames; f++) {
        int start = f * frame_len;
        int end = start + frame_len;
        if (end > num_samples) end = num_samples;
        double sum_sq = 0.0;
        int count = end - start;
        for (int i = start; i < end; i++) {
            float s = (float)pcm[i] / 32768.0f;
            sum_sq += (double)s * (double)s;
        }
        float rms = (float)sqrt(sum_sq / (double)(count > 0 ? count : 1));
        if (rms >= energy_threshold) {
            active[f] = 1;
        }
    }

    int max_gap_frames = min_silence_ms / frame_ms;
    int gap = 0;
    int in_voice = 0;
    for (int f = 0; f < num_frames; f++) {
        if (active[f]) {
            if (in_voice && gap > 0 && gap <= max_gap_frames) {
                for (int g = f - gap; g < f; g++) active[g] = 1;
            }
            in_voice = 1;
            gap = 0;
        } else if (in_voice) {
            gap++;
        }
    }

    int min_frames = min_speech_ms / frame_ms;
    if (min_frames < 1) min_frames = 1;

    int seg_count = 0;
    int f = 0;
    while (f < num_frames && seg_count < max_segments) {
        if (!active[f]) {
            f++;
            continue;
        }
        int s_frame = f;
        while (f < num_frames && active[f]) f++;
        int e_frame = f;
        if ((e_frame - s_frame) >= min_frames) {
            int s_ms = s_frame * frame_ms;
            int e_ms = e_frame * frame_ms;
            int total_ms = (int)((int64_t)num_samples * 1000LL / sample_rate);
            if (e_ms > total_ms) e_ms = total_ms;
            out_segments[seg_count].start_ms = s_ms;
            out_segments[seg_count].end_ms = e_ms;
            seg_count++;
        }
    }

    free(active);
    return seg_count;
}

static float read_delay_linear(const float *buf, int buf_size, int write_idx, float delay) {
    float read_pos = (float)write_idx - delay;
    while (read_pos < 0.0f) read_pos += (float)buf_size;
    while (read_pos >= (float)buf_size) read_pos -= (float)buf_size;
    int i0 = (int)read_pos;
    int i1 = i0 + 1;
    if (i1 >= buf_size) i1 = 0;
    float frac = read_pos - (float)i0;
    return buf[i0] * (1.0f - frac) + buf[i1] * frac;
}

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
) {
    if (!in_pcm || !out_pcm || num_samples <= 0 || sample_rate <= 0) return;

    pitch_factor = clamp_f(pitch_factor, 0.60f, 1.75f);
    bass_gain_db = clamp_f(bass_gain_db, -12.0f, 12.0f);
    treble_gain_db = clamp_f(treble_gain_db, -12.0f, 12.0f);
    drive = clamp_f(drive, 1.0f, 2.5f);
    reverb_mix = clamp_f(reverb_mix, 0.0f, 0.45f);
    output_gain = clamp_f(output_gain, 0.1f, 2.5f);

    float *work = (float *)malloc((size_t)num_samples * sizeof(float));
    if (!work) {
        memcpy(out_pcm, in_pcm, (size_t)num_samples * sizeof(int16_t));
        return;
    }

    if (fabsf(pitch_factor - 1.0f) < 0.01f) {
        for (int i = 0; i < num_samples; i++) {
            work[i] = (float)in_pcm[i] / 32768.0f;
        }
    } else {
        int grain_len = (sample_rate * 42) / 1000;
        if (grain_len < 256) grain_len = 256;
        int buf_size = grain_len * 2 + 16;
        float *delay_buf = (float *)calloc((size_t)buf_size, sizeof(float));
        if (!delay_buf) {
            for (int i = 0; i < num_samples; i++) work[i] = (float)in_pcm[i] / 32768.0f;
        } else {
            int write_idx = 0;
            float phasor = 0.0f;
            float phasor_step = (1.0f - pitch_factor) / (float)grain_len;

            for (int i = 0; i < num_samples; i++) {
                float x = (float)in_pcm[i] / 32768.0f;
                delay_buf[write_idx] = x;

                float p0 = phasor;
                float p1 = phasor + 0.5f;
                if (p1 >= 1.0f) p1 -= 1.0f;

                float d0 = p0 * (float)grain_len;
                float d1 = p1 * (float)grain_len;

                float w0 = 0.5f * (1.0f - cosf(2.0f * (float)M_PI * p0));
                float w1 = 0.5f * (1.0f - cosf(2.0f * (float)M_PI * p1));

                float s0 = read_delay_linear(delay_buf, buf_size, write_idx, d0);
                float s1 = read_delay_linear(delay_buf, buf_size, write_idx, d1);
                work[i] = s0 * w0 + s1 * w1;

                phasor += phasor_step;
                while (phasor >= 1.0f) phasor -= 1.0f;
                while (phasor < 0.0f) phasor += 1.0f;

                write_idx++;
                if (write_idx >= buf_size) write_idx = 0;
            }
            free(delay_buf);
        }
    }

    Biquad low_eq, high_eq;
    biquad_low_shelf(&low_eq, (float)sample_rate, 180.0f, bass_gain_db);
    biquad_high_shelf(&high_eq, (float)sample_rate, 3200.0f, treble_gain_db);
    float tanh_norm = (drive > 1.01f) ? tanhf(drive) : 1.0f;

    float scale = (float)sample_rate / 24000.0f;
    int t1_len = (int)(701.0f * scale); if (t1_len < 64) t1_len = 64;
    int t2_len = (int)(1033.0f * scale); if (t2_len < 96) t2_len = 96;
    int t3_len = (int)(1609.0f * scale); if (t3_len < 128) t3_len = 128;

    float *t1 = (float *)calloc((size_t)t1_len, sizeof(float));
    float *t2 = (float *)calloc((size_t)t2_len, sizeof(float));
    float *t3 = (float *)calloc((size_t)t3_len, sizeof(float));
    int i1 = 0, i2 = 0, i3 = 0;
    float lp1 = 0.0f, lp2 = 0.0f, lp3 = 0.0f;

    for (int i = 0; i < num_samples; i++) {
        float y = biquad_tick(&low_eq, work[i]);
        y = biquad_tick(&high_eq, y);

        if (drive > 1.01f) {
            y = tanhf(y * drive) / tanh_norm;
        }

        if (reverb_mix > 0.001f && t1 && t2 && t3) {
            float d1 = t1[i1];
            float d2 = t2[i2];
            float d3 = t3[i3];
            lp1 = 0.62f * lp1 + 0.38f * d1;
            lp2 = 0.62f * lp2 + 0.38f * d2;
            lp3 = 0.62f * lp3 + 0.38f * d3;

            t1[i1] = y + lp1 * 0.30f;
            t2[i2] = y + lp2 * 0.28f;
            t3[i3] = y + lp3 * 0.26f;

            if (++i1 >= t1_len) i1 = 0;
            if (++i2 >= t2_len) i2 = 0;
            if (++i3 >= t3_len) i3 = 0;

            float wet = (d1 + d2 + d3) * 0.333f;
            y = y * (1.0f - reverb_mix) + wet * reverb_mix;
        }

        out_pcm[i] = clamp_i16(y * output_gain * 32767.0f);
    }

    free(t1);
    free(t2);
    free(t3);
    free(work);
}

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
) {
    if (!out_pcm || out_len <= 0 || sample_rate <= 0) return;

    float attack = 1.0f - expf(-1.0f / (0.008f * (float)sample_rate));
    float release = 1.0f - expf(-1.0f / (0.140f * (float)sample_rate));
    float env = 0.0f;

    for (int i = 0; i < out_len; i++) {
        float bg = (bg_pcm && i < bg_len) ? ((float)bg_pcm[i] / 32768.0f) : 0.0f;
        float vx = (voice_pcm && i < voice_len) ? ((float)voice_pcm[i] / 32768.0f) : 0.0f;

        float abs_v = fabsf(vx);
        if (abs_v > env) {
            env += attack * (abs_v - env);
        } else {
            env += release * (abs_v - env);
        }

        float duck_amt = clamp_f(env * 14.0f, 0.0f, 1.0f);
        float bg_gain = bg_normal_factor + (bg_duck_factor - bg_normal_factor) * duck_amt;
        float mix = bg * bg_gain + vx;
        out_pcm[i] = clamp_i16(mix * 32767.0f);
    }
}

void dsp_normalize_and_limit(
    const int16_t *in_pcm,
    int16_t *out_pcm,
    int num_samples,
    float target_peak_ratio
) {
    if (!in_pcm || !out_pcm || num_samples <= 0) return;
    target_peak_ratio = clamp_f(target_peak_ratio, 0.2f, 0.98f);

    float max_abs = 0.0f;
    for (int i = 0; i < num_samples; i++) {
        float v = fabsf((float)in_pcm[i] / 32768.0f);
        if (v > max_abs) max_abs = v;
    }

    float gain = (max_abs > 1e-4f) ? (target_peak_ratio / max_abs) : 1.0f;
    if (gain > 3.5f) gain = 3.5f;

    dsp_soft_limit(in_pcm, out_pcm, num_samples, gain, 0.96f);
}

void dsp_soft_limit(
    const int16_t *in_pcm,
    int16_t *out_pcm,
    int num_samples,
    float makeup_gain,
    float ceiling
) {
    if (!in_pcm || !out_pcm || num_samples <= 0) return;
    makeup_gain = clamp_f(makeup_gain, 0.1f, 4.0f);
    ceiling = clamp_f(ceiling, 0.5f, 0.99f);
    float knee = ceiling * 0.82f;
    float range = ceiling - knee;
    if (range < 0.02f) range = 0.02f;

    for (int i = 0; i < num_samples; i++) {
        float s = ((float)in_pcm[i] / 32768.0f) * makeup_gain;
        float a = fabsf(s);
        if (a > knee) {
            float sign = (s >= 0.0f) ? 1.0f : -1.0f;
            float excess = a - knee;
            s = sign * (knee + range * tanhf(excess / range));
        }
        out_pcm[i] = clamp_i16(s * 32767.0f);
    }
}
