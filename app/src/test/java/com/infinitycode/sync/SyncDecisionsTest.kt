package com.infinitycode.sync

import com.infinitycode.model.AppThemeMode
import com.infinitycode.model.PersistedInstallState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncDecisionsTest {

    @Test
    fun decideMatrix() {
        // Nothing anywhere.
        assertEquals(SyncFileDecision.NO_OP, SyncDecisions.decide(null, null, null))
        // Only local exists (never synced) -> upload.
        assertEquals(SyncFileDecision.UPLOAD, SyncDecisions.decide("aaa", null, null))
        assertEquals(SyncFileDecision.UPLOAD, SyncDecisions.decide("aaa", null, "aaa"))
        // Only remote exists (fresh device) -> download.
        assertEquals(SyncFileDecision.DOWNLOAD, SyncDecisions.decide(null, "bbb", null))
        // Identical content -> nothing to do regardless of baseline.
        assertEquals(SyncFileDecision.NO_OP, SyncDecisions.decide("aaa", "aaa", "zzz"))
        assertEquals(SyncFileDecision.NO_OP, SyncDecisions.decide("aaa", "aaa", null))
        // Only local changed since baseline -> upload.
        assertEquals(SyncFileDecision.UPLOAD, SyncDecisions.decide("new-local", "base", "base"))
        // Only remote changed since baseline -> download.
        assertEquals(SyncFileDecision.DOWNLOAD, SyncDecisions.decide("base", "new-remote", "base"))
        // Both changed since baseline -> conflict, never silently overwrite.
        assertEquals(SyncFileDecision.CONFLICT, SyncDecisions.decide("local-v2", "remote-v2", "base"))
        // No baseline but both exist and differ -> conflict (cannot prove who is newer).
        assertEquals(SyncFileDecision.CONFLICT, SyncDecisions.decide("local", "remote", null))
    }

    @Test
    fun pathsArePerUserScoped() {
        assertEquals("users/u1/settings", SyncPaths.settingsDocument("u1"))
        assertEquals("users/u1/projects", SyncPaths.projectsCollection("u1"))
        assertEquals("users/u1/projects/p1", SyncPaths.projectDocument("u1", "p1"))
        assertEquals(
            "users/u1/projects/p1/files/src/main/App.kt",
            SyncPaths.storageObject("u1", "p1", "src/main/App.kt"),
        )
        assertTrue(SyncPaths.fileMetaDocument("u1", "p1", "src/App.kt").startsWith("users/u1/projects/p1/fileMeta/"))
        // Different relative paths must not collide; same path must be stable.
        assertEquals(SyncPaths.metaId("a/b.txt"), SyncPaths.metaId("a/b.txt"))
        assertNotEquals(SyncPaths.metaId("a/b.txt"), SyncPaths.metaId("a/c.txt"))
        assertNotEquals(SyncPaths.settingsDocument("u1"), SyncPaths.settingsDocument("u2"))
    }

    @Test
    fun settingsRoundTripAndNumericCoercion() {
        val original = SyncableSettings(
            themeMode = AppThemeMode.DARK.name,
            editorFontSizeSp = 18,
            terminalFontSizeSp = 13,
            hapticsEnabled = false,
            notificationsEnabled = false,
            announcementBannersEnabled = false,
            pushAnnouncementsEnabled = true,
            responseTimeoutSec = 120,
            modelPickerProviderId = "prov-1",
            defaultCatalogProviderId = "opencode",
            defaultCatalogModelId = "deepseek-v4.1-flash-free",
        )
        val restored = SyncableSettings.fromMap(original.toMap())
        assertEquals(original, restored)

        // Firestore may return numbers as Long or Double depending on how they were written.
        val coerced = SyncableSettings.fromMap(
            mapOf<String, Any?>(
                SyncableSettings.KEY_EDITOR_FONT_SIZE to 20L,
                SyncableSettings.KEY_TERMINAL_FONT_SIZE to 15.0,
                SyncableSettings.KEY_THEME_MODE to "LIGHT",
            ),
        )
        assertEquals(20, coerced?.editorFontSizeSp)
        assertEquals(15, coerced?.terminalFontSizeSp)
        assertEquals("LIGHT", coerced?.themeMode)

        assertNull(SyncableSettings.fromMap(emptyMap()))
    }

    @Test
    fun settingsFromPersistedStateExcludesSecretsAndInstallState() {
        val state = PersistedInstallState(
            isLoaded = true,
            setupComplete = true,
            selectedDistro = com.infinitycode.model.LinuxDistro.DEBIAN_13,
            linuxInstalled = true,
            openCodeInstalled = true,
            serverPassword = "do-not-sync-me",
            themeMode = AppThemeMode.LIGHT,
            editorFontSizeSp = 16,
            terminalFontSizeSp = 11,
            hapticsEnabled = false,
            responseTimeoutSec = 60,
            modelPickerProviderId = "prov-x",
            defaultCatalogProviderId = "opencode",
            defaultCatalogModelId = "model-y",
        )
        val synced = SyncableSettings.from(state)
        assertEquals("LIGHT", synced.themeMode)
        assertEquals(16, synced.editorFontSizeSp)
        assertEquals(11, synced.terminalFontSizeSp)
        assertEquals(false, synced.hapticsEnabled)
        assertEquals(60, synced.responseTimeoutSec)
        assertEquals("prov-x", synced.modelPickerProviderId)
        assertEquals("opencode", synced.defaultCatalogProviderId)
        assertEquals("model-y", synced.defaultCatalogModelId)
        // The serialized form must never contain the server password or install flags.
        val serialized = synced.toMap().toString()
        assertTrue("password leaked into sync payload" !in serialized)
        assertTrue("do-not-sync-me" !in serialized)
    }
}
