package com.webrtc_phone.android.rtc

import org.json.JSONObject

/**
 * request-offer 的 scrcpy_options（字段与 Web 端 DeviceClient.vue 一致）。
 * 注意 video_source 两种模式都必须显式发送：agent 跨会话保留上次取值，
 * 普通模式缺省会残留 "camera"。
 */
object ScrcpyOptions {

    fun restrict(options: JSONObject, keys: Set<String>?) {
        if (keys == null) return
        if ("audio" !in keys || ("audio_source" !in keys && options.optString("audio_source", "output") != "output")) {
            options.put("audio", false)
        }
        for (key in listOf("bwe", "min_bitrate", "max_bitrate", "power_off", "stay_awake", "video_codec_options",
            "snapshot_interval", "audio_dup", "audio_source", "audio_gain", "audio_low_latency", "video_codec")) {
            if (key !in keys) options.remove(key)
        }
        if ("video_codec" !in keys) options.remove("video_codec_options")
    }

    fun build(target: StreamTarget): JSONObject {
        val s = target.settings
        val o = JSONObject()
            .put("max_fps", s.maxFps)
            .put("max_size", s.maxSize)
            .put("bitrate", (s.bitrateMbps * MBPS).toInt())
            .put("min_bitrate", (s.minBitrateMbps * MBPS).toInt())
            .put("max_bitrate", (s.maxBitrateMbps * MBPS).toInt())
            .put("bwe", s.bwe)
            .put("audio", s.audio)
            .put("audio_gain", s.audioGain)
            .put("audio_source", s.audioSource)
            .put("audio_dup", s.audioDup)
            .put("audio_low_latency", s.audioLowLatency)
            .put("snapshot_interval", s.snapshotInterval)
            .put("video_codec_options", s.videoCodecOptions)
            .put("power_off", s.powerOff)
            .put("stay_awake", s.stayAwake)

        when (val m = target.mode) {
            StreamMode.Screen, is StreamMode.SecondaryDisplay -> o.put("video_source", "display")
            is StreamMode.Camera -> {
                val c = m.params
                o.put("video_source", "camera")
                    .put("camera_facing", c.facing)
                    .put("camera_id", c.cameraId)
                    .put("camera_size", c.size)
                    .put("camera_fps", c.fps)
                    .put("camera_high_speed", false)
                    .put("camera_ar", "16:9")
                    .put("camera_zoom", c.zoom)
                    .put("camera_orientation", "auto")
                    .put("camera_low_power", false)
                if (c.micAudio) {
                    o.put("audio", true).put("audio_source", "mic")
                }
            }
        }
        return o
    }

    private const val MBPS = 1_000_000L
}
