package com.emubox.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast

/**
 * 反馈 / 提交收录通道。
 *
 * 优先走匿名中继（FeedbackRelay）；复制、系统分享与 GitHub Issue 预填页作为兜底——
 * 国内安卓玩家大多没有 GitHub 账号，复制后发 B 站/群也一样能到。
 * 绝不把 GitHub token 打进 APK（反编译即泄露仓库写权限）。
 */
object FeedbackManager {

    const val ISSUES_NEW_URL = "https://github.com/mihsian77/Emubox/issues/new"

    enum class Type(val labelEn: String, val labelZh: String) {
        BUG("Bug", "Bug 反馈"),
        SUBMIT("Recommend a project", "新项目推荐"),
        DATA("Data correction", "数据纠错"),
        FEATURE("Feature request", "功能建议");
    }

    /** 组装反馈正文：类型/标题/详情 + 自动附带的设备信息/最近日志 + 条目上下文 */
    fun buildBody(
        type: Type,
        detail: String,
        relatedEntry: String?,
        relatedSection: String?,
        attachDevice: Boolean,
        attachLogs: Boolean,
        context: Context
    ): String = buildString {
        appendLine("### 类型")
        appendLine(type.labelZh)
        appendLine()
        appendLine("### 详情")
        appendLine(detail.ifBlank { "（待补充）" })
        if (!relatedEntry.isNullOrBlank() || !relatedSection.isNullOrBlank()) {
            appendLine()
            appendLine("### 相关条目")
            if (!relatedEntry.isNullOrBlank()) appendLine("- 条目：$relatedEntry")
            if (!relatedSection.isNullOrBlank()) appendLine("- 分区：$relatedSection")
        }
        if (attachDevice) {
            appendLine()
            appendLine("### 设备信息（自动附带）")
            appendLine("- 机型：${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("- Android：${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("- App：${UpdateManager.currentVersionName(context)}")
            appendLine("- SoC/平台：${Build.HARDWARE} (${Build.BOARD})")
        }
        if (attachLogs) {
            LogCollector.recent(context)?.let { log ->
                appendLine()
                appendLine("### 最近日志（自动附带）")
                appendLine("```")
                appendLine(log)
                appendLine("```")
            }
        }
    }

    fun buildIssueUrl(title: String, body: String): String {
        val t = Uri.encode(title)
        val b = Uri.encode(body)
        return "$ISSUES_NEW_URL?title=$t&body=$b"
    }

    /** 在浏览器打开 Issue 预填页；失败（无浏览器等）时返回 false，调用方提示复制兜底 */
    fun openInBrowser(context: Context, title: String, body: String): Boolean = try {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(buildIssueUrl(title, body)))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        true
    } catch (_: Exception) {
        false
    }

    fun copyToClipboard(context: Context, title: String, body: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(title, "$title\n\n$body"))
    }

    fun toastCopied(context: Context) {
        Toast.makeText(context, appStringFor(context, SettingsManager.getAppLanguage(), R.string.feedback_copied), Toast.LENGTH_LONG).show()
    }

    fun toastSubmitted(context: Context) {
        Toast.makeText(context, appStringFor(context, SettingsManager.getAppLanguage(), R.string.feedback_submitted), Toast.LENGTH_LONG).show()
    }

    /** 调起系统分享面板；失败时返回 false，由调用方走复制兜底。 */
    fun shareText(context: Context, title: String, body: String): Boolean = try {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, title)
            putExtra(Intent.EXTRA_TEXT, "$title\n\n$body")
        }
        val chooser = Intent.createChooser(send, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(chooser)
        true
    } catch (_: Exception) {
        false
    }
}
