package com.emubox.app

import android.widget.Toast
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.ui.platform.LocalContext
import java.io.File
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.emubox.drivercheck.DriverCheck
import com.emubox.drivercheck.PatternCheck
import com.emubox.drivercheck.RenderReport
import com.emubox.drivercheck.ui.DriverCheckSheet
import com.emubox.drivercheck.ui.DriverCheckState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * 一个可被实测的目标驱动。
 *
 * @param id 下载记录 id，用于 DriverExtractor 的缓存目录
 * @param label 展示名（通常取包文件名）
 * @param packagePath 驱动包本地路径或 content:// URI，需要时才会解压取 .so
 */
data class DriverTarget(
    val id: String,
    val label: String,
    val packagePath: String,
)

/**
 * 驱动渲染实测入口（自研内核，闭源 AAR）。
 *
 * 与旧的「渲染测试」区别：旧链路只回一行 FPS 文字，驱动画错了也看不出；
 * 这里把回读的像素直接铺成图，配 N 项图案断言，问题驱动会显示成一张错图。
 *
 * 两种取驱动方式：
 * - 不选驱动（默认「系统驱动」）走系统 libvulkan.so.1；
 * - 选中某个已下载驱动则用 dlopen 直接加载它的 .so，绕开系统 loader。
 *   后者在 App 进程内可能被 namespace/SELinux 拒绝，失败时报告里带 dlerror 原文，
 *   那本身就是有用的信息（说明该驱动不能裸加载，必须走 AdrenoTools 注入）。
 */
/**
 * 失败细节三行：失败步骤（为空时回退全部步骤）、缺失依赖、已加载依赖。
 * 从 DriverRenderCheckCard 提出，正文只管调用，函数行数上限（≤300）不放宽。
 */
