"""
Core Python orchestrator invoked by Kotlin/Java via Chaquopy.
Pure Python standard library only for clean Android builds.
"""
import json
import os
import re
import urllib.error
import urllib.parse
import urllib.request
import uuid

import tamil_tts_client
import voice_caster


def get_voice_profiles() -> str:
    return voice_caster.get_voice_profiles_json()


def reset_stream_caster() -> None:
    voice_caster.reset_stream_state()


def get_stream_speaker_map() -> str:
    return json.dumps(voice_caster.get_stream_speaker_map(), ensure_ascii=False)


def cast_stream_segment(
    seg_id: int,
    start_ms: int,
    end_ms: int,
    original_text: str,
    tamil_text: str,
    pitch_hz: float,
    overrides_json: str = "{}",
) -> str:
    overrides = json.loads(overrides_json or "{}")
    seg, spk_count = voice_caster.assign_single_stream_segment(
        seg_id=seg_id,
        start_ms=start_ms,
        end_ms=end_ms,
        original_text=original_text,
        tamil_text=tamil_text,
        pitch_hz=pitch_hz,
        overrides=overrides,
    )
    return json.dumps({"segment": seg, "speaker_count": spk_count}, ensure_ascii=False)


def recast_jsonl_voices(in_jsonl: str, out_jsonl: str, speaker_map_json: str, overrides_json: str) -> str:
    """Re-applies user voice overrides across an entire 2-3 hour JSONL movie file using tiny RAM."""
    speaker_map = json.loads(speaker_map_json or "{}")
    overrides = json.loads(overrides_json or "{}")
    count = 0
    with open(in_jsonl, "r", encoding="utf-8") as fin, open(out_jsonl, "w", encoding="utf-8") as fout:
        for line in fin:
            raw = line.strip()
            if not raw:
                continue
            seg = json.loads(raw)
            spk = seg.get("speaker", "SPEAKER_1")
            if spk in overrides and overrides[spk] in voice_caster.PROFILE_BY_ID:
                speaker_map[spk] = overrides[spk]
            enriched, speaker_map = voice_caster.assign_voices(
                [seg], existing_map=speaker_map, overrides=overrides
            )
            fout.write(json.dumps(enriched[0], ensure_ascii=False) + "\n")
            count += 1
    return json.dumps({"ok": True, "count": count, "speaker_map": speaker_map}, ensure_ascii=False)


def synthesize_tts(
    provider: str,
    text: str,
    voice_id: str,
    gender: str,
    tts_rate: float,
    tts_pitch: float,
    out_path: str,
    server_url: str,
    sarvam_key: str,
    sarvam_speaker: str,
    gemini_key: str,
    gemini_tts_model: str,
) -> str:
    return tamil_tts_client.synthesize_remote_tts(
        provider=provider,
        text=text,
        voice_id=voice_id,
        gender=gender,
        tts_rate=tts_rate,
        tts_pitch=tts_pitch,
        out_path=out_path,
        server_url=server_url,
        sarvam_key=sarvam_key,
        sarvam_speaker=sarvam_speaker,
        gemini_key=gemini_key,
        gemini_tts_model=gemini_tts_model,
    )
