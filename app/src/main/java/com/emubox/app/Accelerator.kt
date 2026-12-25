package com.emubox.app

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

private const val TAG = "EmuBoxAccelerator"

/**
 * 流量类型：区分 Release 附件和 Raw 文件，
 * 因为 jsdelivr 等镜像只支持 Raw 文件，不支持 Release 附件。
 */
enum class TrafficKind { RELEASE_ASSET, RAW_FILE, API }

/**
 * 国内下载加速节点。
 * 节点来源：MirrorHub (https://github.com/mihsian77/MirrorHub)，MIT 协议。
 * 远程拉取 MirrorHub 自动维护的在线节点列表（每6小时测速更新），内置节点作为 fallback。
 * 所有节点均为公益 GitHub 代理，格式为 https://<domain>/https://github.com/...
 * trafficKinds 为空表示支持所有类型。
 *
 * 二次分发声明：本应用加速节点由 MirrorHub 提供，遵守 MIT 协议。
 * 如二次分发或修改，请保留此来源声明。
 */
data class ProxyNode(
    val id: String,
    val displayName: String,
    val domain: String,
    val trafficKinds: Set<TrafficKind> = emptySet()
) {
    /** 将 GitHub URL 改写为经过此代理的 URL */
    fun rewrite(url: String): String {
        val githubDomains = listOf(
            "https://github.com/", "http://github.com/",
            "https://raw.githubusercontent.com/", "http://raw.githubusercontent.com/",
            "https://objects.githubusercontent.com/",
            "https://release-assets.githubusercontent.com/",
            "https://api.github.com/", "http://api.github.com/"
        )
        for (prefix in githubDomains) {
            if (url.startsWith(prefix)) {
                // GitHub 全站强制 HTTPS：把录入/清单里的 http:// 规范化掉，
                // 否则会拼出 https://proxy/http://github.com/... 这种必然 404 的地址
                val normalized = if (url.startsWith("http://")) {
                    "https://" + url.removePrefix("http://")
                } else url
                return "https://$domain/$normalized"
            }
        }
        return url
    }

    /** 判断此节点是否支持指定流量类型 */
    fun supports(kind: TrafficKind): Boolean = trafficKinds.isEmpty() || kind in trafficKinds
}

object Accelerator {

    /** 内置加速节点列表（fallback，远程拉取失败时使用） */
    val BUILTIN_NODES: List<ProxyNode> by lazy { listOf(
        ProxyNode("gh-proxy-org", appStr(R.string.accel_node_gh_proxy_org), "gh-proxy.org"),
        ProxyNode("gh-proxy-com", appStr(R.string.accel_node_gh_proxy_com), "gh-proxy.com"),
        // ghfast 实测不支持 API 流量（返回 Invalid input）→ 排除 API，仅文件类
        ProxyNode(
            "ghfast", appStr(R.string.accel_node_ghfast), "ghfast.top",
            trafficKinds = setOf(TrafficKind.RELEASE_ASSET, TrafficKind.RAW_FILE)
        ),
        ProxyNode("gh-con-sh", appStr(R.string.accel_node_gh_con_sh), "gh.con.sh"),
        ProxyNode("gh-idayer", appStr(R.string.accel_node_idayer), "gh.idayer.com"),
        ProxyNode("gh-proxy-net", appStr(R.string.accel_node_gh_proxy_net), "gh-proxy.net")
    ) }

    /** MirrorHub 来源信息（用于 UI 显示和日志声明） */
    const val MIRRORHUB_SOURCE = "MirrorHub"
    const val MIRRORHUB_URL = "https://github.com/mihsian77/MirrorHub"
    const val MIRRORHUB_LICENSE = "MIT"

    /**
     * jsdelivr CDN（Raw 文件专用，不支持 Release 附件）。
     * 格式：https://fastly.jsdelivr.net/gh/{owner}/{repo}@{ref}/{path}
     */
    val JSDELIVR_NODE = ProxyNode(
        id = "jsdelivr",
        displayName = "jsdelivr CDN",
        domain = "cdn.jsdelivr.net",
        trafficKinds = setOf(TrafficKind.RAW_FILE)
    )

    /** 延迟测试用的小文件（必须是实际存在的 GitHub Raw 文件，不能用根路径） */
    private const val LATENCY_TEST_FILE =
        "https://raw.githubusercontent.com/Rodrig02005/EmuHub-APP/main/sources.json"

