package io.github.kanhaiyamisra.jarvis.devicetools

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.WeakReference
import java.util.Locale

/**
 * Injectable abstraction over [JarvisAccessibilityService] enabling deterministic
 * unit testing of Tier 2 -> Tier 1 fallback paths without an emulator.
 */
interface Tier2AccessibilityBridge {
    val isConnected: StateFlow<Boolean>
    suspend fun tapSendInMessagingApp(expectedPackage: String, userApproved: Boolean): Boolean
    suspend fun tapTopYouTubeResult(): Boolean
    suspend fun toggleQuickSettingsTile(label: String): Boolean
}

/**
 * Opt-in Tier 2 Accessibility Service (default OFF in Android Settings).
 *
 * Security invariants:
 * - [tapSendInMessagingApp] refuses to act unless `userApproved == true` (enforced by
 *   [JarvisDeviceToolsExecutor] strictly after `ApprovalBus` returns ALLOW_ONCE/ALLOW_SESSION)
 *   AND the foreground window package matches `expectedPackage`.
 * - Never reads passwords or unrelated background apps.
 * - Whenever disabled or any selector fails, callers seamlessly fall back to Tier 1 intents.
 */
class JarvisAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instanceRef = WeakReference(this)
        _isConnected.value = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Actions are invoked on demand by JarvisDeviceToolsExecutor; no passive event harvesting.
    }

    override fun onInterrupt() {
        // No continuous speech or gesture queue to interrupt.
    }

    override fun onUnbind(intent: Intent?): Boolean {
        clearInstance()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        clearInstance()
        super.onDestroy()
    }

    private fun clearInstance() {
        if (instanceRef?.get() === this) {
            instanceRef = null
        }
        _isConnected.value = false
    }

    /**
     * Searches the active window belonging strictly to [expectedPackage] for the Send button
     * and invokes [AccessibilityNodeInfo.ACTION_CLICK].
     *
     * STRICTLY gated on `userApproved == true` (set only after `ApprovalBus` ALLOW).
     */
    fun tapSendInMessagingApp(expectedPackage: String, userApproved: Boolean = false): Boolean {
        if (!userApproved || expectedPackage.isBlank()) return false

        val root = findRootForPackage(expectedPackage) ?: return false
        return try {
            val viewIds = SEND_VIEW_IDS[expectedPackage].orEmpty()
            for (viewId in viewIds) {
                val matches = runCatching { root.findAccessibilityNodeInfosByViewId(viewId) }.getOrNull().orEmpty()
                for (candidate in matches) {
                    val desc = nodeLabel(candidate)
                    if (isExcludedSendLabel(desc)) continue
                    if (clickSelfOrParent(candidate)) {
                        return true
                    }
                }
            }

            // Semantic fallback matching exact "Send" / "Send message" labels (never voice-note buttons).
            val semanticTarget = findFirstMatchingNode(root) { node ->
                val label = nodeLabel(node)
                if (label.isEmpty() || isExcludedSendLabel(label)) return@findFirstMatchingNode false
                (label == "send" || label == "send message") && (node.isClickable || hasClickableParent(node))
            } ?: return false

            clickSelfOrParent(semanticTarget)
        } finally {
            recycleQuietly(root)
        }
    }

    /**
     * Finds the first playable video card in YouTube search results and taps it.
     */
    fun tapTopYouTubeResult(): Boolean {
        val root = findRootForPackage(Tier1DeviceActions.PKG_YOUTUBE) ?: return false
        return try {
            val rect = Rect()
            val candidate = findFirstMatchingNode(root) { node ->
                if (!node.isClickable || !node.isEnabled) return@findFirstMatchingNode false
                val className = node.className?.toString().orEmpty()
                if (className.contains("EditText", ignoreCase = true)) return@findFirstMatchingNode false
                val id = node.viewIdResourceName?.lowercase(Locale.ROOT).orEmpty()
                if (YOUTUBE_EXCLUDED_ID_TOKENS.any { it in id }) return@findFirstMatchingNode false

                val label = nodeLabel(node)
                if (YOUTUBE_EXCLUDED_LABELS.any { label == it || label.startsWith("$it ") }) {
                    return@findFirstMatchingNode false
                }

                node.getBoundsInScreen(rect)
                if (rect.height() < 120 || rect.width() < 240 || rect.top < 180) {
                    return@findFirstMatchingNode false
                }

                // Prefer nodes whose accessibility description contains video metadata cues.
                val hasVideoMetadata = label.length >= 16 && YOUTUBE_VIDEO_CUES.any { it in label }
                val isVideoCardId = "video_info" in id || "video_title" in id || "thumbnail" in id
                hasVideoMetadata || isVideoCardId
            } ?: return false

            runCatching { candidate.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)
        } finally {
            recycleQuietly(root)
        }
    }

    /**
     * **Experimental:** Expands Quick Settings shade, finds the tile matching [label], taps it,
     * and collapses the shade. OEM skins (HyperOS/OneUI/Pixel) vary widely, so callers must
     * treat `false` as a normal fallback trigger to Tier 1 settings panels.
     */
    suspend fun toggleQuickSettingsTile(label: String): Boolean {
        val targetTokens = normalizeTileTarget(label) ?: return false
        val opened = runCatching { performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS) }.getOrDefault(false)
        if (!opened) return false

        var clicked = false
        try {
            for (attempt in 0 until 5) {
                delay(300L)
                val roots = collectSystemUiAndActiveRoots()
                try {
                    for (root in roots) {
                        val tile = findFirstMatchingNode(root) { node ->
                            val text = nodeLabel(node).replace("-", "").replace(" ", "")
                            if (text.isEmpty()) return@findFirstMatchingNode false
                            val matchesTarget = targetTokens.any { text == it || text.startsWith(it) }
                            matchesTarget && (node.isClickable || hasClickableParent(node))
                        }
                        if (tile != null && clickSelfOrParent(tile)) {
                            clicked = true
                            break
                        }
                    }
                } finally {
                    roots.forEach { recycleQuietly(it) }
                }
                if (clicked) break
            }
            if (clicked) delay(250L)
        } finally {
            // Collapse Quick Settings shade regardless of match result so the user isn't stuck in it.
            runCatching { performGlobalAction(GLOBAL_ACTION_BACK) }
        }
        return clicked
    }

    private fun findRootForPackage(expectedPackage: String): AccessibilityNodeInfo? {
        val active = runCatching { rootInActiveWindow }.getOrNull()
        if (active != null && active.packageName?.toString() == expectedPackage) {
            return active
        }
        recycleQuietly(active)

        val interactiveWindows = runCatching { windows }.getOrNull().orEmpty()
        for (window in interactiveWindows) {
            val winRoot = runCatching { window.root }.getOrNull() ?: continue
            if (winRoot.packageName?.toString() == expectedPackage) {
                return winRoot
            }
            recycleQuietly(winRoot)
        }
        return null
    }

    private fun collectSystemUiAndActiveRoots(): List<AccessibilityNodeInfo> {
        val roots = mutableListOf<AccessibilityNodeInfo>()
        val interactiveWindows = runCatching { windows }.getOrNull().orEmpty()
        for (window in interactiveWindows) {
            val winRoot = runCatching { window.root }.getOrNull() ?: continue
            val pkg = winRoot.packageName?.toString().orEmpty()
            if (pkg == "com.android.systemui" || pkg.contains("systemui")) {
                roots += winRoot
            } else {
                recycleQuietly(winRoot)
            }
        }
        if (roots.isEmpty()) {
            runCatching { rootInActiveWindow }.getOrNull()?.let { roots += it }
        }
        return roots
    }

    private fun findFirstMatchingNode(
        root: AccessibilityNodeInfo,
        predicate: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < MAX_NODES_VISITED) {
            val current = queue.removeFirst()
            visited++
            if (runCatching { predicate(current) }.getOrDefault(false)) {
                return current
            }
            val childCount = current.childCount
            for (i in 0 until childCount) {
                val child = runCatching { current.getChild(i) }.getOrNull() ?: continue
                queue.add(child)
            }
        }
        return null
    }

    private fun clickSelfOrParent(node: AccessibilityNodeInfo): Boolean {
        if (node.isClickable && node.isEnabled) {
            if (runCatching { node.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)) {
                return true
            }
        }
        var parent = node.parent
        var hops = 0
        while (parent != null && hops < 4) {
            if (parent.isClickable && parent.isEnabled) {
                val clicked = runCatching { parent.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)
                recycleQuietly(parent)
                return clicked
            }
            val next = parent.parent
            recycleQuietly(parent)
            parent = next
            hops++
        }
        recycleQuietly(parent)
        return false
    }

    private fun hasClickableParent(node: AccessibilityNodeInfo): Boolean {
        var parent = node.parent
        var hops = 0
        while (parent != null && hops < 4) {
            if (parent.isClickable && parent.isEnabled) {
                recycleQuietly(parent)
                return true
            }
            val next = parent.parent
            recycleQuietly(parent)
            parent = next
            hops++
        }
        recycleQuietly(parent)
        return false
    }

    private fun nodeLabel(node: AccessibilityNodeInfo): String {
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val text = node.text?.toString()?.trim().orEmpty()
        return (if (desc.isNotEmpty()) desc else text).lowercase(Locale.ROOT)
    }

    private fun isExcludedSendLabel(label: String): Boolean =
        SEND_EXCLUDED_TOKENS.any { it in label }

    private fun normalizeTileTarget(label: String): List<String>? {
        val key = label.trim().lowercase(Locale.ROOT).replace("-", "").replace("_", "").replace(" ", "")
        return when {
            key == "wifi" || key == "wlan" -> listOf("wifi", "wlan", "internet")
            key == "bluetooth" || key == "bt" -> listOf("bluetooth")
            key == "location" || key == "gps" -> listOf("location", "gps")
            key == "internet" || key == "mobiledata" || key == "data" -> listOf("mobiledata", "internet", "cellular")
            else -> null
        }
    }

    private fun recycleQuietly(node: AccessibilityNodeInfo?) {
        if (node == null) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            @Suppress("DEPRECATION")
            runCatching { node.recycle() }
        }
    }

    companion object : Tier2AccessibilityBridge {
        private const val MAX_NODES_VISITED = 400

        private val _isConnected = MutableStateFlow(false)
        override val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        @Volatile
        private var instanceRef: WeakReference<JarvisAccessibilityService>? = null

        private val SEND_VIEW_IDS = mapOf(
            Tier1DeviceActions.PKG_WHATSAPP to listOf("com.whatsapp:id/send", "com.whatsapp.w4b:id/send"),
            Tier1DeviceActions.PKG_TELEGRAM to listOf(
                "org.telegram.messenger:id/chat_send_button",
                "org.telegram.messenger:id/send_button"
            )
        )

        private val SEND_EXCLUDED_TOKENS = listOf("voice", "audio", "record", "mic", "sticker", "attach", "camera")

        private val YOUTUBE_EXCLUDED_ID_TOKENS = listOf(
            "search", "toolbar", "menu_item", "bottom_bar", "pivot_bar", "chip", "filter", "voice"
        )
        private val YOUTUBE_EXCLUDED_LABELS = setOf(
            "navigate up", "search", "voice search", "cast", "notifications",
            "more options", "home", "shorts", "subscriptions", "you", "library",
            "subscribe", "filters", "share", "like", "dislike"
        )
        private val YOUTUBE_VIDEO_CUES = listOf(
            "minute", "second", "hour", "views", "ago", "play video", "live"
        )

        override suspend fun tapSendInMessagingApp(expectedPackage: String, userApproved: Boolean): Boolean {
            if (!userApproved) return false
            val service = instanceRef?.get() ?: return false
            repeat(3) { attempt ->
                if (service.tapSendInMessagingApp(expectedPackage = expectedPackage, userApproved = true)) {
                    return true
                }
                if (attempt < 2) delay(250L)
            }
            return false
        }

        override suspend fun tapTopYouTubeResult(): Boolean {
            val service = instanceRef?.get() ?: return false
            repeat(3) { attempt ->
                if (service.tapTopYouTubeResult()) {
                    return true
                }
                if (attempt < 2) delay(300L)
            }
            return false
        }

        /**
         * **Experimental:** Attempts to toggle a Quick Settings tile via Accessibility.
         */
        override suspend fun toggleQuickSettingsTile(label: String): Boolean {
            val service = instanceRef?.get() ?: return false
            return service.toggleQuickSettingsTile(label)
        }
    }
}
