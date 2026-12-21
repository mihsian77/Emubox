package com.emubox.app

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import android.widget.Toast
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

private const val TAG = "EmuBoxDownload"

/** 会话级加速节点黑名单：某加速 host 网络失败累计后，本轮会话强制走直连 */
private val accelBlacklistHosts = mutableSetOf<String>()

/** 加速节点连续失败计数（跨文件累计，>=3 入黑名单） */
private val accelFailCounts = mutableMapOf<String, Int>()

private fun accelHostOf(url: String): String? = runCatching {
    val m = Regex("https?://([^/]+)/").find(url)
    m?.groupValues?.getOrNull(1)
}.getOrNull()
private const val DOWNLOAD_BUFFER_SIZE = 64 * 1024
private const val PROGRESS_UPDATE_INTERVAL_MS = 120L

/** 默认下载根目录名（在系统 Download 下创建），自定义路径时不套这一层 */
private const val DEFAULT_ROOT_FOLDER = "EmuBox"
    private const val LEGACY_ROOT_FOLDER = "EmuHub-CN"

// Reuse the HTTP client instead of creating a new connection pool for every file.
// 收紧连接/读超时让"连接中"尽快反馈；保留 OkHttp 重连兜底（DNS/握手抖动）。
// 注意：不能设置 callTimeout——GB 级驱动下载会超整体时限被杀，表现为下载到一半失败。
private val downloadClient = OkHttpClient.Builder()
    .connectTimeout(10, TimeUnit.SECONDS)
    // 公益加速节点大文件（驱动/组件 GB 级）传输慢，30s 读超时会把
    // 已下完/接近下完的传输判死并触发重连（表现为"下载完却连接中"）。
    // 放宽到 120s：让慢传输自然走完，重连只留给真实断流。
    .readTimeout(120, TimeUnit.SECONDS)
    .retryOnConnectionFailure(true)
    .followRedirects(true)
    .followSslRedirects(true)
    .build()

// Used when resuming a persisted download after the Activity/app UI was recreated.
private val persistedDownloadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

/**
 * 下载专用全局作用域。
 *
 * 下载【不能】跑在 `rememberCoroutineScope()` 或 Activity 的作用域里：
 * 切分区、列表项被回收、Activity 重建（旋转/内存紧张）都会取消协程，
 * 协程取消在传输层被当作「暂停」处理 —— 用户看到的就是
 * 「点下载后自己变回暂停，必须再点一次开始」。
 */
val AppDownloadScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

private data class DownloadControl(
    @Volatile var paused: Boolean = false,
    @Volatile var cancelled: Boolean = false,
    @Volatile var call: Call? = null
)

private class DownloadPausedException : IOException("Download paused")

private val downloadControls = ConcurrentHashMap<String, DownloadControl>()

/**
 * 416 partial mismatch 后强制从头（resume=false）下载的文件名集合。
 * 原因：服务器（加速节点）对 Range 续传返回 416 且本地字节与偏移不符时，
 * 若下一轮仍带 Range 续传会再次 416 → 删除→重试→再 416 的死循环
 * （用户实测：6 次重连全耗在 416 上，最终死文件）。
 * 标记后下一轮从 0 全量下载（不带 Range），节点返回 200 正常完成。
 */
private val forceFreshResume = ConcurrentHashMap<String, Boolean>()

/**
 * Pause by closing the current HTTP call. The partial file and metadata stay on disk.
 * Resume opens a new HTTP Range request, so pausing also survives process death.
 *
 * 参数是 [activeDownloadKey]（subPath + fileName），不是裸文件名——同名文件
 * 可能同时存在于两个子目录下，只传名字会暂停到另一个任务上。
 */
fun pauseActiveDownload(key: String) {
    val control = downloadControls[key] ?: return
    control.paused = true
    DownloadsManager.pauseDownload(key)
    control.call?.cancel()
}

/** Resume either an in-memory pause or a download restored after relaunching the app. */
fun resumeActiveDownload(context: Context, key: String) {
    val restored = DownloadsManager.activeDownloads[key] ?: return
    if (restored.status != DownloadStatus.PAUSED) return

    DownloadsManager.resumeDownload(key)
    val appContext = context.applicationContext

    persistedDownloadScope.launch {
        // If Pause just cancelled the previous call, let its finally block release this name first.
        while (downloadControls.containsKey(key)) {
            delay(50)
        }

        val current = withContext(Dispatchers.Main) {
            DownloadsManager.activeDownloads[key]
        } ?: return@launch

        if (current.status == DownloadStatus.CANCELLING) return@launch
        transferExistingDownload(appContext, current, resume = true)
    }
}

/** Cancel immediately and remove both the persisted state and partial file. */
fun cancelActiveDownload(context: Context, key: String) {
    val state = DownloadsManager.activeDownloads[key] ?: return
    DownloadsManager.markCancelling(key)

    val control = downloadControls[key]
    if (control != null) {
        control.cancelled = true
        control.call?.cancel()
        return
    }

    // Restored paused downloads have no live OkHttp call, so clean them up directly.
    val appContext = context.applicationContext
    persistedDownloadScope.launch {
        deletePartialOutput(appContext, state.outputUri.takeIf { it.isNotBlank() }?.let(Uri::parse))
        withContext(Dispatchers.Main) {
            DownloadsManager.failDownload(key)
            Toast.makeText(appContext, "Download cancelled: ${state.fileName}", Toast.LENGTH_SHORT).show()
        }
    }
}

suspend fun downloadAsset(context: Context, release: GithubRelease, asset: GithubAsset) {
    // 资产名通常已含完整版本描述（v37_Turnip_Gen8_V37.zip），直接使用即可；
    // 仅当资产名过短且无版本号（如 driver.zip）时，才用 tagName 兜底区分，
    // 避免 v37_ 这类版本前缀重复。
    val rawName = asset.name
    val hasVersion = Regex("\\d+\\.\\d+|v\\d+", RegexOption.IGNORE_CASE).containsMatchIn(rawName)
    val desiredName = sanitizeFileName(
        if (hasVersion || rawName.length > 24) rawName
        else "${release.tagName}_$rawName"
    )
    if (ensureFileNotExists(context, desiredName, "Drivers")) return
    val acceleratedUrl = Accelerator.rewriteUrl(asset.downloadUrl)
    downloadFileWithProgress(
        context.applicationContext,
        acceleratedUrl,
        desiredName,
        "Drivers",
        originalUrl = asset.downloadUrl,
        expectedSha256 = asset.digest
    )
}

suspend fun downloadComponent(context: Context, component: Component) {
    // 组件清单 remoteUrl 指向固定版本文件（如 releases/download/vX/xxx.zip），
    // 文件名从 URL 末尾提取；剥离 query（?raw=1 等）防止污染文件名
    val fileName = sanitizeFileName(
        Uri.decode(component.remoteUrl.substringAfterLast("/").substringBefore("?"))
    )
    val category = "Components/${component.type}"
    if (ensureFileNotExists(context, fileName, category)) return
    val acceleratedUrl = Accelerator.rewriteUrl(component.remoteUrl)
    downloadFileWithProgress(
        context.applicationContext, acceleratedUrl, fileName, category,
        originalUrl = component.remoteUrl, expectedSha256 = component.checksum
    )
}

