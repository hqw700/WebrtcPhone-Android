package com.webrtc_phone.android.data.settings

import android.content.Context
import com.webrtc_phone.android.BuildConfig
import android.widget.Toast
import com.webrtc_phone.android.data.api.ApiClient
import com.webrtc_phone.android.core.net.ApiException
import com.webrtc_phone.android.data.model.AuthSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** 画质档位：一键预设，对标主流云手机“流畅/标清/高清/超清/原画”。CUSTOM 为用户手动调参 */
enum class QualityPreset(
    val label: String,
    val maxSize: Int,
    val maxFps: Int,
    val bitrateMbps: Int,
) {
    SMOOTH("流畅", 720, 30, 2),
    STANDARD("标清", 1080, 30, 4),
    HIGH("高清", 1280, 60, 6),
    ULTRA("超清", 1920, 60, 10),
    ORIGINAL("原画", 0, 60, 16),
    CUSTOM("自定义", 0, 0, 0),
}

enum class VideoCodecPreference(val wireName: String, val label: String) {
    H264("h264", "H.264"), H265("h265", "H.265"), AV1("av1", "AV1"), VP8("vp8", "VP8"), VP9("vp9", "VP9");

    fun resolve(deviceCodecs: List<String>?, receiverMimeTypes: List<String>): String {
        val canEncode = deviceCodecs == null || wireName in deviceCodecs
        val canDecode = receiverMimeTypes.any { it.equals("video/$wireName", ignoreCase = true) }
        return if (canEncode && canDecode) wireName else H264.wireName
    }
}

/** 投屏编码参数（下发给 agent 的 scrcpy_options） */
data class StreamSettings(
    val preset: QualityPreset = QualityPreset.CUSTOM,
    /** 0 = 不限制 */
    val maxSize: Int = QualityPreset.STANDARD.maxSize,
    /** 0 = 不限制 */
    val maxFps: Int = 60,
    val bitrateMbps: Double = 4.0,
    val bwe: Boolean = true,
    val minBitrateMbps: Double = 1.0,
    val maxBitrateMbps: Double = 8.0,
    val audio: Boolean = false,
    val audioSource: String = "output",
    val audioGain: Double = 1.0,
    val audioDup: Boolean = true,
    val audioLowLatency: Boolean = false,
    val videoCodecOptions: String = "",
    val snapshotInterval: Int = 10,
    val previewSize: Int = 360,
    val previewFps: Int = 10,
    val previewBitrate: Double = 1.0,
    val powerOff: Boolean = false,
    val stayAwake: Boolean = false,
    val videoCodec: VideoCodecPreference = VideoCodecPreference.H264,
) {
    fun withPreset(p: QualityPreset): StreamSettings =
        if (p == QualityPreset.CUSTOM) copy(preset = p)
        else copy(preset = p, maxSize = p.maxSize, maxFps = p.maxFps, bitrateMbps = p.bitrateMbps.toDouble())
}

/** 应用级偏好 */
data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val gridColumns: Int = 2,
    val haptics: Boolean = true,
    val keepScreenOn: Boolean = true,
    val clipboardSync: Boolean = true,
    val showNavBar: Boolean = true,
    val showStats: Boolean = false,
    val autoReconnect: Boolean = true,
    /** 投屏时锁定方向：auto 跟随画面 */
    val orientationLock: String = "auto",
)

class SettingsRepository(context: Context) {

    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val _stream = MutableStateFlow(loadStream())
    val stream: StateFlow<StreamSettings> = _stream.asStateFlow()

    private val _app = MutableStateFlow(loadApp())
    val app: StateFlow<AppSettings> = _app.asStateFlow()

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutex = Mutex()
    private val _revision = MutableStateFlow(0L)
    val revision = _revision.asStateFlow()
    private var account: AuthSession? = null
    private var client: ApiClient? = null
    private var cacheKey = "stream.local"
    private var snapshot = JSONObject()
    private val _mode = MutableStateFlow(SettingsMode.CHECKING)
    val mode = _mode.asStateFlow()

