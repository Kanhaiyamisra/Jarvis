package io.github.kanhaiyamisra.jarvis.assistant

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Always-on microphone foreground service hosting [SherpaWakeWordEngine].
 *
 * IMPORTANT: Strictly started from foreground UI via [startFromForeground] — NEVER from `BOOT_COMPLETED`.
 * Automatically pauses below 15% battery (unless charging) and yields microphone when the overlay is open.
 */
class WakeWordService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var wakeEngine: SherpaWakeWordEngine

    private var currentConfig = KwsPhraseConfig()
    private var pausedForBattery = false
    private var pausedForOverlay = false
    private var isForegroundStarted = false
    private var batteryReceiverRegistered = false

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null) return
            handleBatteryUpdate(intent)
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        wakeEngine = SherpaWakeWordEngine(context = this)

        serviceScope.launch {
            wakeEngine.detections.collect { event ->
                AssistantOverlayCoordinator.onWakeDetected(this@WakeWordService, event)
            }
        }

        // Observe live wake-phrase/sensitivity updates from PreferencesRepository when available
        AssistantOverlayCoordinator.currentDependencies().preferencesRepository?.let { repo ->
            serviceScope.launch {
                repo.preferencesFlow
                    .map { prefs ->
                        KwsPhraseConfig(
                            heyJarvis = prefs.wakeHeyJarvis,
                            okayJarvis = prefs.wakeOkayJarvis,
                            jarvis = prefs.wakeJarvis,
                            sensitivity = prefs.wakeSensitivity,
                            secondPassVerify = prefs.wakeSecondPassVerify
                        )
                    }
                    .distinctUntilChanged()
                    .collect { updated ->
                        currentConfig = updated
                        if (!pausedForBattery && !pausedForOverlay) {
                            wakeEngine.updateConfig(updated)
                            updateNotification(buildStatusText())
                        }
                    }
            }
        }

        // Yield microphone while the Assistant overlay is visible so SpeechRecognizer gets clean audio
        serviceScope.launch {
            AssistantOverlayCoordinator.isOverlayActive.collect { active ->
                if (active && !pausedForOverlay) {
                    pausedForOverlay = true
                    wakeEngine.stop(WakeEngineStatus.PausedMicYielded)
                    updateNotification(getString(R.string.jarvis_wake_notif_paused_mic))
                } else if (!active && pausedForOverlay) {
                    pausedForOverlay = false
                    if (!pausedForBattery && hasRecordAudioPermission()) {
                        wakeEngine.start(currentConfig)
                        updateNotification(buildStatusText())
                    }
                }
            }
        }

        registerBatteryReceiver()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (!hasRecordAudioPermission()) {
            Log.w(TAG, "RECORD_AUDIO permission missing; stopping WakeWordService cleanly.")
            stopSelf()
            return START_NOT_STICKY
        }

        if (!promoteToForeground()) {
            stopSelf()
            return START_NOT_STICKY
        }

        val initialBattery = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        if (initialBattery != null) {
            handleBatteryUpdate(initialBattery)
        } else if (!pausedForBattery && !pausedForOverlay) {
            serviceScope.launch {
                wakeEngine.start(currentConfig)
                updateNotification(buildStatusText())
            }
        }

        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        unregisterBatteryReceiver()
        wakeEngine.release()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun promoteToForeground(): Boolean {
        val notification = buildNotification(getString(R.string.jarvis_wake_notif_title), buildStatusText())
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            isForegroundStarted = true
            true
        } catch (e: SecurityException) {
            Log.e(TAG, "Cannot enter microphone FGS state from current context", e)
            false
        } catch (e: IllegalStateException) {
            Log.e(TAG, "Foreground service start blocked by OS state", e)
            false
        }
    }

    private fun handleBatteryUpdate(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else 100

        if (pct < LOW_BATTERY_PAUSE_PERCENT && !isCharging) {
            if (!pausedForBattery) {
                pausedForBattery = true
                serviceScope.launch {
                    wakeEngine.stop(WakeEngineStatus.PausedBatteryLow(pct))
                }
                updateNotification(
                    title = getString(R.string.jarvis_wake_notif_paused_battery),
                    body = "Battery at $pct%. Will auto-resume when charging or above $LOW_BATTERY_RESUME_PERCENT%."
                )
            }
        } else if (pausedForBattery && (isCharging || pct >= LOW_BATTERY_RESUME_PERCENT)) {
            pausedForBattery = false
            if (!pausedForOverlay && hasRecordAudioPermission()) {
                serviceScope.launch {
                    wakeEngine.start(currentConfig)
                    updateNotification(buildStatusText())
                }
            }
        } else if (!pausedForBattery && !pausedForOverlay && wakeEngine.status.value is WakeEngineStatus.Idle) {
            serviceScope.launch {
                wakeEngine.start(currentConfig)
                updateNotification(buildStatusText())
            }
        }
    }

    private fun buildStatusText(): String {
        val enabled = buildList {
            if (currentConfig.heyJarvis) add("\"Hey Jarvis\"")
            if (currentConfig.okayJarvis) add("\"Okay Jarvis\"")
            if (currentConfig.jarvis) add("\"Jarvis\"")
        }
        return if (enabled.isEmpty()) {
            "No wake phrase enabled · Tap to open Assistant"
        } else {
            "Listening for ${enabled.joinToString(" / ")} · Tap to open"
        }
    }

    private fun buildNotification(title: String, body: String): Notification {
        val openIntent = Intent(this, AssistantOverlayActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(AssistantOverlayCoordinator.EXTRA_TRIGGER_SOURCE, OverlayTriggerSource.IN_APP.name)
            putExtra(AssistantOverlayCoordinator.EXTRA_AUTO_LISTEN, true)
        }
        val openPendingIntent = PendingIntent.getActivity(
            this,
            101,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, WakeWordService::class.java).apply { action = ACTION_STOP }
        val stopPendingIntent = PendingIntent.getService(
            this,
            102,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_jarvis_tile)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openPendingIntent)
            .addAction(0, "Open", openPendingIntent)
            .addAction(0, "Pause", stopPendingIntent)
            .build()
    }

    private fun updateNotification(body: String, title: String = getString(R.string.jarvis_wake_notif_title)) {
        if (!isForegroundStarted) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        nm.notify(NOTIFICATION_ID, buildNotification(title, body))
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.jarvis_wake_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.jarvis_wake_channel_desc)
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun registerBatteryReceiver() {
        if (batteryReceiverRegistered) return
        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(batteryReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(batteryReceiver, filter)
        }
        batteryReceiverRegistered = true
    }

    private fun unregisterBatteryReceiver() {
        if (!batteryReceiverRegistered) return
        runCatching { unregisterReceiver(batteryReceiver) }
        batteryReceiverRegistered = false
    }

    private fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    companion object {
        private const val TAG = "WakeWordService"
        private const val CHANNEL_ID = "jarvis_wake_word"
        private const val NOTIFICATION_ID = 4201
        private const val LOW_BATTERY_PAUSE_PERCENT = 15
        private const val LOW_BATTERY_RESUME_PERCENT = 18

        const val ACTION_START = "io.github.kanhaiyamisra.jarvis.assistant.action.START_WAKE_WORD"
        const val ACTION_STOP = "io.github.kanhaiyamisra.jarvis.assistant.action.STOP_WAKE_WORD"

        /**
         * Starts wake-word listening strictly from foreground UI context.
         */
        fun startFromForeground(context: Context): Boolean {
            val hasMic = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasMic) return false

            val intent = Intent(context, WakeWordService::class.java).apply { action = ACTION_START }
            return runCatching {
                ContextCompat.startForegroundService(context, intent)
                true
            }.getOrDefault(false)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, WakeWordService::class.java))
        }
    }
}
