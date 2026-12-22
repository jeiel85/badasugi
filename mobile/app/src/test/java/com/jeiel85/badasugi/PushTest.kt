package com.jeiel85.badasugi

import com.jeiel85.badasugi.push.PcNotice
import com.jeiel85.badasugi.push.PushReceiver
import com.jeiel85.badasugi.push.PushRetry
import com.jeiel85.badasugi.push.UnifiedPush
import com.jeiel85.badasugi.push.WebPush
import org.json.JSONException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.interfaces.ECPrivateKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPrivateKeySpec

class PushTest {
    private fun d(s: String) = WebPush.unb64url(s)

    private fun uaPrivate(): ECPrivateKey {
        val params = AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec("secp256r1")) }
            .getParameterSpec(ECParameterSpec::class.java)
        val s = BigInteger(1, d("q1dXpw3UpT5VOmu_cf_v6ih07Aems3njxI-JWgLcM94"))
        return KeyFactory.getInstance("EC").generatePrivate(ECPrivateKeySpec(s, params)) as ECPrivateKey
    }

    private val uaPublic = "BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4"
    private val auth = "BTBZMqHH6r4Tts7J_aSIgg"

    /** RFC 8291 부록 A — PC(push.rs)의 암호화도 같은 예를 바이트 그대로 맞춘다 */
    private val rfcBody =
        d("DGv6ra1nlYgDCS1FRnbzlwAAEABBBP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A8") +
            d("8pfeW0KbunFT06SuDKoJH9Ql87S1QUrdirN6GcG7sFz1y1sqLgVi1VhjVkHsUoEsbI_0LpXMuGvnzQ")

    @Test
    fun decryptsTheRfc8291Example() {
        val plain = WebPush.decrypt(rfcBody, uaPrivate(), d(uaPublic), d(auth))
        assertEquals("When I grow up, I want to be a watermelon", plain.toString(Charsets.UTF_8))
    }

    @Test(expected = GeneralSecurityException::class)
    fun aWrongAuthSecretIsRejected() {
        WebPush.decrypt(rfcBody, uaPrivate(), d(uaPublic), ByteArray(16))
    }

    @Test(expected = GeneralSecurityException::class)
    fun aTamperedMessageIsRejected() {
        val b = rfcBody.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        WebPush.decrypt(b, uaPrivate(), d(uaPublic), d(auth))
    }

    @Test(expected = GeneralSecurityException::class)
    fun aSenderKeyOffTheCurveIsRejected() {
        val b = rfcBody.copyOf().also { it[30] = (it[30].toInt() xor 1).toByte() }
        WebPush.decrypt(b, uaPrivate(), d(uaPublic), d(auth))
    }

    @Test
    fun publicKeyRoundTrips() {
        val pair = WebPush.generateKeyPair()
        val raw = WebPush.uncompressed(pair.public as java.security.interfaces.ECPublicKey)
        assertEquals(65, raw.size)
        assertArrayEquals(raw, WebPush.uncompressed(WebPush.publicKey(raw)))
    }

    @Test
    fun readsANoticeFromThePc() {
        val n = PcNotice.parse(
            """{"v":1,"id":"ab12","pcId":"pc1","pcName":"서재 PC","kind":"rec_started","title":"PC 에서 녹음 중이에요","body":"","ts":1765170000000}""",
        )
        assertEquals("pc1", n.pcId)
        assertEquals(PcNotice.REC_STARTED, n.kind)
        assertEquals(1765170000000L, n.ts)
    }

    @Test(expected = JSONException::class)
    fun aNoticeOfAnotherVersionIsRejected() {
        PcNotice.parse("""{"v":2,"pcId":"pc1","title":"x"}""")
    }

    @Test(expected = JSONException::class)
    fun aNoticeWithoutAPcIsRejected() {
        PcNotice.parse("""{"v":1,"title":"x"}""")
    }

    @Test
    fun onlyEndpointAndMessageBroadcastsProveAStaleToken() {
        assertEquals("old", UnifiedPush.staleToken(UnifiedPush.ACTION_MESSAGE, "old", "new"))
        assertEquals("old", UnifiedPush.staleToken(UnifiedPush.ACTION_NEW_ENDPOINT, "old", null))
        assertNull(UnifiedPush.staleToken(UnifiedPush.ACTION_UNREGISTERED, "old", "new"))
        assertNull(UnifiedPush.staleToken(UnifiedPush.ACTION_MESSAGE, "new", "new"))
        assertNull(UnifiedPush.staleToken(UnifiedPush.ACTION_MESSAGE, " ", "new"))
    }

    @Test
    fun staleUnregistersAreThrottled() {
        val t0 = 1_000_000L
        assertTrue(PushReceiver.shouldUnregisterStale("tok-a", t0))
        assertFalse(PushReceiver.shouldUnregisterStale("tok-a", t0 + 1_000))
        assertTrue(PushReceiver.shouldUnregisterStale("tok-a", t0 + PushReceiver.STALE_COOLDOWN_MS))
    }

    /** Codex 리뷰(PR #73): 늦게 닿은 '녹음 시작'이 끝난 녹음을 '녹음 중'으로 되살리지 않게 */
    @Test
    fun anOlderRecordingNoticeIsIgnored() {
        assertFalse("처음 받은 알림", PcNotice.isStale(0L, 1_000L))
        assertTrue("끝(2000) 뒤에 늦게 닿은 시작(1000)", PcNotice.isStale(2_000L, 1_000L))
        assertFalse("다음 녹음의 시작", PcNotice.isStale(2_000L, 3_000L))
        assertFalse("같은 때", PcNotice.isStale(2_000L, 2_000L))
        assertFalse("때를 모르는 알림은 보인다", PcNotice.isStale(2_000L, 0L))
    }

    /** 묵은 알림(하루까지)의 이름 · 주소로 새것을 덮지 않는다 */
    @Test
    fun onlyAFreshNoticeUpdatesThePc() {
        val n = PcNotice.parse("""{"v":1,"pcId":"a","pcName":"공부방","title":"t","ts":1000000000000,"hosts":["100.101.2.3"]}""")
        assertEquals(listOf("100.101.2.3"), n.hosts)
        assertTrue(n.isFresh(1000000000000L + 60_000))
        assertFalse(n.isFresh(1000000000000L + 3_600_000))
        assertFalse("때를 모름", n.copy(ts = 0).isFresh(1000L))
    }

    /** PC 시계가 뒤로 가도(NTP 보정 · 손으로 바꿈) 그 뒤의 녹음 알림을 버리지 않는다 */
    @Test
    fun recordingNoticesAreOrderedByNumberNotByClock() {
        val n = PcNotice.parse("""{"v":1,"pcId":"a","title":"t","ts":1000,"seq":8}""")
        assertFalse("시계는 뒤로 갔지만 순번은 새것", n.isOlderThan(lastSeq = 7, lastTs = 5_000))
        assertTrue("시계는 앞서지만 순번은 옛것", n.copy(ts = 9_000).isOlderThan(lastSeq = 9, lastTs = 5_000))
        assertTrue("예전 PC 는 때로", n.copy(seq = 0).isOlderThan(lastSeq = 7, lastTs = 5_000))
        assertFalse("순번을 처음 받음", n.copy(ts = 6_000).isOlderThan(lastSeq = 0, lastTs = 5_000))
    }

    @Test
    fun aPcThatIsOffIsNotAskedEveryTimeTheAppOpens() {
        val min = 60_000L
        val first = PushRetry.failed(null, "k", 0L)
        assertTrue(first.waits("k", "0.9.8", min - 1, reached = false))
        assertFalse("때가 됨", first.waits("k", "0.9.8", min, reached = false))
        assertFalse("방금 PC 에 닿음", first.waits("k", "0.9.8", 1L, reached = true))
        assertFalse("구독이 바뀜", first.waits("k2", "0.9.8", 1L, reached = false))
        assertFalse("휴대폰 시계가 뒤로 감", first.waits("k", "0.9.8", -2 * PushRetry.DAY_MS, reached = false))
        val second = PushRetry.failed(first, "k", 0L)
        val fourth = PushRetry.failed(PushRetry.failed(second, "k", 0L), "k", 0L)
        assertEquals(listOf(min, 5 * min, 30 * min), listOf(first.nextAt, second.nextAt, fourth.nextAt))
        assertEquals("구독이 바뀌면 처음부터", min, PushRetry.failed(fourth, "k2", 0L).nextAt)
    }

    @Test
    fun anOldPcIsAskedAgainOnlyAfterItsVersionChanges() {
        val r = PushRetry.oldPc("k", "0.7.3", 0L)
        assertTrue("닿아도 같은 판이면 모른다", r.waits("k", "0.7.3", 1L, reached = true))
        assertFalse("PC 를 업데이트함", r.waits("k", "0.9.8", 1L, reached = false))
        assertFalse("하루가 지남", r.waits("k", "0.7.3", PushRetry.DAY_MS, reached = false))
        assertEquals(r, PushRetry.fromJson(r.toJson()))
        assertNull(PushRetry.fromJson("망가짐"))
    }
}
