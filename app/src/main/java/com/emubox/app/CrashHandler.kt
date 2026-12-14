package com.emubox.app

import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 崩溃兜底（D-80 三小件之一）：未捕获异常落盘一份 crash-时间戳.log，
 * 用户拿文件就能报障；反馈表单的「附带最近日志」读的就是这里。
 *
 * 之前无人接 uncaughtException，闪退后用户手里没有任何证据。
 * 这里只做落盘一件事，落完交还原 handler：
 * 1. filesDir/logs/ 写 crash-<时间戳>-p<pid>.log（私有兜底，必成功）
 * 2. 同目录 crash-latest.log 快照（反馈表单优先读这份）
 * 3. 复用 LogExporter 链路再存一份到用户可见目录（失败不拦路）
 */
object CrashHandler {

    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { writeCrashLog(app, t, e) }
            if (previous != null) {
                previous.uncaughtException(t, e)
            } else {
                android.os.Process.killProcess(android.os.Process.myPid())
                kotlin.system.exitProcess(10)
            }
        }
    }

    private fun writeCrashLog(context: Context, thread: Thread, error: Throwable) {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val content = buildString {
            appendLine("EmuBox crash log  $stamp")
            appendLine("thread=${thread.name}  pid=${android.os.Process.myPid()}")
            appendLine("device=${Build.MANUFACTURER} ${Build.MODEL}  android=${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("app=${runCatching { UpdateManager.currentVersionName(context) }.getOrNull() ?: "?"}")
            appendLine()
            val sw = java.io.StringWriter()
            error.printStackTrace(java.io.PrintWriter(sw))
            appendLine(sw.toString())
        }
        val dir = File(context.filesDir, "logs")
        if (!dir.exists()) dir.mkdirs()
        File(dir, "crash-$stamp-p${android.os.Process.myPid()}.log").writeText(content)
        File(dir, "crash-latest.log").writeText(content)
        // 用户可见目录再存一份（LogExporter 自带 SAF/公共目录/私有目录三级回退）
        runCatching { LogExporter.save(context, "crash", content) }
    }
}

/**
 * 反馈表单「附带最近日志」的数据源（D-80 三小件之一）：
 * 取 logs 目录下最新的 .log（崩溃记录或驱动实测导出），截断后随反馈带走。
 */
object LogCollector {

    private const val MAX_CHARS = 3000

    fun recent(context: Context): String? {
        val dirs = listOfNotNull(
            File(context.filesDir, "logs"),
            context.getExternalFilesDir(null)?.let { File(it, "logs") }
        )
        val newest = dirs
            .flatMap { dir -> dir.listFiles()?.filter { it.isFile && it.name.endsWith(".log") } ?: emptyList() }
            .maxByOrNull { it.lastModified() } ?: return null
        val text = runCatching { newest.readText() }.getOrNull()?.takeIf { it.isNotBlank() } ?: return null
        val body = if (text.length > MAX_CHARS) {
            "……（截断，全文 ${text.length} 字符）\n" + text.takeLast(MAX_CHARS)
        } else {
            text
        }
        return "文件：${newest.name}\n$body"
    }
}
