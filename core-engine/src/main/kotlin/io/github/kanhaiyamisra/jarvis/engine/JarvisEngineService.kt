package io.github.kanhaiyamisra.jarvis.engine

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import io.github.kanhaiyamisra.jarvis.hardware.MemoryTelemetry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File

/**
 * Foreground `specialUse` service hosting the active [EngineBackend] and
 * 2-second [OomWatchdog]. Unloads the local LLM server gracefully under critical
 * RAM pressure or Android `onTrimMemory` callbacks so the device never freezes.
 */
class JarvisEngineService : Service() {

    inner class LocalBinder : Binder() {
        fun service(): JarvisEngineService = this@JarvisEngineService
    }

    private val binder = LocalBinder()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var diskKvCacheManager: DiskKvCacheManager
        private set
    lateinit var engineBackend: EngineBackend
        private set
    lateinit var oomWatchdog: OomWatchdog
        private set

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()

        diskKvCacheManager = DiskKvCacheManager(
            cacheRootDir = File(cacheDir, "kv_cache"),
            engineVersionTag = LlamaServerArgsBuilder.PINNED_ENGINE_TAG
        )
        engineBackend = LlamaServerBackend(
            nativeLibraryDir = File(applicationInfo.nativeLibraryDir),
            workDir = File(filesDir, "engine"),
            diskKvCacheManager = diskKvCacheManager
        )
        oomWatchdog = OomWatchdog(
            memoryProvider = { MemoryTelemetry.snapshot(this) },
            onSoftPressure = { snap ->
                updateNotification("Low RAM (${snap.availableMiB} MiB free) — compacting recommended")
            },
            onCriticalPressure = { snap, reason ->
                updateNotification("Stopped model safely to protect phone (${snap.availableMiB} MiB free)")
                engineBackend.stop("OOM Watchdog: $reason")
            }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, buildNotification("Local engine ready (0 MB LLM idle)"))
        oomWatchdog.start(serviceScope)
        return START_NOT_STICKY
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        serviceScope.launch {
            oomWatchdog.onTrimMemory(level)
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        oomWatchdog.stop()
        serviceScope.launch {
            engineBackend.stop("Service destroyed")
            serviceScope.cancel()
        }
        super.onDestroy()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Jarvis Local Engine",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows status while Jarvis runs local AI inference on device."
            }
            nm?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Jarvis Engine")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm?.notify(NOTIFICATION_ID, buildNotification(text))
    }

    companion object {
        const val CHANNEL_ID = "jarvis_engine_channel"
        const val NOTIFICATION_ID = 1001
    }
}
