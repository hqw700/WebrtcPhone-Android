package com.webrtc_phone.android.data.settings

import org.json.JSONObject

internal fun StreamSettings.wire() = JSONObject()
    .put("previewSize", previewSize).put("previewFps", previewFps).put("previewBitrate", previewBitrate)
    .put("size", maxSize).put("fps", maxFps).put("bitrate", bitrateMbps)
    .put("minBitrate", minBitrateMbps).put("maxBitrate", maxBitrateMbps).put("bwe", bwe)
    .put("videoCodec", videoCodec.wireName).put("videoCodecOptions", videoCodecOptions)
    .put("audio", audio).put("audioSource", audioSource).put("audioGain", audioGain)
    .put("audioDup", audioDup).put("audioLowLatency", audioLowLatency)
    .put("stayAwake", stayAwake).put("powerOff", powerOff).put("snapshotInterval", snapshotInterval)

internal fun StreamSettings.overlay(o: JSONObject?): StreamSettings {
    if (o == null) return this
    val min = o.optDouble("minBitrate", minBitrateMbps)
    val max = o.optDouble("maxBitrate", maxBitrateMbps)
    val result = copy(
        maxSize = o.optInt("size", maxSize), maxFps = o.optInt("fps", maxFps),
        bitrateMbps = o.optDouble("bitrate", bitrateMbps), bwe = o.optBoolean("bwe", bwe),
        minBitrateMbps = if (o.has("minBitrate")) min else minOf(min, max),
        maxBitrateMbps = if (o.has("minBitrate")) maxOf(min, max) else max,
        audio = o.optBoolean("audio", audio), audioSource = o.optString("audioSource", audioSource),
        audioGain = o.optDouble("audioGain", audioGain), audioDup = o.optBoolean("audioDup", audioDup),
        audioLowLatency = o.optBoolean("audioLowLatency", audioLowLatency),
        videoCodec = VideoCodecPreference.entries.find { it.wireName == o.optString("videoCodec") } ?: videoCodec,
        videoCodecOptions = o.optString("videoCodecOptions", videoCodecOptions),
        previewSize = o.optInt("previewSize", previewSize), previewFps = o.optInt("previewFps", previewFps),
        previewBitrate = o.optDouble("previewBitrate", previewBitrate),
        snapshotInterval = o.optInt("snapshotInterval", snapshotInterval),
        powerOff = o.optBoolean("powerOff", powerOff), stayAwake = o.optBoolean("stayAwake", stayAwake),
    )
    return result.copy(preset = QualityPreset.entries.find {
        it.maxSize == result.maxSize && it.maxFps == result.maxFps && it.bitrateMbps.toDouble() == result.bitrateMbps
    } ?: QualityPreset.CUSTOM)
}

internal fun StreamSettings.diff(next: StreamSettings, global: StreamSettings?): JSONObject {
    val base = wire()
    val inherited = global?.wire()
    val values = next.wire()
    val patch = JSONObject()
    for (key in values.keys()) {
        val v = values.get(key)
        if (base.get(key) != v) patch.put(key, if (inherited?.opt(key) == v) JSONObject.NULL else v)
    }
    return patch
}
