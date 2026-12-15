package com.infinitycode

import com.infinitycode.engine.OpenCodeClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Plain JVM regression test (no Robolectric) for OpenCode v2's tier-array pricing shape.
 *
 * Robolectric on an ARM64 Linux host needs a native Conscrypt library that is not published for
 * linux-aarch_64, so this specific parser check runs without the Android test runner.
 */
class OpenCodeCatalogCostArrayTest {

    @Test
    fun parseProviderCatalogJson_readsOpenCodeV2CostTierArrayAsFree() {
        val client = OpenCodeClient()
        val v2Response = """
            {
              "location": { "directory": "/root" },
              "data": [
                {
                  "id": "big-pickle",
                  "modelID": "big-pickle",
                  "providerID": "opencode",
                  "name": "Big Pickle",
                  "cost": [{ "input": 0, "output": 0, "cache": { "read": 0, "write": 0 } }],
                  "status": "active",
                  "enabled": true,
                  "limit": { "context": 200000, "output": 32000 }
                }
              ]
            }
        """.trimIndent()

        val parsed = client.parseProviderCatalogJson(v2Response, "/api/model", 200)

        assertTrue(parsed.success)
        assertEquals(1, parsed.models.size)
        val model = parsed.models.first()
        assertEquals("opencode", model.providerId)
        assertEquals("big-pickle", model.modelId)
        assertEquals(0.0, model.costInputPerMillion ?: -1.0, 0.0)
        assertEquals(0.0, model.costOutputPerMillion ?: -1.0, 0.0)
        assertTrue("Zero-cost tier array must mark the model Free", model.isFree)
        assertTrue("A free built-in OpenCode model must be usable without a key", model.usableNow)
    }
}