/** R5：来源级捆绑——一键下载某组件来源"最新一套"文件。
 *  两种分发形态：
 *  1) GitHub release 型源（manifestUrl 指向 release 仓库，如 REF4IK）：
 *     拉取最新 release 的全部资产文件。
 *  2) contents.json 清单型源（WinNative/banner/StevenMXZ 等，仓库无 releases）：
 *     取清单中每个组件分类的最新版本文件。
 *  统一存入 Components/Bundle-<来源名>/ 目录，让用户一眼看出该来源组件特色。
 *
 *  2026-10-26 改造：逐资产下载不再"一个失败全停"——单文件失败捕获后继续
 *  下一个，返回成功/失败清单；UI 可对失败项单独重试。release 型源同时返回
 *  最新 tag/是否 prerelease（夜版/稳定区分）与资产数。 */
data class BundleResult(
    val success: List<String>,
    val failed: List<String>,
    val tag: String? = null,
    val prerelease: Boolean = false,
    val publishedAt: String = "",
    val assetCount: Int = 0
)

suspend fun downloadSourceBundle(context: Context, manifestUrl: String, sourceName: String): BundleResult {
    val subPath = "Components/Bundle-${sanitizeFileName(sourceName)}"
    val success = mutableListOf<String>()
    val failed = mutableListOf<String>()

    // 1) release 型源：最新 release 的全部资产（失败跳过继续，不中断整批）
    val apiUrl = deriveRepoApiUrl(manifestUrl)
    if (apiUrl != null) {
        val releases = fetchGithubReleasesFromUrl(apiUrl)
        val latest = releases.firstOrNull()
        if (latest != null) {
            val assets = latest.assets.filter { it.downloadUrl.isNotBlank() }
            if (assets.isNotEmpty()) {
                val tag = latest.tagName
                assets.forEach { asset ->
                    val rawName = asset.name
                    val hasVersion = Regex("\\d+\\.\\d+|v\\d+", RegexOption.IGNORE_CASE).containsMatchIn(rawName)
                    val desiredName = sanitizeFileName(
                        if (hasVersion || rawName.length > 24) rawName
                        else "${tag}_$rawName"
                    )
                    try {
                        if (ensureFileNotExists(context, desiredName, subPath)) {
                            success += rawName
                            return@forEach
                        }
                        val acceleratedUrl = Accelerator.rewriteUrl(asset.downloadUrl)
                        downloadFileWithProgress(
                            context.applicationContext,
                            acceleratedUrl,
                            desiredName,
                            subPath,
                            originalUrl = asset.downloadUrl,
                            expectedSha256 = asset.digest
                        )
                        success += rawName
                    } catch (e: Exception) {
                        failed += rawName
                    }
                }
                return BundleResult(
                    success = success,
                    failed = failed,
                    tag = tag,
                    prerelease = latest.prerelease,
                    publishedAt = latest.publishedAt,
                    assetCount = assets.size
                )
            }
        }
    }

    // 2) 清单型源：各分类最新版本组件文件（contents.json / pack.json）
    val components = fetchComponentsFromUrl(manifestUrl)
    val latestPerType = components.flatMap { (_, list) ->
        list.firstOrNull()?.let { listOf(it) } ?: emptyList()
    }
    if (latestPerType.isEmpty()) return BundleResult(success = success, failed = failed)
    latestPerType.forEach { component ->
        val url = component.remoteUrl
        if (url.isBlank()) return@forEach
        val rawName = Uri.decode(url.substringAfterLast("/").substringBefore("?"))
        val desiredName = sanitizeFileName(
            rawName.ifBlank { "${component.type}_${component.verName}" }
        )
        try {
            if (ensureFileNotExists(context, desiredName, subPath)) {
                success += rawName
                return@forEach
            }
            val acceleratedUrl = Accelerator.rewriteUrl(url)
            downloadFileWithProgress(
                context.applicationContext, acceleratedUrl, desiredName, subPath,
                originalUrl = url, expectedSha256 = component.checksum
            )
            success += rawName
        } catch (e: Exception) {
            failed += rawName
        }
    }
    return BundleResult(success = success, failed = failed)
}
/** 下载模拟器 APK（emulator-registry 最新版本直链），存入 Download/Emulators/ */
/** 下载模拟器指定资产文件（补丁/zip/apk 等，作者同发的所有文件都可下） */
suspend fun downloadEmulatorAsset(context: Context, emulatorName: String, url: String, fileName: String) {
    if (url.isBlank()) return
    val safe = sanitizeFileName(
        Uri.decode(fileName.substringAfterLast("/").substringBefore("?"))
            .ifBlank { "${emulatorName}_asset" }
    )
    val category = "Emulators"
    if (ensureFileNotExists(context, safe, category)) return
    val acceleratedUrl = Accelerator.rewriteUrl(url)
    downloadFileWithProgress(context.applicationContext, acceleratedUrl, safe, category, originalUrl = url)
}

/**
 * 下载 App 自身的更新包。存入 Download/EmuBox/，
 * sha256 由下载层校验（version.json 提供指纹，不匹配自动重试一次后报错）。
 */
suspend fun downloadAppUpdateApk(context: Context, url: String, fileName: String, expectedSha256: String?) {
    if (url.isBlank()) return
    val safe = sanitizeFileName(
        Uri.decode(fileName.substringAfterLast("/").substringBefore("?"))
            .ifBlank { "EmuBox-update.apk" }
    )
    val category = "EmuBox"
    if (ensureFileNotExists(context, safe, category)) return
    val acceleratedUrl = Accelerator.rewriteUrl(url)
    downloadFileWithProgress(
        context.applicationContext,
        acceleratedUrl,
        safe,
        category,
        originalUrl = url,
        expectedSha256 = expectedSha256?.takeIf { it.isNotBlank() }
    )
}

/** 下载驱动 release 里的资产，按驱动名存入 Download/Drivers/<驱动名>/ */
suspend fun downloadDriverAsset(context: Context, driverName: String, url: String, fileName: String) {
    if (url.isBlank()) return
    val safe = sanitizeFileName(
        Uri.decode(fileName.substringAfterLast("/").substringBefore("?"))
            .ifBlank { "${driverName}_asset" }
    )
    val category = "Drivers/${sanitizeFileName(driverName)}"
    if (ensureFileNotExists(context, safe, category)) return
    val acceleratedUrl = Accelerator.rewriteUrl(url)
    downloadFileWithProgress(context.applicationContext, acceleratedUrl, safe, category, originalUrl = url)
}

suspend fun downloadEmulator(context: Context, entry: EmulatorEntry) {
    val url = entry.latestApkUrl.ifBlank { return }
    // nightly.link 这类直链的末段是构建编号（"10980418963"），不带扩展名，
    // 下载下来的文件既点不开也不像安装包。注册表里的 latest_apk_name 存着
    // 作者上传时的真名，优先用它；两处都没有时兜底补 .apk。
    val rawName = entry.latestApkName.ifBlank {
        Uri.decode(url.substringAfterLast("/").substringBefore("?"))
    }
    val withExt = if (rawName.contains('.')) rawName else "$rawName.apk"
    val fileName = sanitizeFileName(withExt.ifBlank { "${entry.name}.apk" })
    val category = "Emulators"
    if (ensureFileNotExists(context, fileName, category)) return
    val acceleratedUrl = Accelerator.rewriteUrl(url)
    downloadFileWithProgress(context.applicationContext, acceleratedUrl, fileName, category, originalUrl = url)
}

