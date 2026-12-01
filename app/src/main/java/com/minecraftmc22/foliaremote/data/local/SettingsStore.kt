package com.minecraftmc22.foliaremote.data.local

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.remoteDataStore by preferencesDataStore(name = "folia_remote")

/** 手机端保存的连接信息：主机、端口、token、设备名。 */
data class RemoteSettings(
    val host: String = "",
    val port: Int = 0,
    val token: String = "",
    val deviceName: String = "Folia 遥控",
)

class SettingsStore(private val context: Context) {
    private object Keys {
        val HOST = stringPreferencesKey("host")
        val PORT = stringPreferencesKey("port")
        val TOKEN = stringPreferencesKey("token")
        val DEVICE = stringPreferencesKey("device")
    }

    val settings: Flow<RemoteSettings> = context.remoteDataStore.data.map { prefs ->
        RemoteSettings(
            host = prefs[Keys.HOST] ?: "",
            port = prefs[Keys.PORT]?.toIntOrNull() ?: 0,
            token = prefs[Keys.TOKEN] ?: "",
            deviceName = prefs[Keys.DEVICE] ?: "Folia 遥控",
        )
    }

    suspend fun save(settings: RemoteSettings) {
        context.remoteDataStore.edit { prefs ->
            prefs[Keys.HOST] = settings.host
            prefs[Keys.PORT] = settings.port.toString()
            prefs[Keys.TOKEN] = settings.token
            prefs[Keys.DEVICE] = settings.deviceName
        }
    }

    suspend fun clearToken() {
        context.remoteDataStore.edit { prefs ->
            prefs.remove(Keys.TOKEN)
        }
    }
}
