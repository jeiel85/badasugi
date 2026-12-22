package com.jeiel85.badasugi.push

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.util.Log
import com.jeiel85.badasugi.container
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 배포자(ntfy)의 방송 (UnifiedPush AND_3). 지금 토큰이 아닌 것은 무시하고 — 그 토큰의 NEW_ENDPOINT · MESSAGE 가
 * 오면 배포자에 남은 옛 등록을 지운다. MESSAGE 는 이 휴대폰의 키로 풀려야 하고(AES-GCM 태그), 연결하지 않은
 * PC 가 보낸 것은 버린다.
 */
class PushReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val state = PushState(context)
        val token = intent.getStringExtra(UnifiedPush.EXTRA_TOKEN)
        UnifiedPush.staleToken(intent.action, token, state.token)?.let {
            if (shouldUnregisterStale(it)) {
                Log.i(TAG, "배포자에 남은 옛 등록을 지움")
                UnifiedPush.unregisterStale(context, it)
            }
            return
        }
        if (token == null || token != state.token) return
        val distributor = state.distributor ?: return
        val id = intent.getStringExtra(UnifiedPush.EXTRA_ID)

        when (intent.action) {
            UnifiedPush.ACTION_NEW_ENDPOINT -> {
                val endpoint = intent.getStringExtra(UnifiedPush.EXTRA_ENDPOINT)
                if (id != null) UnifiedPush.ack(context, distributor, token, id)
                if (endpoint.isNullOrBlank()) return
                state.setEndpoint(endpoint)
                // 엔드포인트가 그대로여도 — 404 · 410 을 받고 구독을 지운 PC 가 다시 받게
                PushRegistrar.forgetSynced()
                registerWithAllPcs(context)
            }

            UnifiedPush.ACTION_MESSAGE -> {
                val bytes = intent.getByteArrayExtra(UnifiedPush.EXTRA_BYTES_MESSAGE)
                if (id != null) UnifiedPush.ack(context, distributor, token, id)
                if (bytes != null) handleMessage(context, state, bytes)
            }

            UnifiedPush.ACTION_REGISTRATION_FAILED -> {
                if (state.endpoint != null) return // 규격: 이 토큰으로 NEW_ENDPOINT 를 받은 뒤면 무시
                val reason = intent.getStringExtra(UnifiedPush.EXTRA_REASON) ?: "INTERNAL_ERROR"
                state.lastError = "${UnifiedPush.label(context, distributor)} 가 등록을 받지 않았어요 ($reason)"
                state.clear()
            }

            UnifiedPush.ACTION_UNREGISTERED -> {
                state.lastError = "${UnifiedPush.label(context, distributor)} 에서 등록이 지워졌어요 — 다시 켜 주세요"
                state.clear()
                PushRegistrar.forgetSynced()
            }

            UnifiedPush.ACTION_TEMP_UNAVAILABLE -> {
                state.lastError = "${UnifiedPush.label(context, distributor)} 가 잠시 알림을 받지 못해요"
            }
        }
    }

    private fun handleMessage(context: Context, state: PushState, bytes: ByteArray) {
        val plain = try {
            val keys = state.keys()
            WebPush.decrypt(bytes, keys.privateKey, keys.publicKey, keys.authSecret).toString(Charsets.UTF_8)
        } catch (e: Exception) {
            Log.w(TAG, "풀지 못한 알림을 버림: ${e.javaClass.simpleName}")
            return
        }
        val notice = try {
            PcNotice.parse(plain)
        } catch (e: Exception) {
            Log.w(TAG, "읽지 못한 알림을 버림: ${e.message}")
            return
        }
        val c = context.container
        if (c.pc.get(notice.pcId) == null) {
            Log.i(TAG, "연결하지 않은 PC 의 알림을 버림")
            return
        }
        if (!state.enabled) return
        if (notice.isFresh(System.currentTimeMillis())) {
            c.pc.rememberHosts(notice.pcId, notice.hosts)
            c.pc.rememberPcName(notice.pcId, notice.pcName)
        }
        val pc = c.pc.get(notice.pcId) ?: return
        PcAlerts.show(context, notice, pc.label)
        // 받아 적기가 끝났으면 결과를 바로 가져온다 (기다리던 동기화를 앞당김)
        if (notice.kind == PcNotice.PHONE_DONE || notice.kind == PcNotice.PHONE_FAILED) c.jobs.syncPc(restart = true)
    }

    /** 방송은 10초쯤만 살 수 있다 — 그때까지 닿지 않은 PC 는 다음에 앱을 열 때 따라잡는다 */
    private fun registerWithAllPcs(context: Context) {
        val pending = goAsync()
        val app = context.applicationContext
        PushRegistrar.scope.launch {
            try {
                withTimeoutOrNull(8_000) { PushRegistrar.ensureAll(app) }
            } finally {
                pending.finish()
            }
        }
    }

    internal companion object {
        private const val TAG = "badasugi-push"
        private val STALE_LOCK = Any()
        internal const val STALE_COOLDOWN_MS = 30_000L
        internal const val MAX_STALE_ENTRIES = 32
        private val recentStaleUnregisters = LinkedHashMap<String, Long>()

        /** 같은 옛 토큰을 거듭 지우지 않게 — 다른 앱이 흉내 낸 방송으로 배포자를 괴롭히지 못하게 */
        internal fun shouldUnregisterStale(token: String, nowMs: Long = System.currentTimeMillis()): Boolean = synchronized(STALE_LOCK) {
            val iter = recentStaleUnregisters.entries.iterator()
            while (iter.hasNext()) {
                if (nowMs - iter.next().value >= STALE_COOLDOWN_MS) iter.remove()
            }
            if (recentStaleUnregisters.containsKey(token)) return false
            if (recentStaleUnregisters.size >= MAX_STALE_ENTRIES) return false
            recentStaleUnregisters[token] = nowMs
            return true
        }
    }
}

/** AND_3 이 요구하는 것: 배포자가 알림을 다루는 몇 초 동안 이 앱을 앞으로 올리려고 묶는다. 할 일은 없다 */
class RaiseToForegroundService : Service() {
    private val binder = Binder()
    override fun onBind(intent: Intent?): IBinder = binder
}
