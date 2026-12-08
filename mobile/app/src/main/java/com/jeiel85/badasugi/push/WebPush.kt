package com.jeiel85.badasugi.push

import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * RFC 8291 Web Push 풀기 (`aes128gcm`, RFC 8188) — PC 의 src-tauri/src/push.rs 가 암호화한 것을 푼다.
 * 플랫폼 암호(ECDH P-256 · HMAC-SHA-256 · AES-128-GCM)만 쓴다. 중계 서버(ntfy)는 이 암호문만 본다.
 */
object WebPush {
    const val MAX_BODY_BYTES = 4096
    private const val HEADER_BYTES = 16 + 4 + 1 + 65

    private val KEY_INFO = "WebPush: info\u0000".toByteArray(Charsets.US_ASCII)
    private val CEK_INFO = "Content-Encoding: aes128gcm\u0000".toByteArray(Charsets.US_ASCII)
    private val NONCE_INFO = "Content-Encoding: nonce\u0000".toByteArray(Charsets.US_ASCII)

    /**
     * 이 휴대폰의 키 · 인증 비밀로 푼다. 우리 것이 아니면(키 · 비밀이 다르면 GCM 태그가 맞지 않는다)
     * [GeneralSecurityException] — 다른 앱이 흉내 낸 방송은 여기서 걸러진다.
     */
    fun decrypt(body: ByteArray, uaPrivate: ECPrivateKey, uaPublic: ByteArray, authSecret: ByteArray): ByteArray {
        if (body.size < HEADER_BYTES + 17 || body.size > MAX_BODY_BYTES) throw GeneralSecurityException("bad length ${body.size}")
        if (body[20].toInt() and 0xff != 65) throw GeneralSecurityException("unexpected key id length")
        val salt = body.copyOfRange(0, 16)
        val asPublic = body.copyOfRange(21, HEADER_BYTES)
        val sealed = body.copyOfRange(HEADER_BYTES, body.size)

        val agreement = KeyAgreement.getInstance("ECDH")
        agreement.init(uaPrivate)
        agreement.doPhase(publicKey(asPublic), true)
        val ecdhSecret = agreement.generateSecret()

        val prkKey = hmac(authSecret, ecdhSecret)
        val ikm = expand(prkKey, KEY_INFO + uaPublic + asPublic, 32)
        val prk = hmac(salt, ikm)
        val cek = expand(prk, CEK_INFO, 16)
        val nonce = expand(prk, NONCE_INFO, 12)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(cek, "AES"), GCMParameterSpec(128, nonce))
        val record = cipher.doFinal(sealed)

        // 레코드 하나: 내용, 구분 바이트 0x02, 그 뒤 0 채움 (RFC 8188 §2)
        var end = record.size - 1
        while (end >= 0 && record[end].toInt() == 0) end--
        if (end < 0 || record[end].toInt() != 2) throw GeneralSecurityException("bad padding delimiter")
        return record.copyOf(end)
    }

    fun generateKeyPair(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    /** 압축하지 않은 65바이트 점 (0x04 || X || Y) — PC 가 암호화에 쓰는 `p256dh` */
    fun uncompressed(key: ECPublicKey): ByteArray {
        fun fixed(n: BigInteger): ByteArray {
            val raw = n.toByteArray().dropWhile { it.toInt() == 0 }.toByteArray()
            require(raw.size <= 32) { "coordinate too large" }
            return ByteArray(32 - raw.size) + raw
        }
        return byteArrayOf(4) + fixed(key.w.affineX) + fixed(key.w.affineY)
    }

    /**
     * 65바이트 P-256 점을 읽고 곡선 위에 있는지 본다 — 엉뚱한 보낸 쪽 키로 이 휴대폰의 오래 쓰는 키를
     * 캐내는 공격(invalid-curve)을 막는다.
     */
    fun publicKey(uncompressed: ByteArray): ECPublicKey {
        if (uncompressed.size != 65 || uncompressed[0].toInt() != 4) throw GeneralSecurityException("not an uncompressed P-256 point")
        val x = BigInteger(1, uncompressed.copyOfRange(1, 33))
        val y = BigInteger(1, uncompressed.copyOfRange(33, 65))
        if (!onCurve(x, y)) throw GeneralSecurityException("point is not on P-256")
        return KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(x, y), p256)) as ECPublicKey
    }

    fun b64url(data: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(data)

    fun unb64url(text: String): ByteArray = Base64.getUrlDecoder().decode(text)

    private val p256: ECParameterSpec by lazy {
        AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec("secp256r1")) }
            .getParameterSpec(ECParameterSpec::class.java)
    }

    // y² = x³ − 3x + b (mod p), P-256 곡선
    private val P = BigInteger("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff", 16)
    private val B = BigInteger("5ac635d8aa3a93e7b3ebbd55769886bc651d06b0cc53b0f63bce3c3e27d2604b", 16)

    private fun onCurve(x: BigInteger, y: BigInteger): Boolean {
        if (x.signum() < 0 || x >= P || y.signum() < 0 || y >= P) return false
        val lhs = y.modPow(BigInteger.valueOf(2), P)
        val rhs = x.modPow(BigInteger.valueOf(3), P).subtract(x.multiply(BigInteger.valueOf(3))).add(B).mod(P)
        return lhs == rhs
    }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)

    /** HKDF-Expand (L ≤ 32): 블록 하나, T(1) = HMAC(PRK, info || 0x01) */
    private fun expand(prk: ByteArray, info: ByteArray, length: Int): ByteArray = hmac(prk, info + byteArrayOf(1)).copyOf(length)
}
