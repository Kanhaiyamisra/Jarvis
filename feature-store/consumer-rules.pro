# Keep WorkManager worker and kotlinx.serialization DTOs for :feature-store
-keep class io.github.kanhaiyamisra.jarvis.store.ModelDownloadWorker { *; }
-keep class io.github.kanhaiyamisra.jarvis.store.HfModelSummary { *; }
-keep class io.github.kanhaiyamisra.jarvis.store.HfRepoFile { *; }
-keep class io.github.kanhaiyamisra.jarvis.store.DownloadTargetSpec { *; }
-keepclassmembers class io.github.kanhaiyamisra.jarvis.store.**$$serializer { *; }
