package com.infinitycode.editor.ide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorIdeSupportTest {

    @Test
    fun languageMapCoversCommonFilesAndFallsBackToPlaintext() {
        assertEquals("kotlin", EditorLanguageMap.languageFor("app/Main.kt"))
        assertEquals("kotlin", EditorLanguageMap.languageFor("build.gradle.kts"))
        assertEquals("markdown", EditorLanguageMap.languageFor("README"))
        assertEquals("makefile", EditorLanguageMap.languageFor("tools/Makefile"))
        assertEquals("dockerfile", EditorLanguageMap.languageFor("Dockerfile"))
        assertEquals("xml", EditorLanguageMap.languageFor("app/src/main/AndroidManifest.xml"))
        assertEquals("shellscript", EditorLanguageMap.languageFor("run.sh"))
        assertEquals("plaintext", EditorLanguageMap.languageFor("notes.unknown"))
        assertEquals("plaintext", EditorLanguageMap.languageFor("LICENSE"))
    }

    @Test
    fun savePlanUsesAnAtomicSiblingAndRejectsUnsafeWrites() {
        val plan = EditorSavePlanner.plan("a/b.kt", contentBytes = 10, isReadOnly = false, externalChangeDetected = false)
        assertTrue(plan is SavePlan.AtomicWrite)
        assertEquals("a/b.kt.infinity-tmp", (plan as SavePlan.AtomicWrite).tempSibling)

        assertEquals(
            SaveRejection.READ_ONLY,
            (EditorSavePlanner.plan("a", 1, isReadOnly = true, externalChangeDetected = false) as SavePlan.Rejected).reason,
        )
        assertEquals(
            SaveRejection.TOO_LARGE,
            (EditorSavePlanner.plan("a", 9_000_000, isReadOnly = false, externalChangeDetected = false) as SavePlan.Rejected).reason,
        )
        assertEquals(
            SaveRejection.EXTERNAL_CONFLICT,
            (EditorSavePlanner.plan("a", 1, isReadOnly = false, externalChangeDetected = true) as SavePlan.Rejected).reason,
        )
        assertTrue(
            EditorSavePlanner.plan("a", 1, isReadOnly = false, externalChangeDetected = true, forceOverwriteExternal = true)
                is SavePlan.AtomicWrite,
        )
    }

    @Test
    fun draftRecoveryPicksTheSafeChoice() {
        assertEquals(RecoveryChoice.NOTHING_TO_RECOVER, EditorDraftRecovery.decide("same", "same", "same"))
        assertEquals(RecoveryChoice.KEEP_DISK, EditorDraftRecovery.decide("saved", "saved", "newer-on-disk"))
        assertEquals(RecoveryChoice.RESTORE_DRAFT, EditorDraftRecovery.decide("draft", "saved", "saved"))
        assertEquals(RecoveryChoice.CONFLICT, EditorDraftRecovery.decide("draft", "saved", "changed-on-disk"))
    }

    @Test
    fun settingsMigrationClampsAndDefaults() {
        val migrated = EditorSettingsMigration.migrate(
            LegacyEditorSettings(
                themeId = null,
                fontFamilyId = "  ",
                fontSizeSp = 99f,
                tabWidth = 0,
                wordWrap = true,
                showWhitespace = false,
                showLineNumbers = true,
            ),
        )
        assertEquals(EditorSettingsMigration.DEFAULT_THEME, migrated.themeId)
        assertEquals(EditorSettingsMigration.DEFAULT_FONT, migrated.fontFamilyId)
        assertEquals(28f, migrated.fontSizeSp, 0.001f)
        assertEquals(2, migrated.tabWidth)
        assertTrue(migrated.wordWrap)
    }

    @Test
    fun openFilesPlanKeepsExistingAndReportsMissingAndOverflow() {
        val plan = EditorSessionMigration.planOpenFiles(
            savedPaths = listOf("a.kt", "gone.kt", "a.kt", "b.kt", "c.kt"),
            availablePaths = setOf("a.kt", "b.kt", "c.kt"),
            maxTabs = 2,
        )
        assertEquals(listOf("a.kt", "b.kt"), plan.reopen)
        assertEquals(listOf("gone.kt", "c.kt"), plan.missing)
    }
}
