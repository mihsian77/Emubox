package com.emubox.app

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

private const val PREFS_NAME = "emu_hub_prefs"
private const val KEY_COMPLETED_DOWNLOADS = "completed_downloads"
private const val KEY_ACTIVE_DOWNLOADS = "active_downloads"
private const val ACTIVE_PERSIST_INTERVAL_MS = 1_000L

/**
 * 活动下载表的键。
 *
 * 文件名只在同一子目录内唯一：两个驱动可以都叫 libvulkan.so，分别落在
 * Drivers/Turnip 和 Drivers/Adreno 下。以前整张表拿 fileName 当键，后启动的
 * 那个会顶掉前一个的整条记录——前者的进度回写到后者身上，前者下载完成时
 * 又把后者的记录删掉，「下的是 A、下载库里记成 B、B 的进度归零」全从这里来。
 *
 * subPath 直接用 '/' 拼，等于磁盘相对路径，好读好查；fileName 已经在
 * sanitizeFileName 里剥掉 '/',所以拼接与还原都无歧义。
 */
fun activeDownloadKey(fileName: String, subPath: String): String {
    val dir = subPath.trim('/')
    return if (dir.isBlank()) fileName else "$dir/$fileName"
}

enum class DownloadStatus {
    CONNECTING,
    DOWNLOADING,
    PAUSED,
    CANCELLING
}

object DownloadsManager {
    data class ActiveDownload(
        val fileName: String,
        val progress: Int,
        val totalBytes: Long,
        val downloadedBytes: Long,
        val status: DownloadStatus = DownloadStatus.CONNECTING,
        val url: String = "",
        val outputUri: String = "",
        val usesMediaStore: Boolean = false,
        val speedBytesPerSec: Long = 0L,
        val subPath: String = "",
        /** 最近一次失败的 HTTP 码/异常，UI 展示便于定位下载失败根因 */
        val lastError: String? = null,
        /** 未加速的原始下载地址，用于解析项目归属（url 可能已被改写成代理域名） */
        val sourceUrl: String = "",
        /**
         * 首段响应的 ETag（原样保存，含引号）。续传时作为 If-Range 发给服务器，
         * 并用于比对"这一轮拿到的还是不是同一份文件"。
         * 断点续传会换加速节点，而不同节点的缓存可能是两个版本的同名资产——
         * 没有这个字段时，旧版前段 + 新版后段会被拼成一个"下载完成"的坏文件。
         */
        val etag: String = "",
        /** 首段响应的 Last-Modified，无 ETag 时作为 If-Range 的退路 */
        val lastModified: String = ""
    ) {
        /** 解析项目归属时优先用未加速的直链 */
        val originUrl: String get() = sourceUrl.ifBlank { url }

        /** 活动下载表的键，见 [activeDownloadKey] */
        val key: String get() = activeDownloadKey(fileName, subPath)

        fun toJson(): JSONObject = JSONObject().apply {
            put("fileName", fileName)
            put("progress", progress)
            put("totalBytes", totalBytes)
            put("downloadedBytes", downloadedBytes)
            put("status", status.name)
            put("url", url)
            put("outputUri", outputUri)
            put("usesMediaStore", usesMediaStore)
            put("speedBytesPerSec", speedBytesPerSec)
            put("subPath", subPath)
            put("lastError", lastError)
            put("sourceUrl", sourceUrl)
            put("etag", etag)
            put("lastModified", lastModified)
        }

        companion object {
            fun fromJson(json: JSONObject): ActiveDownload? {
                val fileName = json.optString("fileName")
                val url = json.optString("url")
                val outputUri = json.optString("outputUri")
                if (fileName.isBlank() || url.isBlank() || outputUri.isBlank()) return null

                val totalBytes = json.optLong("totalBytes", 0L).coerceAtLeast(0L)
                val downloadedBytes = json.optLong("downloadedBytes", 0L).coerceAtLeast(0L)
                val progress = if (totalBytes > 0L) {
                    ((downloadedBytes.toDouble() / totalBytes) * 100).toInt().coerceIn(0, 100)
                } else {
                    json.optInt("progress", 0).coerceIn(0, 100)
                }

                // No HTTP stream survives process death. Anything restored is therefore paused,
                // even if the last persisted in-memory state was CONNECTING/DOWNLOADING.
                return ActiveDownload(
                    fileName = fileName,
                    progress = progress,
                    totalBytes = totalBytes,
                    downloadedBytes = downloadedBytes,
                    status = DownloadStatus.PAUSED,
                    url = url,
                    outputUri = outputUri,
                    usesMediaStore = json.optBoolean("usesMediaStore", false),
                    speedBytesPerSec = 0L,
                    subPath = json.optString("subPath", ""),
                    lastError = if (json.has("lastError")) json.optString("lastError") else null,
                    sourceUrl = json.optString("sourceUrl", ""),
                    // 1.4.0 之前的记录没有这两个字段：空串表示"没有校验依据"，
                    // 续传逻辑见到空串会拒绝跨节点续传（见 hasResumeValidator）。
                    etag = json.optString("etag", ""),
                    lastModified = json.optString("lastModified", "")
                )
            }
        }
    }

