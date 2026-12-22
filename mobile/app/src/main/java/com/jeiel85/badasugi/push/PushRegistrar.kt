package com.jeiel85.badasugi.push

import android.content.Context
import android.util.Log
import com.jeiel85.badasugi.container
import com.jeiel85.badasugi.link.PcException
import com.jeiel85.badasugi.link.PcLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * 연결한 PC 마다 이 휴대폰의 알림 구독을 맡긴다 (`POST /api/v1/push`).
 * 엔드포인트가 바뀔 때 · PC 를 연결한 뒤 · 앱이 앞으로 올 때 · PC 탭에서 PC 에 닿을 때 부른다 — 꺼져 있던 PC 는 다음에 따라잡는다.
 */
object PushRegistrar {
    private const val TAG = "badasugi-push"

    /** 화면보다 오래 살아야 하는 일 (방송에서 시작한 등록 등) */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** PC 번호 → 이 프로세스에서 그 PC 가 받아 준 구독 */
    private val synced = ConcurrentHashMap<String, String>()
    private val locks = ConcurrentHashMap<String, Mutex>()

    private fun key(pc: PcLink, s: PushSubscription) = "${pc.deviceId}|${s.endpoint}|${s.p256dh}|${s.auth}"

    /**
     * 한 PC 에 구독을 맡긴다 — PC 마다 한 번에 하나씩. [force] 면 이미 보낸 것이어도 다시 (PC 가 404 · 410 을 받고
     * 지웠을 수 있다). 전에 실패했으면 [PushRetry] 만큼 기다렸다 하고, [reached] 면(방금 PC 에 닿음) 바로 한다. 결과는 [PushState.registeredPcs] 와 [PushState.lastError] 에 남는다.
     */
    suspend fun ensure(context: Context, pc: PcLink, force: Boolean = false, reached: Boolean = false) {
        val state = PushState(context)
        if (!state.enabled) return
        locks.getOrPut(pc.pcId) { Mutex() }.withLock {
            val s = state.subscription() ?: return
            val k = key(pc, s)
            if (!force && synced[pc.pcId] == k) return
            // 인증 비밀은 빼고 (평문으로 저장된다)
            val retryKey = "${pc.deviceId}|${s.endpoint}|${s.p256dh}"
            val retry = state.retry(pc.pcId)
            if (!force && retry?.waits(retryKey, pc.version, System.currentTimeMillis(), reached) == true) return
            try {
                val ok = context.container.clientFor(pc).registerPush(s.endpoint, s.p256dh, s.auth)
                if (ok) synced[pc.pcId] = k
                state.markRegistered(pc.pcId, ok)
                state.setRetry(pc.pcId, if (ok) null else PushRetry.oldPc(retryKey, pc.version, System.currentTimeMillis()))
                if (!ok) Log.i(TAG, "${pc.label} 는 알림을 받지 못하는 판 — PC 를 업데이트해야 함")
            } catch (e: PcException) {
                // 401(등록이 지워짐) · 400(사설망 알림 주소 등) — PC 가 알려 준 까닭을 그대로
                state.markRegistered(pc.pcId, false)
                state.lastError = "${pc.label}: ${e.message}"
                state.setRetry(pc.pcId, PushRetry.failed(retry, retryKey, System.currentTimeMillis()))
            } catch (e: IOException) {
                Log.i(TAG, "${pc.label} 에 알림 등록을 미룸: ${e.message}")
                state.setRetry(pc.pcId, PushRetry.failed(retry, retryKey, System.currentTimeMillis()))
            }
        }
    }

    suspend fun ensureAll(context: Context, force: Boolean = false) = coroutineScope {
        context.container.pc.links.value.map { async { ensure(context, it, force) } }.awaitAll()
    }

    fun ensureAllAsync(context: Context, force: Boolean = false) {
        val app = context.applicationContext
        scope.launch { ensureAll(app, force) }
    }

    fun forgetSynced() = synced.clear()

    /** 알림을 끔: 닿는 PC 마다 구독을 지운다 (닿지 않는 PC 는 남지만, 엔드포인트를 지웠으니 ntfy 가 버린다) */
    suspend fun unregisterAll(context: Context) = coroutineScope {
        forgetSynced()
        val state = PushState(context)
        context.container.pc.links.value.map { pc ->
            async {
                runCatching { context.container.clientFor(pc).unregisterPush() }
                state.markRegistered(pc.pcId, false)
            }
        }.awaitAll()
    }
}
