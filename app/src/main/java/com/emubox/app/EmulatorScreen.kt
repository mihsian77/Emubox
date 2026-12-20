package com.emubox.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.emubox.app.ui.template.SectionTabs
import com.emubox.app.ui.theme.Fusion
import kotlinx.coroutines.launch
import java.util.*


/** 模拟器收藏：本地持久化（id 集合） */
private fun loadEmulatorFavs(context: Context): Set<String> =
    context.getSharedPreferences("emubox_favs", Context.MODE_PRIVATE)
        .getStringSet("emulator_favs", emptySet()) ?: emptySet()

private fun saveEmulatorFavs(context: Context, favs: Set<String>) {
    context.getSharedPreferences("emubox_favs", Context.MODE_PRIVATE)
        .edit().putStringSet("emulator_favs", favs).apply()
}


/** 模拟器专区：双列网格，卡片含分类徽章/最新版本/下载/仓库入口 */

/** 原站分类 -> 中文分区名（t3st31 / the412banner 分类体系） */
/** GitHub topics 里的无信息量词：平台/来源/语言这些已经在别处体现，再挂一遍是噪音 */
@Composable
fun EmulatorScreen(
    modifier: Modifier = Modifier,
    entries: List<EmulatorEntry>,
    insights: EmulatorInsights = EmulatorInsights(),
    ranking: RankingBoards = RankingBoards(),
    onDownload: (EmulatorEntry) -> Unit,
    /** 从设备页「可玩库」跳过来时带的平台值（ps2 / switch …）；n>0 才生效 */
    platformSeed: String = "",
    platformSeedNonce: Int = 0
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var sortMode by remember { mutableStateOf("popular") }
    var detailEntry by remember { mutableStateOf<EmulatorEntry?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    // 本地收藏（持久化）与视图模式
    var favorites by remember { mutableStateOf(loadEmulatorFavs(context)) }
    var viewMode by rememberSaveable { mutableStateOf("grid") }
    var onlyFav by remember { mutableStateOf(false) }
    // 对比槽（t3st31 compareSlots 移植）：最多 3 个项目
    var compareIds by remember { mutableStateOf(listOf<String>()) }
    var showCompare by remember { mutableStateOf(false) }
    // 两级筛选：先按用途分区（5 类，稳定），再按具体平台/家族细分。
    // 之前是一行 60+ 个分类 chips 横滑，找「PS2」要划半天。
    var filterSection by rememberSaveable { mutableStateOf("all") }
    val sectionOrder = remember(entries) {
        val seen = LinkedHashSet<String>()
        entries.forEach { if (it.section.isNotBlank()) seen.add(it.section) }
        EMULATOR_SECTION_ORDER.filter { it in seen } .ifEmpty { seen.toList() }
    }
    // 三级筛选：分区（5 类）→ 平台家族（8 个谱系）→ 具体机型。
    // 二级原来是具体平台平铺（前 18 个），PS5 / Switch / DOS 混在一行，
    // 且第 19 名之后的平台（atari-2600、colecovision、pico-8…）没有任何入口。
    // 中间插一层「家族」后，机型只在家族内出现，长尾也能全部列出。
    var filterPlatform by rememberSaveable { mutableStateOf("all") }
    var filterFamily by rememberSaveable { mutableStateOf("all") }

    // 可玩库跳转：平台值不在前 18 个机型里时，直接设 filterPlatform 会选中一个看不见的 chip，
    // 所以先用一条样本条目反查它属于哪个分区与家族，把三级筛选一起摆到位。
    LaunchedEffect(platformSeed, platformSeedNonce) {
        if (platformSeed.isNotBlank() && platformSeed != "all") {
            val sample = entries.firstOrNull { it.platforms.contains(platformSeed) }
            if (sample != null) {
                filterSection = sample.section
                filterFamily = sample.platformFamilies.firstOrNull() ?: "all"
            }
            filterPlatform = platformSeed
        }
    }
    val familyOrder = remember(entries, filterSection) {
        val count = HashMap<String, Int>()
        entries.filter { filterSection == "all" || it.section == filterSection }
            .forEach { e ->
                emulatorFamilyKeys(e, filterSection).forEach { count[it] = (count[it] ?: 0) + 1 }
            }
        val order = SECTION_FAMILY_ORDER[filterSection] ?: EMULATOR_FAMILY_ORDER
        val hit = order.filter { (count[it] ?: 0) > 0 }
        // 只有一两族时插这行没意义（视觉小说 3 条、老移动 13 条都不值得多一次点击）
        if (hit.size >= 3) hit else emptyList()
    }
    val platformOrder = remember(entries, filterSection, filterFamily) {
        if (filterSection !in SECTION_WITH_PLATFORM_ROW) emptyList() else {
            val count = HashMap<String, Int>()
            val own = EMULATOR_FAMILY_PLATFORMS[filterFamily]
            entries.filter { filterSection == "all" || it.section == filterSection }
                .filter { filterFamily == "all" || it.platformFamilies.contains(filterFamily) }
                .forEach { e ->
                    e.platforms.forEach { p ->
                        // 选了家族就只收自家机型，别把跨家族条目的其它机型也列出来
                        if (own == null || p in own) count[p] = (count[p] ?: 0) + 1
                    }
                }
            val sorted = count.entries
                .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
                .map { it.key }
            // 进了具体家族就全列（家族内最多几十个机型），「全部」时才截断防爆行
            if (filterFamily == "all") sorted.take(18) else sorted
        }
    }

    // 搜索索引：一次算好 354 条的匹配文本，别在每次按键时重拼字符串。
    val searchIndex = remember(entries) {
        entries.associate { it.id to emulatorSearchText(it) }
    }

    val filtered = remember(entries, filterSection, filterFamily, filterPlatform, sortMode, searchQuery, onlyFav, favorites, searchIndex) {
        val base = entries
            .filter { filterSection == "all" || it.section == filterSection }
            .filter { filterFamily == "all" || emulatorFamilyKeys(it, filterSection).contains(filterFamily) }
            .filter { filterPlatform == "all" || it.platforms.contains(filterPlatform) }
        val favFiltered = if (onlyFav) base.filter { it.id in favorites } else base
        // 空格分词 = AND：搜「索尼 ps2」要求两个词都命中，而不是匹配整串
        val terms = searchQuery.trim().lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
        val searched = if (terms.isEmpty()) favFiltered
        else favFiltered.filter { e ->
            val hay = searchIndex[e.id].orEmpty()
            terms.all { t -> hay.contains(t) }
        }
        when (sortMode) {
            "stars" -> searched.sortedByDescending { it.stars }
            "recent" -> searched.sortedByDescending { it.pushedAt }
            "forks" -> searched.sortedByDescending { it.forks }
            else -> searched.sortedByDescending { it.downloads + it.stars * 10L }
        }
    }

    // 更新动态：全部条目最新版本按时间倒序
    val newsList = remember(entries) {
        entries
            .filter { it.latestDate.isNotBlank() && it.latestTag.isNotBlank() }
            .sortedByDescending { it.latestDate }
            .take(10)
    }

    // 精选大卡：综合热度最高条目（方案 C hero 区）
    // 排序结果留着：英雄卡要说明「凭什么推它」，排名是最直接的一条依据。
    val heroRanking = remember(entries) { entries.sortedByDescending { it.downloads + it.stars * 10L } }
    val topEntry = heroRanking.firstOrNull()
    val heroReason = remember(topEntry, heroRanking.size) {
        topEntry?.let { heroReasonText(it, heroRanking.size) }.orEmpty()
    }

    // 分区/平台切换在顶部两行 chips，列表直接平铺，不再用折叠区块
    val flatItems = filtered

    // 模拟器页子分区：0 项目 / 1 推荐 / 2 动态 / 3 榜单
    // 原来「推荐+动态+榜单+热度+配方」全塞进列表末尾一个默认收起的折叠条，
    // 用户根本看不到，也不该滑到最底才有内容。
    var emuTab by remember { mutableStateOf(0) }

    Column(modifier = modifier.fillMaxSize()) {
    SectionTabs(
        tabs = listOf(
            appString(R.string.emu_tab_projects),
            appString(R.string.emu_tab_picks),
            appString(R.string.emu_tab_dynamic),
            appString(R.string.emu_tab_boards),
        ),
        selected = emuTab,
        onSelect = { emuTab = it },
    )
    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 32.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (emuTab == 0) item(key = "emulator_region_header", span = { GridItemSpan(maxLineSpan) }) {
            EmulatorSearchHeader(
                entryCount = entries.size,
                searchQuery = searchQuery,
                onSearchQueryChange = { searchQuery = it }
            )
        }
        if (emuTab == 0) item(key = "emulator_filter", span = { GridItemSpan(maxLineSpan) }) {
            EmulatorFilterPanel(
                sectionOrder = sectionOrder,
                familyOrder = familyOrder,
                platformOrder = platformOrder,
                filterSection = filterSection,
                filterFamily = filterFamily,
                filterPlatform = filterPlatform,
                sortMode = sortMode,
                onSectionClick = { sec ->
                    filterSection = sec
                    // 切分区时下面两级一起重置，否则会停在上一个分区才有的家族/机型上
                    filterFamily = "all"
                    filterPlatform = "all"
                },
                onFamilyClick = { f ->
                    filterFamily = f
                    // 换家族时机型必须重置：PS2 不属于任天堂系
                    filterPlatform = "all"
                },
                onPlatformClick = { filterPlatform = it },
                onSortChange = { sortMode = it }
            )
        }
if (emuTab == 0) item(key = "emulator_tools", span = { GridItemSpan(maxLineSpan) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // 总数只在头部说一次：没筛选时这里与头部「N 款」同值，说了是重复；
                // 筛过之后才变成另一个数，同屏两个数字读起来互相矛盾。
                EmulatorFilterCount(shown = flatItems.size, total = entries.size)
                Spacer(Modifier.weight(1f))
                IconToggleButton(
                    checked = onlyFav,
                    onCheckedChange = { onlyFav = it },
                    modifier = Modifier.clip(RoundedCornerShape(14.dp))
                ) {
                    Icon(
                        if (onlyFav) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                        contentDescription = null,
                        tint = if (onlyFav) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = { viewMode = if (viewMode == "grid") "list" else "grid" }) {
                    Icon(
                        if (viewMode == "grid") Icons.Default.List else Icons.Default.GridView,
                        contentDescription = null
                    )
                }
            }
        }
        if (compareIds.isNotEmpty()) {
            val compareEntries = compareIds.mapNotNull { id -> entries.firstOrNull { it.id == id } }
            if (compareEntries.isNotEmpty()) {
                if (emuTab == 0) item(key = "compare_bar", span = { GridItemSpan(maxLineSpan) }) {
                    CompareBar(
                        projects = compareEntries,
                        onOpen = { showCompare = true },
                        onClear = { compareIds = emptyList() }
                    )
                }
            }
        }
        // 空态：区分"清单还没拉回来"与"筛选没命中"，后者给出清除筛选入口。
        // 旧实现两种情况都显示"正在加载模拟器列表…"，搜索无结果时用户会一直等。
        if (flatItems.isEmpty()) {
            if (emuTab == 0) item(key = "emulator_empty_state", span = { GridItemSpan(maxLineSpan) }) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = Fusion.Surface)
                ) {
                    Column(Modifier.padding(20.dp)) {
                        if (entries.isEmpty()) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            Spacer(Modifier.height(12.dp))
                            Text(appString(R.string.emulator_loading))
                        } else {
                            Text(
                                appString(R.string.emulator_filter_empty),
                                style = MaterialTheme.typography.titleSmall
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                appString(
                                    R.string.emulator_filter_detail,
                                    searchQuery.ifBlank { appString(R.string.emulator_cat_all) },
                                    if (onlyFav) appString(R.string.emulator_fav_only) else ""
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = Fusion.OnSurfaceDim
                            )
                            Spacer(Modifier.height(10.dp))
                            FilledTonalButton(
                                onClick = {
                                    searchQuery = ""
                                    // 三级筛选任一层都可能把结果筛空，一键重置要全部回到「全部」
                                    filterSection = "all"
                                    filterFamily = "all"
                                    filterPlatform = "all"
                                    onlyFav = false
                                },
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Text(appString(R.string.clear_filters))
                            }
                        }
                    }
                }
            }
        }
        // 项目网格只属于「项目」tab。旧实现无条件铺满全部条目，
        // 推荐/动态的概览块被排到第 353 张卡之后，两个 tab 首屏逐像素相同。
        val gridEntries = if (emuTab == 0) flatItems else emptyList()
        gridEntries.forEach { entry ->
            item(key = entry.id, span = { GridItemSpan(if (viewMode == "list") maxLineSpan else 1) }) {
                if (viewMode == "list") {
                    EmulatorListRow(
                        entry = entry,
                        isFavorite = entry.id in favorites,
                        onToggleFavorite = {
                            favorites = if (entry.id in favorites) favorites - entry.id else favorites + entry.id
                            saveEmulatorFavs(context, favorites)
                        },
                        inCompare = entry.id in compareIds,
                        onToggleCompare = {
                            if (entry.id in compareIds) {
                                compareIds = compareIds - entry.id
                            } else if (compareIds.size < 3) {
                                compareIds = compareIds + entry.id
                            } else {
                                // 选满 3 个后再点原来毫无反应，用户以为按钮坏了
                                Toast.makeText(
                                    context,
                                    appStringFor(
                                    context,
                                    SettingsManager.getAppLanguage(),
                                    R.string.compare_limit_hint
                                ),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        },
                        onClickDetail = { detailEntry = entry },
                        onDownload = onDownload
                    )
                } else {
                    EmulatorCard(
                        entry = entry,
                        isFavorite = entry.id in favorites,
                        onToggleFavorite = {
                            favorites = if (entry.id in favorites) favorites - entry.id else favorites + entry.id
                            saveEmulatorFavs(context, favorites)
                        },
                        inCompare = entry.id in compareIds,
                        onToggleCompare = {
                            if (entry.id in compareIds) {
                                compareIds = compareIds - entry.id
                            } else if (compareIds.size < 3) {
                                compareIds = compareIds + entry.id
                            } else {
                                // 选满 3 个后再点原来毫无反应，用户以为按钮坏了
                                Toast.makeText(
                                    context,
                                    appStringFor(
                                    context,
                                    SettingsManager.getAppLanguage(),
                                    R.string.compare_limit_hint
                                ),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        },
                        onClickDetail = { detailEntry = entry },
                        onDownload = onDownload
                    )
                }
            }
        }
        // 概览区（推荐 / 动态 / 榜单）整体移到列表之后。
        // 列表型页面的第一任务是「找到并下载」：首屏必须见到结果，
        // 而不是先滚过英雄卡 + 简介 + 统计 + 排序说明才看到第一条。
        // 概览区（英雄卡 / 简介 / 统计 / 更新动态）与工具栏在列表非空时同样显示。
        // 旧实现把整块包在 flatItems.isEmpty() 里，真实数据一到位就全部消失。
        if (emuTab == 3) item(key = "emulator_ranking", span = { GridItemSpan(maxLineSpan) }) {
            RankingBoardsPanel(
                data = ranking,
                modifier = Modifier.padding(top = 4.dp),
                onOpenRepo = { row ->
                    // 优先开本库条目详情；库里没有（家族代表来自 ranking）再退仓库外链
                    val hit = entries.firstOrNull { it.id == row.repId || it.id == row.family }
                    if (hit != null) detailEntry = hit
                    else if (row.repoUrl.isNotBlank()) {
                        runCatching {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, android.net.Uri.parse(row.repoUrl))
                            )
                        }
                    }
                }
            )
        }
        if (emuTab != 0 && emuTab != 3) item(key = "emulator_dynamic", span = { GridItemSpan(maxLineSpan) }) {
            Column {
                    Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (emuTab == 1) {
                        topEntry?.let { hero ->
                            EmulatorHeroCard(
                                entry = hero,
                                categoryLabel = categoryLabelRes(hero.category)?.let { appString(it) } ?: emulatorCategoryLabel(hero.category),
                                reason = heroReason,
                                onClickDetail = { detailEntry = hero }
                            )
                        }
                        Text(
                            appString(R.string.emulator_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                        val officialCount = entries.count { it.official }
                        val direct = entries.count { it.latestApkUrl.isNotBlank() }
                        Text(
                            appString(R.string.emulator_summary, entries.size, officialCount, entries.size - officialCount, direct),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                        }
                        if (emuTab == 2 && insights.totalProjects > 0) {
                            EmulatorInsightsCard(insights = insights)
                        }
                        val news = newsList
                        if (emuTab == 2 && news.isNotEmpty()) {
                            EmulatorNewsCard(news = news, onOpen = { detailEntry = it })
                        }
                        if (emuTab == 2 && insights.trending14.isNotEmpty()) {
                            EmulatorTrendingCard(
                                trending = insights.trending14,
                                baseDate = insights.trendBaseDate,
                                latestDate = insights.trendLatestDate,
                                entries = entries,
                                onOpen = { detailEntry = it }
                            )
                        }
                        if (emuTab == 2 && insights.categoryDownloads.size > 1) {
                            EmulatorCategoryShareCard(categories = insights.categoryDownloads)
                        }
                        if (emuTab == 2 && insights.recipes.isNotEmpty()) {
                            EmulatorRecipesCard(recipes = insights.recipes)
                        }
                    }
            }
        }
    }
    }

    detailEntry?.let { entry ->
        EmulatorDetailDialog(
            initialEntry = entry,
            onDismiss = { detailEntry = null },
            onDownloadAsset = { url, name ->
                AppDownloadScope.launch { downloadEmulatorAsset(context, entry.name, url, name) }
            }
        )
    }

    if (showCompare) {
        val compareEntries = compareIds.mapNotNull { id -> entries.firstOrNull { it.id == id } }
        if (compareEntries.size >= 2) {
            EmulatorCompareDialog(
                projects = compareEntries,
                onRemove = { id -> compareIds = compareIds - id },
                onDismiss = { showCompare = false }
            )
        } else {
            showCompare = false
        }
    }
}

/** 分区标题 + 渐变搜索条（从 EmulatorScreen 区头整块抽出，渲染逻辑未改） */
@Composable
private fun EmulatorSearchHeader(
    entryCount: Int,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit
) {
    Column {
        // 融合风渐变标题
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp)
        ) {
            Text(
                appString(R.string.emulator_region),
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                color = Fusion.OnSurface,
                modifier = Modifier.weight(1f)
            )
            Text(
                appString(R.string.emu_count_models, entryCount),
                fontSize = 12.sp,
                color = Fusion.OnSurfaceFainter
            )
        }
        Spacer(Modifier.height(8.dp))
        // 渐变搜索条（方案 C）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(
                    Brush.linearGradient(
                        colors = listOf(Fusion.SurfaceAlt, Fusion.SurfaceAlt.copy(alpha = 0.9f))
                    )
                )
                .border(1.dp, Fusion.BorderAlt, RoundedCornerShape(14.dp))
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("🔍", fontSize = 14.sp)
            Spacer(Modifier.width(8.dp))
            BasicTextField(
                value = searchQuery,
                onValueChange = onSearchQueryChange,
                singleLine = true,
                textStyle = androidx.compose.ui.text.TextStyle(
                    fontSize = 14.sp,
                    color = Fusion.OnSurfaceDim
                ),
                modifier = Modifier.weight(1f),
                decorationBox = { inner ->
                    if (searchQuery.isEmpty()) {
                        Text(
                            appString(R.string.emulator_search_hint),
                            fontSize = 14.sp,
                            color = Fusion.OnSurfaceFainter
                        )
                    }
                    inner()
                }
            )
            if (searchQuery.isNotEmpty()) {
                Text(
                    "×",
                    fontSize = 15.sp,
                    color = Fusion.OnSurfaceFainter,
                    modifier = Modifier.clickable { onSearchQueryChange("") }
                )
            }
        }
    }
}

