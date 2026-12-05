package com.jeiel85.badasugi.link

import android.content.Context
import com.jeiel85.badasugi.data.KeystoreCipher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray

/** 연결한 PC — 토큰은 Keystore 로 감싸 둔다 */
data class PcLink(
    val pcId: String,
    val pcName: String,
    val hosts: List<String>,
    val port: Int,
    val fingerprint: String,
    val token: String,
    val deviceId: String,
    val version: String,
    val lastHost: String?,
)

class PcStore(context: Context) {
    private val prefs = context.getSharedPreferences("pc", Context.MODE_PRIVATE)
    private val cipher = KeystoreCipher("badasugi.pc")
    private val _link = MutableStateFlow(read())
    val link: StateFlow<PcLink?> = _link.asStateFlow()

    private fun read(): PcLink? {
        val sealed = prefs.getString("token", null) ?: return null
        val token = cipher.decrypt(sealed) ?: return null
        val hosts = runCatching {
            val a = JSONArray(prefs.getString("hosts", "[]"))
            (0 until a.length()).map { a.getString(it) }
        }.getOrDefault(emptyList())
        return PcLink(
            pcId = prefs.getString("pcId", "") ?: "",
            pcName = prefs.getString("pcName", "") ?: "",
            hosts = hosts,
            port = prefs.getInt("port", 0),
            fingerprint = prefs.getString("fp", "") ?: "",
            token = token,
            deviceId = prefs.getString("deviceId", "") ?: "",
            version = prefs.getString("version", "") ?: "",
            lastHost = prefs.getString("lastHost", null),
        ).takeIf { it.hosts.isNotEmpty() && it.port > 0 && PinnedTls.isFingerprint(it.fingerprint) }
    }

    @Synchronized
    fun save(l: PcLink) {
        prefs.edit()
            .putString("pcId", l.pcId)
            .putString("pcName", l.pcName)
            .putString("hosts", JSONArray(l.hosts).toString())
            .putInt("port", l.port)
            .putString("fp", l.fingerprint)
            .putString("token", cipher.encrypt(l.token))
            .putString("deviceId", l.deviceId)
            .putString("version", l.version)
            .putString("lastHost", l.lastHost)
            .apply()
        _link.value = l
    }

    @Synchronized
    fun rememberHost(host: String) {
        val cur = _link.value ?: return
        if (cur.lastHost == host) return
        prefs.edit().putString("lastHost", host).apply()
        _link.value = cur.copy(lastHost = host)
    }

    @Synchronized
    fun rememberVersion(version: String, pcName: String) {
        val cur = _link.value ?: return
        if (cur.version == version && cur.pcName == pcName) return
        prefs.edit().putString("version", version).putString("pcName", pcName).apply()
        _link.value = cur.copy(version = version, pcName = pcName)
    }

    @Synchronized
    fun clear() {
        prefs.edit().clear().apply()
        _link.value = null
    }
}
