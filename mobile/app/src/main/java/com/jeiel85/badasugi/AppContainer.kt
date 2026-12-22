package com.jeiel85.badasugi

import android.app.Application
import android.content.Context
import com.jeiel85.badasugi.data.AfterRecord
import com.jeiel85.badasugi.engine.phoneEngineProblem
import com.jeiel85.badasugi.data.RecordingStore
import com.jeiel85.badasugi.data.SecretStore
import com.jeiel85.badasugi.data.SettingsStore
import android.util.Log
import com.jeiel85.badasugi.link.NameSync
import com.jeiel85.badasugi.link.PairPayload
import com.jeiel85.badasugi.link.PcClient
import com.jeiel85.badasugi.link.PcException
import com.jeiel85.badasugi.link.PcInfo
import com.jeiel85.badasugi.link.PcLink
import com.jeiel85.badasugi.link.PcNames
import com.jeiel85.badasugi.link.PcStore
import com.jeiel85.badasugi.data.RecordingState
import com.jeiel85.badasugi.link.PcSync
import com.jeiel85.badasugi.link.tidyName
import com.jeiel85.badasugi.push.PushRegistrar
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
import java.util.concurrent.ConcurrentHashMap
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
     * 고른 종류는 다음에 먼저 고르도록 기억한다. 어느 PC 로 보낼지는 설정 → PC 연결의 '종류별로 보낼 PC'가 정하므로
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
                    pc.rememberKinds(l.pcId, clientFor(l).templates())
                    refreshInfo(l.pcId)
                } catch (_: IOException) {
                    // PC 에 닿지 않음 — 적어 둔 종류를 그대로 둔다
                } catch (_: JSONException) {
                    // 응답을 읽지 못함 — 적어 둔 종류를 그대로 둔다
                }
            }
        }.awaitAll()
    }

    /** PC 번호 → 마지막으로 정보를 맞춘 때 (이 프로세스에서) */
    private val infoAt = ConcurrentHashMap<String, Long>()

    /** PC 가 알려 준 정보로 적어 둔 것을 맞춘다 — 판 · 주소 · 이름 */
    suspend fun learn(pcId: String, i: PcInfo) {
        infoAt[pcId] = System.currentTimeMillis()
        pc.rememberVersion(pcId, i.version, i.pcName)
        pc.rememberHosts(pcId, i.hosts)
        pc.get(pcId)?.let {
            syncNames(it, i.names)
            // 닿지 않던 PC 가 닿게 되면 알림 구독도 따라잡는다
            ensurePush(it)
        }
    }

    /**
     * PC 와 이야기한 김에 이름 · 주소를 맞춘다 — PC 연결 화면을 열지 않아도 홈 · 보내기 화면이 최신이게.
     * 동기화는 5초마다 돌 수 있어 PC 마다 10분에 한 번만 묻는다
     */
    suspend fun refreshInfo(pcId: String) {
        val l = pc.get(pcId) ?: return
        val now = System.currentTimeMillis()
        if (now - (infoAt[pcId] ?: 0L) in 0 until INFO_EVERY_MS) return
        infoAt[pcId] = now
        try {
            learn(pcId, clientFor(l).info())
        } catch (e: IOException) {
            Log.i(TAG, "${l.label} 의 정보를 받지 못함: ${e.message}")
        } catch (e: JSONException) {
            Log.i(TAG, "${l.label} 의 정보를 읽지 못함: ${e.message}")
        }
    }

    /**
     * PC 가 알려 준 이름들과 맞춘다 ([NameSync]) — PC 정보를 받을 때마다 부른다. `names` 가 null 이면 예전 PC.
     * 보낼 것을 PC 에 닿지 못해 못 보냈으면 적어 두지 않는다 (다음에 다시 맞춘다)
     */
    suspend fun syncNames(l: PcLink, names: PcNames?) {
        if (names == null) return
        val before = pc.myName.value
        val plan = NameSync.plan(l, names, before, PcClient.deviceName())
        pc.setMyName(plan.myName)
        val got = if (plan.sendPc == null && plan.sendDevice == null) names else {
            try {
                clientFor(l).names(plan.sendPc, plan.sendDevice)
            } catch (e: IOException) {
                Log.i(TAG, "${l.label} 와 이름을 맞추지 못함: ${e.message}")
                null
            } catch (e: JSONException) {
                Log.i(TAG, "${l.label} 의 이름 응답을 읽지 못함: ${e.message}")
                null
            } ?: return
        }
        pc.rememberNames(l.pcId, got, dropAlias = plan.dropAlias || plan.sendPc != null)
        // 이 PC 에서 바꾼 휴대폰 이름을 다른 PC 들에도
        if (plan.myName != before) shareMyName(except = l.pcId)
    }

    /** 이 휴대폰 이름을 이름을 함께 쓰는 PC 들에 보낸다 — 닿지 않는 PC 는 다음에 맞출 때 보낸다 */
    suspend fun shareMyName(except: String? = null) = coroutineScope {
        val mine = pc.myName.value ?: return@coroutineScope
        pc.links.value.filter { it.sharesNames && it.pcId != except }.map { l ->
            async {
                try {
                    clientFor(l).names(null, mine)?.let { pc.rememberNames(l.pcId, it, dropAlias = false) }
                } catch (e: IOException) {
                    Log.i(TAG, "${l.label} 에 휴대폰 이름을 보내지 못함: ${e.message}")
                } catch (e: JSONException) {
                    Log.i(TAG, "${l.label} 의 이름 응답을 읽지 못함: ${e.message}")
                }
            }
        }.awaitAll()
    }

    /**
     * PC 이름을 바꾼다. 이름을 함께 쓰는 PC 면 PC 에서 바꾸고(그 PC 와 연결한 모든 휴대폰 · PC 화면에 보인다),
     * 닿지 않으면 적어 두었다가 다음에 보낸다. 예전 PC 면 이 휴대폰에서만 쓰는 별명.
     * 돌려주는 값은 사람에게 알릴 말 (없으면 null)
     */
    suspend fun renamePc(pcId: String, raw: String): String? {
        val l = pc.get(pcId) ?: return null
        if (!l.sharesNames) {
            pc.rename(pcId, raw)
            return null
        }
        val name = tidyName(raw)
        return try {
            val n = clientFor(l).names(name, null)
            if (n != null) pc.rememberNames(pcId, n, dropAlias = true) else pc.rename(pcId, raw)
            null
        } catch (e: PcException) {
            e.message
        } catch (e: IOException) {
            if (name.isEmpty()) return "PC 에 닿지 않아 이름을 되돌리지 못했어요 — PC 에 닿을 때 다시 해 주세요"
            pc.rename(pcId, name)
            "PC 에 닿지 않아 이 휴대폰에만 바꿔 두었어요 — 다음에 PC 에 닿으면 PC 에도 바꿔요"
        } catch (e: JSONException) {
            "PC 의 답을 읽지 못했어요 — 다시 해 주세요"
        }
    }

    /** 이 휴대폰 이름을 바꾼다 — 비우면 기종 이름으로 */
    suspend fun renameSelf(raw: String) {
        pc.setMyName(tidyName(raw).takeIf { it != PcClient.deviceName() } ?: "")
        shareMyName()
    }

    /** 알림을 켰고 이 PC 가 아직 구독을 받아 주지 않았으면 맡긴다 (PC 에 닿은 뒤) */
    fun ensurePush(l: PcLink) {
        PushRegistrar.scope.launch { PushRegistrar.ensure(context, l, reached = true) }
    }

    /** 알림을 켰으면 이 PC 에 알림 구독을 맡긴다 (연결한 직후) */
    fun syncPush(l: PcLink) {
        PushRegistrar.scope.launch { PushRegistrar.ensure(context, l, force = true) }
    }

    /** 휴대폰에서 받아 적을 수 없는 까닭 (모델 · API 키 없음). 할 수 있으면 null */
    fun phoneProblem(): String? = phoneEngineProblem(
        settings.current, modelReady = { it.isReady(context) }, hasKey = { secrets.present.value[it] == true },
    )

    /** 녹음 서비스가 녹음을 저장한 뒤 부른다 — 설정대로 받아 적기 · 보내기를 건다 */
    fun onRecordingSaved(id: String) {
        val s = settings.current
        when (s.afterRecord) {
            // 모델 · API 키가 없으면 받아 적지 못하고 끝나니 물어본다
            AfterRecord.PHONE -> if (phoneProblem() == null) jobs.transcribe(id) else askAfterRecord.value = id
            // 녹음 화면에서 고른(마지막으로 고른) 종류로, 그 종류에 정해 둔 PC 로
            AfterRecord.PC -> pc.pcFor(s.lastTemplate)?.let { sendToPc(id, it.pcId, s.pcSummarize, s.lastTemplate, s.lastTemplateName) }
                ?: run { askAfterRecord.value = id }
            AfterRecord.ASK -> askAfterRecord.value = id
        }
    }
}

private const val TAG = "badasugi-names"
private const val INFO_EVERY_MS = 10 * 60_000L

class BadasugiApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        Notifications.ensureChannels(this)
        // 알림 구독은 앱이 앞으로 올 때(MainActivity.onStart) · PC 탭에서 PC 에 닿을 때 맡긴다
    }
}

val Context.container: AppContainer get() = (applicationContext as BadasugiApp).container