    /**
     * 下载测速用的固定大小文件（5MB 随机数据，避免代理压缩导致速度虚高）。
     * 放在本仓库 main 分支，raw URL 稳定，所有代理节点均支持 Raw 流量。
     */
    private const val SPEEDTEST_FILE =
        "https://raw.githubusercontent.com/mihsian77/Emubox/main/data/speedtest.bin"

    /** 下载测速超时（毫秒），超时则按已下载字节计算速度 */
    private const val SPEEDTEST_TIMEOUT_MS = 15000L

    /** 自动测速的节点数量上限（按延迟最低取前 N，控制流量消耗） */
    private const val SPEEDTEST_AUTO_LIMIT = 5

    /**
     * 远程节点列表 URL（MirrorHub 自动维护，每6小时测速更新）。
     * active-nodes.json 只包含在线节点，按延迟升序排列，最多20个。
     * 格式：{"source":"MirrorHub","license":"MIT","nodes":[{"id","name","domain","category","latency_ms"}]}
     */
    private const val REMOTE_NODES_URL =
        "https://raw.githubusercontent.com/mihsian77/MirrorHub/main/active-nodes.json"

    /** 节点清单分离签名 URL（base64 Ed25519 签名，对 active-nodes.json 原始字节） */
    private const val REMOTE_NODES_SIG_URL =
        "https://raw.githubusercontent.com/mihsian77/MirrorHub/main/active-nodes.sig"

    /**
     * MirrorHub 数据签名公钥（Ed25519 裸 32 字节，base64）。
     * 私钥仅存在于 MirrorHub 流水线 secret（DATA_SIGNING_KEY），每 6 小时给清单签名。
     * 验签失败或签名缺失时整份清单作废、回退内置节点——防止节点表被篡改后投毒下载链路。
     */
    internal const val MIRRORHUB_ED25519_PUBKEY_B64 = "AZa3BeVVwumqkH5UztaF26bBNubH02t4SBAdMef3HYg="

    /**
     * 域名后缀（注册域）白名单：远程清单只接受这些注册域下的节点。
     * 与 MirrorHub 的 scripts/domain_allowlist.json 同源同步维护。
     * 签名解决「清单是谁发的」，白名单解决「即使真签名，域名也必须在已知公益镜像族内」
     * （防自动收录流程把陌生域名带进清单）。新镜像接入时两处登记。
     */
    internal val DOMAIN_SUFFIX_ALLOWLIST = setOf(
        "gh-proxy.org", "gh-proxy.com", "gh-proxy.net", "ghfast.top", "con.sh", "idayer.com",
        "jsdelivr.net",
        "871201.xyz", "880824.xyz", "198962.xyz", "788787.xyz", "996986.xyz", "404cafe.fun",
        "zzrbk.xyz", "951959483.xyz", "imciel.com", "820828.xyz", "ddayh.com", "shiina-rimo.cafe",
        "baguoyuyan.com", "ihnic.com", "boringhex.top", "xx.kg", "mlmle.cn", "nyc.mn"
    )

    /** 两级公共后缀（与 MirrorHub scripts/domain_utils.py 同口径）：这类后缀的注册域取三级 */
    private val TWO_LEVEL_SUFFIXES = setOf(
        "com.cn", "net.cn", "org.cn", "gov.cn", "edu.cn",
        "co.uk", "org.uk", "ac.uk",
        "com.hk", "com.tw", "com.sg", "com.au", "com.br", "com.ru",
        "co.jp", "co.kr", "co.nz", "co.za"
    )

    /** 注册域：cdn.gh-proxy.org -> gh-proxy.org（与 MirrorHub domain_utils.apex 同口径） */
    internal fun apexOf(domain: String): String {
        val labels = domain.lowercase().trimEnd('.').split('.').filter { it.isNotEmpty() }
        return when {
            labels.size >= 3 && "${labels[labels.size - 2]}.${labels[labels.size - 1]}" in TWO_LEVEL_SUFFIXES ->
                labels.subList(labels.size - 3, labels.size).joinToString(".")
            labels.size >= 2 -> labels.takeLast(2).joinToString(".")
            else -> domain.lowercase()
        }
    }

