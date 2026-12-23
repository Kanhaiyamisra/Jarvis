# Keep AccessibilityService instantiated by the Android system framework
-keep class io.github.kanhaiyamisra.jarvis.devicetools.JarvisAccessibilityService { *; }

# Keep public device tool entry points and companion objects
-keepattributes *Annotation*, Signature
-keepclassmembers class io.github.kanhaiyamisra.jarvis.devicetools.** {
    *** Companion;
}
-keep class io.github.kanhaiyamisra.jarvis.devicetools.DeviceToolsLoopbackServer { *; }
-keep class io.github.kanhaiyamisra.jarvis.devicetools.JarvisDeviceToolsExecutor { *; }
-keep class io.github.kanhaiyamisra.jarvis.devicetools.DeterministicFastPath { *; }
-keep class io.github.kanhaiyamisra.jarvis.devicetools.FastPathMatch { *; }
-keep class io.github.kanhaiyamisra.jarvis.devicetools.OpenMeteoWeatherClient { *; }
-keep class io.github.kanhaiyamisra.jarvis.devicetools.WeatherReport { *; }
