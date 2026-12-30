package com.emubox.app

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** 驱动注册表中的单个仓库条目 */
data class DriverRegistryEntry(
    val id: String,
    val name: String,
    val owner: String,
    val repo: String,
    val apiUrl: String,
    val gpuVendor: String,          // adreno / mali / xclipse
    val gpuArch: List<String>,      // 6xx,7xx,8xx / valhall-v9,valhall-v10,bifrost / rdna
    val gpuModels: List<String>,    // 具体型号，空=通用
    val driverType: String,         // turnip / panvk / radv / qualcomm / component
    val componentType: String? = null, // 组件分类（DXVK/VKD3D…），仅 driver_type=component
    val frontend: String?,          // Mali: CSF / JM，其他 null
    val targetEmulator: String,     // generic / winlator / eden
    val packageFormat: String,      // adpkg / zip / so / magisk / wcp
    val maturity: String,           // stable / beta / alpha / ci / experimental
    val stars: Int,
    /** 仓库最近推送时间（epoch ms，由 data/driver-registry.json 内置，CI 每日刷新） */
    val updatedAt: Long = 0L,
    /** 最新 release 版本号（CI 每日刷新，驱动更新提示数据源） */
    val latestTag: String = "",
    /** 最新 release 发布时间（epoch ms） */
    val latestDate: Long = 0L,
    /** 最新 release 发布说明（截断，CI 每日刷新） */
    val latestBody: String = "",
    val description: String,
    val notes: String,
    val companion: List<String>,    // 配套组件 id（指向 component 类型条目）
    val filters: Map<String, List<String>>,
    /** 资产名包含/排除规则（与 filters 同为 {分组: [关键词]}）；用于同仓多平台产物只放出目标包 */
    val assetIncludes: Map<String, List<String>> = emptyMap(),
    val assetExcludes: Map<String, List<String>> = emptyMap(),
    /** 严格过滤：只按 filters 精确匹配 release，禁用 turnip/mesa fallback 兜底与全量兜底
     *  （wrapper 类来源专用：仓库混装多种内容 release，如 winlator-contents / WinXclipse） */
    val strictFilter: Boolean = false,
    /** 已停更：仓库长期无推送，UI 标「已停更」，不再作为默认推荐源 */
    val archived: Boolean = false
)

/** 匹配结果 */
data class DriverMatchResult(
    val entry: DriverRegistryEntry,
    val score: Int,
    val recommended: Boolean,
    val matchReason: String
)

/**
 * 驱动注册表仓库：远程加载 data/driver-registry.json，根据设备 GPU 自动匹配。
 *
 */
object DriverRegistryRepository {

    /** 解析 {分组: [关键词]} 结构；filters / asset_includes / asset_excludes 共用 */
    private fun parseListMap(obj: JSONObject?): Map<String, List<String>> {
        val map = mutableMapOf<String, List<String>>()
        obj?.keys()?.forEach { key ->
            map[key] = obj.optJSONArray(key)?.let { ja ->
                (0 until ja.length()).map { ja.getString(it) }
            } ?: emptyList()
        }
        return map
    }

    private const val REGISTRY_URL_PRIMARY =
        "https://raw.githubusercontent.com/mihsian77/Emubox/main/data/driver-registry.json"
    private const val ASSETS_REGISTRY = "driver-registry.json"

    /** 成熟度排序权重，越小越优先 */
    private val MATURITY_ORDER = mapOf(
        "stable" to 0, "beta" to 1, "ci" to 2, "alpha" to 3, "experimental" to 4
    )

    /** 非驱动类型：这些条目归入组件专区，不参与驱动匹配 */
    val COMPONENT_TYPES = setOf("component", "companion")

