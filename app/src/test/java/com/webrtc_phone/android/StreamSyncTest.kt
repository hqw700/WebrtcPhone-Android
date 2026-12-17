package com.webrtc_phone.android

import com.webrtc_phone.android.data.settings.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class StreamSyncTest {
    @Test fun inheritAndReset() {
        val global = StreamSettings()
        val device = global.copy(bitrateMbps = 1.5, stayAwake = true)
        val patch = global.diff(device, global)
        assertEquals(2, patch.length())
        assertFalse(patch.has("fps"))
        val inherited = global.copy(maxFps = 30).overlay(patch)
        assertEquals(30, inherited.maxFps)
        assertEquals(1.5, inherited.bitrateMbps, 0.0)
        assertTrue(inherited.stayAwake)
        val reset = device.diff(global, global)
        assertTrue(reset.has("bitrate") && reset.isNull("bitrate"))
        assertEquals(global, global.overlay(JSONObject()))
    }

    @Test fun roundTrip() {
        val s = StreamSettings(audio = true, audioSource = "mic", audioGain = 0.5,
            minBitrateMbps = 0.1, videoCodecOptions = "profile=1", maxFps = 0, maxSize = 0)
        assertEquals(s, StreamSettings().overlay(JSONObject(s.wire().toString())))
        assertEquals(8.0, StreamSettings().maxBitrateMbps, 0.0)
        assertFalse(StreamSettings().audio)
    }

    @Test fun negotiationAndRollback() = runBlocking {
        val v1 = JSONObject("""{"version":1,"global":{},"devices":{}}""")
        val caps = JSONObject("""{"protocol_version":2,"settings_schema_version":1,"capabilities":{"settings_sync":true,"settings_reset":true,"device_settings":true,"settings_revision":true}}""")
        suspend fun mode(handshake: JSONObject?, sync: JSONObject?, global: JSONObject?) =
            SettingsProtocol.negotiate("test") { path ->
                when (path) {
                    SettingsProtocol.SYNC -> sync
                    SettingsProtocol.GLOBAL -> global
                    else -> handshake
                }
            }.first
        assertEquals(SettingsMode.SYNC, mode(caps, v1, null))
        assertEquals(SettingsMode.SYNC, mode(null, v1, null))
        assertEquals(SettingsMode.LEGACY, mode(null, null, JSONObject()))
        assertEquals(SettingsMode.LOCAL, mode(null, null, null))
        assertEquals(SettingsMode.LEGACY, mode(caps.put("protocol_version", 3), v1, JSONObject()))
        assertTrue(runCatching { mode(null, v1.put("settings_schema_version", 2), JSONObject()) }.isFailure)
        assertTrue(runCatching { SettingsProtocol.negotiate("test") { error("403") } }.isFailure)
    }
}
