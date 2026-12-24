package com.pocketpal.assistant

import android.service.voice.VoiceInteractionService

/**
 * Registers Jarvis as a system Digital Assistant (`ROLE_ASSISTANT`) without bundling
 * any always-on KWS binary (zero Sherpa-ONNX crashes, zero idle RAM waste).
 */
class JarvisVoiceInteractionService : VoiceInteractionService()
