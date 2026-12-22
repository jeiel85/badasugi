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
    /**
     * 이 휴대폰에서 붙인 PC 이름. 이름을 맞추는 PC 면 PC 에 닿지 않을 때 바꾼 이름(다음에 PC 로 보낸다),
     * 예전 PC 면 이 휴대폰에서만 쓰는 별명. null = PC 이름 그대로
     */
    val alias: String? = null,
    /** PC 의 컴퓨터 이름 (이름을 맞추는 PC 만) — PC 이름을 지우면 돌아갈 이름 */
    val hostName: String = "",
    /** 이 PC 가 이 휴대폰을 부르던 이름 ([NameSync]). null = 아직 이름을 맞춘 적 없음(예전 PC 포함) */
    val selfName: String? = null,
    /** [alias] 를 PC 에 보내지 못하고 적어 둘 때의 PC 이름 — 그사이 PC 이름이 바뀌었는지 본다. 예전에 적어 둔 것은 null */
    val aliasBase: String? = null,
    /** 지금 적어 둔 PC 이름 · 주소를 PC 가 알려 준 때 (PC 시계, 모르면 0) — [heard] */
    val toldAt: Long = 0L,
) {
    /**
     * 알림에 실려 온 PC 이름 · 주소로 맞춘다. 알림은 순서가 바뀌어 닿을 수 있어, 이미 아는 것보다 먼저([ts]) 보낸 것이면 그대로.
     * 이름은 함께 쓰는 PC 만
     */
    fun heard(ts: Long, name: String, reported: List<String>): PcLink =
        if (ts < toldAt) this
        else copy(
            pcName = if (sharesNames && name.isNotEmpty()) name else pcName,
            hosts = HostOrder.refreshed(hosts, reported, lastHost),
            toldAt = ts,
        )

    /** 이름을 함께 쓰는 PC (한 번이라도 이름을 맞췄음) */
    val sharesNames: Boolean get() = selfName != null

    val label: String get() = alias ?: pcName.ifEmpty { "내 PC" }
}

/** 이름은 이 글자까지 — PC 와 같게 (src-tauri/src/link.rs `clean_alias`) */
const val MAX_ALIAS = 60

/** [MAX_ALIAS] 글자까지 자른다 — PC 처럼 글자(코드 포인트)로 센다. 그림 문자가 반으로 잘리지 않게 */
fun clipAlias(s: String): String =
    if (s.codePointCount(0, s.length) <= MAX_ALIAS) s else s.substring(0, s.offsetByCodePoints(0, MAX_ALIAS))

/** 입력한 이름의 앞뒤 · 겹친 빈칸을 정리하고 길이를 맞춘다 */
fun tidyName(raw: String): String = clipAlias(raw.trim().replace(Regex("\\s+"), " ")).trim()

/** 입력한 별명 다듬기 — 비우거나 PC 이름과 같으면 별명 없음 */
fun cleanAlias(raw: String, pcName: String): String? =
    tidyName(raw).takeIf { it.isNotEmpty() && it != pcName }

/**
 * 연결한 PC 들 (여러 대 — 집 PC · 회사 PC)과, 녹음 종류마다 보낼 PC([routes]).
 * 종류를 정해 두지 않은 녹음은 [defaultId](기본 PC)로 보낸다.
 *
 * 저장: prefs "pc" 의 `links` (JSON 배열, 토큰은 Keystore 로 감싼 값) · `default` ·
 * `routes` (JSON {종류 id: PC 번호}) · `kinds` (JSON {PC 번호: [{id,name,desc}]} — PC 에 닿지 않아도 종류를 보이려고).
 * `kindDefaults` 는 PC 마다의 기본 종류.
 * v0.5 의 한 대짜리 저장(키마다 따로)은 처음 읽을 때 옮긴다.
 */
class PcStore(context: Context) {
    private val prefs = context.getSharedPreferences("pc", Context.MODE_PRIVATE)
    private val cipher = KeystoreCipher("badasugi.pc")
    private val _links = MutableStateFlow(read())
    val links: StateFlow<List<PcLink>> = _links.asStateFlow()
    private val _defaultId = MutableStateFlow(prefs.getString(KEY_DEFAULT, null))

    /** 종류를 정해 두지 않은 녹음을 보낼 PC 번호 (없어졌으면 첫 PC) */
    val defaultId: StateFlow<String?> = _defaultId.asStateFlow()

    private val _routes = MutableStateFlow(readRoutes())
    /** 녹음 종류 id → 보낼 PC 번호 */
    val routes: StateFlow<Map<String, String>> = _routes.asStateFlow()