    /** Mali 型号 → (架构, frontend) */
    private val MALI_ARCH_MAP = mapOf(
        // Bifrost, JM
        "G51" to ("bifrost" to "JM"),
        "G52" to ("bifrost" to "JM"),
        "G71" to ("bifrost" to "JM"),
        "G72" to ("bifrost" to "JM"),
        "G76" to ("bifrost" to "JM"),
        // Valhall v9, JM
        "G57" to ("valhall-v9" to "JM"),
        "G68" to ("valhall-v9" to "JM"),
        "G77" to ("valhall-v9" to "JM"),
        "G78" to ("valhall-v9" to "JM"),
        // Valhall v10+，CSF（Emubox 将 v10–v15 统一归入 valhall-v10 粗分类）
        "G310" to ("valhall-v10" to "CSF"),
        "G510" to ("valhall-v10" to "CSF"),
        "G610" to ("valhall-v10" to "CSF"),
        "G615" to ("valhall-v10" to "CSF"),
        "G620" to ("valhall-v10" to "CSF"),
        "G625" to ("valhall-v10" to "CSF"),
        "G710" to ("valhall-v10" to "CSF"),
        "G715" to ("valhall-v10" to "CSF"),
        "G720" to ("valhall-v10" to "CSF"),
        "G725" to ("valhall-v10" to "CSF"),
        "G920" to ("valhall-v10" to "CSF"),
        "G925" to ("valhall-v10" to "CSF"),
        "G1" to ("valhall-v10" to "CSF"),
        "G1-Pro" to ("valhall-v10" to "CSF"),
        "G1-Premium" to ("valhall-v10" to "CSF"),
        "G1-Ultra" to ("valhall-v10" to "CSF"),
        "G2-Ultra" to ("valhall-v10" to "CSF"),
        "G2-Ultra-NX" to ("valhall-v10" to "CSF")
    )

    /** 网络不可用时的全量兜底：读 App 内置 data/driver-registry.json（39 源），
     *  避免远程拉取失败后只剩几个硬编码源（用户实测"驱动仓库大量丢失"根因）。 */
    private var cachedAssets: List<DriverRegistryEntry>? = null
    fun loadFromAssets(context: Context?): List<DriverRegistryEntry>? {
        if (context == null) return null
        cachedAssets?.let { return it }
        return try {
            val body = context.assets.open(ASSETS_REGISTRY).bufferedReader().readText()
            parseRegistry(body)?.also { cachedAssets = it }
        } catch (_: Exception) {
            null
        }
    }

    @Volatile
    private var cachedEntries: List<DriverRegistryEntry>? = null

    /** 最近一次注册表加载来源：remote / jsdelivr / assets / fallback（供 UI 诊断） */
    @Volatile
    var lastLoadSource: String = "unknown"
        private set

    /** 加载注册表：多通道竞速取远程 → 内置 assets 全量（39 源）→ 硬编码兜底 */
    suspend fun load(forceRefresh: Boolean = false, context: Context? = null): List<DriverRegistryEntry> {
        cachedEntries?.let { if (!forceRefresh) return it }
        return withContext(Dispatchers.IO) {
            val fromRemote = RemoteData.fetchText(REGISTRY_URL_PRIMARY)?.let { parseRegistry(it) }
            if (fromRemote != null) {
                lastLoadSource = RemoteData.lastChannel
                cachedEntries = fromRemote
                return@withContext fromRemote
            }
            val fromAssets = loadFromAssets(context)
            if (fromAssets != null) {
                lastLoadSource = "assets"
                cachedEntries = fromAssets
                return@withContext fromAssets
            }
            lastLoadSource = "fallback"
            val fb = builtinFallback()
            cachedEntries = fb
            fb
        }
    }