/** 下载 Windows 运行库文件，按分类存入 Download/Runtime/<分类>/ */
suspend fun downloadRuntimeLibrary(context: Context, component: RuntimeComponent) {
    val file = component.primaryFile ?: return
    val fileName = sanitizeFileName(file.rename.ifBlank { file.fileName })
    val category = "Runtime/${component.category.dirName}"
    if (ensureFileNotExists(context, fileName, category)) return
    val acceleratedUrl = Accelerator.rewriteUrl(file.url)
    downloadFileWithProgress(
        context.applicationContext, acceleratedUrl, fileName, category,
        originalUrl = file.url, expectedSha256 = component.checksum
    )
}

/**
 * 下载前查重：completed 记录或磁盘已存在同名文件时提示，不静默生成 (1)(2) 后缀。
 * 返回 true 表示文件已存在、应终止本次下载。
 */
private suspend fun ensureFileNotExists(context: Context, desiredName: String, subPath: String): Boolean {
    val existed = withContext(Dispatchers.IO) {
        if (DownloadsManager.existsCompleted(desiredName, subPath)) {
            // completed 记录在，但磁盘/MediaStore 实际找不到文件 = 死文件记录
            // （file:// 直写残留 / 权限回收后不可见）→ 清记录放行重新下载，不卡死
            if (!fileExistsOnDisk(context, desiredName, subPath)) {
                DownloadsManager.removeCompletedByFile(desiredName, subPath)
                false
            } else {
                true
            }
        } else {
            // 磁盘存在同名文件但无 completed 记录：
            // ① 上次失败残留的 partial 孤儿（部分删除失败的场景）
            // ② 用户手动放入/其他 App 下载的同名文件
            // 一律改名为 xxx.partial.bak 后放行下载，不误删用户文件、不卡死重下
            if (fileExistsOnDisk(context, desiredName, subPath)) {
                renameOrphanOnDisk(context, desiredName, subPath)
            }
            false
        }
    }
    if (existed) {
        withContext(Dispatchers.Main) {
            Toast.makeText(
                context,
                appStringFor(context, SettingsManager.getAppLanguage(), R.string.dl_file_exists, desiredName),
                Toast.LENGTH_LONG
            ).show()
        }
    }
    return existed
}

/** 下载目录中是否已存在同名文件（SAF 树 / MediaStore / 普通目录三种路径）。UI 下载按钮据此显示"已下载" */
fun fileExistsOnDisk(context: Context, desiredName: String, subPath: String): Boolean = runCatching {
    val folderUri = SettingsManager.getDownloadFolderUri()?.let(Uri::parse)
    val defaultRelativePath = "$DEFAULT_ROOT_FOLDER/$subPath"
    if (folderUri != null && DocumentsContract.isTreeUri(folderUri)) {
        val rootDoc = DocumentFile.fromTreeUri(context, folderUri)
        val subDoc = if (subPath.isBlank()) rootDoc else rootDoc?.let { findSubDirectory(it, subPath) }
        subDoc?.findFile(desiredName) != null
    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
        Environment.isExternalStorageManager()) {
        // 文件管理权限已授予：File 直读（不依赖 MediaStore 索引，根治扫不出）
        @Suppress("DEPRECATION")
        val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        File(File(downloadsDir, "$DEFAULT_ROOT_FOLDER/$subPath"), desiredName).exists()
    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val resolver = context.contentResolver
        val projection = arrayOf(MediaStore.MediaColumns.DISPLAY_NAME)
        val selection = "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND " +
            "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
        resolver.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            projection,
            selection,
            arrayOf(desiredName, "%$defaultRelativePath%"),
            null
        )?.use { cursor -> cursor.count > 0 } ?: false
    } else {
        @Suppress("DEPRECATION")
        val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        File(File(downloadsDir, "$DEFAULT_ROOT_FOLDER/$subPath"), desiredName).exists()
    }
    // 这段跑在 Compose 组合里：权限查询 / SAF / MediaStore 任一环节抛异常
    // 都会把整页 UI 打崩。查不到就当作"没下载过"，让按钮保持可点，由下载器去兜底。
}.getOrDefault(false)

/** 本地输出文件的实际字节数（content:// 或 File 路径） */
private fun outputFileSize(context: Context, uri: Uri?): Long {
    if (uri == null) return -1L
    return runCatching {
        if (uri.scheme == "content") {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { fd ->
                fd.length
            } ?: -1L
        } else {
            File(uri.path.orEmpty()).length()
        }
    }.getOrDefault(-1L)
}

/** 无记录同名文件改名为 *.partial.bak（三种存储路径），放行重新下载 */
private fun renameOrphanOnDisk(context: Context, desiredName: String, subPath: String) {
    val folderUri = SettingsManager.getDownloadFolderUri()?.let(Uri::parse)
    val defaultRelativePath = "$DEFAULT_ROOT_FOLDER/$subPath"
    val bak = desiredName + ".partial.bak"
    runCatching {
        if (folderUri != null && DocumentsContract.isTreeUri(folderUri)) {
            val rootDoc = DocumentFile.fromTreeUri(context, folderUri)
            val subDoc = if (subPath.isBlank()) rootDoc else rootDoc?.let { findSubDirectory(it, subPath) }
            subDoc?.findFile(desiredName)?.renameTo(bak)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            Environment.isExternalStorageManager()) {
            @Suppress("DEPRECATION")
            val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val f = File(File(downloadsDir, "$DEFAULT_ROOT_FOLDER/$subPath"), desiredName)
            f.renameTo(File(f.parentFile, bak))
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val selection = "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND " +
                "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
            resolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.MediaColumns._ID),
                selection,
                arrayOf(desiredName, "%$defaultRelativePath%"),
                null
            )?.use { c ->
                if (c.moveToFirst()) {
                    val id = c.getString(0)
                    val uri = Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id)
                    val values = android.content.ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, bak)
                    }
                    resolver.update(uri, values, null, null)
                }
            }
        } else {
            @Suppress("DEPRECATION")
            val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val f = File(File(downloadsDir, "$DEFAULT_ROOT_FOLDER/$subPath"), desiredName)
            f.renameTo(File(f.parentFile, bak))
        }
    }.onFailure { Log.w(TAG, "renameOrphanOnDisk 失败（忽略，继续下载）", it) }
}

/** 文件名清洗：替换路径分隔符/通配符等非法字符。下载与"已下载"判断共用同一规则 */
fun sanitizeFileName(name: String): String {
    val cleaned = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim()
    // "." / ".." 会让 File(dir, name) 指回上级目录；空名同样不可用
    if (cleaned.isEmpty() || cleaned.all { it == '.' }) return "_"
    // 超长名在多数文件系统上直接写失败：保留扩展名，截掉中间
    if (cleaned.length <= MAX_FILE_NAME_CHARS) return cleaned
    val dot = cleaned.lastIndexOf('.')
    val ext = if (dot in 1 until cleaned.length && cleaned.length - dot <= 12) cleaned.substring(dot) else ""
    return cleaned.substring(0, MAX_FILE_NAME_CHARS - ext.length) + ext
}

private const val MAX_FILE_NAME_CHARS = 120

/** 在 DocumentFile 树中按相对路径查找子目录（不创建），不存在返回 null */
private fun findSubDirectory(root: DocumentFile, subPath: String): DocumentFile? {
    var current: DocumentFile = root
    for (segment in subPath.split("/").filter { it.isNotBlank() }) {
        current = current.findFile(segment) ?: return null
        if (!current.isDirectory) return null
    }
    return current
}