/** 三级筛选 + 排序下拉（从 EmulatorScreen 整块抽出；重置语义留在调用方的回调里） */
@Composable
private fun EmulatorFilterPanel(
    sectionOrder: List<String>,
    familyOrder: List<String>,
    platformOrder: List<String>,
    filterSection: String,
    filterFamily: String,
    filterPlatform: String,
    sortMode: String,
    onSectionClick: (String) -> Unit,
    onFamilyClick: (String) -> Unit,
    onPlatformClick: (String) -> Unit,
    onSortChange: (String) -> Unit
) {
    Column {
        // 一级：用途分区
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf("all").plus(sectionOrder).forEach { sec ->
                FusionFilterChip(
                    label = if (sec == "all") appString(R.string.emulator_cat_all)
                    else sectionLabelRes(sec)?.let { appString(it) } ?: emulatorSectionLabel(sec),
                    selected = filterSection == sec,
                    onClick = { onSectionClick(sec) }
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        // 二级：主机模拟/原生移植按平台家族，Windows 兼容按容器方案，前端工具按类型。
        // 少于 3 组的分区不出这一行——插一层等于多一次点击。
        if (familyOrder.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf("all").plus(familyOrder).forEach { f ->
                    FusionFilterChip(
                        label = if (f == "all") {
                            if (filterSection == "console-emulation") appString(R.string.emulator_all_vendors) else appString(R.string.emulator_cat_all)
                        } else familyLabelRes(filterSection, f)?.let { appString(it) } ?: emulatorFamilyLabel(filterSection, f),
                        selected = filterFamily == f,
                        onClick = { onFamilyClick(f) }
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
        }
        // 三级：具体机型。进了家族就全列（家族内不会有几十个），
        // 「全部」时截断 18 个，避免一行滑不到头。容器/类型分组下面没有机型，整行不出。
        if (platformOrder.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf("all").plus(platformOrder).forEach { p ->
                    FusionFilterChip(
                        label = if (p == "all") appString(R.string.emulator_platform_all)
                        else platformLabelRes(p)?.let { appString(it) } ?: emulatorPlatformLabel(p),
                        selected = filterPlatform == p,
                        onClick = { onPlatformClick(p) }
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        // 排序原来是 4 个 emoji 按钮（🔥 ★ ⑂ 🕒），含义全靠猜；
        // 换成带文字的下拉，当前排序直接可读。
        var sortMenuOpen by remember { mutableStateOf(false) }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                appString(R.string.emulator_sort_by),
                style = MaterialTheme.typography.labelMedium,
                color = Fusion.OnSurfaceDim
            )
            Spacer(Modifier.weight(1f))
            Box {
                TextButton(onClick = { sortMenuOpen = true }) {
                    Text(
                        when (sortMode) {
                            "stars" -> appString(R.string.emulator_sort_stars)
                            "recent" -> appString(R.string.emulator_sort_recent)
                            "forks" -> appString(R.string.emulator_sort_forks)
                            else -> appString(R.string.emulator_sort_popular)
                        },
                        style = MaterialTheme.typography.labelMedium
                    )
                    Icon(Icons.Default.ArrowDropDown, contentDescription = null)
                }
                DropdownMenu(
                    expanded = sortMenuOpen,
                    onDismissRequest = { sortMenuOpen = false }
                ) {
                    listOf("popular", "stars", "recent", "forks").forEach { s ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    when (s) {
                                        "stars" -> appString(R.string.emulator_sort_stars)
                                        "recent" -> appString(R.string.emulator_sort_recent)
                                        "forks" -> appString(R.string.emulator_sort_forks)
                                        else -> appString(R.string.emulator_sort_popular)
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (s == sortMode) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurface
                                )
                            },
                            onClick = {
                                onSortChange(s)
                                sortMenuOpen = false
                            }
                        )
                    }
                }
            }
        }
    }
}

/**
 * 项目页的「筛选后结果数」。
 *
 * 只在筛选生效（结果数与总数不等）时显示——头部已经报过一次总数，默认状态下再说一遍
 * 就是同一个数字出现两次；一旦筛过、两个数分叉，同屏并排又像在互相矛盾。
 */
@Composable
private fun EmulatorFilterCount(shown: Int, total: Int) {
    if (shown == total) return
    Text(
        appString(R.string.emulator_result_count, shown),
        style = MaterialTheme.typography.labelMedium,
        color = Fusion.OnSurfaceDim
    )
}
