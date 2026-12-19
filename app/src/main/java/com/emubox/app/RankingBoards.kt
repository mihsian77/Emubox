package com.emubox.app

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * 五轴榜单（排行 v2）数据层。
 *
 * 数据源：仓库 `data/ranking.json`（scripts/ranking.py 产出）。
 * 口径：家族聚合 / 多轴排序 / **零综合分**——加权系数无法自证，跨方法比总量也没意义；
 *      五个轴各排各的，用户按意图选轴。详见《排行设计-两站拆解与我们的方案》规则 1–5。
 *
 * 取数策略与其他注册表一致：磁盘缓存优先（秒开）→ 远程刷新 → assets 离线兜底。
 * 与旧 `emulator-ranking.json`（社区单榜 + insights）并存：旧源继续供详情页名次徽章
 * 与动态区洞察，本文件只服务模拟器区「榜单」子页。
 */

const val DEFAULT_RANKING_BOARDS_URL =
    "https://raw.githubusercontent.com/mihsian77/Emubox/main/data/ranking.json"

/** assets 离线兜底：ranking.py 生成的瘦身副本（无 families 大表，约 200KB） */
private const val OFFLINE_ASSET = "ranking-offline.json"

/** 轴（board）里的一行 = 一个家族。fork 不单独占榜位（规则 1） */
data class RankingRow(
    val family: String = "",
    val label: String = "",
    val repId: String = "",
    val repoUrl: String = "",
    val logoUrl: String = "",
    val section: String = "",
    val platforms: List<String> = emptyList(),
    /** emulation / translation / recomp / engine / virtualization，空串 = 未定 */
    val method: String = "",
    val members: Int = 1,
    val memberIds: List<String> = emptyList(),
    val downloadsSum: Long = 0L,
    /** lifetime=累计 / latest-lower-bound=仅有最新版求和（展示带 ≥） / none */
    val downloadsBasis: String = "none",
    val starsMax: Long = 0L,
    /** 距上次发版/推送天数；无数据为 null（不要用 0 冒充「今天」） */
    val daysSinceRelease: Int? = null,
    val familyDaysSincePush: Int? = null,
    val official: Boolean = false,
    /** active / quiet（>180 天没推）/ archived */
    val status: String = "active",
    /** 近 14 天真实增量（已剔除计数回填）；无基线为 0 */
    val downloadsDelta: Long = 0L,
    /** 相对增长率；小基数不给值 */
    val growthPct: Double? = null,
)

/** 一根排序轴。status=accumulating 时 rows 为空，展示 statusText 说明原因（规则 4） */
data class RankingBoard(
    val key: String = "",
    val label: String = "",
    /** 口径说明，写在榜头而不是页脚（规则 3） */
    val note: String = "",
    val status: String = "ok",
    val statusText: String = "",
    val rows: List<RankingRow> = emptyList(),
)

data class RankingBoards(
    val updatedAt: String = "",
    val methodology: String = "",
    val coverageEntries: Int = 0,
    val coverageFamilies: Int = 0,
    val withDownloads: Int = 0,
    val downloadsVisiblePct: Double = 0.0,
    val boards: List<RankingBoard> = emptyList(),
) {
    /** 默认选中第一根有数据的轴 */
    fun defaultBoardIndex(): Int = boards.indexOfFirst { it.status == "ok" && it.rows.isNotEmpty() }
        .coerceAtLeast(0)
}

/**
 * 量值文案。纯函数，单独抽出来是为了可单测——榜单的可信度一半在口径，
 * 一半在「展示的数和榜头写的是不是一回事」。
 */
internal fun rankingMetricText(boardKey: String, row: RankingRow): String = when (boardKey) {
    "downloads" -> {
        val v = formatRankCount(row.downloadsSum)
        if (row.downloadsBasis == "latest-lower-bound") "≥$v" else v
    }
    "stars" -> formatRankCount(row.starsMax)
    // active / fresh 两轴由 UI 层 daysAgoLabel 走双语资源（需 appString），这里不再处理
    "rising" -> {
        val d = row.downloadsDelta
        val pct = row.growthPct
        "+${formatRankCount(d)}" + (if (pct != null) " (%+.0f%%)".format(pct) else "")
    }
    else -> "—"
}

/** 0 天 =「今天」，null = 无数据（写「—」，不冒充今天）；返回资源 id，UI 层用 appString 渲染 */
internal fun daysAgoRes(days: Int?): Int? = when (days) {
    null -> null
    0 -> R.string.time_today
    else -> R.string.time_days_ago
}

internal fun formatRankCount(n: Long): String = when {
    n >= 1_000_000_000 -> String.format("%.1f亿", n / 1_000_000_000.0)
    n >= 10_000_000 -> String.format("%.0f万", n / 1_000_000.0)
    n >= 1_000_000 -> String.format("%.1f万", n / 1_000_000.0)
    n >= 1000 -> String.format("%.1fk", n / 1000.0)
    else -> n.toString()
}