    /**
     * 域名后缀白名单校验：注册域必须在白名单内。
     * 同时拒绝 IP 字面量、内网/保留后缀——节点必须是公网域名。
     */
    internal fun isDomainSuffixAllowed(raw: String): Boolean {
        val domain = raw.trim().lowercase().trimEnd('.')
        if (domain.isEmpty() || domain.length !in 4..253) return false
        // IP 字面量（v4/v6）直接拒绝
        if (domain.matches(Regex("^[0-9.]+$"))) return false
        if (domain.startsWith("[")) return false
        // 内网/保留后缀
        val blocked = listOf(
            "localhost", "local", "internal", "lan", "home", "corp",
            "test", "example", "invalid", "onion"
        )
        val lastLabel = domain.substringAfterLast('.')
        if (lastLabel in blocked) return false
        return apexOf(domain) in DOMAIN_SUFFIX_ALLOWLIST
    }

    /**
     * Ed25519 分离签名验证。data 为清单原始字节，sigB64 为 base64 签名。
     * 任何异常一律按验证失败处理（fail-closed）。
     */
    internal fun verifyNodesSignature(data: ByteArray, sigB64: String): Boolean =
        verifyEd25519Signature(data, sigB64, MIRRORHUB_ED25519_PUBKEY_B64)

    /** 通用 Ed25519 分离签名验证，供不同数据域使用各自的公钥。 */
    internal fun verifyEd25519Signature(data: ByteArray, sigB64: String, pubKeyB64: String): Boolean {
        return try {
            val pubRaw = java.util.Base64.getDecoder().decode(pubKeyB64)
            val sig = java.util.Base64.getDecoder().decode(sigB64.trim())
            val spec = net.i2p.crypto.eddsa.spec.EdDSANamedCurveTable.getByName("Ed25519")
            val pubKey = net.i2p.crypto.eddsa.EdDSAPublicKey(
                net.i2p.crypto.eddsa.spec.EdDSAPublicKeySpec(pubRaw, spec)
            )
            val engine = net.i2p.crypto.eddsa.EdDSAEngine()
            engine.initVerify(pubKey)
            engine.update(data)
            engine.verify(sig)
        } catch (e: Exception) {
            // 纯函数化：不打日志（Android Log 在 JVM 单测不可用），统一返回 false，
            // 失败原因由调用方记录
            false
        }
    }

    /** 不加速（直连 GitHub），作为最后 fallback */
    val DIRECT_NODE: ProxyNode by lazy { ProxyNode("direct", appStr(R.string.accel_node_direct), "github.com") }

    /** 所有可选节点 = 直连 + 内置节点 + jsdelivr */
    val ALL_NODES: List<ProxyNode>
        get() = listOf(DIRECT_NODE) + effectiveNodes + JSDELIVR_NODE

    /** 远程更新后的节点列表（null 表示使用内置列表） */
    @Volatile
    private var remoteNodes: List<ProxyNode>? = null

    /** 实际生效的节点列表（远程优先，回退内置） */
    private val effectiveNodes: List<ProxyNode>
        get() = remoteNodes ?: BUILTIN_NODES

    private val latencyClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    /** 加速模式 */
    enum class Mode { AUTO, MANUAL, OFF }

    /** 获取当前加速模式 */
    fun getMode(): Mode = SettingsManager.getAcceleratorMode()

    /** 设置加速模式 */
    fun setMode(mode: Mode) = SettingsManager.setAcceleratorMode(mode)

    /** 获取手动选择的节点 */
    fun getManualNode(): ProxyNode {
        val id = SettingsManager.getAcceleratorNodeId()
        return ALL_NODES.firstOrNull { it.id == id } ?: effectiveNodes.first()
    }

    /** 设置手动节点 */
    fun setManualNode(node: ProxyNode) = SettingsManager.setAcceleratorNodeId(node.id)

    /**
     * 根据当前设置获取实际使用的节点。
     * AUTO 模式返回延迟最低的节点（带缓存），MANUAL 返回手动选择，OFF 返回直连。
     */
    fun getActiveNode(): ProxyNode = when (getMode()) {
        Mode.OFF -> DIRECT_NODE
        Mode.MANUAL -> getManualNode()
        Mode.AUTO -> cachedBestNode ?: effectiveNodes.first()
    }

    @Volatile
    private var cachedBestNode: ProxyNode? = null

    /** 清除自动选择缓存（设置变更或用户手动刷新时调用） */
    fun clearCache() {
        cachedBestNode = null
    }

