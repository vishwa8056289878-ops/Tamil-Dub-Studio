package com.vishwa.tamildub.model

import org.json.JSONObject

data class DubSegment(
    val id: Int,
    val speaker: String,
    val gender: String,
    val emotion: String,
    val startMs: Long,
    val endMs: Long,
    val originalText: String,
    val tamilText: String,
    val voiceId: String,
    val voiceLabel: String,
    val voiceColor: String,
    val pitchFactor: Float,
    val bassDb: Float,
    val trebleDb: Float,
    val drive: Float,
    val reverbMix: Float,
    val ttsPitch: Float,
    val ttsRate: Float,
    val ttsGender: String,
    val isReusedVoice: Boolean
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("speaker", speaker)
        put("gender", gender)
        put("emotion", emotion)
        put("start_ms", startMs)
        put("end_ms", endMs)
        put("original_text", originalText)
        put("tamil_text", tamilText)
        put("voice_id", voiceId)
        put("voice_label", voiceLabel)
        put("voice_color", voiceColor)
        put("pitch_factor", pitchFactor.toDouble())
        put("bass_db", bassDb.toDouble())
        put("treble_db", trebleDb.toDouble())
        put("drive", drive.toDouble())
        put("reverb_mix", reverbMix.toDouble())
        put("tts_pitch", ttsPitch.toDouble())
        put("tts_rate", ttsRate.toDouble())
        put("tts_gender", ttsGender)
        put("is_reused_voice", isReusedVoice)
    }

    companion object {
        @JvmStatic
        fun fromJson(obj: JSONObject): DubSegment = DubSegment(
            id = obj.optInt("id", 0),
            speaker = obj.optString("speaker", "SPEAKER_1"),
            gender = obj.optString("gender", "male"),
            emotion = obj.optString("emotion", "neutral"),
            startMs = obj.optLong("start_ms", 0L),
            endMs = obj.optLong("end_ms", 2000L),
            originalText = obj.optString("original_text", ""),
            tamilText = obj.optString("tamil_text", ""),
            voiceId = obj.optString("voice_id", "hero_baritone"),
            voiceLabel = obj.optString("voice_label", "Vikram - Mass Hero"),
            voiceColor = obj.optString("voice_color", "#00F5FF"),
            pitchFactor = obj.optDouble("pitch_factor", 0.90).toFloat(),
            bassDb = obj.optDouble("bass_db", 4.5).toFloat(),
            trebleDb = obj.optDouble("treble_db", 2.0).toFloat(),
            drive = obj.optDouble("drive", 1.15).toFloat(),
            reverbMix = obj.optDouble("reverb_mix", 0.08).toFloat(),
            ttsPitch = obj.optDouble("tts_pitch", 0.92).toFloat(),
            ttsRate = obj.optDouble("tts_rate", 0.96).toFloat(),
            ttsGender = obj.optString("tts_gender", "male"),
            isReusedVoice = obj.optBoolean("is_reused_voice", false)
        )
    }
}

data class AppSettings(
    val ttsProvider: String = "android", // "android" (100% offline) | "server" | "sarvam" | "gemini_tts"
    val serverUrl: String = "http://192.168.1.10:8000",
    val sarvamApiKey: String = "",
    val sarvamSpeaker: String = "anushka",
    val geminiApiKey: String = "",
    val geminiTtsModel: String = "",
    val bgDuckPercent: Int = 18
)
