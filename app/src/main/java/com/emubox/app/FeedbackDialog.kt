package com.emubox.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * 反馈 / 提交收录表单。
 *
 * 主路径 = 匿名中继提交（无需 GitHub 账号）；复制、系统分享与 GitHub 预填页作为兜底。
 * 三处入口共用本表单：设置页「反馈与建议」「提交收录」、条目详情页「报告问题」「提交收录」。
 */
@Composable
fun FeedbackDialog(
    mode: FeedbackManager.Type,
    relatedEntry: String? = null,
    relatedSection: String? = null,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var title by remember { mutableStateOf("") }
    var detail by remember { mutableStateOf("") }
    var attachDevice by remember { mutableStateOf(true) }
    var attachLogs by remember { mutableStateOf(false) }

    // 新项目推荐/数据纠错/报告问题：类型由入口锁定；反馈入口允许切换
    var type by remember { mutableStateOf(mode) }

    var relayUrls by remember { mutableStateOf<List<String>?>(null) }
    var submitting by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var requestId by remember { mutableStateOf(UUID.randomUUID().toString()) }

    LaunchedEffect(Unit) {
        relayUrls = FeedbackRelay.loadRelayUrls(context)
    }

    fun str(id: Int): String = appStringFor(context, SettingsManager.getAppLanguage(), id)

    fun localBody(): String = FeedbackManager.buildBody(
        type = type,
        detail = detail,
        relatedEntry = relatedEntry,
        relatedSection = relatedSection,
        attachDevice = attachDevice,
        attachLogs = attachLogs,
        context = context
    )

    fun copyFallback() {
        FeedbackManager.copyToClipboard(context, title, localBody())
        FeedbackManager.toastCopied(context)
        onDismiss()
    }

    fun shareFallback() {
        if (!FeedbackManager.shareText(context, title, localBody())) copyFallback() else onDismiss()
    }

    fun githubFallback() {
        if (!FeedbackManager.openInBrowser(context, title, localBody())) copyFallback() else onDismiss()
    }

    val relayReady = relayUrls?.isNotEmpty() == true
    val statusMessage = when {
        submitting -> appString(R.string.feedback_submitting)
        relayUrls == null -> appString(R.string.feedback_config_loading)
        errorMessage != null -> errorMessage
        !relayReady -> str(R.string.feedback_channel_unavailable)
        else -> null
    }
    val statusIsError = errorMessage != null || (relayUrls != null && !relayReady)

    AlertDialog(
        onDismissRequest = { if (!submitting) onDismiss() },
        title = {
            Text(
                when (mode) {
                    FeedbackManager.Type.SUBMIT -> appString(R.string.submit_entry)
                    FeedbackManager.Type.BUG -> appString(R.string.report_issue)
                    else -> appString(R.string.feedback_entry)
                }
            )
        },
        text = {
            FeedbackFormFields(
                mode = mode,
                relatedEntry = relatedEntry,
                relatedSection = relatedSection,
                title = title,
                onTitleChange = { title = it; errorMessage = null },
                detail = detail,
                onDetailChange = { detail = it; errorMessage = null },
                type = type,
                onTypeChange = { type = it },
                attachDevice = attachDevice,
                onAttachDeviceChange = { attachDevice = it },
                attachLogs = attachLogs,
                onAttachLogsChange = { attachLogs = it },
                statusMessage = statusMessage,
                statusIsError = statusIsError
            )
        },
        confirmButton = {
            Row {
                Button(
                    onClick = {
                        val urls = relayUrls.orEmpty()
                        if (title.isBlank()) {
                            errorMessage = str(R.string.feedback_err_title)
                        } else if (detail.trim().length < 5) {
                            errorMessage = str(R.string.feedback_err_body_short)
                        } else if (urls.isEmpty()) {
                            errorMessage = str(R.string.feedback_channel_unavailable)
                        } else {
                            submitting = true
                            errorMessage = null
                            scope.launch {
                                val payload = FeedbackRelay.buildPayload(
                                    type = type,
                                    title = title,
                                    detail = detail,
                                    relatedEntry = relatedEntry,
                                    relatedSection = relatedSection,
                                    attachDevice = attachDevice,
                                    attachLogs = attachLogs,
                                    requestId = requestId,
                                    context = context
                                )
                                val result = FeedbackRelay.submit(urls, payload)
                                submitting = false
                                if (result.ok) {
                                    FeedbackManager.toastSubmitted(context)
                                    onDismiss()
                                } else {
                                    errorMessage = FeedbackRelay.failureMessage(context, result)
                                }
                            }
                        }
                    },
                    enabled = !submitting && title.isNotBlank() && detail.trim().length >= 5 && relayReady,
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(appString(if (submitting) R.string.feedback_submitting else R.string.feedback_anonymous_submit))
                }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(
                    onClick = { copyFallback() },
                    enabled = !submitting,
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(appString(R.string.feedback_copy))
                }
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { shareFallback() }, enabled = !submitting) {
                    Text(appString(R.string.feedback_share))
                }
                TextButton(onClick = { githubFallback() }, enabled = !submitting) {
                    Text(appString(R.string.feedback_github))
                }
                TextButton(onClick = onDismiss, enabled = !submitting) {
                    Text(appString(R.string.close))
                }
            }
        },
        shape = RoundedCornerShape(20.dp),
        containerColor = MaterialTheme.colorScheme.surface
    )
}

