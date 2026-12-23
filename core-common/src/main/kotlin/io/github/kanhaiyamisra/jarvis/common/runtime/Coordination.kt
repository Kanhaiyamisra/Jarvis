package io.github.kanhaiyamisra.jarvis.common.runtime

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

enum class LlmOwner {
    NONE,
    WORKSPACE,
    ASSISTANT
}

/**
 * Enforces the STRICT single-LLM RAM invariant across Jarvis:
 * Workspace large LLM and Assistant tiny on-demand LLM can NEVER reside in RAM simultaneously.
 */
object GlobalLlmMutex {
    private val mutex = Mutex()
    private val _activeOwner = MutableStateFlow(LlmOwner.NONE)
    val activeOwner: StateFlow<LlmOwner> = _activeOwner.asStateFlow()

    private val evictCallbacks = mutableMapOf<LlmOwner, suspend (String) -> Unit>()

    fun registerEvictCallback(owner: LlmOwner, onEvict: suspend (reason: String) -> Unit) {
        synchronized(evictCallbacks) {
            evictCallbacks[owner] = onEvict
        }
    }

    /**
     * Acquires exclusive LLM RAM ownership, gracefully unloading any previous owner first.
     */
    suspend fun <T> withExclusiveOwner(
        owner: LlmOwner,
        reason: String = "Switching active mode",
        block: suspend () -> T
    ): T = mutex.withLock {
        val current = _activeOwner.value
        if (current != LlmOwner.NONE && current != owner) {
            val cb = synchronized(evictCallbacks) { evictCallbacks[current] }
            cb?.invoke(reason)
            _activeOwner.value = LlmOwner.NONE
        }
        _activeOwner.value = owner
        block()
    }

    suspend fun releaseOwner(owner: LlmOwner) = mutex.withLock {
        if (_activeOwner.value == owner) {
            _activeOwner.value = LlmOwner.NONE
        }
    }

    suspend fun evictIfOwner(owner: LlmOwner, reason: String) = mutex.withLock {
        if (_activeOwner.value == owner) {
            val cb = synchronized(evictCallbacks) { evictCallbacks[owner] }
            cb?.invoke(reason)
            _activeOwner.value = LlmOwner.NONE
        }
    }
}

enum class ApprovalDecision {
    ALLOW_ONCE,
    ALLOW_SESSION,
    DENY
}

data class PendingApproval(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val detail: String,
    val scopeKey: String,
    val primaryActionLabel: String = "Allow once",
    val isDeviceAction: Boolean = false
)

/**
 * Shared inline action approval bus powering Grok-Bot/Manus-style approval cards
 * for both Pi shell/edit commands and Tier 2 WhatsApp/Telegram/SMS actions.
 */
object ApprovalBus {
    private val sessionAllowed = mutableSetOf<String>()
    private val waiters = mutableMapOf<String, kotlinx.coroutines.CompletableDeferred<ApprovalDecision>>()

    private val _pendingQueue = MutableStateFlow<List<PendingApproval>>(emptyList())
    val pendingQueue: StateFlow<List<PendingApproval>> = _pendingQueue.asStateFlow()

    fun isAllowedForSession(scopeKey: String): Boolean = synchronized(sessionAllowed) {
        scopeKey in sessionAllowed
    }

    fun clearSessionApprovals() = synchronized(sessionAllowed) {
        sessionAllowed.clear()
    }

    suspend fun requestApproval(approval: PendingApproval): ApprovalDecision {
        if (isAllowedForSession(approval.scopeKey)) {
            return ApprovalDecision.ALLOW_ONCE
        }
        val deferred = kotlinx.coroutines.CompletableDeferred<ApprovalDecision>()
        synchronized(waiters) {
            waiters[approval.id] = deferred
            _pendingQueue.value = _pendingQueue.value + approval
        }
        return deferred.await()
    }

    fun resolve(approvalId: String, decision: ApprovalDecision) {
        val deferred = synchronized(waiters) {
            val item = _pendingQueue.value.firstOrNull { it.id == approvalId }
            if (item != null && decision == ApprovalDecision.ALLOW_SESSION) {
                synchronized(sessionAllowed) { sessionAllowed += item.scopeKey }
            }
            _pendingQueue.value = _pendingQueue.value.filterNot { it.id == approvalId }
            waiters.remove(approvalId)
        }
        deferred?.complete(decision)
    }
}
