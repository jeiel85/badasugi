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
import com.jeiel85.badasugi.push.PushRegistrar
import com.jeiel85.badasugi.push.PushState
import com.jeiel85.badasugi.record.RecorderController
import com.jeiel85.badasugi.work.Jobs
import com.jeiel85.badasugi.work.Notifications
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.json.JSONException
import java.io.IOException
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
     * 고른 종류는 다음에 먼저 고르도록 기억한다. 어느 PC 로 보낼지는 PC 탭의 '종류별로 보낼 PC'가 정하므로
     * 한 번 다른 PC 로 보냈다고 그 설정을 바꾸지 않는다
     */
    fun sendToPc(id: String, pcId: String, summarize: Boolean, template: String?, templateName: String?) {
        recordings.update(id) {
            it.copy(pcId = pcId, summarize = summarize, template = template.takeIf { summarize },
                templateName = templateName.takeIf { summarize }, message = null)
        }
        settings.update {
            if (summarize && template != null) it.copy(pcSummarize = true, lastTemplate = template, lastTemplateName = templateName)
            else it.copy(pcSummarize = summarize)
        }
        jobs.upload(id)
    }

    /** 녹음 종류를 고른다 (녹음 화면) — 다음 녹음을 이 종류로, 이 종류에 정해 둔 PC 로 보낸다 */
    fun chooseKind(id: String, name: String) = settings.update { it.copy(lastTemplate = id, lastTemplateName = name) }

    /** 연결한 PC 마다 녹음 종류를 받아 적어 둔다 — 닿지 않는 PC 는 전에 받아 둔 것을 그대로 쓴다 */
    suspend fun refreshKinds() = coroutineScope {
        pc.links.value.map { l ->
            async {
                try {
                    pc.rememberKinds(l.pcId, clientFor(l).templates()?.list)
                } catch (_: IOException) {
                    // PC 에 닿지 않음 — 적어 둔 종류를 그대로 둔다
                } catch (_: JSONException) {
                    // 응답을 읽지 못함 — 적어 둔 종류를 그대로 둔다
                }
            }
        }.awaitAll()
    }

    /** 알림을 켰으면 이 PC 에 알림 구독을 맡긴다 (연결한 직후) */
    fun syncPush(l: PcLink) {
        PushRegistrar.scope.launch { PushRegistrar.ensure(context, l, force = true) }
    }

    /** 녹음 서비스가 녹음을 저장한 뒤 부른다 — 설정대로 받아 적기 · 보내기를 건다 */
    fun onRecordingSaved(id: String) {
        val s = settings.current
        when (s.afterRecord) {
            AfterRecord.PHONE -> jobs.transcribe(id)
            // 녹음 화면에서 고른(마지막으로 고른) 종류로, 그 종류에 정해 둔 PC 로
            AfterRecord.PC -> pc.pcFor(s.lastTemplate)?.let { sendToPc(id, it.pcId, s.pcSummarize, s.lastTemplate, s.lastTemplateName) }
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
        // 알림을 켰으면 연결한 PC 마다 구독을 맡겨 둔다 (꺼져 있던 PC · 다시 설치한 PC 가 따라잡게)
        if (PushState(this).enabled) PushRegistrar.ensureAllAsync(this)
    }
}

val Context.container: AppContainer get() = (applicationContext as BadasugiApp).container
