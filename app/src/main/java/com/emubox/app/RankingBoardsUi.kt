package com.emubox.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.emubox.app.ui.theme.Fusion

/**
 * 模拟器区「榜单」子页：五轴切换 + 家族行。
 *
 * 刻意不做「综合分」：加权系数无法自证，改一个数整个榜重排没人能解释
 * （《排行设计-两站拆解与我们的方案》规则 2）。用户按意图选轴，
 * 口径写在每根轴的榜头（规则 3），不藏页脚。
 */
@Composable
internal fun RankingBoardsPanel(
    data: RankingBoards,
    modifier: Modifier = Modifier,
    onOpenRepo: (RankingRow) -> Unit = {},
) {
    if (data.boards.isEmpty()) {
        Box(modifier = modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
            Text(
                appString(R.string.ranking_empty),
                style = MaterialTheme.typography.bodySmall,
                color = Fusion.OnSurfaceFaint,
            )
        }
        return
    }
    var boardIdx by remember(data) { mutableIntStateOf(data.defaultBoardIndex()) }
    val board = data.boards.getOrNull(boardIdx) ?: data.boards.first()

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // 轴切换
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            data.boards.forEachIndexed { i, b ->
                val active = i == boardIdx
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(if (active) Fusion.Primary.copy(alpha = 0.16f) else Fusion.SurfaceAlt)
                        .border(
                            BorderStroke(1.dp, if (active) Fusion.Primary else Fusion.BorderAlt),
                            RoundedCornerShape(50),
                        )
                        .clickable { boardIdx = i }
                        .padding(horizontal = 13.dp, vertical = 7.dp),
                ) {
                    Text(
                        b.label,
                        fontSize = 13.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        color = if (active) Fusion.Primary else Fusion.OnSurfaceFaint,
                        maxLines = 1,
                    )
                }
            }
        }

        // 覆盖率脚注：多少条进榜、多少有下载数（「为什么它不在榜上」的实例级答案）
        val cov = if (data.coverageEntries > 0) {
            appString(
                R.string.ranking_coverage,
                data.coverageEntries,
                data.coverageFamilies,
                data.downloadsVisiblePct,
            )
        } else ""
        if (cov.isNotBlank()) {
            Text(
                cov,
                style = MaterialTheme.typography.labelSmall,
                color = Fusion.OnSurfaceFainter,
                modifier = Modifier.padding(horizontal = 2.dp),
            )
        }

        // 榜头口径（规则 3）
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = Fusion.SurfaceAlt.copy(alpha = 0.65f)),
            border = BorderStroke(1.dp, Fusion.BorderAlt),
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Default.BarChart,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                        tint = Fusion.Primary,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        board.label,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = Fusion.OnSurface,
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    board.note,
                    style = MaterialTheme.typography.labelSmall,
                    color = Fusion.OnSurfaceFaint,
                    lineHeight = 17.sp,
                )
                if (board.status != "ok" && board.statusText.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        board.statusText,
                        style = MaterialTheme.typography.labelSmall,
                        color = Fusion.Primary,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }

        // 榜体
        if (board.rows.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    board.statusText.ifBlank { appString(R.string.ranking_empty) },
                    style = MaterialTheme.typography.bodySmall,
                    color = Fusion.OnSurfaceFaint,
                )
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                board.rows.forEachIndexed { i, row ->
                    RankingRowCard(
                        rank = i + 1,
                        boardKey = board.key,
                        row = row,
                        onClick = { onOpenRepo(row) },
                    )
                }
            }
        }

        // 方法论脚注：明示「无综合分」
        if (data.methodology.isNotBlank()) {
            Text(
                appString(R.string.ranking_methodology),
                style = MaterialTheme.typography.labelSmall,
                color = Fusion.OnSurfaceFainter,
                modifier = Modifier.padding(horizontal = 2.dp, vertical = 2.dp),
            )
        }
    }
}

/** 榜单行：名次 + 徽标 + 家族名 + 指标。家族 >1 时显式标「N 个分支」 */
@Composable
internal fun RankingRowCard(
    rank: Int,
    boardKey: String,
    row: RankingRow,
    onClick: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = Fusion.Surface),
        border = BorderStroke(1.dp, Fusion.Border),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 名次：前三金银铜，与详情页社区榜徽章同一套色
            val rankColor = when (rank) {
                1 -> Color0xFFE0A82E
                2 -> Color0xFFA8B4C4
                3 -> Color0xFFC0764A
                else -> Fusion.OnSurfaceFaint
            }
            Box(
                modifier = Modifier
                    .width(30.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(rankColor.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "$rank",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = rankColor,
                )
            }
            Spacer(Modifier.width(10.dp))
            ProjectAvatar(
                logoUrl = row.logoUrl,
                owner = row.repoUrl.substringAfterLast('/').substringBefore('/').ifBlank {
                    row.repoUrl.substringAfter("github.com/", "").substringBefore('/')
                },
                fallbackName = row.label,
                size = 34.dp,
                shape = RoundedCornerShape(9.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    row.label,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (row.members > 1) {
                        RankingChip("${row.members} 个分支")
                    }
                    if (row.official) {
                        RankingChip(appString(R.string.emulator_badge_official), accent = true)
                    }
                    if (row.status == "quiet") {
                        RankingChip(appString(R.string.ranking_status_quiet))
                    } else if (row.status == "archived") {
                        RankingChip(appString(R.string.ranking_status_archived))
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            Text(
                rankingMetricText(boardKey, row),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = Fusion.Primary,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

@Composable
private fun RankingChip(text: String, accent: Boolean = false) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = if (accent) Fusion.Primary.copy(alpha = 0.12f) else Fusion.SurfaceAlt,
    ) {
        Text(
            text,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
            style = MaterialTheme.typography.labelSmall,
            color = if (accent) Fusion.Primary else Fusion.OnSurfaceFaint,
            maxLines = 1,
            softWrap = false,
        )
    }
}

// 前三名金银铜：与 EmulatorRankBadge 同源，抽成常量避免两处漂移
private val Color0xFFE0A82E = androidx.compose.ui.graphics.Color(0xFFE0A82E)
private val Color0xFFA8B4C4 = androidx.compose.ui.graphics.Color(0xFFA8B4C4)
private val Color0xFFC0764A = androidx.compose.ui.graphics.Color(0xFFC0764A)
