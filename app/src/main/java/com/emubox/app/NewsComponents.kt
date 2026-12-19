package com.emubox.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import coil.compose.AsyncImage
import coil.compose.SubcomposeAsyncImage
import androidx.compose.ui.layout.ContentScale
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

// 资讯卡片/详情弹窗/分页——从 EmulatorScreen.kt 整块搬出（结构闸门拆分）。

internal fun openNewsLink(context: Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
}

/** 新闻分类色块 */
private fun newsCategoryColor(category: String): Color = when (category) {
    "emulator" -> Color(0xFF059669)
    "driver" -> Color(0xFFEA580C)
    "runtime" -> Color(0xFF7C3AED)
    "component" -> Color(0xFF0D9488)
    "device" -> Color(0xFF2563EB)
    "eco" -> Color(0xFF2563EB)
    else -> Color(0xFF64748B)   // tech 泛科技
}

/** 详情页图片占位的统一样式：分类底色 + 破图图标，尺寸由调用方给。 */
@Composable
private fun NewsImageFallback(height: androidx.compose.ui.unit.Dp, category: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(height)
            .clip(RoundedCornerShape(10.dp))
            .background(newsCategoryColor(category).copy(alpha = 0.10f)),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            Icons.Default.BrokenImage,
            contentDescription = null,
            tint = newsCategoryColor(category).copy(alpha = 0.45f),
            modifier = Modifier.size(24.dp)
        )
    }
}

/** 新闻条目行（瘦身版）：分类标签 + 标题 + 一行摘要 + 时间。
 *  点击打开 App 内全文弹窗（不再跳外链，不暴露来源站名）。
 *  时间用相对时间，来源名一律不展示。 */
