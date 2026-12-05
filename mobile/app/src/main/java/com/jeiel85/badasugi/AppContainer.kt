package com.jeiel85.badasugi

import android.app.Application
import android.content.Context
import com.jeiel85.badasugi.data.AfterRecord
import com.jeiel85.badasugi.data.RecordingStore
import com.jeiel85.badasugi.data.SecretStore
import com.jeiel85.badasugi.data.SettingsStore
import com.jeiel85.badasugi.link.PairPayload
import com.jeiel85.badasugi.link.PcClient
import com.jeiel85.badasugi.link.PcStore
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

    /** 링크 · QR 로 들어온 연결 요청 — PC 화면이 확인을 받는다 */
    val pendingPair = MutableStateFlow<PairPayload?>(null)

    /** 녹음이 끝나면 어떻게 할지 물어볼 녹음 */
    val askAfterRecord = MutableStateFlow<String?>(null)

    fun pcClient(): PcClient? = pc.link.value?.let { l -> PcClient(http, l) { host -> pc.rememberHost(host) } }

    /** 녹음 서비스가 녹음을 저장한 뒤 부른다 — 설정대로 받아 적기 · 보내기를 건다 */
    fun onRecordingSaved(id: String) {
        when (settings.current.afterRecord) {
            AfterRecord.PHONE -> jobs.transcribe(id)
            AfterRecord.PC -> if (pc.link.value != null) jobs.upload(id) else askAfterRecord.value = id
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