@Composable
private fun DriverFailureDetails(report: RenderReport) {
    val failedSteps = report.failedSteps.ifEmpty { report.steps }
    if (failedSteps.isNotEmpty()) {
        Text(
            appString(
                R.string.driver_check_failed_steps,
                failedSteps.joinToString("；") { "${it.name}：${it.detail}" },
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (report.depsMissing.isNotEmpty()) {
        Text(
            appString(
                R.string.driver_check_failed_deps_missing,
                report.depsMissing.joinToString("、"),
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (report.depsLoaded.isNotEmpty()) {
        Text(
            appString(
                R.string.driver_check_failed_deps_loaded,
                report.depsLoaded.joinToString("、"),
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** 注入兼容实测结果（adrenotools 包）：无图案图，只有渲染链数字 */
internal data class CompatRenderResult(
    val ok: Boolean,
    val fps: Double = 0.0,
    val readbackOk: Boolean = false,
    val copyBandwidthGBs: Double = 0.0,
    val error: String = "",
)

/**
 * adrenotools 包（Turnip/PanVK）的注入兼容实测：独立进程走 fill+copy 渲染链。
 *
 * 为什么不走 13 项图案：图案断言需要图形管线，而 turnip 管线编译崩溃是实锤多次
 * （见 vulkan_collector.cpp 渲染测试·兼容模式注释），这里只验证「渲染/提交链可用」
 * （FPS + 读回 + 带宽），与驱动检测页同一链路、同一口径。
 */
private suspend fun runCompatRenderTest(
    context: android.content.Context,
    target: DriverTarget,
): CompatRenderResult = withContext(Dispatchers.IO) {
    try {
        val so = runCatching {
            val cached = DriverExtractor.getSoFile(context, target.id)?.takeIf { it.exists() }
            cached ?: runCatching {
                val uri = if (target.packagePath.startsWith("content://")) Uri.parse(target.packagePath)
                else Uri.fromFile(File(target.packagePath))
                DriverExtractor.extract(context, uri, target.id)
            }.getOrNull()
        }.getOrNull()
        if (so == null) return@withContext CompatRenderResult(false, error = appStr(R.string.err_unpack_no_so))
        val dir = (so.parent ?: so.absolutePath).ensureTrailingSlash()
        val name = so.name
        val tmp = File(context.filesDir, "adrenotools_tmp").apply { mkdirs() }.absolutePath.ensureTrailingSlash()
        val hook = context.applicationInfo.nativeLibraryDir
        val resultId = "rendercheck_${target.id}"
        DriverTestService.resultFile(context, resultId).delete()
        File(context.filesDir, "driver_test_${resultId}.started").delete()
        val intent = android.content.Intent(context, DriverTestService::class.java).apply {
            putExtra("driverDir", dir)
            putExtra("driverName", name)
            putExtra("tmpDir", tmp)
            putExtra("hookLibDir", hook)
            putExtra("resultId", resultId)
            putExtra("stage", "render")
        }
        context.startService(intent)
        val json = run {
            val deadline = System.currentTimeMillis() + 25_000L
            while (System.currentTimeMillis() < deadline) {
                val rf = DriverTestService.resultFile(context, resultId)
                if (rf.exists()) {
                    val raw = rf.readText()
                    if (raw.isNotBlank()) {
                        rf.delete()
                        return@run org.json.JSONObject(raw)
                    }
                }
                kotlinx.coroutines.delay(300)
            }
            null
        }
        if (json == null) {
            val cause = classifyNoResult(context, "渲染", resultId)
            val steps = File(context.filesDir, "driver_test_${resultId}.step")
                .takeIf { it.exists() }?.readLines()?.takeLast(8)?.joinToString(" > ").orEmpty()
            if (cause.timedOut) stopDriverTestService(context)
            return@withContext CompatRenderResult(
                false,
                error = cause.message + (if (steps.isNotEmpty()) appStringFor(context, SettingsManager.getAppLanguage(), R.string.driver_check_steps_suffix, steps) else "")
            )
        }
        val r = json.optJSONObject("render")
        if (r == null || !r.optBoolean("success", false)) {
            val msg = r?.optString("errorMessage")?.ifBlank { r.optString("errorCode") }
                ?: json.optString("errorMessage", appStr(R.string.err_unknown))
            val steps = File(context.filesDir, "driver_test_${resultId}.step")
                .takeIf { it.exists() }?.readLines()?.takeLast(8)?.joinToString(" > ").orEmpty()
            return@withContext CompatRenderResult(
                false,
                error = msg + (if (steps.isNotEmpty()) appStringFor(context, SettingsManager.getAppLanguage(), R.string.driver_check_steps_suffix, steps) else "")
            )
        }
        CompatRenderResult(
            ok = true,
            fps = r.optDouble("fps", 0.0),
            readbackOk = r.optBoolean("readbackOk", false),
            copyBandwidthGBs = r.optDouble("copyBandwidthGBs", 0.0),
        )
    } catch (e: Exception) {
        CompatRenderResult(false, error = e.message ?: e.javaClass.simpleName)
    }
}

/** 注入兼容结果的展示行：渲染链数字 + 为什么没有图，一次说清 */
@Composable
private fun CompatResultBlock(result: CompatRenderResult) {
    if (!result.ok) return
    Spacer(Modifier.height(2.dp))
    BenchRow(appString(R.string.compat_render_chain), "%.1f FPS".format(result.fps))
    BenchRow(appString(R.string.common_readback), if (result.readbackOk) appString(R.string.common_pass) else appString(R.string.common_fail))
    if (result.copyBandwidthGBs > 0) {
        BenchRow(appString(R.string.compat_copy_bandwidth), "%.1f GB/s".format(result.copyBandwidthGBs))
    }
    Text(
        appString(R.string.driver_check_compat_note),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
fun DriverRenderCheckCard(
    modifier: Modifier = Modifier,
    drivers: List<DriverTarget> = emptyList(),
    // 仅用于截图/预览测试注入已完成状态，正式调用保持默认 Idle
    initialState: DriverCheckState = DriverCheckState.Idle,
    // 跑分结果回传：设备指南与结论文案要用它显示「本机实测总分」
    onBenchResult: (BenchmarkResult) -> Unit = {},
) {
    var state by remember(initialState) { mutableStateOf(initialState) }
    var showSheet by remember { mutableStateOf(false) }
    // null = 系统驱动
    var selected by remember(drivers) { mutableStateOf<DriverTarget?>(null) }
    // 带宽/算力跑分：与出图共用同一个驱动库，结果跟着这张卡走
    var bench by remember { mutableStateOf<BenchmarkResult?>(null) }
    // 注入兼容实测结果（adrenotools 包）：无图，只有渲染链 FPS + 回读 + 带宽
    var compatResult by remember { mutableStateOf<CompatRenderResult?>(null) }
    // 最近一次报告：Failed 分支要拿 steps / depsMissing / depsLoaded 透出细节
    var lastReport by remember { mutableStateOf<RenderReport?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    // 各目标包的 meta：IO 线程解析出来只做类型门禁，不参与解压加载
    var metas by remember(drivers) { mutableStateOf<Map<String, DriverMetaParser.DriverMeta?>>(emptyMap()) }
    LaunchedEffect(drivers) {
        withContext(Dispatchers.IO) {
            metas = drivers.associate { t ->
                t.id to runCatching { DriverMetaParser.parse(context, t.packagePath) }.getOrNull()
            }
        }
    }
    fun verdictOf(t: DriverTarget): DriverDirectLoadGate.Verdict = DriverDirectLoadGate.verdict(metas[t.id])
    // 文案在 composable 上下文取好，onClick 里不能调 @Composable
    val exportLabel = appString(R.string.driver_check_export)
    val exportSubject = appString(R.string.driver_check_export_subject)
    val extractFailed = appString(R.string.driver_check_extract_failed)
    val gateAdrenotools = appString(R.string.driver_check_gate_adrenotools)
    val gateVendor = appString(R.string.driver_check_gate_vendor)
    val gateBlocked = appString(R.string.driver_check_gate_blocked)

    fun start() {
        val target = selected
        // 类型门禁（12-13 真机反馈后改分流）：仅厂商系统驱动挡（App 内无 root 环境测不了）；
        // adrenotools/Mesa 包（Turnip/PanVK）不再挡死——走注入兼容实测（独立进程，
        // fill+copy 渲染链），此前整类驱动在本卡「无法使用」是真机实测暴露的最大缺口。
        if (target != null && verdictOf(target) == DriverDirectLoadGate.Verdict.BLOCKED_VENDOR_SYSTEM) {
            state = DriverCheckState.Failed(String.format(gateBlocked, target.label, gateVendor))
            return
        }
        val useCompat = target != null && verdictOf(target) == DriverDirectLoadGate.Verdict.BLOCKED_ADRENOTOOLS
        state = DriverCheckState.Running
        bench = null
        compatResult = null
        scope.launch {
            if (useCompat) {
                val r = runCompatRenderTest(context, target!!)
                compatResult = r
                state = if (r.ok) DriverCheckState.Idle else DriverCheckState.Failed(r.error)
                return@launch
            }
            var soPath: String? = null
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    // 选中驱动时才解压取 .so，避免每次进页面都做重活
                    soPath = target?.let { t ->
                        val cached = DriverExtractor.getSoFile(context, t.id)?.takeIf { it.exists() }
                        val so = cached ?: runCatching {
                            val uri = if (t.packagePath.startsWith("content://")) Uri.parse(t.packagePath)
                            else Uri.fromFile(File(t.packagePath))
                            DriverExtractor.extract(context, uri, t.id)
                        }.getOrNull()
                        so?.absolutePath ?: error(extractFailed)
                    }
                    DriverCheck.run(driverPath = soPath)
                }
            }
            // 出图之后紧接着跑带宽/算力：同一份驱动、同一个进程，
            // 这样「能不能画对」和「画得多快」是一条结果，不再拆成两个入口。
            // 没出图或报告不通过时不再追跑跑分：失败驱动重复裸载只会再报一遍错。
            val producedImage = res.getOrNull()?.let { (bmp, report) -> bmp != null && report.ok } == true
            if (producedImage) {
                bench = withContext(Dispatchers.IO) {
                    runCatching {
                        BenchmarkResult.fromJson(NativeVulkanBridge.benchmarkVulkan(soPath))
                    }.getOrNull()
                }
                bench?.let { onBenchResult(it) }
            }
            state = res.fold(
                onSuccess = { (bmp, report) ->
                    lastReport = report
                    if (bmp == null && !report.ok) {
                        // 只存原始错误串，展示时再走本地化（协程内不能调 @Composable）
                        DriverCheckState.Failed(report.error)
                    } else {
                        DriverCheckState.Done(
                            image = bmp,
                            report = report,
                            checks = bmp?.let { DriverCheck.checkPattern(it) } ?: emptyList(),
                        )
                    }
                },
                onFailure = {
                    lastReport = null
                    DriverCheckState.Failed(it.message ?: it.javaClass.simpleName)
                },
            )
        }
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    appString(R.string.driver_check_title),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                val doneForExport = state as? DriverCheckState.Done
                if (doneForExport != null) {
                    TextButton(onClick = {
                        val log = buildLog(doneForExport.report, doneForExport.checks)
                        // 直接落盘到 Download/EmuBox/logs（或设置里选的目录），
                        // 不再走 ACTION_SEND —— 部分 ROM 会把纯文本分享当成浏览器搜索
                        val result = LogExporter.save(context, "emubox-drivercheck", log)
                        Toast.makeText(
                            context,
                            if (result.ok) appStringFor(context, SettingsManager.getAppLanguage(), R.string.driver_check_log_saved_fmt, result.displayPath)
                            else appStringFor(context, SettingsManager.getAppLanguage(), R.string.driver_check_log_failed_fmt, result.error ?: ""),
                            Toast.LENGTH_LONG
                        ).show()
                    }) {
                        Text(exportLabel)
                    }
                }
                TextButton(
                    onClick = {
                        showSheet = true
                        if (state !is DriverCheckState.Running) start()
                    },
                    enabled = state !is DriverCheckState.Running,
                ) {
                    Text(
                        appString(
                            if (state is DriverCheckState.Idle) R.string.driver_check_run
                            else R.string.driver_check_rerun
                        )
                    )
                }
            }
            // 驱动选择：系统驱动 / 已下载驱动。只有一个选项（系统）时整行隐藏，
            // 避免卡片在没有任何驱动的设备上多出一排无意义控件。
            if (drivers.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // 驱动选择 chip 走 FusionFilterChip：Material FilterChip 默认色板
                    // 与全库 chip 双样式并存，选中态还容易被 container 映射拖成灰底
                    FusionFilterChip(
                        label = appString(R.string.driver_check_use_system),
                        selected = selected == null,
                        onClick = {
                            selected = null
                            if (state !is DriverCheckState.Running) state = DriverCheckState.Idle
                        },
                        enabled = state !is DriverCheckState.Running,
                    )
                    drivers.forEach { d ->
                        val blocked = verdictOf(d) == DriverDirectLoadGate.Verdict.BLOCKED_VENDOR_SYSTEM
                        FusionFilterChip(
                            label = d.label,
                            selected = selected?.id == d.id,
                            onClick = {
                                if (blocked) return@FusionFilterChip
                                selected = d
                                if (state !is DriverCheckState.Running) state = DriverCheckState.Idle
                            },
                            enabled = state !is DriverCheckState.Running && !blocked,
                        )
                    }
                }
                // 被门禁拦下的驱动包：写明原因，避免用户以为是卡片坏了
                drivers.filter { verdictOf(it) == DriverDirectLoadGate.Verdict.BLOCKED_VENDOR_SYSTEM }.forEach { d ->
                    Text(
                        "${d.label}：" + appString(R.string.driver_check_gate_vendor),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(
                appString(R.string.driver_check_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val target = selected
            val statusText = when (val s = state) {
                is DriverCheckState.Done -> summary(s.report, s.checks.count { it.ok }, s.checks.size)
                is DriverCheckState.Failed -> appString(
                    R.string.driver_check_failed,
                    s.message.ifBlank { appString(R.string.driver_check_no_image) },
                )
                is DriverCheckState.Running -> appString(R.string.driver_check_running_label)
                else -> when {
                    compatResult?.ok == true -> appString(
                        R.string.driver_check_compat_fps,
                        "%.1f".format(compatResult!!.fps),
                        appString(if (compatResult!!.readbackOk) R.string.common_pass else R.string.common_fail),
                    )
                    target == null -> appString(R.string.driver_check_system_note)
                    verdictOf(target) == DriverDirectLoadGate.Verdict.BLOCKED_ADRENOTOOLS ->
                        appString(R.string.driver_check_compat_note)
                    else -> appString(R.string.driver_check_target_note, target.label)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (state is DriverCheckState.Running) {
                    CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelSmall,
                    color = when (state) {
                        is DriverCheckState.Failed -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }

            // 失败细节：报告里解析出来的步骤成败与依赖清单，原来只存了一行错误串，
            // 断在哪个阶段、缺哪些依赖在界面上完全看不出来。这里直接铺在卡片上。
            val failedReport = if (state is DriverCheckState.Failed) lastReport else null
            if (failedReport != null) DriverFailureDetails(report = failedReport)

            // 最近一次的图像直接贴在卡片里，不用打开抽屉也能看到画面
            val done = state as? DriverCheckState.Done
            val image: Bitmap? = done?.image
            if (image != null) {
                androidx.compose.foundation.Image(
                    bitmap = image.asImageBitmap(),
                    contentDescription = appString(R.string.driver_check_title),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(160.dp)
                        .clip(RoundedCornerShape(10.dp)),
                    contentScale = ContentScale.Fit,
                )
            }

            // 跑分：填充/拷贝带宽 + 计算吞吐 + 综合分。数字都来自 native 的
            // timestamp query，不做归一化，不同驱动之间可直接对比。
            bench?.let { b ->
                Spacer(Modifier.height(2.dp))
                if (b.success) {
                    BenchRow(appStr(R.string.bench_fill_bandwidth), "%.1f GB/s".format(b.fillBandwidthGBs))
                    BenchRow(appStr(R.string.bench_copy_bandwidth), "%.1f GB/s".format(b.copyBandwidthGBs))
                    if (b.computeGFLOPS > 0) BenchRow(appStr(R.string.bench_compute_gflops), "%.1f GFLOPS".format(b.computeGFLOPS))
                    BenchRow(appStr(R.string.bench_total_score), "${b.totalScore}")
                } else {
                    Text(
                        appString(R.string.drv_bench_unfinished, b.errorMessage ?: b.errorCode ?: appString(R.string.common_unknown)),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            compatResult?.let { CompatResultBlock(it) }
        }
    }

    if (showSheet) {
        DriverCheckSheet(
            state = state,
            onRun = { start() },
            onDismiss = { showSheet = false },
        )
    }
}

/** 左标签右数值的一行，跑分结果用 */
@Composable
private fun BenchRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(value, style = MaterialTheme.typography.labelSmall)
    }
}

/**
 * 驱动反馈日志（schema emubox.drivercheck/1）。
 *
 * 字段刻意对齐各家驱动 issue 模板常见项：设备型号 + SoC + Android 版本 + 驱动版本 +
 * Vulkan API 版本 + 渲染结论 + 逐步骤成败 + 逐项图案断言。纯 JSON，方便对方直接解析。
 */
private fun buildLog(report: RenderReport, checks: List<PatternCheck>): String {
    val root = JSONObject()
    root.put("schema", "emubox.drivercheck/1")
    root.put("generatedAt", System.currentTimeMillis())

    val device = JSONObject()
        .put("model", Build.MODEL)
        .put("manufacturer", Build.MANUFACTURER)
        .put("android", Build.VERSION.RELEASE)
        .put("sdk", Build.VERSION.SDK_INT)
        .put("abis", JSONArray(Build.SUPPORTED_ABIS.toList()))
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        device.put("soc", Build.SOC_MODEL)
        device.put("socManufacturer", Build.SOC_MANUFACTURER)
    }
    root.put("device", device)

    root.put("gpu", JSONObject()
        .put("name", report.deviceName)
        .put("driverVersion", report.driverVersion)
        .put("apiVersion", report.apiVersion)
        .put("vendorId", String.format("0x%04X", report.vendorId))
        .put("deviceId", String.format("0x%04X", report.deviceId)))

    root.put("render", JSONObject()
        .put("ok", report.ok)
        .put("error", report.error)
        .put("size", "${report.width}x${report.height}")
        .put("hash", report.hash)
        .put("hashRepeat", report.hashRepeat)
        .put("consistent", report.consistent)
        .put("msPerFrame", report.renderMs)
        .put("checksPassed", checks.count { it.ok })
        .put("checksTotal", checks.size))

    root.put("steps", JSONArray().apply {
        report.steps.forEach {
            put(JSONObject().put("name", it.name).put("ok", it.ok).put("detail", it.detail))
        }
    })
    root.put("checks", JSONArray().apply {
        checks.forEach {
            put(
                JSONObject()
                    .put("name", it.name)
                    .put("ok", it.ok)
                    .put("expected", it.expected)
                    .put("actual", it.actual)
            )
        }
    })
    root.put("depsLoaded", JSONArray().apply { report.depsLoaded.forEach { put(it) } })
    root.put("depsMissing", JSONArray().apply { report.depsMissing.forEach { put(it) } })
    return root.toString(2)
}

@Composable
private fun summary(report: RenderReport, passed: Int, total: Int): String {
    if (!report.ok) {
        return report.error.ifBlank { appString(R.string.driver_check_no_image) }
    }
    return appString(R.string.driver_check_summary, passed, total, report.renderMs)
}