/** ranking.json → 领域模型。容错：单行字段缺失不拖垮整榜 */
internal fun parseRankingBoards(raw: String): RankingBoards {
    val root = JSONObject(raw)
    val cov = root.optJSONObject("coverage") ?: JSONObject()
    val boards = buildList {
        val arr = root.optJSONArray("boards") ?: return@buildList
        for (i in 0 until arr.length()) {
            val b = arr.getJSONObject(i)
            val rows = buildList {
                val ra = b.optJSONArray("rows") ?: return@buildList
                for (j in 0 until ra.length()) {
                    val r = ra.getJSONObject(j)
                    add(
                        RankingRow(
                            family = r.optString("family"),
                            label = r.optString("label").ifBlank { r.optString("rep_name") },
                            repId = r.optString("rep_id"),
                            repoUrl = r.optString("repo_url"),
                            logoUrl = r.optString("logo_url"),
                            section = r.optString("section"),
                            platforms = r.optJSONArray("platforms")?.let { pa ->
                                (0 until pa.length()).mapNotNull { k ->
                                    pa.optString(k).takeIf(String::isNotBlank)
                                }
                            } ?: emptyList(),
                            method = r.optString("method"),
                            members = r.optInt("members", 1).coerceAtLeast(1),
                            memberIds = r.optJSONArray("member_ids")?.let { ma ->
                                (0 until ma.length()).mapNotNull { k ->
                                    ma.optString(k).takeIf(String::isNotBlank)
                                }
                            } ?: emptyList(),
                            downloadsSum = r.optLong("downloads_sum"),
                            downloadsBasis = r.optString("downloads_basis", "none"),
                            starsMax = r.optLong("stars_max"),
                            daysSinceRelease = if (r.isNull("days_since_release")) null
                            else r.optInt("days_since_release", -1).takeIf { it >= 0 },
                            familyDaysSincePush = if (r.isNull("family_days_since_push")) null
                            else r.optInt("family_days_since_push", -1).takeIf { it >= 0 },
                            official = r.optBoolean("official"),
                            status = r.optString("status", "active"),
                            downloadsDelta = r.optLong("downloads_delta"),
                            growthPct = if (r.isNull("growth_pct")) null else r.optDouble("growth_pct"),
                        )
                    )
                }
            }
            add(
                RankingBoard(
                    key = b.optString("key"),
                    label = b.optString("label"),
                    note = b.optString("note"),
                    status = b.optString("status", "ok"),
                    statusText = b.optString("status_text"),
                    rows = rows,
                )
            )
        }
    }
    return RankingBoards(
        updatedAt = root.optString("updated_at"),
        methodology = root.optString("methodology"),
        coverageEntries = cov.optInt("entries"),
        coverageFamilies = cov.optInt("families"),
        withDownloads = cov.optInt("with_downloads"),
        downloadsVisiblePct = cov.optDouble("downloads_visible_pct", 0.0),
        boards = boards,
    )
}

object RankingBoardsRepository {
    private const val TAG = "EmuBoxRanking"
    private const val CACHE_KEY = "ranking_boards"

    fun builtIn(context: Context): RankingBoards = runCatching {
        val body = context.assets.open(OFFLINE_ASSET).bufferedReader().use { it.readText() }
        parseRankingBoards(body)
    }.getOrElse {
        Log.w(TAG, "榜单离线兜底读取失败", it)
        RankingBoards()
    }

    /**
     * 磁盘缓存优先；缓存缺/超龄才走网络，网络失败回退 assets。
     * 榜单天级更新即可，缓存 7 天有效期内不阻塞首屏。
     */
    suspend fun fetch(context: Context): RankingBoards = withContext(Dispatchers.IO) {
        val cached = DiskRegistryCache.read(context, CACHE_KEY)
        val fromCache = cached?.let { runCatching { parseRankingBoards(it) }.getOrNull() }
            ?.takeIf { it.boards.isNotEmpty() }
        if (fromCache != null) {
            if (DiskRegistryCache.ageDays(context, CACHE_KEY) >= 1) {
                // 后台静默刷新：有新数据就落盘，下次启动生效
                runCatching {
                    RemoteData.fetchText(DEFAULT_RANKING_BOARDS_URL)?.let { body ->
                        parseRankingBoards(body).takeIf { it.boards.isNotEmpty() }?.also {
                            DiskRegistryCache.write(context, CACHE_KEY, body)
                        }
                    }
                }
            }
            return@withContext fromCache
        }
        val fresh = runCatching {
            val body = RemoteData.fetchText(DEFAULT_RANKING_BOARDS_URL) ?: return@runCatching null
            parseRankingBoards(body).takeIf { it.boards.isNotEmpty() }?.also {
                DiskRegistryCache.write(context, CACHE_KEY, body)
            }
        }.getOrNull()
        fresh ?: DiskRegistryCache.read(context, CACHE_KEY)?.let {
            runCatching { parseRankingBoards(it) }.getOrNull()
        } ?: builtIn(context)
    }
}
