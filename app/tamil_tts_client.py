"""
Pure-stdlib Python TTS client supporting:
- Self-hosted FastAPI server (edge-tts neural Tamil voices)
- Sarvam AI TTS REST endpoint (requires user API key)
- Gemini native audio TTS REST endpoint (requires user API key & active TTS model ID)
Returns ok=False cleanly on error so Java falls back to offline Android ta-IN TTS.
"""
import base64
import json
import urllib.error
import urllib.request
import wave


def _write_pcm16_wav(out_path: str, pcm_bytes: bytes, sample_rate: int = 24000) -> None:
    with wave.open(out_path, "wb") as wf:
        wf.setnchannels(1)
        wf.setsampwidth(2)
        wf.setframerate(sample_rate)
        wf.writeframes(pcm_bytes)


def synthesize_remote_tts(
    provider: str,
    text: str,
    voice_id: str,
    gender: str,
    tts_rate: float,
    tts_pitch: float,
    out_path: str,
    server_url: str = "",
    sarvam_key: str = "",
    sarvam_speaker: str = "anushka",
    gemini_key: str = "",
    gemini_tts_model: str = "",
) -> str:
    provider = (provider or "android").strip().lower()
    text = (text or "").strip()
    if not text:
        return json.dumps({"ok": False, "error": "Empty Tamil dialogue text."})

    if provider == "android":
        return json.dumps({"ok": False, "fallback": True, "error": "Android offline TTS selected."})

    if provider == "server":
        if not server_url.strip():
            return json.dumps({"ok": False, "fallback": True, "error": "Server URL is empty."})
        url = server_url.rstrip("/") + "/tts"
        payload = json.dumps({
            "text": text,
            "voice_id": voice_id,
            "gender": gender,
            "rate": tts_rate,
            "pitch": tts_pitch,
        }).encode("utf-8")
        req = urllib.request.Request(
            url, data=payload,
            headers={"Content-Type": "application/json"},
            method="POST",
        )
        try:
            with urllib.request.urlopen(req, timeout=30) as resp:
                audio_bytes = resp.read()
                if len(audio_bytes) < 256:
                    return json.dumps({"ok": False, "fallback": True, "error": "Server returned empty audio."})
                with open(out_path, "wb") as f:
                    f.write(audio_bytes)
                return json.dumps({"ok": True, "path": out_path, "provider": "server"})
        except Exception as e:
            return json.dumps({"ok": False, "fallback": True, "error": f"Server TTS error: {e}"})

    if provider == "sarvam":
        if not sarvam_key.strip():
            return json.dumps({"ok": False, "fallback": True, "error": "Sarvam API key missing."})
        url = "https://api.sarvam.ai/text-to-speech"
        payload = json.dumps({
            "inputs": [text],
            "target_language_code": "ta-IN",
            "speaker": sarvam_speaker.strip() or "anushka",
            "pitch": 0,
            "pace": max(0.5, min(2.0, float(tts_rate))),
            "enable_preprocessing": True,
        }).encode("utf-8")
        req = urllib.request.Request(
            url, data=payload,
            headers={
                "Content-Type": "application/json",
                "api-subscription-key": sarvam_key.strip(),
            },
            method="POST",
        )
        try:
            with urllib.request.urlopen(req, timeout=30) as resp:
                body = json.loads(resp.read().decode("utf-8"))
                audios = body.get("audios") or []
                if not audios:
                    return json.dumps({"ok": False, "fallback": True, "error": "Sarvam returned no audio."})
                wav_bytes = base64.b64decode(audios[0])
                with open(out_path, "wb") as f:
                    f.write(wav_bytes)
                return json.dumps({"ok": True, "path": out_path, "provider": "sarvam"})
        except urllib.error.HTTPError as he:
            detail = he.read().decode("utf-8", errors="ignore")[:220]
            return json.dumps({"ok": False, "fallback": True, "error": f"Sarvam HTTP {he.code}: {detail}"})
        except Exception as e:
            return json.dumps({"ok": False, "fallback": True, "error": f"Sarvam error: {e}"})

    if provider == "gemini_tts":
        if not gemini_key.strip() or not gemini_tts_model.strip():
            return json.dumps({
                "ok": False, "fallback": True,
                "error": "Gemini API key or TTS model ID is empty in Settings."
            })
        voice_name = "Charon" if gender == "male" else "Kore"
        url = (
            f"https://generativelanguage.googleapis.com/v1beta/models/"
            f"{gemini_tts_model.strip()}:generateContent?key={gemini_key.strip()}"
        )
        payload = json.dumps({
            "contents": [{"parts": [{"text": f"Speak expressively like cinema dialogue in Tamil: {text}"}]}],
            "generationConfig": {
                "responseModalities": ["AUDIO"],
                "speechConfig": {
                    "voiceConfig": {
                        "prebuiltVoiceConfig": {"voiceName": voice_name}
                    }
                },
            },
        }).encode("utf-8")
        req = urllib.request.Request(
            url, data=payload,
            headers={"Content-Type": "application/json"},
            method="POST",
        )
        try:
            with urllib.request.urlopen(req, timeout=35) as resp:
                body = json.loads(resp.read().decode("utf-8"))
                parts = body["candidates"][0]["content"]["parts"]
                inline = parts[0]["inlineData"]
                raw = base64.b64decode(inline["data"])
                mime = inline.get("mimeType", "")
                if "wav" in mime.lower():
                    with open(out_path, "wb") as f:
                        f.write(raw)
                else:
                    _write_pcm16_wav(out_path, raw, sample_rate=24000)
                return json.dumps({"ok": True, "path": out_path, "provider": "gemini_tts"})
        except Exception as e:
            return json.dumps({"ok": False, "fallback": True, "error": f"Gemini TTS error: {e}"})

    return json.dumps({"ok": False, "fallback": True, "error": f"Unknown TTS provider: {provider}"})