    fun bind(session: AuthSession?, api: ApiClient?) {
        if (account == session && client === api) return
        account = session
        client = api
        _mode.value = if (api == null) SettingsMode.LOCAL else SettingsMode.CHECKING
        cacheKey = if (session == null) "stream.local" else "stream.v1.${session.serverUrl.length}:${session.serverUrl}:${session.username}"
        val saved = runCatching { JSONObject(prefs.getString(cacheKey, "{}")!!) }.getOrDefault(JSONObject())
        publish(saved)
        refresh()
    }

    private fun publish(value: JSONObject) {
        snapshot = value
        val global = value.optJSONObject("global")
        _stream.value = if (global == null) loadStream() else StreamSettings().overlay(global)
        _revision.value++
    }

    fun effective(id: String) = stream.value.overlay(snapshot.optJSONObject("devices")?.optJSONObject(id))

    // 直连设备不经过账号信令服务，只在本机按端点和设备保存差异。
    private fun directKey(endpoint: String, id: String) = "direct.${endpoint.length}:$endpoint:$id"

    fun direct(endpoint: String, id: String): StreamSettings {
        val patch = runCatching { JSONObject(prefs.getString(directKey(endpoint, id), "{}")!!) }.getOrNull()
        return stream.value.overlay(patch)
    }

    fun saveDirect(endpoint: String, id: String, next: StreamSettings?) {
        val edit = prefs.edit()
        val key = directKey(endpoint, id)
        if (next == null) edit.remove(key)
        else edit.putString(key, stream.value.diff(next, null).toString())
        edit.apply()
    }

    private suspend fun fetch(api: ApiClient) {
        val (mode, remote) = SettingsProtocol.negotiate(BuildConfig.VERSION_NAME) { path ->
            check(client === api)
            try { JSONObject(api.get(path)) } catch (_: ApiException.NotFound) { null }
        }
        if (client !== api) return
        val value = if (mode == SettingsMode.SYNC) requireNotNull(remote) else {
            val cached = JSONObject(prefs.getString("$cacheKey.$mode", "{}")!!)
            val global = remote ?: cached.optJSONObject("global") ?: snapshot.optJSONObject("global") ?: loadStream().wire()
            JSONObject().put("global", global).put("devices",
                cached.optJSONObject("devices") ?: snapshot.optJSONObject("devices") ?: JSONObject())
        }
        _mode.value = mode
        prefs.edit().putString(cacheKey, value.toString()).apply()
        publish(value)
    }

    fun refresh() {
        val api = client ?: return
        scope.launch {
            mutex.withLock {
                if (api === client) runCatching { fetch(api) }.onFailure {
                    if (api === client) _mode.value = SettingsMode.OFFLINE
                }
            }
        }
    }

    fun updateStream(transform: (StreamSettings) -> StreamSettings) = edit("", false, transform)
    fun updateDevice(id: String, transform: (StreamSettings) -> StreamSettings) = edit(id, false, transform)
    fun resetDevice(id: String) = edit(id, true) { it }
    fun resetStream() = edit("", true) { StreamSettings() }

    private fun edit(id: String, reset: Boolean, transform: (StreamSettings) -> StreamSettings) {
        val api = client
        scope.launch {
            mutex.withLock {
                if (api !== client) return@withLock
                try {
                    if (api != null && mode.value != SettingsMode.SYNC) fetch(api)
                    if (api !== client) return@withLock
                    val base = effective(id)
                    val next = transform(base)
                    require(next.minBitrateMbps <= next.maxBitrateMbps) { "最低码率不得超过最高码率" }
                    val patch = base.diff(next, if (id.isEmpty()) null else stream.value)
                    if (!reset && patch.length() == 0) return@withLock
                    val active = mode.value
                    if (id.isEmpty() && active != SettingsMode.LOCAL && account?.isAdmin != true)
                        throw ApiException.Forbidden("仅管理员可修改全局画质，请在投屏页设置单机画质")
                    val result = if (api != null && active == SettingsMode.SYNC) {
                        val body = JSONObject().put("version", snapshot.getLong("version"))
                            .put("settings_schema_version", 1).put("device_id", id).put("patch", patch).put("reset", reset)
                        SettingsProtocol.validate(JSONObject(api.post(SettingsProtocol.SYNC, body)))
                    } else {
                        val local = JSONObject(snapshot.toString())
                        if (id.isNotEmpty()) {
                            val devices = local.optJSONObject("devices") ?: JSONObject()
                            val dev = if (reset) JSONObject() else devices.optJSONObject(id) ?: JSONObject()
                            local.put("devices", devices.put(id, SettingsProtocol.patch(dev, patch)))
                        } else if (api != null && active == SettingsMode.LEGACY) {
                            val latest = JSONObject(api.get(SettingsProtocol.GLOBAL))
                            if (api !== client) return@withLock
                            val body = SettingsProtocol.patch(latest, if (reset) next.wire() else patch)
                            val response = JSONObject(api.post(SettingsProtocol.GLOBAL, body))
                            check(response.optString("status") == "success") { "旧版服务器未确认保存" }
                            local.put("global", body)
                        } else local.put("global", next.wire())
                        local
                    }
                    if (api !== client) return@withLock
                    val editor = prefs.edit().putString(cacheKey, result.toString())
                    if (active != SettingsMode.SYNC) editor.putString("$cacheKey.$active", result.toString())
                    editor.apply()
                    publish(result)
                } catch (e: Exception) {
                    if (api !== client) return@withLock
                    Toast.makeText(appContext, "投屏配置保存失败，${e.message}", Toast.LENGTH_LONG).show()
                    refresh()
                }
            }
        }
    }