/** 反馈类型 → 标签资源 id（不能把 appString 放进普通 lambda，那里不是 Composable 上下文） */
private fun FeedbackManager.Type.labelRes(): Int = when (this) {
    FeedbackManager.Type.BUG -> R.string.feedback_type_bug
    FeedbackManager.Type.SUBMIT -> R.string.feedback_type_submit
    FeedbackManager.Type.DATA -> R.string.feedback_type_data
    FeedbackManager.Type.FEATURE -> R.string.feedback_type_feature
}

/**
 * 表单字段区（类型/上下文/标题/详情/两个开关）。
 * 从 FeedbackDialog 抽出：渲染测试直接画这一层——
 * AlertDialog 弹窗里放 OutlinedTextField 在 Robolectric 下无限重组（二分实测定位），
 * 内容层在 Activity 窗口渲染则正常，且词条/版式正是要验的部分。
 */
@Composable
internal fun FeedbackFormFields(
    mode: FeedbackManager.Type,
    relatedEntry: String?,
    relatedSection: String?,
    title: String,
    onTitleChange: (String) -> Unit,
    detail: String,
    onDetailChange: (String) -> Unit,
    type: FeedbackManager.Type,
    onTypeChange: (FeedbackManager.Type) -> Unit,
    attachDevice: Boolean,
    onAttachDeviceChange: (Boolean) -> Unit,
    attachLogs: Boolean,
    onAttachLogsChange: (Boolean) -> Unit,
    statusMessage: String? = null,
    statusIsError: Boolean = false,
) {
    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
        if (mode == FeedbackManager.Type.FEATURE && relatedEntry == null) {
            // 通用反馈：类型可选；锁定类型的入口不显示选择器
            Text(
                appString(R.string.feedback_type_label),
                style = MaterialTheme.typography.labelMedium
            )
            Row {
                FeedbackManager.Type.entries.forEach { t ->
                    TextButton(onClick = { onTypeChange(t) }) {
                        Text(
                            appString(t.labelRes()),
                            color = if (type == t) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        } else {
            Text(
                "${appString(R.string.feedback_type_label)}：${appString(type.labelRes())}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (!relatedEntry.isNullOrBlank() || !relatedSection.isNullOrBlank()) {
            Spacer(Modifier.height(4.dp))
            val ctxText = listOfNotNull(
                relatedEntry?.let { appString(R.string.feedback_related_entry, it) },
                relatedSection?.let { appString(R.string.feedback_related_section, it) }
            ).joinToString(" · ")
            Text(
                ctxText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = title,
            onValueChange = onTitleChange,
            modifier = Modifier.fillMaxWidth(),
            label = { Text(appString(R.string.feedback_title_label)) },
            singleLine = true
        )
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = detail,
            onValueChange = onDetailChange,
            modifier = Modifier
                .fillMaxWidth()
                .height(120.dp),
            label = { Text(appString(R.string.feedback_detail_label)) },
            placeholder = { Text(appString(R.string.feedback_detail_hint)) }
        )
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = attachDevice, onCheckedChange = onAttachDeviceChange)
            Spacer(Modifier.width(6.dp))
            Text(
                appString(R.string.feedback_device_attach),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = attachLogs, onCheckedChange = onAttachLogsChange)
            Spacer(Modifier.width(6.dp))
            Text(
                appString(R.string.feedback_logs_attach),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (statusMessage != null) {
            Spacer(Modifier.height(6.dp))
            Text(
                statusMessage,
                style = MaterialTheme.typography.bodySmall,
                color = if (statusIsError) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}