package com.jeiel85.badasugi.push

import android.app.BroadcastOptions
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import java.util.UUID

/**
 * UnifiedPush 연결 쪽 (AND_3, https://unifiedpush.org/developers/spec/android/) — 라이브러리 없이 방송 인텐트로.
 * 배포자 앱(ntfy 등)이 연결 하나를 붙들고 있고, 이 앱은 등록하고 [PushReceiver] 로 받아 확인(ack)만 한다.
 * (usage tray · homebase 와 같은 방식 — docs/LINK.md › 알림)
 */
object UnifiedPush {
    // 앱 → 배포자
    const val ACTION_REGISTER = "org.unifiedpush.android.distributor.REGISTER"
    const val ACTION_UNREGISTER = "org.unifiedpush.android.distributor.UNREGISTER"
    const val ACTION_MESSAGE_ACK = "org.unifiedpush.android.distributor.MESSAGE_ACK"

    // 배포자 → 앱
    const val ACTION_NEW_ENDPOINT = "org.unifiedpush.android.connector.NEW_ENDPOINT"
    const val ACTION_MESSAGE = "org.unifiedpush.android.connector.MESSAGE"
    const val ACTION_REGISTRATION_FAILED = "org.unifiedpush.android.connector.REGISTRATION_FAILED"
    const val ACTION_UNREGISTERED = "org.unifiedpush.android.connector.UNREGISTERED"
    const val ACTION_TEMP_UNAVAILABLE = "org.unifiedpush.android.connector.TEMP_UNAVAILABLE"

    const val EXTRA_TOKEN = "token"
    const val EXTRA_ENDPOINT = "endpoint"
    const val EXTRA_BYTES_MESSAGE = "bytesMessage"
    const val EXTRA_ID = "id"
    const val EXTRA_REASON = "reason"
    const val EXTRA_MESSAGE = "message"
    const val EXTRA_PI = "pi"

    /** 예전 판(AND_2) 배포자가 누가 등록했는지 읽는 값 */
    private const val EXTRA_APPLICATION = "application"

    /** 규격의 신원 증명: 만든 패키지가 이 앱인 변경 불가 PendingIntent */
    private const val DUMMY_APP = "org.unifiedpush.dummy_app"

    /** 설치할 배포자 — ntfy 는 계정 없이 ntfy.sh 로 된다 */
    const val NTFY_PACKAGE = "io.heckel.ntfy"

    /** 배포자 앱에 보이는 이 앱의 이름 */
    private const val LABEL = "받아쓰기 PC 알림"

    /** 설치된 배포자 (API 30+ 는 매니페스트의 `<queries>` 가 있어야 보인다) */
    fun distributors(context: Context): List<String> {
        val pm = context.packageManager
        val intent = Intent(ACTION_REGISTER)
        val receivers = if (Build.VERSION.SDK_INT >= 33) {
            pm.queryBroadcastReceivers(intent, PackageManager.ResolveInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.queryBroadcastReceivers(intent, 0)
        }
        return receivers.mapNotNull { it.activityInfo?.packageName }.distinct().filter { it != context.packageName }
    }

    /** 고를 배포자 — ntfy 가 있으면 ntfy, 아니면 처음 찾은 것 */
    fun pick(context: Context): String? = distributors(context).let { list -> list.firstOrNull { it == NTFY_PACKAGE } ?: list.firstOrNull() }

    /**
     * 설치하고 한 번도 열지 않은(또는 강제 종료된) 앱 — 등록 방송으로 깨어나도 Android 가 뒤에서 듣기 서비스를 띄우지
     * 못하게 해, 사용자가 한 번 열기 전에는 알림을 받지 못한다 (ntfy 는 그때 중계 서버가 507 을 준다).
     * 등록 방송을 보내면 이 표시가 지워지므로 보내기 전에 본다.
     */
    fun neverOpened(context: Context, pkg: String): Boolean = runCatching {
        val pm = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= 33) {
            pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getApplicationInfo(pkg, 0)
        }
        info.flags and ApplicationInfo.FLAG_STOPPED != 0
    }.getOrDefault(false)

    /** 배포자 앱을 연다 — 못 열면 false */
    fun open(context: Context, pkg: String): Boolean {
        val i = context.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return true
    }