@Composable
internal fun NewsRowItem(item: NewsItem) {
    var showDetail by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier.fillMaxWidth().clickable { showDetail = true }
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (item.image.isNotBlank()) {
            // 图挂了不留 88×56 的白洞：底层铺分类底色 + 图标，图加载好再盖上去
            Box(
                modifier = Modifier
                    .size(width = 88.dp, height = 56.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(newsCategoryColor(item.category).copy(alpha = 0.10f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.Image,
                    contentDescription = null,
                    tint = newsCategoryColor(item.category).copy(alpha = 0.45f),
                    modifier = Modifier.size(20.dp)
                )
                AsyncImage(
                    model = item.image,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.matchParentSize()
                )
            }
            Spacer(Modifier.width(8.dp))
        }
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .background(newsCategoryColor(item.category).copy(alpha = 0.13f))
                .padding(horizontal = 6.dp, vertical = 2.dp)
        ) {
            Text(
                newsCategoryLabel(item),
                style = MaterialTheme.typography.labelSmall,
                color = newsCategoryColor(item.category)
            )
        }
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(
                item.title,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (item.summary.isNotBlank()) {
                Spacer(Modifier.height(1.dp))
                Text(
                    item.summary,
                    // 摘要是一句话，1 行只够看半句主谓宾；2 行能读完整句
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.height(1.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    formatRelativeTimeMs(item.publishedAt * 1000L),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (item.commentCount > 0) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        appString(R.string.emu_comment_count, item.commentCount),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
    if (showDetail) {
        NewsDetailDialog(item = item, onDismiss = { showDetail = false })
    }
}

/** 新闻全文弹窗（近全屏，仿指南窗口）：标题 + 分类 + 时间 + 正文。
 *  正文优先用 data.body（资讯正文 / release 完整日志），无全文时回退摘要。
 *  「查看原文」对所有条目可用；「翻译」只给官方组件/运行库/驱动条目（type 非空），
 *  中文资讯本身就是中文，翻译无意义。资讯条目底部展示「来源：IT之家」署名。 */
@Composable
private fun NewsDetailDialog(item: NewsItem, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var translated by remember { mutableStateOf<String?>(null) }
    var translating by remember { mutableStateOf(false) }
    val isOfficial = item.type.isNotBlank()
    val baseText = item.body.takeIf { it.isNotBlank() } ?: item.summary
    val showText = translated ?: baseText
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.92f),
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp, vertical = 14.dp)
            ) {
                // 顶栏：分类 + 标题 + 关闭
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(newsCategoryColor(item.category).copy(alpha = 0.13f))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            newsCategoryLabel(item),
                            style = MaterialTheme.typography.labelSmall,
                            color = newsCategoryColor(item.category)
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        item.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f),
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = appString(R.string.cancel))
                    }
                }
                // 元信息行：时间 · 作者署名 · 评论数（沉浸式阅读页头部，替代原裸时间行）
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        buildString {
                            append(formatRelativeTimeMs(item.publishedAt * 1000L))
                            if (item.author.isNotBlank()) append(" · ").append(item.author)
                            if (item.commentCount > 0) append(" · 评论 ").append(item.commentCount)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    // 翻译改顶栏小图标（设计稿 6.2：不再占底部大按钮位）；只给官方英文 release 条目
                    if (isOfficial && baseText.isNotBlank()) {
                        IconButton(
                            onClick = {
                                if (translated == null) {
                                    translating = true
                                    scope.launch {
                                        translated = translateText(baseText)
                                        translating = false
                                    }
                                } else {
                                    translated = null
                                }
                            },
                            enabled = !translating
                        ) {
                            if (translating) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            } else {
                                // 原来是往 48dp 的 IconButton 里塞文字，英文 "Translate" 会折成
                                // "Transla/te" 两行溢出；换回图标，选中态用主色表示
                                Icon(
                                    Icons.Default.Translate,
                                    contentDescription = if (translated != null) {
                                        appString(R.string.show_original)
                                    } else {
                                        appString(R.string.translate)
                                    },
                                    tint = if (translated != null) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                // 正文（可滚动）
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    if (showText.isBlank()) {
                        Text(
                            appString(if (isOfficial) R.string.news_no_body_official else R.string.news_no_body),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                        ) {
                            // 封面图：设备/生态类报道的信息有一半在图里，只有文字等于缺内容
                            if (item.image.isNotBlank()) {
                                // 封面挂了原来会塌成 0 高，图和文字一起消失也没提示；
                                // 失败时留一块同色占位，至少让人知道"这里本来有图"
                                SubcomposeAsyncImage(
                                    model = item.image,
                                    contentDescription = null,
                                    contentScale = ContentScale.FillWidth,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp)),
                                    error = {
                                        NewsImageFallback(height = 120.dp, category = item.category)
                                    }
                                )
                                Spacer(Modifier.height(10.dp))
                            }
                            // Release 正文是 Markdown 原文，直接 Text 渲染会把 ## / ** / [文字](网址)
                            // 原样显示出来；资讯纯文本也可能残留 <br>/<p> 标签，同一套轻量清理复用；
                            // 翻译结果已是纯文本，不再处理
                            val transSnapshot = translated
                            val shownBody = remember(item.id, transSnapshot, baseText) {
                                if (transSnapshot != null) transSnapshot.trim()
                                else cleanReleaseBody(baseText)
                            }
                            // 分段渲染：普通文本 + 可点链接（正文里的 [文字](网址) 不再被拍平）
                            val segments = remember(item.id, shownBody) { parseBodySegments(shownBody) }
                            val linkColor = MaterialTheme.colorScheme.primary
                            Text(
                                text = buildAnnotatedString {
                                    segments.forEach { seg ->
                                        when (seg) {
                                            is BodySegment.Text -> append(cleanReleaseBody(seg.value))
                                            is BodySegment.Link -> {
                                                withLink(LinkAnnotation.Url(seg.url)) {
                                                    withStyle(SpanStyle(color = linkColor)) { append(seg.label) }
                                                }
                                            }
                                        }
                                    }
                                },
                                style = MaterialTheme.typography.bodyMedium
                            )
                            // 正文内嵌图（GitHub user-attachments / <img>）：示例图、对比图都在这里，
                            // 只渲染文字等于丢掉一半内容；官方条目从 body 提取，资讯条目用脚本入库的数组
                            val inlineImgs = remember(item.id) {
                                (if (isOfficial) inlineImages(item.body) else emptyList()) +
                                    item.inlineImages
                            }.distinct().take(6)
                            inlineImgs.forEach { url ->
                                Spacer(Modifier.height(8.dp))
                                SubcomposeAsyncImage(
                                    model = url,
                                    contentDescription = null,
                                    contentScale = ContentScale.FillWidth,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp)),
                                    error = {
                                        NewsImageFallback(height = 96.dp, category = item.category)
                                    }
                                )
                            }
                        }
                    }
                }
                // 资讯条目来源署名（合规转载口径）；官方 release 条目不显示
                if (!isOfficial) {
                    Text(
                        appString(R.string.source_format, item.source.ifBlank {
                            appString(R.string.news_source_ithome)
                        }),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }
                // 免责声明（脚本从详情页提取；有才显示）
                if (item.declaration.isNotBlank()) {
                    Text(
                        item.declaration,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }
                // 底部操作：翻译已挪顶栏小图标；「查看原文」按转载口径保留，
                // 正文只是纯文本摘要，用户要追原文得留一个出口
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (item.commentCount > 0) {
                        // 评论折叠区位（上游评论接口不开放，先显计数——审查口径：上游硬性限制）
                        Text(
                            appString(R.string.emu_comments) + " " + item.commentCount,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (item.url.isNotBlank()) {
                        OutlinedButton(onClick = { openNewsLink(context, item.url) }) {
                            Text(appString(R.string.view_original))
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDismiss) { Text(appString(R.string.close)) }
                }
            }
        }
    }
}

