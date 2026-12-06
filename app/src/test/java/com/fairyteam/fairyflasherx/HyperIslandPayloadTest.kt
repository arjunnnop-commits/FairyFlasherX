package com.fairyteam.fairyflasherx

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HyperIslandPayloadTest {

    @Test
    fun determinateFlashPayloadMatchesHyperOsSpec() {
        val json = HyperIslandPayload.buildJsonParam(
            title = "Flashing system",
            subtitle = "34.2 MB/s • 18s left",
            percent = 64,
            firstFloat = true
        )
        assertTrue(json.contains("\"protocol\":3"))
        assertTrue(json.contains("\"business\":\"fairy_flash\""))
        assertTrue(json.contains("\"islandFirstFloat\":true"))
        assertTrue(json.contains("\"combinePicInfo\""))
        assertTrue(json.contains("\"progress\":64"))
        assertTrue(json.contains("\"progressTextInfo\""))
        assertTrue(json.contains("\"title\":\"64%\""))
        assertTrue(json.contains("\"title\":\"Flashing system • 64%\""))
        assertTrue(json.contains("\"action\":\"miui.focus.action_stop\""))
        assertTrue(json.contains("\"type\":1,\"actionTitle\":\"Stop\""))
        // HyperOS Focus Notification enforces a strict 3072-byte JSON payload ceiling
        assertTrue(json.toByteArray(Charsets.UTF_8).size < 3072)
    }

    @Test
    fun indeterminateFlashPayloadOmitsNegativeProgress() {
        val json = HyperIslandPayload.buildJsonParam(
            title = "Flashing boot",
            subtitle = "Waiting for fastboot...",
            percent = -1,
            firstFloat = false
        )
        assertFalse(json.contains("\"progress\":-"))
        assertFalse(json.contains("\"combinePicInfo\""))
        assertFalse(json.contains("\"progressTextInfo\""))
        assertTrue(json.contains("\"title\":\"Flashing\""))
        assertTrue(json.contains("\"title\":\"Flashing boot\""))
        assertTrue(json.toByteArray(Charsets.UTF_8).size < 3072)
    }

    @Test
    fun progressClampsSafelyTo100() {
        val json = HyperIslandPayload.buildJsonParam(
            title = "Flashing \"super\"",
            subtitle = "Done",
            percent = 140
        )
        assertTrue(json.contains("\"progress\":100"))
        assertTrue(json.contains("Flashing \\\"super\\\""))
    }
}