    data class CompletedDownload(
        val id: String,
        val fileName: String,
        val filePath: String,
        val sizeBytes: Long,
        val timestamp: Long,
        val subPath: String = "",
        /**
         * 原始下载 URL（未加速）。用于解析项目归属，让下载库能按仓库分组。
         * 1.4.0 之前产生的记录没有这个字段，解析不出来时退回 subPath 分组。
         */
        val sourceUrl: String = ""
    ) {
        /** 项目归属（owner/repo/tag），解析不出为 null */
        val origin: DownloadOrigin? by lazy { DownloadOrigins.parse(sourceUrl) }

        /** 分组键：同仓库多版本合成一组；解析不出时按下载目录分类兜底 */
        val projectKey: String by lazy {
            origin?.key ?: DownloadOrigins.fallbackKey(fileName, subPath)
        }

        val projectLabel: String by lazy {
            origin?.label ?: DownloadOrigins.fallbackLabel(subPath, fileName)
        }

        val versionLabel: String by lazy { origin?.versionLabel.orEmpty() }

        fun toJson(): JSONObject = JSONObject().apply {
            put("id", id)
            put("fileName", fileName)
            put("filePath", filePath)
            put("sizeBytes", sizeBytes)
            put("timestamp", timestamp)
            put("subPath", subPath)
            put("sourceUrl", sourceUrl)
        }

        companion object {
            fun fromJson(json: JSONObject): CompletedDownload {
                val id = json.optString("id", "")
                val fileName = json.getString("fileName")
                val filePath = json.getString("filePath")
                val sizeBytes = json.optLong("sizeBytes", 0L)
                val timestamp = json.optLong("timestamp", System.currentTimeMillis())
                val subPath = json.optString("subPath", "")
                return CompletedDownload(
                    id = if (id.isNotEmpty()) id else UUID.randomUUID().toString(),
                    fileName = fileName,
                    filePath = filePath,
                    sizeBytes = sizeBytes,
                    timestamp = timestamp,
                    subPath = subPath,
                    sourceUrl = json.optString("sourceUrl", "")
                )
            }
        }
    }

    /** 键是 [activeDownloadKey]（subPath + fileName），不是裸文件名 */
    private val _activeDownloads = mutableStateMapOf<String, ActiveDownload>()
    private val _completedDownloads = mutableStateListOf<CompletedDownload>()
    private lateinit var prefs: SharedPreferences
    private lateinit var appContext: Context
    private var lastActivePersistAt = 0L

    /** 最近一次本地扫描的诊断摘要：显示在下载 Tab，便于定位"扫不出"根因 */
    var lastScanNote by mutableStateOf("")
        private set

    val activeDownloads: Map<String, ActiveDownload> get() = _activeDownloads
    val completedDownloads: List<CompletedDownload> get() = _completedDownloads

    fun init(context: Context) {
        appContext = context.applicationContext
        prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        loadCompletedDownloads()
        loadActiveDownloads()
    }

    /** 活动下载集合变化后同步前台保活服务（有下载则常驻，无则停） */
    private fun syncDownloadService() {
        if (::appContext.isInitialized) DownloadService.sync(appContext)
    }

    private fun saveCompletedDownloads() {
        if (!::prefs.isInitialized) return
        val jsonArray = JSONArray()
        _completedDownloads.forEach { jsonArray.put(it.toJson()) }
        prefs.edit().putString(KEY_COMPLETED_DOWNLOADS, jsonArray.toString()).apply()
    }

