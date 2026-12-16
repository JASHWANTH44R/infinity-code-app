package com.infinitycode.auth

import com.google.android.gms.tasks.Task
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

/** Minimal Task -> coroutine await (avoids an extra play-services coroutines dependency). */
internal suspend fun <T> Task<T>.awaitTask(): T = suspendCancellableCoroutine { cont ->
    addOnCompleteListener { task ->
        if (!cont.isActive) return@addOnCompleteListener
        val error = task.exception
        if (task.isSuccessful && error == null) {
            cont.resume(task.result)
        } else {
            cont.resumeWithException(error ?: IllegalStateException("Task failed without an exception"))
        }
    }
    cont.invokeOnCancellation { /* underlying Firebase tasks are not cancellable; result is ignored */ }
}