    fun label(context: Context, pkg: String): String = runCatching {
        val pm = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= 33) {
            pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getApplicationInfo(pkg, 0)
        }
        pm.getApplicationLabel(info).toString()
    }.getOrDefault(pkg)

    /**
     * [distributor] 에 엔드포인트를 달라고 한다 — 늘 새 토큰으로(REGISTRATION_FAILED 뒤에는 꼭 새로).
     * 답은 NEW_ENDPOINT 로 온다. 전에 쓰던 토큰은 먼저 지운다 (안 그러면 배포자에 구독이 둘 남는다).
     */
    fun register(context: Context, distributor: String) {
        val state = PushState(context)
        val previousToken = state.token
        val previousDistributor = state.distributor
        val token = UUID.randomUUID().toString()
        state.startRegistration(token, distributor)
        if (previousToken != null && previousDistributor != null) {
            sendUnregister(context, previousDistributor, previousToken)
        }
        val intent = Intent(ACTION_REGISTER)
            .setPackage(distributor)
            .putExtra(EXTRA_TOKEN, token)
            .putExtra(EXTRA_MESSAGE, LABEL)
            .putExtra(EXTRA_APPLICATION, context.packageName)
            .putExtra(EXTRA_PI, identity(context))
        send(context, intent)
    }

    /** 배포자에 엔드포인트를 지우라고 한다 — 토큰은 바로 잊는다 (규격의 MUST) */
    fun unregister(context: Context) {
        val state = PushState(context)
        val token = state.token
        val distributor = state.distributor
        state.clear()
        if (token == null || distributor == null) return
        sendUnregister(context, distributor, token)
    }

    /**
     * 이 앱이 더는 갖고 있지 않은 토큰 — 다시 설치해 앱 데이터는 지워졌는데 배포자의 구독은 남은 것 등.
     * 방송은 어느 배포자가 보냈는지 알려 주지 않으니 설치된 배포자 모두에 알린다 (모르는 토큰은 배포자가 무시한다).
     */
    fun unregisterStale(context: Context, token: String) {
        distributors(context).forEach { sendUnregister(context, it, token) }
    }

    /**
     * 배포자 방송이 보여 주는 지난 토큰, 없으면 null. NEW_ENDPOINT · MESSAGE 만 배포자가 아직 그 등록을 쥐고 있다는
     * 증거이고(UNREGISTERED · REGISTRATION_FAILED 는 이미 없어진 것), 지금 쓰는 토큰은 절대 지우지 않는다.
     */
    fun staleToken(action: String?, token: String?, current: String?): String? =
        token?.takeIf { it.isNotBlank() && it != current && (action == ACTION_NEW_ENDPOINT || action == ACTION_MESSAGE) }

    private fun sendUnregister(context: Context, distributor: String, token: String) {
        val intent = Intent(ACTION_UNREGISTER)
            .setPackage(distributor)
            .putExtra(EXTRA_TOKEN, token)
            .putExtra(EXTRA_APPLICATION, context.packageName)
            .putExtra(EXTRA_PI, identity(context))
        send(context, intent)
    }

    fun ack(context: Context, distributor: String, token: String, id: String) {
        send(context, Intent(ACTION_MESSAGE_ACK).setPackage(distributor).putExtra(EXTRA_TOKEN, token).putExtra(EXTRA_ID, id))
    }

    private fun identity(context: Context): PendingIntent =
        PendingIntent.getBroadcast(context, 0, Intent().setPackage(DUMMY_APP), PendingIntent.FLAG_IMMUTABLE)

    /**
     * API 34+ 는 보낸 쪽 신원을 함께 보내는 방송으로 (규격).
     * 막 설치하고 한 번도 열지 않은(또는 강제 종료된) 배포자는 '중지됨' 상태라 이 플래그 없이는 방송을 받지 못한다 —
     * 설정의 'ntfy 설치하기' 로 설치하고 바로 돌아와 켜면 이 경우다.
     */
    private fun send(context: Context, intent: Intent) {
        intent.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
        if (Build.VERSION.SDK_INT >= 34) {
            val options = BroadcastOptions.makeBasic().setShareIdentityEnabled(true)
            context.sendBroadcast(intent, null, options.toBundle())
        } else {
            context.sendBroadcast(intent)
        }
    }
}