    private fun loadCompletedDownloads() {
        val jsonString = prefs.getString(KEY_COMPLETED_DOWNLOADS, "[]") ?: "[]"
        val jsonArray = runCatching { JSONArray(jsonString) }.getOrElse { JSONArray() }
        _completedDownloads.clear()
        // 加载时按 fileName+subPath 去重：历史上 scan 曾用 filePath 去重但
        // MediaStore 记录是 content://、扫描是绝对路径，格式不一致导致重复加入，
        // 加载后清理同名重复，避免下载库显示两个同名文件。
        val seen = HashSet<Pair<String, String>>()
        for (i in 0 until jsonArray.length()) {
            val d = runCatching { CompletedDownload.fromJson(jsonArray.getJSONObject(i)) }.getOrNull() ?: continue
            val key = d.fileName.lowercase() to d.subPath
            if (seen.add(key)) _completedDownloads.add(d)
        }
    }

    private fun saveActiveDownloads(force: Boolean = false) {
        if (!::prefs.isInitialized) return

        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastActivePersistAt < ACTIVE_PERSIST_INTERVAL_MS) return
        lastActivePersistAt = now

        val jsonArray = JSONArray()
        _activeDownloads.values.forEach { jsonArray.put(it.toJson()) }
        val editor = prefs.edit().putString(KEY_ACTIVE_DOWNLOADS, jsonArray.toString())
        if (force) {
            // Pause/cancel/start should be durable even if the user immediately swipes the app away.
            editor.commit()
        } else {
            editor.apply()
        }
    }

    private fun loadActiveDownloads() {
        val jsonString = prefs.getString(KEY_ACTIVE_DOWNLOADS, "[]") ?: "[]"
        val jsonArray = runCatching { JSONArray(jsonString) }.getOrElse { JSONArray() }
        _activeDownloads.clear()

        for (i in 0 until jsonArray.length()) {
            runCatching { ActiveDownload.fromJson(jsonArray.getJSONObject(i)) }
                .getOrNull()
                ?.let { restored -> _activeDownloads[restored.key] = restored }
        }

        // 恢复时兜底收尾：字节已达标的任务直接转 completed，避免"文件下载完但状态
        // 一直卡在连接中/下载中"（写盘完成与状态回写之间存在窗口，进程被杀即残留）。
        // 未达标任务统一归一为 PAUSED（可手动续传），不再以 CONNECTING 假象阻塞。
        val ready = _activeDownloads.values.filter { it.totalBytes > 0L && it.downloadedBytes >= it.totalBytes }
        ready.forEach { d ->
            _activeDownloads.remove(d.key)
            _completedDownloads.removeAll { it.fileName.equals(d.fileName, ignoreCase = true) && it.subPath == d.subPath }
            _completedDownloads.add(
                0,
                CompletedDownload(
                    UUID.randomUUID().toString(),
                    d.fileName,
                    d.outputUri.ifBlank { "/unknown" },
                    d.downloadedBytes,
                    System.currentTimeMillis(),
                    d.subPath,
                    sourceUrl = d.originUrl
                )
            )
        }
        _activeDownloads.values.forEach { d ->
            _activeDownloads[d.key] = d.copy(status = DownloadStatus.PAUSED)
        }
        saveActiveDownloads(force = true)
        saveCompletedDownloads()
    }

    fun startDownload(
        fileName: String,
        url: String,
        outputUri: String,
        usesMediaStore: Boolean,
        totalBytes: Long = 0L,
        subPath: String = "",
        /** 未加速的原始下载地址；为空时退回 url 本身解析项目归属 */
        sourceUrl: String = ""
    ) {
        _activeDownloads[activeDownloadKey(fileName, subPath)] = ActiveDownload(
            fileName = fileName,
            progress = 0,
            totalBytes = totalBytes.coerceAtLeast(0L),
            downloadedBytes = 0L,
            status = DownloadStatus.CONNECTING,
            url = url,
            outputUri = outputUri,
            usesMediaStore = usesMediaStore,
            subPath = subPath,
            sourceUrl = sourceUrl.ifBlank { url }
        )
        saveActiveDownloads(force = true)
        syncDownloadService()
    }

    /** Update the size after the server sends the response headers without resetting progress. */
    fun updateTotalBytes(key: String, totalBytes: Long) {
        _activeDownloads[key]?.let { current ->
            val safeTotal = totalBytes.coerceAtLeast(0L)
            val progress = if (safeTotal > 0L) {
                ((current.downloadedBytes.toDouble() / safeTotal) * 100).toInt().coerceIn(0, 100)
            } else {
                current.progress
            }
            _activeDownloads[key] = current.copy(
                progress = progress,
                totalBytes = safeTotal
            )
            saveActiveDownloads()
        }
    }

    fun setLastError(key: String, error: String?) {
        if (error == null) return
        _activeDownloads[key]?.let { d ->
            _activeDownloads[key] = d.copy(lastError = error)
        }
    }

    fun markConnecting(key: String) {
        _activeDownloads[key]?.let { current ->
            if (current.status != DownloadStatus.CANCELLING) {
                _activeDownloads[key] = current.copy(status = DownloadStatus.CONNECTING)
                saveActiveDownloads(force = true)
                syncDownloadService()
            }
        }
    }

    fun markDownloading(key: String) {
        _activeDownloads[key]?.let { current ->
            if (current.status != DownloadStatus.PAUSED && current.status != DownloadStatus.CANCELLING) {
                _activeDownloads[key] = current.copy(status = DownloadStatus.DOWNLOADING)
                saveActiveDownloads(force = true)
            }
        }
    }

    fun pauseDownload(key: String) {
        _activeDownloads[key]?.let { current ->
            if (current.status != DownloadStatus.CANCELLING) {
                _activeDownloads[key] = current.copy(status = DownloadStatus.PAUSED)
                saveActiveDownloads(force = true)
            }
        }
    }

    fun resumeDownload(key: String) {
        markConnecting(key)
    }

    fun markCancelling(key: String) {
        _activeDownloads[key]?.let { current ->
            _activeDownloads[key] = current.copy(status = DownloadStatus.CANCELLING)
            saveActiveDownloads(force = true)
        }
    }

    fun updateProgress(key: String, downloadedBytes: Long) {
        _activeDownloads[key]?.let { current ->
            val safeDownloaded = downloadedBytes.coerceAtLeast(0L)
            val progress = if (current.totalBytes > 0L) {
                ((safeDownloaded.toDouble() / current.totalBytes) * 100).toInt().coerceIn(0, 100)
            } else {
                0
            }
            _activeDownloads[key] = current.copy(
                progress = progress,
                downloadedBytes = safeDownloaded
            )
            saveActiveDownloads()
        }
    }

    /** 自动重试切换来源时更新 URL（不重置已下载字节）。 */
    fun updateUrl(key: String, newUrl: String) {
        _activeDownloads[key]?.let { current ->
            if (current.url != newUrl) {
                _activeDownloads[key] = current.copy(url = newUrl)
                saveActiveDownloads(force = true)
            }
        }
    }

    /** 更新实时下载速度（字节/秒），不触发持久化（速度是临时值） */
    fun updateSpeed(key: String, speedBytesPerSec: Long) {
        _activeDownloads[key]?.let { current ->
            _activeDownloads[key] = current.copy(speedBytesPerSec = speedBytesPerSec)
        }
    }

    /**
     * 记录这份文件的内容指纹（ETag / Last-Modified）。
     *
     * 只在真变化时落盘：一次下载的每个 206 响应都会带来同样的头，逐段写盘没必要。
     * 传入空值表示"这个响应没给"，保留已有值——部分加速节点只在 200 响应里带 ETag，
     * 续传的 206 里不带，此时不能把已有的依据清空。
     */
    fun updateValidators(key: String, etag: String?, lastModified: String?) {
        _activeDownloads[key]?.let { current ->
            val nextEtag = etag?.takeIf { it.isNotBlank() } ?: current.etag
            val nextLm = lastModified?.takeIf { it.isNotBlank() } ?: current.lastModified
            if (nextEtag == current.etag && nextLm == current.lastModified) return@let
            _activeDownloads[key] = current.copy(etag = nextEtag, lastModified = nextLm)
            saveActiveDownloads()
        }
    }

    fun completeDownload(key: String, filePath: String, sizeBytes: Long, subPath: String = "") {
        // 项目归属和文件名都要从下载中的记录里取，remove 之后就没了
        val record = _activeDownloads[key]
        val sourceUrl = record?.sourceUrl.orEmpty()
        val fileName = record?.fileName ?: key.substringAfterLast('/')
        _activeDownloads.remove(key)
        saveActiveDownloads(force = true)

        // 覆盖下载：若已有同名同路径记录则移除旧记录，避免下载库出现两个同名
        // （同包名覆盖安装 + 重复下载场景实测会出现双条，此处根除）
        _completedDownloads.removeAll { it.fileName.equals(fileName, ignoreCase = true) && it.subPath == subPath }

        val uniqueId = UUID.randomUUID().toString()
        _completedDownloads.add(
            0,
            CompletedDownload(
                uniqueId,
                fileName,
                filePath,
                sizeBytes,
                System.currentTimeMillis(),
                subPath,
                sourceUrl = sourceUrl
            )
        )
        saveCompletedDownloads()
        syncDownloadService()
    }

    /**
     * 标记失败并移出活动表。
     *
     * @param forceFail 为 true 时跳过"字节已达标就当完成"的兜底。校验失败就是
     *   典型的必须跳过场景：文件字节数确实写满了，但内容不对、文件已被删除，
     *   走兜底会在下载库里留下一条指向不存在文件的"已完成"记录。
     */
    fun failDownload(key: String, error: String? = null, forceFail: Boolean = false) {
        if (error != null) {
            _activeDownloads[key]?.let { d ->
                _activeDownloads[key] = d.copy(lastError = error)
            }
        }
        // 兜底：若字节已下载完整（下载过程完成但状态回写失败），转 completed 而非标失败，
        // 根治"明明下载完了却提示失败、重下又提示已存在"的矛盾状态。
        val d = _activeDownloads[key]
        if (!forceFail && d != null && d.totalBytes > 0L && d.downloadedBytes >= d.totalBytes) {
            _activeDownloads.remove(key)
            _completedDownloads.removeAll { it.fileName.equals(d.fileName, ignoreCase = true) && it.subPath == d.subPath }
            _completedDownloads.add(
                0,
                CompletedDownload(
                    UUID.randomUUID().toString(),
                    d.fileName,
                    d.outputUri.ifBlank { "/unknown" },
                    d.downloadedBytes,
                    System.currentTimeMillis(),
                    d.subPath,
                    sourceUrl = d.originUrl
                )
            )
            saveActiveDownloads(force = true)
            saveCompletedDownloads()
            syncDownloadService()
            return
        }
        _activeDownloads.remove(key)
        // 失败时同步清理同一条 completed 残留：文件可能从未真正落盘，避免"重新下载提示已存在"。
        // 限定 subPath——跨目录的同名文件是另一个文件；以前这里不带 subPath，
        // 一次下载失败会顺手删掉别的目录里的同名记录。
        if (d != null) {
            _completedDownloads.removeAll { it.fileName.equals(d.fileName, ignoreCase = true) && it.subPath == d.subPath }
        }
        saveActiveDownloads(force = true)
        saveCompletedDownloads()
        syncDownloadService()
    }

    /** 按文件名+子路径移除 completed 记录（死文件记录清理，允许重新下载） */
    fun removeCompletedByFile(fileName: String, subPath: String) {
        _completedDownloads.removeAll { it.fileName.equals(fileName, ignoreCase = true) && it.subPath == subPath }
        saveCompletedDownloads()
    }

    fun removeCompleted(id: String) {
        _completedDownloads.removeAll { it.id == id }
        saveCompletedDownloads()
    }

    /** 仅供截图/单元测试注入样本记录，不参与业务逻辑 */
    @androidx.annotation.VisibleForTesting
    fun replaceCompletedForTest(items: List<CompletedDownload>) {
        _completedDownloads.clear()
        _completedDownloads.addAll(items)
    }

    /** 同上，用于验证活动表的键不会让同名不同目录的下载互相覆盖 */
    @androidx.annotation.VisibleForTesting
    fun replaceActiveForTest(items: List<ActiveDownload>) {
        _activeDownloads.clear()
        items.forEach { _activeDownloads[it.key] = it }
    }

    fun clearCompleted() {
        _completedDownloads.clear()
        saveCompletedDownloads()
    }

    /** 下载目录中是否已存在同名文件（completed 记录或磁盘扫描结果） */
    fun existsCompleted(fileName: String, subPath: String): Boolean =
        _completedDownloads.any { it.fileName.equals(fileName, ignoreCase = true) && it.subPath == subPath }

    /**
     * 这个文件是否已经有一条活动下载记录。
     * 同一个文件连点两次会走到这里：第二次必须拦住，否则会再建一个 outputUri、
     * 两条下载流写同一个 key 的进度，界面进度来回跳。
     */
    fun isActive(fileName: String, subPath: String): Boolean =
        _activeDownloads.containsKey(activeDownloadKey(fileName, subPath))

    /**
     * 扫描下载目录中磁盘已有、但未记录在 completed 列表里的文件（卸载重装 / 外部放入）。
     * 并入列表后旧文件可在下载库中直接查看和删除，避免重复下载生成 (1)(2) 后缀。
     */
    /** 非组合上下文取词：诊断串在 IO 扫描里拼，走 appStringFor 同款语言 */
    private fun s(context: Context, res: Int, vararg args: Any): String =
        appStringFor(context, SettingsManager.getAppLanguage(), res, *args)

    fun scanExistingFiles(context: Context) {
        val existing = mutableListOf<CompletedDownload>()
        // 去重键：fileName + subPath。不能用 filePath——MediaStore 下载完成记录
        // 的 filePath 是 content:// URI，而扫描构造的是绝对路径，两者格式永不
        // 一致，导致每次扫描都把已下载文件重复加入（下载库显示两个同名）。
        val knownKeys = _completedDownloads.map { it.fileName.lowercase() to it.subPath }.toHashSet()
        var diagnostic = s(context, R.string.dl_scan_done, existing.size, 0)
        var queryRows = 0

        runCatching {
            val folderUri = SettingsManager.getDownloadFolderUri()
            if (folderUri != null) {
                val root = androidx.documentfile.provider.DocumentFile.fromTreeUri(context, Uri.parse(folderUri))
                if (root != null && root.canRead()) {
                    collectDocumentFiles(root, "", knownKeys, existing)
                    diagnostic = s(context, R.string.dl_scan_custom_dir, existing.size)
                } else {
                    diagnostic = s(context, R.string.dl_scan_custom_unreadable, folderUri)
                }
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                Environment.isExternalStorageManager()
            ) {
                // 文件管理权限已授予：直接 File 直读下载目录，不依赖 MediaStore
                // 索引（部分 ROM 查询不到磁盘文件，实测"扫不出"的根治路径）。
                @Suppress("DEPRECATION")
                val base = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                collectPlainFiles(File(base, "EmuBox"), "", knownKeys, existing)
                collectPlainFiles(File(base, "EmuHub-CN"), "", knownKeys, existing)
                diagnostic = s(context, R.string.dl_scan_file_read, existing.size)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = context.contentResolver
                val projection = arrayOf(
                    android.provider.MediaStore.MediaColumns.DISPLAY_NAME,
                    android.provider.MediaStore.MediaColumns.RELATIVE_PATH,
                    android.provider.MediaStore.MediaColumns.SIZE,
                    android.provider.MediaStore.MediaColumns.DATE_MODIFIED
                )
                // 只扫描 App 自己的下载目录（EmuBox + 旧版 EmuHub-CN），
                // 不扫描 Download 根目录：避免把用户其他 App 的文件误入下载库。
                val selection = "${android.provider.MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? OR " +
                    "${android.provider.MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
                resolver.query(
                    android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    projection,
                    selection,
                    arrayOf("%EmuBox%", "%EmuHub-CN%"),
                    null
                )?.use { cursor ->
                    queryRows = cursor.count
                    val nameIdx = cursor.getColumnIndexOrThrow(android.provider.MediaStore.MediaColumns.DISPLAY_NAME)
                    val relIdx = cursor.getColumnIndexOrThrow(android.provider.MediaStore.MediaColumns.RELATIVE_PATH)
                    val sizeIdx = cursor.getColumnIndexOrThrow(android.provider.MediaStore.MediaColumns.SIZE)
                    val dateIdx = cursor.getColumnIndexOrThrow(android.provider.MediaStore.MediaColumns.DATE_MODIFIED)
                    while (cursor.moveToNext()) {
                        val name = cursor.getString(nameIdx) ?: continue
                        val rel = cursor.getString(relIdx) ?: continue
                        val sub = rel
                            .removePrefix("Download/EmuBox/")
                            .removePrefix("Download/EmuHub-CN/")
                            .trim('/')
                        val rootDir = if (rel.contains("EmuHub-CN", ignoreCase = true)) "EmuHub-CN" else "EmuBox"
                        val path = "${Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)}/$rootDir/${if (sub.isBlank()) "" else "$sub/"}$name"
                        if ((name.lowercase() to sub) in knownKeys) continue
                        existing += CompletedDownload(
                            id = "disk-${path.hashCode()}",
                            fileName = name,
                            filePath = path,
                            sizeBytes = cursor.getLong(sizeIdx).coerceAtLeast(0L),
                            timestamp = cursor.getLong(dateIdx) * 1000L,
                            subPath = sub
                        )
                    }
                }
                diagnostic = s(context, R.string.dl_scan_mediastore, queryRows, existing.size)
            } else {
                @Suppress("DEPRECATION")
                val base = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                collectPlainFiles(File(base, "EmuBox"), "", knownKeys, existing)
                collectPlainFiles(File(base, "EmuHub-CN"), "", knownKeys, existing)
                diagnostic = s(context, R.string.dl_scan_plain_dir, existing.size)
            }
        }.onFailure {
            android.util.Log.w("DownloadsManager", "scanExistingFiles failed", it)
            // 异常原文（如 "Index 0 out of bounds for length 0"）对用户没有意义，
            // 只在日志里保留完整堆栈；界面给一句能看懂的说明。
            diagnostic = s(context, R.string.dl_scan_incomplete)
        }

        val added = existing.count { d ->
            val key = d.fileName.lowercase() to d.subPath
            key !in knownKeys
        }
        if (existing.isNotEmpty()) {
            val knownFiles = _completedDownloads.map { it.fileName.lowercase() to it.subPath }.toHashSet()
            existing.filter { (it.fileName.lowercase() to it.subPath) !in knownFiles }.forEach(_completedDownloads::add)
            saveCompletedDownloads()
        }
        lastScanNote = s(context, R.string.dl_scan_note_suffix, diagnostic, added)
        android.util.Log.i("DownloadsManager", lastScanNote)
    }

    private fun collectDocumentFiles(
        dir: androidx.documentfile.provider.DocumentFile,
        rel: String,
        knownKeys: Set<Pair<String, String>>,
        out: MutableList<CompletedDownload>
    ) {
        dir.listFiles().forEach { f ->
            if (f.isDirectory) {
                collectDocumentFiles(f, if (rel.isBlank()) f.name.orEmpty() else "$rel/${f.name}", knownKeys, out)
            } else if (f.isFile) {
                val name = f.name ?: return@forEach
                val path = f.uri.toString()
                if ((name.lowercase() to rel) !in knownKeys) {
                    out += CompletedDownload(
                        id = "disk-${path.hashCode()}",
                        fileName = name,
                        filePath = path,
                        sizeBytes = f.length().coerceAtLeast(0L),
                        timestamp = f.lastModified(),
                        subPath = rel
                    )
                }
            }
        }
    }

    private fun collectPlainFiles(
        dir: File,
        rel: String,
        knownKeys: Set<Pair<String, String>>,
        out: MutableList<CompletedDownload>
    ) {
        dir.listFiles()?.forEach { f ->
            if (f.isDirectory) {
                collectPlainFiles(f, if (rel.isBlank()) f.name else "$rel/${f.name}", knownKeys, out)
            } else if (f.isFile) {
                if ((f.name.lowercase() to rel) !in knownKeys) {
                    out += CompletedDownload(
                        id = "disk-${f.absolutePath.hashCode()}",
                        fileName = f.name,
                        filePath = f.absolutePath,
                        sizeBytes = f.length().coerceAtLeast(0L),
                        timestamp = f.lastModified(),
                        subPath = rel
                    )
                }
            }
        }
    }
}
