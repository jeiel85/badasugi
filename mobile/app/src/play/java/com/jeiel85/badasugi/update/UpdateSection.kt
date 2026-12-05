package com.jeiel85.badasugi.update

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.jeiel85.badasugi.BuildConfig
import com.jeiel85.badasugi.ui.Gap
import com.jeiel85.badasugi.ui.SecondaryButton
import com.jeiel85.badasugi.ui.theme.bd

/** Play 판: 업데이트는 Play 스토어가 한다 — 앱 안에서 APK 를 받지 않는다 */
@Composable
fun UpdateSection() {
    val context = LocalContext.current
    Text("지금 버전 ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodyMedium)
    Text("업데이트는 Play 스토어에서 받아요", style = MaterialTheme.typography.bodySmall, color = bd.muted)
    Gap(10.dp)
    SecondaryButton("Play 스토어 열기", {
        val pkg = context.packageName
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    })
}
