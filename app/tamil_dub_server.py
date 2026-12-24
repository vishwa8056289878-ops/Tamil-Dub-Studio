"""Optional companion server for neural Tamil TTS (edge-tts) if desired."""
import os
import tempfile
from fastapi import FastAPI
from fastapi.responses import FileResponse
from pydantic import BaseModel
import edge_tts

app = FastAPI(title="Tamil Dub Studio Companion Server")

class TtsRequest(BaseModel):
    text: str
    voice_id: str = "hero_baritone"
    gender: str = "male"
    rate: float = 0.96
    pitch: float = 0.92

@app.get("/health")
async def health():
    return {"status": "ok"}

@app.post("/tts")
async def synthesize_tts(req: TtsRequest):
    voice_name = "ta-IN-PallaviNeural" if req.gender == "female" else "ta-IN-ValluvarNeural"
    rate_str = f"{int(round((req.rate - 1.0) * 100)):+d}%"
    pitch_str = f"{int(round((req.pitch - 1.0) * 30)):+d}Hz"
    tmp = tempfile.NamedTemporaryFile(suffix=".mp3", delete=False)
    out_path = tmp.name
    tmp.close()
    await edge_tts.Communicate(text=req.text, voice=voice_name, rate=rate_str, pitch=pitch_str).save(out_path)
    return FileResponse(out_path, media_type="audio/mpeg", filename="tts.mp3")
