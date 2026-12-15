package com.infinitycode.automation

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Code-enforced blocking confirmation gate for `infinity_automation_mcp`.
 *
 * - Default outcome is ALWAYS `false` (Deny) on dismissal, timeout, cancellation, or revocation.
 * - Tracks per-session approval and last-action timestamp to enforce both first-action confirmation
 *   and 10-minute idle re-confirmation.
 * - Immediately cancels/denies every pending confirmation when the Accessibility Service is turned off.
 */
class AutomationConfirmationGate(
    private val confirmationTimeoutMs: Long = 60_000L,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val pendingDeferreds = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

    private val _activeRequest = MutableStateFlow<ConfirmationRequest?>(null)
    val activeRequest: StateFlow<ConfirmationRequest?> = _activeRequest.asStateFlow()

    @Volatile
    private var approvedSessionKey: String? = null

    @Volatile
    private var lastActionAtMs: Long = 0L

    fun hasApprovedSession(sessionKey: String): Boolean =
        approvedSessionKey != null && approvedSessionKey == sessionKey

    fun getLastActionAtMs(): Long = lastActionAtMs

    fun recordActionCompleted(sessionKey: String, nowMs: Long = clockMs()) {
        approvedSessionKey = sessionKey
        lastActionAtMs = nowMs
    }

    fun resetSessionApproval() {
        approvedSessionKey = null
        lastActionAtMs = 0L
    }

    /**
     * Suspends until the user taps Allow/Deny in [AutomationConfirmationActivity],
     * times out (60s -> Deny), or is revoked (service turned off -> Deny).
     */
    suspend fun awaitUserDecision(
        request: ConfirmationRequest,
        sessionKey: String,
        onLaunchUi: (ConfirmationRequest) -> Unit,
    ): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        pendingDeferreds[request.requestId] = deferred
        _activeRequest.value = request
        return try {
            onLaunchUi(request)
            val approved = withTimeoutOrNull(confirmationTimeoutMs) {
                deferred.await()
            } ?: false
            if (approved) {
                approvedSessionKey = sessionKey
                lastActionAtMs = clockMs()
            }
            approved
        } finally {
            pendingDeferreds.remove(request.requestId)
            if (_activeRequest.value?.requestId == request.requestId) {
                _activeRequest.value = null
            }
        }
    }

    fun resolveDecision(requestId: String, approved: Boolean) {
        pendingDeferreds.remove(requestId)?.complete(approved)
        if (_activeRequest.value?.requestId == requestId) {
            _activeRequest.value = null
        }
    }

    /**
     * Immediately denies all pending confirmation prompts and resets session approval.
     * Invoked when the user turns off the Accessibility Service or switches chat scope.
     */
    fun revokeAllImmediately() {
        resetSessionApproval()
        val ids = pendingDeferreds.keys.toList()
        for (id in ids) {
            pendingDeferreds.remove(id)?.complete(false)
        }
        _activeRequest.value = null
    }
}
