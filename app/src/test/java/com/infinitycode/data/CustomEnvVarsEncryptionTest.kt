package com.infinitycode.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.infinitycode.security.SecretStore
import java.util.Base64
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Ignore
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Custom env var values are often API keys: they must be stored Keystore-encrypted,
 * with one-time migration of the legacy plaintext DataStore entry.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@Ignore("bisect PR3 CI failure")
class CustomEnvVarsEncryptionTest {

    private lateinit var context: Context

    private val fakeSecretStore = object : SecretStore {
        override fun encrypt(plaintext: String): String =
            "enc_v1:" + Base64.getEncoder().encodeToString(plaintext.reversed().toByteArray())

        override fun decrypt(ciphertext: String): String =
            String(Base64.getDecoder().decode(ciphertext.removePrefix("enc_v1:"))).reversed()

        override fun maskForDisplay(secret: String): String = "****"
    }

    @Before
    fun setUp() = runTest {
        context = ApplicationProvider.getApplicationContext()
        InstallPreferencesRepository(context, fakeSecretStore)
            .clearUserAppPreferencesPreservingInstall()
    }

    @Test
    fun legacyPlaintextEnvVarsMigrateToEncryptedOnSnapshot() = runTest {
        val repo = InstallPreferencesRepository(context, fakeSecretStore)
        repo.seedLegacyPlaintextCustomEnvVarsForTest(
            """{"MY_API_KEY":"sk-test-value-123","PLAIN":"hello"}""",
        )

        val snapshot = repo.getSnapshot()
        assertEquals("sk-test-value-123", snapshot.customEnvVars["MY_API_KEY"])
        assertEquals("hello", snapshot.customEnvVars["PLAIN"])

        val (rawLegacy, rawEncrypted) = repo.readRawStoredCustomEnvVarFields()
        assertNull("legacy plaintext env vars must be removed after migration", rawLegacy)
        assertNotNull(rawEncrypted)
        assertFalse(rawEncrypted!!.contains("sk-test-value-123"))
    }

    @Test
    fun setAndRemoveEnvVarWriteEncryptedOnly() = runTest {
        val repo = InstallPreferencesRepository(context, fakeSecretStore)
        repo.setCustomEnvVar("TOKEN", "secret-token-value")

        val (rawLegacy, rawEncrypted) = repo.readRawStoredCustomEnvVarFields()
        assertNull(rawLegacy)
        assertNotNull(rawEncrypted)
        assertFalse(rawEncrypted!!.contains("secret-token-value"))
        assertEquals("secret-token-value", repo.getSnapshot().customEnvVars["TOKEN"])

        repo.removeCustomEnvVar("TOKEN")
        assertFalse(repo.getSnapshot().customEnvVars.containsKey("TOKEN"))
        val (legacyAfterRemove, _) = repo.readRawStoredCustomEnvVarFields()
        assertNull(legacyAfterRemove)
    }
}