    /** 下载失败轮换：返回下一个未尝试的加速节点（跳过 excludeIds 与直连）。
     *  全部加速节点都试过返回 null，调用方此时可尝试直连兜底。 */
    fun nextAccelNode(excludeIds: Set<String>): ProxyNode? {
        return effectiveNodes.firstOrNull { it.id !in excludeIds }
    }

    /** 用指定节点重写 URL（绕过 getActiveNode 判定，供下载失败轮换使用）。
     *  直连节点或非 GitHub URL 原样返回。 */
    fun rewriteWith(url: String, node: ProxyNode): String {
        if (node.id == DIRECT_NODE.id || !isGithubUrl(url)) return url
        val kind = classifyTraffic(url)
        if (kind != null && !node.supports(kind)) return url
        // jsDelivr 不是「前缀拼接」型代理，它要把 raw 路径重排成 /gh/owner/repo@ref/path，
        // 否则会拼出 https://cdn.jsdelivr.net/https://raw.githubusercontent.com/... 这种废链接
        if (node.id == JSDELIVR_NODE.id) return rewriteJsdelivr(url)
        return node.rewrite(url)
    }

    /**
     * 分类 GitHub URL 的流量类型。
     * Release 附件：objects.githubusercontent.com 或 github.com/.../releases/download/
     * Raw 文件：raw.githubusercontent.com 或 github.com/.../raw/、/blob/
     * API：api.github.com（releases/contents 等接口）
     */
    fun classifyTraffic(url: String): TrafficKind? {
        return when {
            url.contains("api.github.com/") -> TrafficKind.API
            url.contains("objects.githubusercontent.com") -> TrafficKind.RELEASE_ASSET
            url.contains("github.com/") && url.contains("/releases/download/") -> TrafficKind.RELEASE_ASSET
            url.contains("raw.githubusercontent.com") -> TrafficKind.RAW_FILE
            url.contains("github.com/") && (url.contains("/raw/") || url.contains("/blob/")) -> TrafficKind.RAW_FILE
            else -> null
        }
    }

    /**
     * 改写下载 URL。如果是 GitHub 链接且加速已开启，则通过代理节点访问。
     * 会根据流量类型选择支持该类型的节点（jsdelivr 只用于 Raw 文件）。
     * 非 GitHub 链接原样返回。
     */
    fun rewriteUrl(url: String): String {
        if (!isGithubUrl(url)) return url
        val node = getActiveNode()
        if (node.id == DIRECT_NODE.id) return url
        val kind = classifyTraffic(url)
        if (kind != null && !node.supports(kind)) {
            // 当前节点不支持此流量类型（如 jsdelivr 不支持 Release），回退到第一个通用节点
            val fallback = effectiveNodes.firstOrNull { it.supports(kind) } ?: return url
            return fallback.rewrite(url)
        }
        if (node.id == JSDELIVR_NODE.id) {
            return rewriteJsdelivr(url)
        }
        return node.rewrite(url)
    }

    /**
     * jsdelivr 专用重写：将 raw.githubusercontent.com URL 转换为
     * https://fastly.jsdelivr.net/gh/{owner}/{repo}@{ref}/{path}
     */
    private fun rewriteJsdelivr(url: String): String {
        val rawPrefix = "https://raw.githubusercontent.com/"
        if (!url.startsWith(rawPrefix)) return url
        val path = url.removePrefix(rawPrefix)
        val segments = path.split("/")
        if (segments.size < 4) return url
        val owner = segments[0]
        val repo = segments[1]
        val ref = segments[2]
        val filePath = segments.drop(3).joinToString("/")
        return "https://cdn.jsdelivr.net/gh/$owner/$repo@$ref/$filePath"
    }

    /** 判断是否为 GitHub 域名的 URL */
    fun isGithubUrl(url: String): Boolean {
        return url.startsWith("https://github.com/") ||
                url.startsWith("http://github.com/") ||
                url.startsWith("https://raw.githubusercontent.com/") ||
                url.startsWith("http://raw.githubusercontent.com/") ||
                url.startsWith("https://objects.githubusercontent.com/") ||
                url.startsWith("https://release-assets.githubusercontent.com/") ||
                url.startsWith("https://api.github.com/") ||
                url.startsWith("http://api.github.com/")
    }