/** 在 DocumentFile 树中按相对路径递归创建子目录并返回 */
private fun getOrCreateSubDirectory(root: DocumentFile, subPath: String): DocumentFile? {
    var current: DocumentFile = root
    for (segment in subPath.split("/").filter { it.isNotBlank() }) {
        current = current.findFile(segment)
            ?.takeIf { it.isDirectory }
            ?: current.createDirectory(segment)
            ?: return null
    }
    return current
}

private suspend fun getUniqueFileName(
    context: Context,
    folderUri: Uri?,
    desiredName: String,
    subPath: String
): String = withContext(Dispatchers.IO) {
    val lastDot = desiredName.lastIndexOf('.')
    val nameWithoutExt = if (lastDot > 0) desiredName.substring(0, lastDot) else desiredName
    val extension = if (lastDot > 0) desiredName.substring(lastDot) else ""

    var counter = 1
    var newName = desiredName

    // 默认路径（MediaStore）下的完整相对路径，用于查重限定
    val defaultRelativePath = "$DEFAULT_ROOT_FOLDER/$subPath"

    while (true) {
        val exists = if (folderUri != null && DocumentsContract.isTreeUri(folderUri)) {
            val rootDoc = DocumentFile.fromTreeUri(context, folderUri)
            val subDoc = if (subPath.isBlank()) rootDoc else rootDoc?.let { findSubDirectory(it, subPath) }
            subDoc?.findFile(newName) != null
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            Environment.isExternalStorageManager()) {
            @Suppress("DEPRECATION")
            val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            File(File(downloadsDir, "$DEFAULT_ROOT_FOLDER/$subPath"), newName).exists()
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val projection = arrayOf(MediaStore.MediaColumns.DISPLAY_NAME)
            val selection = "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND " +
                "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
            resolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                arrayOf(newName, "%$defaultRelativePath%"),
                null
            )?.use { cursor -> cursor.count > 0 } ?: false
        } else {
            @Suppress("DEPRECATION")
            val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val targetDir = File(downloadsDir, "$DEFAULT_ROOT_FOLDER/$subPath")
            File(targetDir, newName).exists()
        }

        if (!exists) break
        newName = "$nameWithoutExt ($counter)$extension"
        counter++
    }

    newName
}

private suspend fun createOutputUri(
    context: Context,
    folderUri: Uri?,
    uniqueFileName: String,
    subPath: String
): Uri? = withContext(Dispatchers.IO) {
    if (folderUri != null) {
        // 自定义路径：用户选的文件夹即根，直接在其下建分类子目录
        val folderDoc = DocumentFile.fromTreeUri(context, folderUri)
        if (folderDoc != null && folderDoc.canWrite()) {
            val targetDoc = if (subPath.isBlank()) folderDoc else getOrCreateSubDirectory(folderDoc, subPath)
            targetDoc?.createFile("application/octet-stream", uniqueFileName)?.uri
        } else {
            Log.e(TAG, "Cannot write to custom folder: $folderUri")
            null
        }
    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
        Environment.isExternalStorageManager()) {
        // 文件管理权限已授予：File 直写 Download/EmuBox/<分类>/，绕过 MediaStore 索引
        @Suppress("DEPRECATION")
        val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val targetDir = File(downloadsDir, "$DEFAULT_ROOT_FOLDER/$subPath")
        if (!targetDir.exists() && !targetDir.mkdirs()) return@withContext null
        Uri.fromFile(File(targetDir, uniqueFileName))
    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        // 默认路径：Download/EmuBox/<分类>/（保留旧版 EmuHub-CN 目录扫描兼容，防止老用户下载文件失联）
        val relativePath = if (subPath.isBlank()) {
            "${Environment.DIRECTORY_DOWNLOADS}/$DEFAULT_ROOT_FOLDER"
        } else {
            "${Environment.DIRECTORY_DOWNLOADS}/$DEFAULT_ROOT_FOLDER/$subPath"
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, uniqueFileName)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
    } else {
        @Suppress("DEPRECATION")
        val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val targetDir = File(downloadsDir, "$DEFAULT_ROOT_FOLDER/$subPath")
        if (!targetDir.exists() && !targetDir.mkdirs()) return@withContext null
        Uri.fromFile(File(targetDir, uniqueFileName))
    }
}

private fun openOutputStream(context: Context, uri: Uri, append: Boolean): OutputStream {
    return if (uri.scheme == "content") {
        val mode = if (append) "wa" else "w"
        context.contentResolver.openOutputStream(uri, mode)
            ?: throw IOException("Cannot open output stream")
    } else {
        val file = File(uri.path ?: throw IOException("Invalid output path"))
        FileOutputStream(file, append)
    }
}

private suspend fun persistAndThrowPause(
    output: OutputStream,
    key: String,
    downloadedBytes: Long
): Nothing {
    runCatching { output.flush() }
    withContext(Dispatchers.Main) {
        DownloadsManager.updateProgress(key, downloadedBytes)
        DownloadsManager.pauseDownload(key)
    }
    throw DownloadPausedException()
}

private suspend fun copyWithProgress(
    input: InputStream,
    output: OutputStream,
    key: String,
    control: DownloadControl,
    startingBytes: Long
): Long {
    val buffer = ByteArray(DOWNLOAD_BUFFER_SIZE)
    var totalRead = startingBytes.coerceAtLeast(0L)
    var lastUiUpdate = 0L

    // 速度计算：滑动窗口记录最近的 (时间戳, 已下载字节)
    val speedSamples = ArrayDeque<Pair<Long, Long>>()
    val SPEED_WINDOW_MS = 3000L

    while (true) {
        currentCoroutineContext().ensureActive()

        if (control.cancelled) throw CancellationException("Download cancelled")
        if (control.paused) persistAndThrowPause(output, key, totalRead)

        val bytesRead = try {
            input.read(buffer)
        } catch (error: IOException) {
            when {
                control.cancelled -> throw CancellationException("Download cancelled")
                control.paused -> persistAndThrowPause(output, key, totalRead)
                else -> throw error
            }
        }
        if (bytesRead == -1) break

        output.write(buffer, 0, bytesRead)
        totalRead += bytesRead

        val now = SystemClock.elapsedRealtime()
        if (now - lastUiUpdate >= PROGRESS_UPDATE_INTERVAL_MS) {
            // 计算滑动窗口平均速度
            speedSamples.addLast(now to totalRead)
            while (speedSamples.isNotEmpty() && speedSamples.first().first < now - SPEED_WINDOW_MS) {
                speedSamples.removeFirst()
            }
            if (speedSamples.size >= 2) {
                val first = speedSamples.first()
                val last = speedSamples.last()
                val elapsedSec = (last.first - first.first).coerceAtLeast(1L) / 1000.0
                val deltaBytes = (last.second - first.second).coerceAtLeast(0L)
                val speed = (deltaBytes / elapsedSec).toLong()
                withContext(Dispatchers.Main) {
                    DownloadsManager.updateSpeed(key, speed)
                }
            }

            withContext(Dispatchers.Main) {
                DownloadsManager.updateProgress(key, totalRead)
            }
            // 慢下载检测：传入当前进度
            val currentTotal = withContext(Dispatchers.Main) {
                DownloadsManager.activeDownloads[key]?.totalBytes ?: 0L
            }
            SlowDownloadDetector.onProgress(key, totalRead, currentTotal)
            lastUiUpdate = now
        }
    }

    output.flush()
    withContext(Dispatchers.Main) {
        DownloadsManager.updateProgress(key, totalRead)
        DownloadsManager.updateSpeed(key, 0L)
    }
    return totalRead
}

