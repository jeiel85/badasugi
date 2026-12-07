package com.jeiel85.badasugi.link

import android.content.Context
import com.jeiel85.badasugi.data.KeystoreCipher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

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
) {
    val label: String get() = pcName.ifEmpty { "내 PC" }
}

/**
 * 연결한 PC 들 (여러 대 — 집 PC · 회사 PC). 녹음을 보낼 때 어느 PC 로 보낼지 고르고,
 * 마지막으로 보낸 PC 를 [defaultId] 로 기억해 다음에 먼저 고른다.
 *
 * 저장: prefs "pc" 의 `links` (JSON 배열, 토큰은 Keystore 로 감싼 값) · `default`.
 * v0.5 의 한 대짜리 저장(키마다 따로)은 처음 읽을 때 옮긴다.
 */
class PcStore(context: Context) {
    private val prefs = context.getSharedPreferences("pc", Context.MODE_PRIVATE)
    private val cipher = KeystoreCipher("badasugi.pc")
    private val _links = MutableStateFlow(read())
    val links: StateFlow<List<PcLink>> = _links.asStateFlow()
    private val _defaultId = MutableStateFlow(prefs.getString(KEY_DEFAULT, null))

    /** 보낼 때 먼저 고를 PC 번호 (없어졌으면 첫 PC) */
    val defaultId: StateFlow<String?> = _defaultId.asStateFlow()

    fun get(pcId: String?): PcLink? = pcId?.let { id -> _links.value.firstOrNull { it.pcId == id } }

    /** 먼저 고를 PC — 마지막으로 보낸 PC, 없으면 첫 PC */
    fun preferred(): PcLink? = get(_defaultId.value) ?: _links.value.firstOrNull()

    private fun read(): List<PcLink> {
        prefs.getString(KEY_LINKS, null)?.let { raw ->
            return runCatching {
                val a = JSONArray(raw)
                (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let(::fromJson) }
            }.getOrDefault(emptyList())
        }
        // v0.5: PC 한 대를 키마다 따로 저장했다 — 새 모양으로 옮긴다
        val legacy = readLegacy() ?: return emptyList()
        val list = listOf(legacy)
        prefs.edit().clear().putString(KEY_LINKS, toJson(list)).putString(KEY_DEFAULT, legacy.pcId).apply()
        return list
    }

    private fun readLegacy(): PcLink? {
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
        ).takeIf(::usable)
    }

    private fun usable(l: PcLink) = l.hosts.isNotEmpty() && l.port > 0 && PinnedTls.isFingerprint(l.fingerprint)

    private fun fromJson(o: JSONObject): PcLink? {
        val token = o.optString("token").takeIf { it.isNotEmpty() }?.let(cipher::decrypt) ?: return null
        val hosts = o.optJSONArray("hosts")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
        return PcLink(
            pcId = o.optString("pcId"),
            pcName = o.optString("pcName"),
            hosts = hosts,
            port = o.optInt("port"),
            fingerprint = o.optString("fp"),
            token = token,
            deviceId = o.optString("deviceId"),
            version = o.optString("version"),
            lastHost = o.optString("lastHost").takeIf { it.isNotEmpty() },
        ).takeIf(::usable)
    }

    private fun toJson(list: List<PcLink>): String = JSONArray().apply {
        list.forEach { l ->
            put(JSONObject().apply {
                put("pcId", l.pcId)
                put("pcName", l.pcName)
                put("hosts", JSONArray(l.hosts))
                put("port", l.port)
                put("fp", l.fingerprint)
                put("token", cipher.encrypt(l.token))
                put("deviceId", l.deviceId)
                put("version", l.version)
                put("lastHost", l.lastHost ?: "")
            })
        }
    }.toString()

    private fun write(list: List<PcLink>) {
        prefs.edit().putString(KEY_LINKS, toJson(list)).apply()
        _links.value = list
    }

    /** 연결을 더한다 — 같은 PC(번호 · 지문)를 다시 연결하면 그 자리를 바꾼다 */
    @Synchronized
    fun save(l: PcLink) {
        val cur = _links.value
        val i = cur.indexOfFirst { it.pcId == l.pcId || it.fingerprint == l.fingerprint }
        write(if (i >= 0) cur.toMutableList().also { it[i] = l } else cur + l)
        if (get(_defaultId.value) == null) setDefault(l.pcId)
    }

    @Synchronized
    fun setDefault(pcId: String) {
        if (_defaultId.value == pcId) return
        prefs.edit().putString(KEY_DEFAULT, pcId).apply()
        _defaultId.value = pcId
    }

    @Synchronized
    fun rememberHost(pcId: String, host: String) {
        val cur = get(pcId) ?: return
        if (cur.lastHost == host) return
        replace(cur.copy(lastHost = host))
    }

    @Synchronized
    fun rememberVersion(pcId: String, version: String, pcName: String) {
        val cur = get(pcId) ?: return
        if (cur.version == version && cur.pcName == pcName) return
        replace(cur.copy(version = version, pcName = pcName))
    }

    private fun replace(l: PcLink) = write(_links.value.map { if (it.pcId == l.pcId) l else it })

    @Synchronized
    fun remove(pcId: String) {
        write(_links.value.filterNot { it.pcId == pcId })
        if (_defaultId.value == pcId) {
            val next = _links.value.firstOrNull()?.pcId
            prefs.edit().putString(KEY_DEFAULT, next).apply()
            _defaultId.value = next
        }
    }

    private companion object {
        const val KEY_LINKS = "links"
        const val KEY_DEFAULT = "default"
    }
}