    /**
     * 校验远程下发的代理节点域名，合法返回规范化域名，非法返回 null。
     *
     * active-nodes.json 属于外部内容（第三方仓库 + 网络传输），若原样拼进
     * "https://${domain}/$原始URL"，一条畸形的 domain 就能把下载请求引到别处。
     * 这里只放行字母 / 数字 / 点 / 横线，且必须形如 a.b，不含端口、路径、协议。
     */
    internal fun isValidProxyDomain(raw: String): String? {
        val domain = raw.trim().lowercase()
        if (domain.length !in 4..253) return null
        if (!domain.contains('.')) return null
        if (!domain.all { it in 'a'..'z' || it in '0'..'9' || it == '.' || it == '-' }) return null
        if (domain.startsWith('.') || domain.endsWith('.')) return null
        if (domain.startsWith('-') || domain.endsWith('-')) return null
        if (domain.contains("..")) return null
        return domain
    }

    /**
     * 如果 URL 被重写到第三方代理域名，移除 Authorization 头，
     * 防止 GitHub token 泄露给第三方代理。
     * 返回 (最终URL, 是否需要移除Authorization)
     */
    fun shouldStripAuthorization(originalUrl: String, rewrittenUrl: String): Boolean {
        val originalHost = runCatching {
            java.net.URL(originalUrl).host
        }.getOrDefault("")
        val rewrittenHost = runCatching {
            java.net.URL(rewrittenUrl).host
        }.getOrDefault("")
        return originalHost != rewrittenHost && !rewrittenHost.endsWith("github.com") &&
                !rewrittenHost.endsWith("githubusercontent.com")
    }

    /**
     * 从 MirrorHub 拉取最新在线节点列表。
     * active-nodes.json 只包含在线节点，按延迟升序排列。
     * 根据 category 推断 trafficKinds：
     *   - universal_proxy / web_mirror → 支持所有类型
     *   - cdn_raw → 仅 RAW_FILE
     *   - clone_specialized → 跳过（仅用于 git clone，不适合下载）
     * 失败时静默回退到内置列表。
     */
    suspend fun refreshRemoteNodes(): Boolean = withContext(Dispatchers.IO) {
        try {
            // 节点清单本身也走多通道取数：直连 raw 不通时，靠 jsDelivr/镜像把节点表拿回来，
            // 否则「加速器拉不到节点列表」会变成死循环，永远只能用内置的 6 个节点。
            val json = RemoteData.fetchText(REMOTE_NODES_URL) ?: return@withContext false
            // 数据签名门：签名缺失或验签失败，整份清单作废（防篡改投毒），回退内置节点
            val sigText = RemoteData.fetchText(REMOTE_NODES_SIG_URL)
            val sigOk = !sigText.isNullOrBlank() &&
                verifyNodesSignature(json.toByteArray(Charsets.UTF_8), sigText)
            if (!sigOk) {
                Log.w(TAG, "远程节点清单签名校验未通过（签名缺失/不匹配/异常），拒绝使用，回退内置节点")
                return@withContext false
            }
            run {
                val obj = org.json.JSONObject(json)
                // 验证来源：不匹配说明这份 JSON 不是 MirrorHub 发的，整份丢弃，
                // 回退内置节点列表（只打日志就继续用等于没校验）
                val source = obj.optString("source", "")
                if (source != MIRRORHUB_SOURCE) {
                    Log.w(TAG, "远程节点来源不匹配: $source，期望 $MIRRORHUB_SOURCE，已丢弃该份清单")
                    return@withContext false
                }
                val license = obj.optString("license", "")
                val updatedAt = obj.optString("updated_at", "未知")
                val array = obj.optJSONArray("nodes") ?: return@withContext false
                val nodes = buildList {
                    for (i in 0 until array.length()) {
                        val nodeObj = array.getJSONObject(i)
                        val id = nodeObj.optString("id").takeIf { it.isNotBlank() } ?: continue
                        val name = nodeObj.optString("name", id)
                        val domain = nodeObj.optString("domain").let { isValidProxyDomain(it) }
                            ?: continue
                        // 域名后缀白名单：注册域必须在已知公益镜像族内
                        if (!isDomainSuffixAllowed(domain)) {
                            Log.w(TAG, "节点域名不在后缀白名单内，跳过: $domain")
                            continue
                        }
                        val category = nodeObj.optString("category", "universal_proxy")
                        // 根据分类推断支持的流量类型。未知分类一律跳过：
                        // 宁可少一个节点，也不让写错/写怪的分类拿到"全部流量"的权限
                        val kinds = when (category) {
                            "cdn_raw" -> setOf(TrafficKind.RAW_FILE)
                            "universal_proxy", "web_mirror" -> emptySet()  // 支持所有类型
                            else -> continue  // clone_specialized 及未知分类
                        }
                        add(ProxyNode(id, name, domain, kinds))
                    }
                }
                if (nodes.isNotEmpty()) {
                    // 探活：并发测延迟剔除不可达节点；全部不可达按失败处理（回退内置）。
                    // 清单 6 小时才刷新一次，节点随时可能关站，落地前探活避免选中死节点。
                    val alive = nodes.map { node ->
                        async { node to testLatency(node, timeoutMs = 4000L) }
                    }.awaitAll().filter { it.second != null }.map { it.first }
                    if (alive.isEmpty()) {
                        Log.w(TAG, "远程节点探活全部失败（${nodes.size} 个），回退内置列表")
                        false
                    } else {
                        remoteNodes = alive
                        Log.i(TAG, "远程节点更新成功：${alive.size}/${nodes.size} 个在线节点探活通过 " +
                                "(来源: $MIRRORHUB_SOURCE, 协议: $license, 更新于: $updatedAt)")
                        true
                    }
                } else false
            }
        } catch (e: Exception) {
            Log.w(TAG, "远程节点更新失败，使用内置列表：${e.message}")
            false
        }
    }