private fun publishMediaStoreFile(context: Context, uri: Uri, usesMediaStore: Boolean) {
    if (usesMediaStore && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        runCatching {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            context.contentResolver.update(uri, values, null, null)
        }.onFailure { err ->
            // 发布失败降级为日志（不再删文件、不再抛异常）：
            // 文件已完整写入，IS_PENDING 置 0 只是让文件在系统媒体库可见；
            // 若在此抛异常 → 下载完成→publish 失败→重试→再写→再失败 无限循环
            // （用户实测"无限下载"根因）。保留文件，完成状态照常回写。
            Log.w(TAG, "Publish MediaStore file failed (non-fatal): $uri", err)
        }
    }
}

private fun deletePartialOutput(context: Context, uri: Uri?) {
    if (uri == null) return
    runCatching {
        if (uri.scheme == "content") {
            context.contentResolver.delete(uri, null, null)
        } else {
            File(uri.path.orEmpty()).delete()
        }
    }.onFailure { Log.w(TAG, "Could not remove partial download", it) }
}

private fun parseContentRangeTotal(contentRange: String?): Long {
    if (contentRange.isNullOrBlank()) return 0L
    val totalPart = contentRange.substringAfter('/', "").trim()
    return totalPart.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
}

// ── 断点续传的内容一致性判定 ──────────────────────────────────
// 背景：自动重试会在加速节点之间轮换（见 downloadFileWithProgress）。第 1 轮从
// 节点 A 下到 60% 断流，第 2 轮换节点 B 只发 `Range: bytes=<60%>-`。若 B 的缓存
// 是另一个版本的同名资产（release 更新、节点缓存新旧不一），服务器会老老实实
// 返回 206 + 新版本的后 40%，客户端 append 后就是「旧版前段 + 新版后段」的
// 混合文件。有 sha256 的来源会校验失败白下一整轮；没有指纹的组件下载则直接
// 当作成功装进去。
//
// 三道防线：If-Range（让服务器自己拒绝）、Content-Range 起点比对（抓
// 忽略 If-Range 的代理）、响应 ETag 比对（抓 ETag 变了但仍返回 206 的实现）。

/** 续传响应是否可用 */
internal enum class ResumeVerdict {
    /** 服务端返回的正是请求的那一段，可以追加写 */
    APPEND,

    /** 服务端从头返回（200，或不认识 Range），丢弃旧偏移从 0 写 */
    RESTART_FROM_SERVER,

    /** 服务端给了 206，但内容与本地已有部分不是同一份/不是同一位置，必须删掉重下 */
    DISCARD_PARTIAL
}

private val CONTENT_RANGE_START = Regex("""bytes\s+(\d+)-(\d+)/""", RegexOption.IGNORE_CASE)

/** 解析 Content-Range 的起始偏移（"bytes 1024-2047/4096" → 1024）；解析不出返回 -1 */
internal fun parseContentRangeStart(contentRange: String?): Long {
    if (contentRange.isNullOrBlank()) return -1L
    val m = CONTENT_RANGE_START.find(contentRange.trim()) ?: return -1L
    return m.groupValues[1].toLongOrNull() ?: -1L
}

/**
 * 比较两个 ETag 是否表示同一份内容。
 * 忽略 W/ 弱标记与引号差异：代理层常把 `"abc"` 改写成 `abc` 或 `W/"abc"`，
 * 但值本身不变——这种差异不代表内容变了，不该触发重新下载几个 GB。
 */
internal fun etagSameContent(a: String?, b: String?): Boolean {
    fun norm(v: String?): String =
        (v ?: "").trim().removePrefix("W/").removePrefix("w/").trim('"').trim()
    val left = norm(a)
    val right = norm(b)
    if (left.isEmpty() || right.isEmpty()) return true // 缺一边就无从比较，不阻断
    return left == right
}

/**
 * 判定一次"带 Range 的响应"能否直接追加写。
 *
 * - 没请求 Range（offset<=0）→ 只可能是从头返回；
 * - 非 206 → 服务端忽略了 Range，从 0 重写（已有逻辑处理 Toast 与进度归零）；
 * - 206 但 Content-Range 起点与请求偏移不符 → 数据是错位的，追加会写出畸形文件；
 * - 206 但 ETag 与首段记录的不同 → 这份文件换了内容，前段不能要了；
 * - 换了节点、本地有指纹、响应却没给指纹 → 无从证明是同一份，按最坏情况处理。
 *   这条是为"节点剥掉 ETag 头但仍照办 Range"的代理准备的：此时前两道防线都失效。
 */
internal fun judgeResumeResponse(
    requestedOffset: Long,
    responseCode: Int,
    contentRangeStart: Long,
    responseEtag: String?,
    storedEtag: String?,
    nodeChanged: Boolean = false
): ResumeVerdict {
    if (requestedOffset <= 0L) return ResumeVerdict.RESTART_FROM_SERVER
    if (responseCode != 206) return ResumeVerdict.RESTART_FROM_SERVER
    if (contentRangeStart >= 0L && contentRangeStart != requestedOffset) {
        return ResumeVerdict.DISCARD_PARTIAL
    }
    if (nodeChanged && !storedEtag.isNullOrBlank() && responseEtag.isNullOrBlank()) {
        return ResumeVerdict.DISCARD_PARTIAL
    }
    if (!etagSameContent(responseEtag, storedEtag)) {
        return ResumeVerdict.DISCARD_PARTIAL
    }
    return ResumeVerdict.APPEND
}

/**
 * 有没有可以用来判断"还是不是同一份文件"的依据。
 *
 * 没有依据时，跨节点续传必须放弃——两个节点给出不同版本的片段时，客户端
 * 无从分辨。同节点内重试仍可续传（同一节点的同一 URL 内容稳定）。
 */
internal fun hasResumeValidator(etag: String, lastModified: String): Boolean =
    etag.isNotBlank() || lastModified.isNotBlank()

/**
 * 生成 If-Range 头的值。RFC 7233 要求强校验器：优先用非弱 ETag，
 * 没有则退回 Last-Modified（HTTP 日期，精度 1 秒）。
 */
internal fun ifRangeValue(etag: String, lastModified: String): String? {
    val strong = etag.trim()
    if (strong.isNotEmpty() && !strong.startsWith("W/") && !strong.startsWith("w/")) return strong
    val lm = lastModified.trim()
    return lm.ifEmpty { null }
}

// ── 下载完整性校验 ────────────────────────────────────────────
// 背景：App 的下载流量会经过第三方加速节点，文件在传输途中存在被替换/损坏的可能。
// 发布方（GitHub Release）会提供 sha256 指纹，下载完成后比对一次即可发现异常。
// 未提供指纹时跳过校验，保持原有行为，不影响任何旧数据源。

/** 校验失败专用异常：内容本身不对，重试同一份也没有意义，调用方据此跳过自动重试 */
private class IntegrityMismatchException(val fileName: String) : Exception(appStr(R.string.err_integrity_mismatch_fmt, fileName))

/**
 * 把发布方给的指纹规范化为 64 位小写十六进制。
 * 兼容 "sha256:abcd..."、"SHA256:ABCD..."、"abcd..." 三种写法；
 * 格式不认识时返回 null（视为"未提供"，不阻断下载）。
 */
private fun normalizeSha256(digest: String?): String? {
    val text = digest?.trim().orEmpty().lowercase()
    if (text.isBlank()) return null
    val hex = if (text.startsWith("sha256:")) text.removePrefix("sha256:") else text
    if (hex.length != 64) return null
    return hex.takeIf { value -> value.all { it in '0'..'9' || it in 'a'..'f' } }
}

