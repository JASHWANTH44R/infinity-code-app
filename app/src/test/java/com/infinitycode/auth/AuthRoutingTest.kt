package com.infinitycode.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthRoutingTest {

    @Test
    fun postSignInRouteMatrix() {
        // Fresh user: full setup flow from Permissions.
        assertEquals(
            PostSignInRoute.PERMISSIONS,
            postSignInRoute(
                setupComplete = false,
                linuxInstalled = false,
                openCodeInstalled = false,
                openCodeSupported = true,
            ),
        )
        // Linux done, OpenCode missing (e.g. after sign-out on a configured device).
        assertEquals(
            PostSignInRoute.INSTALL_OPENCODE,
            postSignInRoute(
                setupComplete = false,
                linuxInstalled = true,
                openCodeInstalled = false,
                openCodeSupported = true,
            ),
        )
        // Fully set up returning user -> straight to dashboard.
        assertEquals(
            PostSignInRoute.DASHBOARD,
            postSignInRoute(
                setupComplete = true,
                linuxInstalled = true,
                openCodeInstalled = true,
                openCodeSupported = true,
            ),
        )
        // 32-bit ARM: Linux-only setup is complete without OpenCode.
        assertEquals(
            PostSignInRoute.DASHBOARD,
            postSignInRoute(
                setupComplete = false,
                linuxInstalled = true,
                openCodeInstalled = false,
                openCodeSupported = false,
            ),
        )
        // setupComplete wins even if individual flags lag (self-heal resets clear it later).
        assertEquals(
            PostSignInRoute.DASHBOARD,
            postSignInRoute(
                setupComplete = true,
                linuxInstalled = false,
                openCodeInstalled = false,
                openCodeSupported = true,
            ),
        )
    }

    @Test
    fun shouldForceSignInMatrix() {
        // No user at all -> always force sign-in.
        assertTrue(shouldForceSignIn(hasUser = false, tokenFetchSucceeded = false, isOnline = true))
        assertTrue(shouldForceSignIn(hasUser = false, tokenFetchSucceeded = false, isOnline = false))
        // Valid cached/refreshed token -> proceed.
        assertFalse(shouldForceSignIn(hasUser = true, tokenFetchSucceeded = true, isOnline = true))
        assertFalse(shouldForceSignIn(hasUser = true, tokenFetchSucceeded = true, isOnline = false))
        // Expired token while online -> force sign-in again.
        assertTrue(shouldForceSignIn(hasUser = true, tokenFetchSucceeded = false, isOnline = true))
        // Expired token while offline -> keep cached session (usable offline; refreshes later).
        assertFalse(shouldForceSignIn(hasUser = true, tokenFetchSucceeded = false, isOnline = false))
    }
}