/** Release 正文的 Markdown 轻量清理：留文字、去标记。
 *  这里不做完整 Markdown 渲染（引入 parser 会把 60MB 包再撑大，且 release 正文以段落为主），
 *  只处理正文里实际出现的几种标记：标题井号、粗体/行内代码星号、链接括号、引用符号。 */
private fun cleanReleaseBody(raw: String): String {
    if (raw.isBlank()) return raw
    var t = raw
    // 图片单独成区展示，正文里先摘掉，避免留下空括号
    t = t.replace(Regex("!\\[[^\\]]*\\]\\([^)\\s]+\\)"), "")
    t = t.replace(Regex("<img[^>]*>", RegexOption.IGNORE_CASE), "")
    // [文字](链接) 保留原样：详情页渲染为可点链接（parseBodySegments 消费）；
    // 裸网址在文本段里略读不畅，但链接段负责跳转，这里不再折叠成纯文字
    // 标题符号（行首 #）
    t = t.replace(Regex("(?m)^#{1,6}\\s*"), "")
    // 粗体 / 斜体 / 行内代码
    t = t.replace(Regex("\\*\\*([^*\\n]+)\\*\\*"), "$1")
    t = t.replace(Regex("(?<![*\\w])\\*([^*\\n]+)\\*(?![*\\w])"), "$1")
    t = t.replace(Regex("`([^`\\n]+)`"), "$1")
    // 引用与分割线
    t = t.replace(Regex("(?m)^&gt;\\s?"), "")
    t = t.replace(Regex("(?m)^>\\s?"), "")
    t = t.replace(Regex("(?m)^\\s*[-*_]{3,}\\s*$"), "")
    // HTML 换行/段落标签
    t = t.replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
    t = t.replace(Regex("</p>", RegexOption.IGNORE_CASE), "\n")
    t = t.replace(Regex("<[^>]+>"), "")
    // 连续空行压成一段间隔
    t = t.replace(Regex("\\n{3,}"), "\n\n")
    return t.trim()
}

/** 提取正文内嵌图片地址（Markdown 与 HTML 两种写法），去重并保持顺序，最多 6 张 */
private fun inlineImages(raw: String): List<String> {
    if (raw.isBlank()) return emptyList()
    val urls = buildList {
        Regex("!\\[[^\\]]*\\]\\(([^)\\s]+)\\)").findAll(raw).forEach { add(it.groupValues[1]) }
        Regex("<img[^>]+src=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE).findAll(raw)
            .forEach { add(it.groupValues[1]) }
    }
    return urls
        .filter { it.startsWith("http://") || it.startsWith("https://") }
        .distinct()
        .take(6)
}

@Composable
internal fun NewsPager(
    total: Int,
    page: Int,
    pageSize: Int,
    onPage: (Int) -> Unit
) {
    if (total <= pageSize) return
    val maxPage = ((total + pageSize - 1) / pageSize).coerceAtMost(20)
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        TextButton(
            onClick = { onPage(0) },
            enabled = page > 0,
            contentPadding = PaddingValues(horizontal = 8.dp)
        ) {
            Text(appString(R.string.emu_pager_first), style = MaterialTheme.typography.labelSmall)
        }
        TextButton(
            onClick = { onPage((page - 1).coerceAtLeast(0)) },
            enabled = page > 0,
            contentPadding = PaddingValues(horizontal = 8.dp)
        ) {
            Text(appString(R.string.emu_pager_prev), style = MaterialTheme.typography.labelSmall)
        }
        Text(
            "${page + 1} / $maxPage",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        TextButton(
            onClick = { onPage((page + 1).coerceAtMost(maxPage - 1)) },
            enabled = page < maxPage - 1,
            contentPadding = PaddingValues(horizontal = 8.dp)
        ) {
            Text(appString(R.string.emu_pager_next), style = MaterialTheme.typography.labelSmall)
        }
    }
}


/**
 * 分区 → 新闻条目的归属判定。
 *
 * 数据管道只产生 emulator / device / component / driver / tech 五类，
 * 但页面上有「运行库」分区。一直用 category == "runtime" 严格比对，
 * 数据里根本没有这个值 —— 运行库资讯因此恒为空（用户看到的就是「没有信息」）。
 *
 * 按既定口径拆 component：Wine / Box64 / Proton / FEX 属「组件」，
 * DXVK / VKD3D(D7VK) / Wine Mono / Wine Gecko / Mono 属「运行库」。
 */

