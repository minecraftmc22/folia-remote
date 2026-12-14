package com.minecraftmc22.foliaremote.data.local

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

private val Context.remoteDataStore by preferencesDataStore(name = "folia_remote")

/**
 * 一台已配对的电脑。
 *
 * `id` 只在本机有意义（切换用），`tokenHash` 是电脑端给的设备指纹——将来如果想在手机上
 * 核对「电脑端那个设备列表里哪一行是我」，就是它。
 */
@Serializable
data class ServerEntry(
    val id: String = "",
    @SerialName("host") val host: String = "",
    @SerialName("port") val port: Int = 0,
    @SerialName("token") val token: String = "",
    @SerialName("deviceName") val deviceName: String = "Folia 遥控",
    /** 显示名：默认 `host:port`，配对后可以改。 */
    @SerialName("name") val name: String = "",
    @SerialName("tokenHash") val tokenHash: String = "",
) {
    val displayName: String get() = name.ifBlank { "$host:$port" }
    val address: String get() = "$host:$port"
}

/** 全部本机设置：配对过的电脑 + 当前用的是哪台 + 本机的显示偏好。 */
@Serializable
data class AppSettings(
    val servers: List<ServerEntry> = emptyList(),
    val activeId: String = "",
    /** 歌词区是否显示译文（电脑端会把译文随歌词一起发下来，这里只决定显示与否）。 */
    val showTranslation: Boolean = false,
    /** 启动时自动去 GitHub 查有没有新版本。 */
    val autoCheckUpdate: Boolean = true,
    /**
     * 播放页屏幕常亮：停在播放页时不让屏幕熄灭。
     * 默认开——这是个「看着歌词听歌」的场景，屏幕总是几分钟自己黑掉很打扰；
     * 不想要的人（比如当后台遥控用）到设置里关掉即可。
     */
    val keepScreenOn: Boolean = true,
    /** 横屏播放页两栏顺序：false 左控制栏右歌词（默认），true 左歌词右控制栏。 */
    val isLandscapeLyricsLeft: Boolean = false,
    /**
     * 用户点过「不再提醒」的那个版本。
     *
     * 只对这一个版本生效：发到下一个版本（比它新）时还会再提醒一次，
     * 否则用户点过一次「不再提醒」就永远收不到更新了。
     */
    val ignoredUpdateVersion: String = "",
) {
    val active: ServerEntry? get() = servers.firstOrNull { it.id == activeId }
}

private val StoreJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

class SettingsStore(private val context: Context) {
    private object Keys {
        val SERVERS = stringPreferencesKey("servers.v2")
        val ACTIVE = stringPreferencesKey("activeId.v2")
        val SHOW_TRANSLATION = booleanPreferencesKey("lyrics.showTranslation")
        val AUTO_CHECK_UPDATE = booleanPreferencesKey("update.autoCheck")
        val IGNORED_UPDATE_VERSION = stringPreferencesKey("update.ignoredVersion")
        val KEEP_SCREEN_ON = booleanPreferencesKey("player.keepScreenOn")
        val LANDSCAPE_LYRICS_LEFT = booleanPreferencesKey("player.landscapeLyricsLeft")

        // v1 的单条记录，只读一次用于迁移。
        val LEGACY_HOST = stringPreferencesKey("host")
        val LEGACY_PORT = stringPreferencesKey("port")
        val LEGACY_TOKEN = stringPreferencesKey("token")
        val LEGACY_DEVICE = stringPreferencesKey("device")
    }

    val settings: Flow<AppSettings> = context.remoteDataStore.data.map { prefs ->
        val raw = prefs[Keys.SERVERS]
        val parsed = if (raw.isNullOrBlank()) {
            emptyList()
        } else {
            runCatching { StoreJson.decodeFromString<List<ServerEntry>>(raw) }.getOrDefault(emptyList())
        }
        // 老版本只存了一台电脑：第一次读到时把它搬进来，用户不用重新配对。
        val legacyToken = prefs[Keys.LEGACY_TOKEN].orEmpty()
        val servers = if (parsed.isEmpty() && legacyToken.isNotBlank()) {
            listOf(
                ServerEntry(
                    id = UUID.randomUUID().toString(),
                    host = prefs[Keys.LEGACY_HOST].orEmpty(),
                    port = prefs[Keys.LEGACY_PORT]?.toIntOrNull() ?: 0,
                    token = legacyToken,
                    deviceName = prefs[Keys.LEGACY_DEVICE] ?: "Folia 遥控",
                ),
            )
        } else {
            parsed
        }
        val activeId = prefs[Keys.ACTIVE]
            ?.takeIf { id -> servers.any { it.id == id } }
            ?: servers.firstOrNull()?.id.orEmpty()
        AppSettings(
            servers = servers,
            activeId = activeId,
            showTranslation = prefs[Keys.SHOW_TRANSLATION] ?: false,
            // 默认开：更新是这种「局域网小工具」最容易忘的事，开箱自动提醒一次比较合适。
            autoCheckUpdate = prefs[Keys.AUTO_CHECK_UPDATE] ?: true,
            keepScreenOn = prefs[Keys.KEEP_SCREEN_ON] ?: true,
            isLandscapeLyricsLeft = prefs[Keys.LANDSCAPE_LYRICS_LEFT] ?: false,
            ignoredUpdateVersion = prefs[Keys.IGNORED_UPDATE_VERSION].orEmpty(),
        )
    }

    suspend fun save(settings: AppSettings) {
        context.remoteDataStore.edit { prefs ->
            prefs[Keys.SERVERS] = StoreJson.encodeToString(settings.servers)
            prefs[Keys.ACTIVE] = settings.activeId
            prefs[Keys.SHOW_TRANSLATION] = settings.showTranslation
            prefs[Keys.AUTO_CHECK_UPDATE] = settings.autoCheckUpdate
            prefs[Keys.KEEP_SCREEN_ON] = settings.keepScreenOn
            prefs[Keys.LANDSCAPE_LYRICS_LEFT] = settings.isLandscapeLyricsLeft
            prefs[Keys.IGNORED_UPDATE_VERSION] = settings.ignoredUpdateVersion
            // 迁移完就把旧字段清掉，避免下次又被搬一遍。
            prefs.remove(Keys.LEGACY_HOST)
            prefs.remove(Keys.LEGACY_PORT)
            prefs.remove(Keys.LEGACY_TOKEN)
            prefs.remove(Keys.LEGACY_DEVICE)
        }
    }
}
