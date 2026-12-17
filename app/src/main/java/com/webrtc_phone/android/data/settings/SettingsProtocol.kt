package com.webrtc_phone.android.data.settings

import org.json.JSONObject

enum class SettingsMode(val label: String) {
    CHECKING("正在确认服务器能力"), SYNC("全局和单机配置与服务器同步"),
    LEGACY("旧版服务器，单机配置仅保存在本机"), LOCAL("配置仅保存在本机"),
    OFFLINE("同步不可用，正在使用缓存")
}

internal object SettingsProtocol {
    const val SYNC = "/api/settings/sync"
    const val GLOBAL = "/api/default_settings"

    fun validate(value: JSONObject): JSONObject {
        require(value.optInt("settings_schema_version", 1) == 1 && value.getLong("version") >= 0)
        value.getJSONObject("global")
        value.getJSONObject("devices")
        return value
    }

    // 只有明确的 404 返回 null。授权失败、网络错误和损坏的响应都不能触发本地写入。
    suspend fun negotiate(version: String, get: suspend (String) -> JSONObject?): Pair<SettingsMode, JSONObject?> {
        val caps = get("/api/capabilities?client=android&client_version=$version&protocol_version=2&settings_schema_version=1")
        val flags = caps?.getJSONObject("capabilities")
        val full = caps == null || (caps.optInt("protocol_version") == 2 && caps.optInt("settings_schema_version") == 1 &&
            caps.optString("settings_mode") !in setOf("local", "legacy") &&
            listOf("settings_sync", "device_settings", "settings_revision", "settings_reset").all { flags?.optBoolean(it) == true })
        if (full) get(SYNC)?.let { return SettingsMode.SYNC to validate(it) }
        if (caps?.optString("settings_mode") != "local" && flags?.optBoolean("global_settings", true) != false) {
            get(GLOBAL)?.let { return SettingsMode.LEGACY to it }
        }
        return SettingsMode.LOCAL to null
    }

    fun patch(base: JSONObject, changes: JSONObject): JSONObject {
        for (key in changes.keys()) {
            if (changes.isNull(key)) base.remove(key) else base.put(key, changes.get(key))
        }
        return base
    }
}
