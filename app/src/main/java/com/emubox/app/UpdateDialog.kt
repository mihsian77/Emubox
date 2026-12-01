package com.emubox.app

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * 发现新版本的更新弹窗（11-16 方案 4.3）。
 *
 * - 更新日志只放 3–5 条摘要，完整日志走链接（release notes 又长又中英混杂，全铺开劝退）
 * - 在线下载：走 DownloadsManager（MirrorHub 加速 + 进度通知），sha256 由下载层校验
 * - 官网下载：跳发布仓 app-latest tag 页，一步看到资产列表
 * - 强制更新（versionCode < minSupported）才锁「以后再说」，正常版本永远允许跳过
 */
@Composable
fun UpdateDialog(
    info: UpdateManager.AppUpdateInfo,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val forced = UpdateManager.currentVersionCode(context) < info.minSupported

    AlertDialog(
        onDismissRequest = { if (!forced) onDismiss() },
        title = { Text(appString(R.string.update_available_title, info.versionName)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                val sizeMb = if (info.size > 0) "%.1f MB".format(info.size / 1e6) else null
                Text(
                    appString(R.string.update_current_line, UpdateManager.currentVersionName(context), sizeMb ?: "—"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (info.notes.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        appString(R.string.update_notes_title),
                        style = MaterialTheme.typography.titleSmall
                    )
                    Spacer(Modifier.height(4.dp))
                    info.notes.take(5).forEach { note ->
                        Text(
                            "· ${note.text}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                TextButton(
                    onClick = {
                        runCatching {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(info.fullNotesUrl))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    }
                ) {
                    Text(appString(R.string.update_full_notes))
                }
                if (forced) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        appString(R.string.update_forced_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        scope.launch {
                            val apkName = info.apkUrl.substringAfterLast('/').substringBefore('?')
                                .ifBlank { "EmuBox-${info.versionName}.apk" }
                            downloadAppUpdateApk(context, info.apkUrl, apkName, info.sha256)
                        }
                        onDismiss()
                    },
                    enabled = info.apkUrl.isNotBlank(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(appString(R.string.update_download_now), maxLines = 1)
                }
                OutlinedButton(
                    onClick = {
                        val web = info.fullNotesUrl.ifBlank { UpdateManager.FALLBACK_WEB_URL }
                        runCatching {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(web))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                        onDismiss()
                    },
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(appString(R.string.update_web_download), maxLines = 1)
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !forced
            ) {
                Text(appString(R.string.update_later))
            }
        },
        shape = RoundedCornerShape(20.dp),
        containerColor = MaterialTheme.colorScheme.surface
    )
}
