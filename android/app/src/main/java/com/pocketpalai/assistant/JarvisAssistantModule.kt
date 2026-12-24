package com.pocketpal.assistant

import android.app.Activity
import android.app.role.RoleManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.facebook.react.bridge.ActivityEventListener
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.BaseActivityEventListener
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReactContextBaseJavaModule
import com.facebook.react.bridge.ReactMethod
import com.facebook.react.bridge.UiThreadUtil
import com.facebook.react.modules.core.DeviceEventManagerModule

/**
 * Chrome-style Default Digital Assistant (`ROLE_ASSISTANT`) prompt + Android built-in
 * offline `SpeechRecognizer` integration.
 *
 * Intentionally ships ZERO Sherpa-ONNX KWS native binaries (eliminates the `SIGABRT`
 * crash in `/downsample/Reshape_1`).
 */
class JarvisAssistantModule(
  private val reactContext: ReactApplicationContext,
) : ReactContextBaseJavaModule(reactContext) {

  companion object {
    const val NAME = "JarvisAssistantModule"
    const val REQ_ROLE_ASSISTANT = 4721
    const val EXTRA_JARVIS_ASSIST = "io.github.kanhaiyamisra.jarvis.EXTRA_ASSIST"
    const val EVENT_SPEECH = "JarvisSpeechEvent"

    @Volatile var pendingAssistTrigger: Boolean = false
  }

  private var pendingRolePromise: Promise? = null
  private var speechRecognizer: SpeechRecognizer? = null

  private val activityEventListener: ActivityEventListener = object : BaseActivityEventListener() {
    override fun onActivityResult(activity: Activity, requestCode: Int, resultCode: Int, data: Intent?) {
      if (requestCode == REQ_ROLE_ASSISTANT) {
        val p = pendingRolePromise
        pendingRolePromise = null
        val granted = isDefaultAssistantHeld()
        p?.resolve(granted)
      }
    }
  }

  init {
    reactContext.addActivityEventListener(activityEventListener)
  }

  override fun getName(): String = NAME

  @ReactMethod fun addListener(@Suppress("UNUSED_PARAMETER") eventName: String) {}
  @ReactMethod fun removeListeners(@Suppress("UNUSED_PARAMETER") count: Int) {}

  override fun invalidate() {
    reactContext.removeActivityEventListener(activityEventListener)
    UiThreadUtil.runOnUiThread {
      try {
        speechRecognizer?.destroy()
      } catch (_: Exception) {}
      speechRecognizer = null
    }
    super.invalidate()
  }

  private fun isDefaultAssistantHeld(): Boolean {
    return try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val rm = reactContext.getSystemService(RoleManager::class.java)
        if (rm != null && rm.isRoleHeld(RoleManager.ROLE_ASSISTANT)) {
          return true
        }
      }
      val assistSetting = Settings.Secure.getString(
        reactContext.contentResolver,
        "assistant",
      )
      assistSetting?.contains(reactContext.packageName) == true
    } catch (_: Exception) {
      false
    }
  }

  @ReactMethod
  fun isDefaultAssistant(promise: Promise) {
    promise.resolve(isDefaultAssistantHeld())
  }

  @ReactMethod
  fun isAssistantRoleAvailable(promise: Promise) {
    val available = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      try {
        val rm = reactContext.getSystemService(RoleManager::class.java)
        rm?.isRoleAvailable(RoleManager.ROLE_ASSISTANT) == true
      } catch (_: Exception) {
        false
      }
    } else {
      false
    }
    promise.resolve(available)
  }

  @ReactMethod
  fun requestDefaultAssistant(promise: Promise) {
    val activity = reactContext.currentActivity
    if (activity == null) {
      promise.resolve(false)
      return
    }
    if (isDefaultAssistantHeld()) {
      promise.resolve(true)
      return
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      try {
        val rm = reactContext.getSystemService(RoleManager::class.java)
        if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_ASSISTANT)) {
          pendingRolePromise?.resolve(false)
          pendingRolePromise = promise
          val intent = rm.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT)
          activity.startActivityForResult(intent, REQ_ROLE_ASSISTANT)
          return
        }
      } catch (_: Exception) {
        pendingRolePromise = null
      }
    }
    // OEM / HyperOS fallback: open Android's Default Digital Assistant settings page.
    try {
      val settingsIntent = Intent(Settings.ACTION_VOICE_INPUT_SETTINGS).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
      reactContext.startActivity(settingsIntent)
      promise.resolve(false)
    } catch (e: Exception) {
      promise.reject("ASSISTANT_SETTINGS_ERROR", e.message, e)
    }
  }

  @ReactMethod
  fun openVoiceInputSettings(promise: Promise) {
    try {
      val intent = Intent(Settings.ACTION_VOICE_INPUT_SETTINGS).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
      reactContext.startActivity(intent)
      promise.resolve(true)
    } catch (e: Exception) {
      promise.reject("OPEN_SETTINGS_ERROR", e.message, e)
    }
  }

  @ReactMethod
  fun consumePendingAssistTrigger(promise: Promise) {
    val hit = pendingAssistTrigger
    pendingAssistTrigger = false
    promise.resolve(hit)
  }

  private fun emitSpeech(type: String, text: String = "", error: String = "") {
    if (!reactContext.hasActiveReactInstance()) return
    val map = Arguments.createMap().apply {
      putString("type", type)
      if (text.isNotEmpty()) putString("text", text)
      if (error.isNotEmpty()) putString("error", error)
    }
    reactContext
      .getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter::class.java)
      .emit(EVENT_SPEECH, map)
  }

  @ReactMethod
  fun startSpeechRecognition(languageTag: String?, promise: Promise) {
    UiThreadUtil.runOnUiThread {
      try {
        speechRecognizer?.destroy()
        val sr = if (
          Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
          SpeechRecognizer.isOnDeviceRecognitionAvailable(reactContext)
        ) {
          SpeechRecognizer.createOnDeviceSpeechRecognizer(reactContext)
        } else {
          SpeechRecognizer.createSpeechRecognizer(reactContext)
        }
        speechRecognizer = sr
        sr.setRecognitionListener(object : RecognitionListener {
          override fun onReadyForSpeech(params: Bundle?) = emitSpeech("ready")
          override fun onBeginningOfSpeech() = emitSpeech("speaking")
          override fun onRmsChanged(rmsdB: Float) {}
          override fun onBufferReceived(buffer: ByteArray?) {}
          override fun onEndOfSpeech() = emitSpeech("end")
          override fun onError(error: Int) = emitSpeech("error", error = "speech_error_$error")
          override fun onResults(results: Bundle?) {
            val best = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            emitSpeech("final", text = best)
          }
          override fun onPartialResults(partialResults: Bundle?) {
            val best = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            if (best.isNotEmpty()) emitSpeech("partial", text = best)
          }
          override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
          putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
          putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
          if (!languageTag.isNullOrBlank()) {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
          }
        }
        sr.startListening(intent)
        promise.resolve(true)
      } catch (e: Exception) {
        promise.reject("SPEECH_START_ERROR", e.message, e)
      }
    }
  }

  @ReactMethod
  fun stopSpeechRecognition(promise: Promise) {
    UiThreadUtil.runOnUiThread {
      try {
        speechRecognizer?.stopListening()
      } catch (_: Exception) {}
      promise.resolve(true)
    }
  }
}