/** 计算已落盘文件的 SHA-256（十六进制小写）；读取失败返回 null */
private fun sha256Of(context: Context, uri: Uri): String? = runCatching {
    val md = java.security.MessageDigest.getInstance("SHA-256")
    val input = context.contentResolver.openInputStream(uri) ?: return null
    input.use { stream ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = stream.read(buffer)
            if (read <= 0) break
            md.update(buffer, 0, read)
        }
    }
    md.digest().joinToString("") { byte -> "%02x".format(byte) }
}.getOrNull()


private fun outputPath(uri: Uri): String {
    return if (uri.scheme == "content") {
        uri.toString()
    } else {
        File(uri.path ?: throw IOException("Invalid output path")).absolutePath
    }
}

/**
 * 从加速 URL 中还原原始 GitHub URL。
 * 加速 URL 格式：https://proxy-domain/https://github.com/...
 * 如果不是加速 URL（不包含代理域名），返回 null。
 */
private fun extractOriginalUrlIfAccelerated(acceleratedUrl: String): String? {
    // 检查是否包含代理域名前缀（第二个 https:// 之前的部分是代理域名）
    val httpsIndex = acceleratedUrl.indexOf("https://", 1)
    val httpIndex = acceleratedUrl.indexOf("http://", 1)
    val originalIndex = when {
        httpsIndex > 0 -> httpsIndex
        httpIndex > 0 -> httpIndex
        else -> return null
    }
    val originalUrl = acceleratedUrl.substring(originalIndex)
    // 验证还原后的 URL 确实是 GitHub 域名
    return if (Accelerator.isGithubUrl(originalUrl)) originalUrl else null
}