    private val _kindsByPc = MutableStateFlow(readKinds())
    /** PC 번호 → 그 PC 의 녹음 종류 (받아 온 적 없는 PC 는 없음) */
    val kindsByPc: StateFlow<Map<String, List<PcTemplate>>> = _kindsByPc.asStateFlow()
    private val _kinds = MutableStateFlow(mergedKinds())
    /** 연결한 PC 들의 녹음 종류를 합친 것 (마지막으로 PC 에서 받아 온 것) */
    val kinds: StateFlow<List<PcTemplate>> = _kinds.asStateFlow()

    private val _myName = MutableStateFlow(if (prefs.contains(KEY_MY_NAME)) prefs.getString(KEY_MY_NAME, "") else null)

    /** 이 휴대폰 이름 (PC 들이 부르는 이름, [NameSync]). null = 정한 적 없음, "" = 기종 이름 */
    val myName: StateFlow<String?> = _myName.asStateFlow()

    @Synchronized
    fun setMyName(name: String?) {
        if (_myName.value == name) return
        prefs.edit().apply { if (name == null) remove(KEY_MY_NAME) else putString(KEY_MY_NAME, name) }.apply()
        _myName.value = name
    }

    fun get(pcId: String?): PcLink? = pcId?.let { id -> _links.value.firstOrNull { it.pcId == id } }

    /** 기본 PC — 정해 둔 PC, 없으면 첫 PC */
    fun preferred(): PcLink? = get(_defaultId.value) ?: _links.value.firstOrNull()

    /** 그 녹음 종류를 보낼 PC — 종류에 정해 둔 PC, 없으면 [preferred] */
    fun pcFor(kind: String?): PcLink? =
        get(KindRoutes.pcFor(kind, _routes.value, _links.value.map { it.pcId }, preferred()?.pcId))

    /** 종류를 보낼 PC 를 정한다. `pcId` 가 null 이면 기본 PC 로 보낸다 */
    @Synchronized
    fun setRoute(kind: String, pcId: String?) {
        val next = if (pcId == null) _routes.value - kind else _routes.value + (kind to pcId)
        if (next == _routes.value) return
        prefs.edit().putString(KEY_ROUTES, JSONObject(next as Map<*, *>).toString()).apply()
        _routes.value = next
    }

    /** PC 에서 받아 온 녹음 종류를 적어 둔다 (null = 종류를 고를 수 없는 예전 PC) */
    @Synchronized
    fun rememberKinds(pcId: String, t: PcTemplates?) {
        if (get(pcId) == null) return
        val list = t?.list
        if (kindDefault(pcId) != t?.default) {
            val o = kindDefaults()
            prefs.edit().putString(KEY_KIND_DEFAULTS, o.put(pcId, t?.default).toString()).apply()
        }
        val cur = _kindsByPc.value
        val next = if (list.isNullOrEmpty()) cur - pcId else cur + (pcId to list)
        if (next == cur) return
        writeKinds(next)
    }

    /** 그 PC 에서 마지막으로 받아 둔 종류 목록 — 받아 온 적 없으면 null */
    fun savedKinds(pcId: String): PcTemplates? =
        _kindsByPc.value[pcId]?.let { l -> PcTemplates(l, kindDefault(pcId)?.takeIf { d -> l.any { it.id == d } }) }

    private fun kindDefaults(): JSONObject =
        runCatching { JSONObject(prefs.getString(KEY_KIND_DEFAULTS, null) ?: "{}") }.getOrDefault(JSONObject())

    private fun kindDefault(pcId: String): String? = kindDefaults().optString(pcId).takeIf { it.isNotEmpty() }

    private fun mergedKinds(): List<PcTemplate> {
        val byPc = _kindsByPc.value
        return KindRoutes.merge(_links.value.mapNotNull { byPc[it.pcId] })
    }

    private fun writeKinds(next: Map<String, List<PcTemplate>>) {
        val o = JSONObject()
        next.forEach { (pc, list) ->
            o.put(pc, JSONArray().apply {
                list.forEach { t -> put(JSONObject().put("id", t.id).put("name", t.name).put("desc", t.desc)) }
            })
        }
        prefs.edit().putString(KEY_KINDS, o.toString()).apply()
        _kindsByPc.value = next
        _kinds.value = mergedKinds()
    }

    private fun readRoutes(): Map<String, String> = runCatching {
        val o = JSONObject(prefs.getString(KEY_ROUTES, null) ?: return emptyMap())
        o.keys().asSequence().associateWith { o.getString(it) }.filter { it.key.isNotEmpty() && it.value.isNotEmpty() }
    }.getOrDefault(emptyMap())

