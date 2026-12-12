package com.emubox.app

import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.emubox.app.ui.theme.Fusion
import com.emubox.app.ui.theme.MedalColors
import java.util.*


@Composable
internal fun FusionFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val active = selected && enabled
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(
                if (active) Brush.linearGradient(colors = listOf(Fusion.GradientStart, Fusion.GradientEnd))
                else androidx.compose.ui.graphics.SolidColor(Fusion.SurfaceAlt)
            )
            .border(1.dp, if (active) Color.Transparent else Fusion.BorderAlt, RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp)
    ) {
        Text(
            label,
            fontSize = 13.sp,
            color = if (active) Color.White else Fusion.OnSurfaceDim.copy(alpha = if (enabled) 1f else 0.45f),
            fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * 标签 chip（只读）：驱动/组件/运行库/下载页的分类标签统一走这里，
 * 不再各页各写一套 SuggestionChip / AssistChip / Surface 徽章。
 * 样式与 RankingChip / EmulatorStatusBadge 同族：6dp 圆角 + 淡底 + 小号字。
 *
 * @param accent 真 = 主色淡底强调（推荐/选中语义）
 * @param containerColor/contentColor 显式色对（推荐/专属/通用这类语义分档），
 *   传了就盖过 accent 的默认取色；不传则回落 Fusion 色板。
 */
@Composable
internal fun FusionTagChip(
    text: String,
    modifier: Modifier = Modifier,
    accent: Boolean = false,
    containerColor: Color? = null,
    contentColor: Color? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
) {
    val bg = containerColor
        ?: if (accent) Fusion.Primary.copy(alpha = 0.12f) else Fusion.SurfaceAlt
    val fg = contentColor
        ?: if (accent) Fusion.Primary else Fusion.OnSurfaceFaint
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(6.dp),
        color = bg,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            leadingIcon?.invoke()
            Text(
                text,
                style = MaterialTheme.typography.labelSmall,
                color = fg,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun FusionSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            // 副色原先写死深色 0xFF1C2030：亮色主题下搜索条右半截会变成一块深灰板，
            // 与浅色页面完全割裂。改为跟随当前色板的 surface，亮/暗两套都自洽。
            .background(Brush.linearGradient(colors = listOf(Fusion.SurfaceAlt, Fusion.Surface)))
            .border(1.dp, Fusion.BorderAlt, RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            Icons.Default.Search,
            contentDescription = null,
            tint = Fusion.OnSurfaceDim,
            modifier = Modifier.size(18.dp)
        )
        Spacer(Modifier.width(8.dp))
        BasicTextField(
            value = query,
            onValueChange = onQueryChange,
            singleLine = true,
            textStyle = androidx.compose.ui.text.TextStyle(color = Fusion.OnSurface, fontSize = 14.sp),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(Fusion.GradientStart),
            modifier = Modifier.weight(1f)
        ) { inner ->
            if (query.isEmpty()) {
                Text(placeholder, color = Fusion.OnSurfaceDim, fontSize = 14.sp)
            }
            inner()
        }
    }
}

/** 排行榜名次徽章：前三金银铜，其余中性色。rank=0 表示不在社区榜内，不显示 */
@Composable
internal fun EmulatorRankBadge(rank: Int, modifier: Modifier = Modifier) {
    if (rank !in 1..99) return
    val rankColor = MedalColors.of(rank) ?: MaterialTheme.colorScheme.onSurfaceVariant
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(6.dp),
        color = rankColor.copy(alpha = 0.16f)
    ) {
        Text(
            "#$rank",
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = rankColor,
            maxLines = 1,
            softWrap = false
        )
    }
}

