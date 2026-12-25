package com.emubox.app

import android.content.Context
import android.os.Build
import androidx.annotation.StringRes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.concurrent.TimeUnit

/** 匿名反馈中继请求：只发用户原文与结构化字段，Issue 正文由服务端统一组装。 */
data class FeedbackPayload(
    val kind: String,
    val title: String,
    val body: String,
    val entry: String = "",
    val section: String = "",
    val contact: String = "",
    val attachDevice: Boolean = false,
    val attachLogs: Boolean = false,
    val deviceModel: String = "",
    val soc: String = "",
    val androidRelease: String = "",
    val androidApi: Int = 0,
    val abis: String = "",
    val appVersion: String = "",
    val appVersionCode: Long = 0L,
    val logs: String = "",
    val requestId: String = "",
    val website: String = "",
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("kind", kind)
        put("title", title.trim())
        put("body", body.trim())
        if (entry.isNotBlank()) put("entry", entry.trim().take(200))
        if (section.isNotBlank()) put("section", section.trim().take(80))
        if (contact.isNotBlank()) put("contact", contact.trim().take(120))
        if (requestId.isNotBlank()) put("request_id", requestId)
        if (website.isNotEmpty()) put("website", website)
        if (attachDevice) {
            put("attach_device", true)
            if (deviceModel.isNotBlank()) put("device_model", deviceModel.take(80))
            if (soc.isNotBlank()) put("soc", soc.take(80))
            if (androidRelease.isNotBlank()) put("android_release", androidRelease.take(20))
            if (androidApi > 0) put("android_api", androidApi)
            if (abis.isNotBlank()) put("abis", abis.take(80))
            if (appVersion.isNotBlank()) put("app_version", appVersion.take(40))
            if (appVersionCode > 0) put("app_version_code", appVersionCode)
        }
        if (attachLogs && logs.isNotBlank()) {
            put("attach_logs", true)
            put("logs", logs.take(3000))
        }
    }
}

/** 反馈中继配置（仓库根目录 feedback.json）与 Ed25519 验签。 */
data class FeedbackConfig(val relayUrls: List<String>) {
    companion object {
        /** feedback.json 配置签名公钥（Ed25519 裸 32 字节 base64），私钥仅存 CI secret。 */
        const val SIGNING_PUBKEY_B64 = "OrnpFgk1MfxIfOVfMY4BKY0FU7WqvyNSlH35yFhLj4M="
        const val MAX_URLS = 5

        fun verifySignature(text: String?, signatureBase64: String?): Boolean {
            if (text.isNullOrBlank() || signatureBase64.isNullOrBlank()) return false
            return Accelerator.verifyEd25519Signature(
                text.toByteArray(Charsets.UTF_8),
                signatureBase64,
                SIGNING_PUBKEY_B64
            )
        }

        /** 必须含 relay_urls 字段的 JSON 数组；只接受 https 地址，最多 5 个。 */
        fun parse(text: String?): FeedbackConfig? {
            if (text.isNullOrBlank()) return null
            val obj = runCatching { JSONObject(text) }.getOrNull() ?: return null
            if (!obj.has("relay_urls")) return null
            val arr: JSONArray = obj.optJSONArray("relay_urls") ?: return null
            val urls = ArrayList<String>()
            for (i in 0 until arr.length()) {
                val raw = arr.optString(i, "")
                val endpoint = endpointFor(raw) ?: continue
                if (endpoint !in urls) urls.add(endpoint)
            }
            return FeedbackConfig(urls.take(MAX_URLS))
        }

        /** relay_urls 里填站点根地址或完整 /v1/feedback 地址都可以。 */
        fun endpointFor(base: String): String? {
            val s = base.trim().trimEnd('/')
            if (s.length > 300) return null
            val uri = runCatching { URI(s) }.getOrNull() ?: return null
            if (!uri.scheme.equals("https", ignoreCase = true)) return null
            if (uri.host.isNullOrBlank() || uri.userInfo != null || uri.rawQuery != null || uri.rawFragment != null) return null
            return if (s.endsWith("/v1/feedback")) s else "$s/v1/feedback"
        }
    }
}

/** 匿名反馈中继客户端：拉取并验签配置、按顺序尝试中继提交。 */
object FeedbackRelay {
    private const val SERVICE_BASE = "https://emubox-feedback.netlify.app"
    private const val CONFIG_URL = "$SERVICE_BASE/v1/config/feedback.json"
    private const val CONFIG_SIG_URL = "$SERVICE_BASE/v1/config/feedback.sig"

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val configClient = OkHttpClient.Builder()
        .connectTimeout(2_500, TimeUnit.MILLISECONDS)
        .readTimeout(3_500, TimeUnit.MILLISECONDS)
        .callTimeout(4_500, TimeUnit.MILLISECONDS)
        .build()
    private val submitClient = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .build()

    data class RelayResult(val ok: Boolean, val errorCode: String? = null, val httpCode: Int = 0)

