package com.infinitycode.updates

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.infinitycode.data.InstallPreferencesRepository
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppUpdatesTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun release(
        versionCode: Int,
        versionName: String = "1.0.$versionCode",
        isCritical: Boolean = false,
        minSupportedVersionCode: Int = 0,
        isBeta: Boolean = false,
        active: Boolean = true,
        sha256: String = "a".repeat(64),
        downloadUrl: String = "https://example.com/releases/$versionCode/app-release.apk",
    ) = AppRelease(
        versionCode = versionCode,
        versionName = versionName,
        changelog = listOf("Change $versionCode"),
        downloadUrl = downloadUrl,
        fileSizeBytes = 26_000_000L,
        sha256 = sha256,
        isCritical = isCritical,
        minSupportedVersionCode = minSupportedVersionCode,
        isBeta = isBeta,
        createdAtMs = 1_700_000_000_000L,
        active = active,
    )

    private class FakeSource(val result: AppReleaseFetchResult) : AppReleaseSource {
        var calls = 0
        override suspend fun fetchActiveReleases(): AppReleaseFetchResult {
            calls += 1
            return result
        }
    }

    @Test
    fun parseRunQueryResponse_readsRealFields_andRejectsInvalidShaOrInactive() {
        val raw = """
            [
              {"document":{"name":"projects/p/databases/(default)/documents/appReleases/36","fields":{
                "versionCode":{"integerValue":"36"},
                "versionName":{"stringValue":"1.0.36"},
                "changelog":{"arrayValue":{"values":[{"stringValue":"New updater"},{"stringValue":"Faster"}]}},
                "downloadUrl":{"stringValue":"https://example.com/releases/36/app-release.apk"},
                "fileSizeBytes":{"integerValue":"26000000"},
                "sha256":{"stringValue":"${"A".repeat(64)}"},
                "isCritical":{"booleanValue":true},
                "minSupportedVersionCode":{"integerValue":"30"},
                "isBeta":{"booleanValue":false},
                "createdAt":{"timestampValue":"2026-12-19T10:00:00Z"},
                "active":{"booleanValue":true}
              }}},
              {"document":{"name":"projects/p/databases/(default)/documents/appReleases/37","fields":{
                "versionCode":{"integerValue":"37"},
                "versionName":{"stringValue":"1.0.37"},
                "changelog":{"arrayValue":{"values":[]}},
                "downloadUrl":{"stringValue":"https://example.com/releases/37/app-release.apk"},
                "fileSizeBytes":{"integerValue":"26000000"},
                "sha256":{"stringValue":"not-a-sha"},
                "isCritical":{"booleanValue":false},
                "minSupportedVersionCode":{"integerValue":"0"},
                "isBeta":{"booleanValue":false},
                "createdAt":{"timestampValue":"2026-12-19T10:00:00Z"},
                "active":{"booleanValue":true}
              }}},
              {"document":{"name":"projects/p/databases/(default)/documents/appReleases/38","fields":{
                "versionCode":{"integerValue":"38"},
                "versionName":{"stringValue":"1.0.38"},
                "changelog":{"arrayValue":{"values":[]}},
                "downloadUrl":{"stringValue":"https://example.com/releases/38/app-release.apk"},
                "fileSizeBytes":{"integerValue":"26000000"},
                "sha256":{"stringValue":"${"b".repeat(64)}"},
                "isCritical":{"booleanValue":false},
                "minSupportedVersionCode":{"integerValue":"0"},
                "isBeta":{"booleanValue":false},
                "createdAt":{"timestampValue":"2026-12-19T10:00:00Z"},
                "active":{"booleanValue":false}
              }}}
            ]
        """.trimIndent()
        val parsed = FirestoreAppReleaseClient.parseRunQueryResponse(raw)
        assertNotNull(parsed)
        assertEquals(1, parsed!!.size)
        val r = parsed.single()
        assertEquals(36, r.versionCode)
        assertEquals("1.0.36", r.versionName)
        assertEquals(listOf("New updater", "Faster"), r.changelog)
        assertEquals("a".repeat(64), r.sha256)
        assertTrue(r.isCritical)
        assertEquals(30, r.minSupportedVersionCode)
        assertFalse(r.isBeta)
        assertTrue(r.active)
    }

    @Test
    fun debugBuild_neverCallsNetwork() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = InstallPreferencesRepository(context)
        val source = FakeSource(AppReleaseFetchResult(isSuccess = true, releases = listOf(release(36))))
        val repo = UpdateRepository(prefs, source, isDebugBuild = true, currentVersionCode = 35)
        val result = repo.checkForUpdates()
        assertTrue(result is UpdateCheckResult.DisabledDebug)
        assertEquals(0, source.calls)
    }

    @Test
    fun betaToggle_excludesBetaByDefault_andIncludesWhenEnabled() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = InstallPreferencesRepository(context)
        prefs.setBetaUpdatesEnabled(false)
        val stable = release(36, versionName = "1.0.36")
        val beta = release(37, versionName = "1.1.0-beta", isBeta = true)
        val source = FakeSource(AppReleaseFetchResult(isSuccess = true, releases = listOf(stable, beta)))
        val repo = UpdateRepository(prefs, source, isDebugBuild = false, currentVersionCode = 35)

        val stableOnly = repo.checkForUpdates()
        assertTrue(stableOnly is UpdateCheckResult.UpdateAvailable)
        assertEquals(36, (stableOnly as UpdateCheckResult.UpdateAvailable).release.versionCode)
        assertFalse(stableOnly.mandatory)

        prefs.setBetaUpdatesEnabled(true)
        val withBeta = repo.checkForUpdates()
        assertTrue(withBeta is UpdateCheckResult.UpdateAvailable)
        assertEquals(37, (withBeta as UpdateCheckResult.UpdateAvailable).release.versionCode)
        assertEquals(true, withBeta.betaEnabled)
    }

    @Test
    fun mandatoryRules_criticalOrBelowMinSupported_andUpToDateWhenNoNewer() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = InstallPreferencesRepository(context)
        prefs.setBetaUpdatesEnabled(false)
        val critical = release(36, isCritical = true, minSupportedVersionCode = 0)
        val repoCritical = UpdateRepository(
            prefs,
            FakeSource(AppReleaseFetchResult(isSuccess = true, releases = listOf(critical))),
            isDebugBuild = false,
            currentVersionCode = 35,
        )
        val criticalResult = repoCritical.checkForUpdates() as UpdateCheckResult.UpdateAvailable
        assertTrue(criticalResult.mandatory)

        val belowMin = release(36, isCritical = false, minSupportedVersionCode = 36)
        val repoBelowMin = UpdateRepository(
            prefs,
            FakeSource(AppReleaseFetchResult(isSuccess = true, releases = listOf(belowMin))),
            isDebugBuild = false,
            currentVersionCode = 35,
        )
        assertTrue((repoBelowMin.checkForUpdates() as UpdateCheckResult.UpdateAvailable).mandatory)

        val sameVersion = release(35)
        val repoUpToDate = UpdateRepository(
            prefs,
            FakeSource(AppReleaseFetchResult(isSuccess = true, releases = listOf(sameVersion))),
            isDebugBuild = false,
            currentVersionCode = 35,
        )
        val upToDate = repoUpToDate.checkForUpdates()
        assertTrue(upToDate is UpdateCheckResult.UpToDate)
        assertEquals(0L, 0L)
    }

    @Test
    fun offlineCheck_returnsClearErrorAndPersistsLastChecked() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = InstallPreferencesRepository(context)
        val source = FakeSource(AppReleaseFetchResult(isSuccess = false, errorSummary = "Network error"))
        val repo = UpdateRepository(
            prefs,
            source,
            isDebugBuild = false,
            currentVersionCode = 35,
            clock = { 123_456L },
        )
        val result = repo.checkForUpdates()
        assertTrue(result is UpdateCheckResult.Failure)
        val failure = result as UpdateCheckResult.Failure
        assertTrue(failure.message.contains("Check your internet connection"))
        assertEquals(123_456L, failure.lastCheckedAtMs)
        assertEquals(123_456L, repo.lastCheckedAtMs())
    }

    @Test
    fun sha256Verification_acceptsMatch_andDeletesMismatchedFile() {
        val file = temp.newFile("update.apk")
        file.writeBytes("real apk bytes".toByteArray())
        val sha = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
            .joinToString("") { "%02x".format(it) }

        val actual = AppUpdateDownloader.verifyApkSha256OrAbort(file, sha)
        assertEquals(sha, actual)
        assertTrue(file.exists())

        try {
            AppUpdateDownloader.verifyApkSha256OrAbort(file, "0".repeat(64))
            throw AssertionError("Expected checksum mismatch")
        } catch (expected: IOException) {
            assertTrue(expected.message!!.contains("SHA-256 verification"))
        }
        assertFalse("Mismatched APK must be deleted", file.exists())
    }

    @Test
    fun releaseValidation_rejectsInsecureUrlAndMissingFields() {
        assertTrue(release(36).isValid())
        assertFalse(release(36, downloadUrl = "http://insecure.example/app.apk").isValid())
        assertFalse(release(36, versionName = " ").isValid())
        assertFalse(release(36, sha256 = "short").isValid())
    }
}
