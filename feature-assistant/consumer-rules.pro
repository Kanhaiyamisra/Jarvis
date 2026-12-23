# Keep Sherpa-ONNX JNI classes and native method entry points
-keep class com.k2fsa.sherpa.onnx.** { *; }
-dontwarn com.k2fsa.sherpa.onnx.**

# Keep Android voice interaction, recognition, wake-word, tile, and overlay components
-keep class io.github.kanhaiyamisra.jarvis.assistant.JarvisVoiceInteractionService { *; }
-keep class io.github.kanhaiyamisra.jarvis.assistant.JarvisVoiceInteractionSessionService { *; }
-keep class io.github.kanhaiyamisra.jarvis.assistant.JarvisRecognitionService { *; }
-keep class io.github.kanhaiyamisra.jarvis.assistant.JarvisAssistantTileService { *; }
-keep class io.github.kanhaiyamisra.jarvis.assistant.WakeWordService { *; }
-keep class io.github.kanhaiyamisra.jarvis.assistant.AssistantOverlayActivity { *; }