    /**
     * 测试单个节点的延迟（毫秒）。失败返回 null。
     * 通过 GET 请求一个实际存在的小文件测量总耗时。
     * 注意：不能用代理根路径（如 https://proxy/https://github.com）测试，
     * 因为多数代理根路径返回 404/403，必须用实际文件 URL。
     */
    fun testLatency(node: ProxyNode, timeoutMs: Long = 10000): Long? {
        return try {
            val url = when {
                node.id == DIRECT_NODE.id -> LATENCY_TEST_FILE
                node.id == JSDELIVR_NODE.id -> rewriteJsdelivr(LATENCY_TEST_FILE)
                else -> "https://${node.domain}/$LATENCY_TEST_FILE"
            }
            val request = Request.Builder().url(url).get().build()
            val start = System.currentTimeMillis()
            latencyClient.newCall(request).execute().use { response ->
                val elapsed = System.currentTimeMillis() - start
                if (response.isSuccessful || response.code in 300..399) elapsed else null
            }
        } catch (e: Exception) {
            Log.w(TAG, "节点 ${node.displayName} 延迟测试失败: ${e.message}")
            null
        }
    }

    /**
     * 测试单个节点的实际下载速度（bytes/s）。
     * 下载 5MB 固定测速文件，测量总耗时与字节数；超时则按已下载量计算。
     * 失败或数据过少返回 null。
     */
    fun testDownloadSpeed(node: ProxyNode, timeoutMs: Long = SPEEDTEST_TIMEOUT_MS): Long? {
        return try {
            val url = when {
                node.id == DIRECT_NODE.id -> SPEEDTEST_FILE
                node.id == JSDELIVR_NODE.id -> rewriteJsdelivr(SPEEDTEST_FILE)
                else -> "https://${node.domain}/$SPEEDTEST_FILE"
            }
            val request = Request.Builder().url(url).get().build()
            val start = System.currentTimeMillis()
            var totalBytes = 0L
            latencyClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val input = response.body?.byteStream() ?: return null
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    totalBytes += read
                    if (System.currentTimeMillis() - start >= timeoutMs) break
                }
            }
            val elapsed = System.currentTimeMillis() - start
            if (elapsed <= 0 || totalBytes < 64 * 1024) return null
            totalBytes * 1000 / elapsed
        } catch (e: Exception) {
            Log.w(TAG, "节点 ${node.displayName} 下载测速失败: ${e.message}")
            null
        }
    }

    /**
     * 并发测试所有内置节点的延迟，返回按延迟升序排列的结果。
     * 直连也会测试。
     */
    suspend fun testAllLatencies(): List<Pair<ProxyNode, Long?>> = withContext(Dispatchers.IO) {
        ALL_NODES.map { node ->
            async { node to testLatency(node) }
        }.awaitAll().sortedBy { it.second ?: Long.MAX_VALUE }
    }

    /**
     * 先测所有节点延迟，再对延迟最低的前 [SPEEDTEST_AUTO_LIMIT] 个节点并发下载测速。
     * 返回 (延迟Map, 速度Map)，速度 Map 只包含实际测速的节点。
     * 控制总流量在 ~25MB 以内（5 节点 × 5MB）。
     */
    suspend fun testAllLatenciesAndSpeeds(): Pair<Map<String, Long?>, Map<String, Long?>> =
        withContext(Dispatchers.IO) {
            val latencyResults = testAllLatencies()
            val latencyMap = latencyResults.associate { it.first.id to it.second }
            val candidates = latencyResults
                .filter { it.second != null }
                .take(SPEEDTEST_AUTO_LIMIT)
                .map { it.first }
            val speedMap = candidates.map { node ->
                async { node.id to testDownloadSpeed(node) }
            }.awaitAll().toMap()
            latencyMap to speedMap
        }

    /**
     * 自动选择最优节点并缓存。
     * 综合评分 = 延迟 40% + 下载速度 60%，避免"直连延迟低但网速慢"被误选。
     * 返回选中的节点。
     */
    suspend fun autoSelectBest(): ProxyNode = withContext(Dispatchers.IO) {
        val (latencyMap, speedMap) = testAllLatenciesAndSpeeds()
        val best = selectBestNode(latencyMap, speedMap)
        cachedBestNode = best
        best
    }

    /** 缓存自动选择结果（设置页手动测试后调用） */
    fun cacheBestNode(node: ProxyNode) {
        cachedBestNode = node
    }

    /**
     * 综合评分选择最优节点。
     * 延迟分：0-100（2000ms+ 为 0，0ms 为 100）；速度分：0-100（10MB/s+ 为 100）。
     * 未测速节点速度视为 0（不占优），综合分 = 延迟×0.4 + 速度×0.6。
     */
    fun selectBestNode(
        latencyMap: Map<String, Long?>,
        speedMap: Map<String, Long?>
    ): ProxyNode {
        var best: ProxyNode = DIRECT_NODE
        var bestScore = -1.0
        for (node in ALL_NODES) {
            val latency = latencyMap[node.id] ?: continue
            val score = compositeScore(latency, speedMap[node.id])
            if (score > bestScore) {
                bestScore = score
                best = node
            }
        }
        return best
    }

    /** 综合评分：延迟分 40% + 速度分 60% */
    fun compositeScore(latencyMs: Long, speedBps: Long?): Double {
        val latencyScore = (100.0 - latencyMs / 20.0).coerceIn(0.0, 100.0)
        val speedScore = if (speedBps == null || speedBps <= 0) {
            0.0 // 未测速：速度不占优
        } else {
            (speedBps / (10.0 * 1024 * 1024) * 100.0).coerceIn(0.0, 100.0)
        }
        return latencyScore * 0.4 + speedScore * 0.6
    }

    /** 格式化延迟显示 */
    fun formatLatency(context: android.content.Context, ms: Long?): String = when {
        ms == null -> context.getString(R.string.latency_timeout)
        ms < 100 -> context.getString(R.string.latency_very_fast, ms)
        ms < 300 -> context.getString(R.string.latency_fast, ms)
        ms < 800 -> context.getString(R.string.latency_normal, ms)
        ms < 2000 -> context.getString(R.string.latency_slow, ms)
        else -> context.getString(R.string.latency_very_slow, ms)
    }

    /** 格式化下载速度显示 */
    fun formatSpeed(bytesPerSec: Long): String = when {
        bytesPerSec <= 0 -> "—"
        bytesPerSec < 1024 -> "${bytesPerSec} B/s"
        bytesPerSec < 1024 * 1024 -> "%.1f KB/s".format(bytesPerSec / 1024.0)
        else -> "%.2f MB/s".format(bytesPerSec / (1024.0 * 1024.0))
    }

    /** 估算剩余时间 */
    fun formatEta(context: android.content.Context, remainingBytes: Long, bytesPerSec: Long): String {
        if (bytesPerSec <= 0 || remainingBytes <= 0) return "—"
        val seconds = remainingBytes / bytesPerSec
        return when {
            seconds < 60 -> context.getString(R.string.eta_seconds, seconds)
            seconds < 3600 -> context.getString(R.string.eta_minutes, seconds / 60, seconds % 60)
            else -> context.getString(R.string.eta_hours, seconds / 3600, (seconds % 3600) / 60)
        }
    }
}
