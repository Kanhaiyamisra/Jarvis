# Keep Jarvis Workspace models and RPC protocol DTOs
-keep class io.github.kanhaiyamisra.jarvis.workspace.** { *; }
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod
-keepclassmembers class * {
    @kotlinx.serialization.Serializable <methods>;
}
-keep,allowobfuscation,allowshrinking class kotlinx.serialization.internal.PluginExceptionsKt { *; }
