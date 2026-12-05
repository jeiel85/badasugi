package com.jeiel85.badasugi.update

import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.jeiel85.badasugi.BuildConfig
import com.jeiel85.badasugi.container
import com.jeiel85.badasugi.ui.Gap
import com.jeiel85.badasugi.ui.HGap
import com.jeiel85.badasugi.ui.PrimaryButton
import com.jeiel85.badasugi.ui.ProgressLine
import com.jeiel85.badasugi.ui.SecondaryButton
import com.jeiel85.badasugi.ui.fmtBytes
import com.jeiel85.badasugi.ui.theme.bd
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException

private sealed interface UpdateUi {
    data object Idle : UpdateUi
    data object Checking : UpdateUi
    data object Latest : UpdateUi
    data class Found(val info: UpdateInfo) : UpdateUi
    data class Downloading(val info: UpdateInfo, val pct: Int) : UpdateUi
    data class Ready(val info: UpdateInfo, val apk: File) : UpdateUi
    data class Error(val message: String) : UpdateUi
}

/** GitHub 판: 새 버전 확인 → 받기(SHA-256 확인) → 설치 */
@Composable
fun UpdateSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val updater = remember { GithubUpdater(context.container.http) }
    var ui by remember { mutableStateOf<UpdateUi>(UpdateUi.Idle) }
    var job by remember { mutableStateOf<Job?>(null) }

    fun check() {
        ui = UpdateUi.Checking
        job = scope.launch {
            ui = try {
                updater.check()?.let { UpdateUi.Found(it) } ?: UpdateUi.Latest
            } catch (e: IOException) {
                UpdateUi.Error(e.message ?: "업데이트를 확인하지 못했어요 — 인터넷 연결을 봐 주세요")
            } catch (e: org.json.JSONException) {
                UpdateUi.Error("업데이트 정보를 읽지 못했어요")
            }
        }
    }

    fun download(info: UpdateInfo) {
        ui = UpdateUi.Downloading(info, 0)
        job = scope.launch {
            ui = try {
                var last = -1
                val apk = updater.download(context, info) { done, total ->
                    val p = if (total > 0) (done * 100 / total).toInt() else 0
                    if (p != last) { last = p; ui = UpdateUi.Downloading(info, p) }
                }
                UpdateUi.Ready(info, apk)
            } catch (e: IOException) {
                UpdateUi.Error(e.message ?: "업데이트를 받지 못했어요")
            }
        }
    }

    Text("지금 버전 ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodyMedium)
    Text("GitHub 에 올라온 새 버전을 받아 설치해요", style = MaterialTheme.typography.bodySmall, color = bd.muted)
    Gap(10.dp)
    when (val s = ui) {
        UpdateUi.Idle -> SecondaryButton("새 버전 확인", ::check)
        UpdateUi.Checking -> ProgressLine(null)
        UpdateUi.Latest -> {
            Text("최신 버전이에요", style = MaterialTheme.typography.bodySmall, color = bd.ok)
            Gap(6.dp)
            SecondaryButton("다시 확인", ::check)
        }
        is UpdateUi.Found -> {
            Text("${s.info.version} 이 나왔어요 · ${fmtBytes(s.info.size)}", style = MaterialTheme.typography.bodyMedium, color = bd.accent)
            if (s.info.notes.isNotBlank()) {
                Gap(4.dp)
                Text(s.info.notes.take(400), style = MaterialTheme.typography.bodySmall, color = bd.text2)
            }
            Gap(8.dp)
            if (s.info.sha256.length == 64) {
                PrimaryButton("받기", { download(s.info) })
            } else {
                Text("이 릴리스에는 확인할 정보(SHA-256)가 없어 받지 않아요", style = MaterialTheme.typography.bodySmall, color = bd.warn)
            }
        }
        is UpdateUi.Downloading -> {
            Text("받는 중 ${s.pct}%", style = MaterialTheme.typography.bodySmall, color = bd.accent)
            Gap(6.dp)
            ProgressLine(s.pct)
            Gap(6.dp)
            SecondaryButton("그만 받기", { job?.cancel(); ui = UpdateUi.Found(s.info) })
        }
        is UpdateUi.Ready -> {
            Text("${s.info.version} 을 받았어요", style = MaterialTheme.typography.bodyMedium)
            Gap(8.dp)
            if (GithubUpdater.canInstall(context)) {
                PrimaryButton("설치하기", { GithubUpdater.install(context, s.apk) })
            } else {
                Text("설치하려면 이 앱이 앱을 설치하도록 허용해 주세요", style = MaterialTheme.typography.bodySmall, color = bd.text2)
                Gap(6.dp)
                Row {
                    SecondaryButton("허용하러 가기", { GithubUpdater.openInstallPermission(context) })
                    HGap(8.dp)
                    PrimaryButton("설치하기", { if (GithubUpdater.canInstall(context)) GithubUpdater.install(context, s.apk) })
                }
            }
        }
        is UpdateUi.Error -> {
            Text(s.message, style = MaterialTheme.typography.bodySmall, color = bd.rec)
            Gap(6.dp)
            SecondaryButton("다시 확인", ::check)
        }
    }
}
