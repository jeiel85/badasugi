package com.jeiel85.badasugi.record

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.jeiel85.badasugi.R
import com.jeiel85.badasugi.container
import com.jeiel85.badasugi.data.Recording
import com.jeiel85.badasugi.push.PcEvents
import com.jeiel85.badasugi.ui.fmtClock
import com.jeiel85.badasugi.work.Notifications
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

sealed interface RecorderState {
    data object Idle : RecorderState

    /**
     * 녹음 중. 시각은 모두 elapsedRealtime.
     * [pausedAt] 이 있으면 잠시 멈춘 상태, [pausedTotal] 은 지금까지 멈춰 있던 시간의 합
     */
    data class Recording(
        val id: String,
        val startedAtElapsed: Long,
        val pausedAt: Long? = null,
        val pausedTotal: Long = 0,
        /** 중요 표시한 곳 — 녹음 안의 시각(ms) */
        val marks: List<Long> = emptyList(),
    ) : RecorderState {
        val paused: Boolean get() = pausedAt != null

        /** 녹음된 길이 — 멈춘 동안은 늘지 않는다 */
        fun elapsed(now: Long): Long = ((pausedAt ?: now) - startedAtElapsed - pausedTotal).coerceAtLeast(0)
    }
}

/** 녹음 상태를 화면과 나눈다. 실제 녹음은 [RecorderService] 가 한다 */
class RecorderController {
    private val _state = MutableStateFlow<RecorderState>(RecorderState.Idle)
    val state: StateFlow<RecorderState> = _state.asStateFlow()

    /** 마지막 실패 문구 — 화면이 한 번 보여 주고 지운다 */
    val error = MutableStateFlow<String?>(null)

    /** 녹음 알림을 Now Bar 에 올리는 길 — 앱으로 돌아올 때마다 다시 본다. 바뀌면 [RecorderService] 가 알림을 다시 만든다 */
    internal val nowBarRoute = MutableStateFlow<Notifications.NowBarRoute?>(null)

    /** 마이크 소리 크기 0~1 — 녹음 중 화면의 파형용 (멈춘 동안 0) */
    val level = MutableStateFlow(0f)

    internal fun set(s: RecorderState) {
        _state.value = s
    }

    internal fun update(change: (RecorderState.Recording) -> RecorderState.Recording) {
        val cur = _state.value as? RecorderState.Recording ?: return
        _state.value = change(cur)
    }

    /** 지금 녹음 중인 곳을 중요 표시 — 같은 곳(2초 안)을 두 번 누르면 한 번만 */
    fun mark(now: Long = SystemClock.elapsedRealtime()) = update { r ->
        val at = r.elapsed(now)
        if (r.marks.any { kotlin.math.abs(it - at) < 2_000 }) r else r.copy(marks = r.marks + at)
    }

    fun start(context: Context) {
        if (_state.value is RecorderState.Recording) return
        context.startForegroundService(Intent(context, RecorderService::class.java).setAction(RecorderService.ACTION_START))
    }

    fun stop(context: Context) {
        if (_state.value !is RecorderState.Recording) return
        context.startService(Intent(context, RecorderService::class.java).setAction(RecorderService.ACTION_STOP))
    }

    /** 잠시 멈추기 · 이어서 녹음 */
    fun togglePause(context: Context) {
        val r = _state.value as? RecorderState.Recording ?: return
        val action = if (r.paused) RecorderService.ACTION_RESUME else RecorderService.ACTION_PAUSE
        context.startService(Intent(context, RecorderService::class.java).setAction(action))
    }
}

/** 마이크 전경 서비스 — 화면을 꺼도 녹음이 이어진다. 알림의 '멈추기'로도 끝낼 수 있다 */
class RecorderService : Service() {
    private var recorder: MediaRecorder? = null
    private var current: Pair<String, Long>? = null
    private var file: File? = null

