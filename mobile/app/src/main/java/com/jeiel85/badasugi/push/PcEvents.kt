package com.jeiel85.badasugi.push

import android.content.Context
import android.util.Log
import com.jeiel85.badasugi.container
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * 휴대폰에서 일어난 일을 연결한 PC 에 알린다 (`POST /api/v1/events`) — PC 는 Windows 알림으로 보인다.
 * 휴대폰과 PC 는 Tailscale 로 바로 닿으니 ntfy 를 거치지 않는다. 닿지 않는 PC 는 건너뛴다 (나중에 다시 보내지 않는다 —
 * 늦게 닿은 '녹음을 시작했어요'는 틀린 알림이다).
 */
object PcEvents {
    const val REC_STARTED = "rec_started"
    const val REC_STOPPED = "rec_stopped"
    private const val TAG = "badasugi-events"

    fun tell(context: Context, kind: String, durationMs: Long? = null) {
        val c = context.container
        if (!c.settings.current.tellPc) return
        val links = c.pc.links.value
        if (links.isEmpty()) return
        PushRegistrar.scope.launch {
            for (l in links) {
                launch {
                    try {
                        c.clientFor(l).event(kind, durationMs)
                    } catch (e: IOException) {
                        Log.i(TAG, "${l.label} 에 알리지 못함: ${e.message}")
                    }
                }
            }
        }
    }
}
