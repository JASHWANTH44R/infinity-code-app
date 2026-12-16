package com.infinitycode.auth

/** Where to go right after a successful sign-in (mirrors the splash routing rules). */
enum class PostSignInRoute {
    PERMISSIONS,
    INSTALL_OPENCODE,
    DASHBOARD,
}

fun postSignInRoute(
    setupComplete: Boolean,
    linuxInstalled: Boolean,
    openCodeInstalled: Boolean,
    openCodeSupported: Boolean,
): PostSignInRoute = when {
    setupComplete || (linuxInstalled && !openCodeSupported) -> PostSignInRoute.DASHBOARD
    linuxInstalled && !openCodeInstalled -> PostSignInRoute.INSTALL_OPENCODE
    else -> PostSignInRoute.PERMISSIONS
}

/**
 * Whether Firebase session state must force the mandatory sign-in screen again.
 * No user -> force. Token fetch failed while online -> expired -> force. Token fetch
 * failed while offline -> keep the cached session (the app stays fully usable offline
 * once signed in; Firebase refreshes the token silently when back online).
 */
fun shouldForceSignIn(
    hasUser: Boolean,
    tokenFetchSucceeded: Boolean,
    isOnline: Boolean,
): Boolean = !hasUser || (!tokenFetchSucceeded && isOnline)