    /** 녹음을 시작한 벽시계 시각 — 알림의 녹음 이름용 */
    private var startedWall = System.currentTimeMillis()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())
    private var loggedRoute: Notifications.NowBarRoute? = null

    /** 0.1초마다 마이크 소리 크기를 화면에 알린다 */
    private val meter = object : Runnable {
        override fun run() {
            val r = recorder ?: return
            val st = container.recorder.state.value as? RecorderState.Recording
            val amp = if (st?.paused == true) 0 else runCatching { r.maxAmplitude }.getOrDefault(0)
            container.recorder.level.value = levelOf(amp)
            handler.postDelayed(this, METER_MS)
        }
    }

    private val promotionLog = Runnable { if (current != null) Notifications.logPromotion(this, NOTIF_ID) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> start()
            ACTION_STOP -> stopAndSave()
            ACTION_PAUSE -> pause()
            ACTION_RESUME -> resume()
            ACTION_MARK -> container.recorder.mark()
        }
        // 녹음이 끝난 뒤 늦게 닿은 알림 단추(중요 표시 · 일시정지 · 이어서)는 할 일이 없다 — 그 단추가 띄운 서비스를
        // 남겨 두지 않는다 (상태가 Idle 이라 mark · pause · resume 은 아무것도 바꾸지 않는다)
        if (current == null) stopSelf(startId)
        return START_NOT_STICKY
    }

    private fun start() {
        if (current != null) return
        val c = container
        c.recorder.nowBarRoute.value = Notifications.currentRoute(this)
        val id = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val f = c.recordings.prepare(id)
        startedWall = System.currentTimeMillis()
        // 전경 알림부터 — 그다음 마이크를 연다
        val n = notification()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIF_ID, n)
            }
        } catch (e: Exception) {
            Log.w(TAG, "전경 서비스를 시작하지 못함", e)
            c.recorder.error.value = "녹음을 시작하지 못했어요 — 마이크 권한을 확인해 주세요"
            c.recordings.dir(id).deleteRecursively()
            stopSelf()
            return
        }
        val r = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(this) else @Suppress("DEPRECATION") MediaRecorder())
        try {
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioChannels(1)
            r.setAudioSamplingRate(44_100)
            r.setAudioEncodingBitRate(64_000)
            r.setOutputFile(f.absolutePath)
            r.prepare()
            r.start()
        } catch (e: Exception) {
            Log.w(TAG, "마이크를 열지 못함", e)
            r.release()
            c.recorder.error.value = "마이크를 열지 못했어요 — 다른 앱이 쓰고 있는지 봐 주세요"
            c.recordings.dir(id).deleteRecursively()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        recorder = r
        file = f
        val started = SystemClock.elapsedRealtime()
        current = id to started
        c.recorder.set(RecorderState.Recording(id, started))
        handler.post(meter)
        handler.postDelayed(promotionLog, PROMOTION_LOG_MS)
        watchState()
        PcEvents.tell(this, PcEvents.REC_STARTED)
    }

    private fun pause() {
        val r = recorder ?: return
        val st = container.recorder.state.value as? RecorderState.Recording ?: return
        if (st.paused) return
        if (runCatching { r.pause() }.isFailure) {
            Log.w(TAG, "잠시 멈추지 못함")
            return
        }
        container.recorder.update { it.copy(pausedAt = SystemClock.elapsedRealtime()) }
        container.recorder.level.value = 0f
    }

    private fun resume() {
        val r = recorder ?: return
        val st = container.recorder.state.value as? RecorderState.Recording ?: return
        val at = st.pausedAt ?: return
        if (runCatching { r.resume() }.isFailure) {
            Log.w(TAG, "이어서 녹음하지 못함")
            return
        }
        val now = SystemClock.elapsedRealtime()
        container.recorder.update { it.copy(pausedAt = null, pausedTotal = it.pausedTotal + (now - at)) }
    }

    private fun notify(n: Notification) {
        getSystemService(android.app.NotificationManager::class.java).notify(NOTIF_ID, n)
    }

    /**
     * 멈춤 · 이어서 · 중요 표시가 바뀌면 알림을 다시 그린다 — 화면에서 누른 것도 알림에 바로 보이게.
     * 녹음 중에 갤럭시 개발자 옵션을 켜거나 끄고 돌아왔을 때(올리는 길이 바뀜)도 다시 만들어 이름이 바로 바뀌게 한다
     */
    private fun watchState() {
        scope.launch {
            combine(container.recorder.state, container.recorder.nowBarRoute) { st, route -> (st as? RecorderState.Recording) to route }
                .distinctUntilChanged { a, b -> !notificationChanged(a, b) }
                .collect { (st, route) ->
                    // 녹음이 끝난 뒤(current == null)에는 다시 띄우지 않는다
                    if (st == null || current == null) return@collect
                    notify(notification(st))
                    if (loggedRoute != null && loggedRoute != route) {
                        handler.removeCallbacks(promotionLog)
                        handler.postDelayed(promotionLog, PROMOTION_LOG_MS)
                    }
                    loggedRoute = route
                }
        }
    }

    private fun stopAndSave() {
        val (id, _) = current ?: run { stopSelf(); return }
        val c = container
        handler.removeCallbacks(meter)
        handler.removeCallbacks(promotionLog)
        c.recorder.level.value = 0f
        val st = c.recorder.state.value as? RecorderState.Recording
        val ok = runCatching { recorder?.stop() }.isSuccess
        recorder?.release()
        recorder = null
        current = null
        // 멈춘 동안은 녹음 길이에 넣지 않는다
        val duration = st?.elapsed(SystemClock.elapsedRealtime()) ?: 0L
        val marks = st?.marks.orEmpty().filter { it < duration }
        val f = file
        file = null
        c.recorder.set(RecorderState.Idle)
        stopForeground(STOP_FOREGROUND_REMOVE)
        PcEvents.tell(this, PcEvents.REC_STOPPED, duration)
        if (!ok || f == null || !f.isFile || f.length() == 0L) {
            // 너무 짧아 소리가 담기지 않음
            c.recordings.dir(id).deleteRecursively()
            c.recorder.error.value = "녹음이 너무 짧아요"
        } else {
            val startedAt = System.currentTimeMillis() - (SystemClock.elapsedRealtime() - (st?.startedAtElapsed ?: SystemClock.elapsedRealtime()))
            c.recordings.add(Recording(id = id, title = titleFor(startedAt), createdAt = startedAt, durationMs = duration, marks = marks))
            c.onRecordingSaved(id)
        }
        stopSelf()
    }

    override fun onDestroy() {
        // 시스템이 서비스를 내려도 그때까지 녹음한 것은 남긴다
        if (current != null) stopAndSave()
        scope.cancel()
        super.onDestroy()
    }

    /**
     * 녹음 알림 — 요즘 녹음 앱처럼 짧게: 제목은 상태 한 단어, 시간은 머리글의 흐르는 시계(칩 · Now Bar 에도 이 시간),
     * 본문은 녹음 이름과 중요 표시 수. 단추는 중요 표시 · 잠시 멈춤(이어서) · 끝내기.
     * 잠시 멈추면 시계를 세우고 멈춘 시각을 본문에 적는다.
     */
    private fun notification(st: RecorderState.Recording? = null): Notification {
        fun action(code: Int, act: String) = PendingIntent.getService(
            this, code, Intent(this, RecorderService::class.java).setAction(act),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        fun button(icon: Int, label: String, code: Int, act: String) =
            Notification.Action.Builder(Icon.createWithResource(this, icon), label, action(code, act)).build()

        val now = SystemClock.elapsedRealtime()
        val paused = st?.paused == true
        val elapsed = st?.elapsed(now) ?: 0L
        val text = notificationText(paused, elapsed, titleFor(startedWall), st?.marks?.size ?: 0)

        val b = Notification.Builder(this, Notifications.CH_RECORD)
            .setSmallIcon(R.drawable.ic_stat_rec)
            .setColor(Notifications.REC_COLOR)
            .setContentTitle(text.title)
            .setContentText(text.detail)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_STATUS)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(Notifications.openApp(this))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // 전경 알림을 몇 초 미루지 않고 바로 띄운다
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        if (paused) {
            b.setUsesChronometer(false).setShowWhen(false)
        } else {
            b.setUsesChronometer(true).setWhen(System.currentTimeMillis() - elapsed).setShowWhen(true)
        }
        for (a in notificationButtons(paused)) {
            val icon = when (a.action) {
                ACTION_MARK -> R.drawable.ic_notif_mark
                ACTION_RESUME -> R.drawable.ic_notif_resume
                ACTION_PAUSE -> R.drawable.ic_notif_pause
                else -> R.drawable.ic_notif_stop
            }
            b.addAction(button(icon, a.label, a.requestCode, a.action))
        }
        // 삼성 녹음 앱처럼 상태 표시줄 칩 · Now Bar 에 녹음 시간이 보이게 (Android 16)
        Notifications.promote(this, b)
        return b.build()
    }

    companion object {
        const val ACTION_START = "com.jeiel85.badasugi.record.START"
        const val ACTION_STOP = "com.jeiel85.badasugi.record.STOP"
        const val ACTION_PAUSE = "com.jeiel85.badasugi.record.PAUSE"
        const val ACTION_RESUME = "com.jeiel85.badasugi.record.RESUME"
        const val ACTION_MARK = "com.jeiel85.badasugi.record.MARK"
        private const val METER_MS = 100L
        private const val NOTIF_ID = 1001

        /** 알림을 띄우고 시스템이 승격 여부를 정할 때까지 */
        private const val PROMOTION_LOG_MS = 1_500L

        /** 알림을 다시 만들어야 하는지 — 흐르는 시간은 알림의 시계가 스스로 센다 */
        internal fun notificationChanged(
            a: Pair<RecorderState.Recording?, Notifications.NowBarRoute?>,
            b: Pair<RecorderState.Recording?, Notifications.NowBarRoute?>,
        ): Boolean = a.first?.paused != b.first?.paused || a.first?.marks?.size != b.first?.marks?.size || a.second != b.second
        private const val TAG = "RecorderService"

        /** MediaRecorder 의 최대 진폭(0~32767)을 화면용 0~1 로 — 작은 소리도 보이게 dB 로 */
        fun levelOf(amp: Int): Float {
            if (amp <= 0) return 0f
            val db = 20 * kotlin.math.log10(amp / 32767.0)
            // -60 dB 아래는 0 — 조용한 방의 작은 소리도 막대로 보이게
            return ((db + 60) / 60).toFloat().coerceIn(0f, 1f)
        }

        /** 녹음 알림의 제목 · 본문 */
        data class NotificationText(val title: String, val detail: String)

        /** 제목은 상태 한 단어, 본문은 (멈춘 시각 ·) 녹음 이름 (· 중요 표시 수) */
        fun notificationText(paused: Boolean, elapsedMs: Long, name: String, marks: Int): NotificationText {
            val detail = buildList {
                if (paused) add("${fmtClock(elapsedMs)}에서 멈춤")
                add(name)
                if (marks > 0) add("중요 표시 ${marks}곳")
            }.joinToString(" · ")
            return NotificationText(if (paused) "일시정지됨" else "녹음 중", detail)
        }

        /** 알림 단추 하나 — requestCode 는 PendingIntent 를 나누는 값(일시정지 · 이어서는 같은 자리라 같은 값) */
        data class NotificationButton(val label: String, val action: String, val requestCode: Int)

        /** 알림 단추: 중요 표시 · 일시정지(멈췄으면 이어서) · 끝내기 */
        fun notificationButtons(paused: Boolean): List<NotificationButton> = listOf(
            NotificationButton("중요 표시", ACTION_MARK, 3),
            if (paused) NotificationButton("이어서", ACTION_RESUME, 2) else NotificationButton("일시정지", ACTION_PAUSE, 2),
            NotificationButton("끝내기", ACTION_STOP, 1),
        )

        fun titleFor(at: Long): String = SimpleDateFormat("M월 d일 a h:mm 녹음", Locale.KOREAN).format(Date(at))
    }
}