    private fun readKinds(): Map<String, List<PcTemplate>> = runCatching {
        val o = JSONObject(prefs.getString(KEY_KINDS, null) ?: return emptyMap())
        o.keys().asSequence().associateWith { pc ->
            val a = o.getJSONArray(pc)
            (0 until a.length()).mapNotNull { i ->
                val t = a.optJSONObject(i) ?: return@mapNotNull null
                val id = t.optString("id").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                PcTemplate(id, t.optString("name").ifEmpty { id }, t.optString("desc"))
            }
        }
    }.getOrDefault(emptyMap())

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
            alias = o.optString("alias").takeIf { it.isNotEmpty() },
            hostName = o.optString("hostName"),
            selfName = if (o.has("selfName")) o.optString("selfName") else null,
            aliasBase = if (o.has("aliasBase")) o.optString("aliasBase") else null,
            toldAt = o.optLong("toldAt", 0L),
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
                put("alias", l.alias ?: "")
                put("hostName", l.hostName)
                l.selfName?.let { put("selfName", it) }
                l.aliasBase?.let { put("aliasBase", it) }
                if (l.toldAt > 0) put("toldAt", l.toldAt)
            })
        }
    }.toString()

    private fun write(list: List<PcLink>) {
        prefs.edit().putString(KEY_LINKS, toJson(list)).apply()
        _links.value = list
        _kinds.value = mergedKinds()
    }

    /** 연결을 더한다 — 같은 PC(번호 · 지문)를 다시 연결하면 그 자리를 바꾼다 (붙여 둔 별명은 남긴다) */
    @Synchronized
    fun save(l: PcLink) {
        val cur = _links.value
        val i = cur.indexOfFirst { it.pcId == l.pcId || it.fingerprint == l.fingerprint }
        write(if (i >= 0) cur.toMutableList().also { it[i] = if (l.alias != null) l else l.copy(alias = cur[i].alias, aliasBase = cur[i].aliasBase) } else cur + l)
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

    /** PC 가 알려 준 두 이름을 적는다 — `dropAlias` 면 이 휴대폰에 붙여 둔 PC 이름을 지운다 (PC 가 받았음) */
    @Synchronized
    fun rememberNames(pcId: String, n: PcNames, dropAlias: Boolean) {
        val cur = get(pcId) ?: return
        val next = cur.copy(pcName = n.pcName, hostName = n.pcHostName, selfName = n.deviceName,
            alias = if (dropAlias) null else cur.alias, aliasBase = if (dropAlias) null else cur.aliasBase,
            // 직접 물어 받은 답은 늘 믿는다 — PC 시계가 뒤로 갔으면 여기서 따라간다
            toldAt = if (n.ts > 0) n.ts else cur.toldAt)
        if (next != cur) replace(next)
    }

    /** PC 가 알려 준 지금 주소로 바꾼다 ([HostOrder.refreshed]) — 지문은 그대로라 다른 기기에는 붙지 않는다 */
    @Synchronized
    fun rememberHosts(pcId: String, reported: List<String>) {
        val cur = get(pcId) ?: return
        val next = HostOrder.refreshed(cur.hosts, reported, cur.lastHost)
        if (next != cur.hosts) replace(cur.copy(hosts = next))
    }

    /** 방금 온 알림에 실린 PC 이름 · 주소 ([PcLink.heard]) */
    @Synchronized
    fun hear(pcId: String, ts: Long, name: String, hosts: List<String>) {
        val cur = get(pcId) ?: return
        val next = cur.heard(ts, name, hosts)
        if (next != cur) replace(next)
    }

    /** 별명을 붙인다 — 비우면 PC 이름으로 돌아간다 */
    @Synchronized
    fun rename(pcId: String, raw: String) {
        val cur = get(pcId) ?: return
        val alias = cleanAlias(raw, cur.pcName)
        if (cur.alias == alias) return
        // 두 번 바꿔 적어도 처음 적을 때의 PC 이름과 견준다
        val base = if (alias == null || !cur.sharesNames) null else if (cur.alias == null) cur.pcName else cur.aliasBase
        replace(cur.copy(alias = alias, aliasBase = base))
    }

    private fun replace(l: PcLink) = write(_links.value.map { if (it.pcId == l.pcId) l else it })

    @Synchronized
    fun remove(pcId: String) {
        write(_links.value.filterNot { it.pcId == pcId })
        writeKinds(_kindsByPc.value - pcId)
        val routes = KindRoutes.withoutPc(_routes.value, pcId)
        if (routes != _routes.value) {
            prefs.edit().putString(KEY_ROUTES, JSONObject(routes as Map<*, *>).toString()).apply()
            _routes.value = routes
        }
        if (_defaultId.value == pcId) {
            val next = _links.value.firstOrNull()?.pcId
            prefs.edit().putString(KEY_DEFAULT, next).apply()
            _defaultId.value = next
        }
    }

    private companion object {
        const val KEY_LINKS = "links"
        const val KEY_DEFAULT = "default"
        const val KEY_ROUTES = "routes"
        const val KEY_KINDS = "kinds"
        const val KEY_KIND_DEFAULTS = "kindDefaults"
        const val KEY_MY_NAME = "myName"
    }
}