    @Synchronized
    fun updateApp(transform: (AppSettings) -> AppSettings) {
        val v = transform(_app.value).let { it.copy(gridColumns = it.gridColumns.coerceIn(1, 4)) }
        prefs.edit()
            .putString("a_theme", v.themeMode.name)
            .putInt("a_grid", v.gridColumns)
            .putBoolean("a_haptics", v.haptics)
            .putBoolean("a_keep_on", v.keepScreenOn)
            .putBoolean("a_clipboard", v.clipboardSync)
            .putBoolean("a_navbar", v.showNavBar)
            .putBoolean("a_stats", v.showStats)
            .putBoolean("a_reconnect", v.autoReconnect)
            .putString("a_orientation", v.orientationLock)
            .apply()
        _app.value = v
    }

    private fun loadStream(): StreamSettings {
        val d = StreamSettings()
        return StreamSettings(
            preset = runCatching { QualityPreset.valueOf(prefs.getString("s_preset", d.preset.name)!!) }
                .getOrDefault(d.preset),
            maxSize = prefs.getInt("s_max_size", d.maxSize),
            maxFps = prefs.getInt("s_max_fps", d.maxFps),
            bitrateMbps = prefs.getInt("s_bitrate", d.bitrateMbps.toInt()).toDouble(),
            bwe = prefs.getBoolean("s_bwe", d.bwe),
            minBitrateMbps = prefs.getInt("s_min_bitrate", d.minBitrateMbps.toInt()).toDouble(),
            maxBitrateMbps = prefs.getInt("s_max_bitrate", d.maxBitrateMbps.toInt()).toDouble(),
            audio = prefs.getBoolean("s_audio", d.audio),
            videoCodec = VideoCodecPreference.entries.find { it.wireName == prefs.getString("s_video_codec", null) } ?: d.videoCodec,
            powerOff = prefs.getBoolean("s_power_off", d.powerOff),
            stayAwake = prefs.getBoolean("s_stay_awake", d.stayAwake),
        )
    }

    private fun loadApp(): AppSettings {
        val d = AppSettings()
        return AppSettings(
            themeMode = runCatching { ThemeMode.valueOf(prefs.getString("a_theme", d.themeMode.name)!!) }
                .getOrDefault(d.themeMode),
            gridColumns = prefs.getInt("a_grid", d.gridColumns),
            haptics = prefs.getBoolean("a_haptics", d.haptics),
            keepScreenOn = prefs.getBoolean("a_keep_on", d.keepScreenOn),
            clipboardSync = prefs.getBoolean("a_clipboard", d.clipboardSync),
            showNavBar = prefs.getBoolean("a_navbar", d.showNavBar),
            showStats = prefs.getBoolean("a_stats", d.showStats),
            autoReconnect = prefs.getBoolean("a_reconnect", d.autoReconnect),
            orientationLock = prefs.getString("a_orientation", d.orientationLock) ?: d.orientationLock,
        )
    }
}
