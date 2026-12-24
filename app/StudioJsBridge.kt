package com.vishwa.tamildub.bridge

import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface

class StudioJsBridge(
    private val onVoiceOverrideChanged: (speaker: String, voiceId: String) -> Unit,
    private val onPreviewVoiceRequested: (voiceId: String) -> Unit,
    private val onRenderRequested: () -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())

    @JavascriptInterface
    fun onSpeakerVoiceChanged(speaker: String, voiceId: String) {
        mainHandler.post { onVoiceOverrideChanged(speaker, voiceId) }
    }

    @JavascriptInterface
    fun onPreviewVoice(voiceId: String) {
        mainHandler.post { onPreviewVoiceRequested(voiceId) }
    }

    @JavascriptInterface
    fun onReRenderRequested() {
        mainHandler.post { onRenderRequested() }
    }
}
