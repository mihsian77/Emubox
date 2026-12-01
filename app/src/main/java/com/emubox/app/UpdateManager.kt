package com.emubox.app

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject

/**
 * App 自动推送更新（D-32 / 11-16 方案四章）。
 *
 * 数据源是独立发布仓 mihsian77/Emubox-releases 的 version.json 静态文件，
 * 不走 GitHub API（匿名 60 次/小时会被限流）。拉取走 MirrorHub 加速节点
 * （Accelerator.rewriteUrl，失败回落直连），检查失败一律静默。
 *
 * 发布纪律（D-01 / D-32）：只发 pre 构建到发布仓；正式版 release 等明确指令。
 * 因此当前默认通道是 pre，stable 首发后由设置项切回。
 */
object UpdateManager {

    private const val TAG = "UpdateManager"

    /** 发布仓根目录的 version.json，走 raw 直链（jsdelivr 亦可加速） */
    const val VERSION_JSON_URL =
        "https://raw.githubusercontent.com/mihsian77/Emubox-releases/main/version.json"

    /** 「官网下载」跳发布仓 app-latest release tag 页：一步看到资产列表与历史版本 */
    const val FALLBACK_WEB_URL =
        "https://github.com/mihsian77/Emubox-releases/releases/tag/app-latest"

    private const val PREFS = "update_manager"
    private const val KEY_LAST_AUTO_CHECK = "last_auto_check_ms"
    private const val KEY_CHANNEL = "update_channel"

    /** 自动检查节流：6 小时内不重复 */
    private const val AUTO_CHECK_INTERVAL_MS = 6L * 60 * 60 * 1000

    data class AppUpdateInfo(
        val channel: String,
        val versionCode: Long,
        val versionName: String,
        val publishedAt: String,
        val minSupported: Long,
        val size: Long,
        val sha256: String,
        val apkUrl: String,
        val notes: List<Note>,
        val fullNotesUrl: String
    ) {
        data class Note(val type: String, val text: String)
    }

    sealed class CheckResult {
        data class Available(val info: AppUpdateInfo, val forced: Boolean) : CheckResult()
        data object UpToDate : CheckResult()
        data object Error : CheckResult()
    }

    fun currentVersionCode(context: Context): Long = try {
        val pm = context.packageManager
        val info = pm.getPackageInfo(context.packageName, 0)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }
    } catch (_: PackageManager.NameNotFoundException) {
        0L
    }

    fun currentVersionName(context: Context): String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "unknown"
    } catch (_: PackageManager.NameNotFoundException) {
        "unknown"
    }

    /** 独立轻量 client：version.json 是几 KB 静态文件，不占 NetworkUtils 的 releases 缓存通道 */
    private val client: okhttp3.OkHttpClient by lazy {
        okhttp3.OkHttpClient.Builder()
            .connectTimeout(6, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(6, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    /** 更新通道：pre（默认）/ stable。当前全系 pre 构建，stable 首发后可切 */
    fun getChannel(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_CHANNEL, "pre") ?: "pre"

    fun setChannel(context: Context, channel: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_CHANNEL, channel).apply()
    }

    /** 冷启动自动检查的节流判断；手动检查不受限 */
    fun shouldAutoCheck(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val last = prefs.getLong(KEY_LAST_AUTO_CHECK, 0L)
        return System.currentTimeMillis() - last > AUTO_CHECK_INTERVAL_MS
    }

    private fun markAutoChecked(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putLong(KEY_LAST_AUTO_CHECK, System.currentTimeMillis()).apply()
    }

    /**
     * 检查更新。manual=false 时先做 6 小时节流。
     * 任何网络/解析失败都返回 [CheckResult.Error]，调用方静默处理（自动检查）或轻提示（手动）。
     */
    suspend fun check(context: Context, manual: Boolean): CheckResult = withContext(Dispatchers.IO) {
        if (!manual && !shouldAutoCheck(context)) return@withContext CheckResult.UpToDate
        if (!manual) markAutoChecked(context)
        try {
            val request = Request.Builder()
                .url(Accelerator.rewriteUrl(VERSION_JSON_URL))
                .build()
            val body = client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext CheckResult.Error
                resp.body?.string() ?: return@withContext CheckResult.Error
            }
            val root = JSONObject(body)
            val channel = getChannel(context)
            val node = root.optJSONObject(channel) ?: return@withContext CheckResult.UpToDate
            val info = parseInfo(channel, node)
            val current = currentVersionCode(context)
            if (info.versionCode > current) {
                CheckResult.Available(info, forced = current < info.minSupported)
            } else {
                CheckResult.UpToDate
            }
        } catch (t: Throwable) {
            Log.w(TAG, "update check failed: ${t.message}")
            CheckResult.Error
        }
    }

    private fun parseInfo(channel: String, node: JSONObject): AppUpdateInfo {
        val notes = mutableListOf<AppUpdateInfo.Note>()
        val arr = node.optJSONArray("notes")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val n = arr.optJSONObject(i) ?: continue
                notes.add(
                    AppUpdateInfo.Note(
                        type = n.optString("type", "data"),
                        text = n.optString("text", "")
                    )
                )
            }
        }
        return AppUpdateInfo(
            channel = channel,
            versionCode = node.optLong("versionCode", 0L),
            versionName = node.optString("versionName", ""),
            publishedAt = node.optString("publishedAt", ""),
            minSupported = node.optLong("minSupported", 0L),
            size = node.optLong("size", 0L),
            sha256 = node.optString("sha256", ""),
            apkUrl = node.optString("apk", ""),
            notes = notes,
            fullNotesUrl = node.optString("fullNotes", FALLBACK_WEB_URL)
        )
    }
}