    private fun parseRegistry(body: String): List<DriverRegistryEntry>? {
        return try {
            val json = JSONObject(body)
            val arr = json.optJSONArray("repositories") ?: JSONArray()
            // 容错解析：单个条目缺字段/类型异常时跳过该条目，不再让整个注册表
            // 加载失败（此前 StevenMXZ 缺 companion、Weab-chan 混入排行榜格式
            // 导致全量 null → 跌到硬编码兜底 3 源，是"源少了一大截"的根因）。
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val entry = runCatching {
                        DriverRegistryEntry(
                            id = o.optString("id"),
                            name = o.optString("name"),
                            owner = o.optString("owner"),
                            repo = o.optString("repo"),
                            apiUrl = o.optString("api_url"),
                            gpuVendor = o.optString("gpu_vendor"),
                            gpuArch = o.optJSONArray("gpu_arch")?.let { ja ->
                                (0 until ja.length()).map { ja.getString(it) }
                            } ?: emptyList(),
                            gpuModels = o.optJSONArray("gpu_models")?.let { ja ->
                                (0 until ja.length()).map { ja.getString(it) }
                            } ?: emptyList(),
                            driverType = o.optString("driver_type"),
                            componentType = if (o.isNull("component_type")) null
                                else o.optString("component_type").takeIf { it.isNotBlank() },
                            frontend = if (o.isNull("frontend")) null else o.optString("frontend"),
                            targetEmulator = o.optString("target_emulator", "generic"),
                            packageFormat = o.optString("package_format", "zip"),
                            maturity = o.optString("maturity", "experimental"),
                            stars = o.optInt("stars", 0),
                            updatedAt = parseIsoEpoch(o.optString("updated_at", "")),
                            latestTag = o.optString("latest_tag", ""),
                            latestDate = parseIsoEpoch(o.optString("latest_date", "")),
                            latestBody = o.optString("latest_body", ""),
                            description = o.optString("description", ""),
                            notes = o.optString("notes", ""),
                            companion = o.optJSONArray("companion")?.let { ja ->
                                (0 until ja.length()).map { ja.getString(it) }
                            } ?: emptyList(),
                            filters = parseListMap(o.optJSONObject("filters")),
                            assetIncludes = parseListMap(o.optJSONObject("asset_includes")),
                            assetExcludes = parseListMap(o.optJSONObject("asset_excludes")),
                            strictFilter = o.optBoolean("strict_filter", false),
                            archived = o.optBoolean("archived", false)
                        )
                    }.getOrNull()
                    if (entry != null) add(entry)
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 根据设备 GPU 信息匹配驱动，返回按推荐度排序的结果。
     *
     * 匹配优先级（修正：型号不命中不再排除，避免"整理的仓库不显示"）：
     * 1. GPU 厂商必须匹配
     * 2. 具体型号精确匹配（+100），不匹配不排除（特定型号源仅降排序）
     * 3. 架构系列匹配（+50）；架构不匹配仍显示但排序靠后（-50）
     * 4. 通用驱动（型号和架构都为空）（+20）
     * 5. Mali frontend 必须匹配（不匹配排除，架构差异真实不兼容）
     * 6. 成熟度权重 + star 数加权
     */
    fun match(deviceInfo: DeviceInfo?, entries: List<DriverRegistryEntry>): List<DriverMatchResult> {
        if (deviceInfo == null) return emptyList()

        val vendorKey = when (deviceInfo.gpuVendor) {
            GpuVendor.ADRENO -> "adreno"
            GpuVendor.MALI -> "mali"
            GpuVendor.XCLIPSE -> "xclipse"
            else -> return emptyList()
        }

        // Mali 型号归一化为 G 开头
        val maliModel = if (vendorKey == "mali") normalizeMaliModel(deviceInfo.gpuModel) else null
        val maliArchInfo = maliModel?.let { MALI_ARCH_MAP[it] }
        val adrenoArch = deviceInfo.adrenoSeries.takeIf { it != "unknown" }

        return entries
            .filter { it.gpuVendor == vendorKey && it.driverType !in COMPONENT_TYPES }
            .mapNotNull { entry ->
                var score = 0
                val reasons = mutableListOf<String>()

                // 型号精确匹配：命中加分，不命中不排除（仅降排序）
                if (entry.gpuModels.isNotEmpty()) {
                    val modelMatched = when (vendorKey) {
                        "mali" -> maliModel != null && entry.gpuModels.contains(maliModel)
                        else -> entry.gpuModels.contains(deviceInfo.gpuModel)
                    }
                    if (modelMatched) {
                        score += 100
                        // 只报命中的型号：整串支持列表从 610 开始，830 机型会把它误读成
                        // "匹配了 610"。命中值 + 支持总数，信息量不减又不误导。
                        val hitModel = if (vendorKey == "mali") maliModel else deviceInfo.gpuModel
                        reasons.add(appStr(R.string.reason_exact_gpu_fmt, hitModel ?: "", entry.gpuModels.size))
                    } else if (vendorKey == "xclipse") {
                        // Xclipse 条目存在两种型号口径：GPU 型号（940）与 Exynos SoC 型号
                        // （2200/2400）。设备侧只能读到 GPU 型号，SoC 口径的条目永远
                        // "不命中"——不扣分，只标注口径差异，避免被误判为「非本机型号」。
                        reasons.add(appStr(R.string.reason_supports_models_fmt, entry.gpuModels.joinToString("/")))
                    } else {
                        score -= 20
                        reasons.add(appStr(R.string.reason_supports_other_fmt, entry.gpuModels.joinToString("/")))
                    }
                }

                // 架构匹配：命中加分；不命中不排除，但降分放后面
                if (entry.gpuArch.isNotEmpty()) {
                    val archMatched = when (vendorKey) {
                        "mali" -> maliArchInfo != null && entry.gpuArch.contains(maliArchInfo.first)
                        "adreno" -> adrenoArch != null && entry.gpuArch.contains(adrenoArch)
                        "xclipse" -> entry.gpuArch.contains("rdna")
                        else -> false
                    }
                    if (archMatched) {
                        score += 50
                        reasons.add(appStr(R.string.reason_compat_arch_fmt, entry.gpuArch.joinToString("/")))
                    } else {
                        score -= 50
                        reasons.add(appStr(R.string.reason_arch_other_fmt, entry.gpuArch.joinToString("/")))
                    }
                } else if (entry.gpuModels.isEmpty()) {
                    // 通用驱动
                    score += 20
                    reasons.add(appStr(R.string.reason_generic_compat))
                }

                // Mali frontend 必须匹配（架构差异真实不兼容，排除）
                if (vendorKey == "mali" && entry.frontend != null) {
                    if (maliArchInfo == null || entry.frontend != maliArchInfo.second) {
                        return@mapNotNull null
                    }
                    score += 30
                    reasons.add(appStr(R.string.reason_frontend_fmt, entry.frontend))
                }

                // 成熟度加分（stable 最高）
                val maturityScore = 20 - (MATURITY_ORDER[entry.maturity] ?: 4) * 5
                score += maturityScore.coerceAtLeast(0)

                // Termux 专用源：不走容器路径，默认不推荐（降权），但不排除
                if (entry.targetEmulator == "termux") {
                    score -= 50
                    reasons.add(appStr(R.string.reason_termux_only))
                }

                // star 加权（每 100 star +1，上限 20）
                score += (entry.stars / 100).coerceAtMost(20)

                val recommended = score >= 100 &&
                    (entry.maturity == "stable" || entry.maturity == "beta" || entry.maturity == "ci")

                DriverMatchResult(
                    entry = entry,
                    score = score,
                    recommended = recommended,
                    matchReason = reasons.joinToString(" · ")
                )
            }
            .sortedWith(
                compareByDescending<DriverMatchResult> { it.recommended }
                    .thenByDescending { it.score }
                    .thenByDescending { it.entry.stars }
            )
    }

    /** 获取推荐驱动的配套组件（如 Mali 用户推荐 panDXVK） */
    fun companions(matched: List<DriverMatchResult>, entries: List<DriverRegistryEntry>): List<DriverRegistryEntry> {
        val companionIds = matched
            .filter { it.recommended }
            .flatMap { it.entry.companion }
            .toSet()
        return entries.filter { it.id in companionIds }
    }

    /**
     * 匹配设备专属的组件（归入组件专区对应分类）。
     *
     * 例如 Mali 设备返回 panDXVK（component_type=DXVK），调用方把它的
     * GitHub release 转成 Component 后合并进 DXVK 分类列表。
     * gpuModels/gpuArch 为空表示该 GPU 厂商通用；否则需型号/架构命中。
     */
    fun matchComponents(deviceInfo: DeviceInfo?, entries: List<DriverRegistryEntry>): List<DriverRegistryEntry> {
        if (deviceInfo == null) return emptyList()
        val vendorKey = when (deviceInfo.gpuVendor) {
            GpuVendor.ADRENO -> "adreno"
            GpuVendor.MALI -> "mali"
            GpuVendor.XCLIPSE -> "xclipse"
            else -> return emptyList()
        }

        val maliModel = if (vendorKey == "mali") normalizeMaliModel(deviceInfo.gpuModel) else null
        val maliArchInfo = maliModel?.let { MALI_ARCH_MAP[it] }
        val adrenoArch = deviceInfo.adrenoSeries.takeIf { it != "unknown" }

        return entries.filter { it.driverType == "component" && it.gpuVendor == vendorKey }
            .filter { entry ->
                // 指定了型号则必须命中
                if (entry.gpuModels.isNotEmpty()) {
                    val modelHit = when (vendorKey) {
                        "mali" -> maliModel != null && entry.gpuModels.contains(maliModel)
                        else -> entry.gpuModels.contains(deviceInfo.gpuModel)
                    }
                    if (!modelHit) return@filter false
                }
                // 指定了架构则必须命中
                if (entry.gpuArch.isNotEmpty()) {
                    val archHit = when (vendorKey) {
                        "mali" -> maliArchInfo != null && entry.gpuArch.contains(maliArchInfo.first)
                        "adreno" -> adrenoArch != null && entry.gpuArch.contains(adrenoArch)
                        else -> true
                    }
                    if (!archHit) return@filter false
                }
                true
            }
            .sortedBy { MATURITY_ORDER[it.maturity] ?: 4 }
    }

    /**
     * 将注册表驱动条目转换为现有 TurnipSource，复用 release 拉取与资产过滤逻辑。
     * Mali 型号在注册表中带 G 前缀（G57），detectGpuModel 返回纯数字（57），
     * supportedModels 需去掉 G 前缀才能被 compatibleTurnipSources 命中。
     *
     * filters 返回空：注册表源按类型归类，release 几乎都是驱动包，不过滤避免版本丢失
     * （assetIncludes/assetExcludes 保持默认空，资产也不过滤）。
     */
    fun toTurnipSource(entry: DriverRegistryEntry, context: Context): TurnipSource {
        val adrenoSeriesNames = setOf("6xx", "7xx", "8xx")
        val series = entry.gpuArch.filter { it in adrenoSeriesNames }.toSet()
        val models = entry.gpuModels.map { it.removePrefix("G") }.toSet()
        val lang = SettingsManager.getAppLanguage()
        val maturityLabel = when (entry.maturity) {
            "stable" -> ""
            "ci" -> appStringFor(context, lang, R.string.driver_maturity_ci)
            "beta" -> "Beta"
            "alpha" -> "Alpha"
            "experimental" -> appStringFor(context, lang, R.string.driver_maturity_experimental)
            else -> ""
        }
        return TurnipSource(
            id = "reg-${entry.id}",
            name = entry.name,
            apiUrl = entry.apiUrl,
            description = buildString {
                if (entry.targetEmulator == "termux") {
                    append(appStringFor(context, lang, R.string.driver_termux_only)).append(' ')
                }
                append(entry.description)
                if (maturityLabel.isNotEmpty()) {
                    append(appStringFor(context, lang, R.string.driver_maturity_suffix, maturityLabel))
                }
            },
            experimental = entry.maturity != "stable",
            supportedSeries = series,
            supportedModels = models,
            requiredVendor = entry.gpuVendor,
            // 注册表源（含 wrapper/radv/companion 等）配置了 filters 就用精确过滤——
            // 此前只对 wrapper 传 filters，导致 WinXclipse 三星驱动/community-configs
            // 等混装 release 全量误入 Xclipse 区。无 filters 的源仍不过滤避免版本丢失。
            filters = if (entry.filters.isNotEmpty()) entry.filters else emptyMap(),
            assetIncludes = entry.assetIncludes,
            assetExcludes = entry.assetExcludes,
            strictFilter = entry.strictFilter,
            // 可下载资产：zip/adpkg/wcp/tzst/so 一律放行；Winlator 整包分支再多收 .apk
            assetExts = if (entry.targetEmulator == "winlator") WINLATOR_ASSET_EXTS else DRIVER_ASSET_EXTS,
            targetEmulator = entry.targetEmulator,
            stars = entry.stars.toLong(),
            updatedAt = entry.updatedAt,
            archived = entry.archived
        )
    }

    /** ISO 8601（如 2026-10-06T14:44:00Z）→ epoch ms；空/非法返回 0 */
    private fun parseIsoEpoch(iso: String): Long {
        if (iso.isBlank()) return 0L
        return runCatching {
            java.time.Instant.parse(iso).toEpochMilli()
        }.getOrDefault(0L)
    }

    /**
     * Mali 型号归一化：旧型号 detectGpuModel 返回纯数字 "57"，注册表用 "G57"；
     * 新型号返回 "G1-Ultra" / "G2-Ultra-NX"，统一成注册表写法。
     */
    private fun normalizeMaliModel(rawModel: String): String? {
        val raw = rawModel.trim()
        if (raw.isEmpty() || raw.equals("unknown", true)) return null
        val m = Regex("^G?(\\d+)(?:-(ULTRA|PRO|PREMIUM))?(?:-(NX))?$", RegexOption.IGNORE_CASE)
            .matchEntire(raw.replace(" ", "-"))
        if (m != null) {
            val tier = m.groupValues[2].takeIf { it.isNotEmpty() }
                ?.let { "-" + it.lowercase().replaceFirstChar { c -> c.uppercase() } } ?: ""
            val nx = if (m.groupValues[3].isNotEmpty()) "-NX" else ""
            return "G${m.groupValues[1]}$tier$nx"
        }
        // 兼容历史上直接写入的 "G" 开头型号
        if (raw.startsWith("G", ignoreCase = true)) return raw.replaceFirstChar { it.uppercase() }
        return null
    }

    /** 内置精简兜底表，远程不可用时保证基础功能 */
    /** 内置驱动注册表（离线可用，全局搜索用） */
    fun builtinEntries(): List<DriverRegistryEntry> = builtinFallback()

    private fun builtinFallback(): List<DriverRegistryEntry> = listOf(
        DriverRegistryEntry(
            id = "k11mch1", name = "K11MCH1 AdrenoTools",
            owner = "K11MCH1", repo = "AdrenoToolsDrivers",
            apiUrl = "https://api.github.com/repos/K11MCH1/AdrenoToolsDrivers/releases",
            gpuVendor = "adreno", gpuArch = listOf("6xx", "7xx"), gpuModels = emptyList(),
            driverType = "turnip", frontend = null, targetEmulator = "generic",
            packageFormat = "adpkg", maturity = "stable", stars = 5130,
            description = appStr(R.string.src_adrenotools_authoritative_desc), notes = "",
            companion = emptyList(), filters = mapOf("default" to listOf("Turnip"))
        ),
        DriverRegistryEntry(
            id = "mrpurple", name = "MrPurple666 Purple-Turnip",
            owner = "MrPurple666", repo = "purple-turnip",
            apiUrl = "https://api.github.com/repos/MrPurple666/purple-turnip/releases",
            gpuVendor = "adreno", gpuArch = listOf("6xx", "7xx", "8xx"), gpuModels = emptyList(),
            driverType = "turnip", frontend = null, targetEmulator = "generic",
            packageFormat = "adpkg", maturity = "stable", stars = 824,
            description = appStr(R.string.src_turnip_popular_desc), notes = "",
            companion = emptyList(), filters = mapOf("default" to listOf("Turnip"))
        ),
        DriverRegistryEntry(
            id = "fristoner-g57", name = "FristOneRR PanVK (Mali-G57)",
            owner = "FristOneRR", repo = "FristOneRR-Panvk-Driver",
            apiUrl = "https://api.github.com/repos/FristOneRR/FristOneRR-Panvk-Driver/releases",
            gpuVendor = "mali", gpuArch = listOf("valhall-v9"), gpuModels = listOf("G57"),
            driverType = "panvk", frontend = "JM", targetEmulator = "winlator",
            packageFormat = "zip", maturity = "beta", stars = 29,
            description = appStr(R.string.src_mali_g57_panvk_desc), notes = "",
            companion = listOf("pandxvk"), filters = mapOf("default" to listOf("Panvk"))
        ),
        DriverRegistryEntry(
            id = "pandxvk", name = "panDXVK (Mali 纹理转码)",
            owner = "isygold", repo = "panDXVK",
            apiUrl = "https://api.github.com/repos/isygold/panDXVK/releases",
            gpuVendor = "mali", gpuArch = emptyList(), gpuModels = emptyList(),
            driverType = "component", componentType = "DXVK",
            frontend = null, targetEmulator = "winlator",
            packageFormat = "wcp", maturity = "beta", stars = 12,
            description = appStr(R.string.src_panvk_dxvk_desc), notes = "",
            companion = emptyList(), filters = mapOf("default" to listOf("wcp"))
        ),
        DriverRegistryEntry(
            id = "pandxvk-lloyd262", name = "panDXVK-lloyd262 (PDXVK GPLASYNC)",
            owner = "isygold", repo = "panDXVK-lloyd262",
            apiUrl = "https://api.github.com/repos/isygold/panDXVK-lloyd262/releases",
            gpuVendor = "mali", gpuArch = emptyList(), gpuModels = emptyList(),
            driverType = "component", componentType = "DXVK",
            frontend = null, targetEmulator = "winlator",
            packageFormat = "wcp", maturity = "beta", stars = 0,
            description = appStr(R.string.src_pdxvk_desc), notes = "",
            companion = emptyList(), filters = mapOf("default" to listOf("wcp", "pdvxk", "gplasync"))
        )
    )
}
