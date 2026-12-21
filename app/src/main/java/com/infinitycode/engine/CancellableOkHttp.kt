package com.infinitycode.engine

import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response

/**
 * Cancellation-aware replacement for the blocking [Call.execute].
 *
 * `withTimeoutOrNull` (and any other coroutine cancellation) cannot interrupt a thread
 * parked inside `execute()` or inside a blocking response-body read: the timeout fires,
 * the caller moves on, and the orphaned call keeps holding its socket — and, for
 * provider sync, the caller's mutex — until a socket timeout eventually trips.
 *
 * This helper instead:
 *  - enqueues the call and suspends, cancelling the call if the coroutine is cancelled
 *    while waiting for response headers, and
 *  - registers a cancellation handler for the whole [block] so cancelling the coroutine
 *    (e.g. a caller-side timeout) also cancels the call mid-body-read, which closes the
 *    socket and unblocks the read.
 *
 * The response is closed when [block] returns or throws, exactly like `execute().use { }`.
 * [block] runs on the caller's dispatcher, so callers should already be on an IO
 * dispatcher if [block] reads the body.
 */
@OptIn(InternalCoroutinesApi::class)
internal suspend inline fun <T> Call.executeCancellable(block: (Response) -> T): T {
    val job = currentCoroutineContext()[Job]
    // onCancelling = true so the handler runs as soon as cancellation begins, not only
    // once this coroutine has finished unwinding (which a blocked body read prevents).
    val handle = job?.invokeOnCompletion(onCancelling = true) { cause ->
        if (cause is CancellationException) cancel()
    }
    try {
        return awaitResponse().use(block)
    } catch (t: Throwable) {
        // Cancelling the call mid-body-read unblocks the read with an
        // IOException("Canceled"), not a CancellationException. Translate it
        // back so caller timeouts (withTimeoutOrNull etc.) see proper
        // coroutine cancellation instead of a spurious IO failure.
        if (t !is CancellationException && job?.isCancelled == true) {
            throw CancellationException("Call cancelled").apply { initCause(t) }
        }
        throw t
    } finally {
        handle?.dispose()
    }
}

internal suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(
        object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) {
                    continuation.resumeWithException(e)
                }
            }

            override fun onResponse(call: Call, response: Response) {
                if (continuation.isActive) {
                    continuation.resume(response)
                } else {
                    // Cancelled while headers were in flight; nobody will read this body.
                    response.close()
                }
            }
        },
    )
}
