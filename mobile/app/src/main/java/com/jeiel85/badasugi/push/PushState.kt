package com.jeiel85.badasugi.push

import android.content.Context
import com.jeiel85.badasugi.data.KeystoreCipher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.KeyFactory
import java.security.SecureRandom
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.PKCS8EncodedKeySpec

/** 이 휴대폰의 푸시 신원: P-256 키 쌍과 16바이트 인증 비밀 (RFC 8291 §2) */
class PushKeys(val privateKey: ECPrivateKey, val publicKey: ByteArray, val authSecret: ByteArray) {
    val p256dh: String get() = WebPush.b64url(publicKey)
    val auth: String get() = WebPush.b64url(authSecret)
}

/** PC 에 등록할 구독 (PC 의 push.rs `PushSub`) */
data class PushSubscription(val endpoint: String, val p256dh: String, val auth: String)

/**
 * UnifiedPush 등록 상태와 키 (prefs "push").
 *
 * 키 쌍은 소프트웨어로 만들고, 개인키(PKCS#8)와 인증 비밀은 Android Keystore 를 떠나지 않는 키([KeystoreCipher])로
 * 감싸 둔다 (Keystore 안의 ECDH 는 API 31 부터라 API 26 을 함께 쓰려고). 키 한 쌍 · 엔드포인트 하나를 연결한 PC 모두가
 * 함께 쓰고, 알림에 어느 PC 인지 적혀 온다.
 */
class PushState(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)
    private val cipher = KeystoreCipher(KEY_ALIAS)

    /** 지금 등록 요청의 연결 토큰 (AND_3 `token`) */
    val token: String? get() = prefs.getString(KEY_TOKEN, null)

    /** 등록한 배포자 앱 패키지 */
    val distributor: String? get() = prefs.getString(KEY_DISTRIBUTOR, null)

    /** 배포자가 준 엔드포인트 — NEW_ENDPOINT 가 오기 전에는 null */
    val endpoint: String? get() = prefs.getString(KEY_ENDPOINT, null)

    /** PC 알림을 켰는지 (설정의 'PC 알림 받기') */
    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, false)
        set(value) = edit { putBoolean(KEY_ENABLED, value) }

    /** 보여 줄 만한 마지막 문제 (등록 실패 · 배포자 없음 등) */
    var lastError: String?
        get() = prefs.getString(KEY_ERROR, null)
        set(value) = edit { putString(KEY_ERROR, value) }

    /** 지금 엔드포인트를 받아 둔 PC 들 */
    val registeredPcs: Set<String> get() = prefs.getStringSet(KEY_REGISTERED, emptySet()) ?: emptySet()

    fun startRegistration(token: String, distributor: String) = synchronized(LOCK) {
        edit {
            putString(KEY_TOKEN, token)
            putString(KEY_DISTRIBUTOR, distributor)
            remove(KEY_ENDPOINT)
            remove(KEY_ERROR)
            putStringSet(KEY_REGISTERED, emptySet())
            // 알림을 새로 켰으면 전에 미룬 것을 기다리지 않는다
            prefs.all.keys.filter { it.startsWith(KEY_RETRY) }.forEach { remove(it) }
        }
    }

    /** 엔드포인트가 바뀌었으면 true (PC 모두에 다시 알려야 한다) */
    fun setEndpoint(endpoint: String): Boolean = synchronized(LOCK) {
        if (endpoint == this.endpoint) return false
        edit { putString(KEY_ENDPOINT, endpoint); remove(KEY_ERROR); putStringSet(KEY_REGISTERED, emptySet()) }
        return true
    }

    fun clear() = synchronized(LOCK) {
        edit { remove(KEY_TOKEN); remove(KEY_DISTRIBUTOR); remove(KEY_ENDPOINT); putStringSet(KEY_REGISTERED, emptySet()) }
    }

    fun markRegistered(pcId: String, registered: Boolean) = synchronized(LOCK) {
        val set = registeredPcs.toMutableSet()
        if (registered) set += pcId else set -= pcId
        edit { putStringSet(KEY_REGISTERED, set) }
    }

    /** 이 PC 에 구독을 맡기지 못해 미뤄 둔 것 */
    fun retry(pcId: String): PushRetry? = PushRetry.fromJson(prefs.getString(KEY_RETRY + pcId, null))

    // 화면에 보이는 것이 아니라서 changes 는 올리지 않는다
    fun setRetry(pcId: String, r: PushRetry?) =
        prefs.edit().apply { if (r == null) remove(KEY_RETRY + pcId) else putString(KEY_RETRY + pcId, r.toJson()) }.apply()

    /** PC 에 줄 구독 — 엔드포인트가 없으면 null */
    fun subscription(): PushSubscription? {
        val endpoint = endpoint ?: return null
        val keys = keys()
        return PushSubscription(endpoint, keys.p256dh, keys.auth)
    }

    /**
     * 휴대폰의 키 — 처음 쓸 때 만든다. Keystore 키를 잃었으면(다른 휴대폰에 복원 등) 옛 키를 읽을 수 없으니
     * 새로 만들고, 다음 등록 때 PC 모두에 새 키를 알린다.
     */
    fun keys(): PushKeys = synchronized(LOCK) {
        val pkcs8 = prefs.getString(KEY_PRIVATE, null)?.let(cipher::decrypt)?.let(::unb64OrNull)
        val auth = prefs.getString(KEY_AUTH, null)?.let(cipher::decrypt)?.let(::unb64OrNull)
        val pub = prefs.getString(KEY_PUBLIC, null)?.let(::unb64OrNull)
        if (pkcs8 != null && auth != null && pub != null) {
            runCatching {
                val key = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(pkcs8)) as ECPrivateKey
                return PushKeys(key, pub, auth)
            }
        }
        val pair = WebPush.generateKeyPair()
        val secret = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val publicBytes = WebPush.uncompressed(pair.public as ECPublicKey)
        edit {
            putString(KEY_PRIVATE, cipher.encrypt(WebPush.b64url(pair.private.encoded)))
            putString(KEY_AUTH, cipher.encrypt(WebPush.b64url(secret)))
            putString(KEY_PUBLIC, WebPush.b64url(publicBytes))
            putStringSet(KEY_REGISTERED, emptySet())
        }
        return PushKeys(pair.private as ECPrivateKey, publicBytes, secret)
    }

    private fun unb64OrNull(s: String): ByteArray? = runCatching { WebPush.unb64url(s) }.getOrNull()

    private inline fun edit(block: android.content.SharedPreferences.Editor.() -> Unit) {
        prefs.edit().apply(block).apply()
        _changes.value++
    }

    companion object {
        /**
         * 프로세스 전체에 하나: 부르는 곳마다 PushState 를 만들고, 여러 PC 에 동시에 등록할 때 저마다 키를 만들면
         * PC 들이 서로 다른 신원을 갖게 된다.
         */
        private val LOCK = Any()
        private const val NAME = "push"
        private const val KEY_ALIAS = "badasugi.push"
        private const val KEY_TOKEN = "token"
        private const val KEY_DISTRIBUTOR = "distributor"
        private const val KEY_ENDPOINT = "endpoint"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_ERROR = "lastError"
        private const val KEY_REGISTERED = "registeredPcs"
        private const val KEY_RETRY = "retry."
        private const val KEY_PRIVATE = "privateKey"
        private const val KEY_PUBLIC = "publicKey"
        private const val KEY_AUTH = "authSecret"

        private val _changes = MutableStateFlow(0)
        /** 상태가 바뀔 때마다 늘어난다 — 화면이 다시 읽는다 */
        val changes: StateFlow<Int> = _changes.asStateFlow()
    }
}
