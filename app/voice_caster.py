"""
Deterministic cinema voice casting engine.
Supports both batch lists and streaming line-by-line casting for 2-3+ hour movies:
assigns distinct movie-style profiles to new speakers, locks returning speakers to
their exact voice across the entire movie, and reuses the least-used voice when
unique characters exceed the available pool.
"""
import copy
import json

VOICE_PROFILES = [
    {
        "voice_id": "hero_baritone",
        "voice_label": "Vikram - Mass Hero",
        "voice_color": "#00F5FF",
        "tts_gender": "male",
        "pitch_factor": 0.90,
        "bass_db": 4.5,
        "treble_db": 2.0,
        "drive": 1.15,
        "reverb_mix": 0.08,
        "tts_pitch": 0.92,
        "tts_rate": 0.96,
    },
    {
        "voice_id": "heroine_warm",
        "voice_label": "Ananya - Lead Heroine",
        "voice_color": "#FF00E5",
        "tts_gender": "female",
        "pitch_factor": 1.05,
        "bass_db": 0.5,
        "treble_db": 3.0,
        "drive": 1.00,
        "reverb_mix": 0.07,
        "tts_pitch": 1.08,
        "tts_rate": 0.98,
    },
    {
        "voice_id": "villain_deep",
        "voice_label": "Karan - Menacing Villain",
        "voice_color": "#FF4D4D",
        "tts_gender": "male",
        "pitch_factor": 0.78,
        "bass_db": 6.5,
        "treble_db": 1.5,
        "drive": 1.45,
        "reverb_mix": 0.16,
        "tts_pitch": 0.78,
        "tts_rate": 0.88,
    },
    {
        "voice_id": "narrator_epic",
        "voice_label": "Thatha - Epic Narrator",
        "voice_color": "#FFB800",
        "tts_gender": "male",
        "pitch_factor": 0.84,
        "bass_db": 5.0,
        "treble_db": 1.0,
        "drive": 1.10,
        "reverb_mix": 0.18,
        "tts_pitch": 0.84,
        "tts_rate": 0.86,
    },
    {
        "voice_id": "youth_bright",
        "voice_label": "Karthi - Energetic Youth",
        "voice_color": "#38EF7D",
        "tts_gender": "male",
        "pitch_factor": 1.12,
        "bass_db": -1.5,
        "treble_db": 3.5,
        "drive": 1.04,
        "reverb_mix": 0.05,
        "tts_pitch": 1.12,
        "tts_rate": 1.06,
    },
    {
        "voice_id": "elder_warm_f",
        "voice_label": "Meenakshi - Graceful Elder",
        "voice_color": "#B388FF",
        "tts_gender": "female",
        "pitch_factor": 0.92,
        "bass_db": 2.5,
        "treble_db": 1.0,
        "drive": 1.02,
        "reverb_mix": 0.11,
        "tts_pitch": 0.94,
        "tts_rate": 0.88,
    },
]

PROFILE_BY_ID = {p["voice_id"]: p for p in VOICE_PROFILES}

# Persistent state for streaming 2-3 hour offline movie transcription
_stream_clusters = []
_stream_speaker_map = {}
_stream_used_counts = {}
_stream_reused_flags = {}


def reset_stream_state() -> None:
    _stream_clusters.clear()
    _stream_speaker_map.clear()
    _stream_used_counts.clear()
    _stream_reused_flags.clear()


def get_stream_speaker_map() -> dict:
    return dict(_stream_speaker_map)


def get_voice_profiles_json() -> str:
    return json.dumps(VOICE_PROFILES, ensure_ascii=False)


def _pick_profile(gender: str, emotion: str, used_counts: dict) -> tuple:
    g = (gender or "male").lower()
    if g not in ("male", "female"):
        g = "male"
    emo = (emotion or "").lower()

    candidates = [p for p in VOICE_PROFILES if p["tts_gender"] == g]
    if not candidates:
        candidates = list(VOICE_PROFILES)

    unused = [p for p in candidates if used_counts.get(p["voice_id"], 0) == 0]
    if unused:
        if any(k in emo for k in ("angry", "dark", "threat", "villain", "intense")):
            for p in unused:
                if p["voice_id"] == "villain_deep":
                    return p, False
        if any(k in emo for k in ("calm", "narra", "wise", "elder", "sad")):
            for p in unused:
                if p["voice_id"] in ("narrator_epic", "elder_warm_f"):
                    return p, False
        if any(k in emo for k in ("happy", "excited", "comic", "fast")):
            for p in unused:
                if p["voice_id"] == "youth_bright":
                    return p, False
        return unused[0], False

    # All gender-matched voices cast: reuse least-used existing voice
    reused = min(candidates, key=lambda p: used_counts.get(p["voice_id"], 0))
    return reused, True


