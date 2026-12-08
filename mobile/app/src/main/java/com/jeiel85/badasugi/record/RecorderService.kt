package com.jeiel85.badasugi.record

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import com.jeiel85.badasugi.R
import com.jeiel85.badasugi.container
import com.jeiel85.badasugi.data.Recording
import com.jeiel85.badasugi.push.PcEvents
import com.jeiel85.badasugi.work.Notifications
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

sealed interface RecorderState {
    data object Idle : RecorderState
    data class Recording(val id: String, val startedAtElapsed: Long) : RecorderState
}

/** 녹음 상태를 화면과 나눈다. 실제 녹음은 [RecorderService] 가 한다 */
class RecorderController {
    private val _state = MutableStateFlow<RecorderState>(RecorderState.Idle)
    val state: StateFlow<RecorderState> = _state.asStateFlow()

    /** 마지막 실패 문구 — 화면이 한 번 보여 주고 지운다 */
    val error = MutableStateFlow<String?>(null)

    internal fun set(s: RecorderState) {
        _state.value = s
    }

    fun start(context: Context) {
        if (_state.value is RecorderState.Recording) return
        context.startForegroundService(Intent(context, RecorderService::class.java).setAction(RecorderService.ACTION_START))
    }

    fun stop(context: Context) {
        if (_state.value !is RecorderState.Recording) return
        context.startService(Intent(context, RecorderService::class.java).setAction(RecorderService.ACTION_STOP))
    }
}

/** 마이크 전경 서비스 — 화면을 꺼도 녹음이 이어진다. 알림의 '멈추기'로도 끝낼 수 있다 */
class RecorderService : Service() {
    private var recorder: MediaRecorder? = null
    private var current: Pair<String, Long>? = null
    private var file: File? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> start()
            ACTION_STOP -> stopAndSave()
            else -> if (current == null) stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun start() {
        if (current != null) return
        val c = container
        val id = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val f = c.recordings.prepare(id)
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
        PcEvents.tell(this, PcEvents.REC_STARTED)
    }

    private fun stopAndSave() {
        val (id, started) = current ?: run { stopSelf(); return }
        val c = container
        val ok = runCatching { recorder?.stop() }.isSuccess
        recorder?.release()
        recorder = null
        current = null
        val duration = SystemClock.elapsedRealtime() - started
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
            c.recordings.add(Recording(id = id, title = titleFor(System.currentTimeMillis() - duration), createdAt = System.currentTimeMillis() - duration, durationMs = duration))
            c.onRecordingSaved(id)
        }
        stopSelf()
    }

    override fun onDestroy() {
        // 시스템이 서비스를 내려도 그때까지 녹음한 것은 남긴다
        if (current != null) stopAndSave()
        super.onDestroy()
    }

    private fun notification(): Notification {
        val stop = PendingIntent.getService(
            this, 1, Intent(this, RecorderService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val b = Notification.Builder(this, Notifications.CH_RECORD)
            .setSmallIcon(R.drawable.ic_stat_rec)
            .setContentTitle("녹음 중이에요")
            .setContentText("멈추면 설정대로 받아 적어요")
            .setUsesChronometer(true)
            .setWhen(System.currentTimeMillis())
            .setShowWhen(true)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_STATUS)
            .setContentIntent(Notifications.openApp(this))
            .addAction(Notification.Action.Builder(null, "멈추기", stop).build())
        // 삼성 녹음 앱처럼 상태 표시줄 칩 · Now Bar 에 녹음 시간이 보이게 (Android 16)
        Notifications.promote(b)
        return b.build()
    }

    companion object {
        const val ACTION_START = "com.jeiel85.badasugi.record.START"
        const val ACTION_STOP = "com.jeiel85.badasugi.record.STOP"
        private const val NOTIF_ID = 1001
        private const val TAG = "RecorderService"

        fun titleFor(at: Long): String = SimpleDateFormat("M월 d일 a h:mm 녹음", Locale.KOREAN).format(Date(at))
    }
}
