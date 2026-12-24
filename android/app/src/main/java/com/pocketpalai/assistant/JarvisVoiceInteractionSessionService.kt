package com.pocketpal.assistant

import android.content.Intent
import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import com.pocketpal.MainActivity

/**
 * Lightweight session handler triggered by Android's assistant gesture / power button.
 * Opens Jarvis cleanly into voice-ready chat with zero background LLM or KWS crash risk.
 */
class JarvisVoiceInteractionSessionService : VoiceInteractionSessionService() {
  override fun onNewSession(args: Bundle?): VoiceInteractionSession =
    JarvisVoiceInteractionSession(this)
}

private class JarvisVoiceInteractionSession(
  service: VoiceInteractionSessionService,
) : VoiceInteractionSession(service) {
  override fun onShow(args: Bundle?, showFlags: Int) {
    super.onShow(args, showFlags)
    JarvisAssistantModule.pendingAssistTrigger = true
    val launch = Intent(context, MainActivity::class.java).apply {
      action = Intent.ACTION_ASSIST
      putExtra(JarvisAssistantModule.EXTRA_JARVIS_ASSIST, true)
      addFlags(
        Intent.FLAG_ACTIVITY_NEW_TASK or
          Intent.FLAG_ACTIVITY_SINGLE_TOP or
          Intent.FLAG_ACTIVITY_CLEAR_TOP,
      )
    }
    try {
      context.startActivity(launch)
    } catch (_: Exception) {
      // Ignore rare OEM launch restrictions
    }
    hide()
    finish()
  }
}