private suspend fun transferExistingDownload(
    context: Context,
    state: DownloadsManager.ActiveDownload,
    resume: Boolean,
    urlOverride: String? = null,
    /** 发布方提供的 sha256（"sha256:..." 或裸十六进制）；为空表示不校验 */
    expectedSha256: String? = null,
    /** 本轮请求的节点是否与上一轮不同；跨节点续传需要更严的内容校验 */
    nodeChanged: Boolean = false
): Boolean = withContext(Dispatchers.IO) transfer@{
    val fileName = state.fileName
    val key = state.key
    val outputUri = state.outputUri.takeIf { it.isNotBlank() }?.let(Uri::parse)
        ?: run {
            withContext(Dispatchers.Main) {
                DownloadsManager.failDownload(key)
                Toast.makeText(context, "Cannot resume $fileName: partial file is missing", Toast.LENGTH_LONG).show()
            }
            return@transfer false
        }

    val control = DownloadControl()
    downloadControls[key] = control

    try {
        var requestedOffset = if (resume) state.downloadedBytes.coerceAtLeast(0L) else 0L
        val requestBuilder = Request.Builder()
            .url(urlOverride ?: state.url)
            .header("User-Agent", "EmuBox-Android/1.0")
            .header("Accept-Encoding", "identity")

        if (requestedOffset > 0L) {
            requestBuilder.header("Range", "bytes=$requestedOffset-")
            // If-Range：把首段的 ETag/Last-Modified 交回服务器。内容若是同一份，
            // 服务器回 206 续传；换了内容则回 200 全量，客户端据此从 0 重写。
            // 这是三道防线里唯一能省掉流量的一道——其余两道只能事后丢弃。
            ifRangeValue(state.etag, state.lastModified)?.let { validator ->
                requestBuilder.header("If-Range", validator)
            }
        }

        withContext(Dispatchers.Main) {
            DownloadsManager.markConnecting(key)
        }

        val call = downloadClient.newCall(requestBuilder.build())
        control.call = call

        call.execute().use { response ->
            if (!response.isSuccessful) {
                // 416 Range Not Satisfiable：请求偏移已超出文件大小 = 文件此前已写完整
                // （下载完成但状态回写被打断）。先校验本地文件实际字节数：
                // 本地 >= 请求偏移才收尾；本地缺失/不足（如服务器 asset 被替换变小、
                // 或部分文件被系统清理）→ 删掉 partial 从头下载，杜绝伪完成死文件。
                if (response.code == 416 && requestedOffset > 0L) {
                    val localBytes = outputFileSize(context, outputUri)
                    // 416 响应会带 `Content-Range: bytes */<总长>`。本地字节数与服务器
                    // 报的总长一致，才能认定"文件此前已写完整"；不一致说明服务器上的
                    // 资产换了（被替换成更大的版本），本地那份是旧版残片——继续当成
                    // 完成会把旧文件装给用户。
                    val serverTotal = parseContentRangeTotal(response.header("Content-Range"))
                    val sizeMatchesServer = serverTotal <= 0L || localBytes == serverTotal
                    if (localBytes >= requestedOffset && sizeMatchesServer) {
                        forceFreshResume.remove(key)
                        withContext(Dispatchers.Main) {
                            DownloadsManager.completeDownload(
                                key,
                                outputPath(outputUri),
                                requestedOffset,
                                state.subPath
                            )
                            Toast.makeText(context, "Download complete: $fileName", Toast.LENGTH_LONG).show()
                        }
                        return@transfer true
                    }
                    deletePartialOutput(context, outputUri)
                    // 关键：标记该文件强制从头下载，下一轮 resume=false 不再带 Range，
                    // 否则重试循环会 416→删→再 416 死循环（用户实测根因）。
                    forceFreshResume[key] = true
                    val reason = if (!sizeMatchesServer) {
                        "服务器上的文件已变（本地 ${localBytes}B / 服务器 ${serverTotal}B），已清空重下"
                    } else {
                        "HTTP 416 续传偏移与本地不符，已清空，下一轮从头下载"
                    }
                    withContext(Dispatchers.Main) {
                        DownloadsManager.setLastError(key, reason)
                    }
                    throw IOException("HTTP 416 partial mismatch")
                }
                withContext(Dispatchers.Main) {
                    DownloadsManager.setLastError(key, "HTTP ${response.code}")
                }
                throw IOException("HTTP ${response.code}")
            }

            val body = response.body ?: throw IOException("No data received")

            // 三道防线的第 2、3 道：即使节点无视 If-Range 仍回了 206，
            // 也要核对"给的确实是我要的那一段、而且还是同一份文件"。
            val verdict = judgeResumeResponse(
                requestedOffset = requestedOffset,
                responseCode = response.code,
                contentRangeStart = parseContentRangeStart(response.header("Content-Range")),
                responseEtag = response.header("ETag"),
                storedEtag = state.etag,
                nodeChanged = nodeChanged
            )

            if (verdict == ResumeVerdict.DISCARD_PARTIAL) {
                // 前段与后段不是同一份文件：拼下去只会得到坏文件，删掉从头下。
                deletePartialOutput(context, outputUri)
                forceFreshResume[key] = true
                Log.w(
                    TAG,
                    "续传内容不一致，丢弃 partial：$key 请求偏移=$requestedOffset " +
                        "Content-Range=${response.header("Content-Range")} " +
                        "ETag=${response.header("ETag")} 记录=${state.etag}"
                )
                withContext(Dispatchers.Main) {
                    DownloadsManager.setLastError(key, "续传内容与已下载部分不一致，已清空，下一轮从头下载")
                }
                throw IOException(appStr(R.string.err_resume_mismatch))
            }

            val serverAcceptedResume = verdict == ResumeVerdict.APPEND

            // Some hosts ignore Range and return 200. Truncate and safely restart instead of
            // appending a full response to an existing partial file.
            if (requestedOffset > 0L && !serverAcceptedResume) {
                requestedOffset = 0L
                withContext(Dispatchers.Main) {
                    DownloadsManager.updateProgress(key, 0L)
                    Toast.makeText(
                        context,
                        "This source cannot resume $fileName; restarting from 0%",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }

            // 记下这份文件的指纹：下一轮换节点时用得上，进程被杀重启后也还在（随活动表持久化）。
            // 放在开写之前——哪怕这一轮又断流，指纹也要留下供下一轮比对。
            withContext(Dispatchers.Main) {
                // 从 0 重写时先把显示进度拉回去：否则界面停在 60% 不动，
                // 直到第一批字节到达才跳变，容易被当成卡死。
                if (requestedOffset == 0L && state.downloadedBytes > 0L) {
                    DownloadsManager.updateProgress(key, 0L)
                }
                DownloadsManager.updateValidators(
                    key,
                    response.header("ETag"),
                    response.header("Last-Modified")
                )
            }

            val bodyLength = body.contentLength().coerceAtLeast(0L)
            val contentRangeTotal = parseContentRangeTotal(response.header("Content-Range"))
            val totalBytes = when {
                contentRangeTotal > 0L -> contentRangeTotal
                bodyLength > 0L && requestedOffset > 0L -> requestedOffset + bodyLength
                else -> bodyLength
            }

            withContext(Dispatchers.Main) {
                DownloadsManager.updateTotalBytes(key, totalBytes)
                DownloadsManager.markDownloading(key)
            }

            val totalWritten = body.byteStream().use { input ->
                openOutputStream(context, outputUri, append = requestedOffset > 0L).use { output ->
                    copyWithProgress(
                        input = input,
                        output = output,
                        key = key,
                        control = control,
                        startingBytes = requestedOffset
                    )
                }
            }

            if (control.cancelled) throw CancellationException("Download cancelled")
            if (control.paused) throw DownloadPausedException()

            // ── 完整性校验（仅在发布方提供 sha256 时执行）──
            // 放在"写完 → 发布到媒体库"之间：此时文件完整、尚未标记成功，
            // 校验不通过可直接删掉，用户不会看到"下载完成"后又消失。
            val expected = normalizeSha256(expectedSha256)
            if (expected != null) {
                val actual = sha256Of(context, outputUri)
                if (actual == null || !actual.equals(expected, ignoreCase = true)) {
                    Log.e(TAG, "完整性校验失败 fileName=$fileName expected=$expected actual=$actual")
                    deletePartialOutput(context, outputUri)
                    withContext(Dispatchers.Main) {
                        // 错误原因通过 failDownload 的 error 参数带入，别在之后单独
                        // setLastError(key)——那时记录已被删除，调用是空转。
                        DownloadsManager.failDownload(
                            key,
                            "文件校验失败：内容与发布方指纹不一致，可能被篡改或传输损坏，已删除",
                            forceFail = true
                        )
                        Toast.makeText(
                            context,
                            appStringFor(context, SettingsManager.getAppLanguage(), R.string.dl_verify_failed_deleted, fileName),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                    throw IntegrityMismatchException(fileName)
                }
                Log.i(TAG, "完整性校验通过：$fileName")
            }

            publishMediaStoreFile(context, outputUri, state.usesMediaStore)
            withContext(Dispatchers.Main) {
                runCatching {
                    forceFreshResume.remove(key)
                    DownloadsManager.completeDownload(key, outputPath(outputUri), totalWritten, state.subPath)
                    Toast.makeText(context, "Download complete: $fileName", Toast.LENGTH_LONG).show()
                }.onFailure { e ->
                    // 记录回写失败：先删掉已写文件再标记失败，防止"无记录+磁盘有文件"的死文件
                    Log.e(TAG, "completeDownload 回写失败，清理文件防死文件", e)
                    deletePartialOutput(context, outputUri)
                    DownloadsManager.failDownload(key)
                }
            }
            return@transfer true
        }
    } catch (_: DownloadPausedException) {
        // Keep the partial URI + byte count. It can be resumed after app/process recreation.
        withContext(NonCancellable + Dispatchers.Main) {
            DownloadsManager.pauseDownload(key)
        }
        return@transfer false
    } catch (cancelled: CancellationException) {
        if (control.cancelled) {
            withContext(NonCancellable + Dispatchers.IO) {
                deletePartialOutput(context, outputUri)
            }
            withContext(NonCancellable + Dispatchers.Main) {
                DownloadsManager.failDownload(key)
                Toast.makeText(context, "Download cancelled: $fileName", Toast.LENGTH_SHORT).show()
            }
            return@transfer false
        } else {
            // Activity/process lifecycle cancellation should preserve the partial download.
            withContext(NonCancellable + Dispatchers.Main) {
                DownloadsManager.pauseDownload(key)
            }
            throw cancelled
        }
    } catch (error: Exception) {
        when {
            // 完整性校验失败：文件与状态已在写入完成处清理，这里向上抛出，
            // 由 downloadFileWithProgress 识别并跳过自动重试（重下同一份没有意义）
            error is IntegrityMismatchException -> throw error

            control.paused -> {
                withContext(NonCancellable + Dispatchers.Main) {
                    DownloadsManager.pauseDownload(key)
                }
                return@transfer false
            }

            control.cancelled -> {
                deletePartialOutput(context, outputUri)
                withContext(Dispatchers.Main) {
                    DownloadsManager.failDownload(key)
                    Toast.makeText(context, "Download cancelled: $fileName", Toast.LENGTH_SHORT).show()
                }
                return@transfer false
            }

            else -> {
                // 网络/服务器错误：保留已下载的部分文件，交由调用方决定重试续传或放弃
                // （不要在这里删除 partial，否则断点续传与自动重试失去意义）
                Log.e(TAG, "Download failed: ${state.url}", error)
                val brief = (error.message ?: error.javaClass.simpleName).take(120)
                withContext(Dispatchers.Main) {
                    DownloadsManager.setLastError(key, brief)
                }
                return@transfer false
            }
        }
    } finally {
        control.call = null
        downloadControls.remove(key, control)
    }
    return@transfer false
}

private suspend fun downloadFileWithProgress(
    context: Context,
    url: String,
    originalDesiredName: String,
    subPath: String,
    originalUrl: String? = null,
    /** 发布方提供的 sha256；为空表示该来源不提供指纹，跳过校验 */
    expectedSha256: String? = null
) = withContext(Dispatchers.IO) download@{
    val folderUri = SettingsManager.getDownloadFolderUri()?.let(Uri::parse)
    val uniqueFileName = getUniqueFileName(context, folderUri, originalDesiredName, subPath)
    val key = activeDownloadKey(uniqueFileName, subPath)

    // 同一文件连点两次：getUniqueFileName 只在同一 subPath 内查重，两次会拿到同一个
    // 名字，这里必须拦住——否则会建两个 outputUri、两条流往同一个 key 写进度。
    if (withContext(Dispatchers.Main) { DownloadsManager.isActive(key, subPath) }) {
        Log.i(TAG, "已在下载中，忽略重复请求：$key")
        withContext(Dispatchers.Main) {
            Toast.makeText(context, "Already downloading: $uniqueFileName", Toast.LENGTH_SHORT).show()
        }
        return@download
    }

    val usesMediaStore = folderUri == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
    val outputUri = createOutputUri(context, folderUri, uniqueFileName, subPath)

    if (outputUri == null) {
        // 最常见的根因是没给「所有文件访问」权限：明确告诉用户去开，
        // 而不是丢一句 "Cannot create output file" 让人以为是网络问题
        val missingPermission = !StorageAccess.hasAccess(context)
        val message = if (missingPermission) {
            appStringFor(
                context,
                SettingsManager.getAppLanguage(),
                R.string.download_perm_missing
            )
        } else {
            "Cannot create output file: $originalDesiredName"
        }
        withContext(Dispatchers.Main) {
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
        return@download
    }

    withContext(Dispatchers.Main) {
        DownloadsManager.startDownload(
            fileName = uniqueFileName,
            url = url,
            outputUri = outputUri.toString(),
            usesMediaStore = usesMediaStore,
            subPath = subPath,
            // 项目归属靠原始直链解析，url 可能已被改写成代理域名
            sourceUrl = originalUrl ?: extractOriginalUrlIfAccelerated(url) ?: url
        )
        Toast.makeText(context, "Download started: $uniqueFileName", Toast.LENGTH_SHORT).show()
    }

    val state = withContext(Dispatchers.Main) {
        DownloadsManager.activeDownloads[key]
    } ?: return@download

    // ── 自动重试 + 加速/直连自动切换（配合断点续传）────────────
    // 网络抖动（移动网络/代理不稳定）时自动续传重试，最多 MAX_ATTEMPTS 次；
    // 加速源连续失败后自动切换到直连，直连失败再换回加速，直至用尽次数。
    val directUrl = originalUrl ?: extractOriginalUrlIfAccelerated(url)
    val hasFallback = directUrl != null && !url.equals(directUrl, ignoreCase = true)
    // 大陆网络 GitHub 直连往往不可达：加速节点失败后应【轮换下一个加速节点】，
    // 全部加速节点试完才回退直连，避免"失败即切直连=自杀"。
    val failedNodeIds = mutableSetOf<String>()
    val MAX_ATTEMPTS = 6
    var success = false
    var lastErrorUrl: String? = null
    var previousNodeId: String? = null

    for (attempt in 1..MAX_ATTEMPTS) {
        // 每轮从 DownloadsManager 取最新状态（保留已下载字节，支持续传）
        val current = withContext(Dispatchers.Main) {
            DownloadsManager.activeDownloads[key]
        } ?: return@download

        // 本轮节点选择（多加速节点轮换）：
        //  ① 当前最优加速节点（getActiveNode，首次优先）未失败过 → 用它
        //  ② 失败过 → 换下一个未尝试的加速节点
        //  ③ 所有加速节点都试过 → 直连兜底（最后机会）
        // 同时 honor 会话级加速黑名单（已拉黑的节点跳过）。
        val activeNode = Accelerator.getActiveNode()
        val activeId = activeNode.id
        val (targetUrl, usedNodeId) = when {
            activeId != Accelerator.DIRECT_NODE.id && activeId !in failedNodeIds && activeId !in accelBlacklistHosts ->
                Accelerator.rewriteWith(url, activeNode) to activeId
            else -> {
                val next = Accelerator.nextAccelNode(failedNodeIds + activeId + accelBlacklistHosts)
                if (next != null) Accelerator.rewriteWith(url, next) to next.id
                else (directUrl ?: url) to "direct"
            }
        }

        if (targetUrl != lastErrorUrl) {
            Log.i(TAG, "下载重试第 $attempt/$MAX_ATTEMPTS 次，来源: $usedNodeId : $targetUrl")
            withContext(Dispatchers.Main) {
                DownloadsManager.updateUrl(key, targetUrl)
            }
            lastErrorUrl = targetUrl
        }

        // 第 1 次全新下载；失败后保留 partial，后续轮次续传。
        // 换节点续传的前提是"能证明还是同一份文件"：有 ETag/Last-Modified 才续。
        // 没有指纹时（老记录、剥头的源），跨节点一律从头下——省下的流量不值得
        // 换来一个"旧前段 + 新后段"的坏文件。
        val forceFresh = forceFreshResume[key] == true
        val nodeChanged = previousNodeId != null && previousNodeId != usedNodeId
        val canResume = hasResumeValidator(current.etag, current.lastModified) || !nodeChanged
        val resumeThisRound = attempt > 1 && !forceFresh && canResume
        if (attempt > 1 && !resumeThisRound && !forceFresh) {
            Log.i(
                TAG,
                "换节点且无内容指纹（etag='${current.etag}' lastModified='${current.lastModified}'），" +
                    "放弃续传，本轮从 0 下载：$uniqueFileName"
            )
        }
        success = try {
            transferExistingDownload(
                context,
                current,
                resume = resumeThisRound,
                urlOverride = targetUrl,
                expectedSha256 = expectedSha256,
                nodeChanged = nodeChanged
            )
        } catch (_: IntegrityMismatchException) {
            // 指纹不一致：文件内容本身有问题，换节点/重试都只会重复下载同一份错误内容。
            // 文件与状态已由 transferExistingDownload 清理并标记失败，这里直接结束。
            Log.w(TAG, "完整性校验失败，跳过重试：$uniqueFileName")
            return@download
        }
        if (success) break
        previousNodeId = usedNodeId

        // 网络失败且本轮用的是加速节点 → 本轮内轮换下一个节点；
        // 同一加速节点连续多文件失败再入会话黑名单（防风控节点反复占用）。
        if (!success && usedNodeId != "direct") {
            failedNodeIds.add(usedNodeId)
            accelFailCounts[usedNodeId] = (accelFailCounts[usedNodeId] ?: 0) + 1
            if ((accelFailCounts[usedNodeId] ?: 0) >= 3) {
                accelBlacklistHosts.add(usedNodeId)
                Log.i(TAG, "加速节点 $usedNodeId 连续 3 次失败，加入会话黑名单")
            }
            Log.i(TAG, "加速节点 $usedNodeId 失败，已换节点，剩余候选: ${Accelerator.nextAccelNode(failedNodeIds)?.id ?: "无（最后直连兜底）"}")
        }

        // 主动暂停/取消时不自动重试（transfer 内部已处理状态）
        val control = downloadControls[key]
        if (control?.paused == true || control?.cancelled == true) break

        if (attempt < MAX_ATTEMPTS) {
            // 指数退避：1s → 2s → 4s → 8s → 16s → 32s（最后一次），累计最多约 63 秒
            val backoffMs = (1L shl (attempt - 1)) * 1000L
            Log.i(TAG, "下载失败，${backoffMs / 1000}s 后重试（第 ${attempt + 1}/$MAX_ATTEMPTS 次）")
            withContext(Dispatchers.Main) {
                Toast.makeText(context, appStringFor(context, SettingsManager.getAppLanguage(), R.string.dl_retry_in, (backoffMs / 1000).toInt(), attempt + 1, MAX_ATTEMPTS), Toast.LENGTH_SHORT).show()
            }
            delay(backoffMs)
        }
    }

    if (!success) {
        // 重试全部用尽：清理 partial 并标记失败
        deletePartialOutput(context, outputUri)
        withContext(Dispatchers.Main) {
            DownloadsManager.failDownload(key)
            Toast.makeText(
                context,
                context.getString(R.string.toast_download_failed, uniqueFileName),
                Toast.LENGTH_LONG
            ).show()
        }
    }
}