def _apply_profile(item: dict, profile: dict, is_reused: bool) -> dict:
    pitch_nudge = 0.04 if is_reused else 0.0
    item["voice_id"] = profile["voice_id"]
    item["voice_label"] = profile["voice_label"]
    item["voice_color"] = profile["voice_color"]
    item["tts_gender"] = profile["tts_gender"]
    item["pitch_factor"] = round(profile["pitch_factor"] + pitch_nudge, 3)
    item["bass_db"] = profile["bass_db"]
    item["treble_db"] = profile["treble_db"]
    item["drive"] = profile["drive"]
    item["reverb_mix"] = profile["reverb_mix"]
    item["tts_pitch"] = profile["tts_pitch"]
    item["tts_rate"] = profile["tts_rate"]
    item["is_reused_voice"] = bool(is_reused)
    return item


def assign_single_stream_segment(
    seg_id: int,
    start_ms: int,
    end_ms: int,
    original_text: str,
    tamil_text: str,
    pitch_hz: float,
    overrides: dict = None,
) -> tuple:
    overrides = overrides or {}
    f0 = float(pitch_hz or 0.0)
    matched = None

    if f0 > 55.0:
        # Closest existing speaker cluster within 26 Hz
        best_dist = 9999.0
        for c in _stream_clusters:
            d = abs(c["avg_f0"] - f0)
            if d <= 26.0 and d < best_dist:
                best_dist = d
                matched = c

    if matched is None:
        if (not _stream_clusters) or (f0 > 55.0 and len(_stream_clusters) < 12):
            spk_name = f"SPEAKER_{len(_stream_clusters) + 1}"
            gender = "female" if f0 >= 168.0 else "male"
            matched = {
                "speaker": spk_name,
                "avg_f0": f0 if f0 > 55.0 else 130.0,
                "count": 1,
                "gender": gender,
            }
            _stream_clusters.append(matched)
        else:
            # Assign to nearest cluster if pool capped at 12 or unvoiced
            matched = min(_stream_clusters, key=lambda c: abs(c["avg_f0"] - (f0 if f0 > 55.0 else 130.0)))
    elif f0 > 55.0:
        n = matched["count"]
        matched["avg_f0"] = (matched["avg_f0"] * n + f0) / (n + 1)
        matched["count"] = n + 1

    spk = matched["speaker"]
    if spk in overrides and overrides[spk] in PROFILE_BY_ID:
        profile = PROFILE_BY_ID[overrides[spk]]
        _stream_speaker_map[spk] = profile["voice_id"]
        is_reused = False
    elif spk in _stream_speaker_map and _stream_speaker_map[spk] in PROFILE_BY_ID:
        profile = PROFILE_BY_ID[_stream_speaker_map[spk]]
        is_reused = _stream_reused_flags.get(spk, False)
    else:
        profile, is_reused = _pick_profile(matched["gender"], "neutral", _stream_used_counts)
        _stream_speaker_map[spk] = profile["voice_id"]
        _stream_reused_flags[spk] = is_reused
        _stream_used_counts[profile["voice_id"]] = _stream_used_counts.get(profile["voice_id"], 0) + 1

    seg = {
        "id": int(seg_id),
        "speaker": spk,
        "gender": matched["gender"],
        "emotion": "neutral",
        "start_ms": int(start_ms),
        "end_ms": int(end_ms),
        "original_text": original_text,
        "tamil_text": tamil_text,
    }
    _apply_profile(seg, profile, is_reused)
    return seg, len(_stream_clusters)


def assign_voices(segments: list, existing_map: dict = None, overrides: dict = None) -> tuple:
    speaker_map = dict(existing_map or {})
    overrides = dict(overrides or {})
    used_counts = {}
    reused_flags = {}

    for spk, vid in speaker_map.items():
        if vid in PROFILE_BY_ID:
            used_counts[vid] = used_counts.get(vid, 0) + 1

    enriched = []
    for idx, seg in enumerate(segments):
        item = copy.deepcopy(seg)
        spk = item.get("speaker") or "SPEAKER_1"
        item["id"] = int(item.get("id", idx))
        item["speaker"] = spk

        if spk in overrides and overrides[spk] in PROFILE_BY_ID:
            vid = overrides[spk]
            speaker_map[spk] = vid
            profile = PROFILE_BY_ID[vid]
            is_reused = False
        elif spk in speaker_map and speaker_map[spk] in PROFILE_BY_ID:
            profile = PROFILE_BY_ID[speaker_map[spk]]
            is_reused = reused_flags.get(spk, False)
        else:
            profile, is_reused = _pick_profile(
                item.get("gender", "male"),
                item.get("emotion", "neutral"),
                used_counts,
            )
            speaker_map[spk] = profile["voice_id"]
            reused_flags[spk] = is_reused
            used_counts[profile["voice_id"]] = used_counts.get(profile["voice_id"], 0) + 1

        _apply_profile(item, profile, is_reused)
        enriched.append(item)

    return enriched, speaker_map