    /** 先从中性服务拉配置与签名，验签失败或网络失败时回退安装包内置配置。 */
    suspend fun loadRelayUrls(context: Context): List<String> = withContext(Dispatchers.IO) {
        val localText = runCatching {
            context.assets.open("feedback.json").bufferedReader().use { it.readText() }
        }.getOrNull()
        val local = FeedbackConfig.parse(localText)?.relayUrls.orEmpty()
        fetchRemoteConfig() ?: local
    }

    internal fun fetchRemoteConfig(): List<String>? {
        val stamp = System.currentTimeMillis()
        val text = httpGet("$CONFIG_URL?x=$stamp") ?: return null
        val sig = httpGet("$CONFIG_SIG_URL?x=$stamp") ?: return null
        if (!FeedbackConfig.verifySignature(text, sig)) return null
        return FeedbackConfig.parse(text)?.relayUrls
    }

    private fun httpGet(url: String): String? = try {
        configClient.newCall(Request.Builder().url(url).header("Accept", "*/*").get().build()).execute().use { resp ->
            if (!resp.isSuccessful) null else resp.body?.string()
        }
    } catch (_: Exception) {
        null
    }

    /** 依次尝试 relay_urls；4xx 校验错误不换中继重试，429/5xx/网络失败会尝试下一个。 */
    suspend fun submit(urls: List<String>, payload: FeedbackPayload): RelayResult = withContext(Dispatchers.IO) {
        if (urls.isEmpty()) return@withContext RelayResult(false, "no_relay")
        val json = payload.toJson().toString()
        var last = RelayResult(false, "no_relay")
        for (base in urls) {
            val endpoint = FeedbackConfig.endpointFor(base) ?: continue
            val request = Request.Builder()
                .url(endpoint)
                .header("Accept", "application/json")
                .post(json.toRequestBody(jsonMedia))
                .build()
            try {
                submitClient.newCall(request).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    val obj = runCatching { JSONObject(body) }.getOrNull()
                    if (resp.isSuccessful && obj?.optBoolean("ok") == true) {
                        return@withContext RelayResult(true, null, resp.code)
                    }
                    val code = obj?.optString("error")?.takeIf { it.isNotBlank() } ?: "http_${resp.code}"
                    last = RelayResult(false, code, resp.code)
                    if (resp.code in 400..499 && resp.code != 429) return@withContext last
                }
            } catch (_: Exception) {
                last = RelayResult(false, "network", 0)
            }
        }
        last
    }

    fun failureMessage(context: Context, result: RelayResult): String {
        @StringRes val res: Int = when (result.errorCode) {
            "invalid_kind", "invalid_payload", "invalid_json" -> R.string.feedback_err_invalid
            "title_required" -> R.string.feedback_err_title
            "body_too_short" -> R.string.feedback_err_body_short
            "body_too_long", "payload_too_large", "logs_too_long" -> R.string.feedback_err_too_long
            "rejected" -> R.string.feedback_err_rejected
            "json_required" -> R.string.feedback_err_format
            "relay_not_configured", "no_relay" -> R.string.feedback_err_unavailable
            "upstream_unreachable", "upstream_error", "network" -> R.string.feedback_err_server
            "upstream_rate_limited", "rate_limited" -> R.string.feedback_err_rate
            else -> when (result.httpCode) {
                413 -> R.string.feedback_err_too_long
                429 -> R.string.feedback_err_rate
                400 -> R.string.feedback_err_invalid
                503 -> R.string.feedback_err_server
                else -> R.string.feedback_err_failed
            }
        }
        return appStringFor(context, SettingsManager.getAppLanguage(), res)
    }

    /** 组装匿名中继请求；设备信息、日志只在用户勾选时附带。 */
    fun buildPayload(
        type: FeedbackManager.Type,
        title: String,
        detail: String,
        relatedEntry: String?,
        relatedSection: String?,
        attachDevice: Boolean,
        attachLogs: Boolean,
        requestId: String,
        context: Context,
    ): FeedbackPayload {
        val kind = when (type) {
            FeedbackManager.Type.BUG -> "bug"
            FeedbackManager.Type.SUBMIT -> "submit"
            FeedbackManager.Type.DATA -> "data"
            FeedbackManager.Type.FEATURE -> "feature"
        }
        val versionCode = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
        }.getOrDefault(0L)
        val logs = if (attachLogs) LogCollector.recent(context).orEmpty().take(3000) else ""
        return FeedbackPayload(
            kind = kind,
            title = title.trim(),
            body = detail.trim(),
            entry = relatedEntry.orEmpty(),
            section = relatedSection.orEmpty(),
            attachDevice = attachDevice,
            attachLogs = attachLogs,
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            soc = "${Build.HARDWARE} (${Build.BOARD})",
            androidRelease = Build.VERSION.RELEASE.orEmpty(),
            androidApi = Build.VERSION.SDK_INT,
            abis = Build.SUPPORTED_ABIS?.joinToString(",")?.take(80).orEmpty(),
            appVersion = UpdateManager.currentVersionName(context),
            appVersionCode = versionCode,
            logs = logs,
            requestId = requestId,
            website = "",
        )
    }
}