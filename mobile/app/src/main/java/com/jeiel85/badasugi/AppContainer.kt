package com.jeiel85.badasugi

import android.app.Application
import android.content.Context
import com.jeiel85.badasugi.data.AfterRecord
import com.jeiel85.badasugi.data.RecordingStore
import com.jeiel85.badasugi.data.SecretStore
import com.jeiel85.badasugi.data.SettingsStore
import com.jeiel85.badasugi.link.PairPayload
import com.jeiel85.badasugi.link.PcClient
import com.jeiel85.badasugi.link.PcLink
import com.jeiel85.badasugi.link.PcStore
import com.jeiel85.badasugi.data.RecordingState
import com.jeiel85.badasugi.link.PcSync
import com.jeiel85.badasugi.record.RecorderController
import com.jeiel85.badasugi.work.Jobs
import com.jeiel85.badasugi.work.Notifications
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * 앱 전체가 함께 쓰는 것들을 한곳에서 만든다 (작은 앱이라 DI 라이브러리 대신 손으로).
 * 화면(ViewModel) · 녹음 서비스 · WorkManager 작업이 모두 여기서 꺼내 쓴다.
 */
class AppContainer(private val context: Context) {
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    val settings = SettingsStore(context)
    val secrets = SecretStore(context)
    val recordings = RecordingStore(context)
    val pc = PcStore(context)
    val recorder = RecorderController()
    val jobs = Jobs(context)
    val pcSync = PcSync(this)

    init {
        // v0.5 에 보내고 아직 결과를 기다리는 녹음은 PC 번호가 없다 — 그때 PC 는 한 대뿐(옮겨 온 PC)이었으니,
        // 다른 PC 를 연결해 먼저 고를 PC 가 바뀌기 전에 그 PC 로 묶어 둔다
        pc.preferred()?.let { p ->
            recordings.all.value.filter { it.pcId == null && it.state == RecordingState.SENT_TO_PC }
                .forEach { r -> recordings.update(r.id) { it.copy(pcId = p.pcId) } }
        }
    }

    /** 링크 · QR 로 들어온 연결 요청 — PC 화면이 확인을 받는다 */
    val pendingPair = MutableStateFlow<PairPayload?>(null)

    /** 녹음이 끝나면 어떻게 할지 물어볼 녹음 */
    val askAfterRecord = MutableStateFlow<String?>(null)

    /** 그 PC 와 이야기할 클라이언트. `pcId` 가 null 이면(v0.5 에 보낸 녹음) 먼저 고를 PC */
    fun pcClient(pcId: String? = null): PcClient? =
        (if (pcId == null) pc.preferred() else pc.get(pcId))?.let(::clientFor)

    fun clientFor(l: PcLink): PcClient = PcClient(http, l) { host -> pc.rememberHost(l.pcId, host) }

    /**
     * 녹음을 PC 로 보낸다 — 고른 PC · 요약 여부 · 녹음 종류를 녹음에 적어 두고(다시 시도해도 같게) 보내기를 건다.
     * 고른 PC 와 종류는 다음에 먼저 고르도록 기억한다
     */
    fun sendToPc(id: String, pcId: String, summarize: Boolean, template: String?, templateName: String?) {
        recordings.update(id) {
            it.copy(pcId = pcId, summarize = summarize, template = template.takeIf { summarize },
                templateName = templateName.takeIf { summarize }, message = null)
        }
        pc.setDefault(pcId)
        settings.update {
            if (summarize && template != null) it.copy(pcSummarize = true, lastTemplate = template, lastTemplateName = templateName)
            else it.copy(pcSummarize = summarize)
        }
        jobs.upload(id)
    }

    /** 녹음 서비스가 녹음을 저장한 뒤 부른다 — 설정대로 받아 적기 · 보내기를 건다 */
    fun onRecordingSaved(id: String) {
        val s = settings.current
        when (s.afterRecord) {
            AfterRecord.PHONE -> jobs.transcribe(id)
            // 마지막으로 보낸 PC 로, 마지막으로 고른 종류로
            AfterRecord.PC -> pc.preferred()?.let { sendToPc(id, it.pcId, s.pcSummarize, s.lastTemplate, s.lastTemplateName) }
                ?: run { askAfterRecord.value = id }
            AfterRecord.ASK -> askAfterRecord.value = id
        }
    }
}

class BadasugiApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        Notifications.ensureChannels(this)
    }
}

val Context.container: AppContainer get() = (applicationContext as BadasugiApp).container
