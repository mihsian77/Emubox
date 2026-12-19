package com.emubox.app

// 模拟器标签/排序/搜索文本——从 EmulatorScreen.kt 整块搬出（结构闸门拆分）。
// 逻辑逐行未改；跨文件调用的 private 提升为 internal。

internal val EMULATOR_TOPIC_NOISE = setOf(
    "android", "emulator", "emulators", "emulation", "windows", "linux", "macos",
    "ios", "java", "kotlin", "cpp", "c", "python", "rust", "open-source",
    "mit-license", "gpl-3.0", "game", "games", "gaming", "app", "tool", "tools"
)

/**
 * 平台标签（搜索索引 / 兜底）：数据里是 ps2 / switch 这种 key。
 * 含中文的显示值挪进 mapOf（数据查表，避开 check-i18n 的 when 分支正则）；
 * UI 显示请用 [platformLabelRes] + appString，走双语资源（D-87）。
 */
private val PLATFORM_ZH = mapOf(
    "windows-pc" to "Windows 游戏",
    "arcade" to "街机",
    "terminal" to "终端",
    "android" to "安卓",
    "visual-novel" to "视觉小说",
    "multi" to "多平台",
    "nc2000" to "文曲星 NC2000",
    "bada" to "三星 Bada",
    "adventure" to "文字冒险",
    "web" to "网页",
)
internal fun emulatorPlatformLabel(platform: String): String = PLATFORM_ZH[platform] ?: when (platform) {
    "switch" -> "Switch"
    // Switch 2 单独一档：数据里 switch2 ⊂ switch，合并显示会让「Switch 2」
    // 筛选里出现一堆只跑 Switch 1 的项目，反过来也容易被误当成能跑 NS2。
    "switch2" -> "Switch 2"
    "ps5" -> "PS5"
    "ps4" -> "PS4"
    "ps3" -> "PS3"
    "ps2" -> "PS2"
    "ps1" -> "PS1"
    "psp" -> "PSP"
    "psvita" -> "PS Vita"
    "3ds" -> "3DS"
    "nds" -> "NDS"
    "gba" -> "GBA"
    "gbc" -> "GBC"
    "gb" -> "GB"
    "n64" -> "N64"
    "nes" -> "FC / NES"
    "snes" -> "SFC / SNES"
    "gamecube" -> "NGC"
    "wii" -> "Wii"
    "wii-u" -> "Wii U"
    "dreamcast" -> "Dreamcast"
    "saturn" -> "Saturn"
    "xbox" -> "Xbox"
    "xbox360" -> "Xbox 360"
    "dos" -> "DOS"
    "ios" -> "iOS"
    // 以下为 2026-11-12 补齐：数据里在用、但此前落到 else 直接显示 key 的平台
    "atari-st" -> "Atari ST"
    "atari-2600" -> "Atari 2600"
    "atari-jaguar" -> "Atari Jaguar"
    "atari-lynx" -> "Atari Lynx"
    "amiga" -> "Amiga"
    "amstrad-cpc" -> "Amstrad CPC"
    "apple2" -> "Apple II"
    "c64" -> "C64"
    "msx" -> "MSX"
    "pc-88" -> "PC-88"
    "pc-98" -> "PC-98"
    "pc-6001" -> "PC-6001"
    "pc-engine" -> "PC Engine"
    "mega-drive" -> "Mega Drive"
    "master-system" -> "Master System"
    "game-gear" -> "Game Gear"
    "sg-1000" -> "SG-1000"
    "colecovision" -> "ColecoVision"
    "neo-geo" -> "Neo Geo"
    "neo-geo-pocket" -> "Neo Geo Pocket"
    "wonderswan" -> "WonderSwan"
    "virtual-boy" -> "Virtual Boy"
    "pocketstation" -> "PocketStation"
    "philips-p2000" -> "Philips P2000"
    "zeebo" -> "Zeebo"
    "zx-spectrum" -> "ZX Spectrum"
    "model3" -> "Model 3"
    "java-me" -> "J2ME"
    "brew" -> "BREW"
    "symbian" -> "Symbian"
    "windows-mobile" -> "Windows Mobile"
    "pico-8" -> "PICO-8"
    "wiiu" -> "Wii U"
    else -> platform
}

/** 平台标签资源键：UI 显示走 appString；纯英文/型号名直接回退 key（见 [emulatorPlatformLabel]） */
internal fun platformLabelRes(platform: String): Int? = when (platform) {
    "windows-pc" -> R.string.plat_windows_pc
    "arcade" -> R.string.plat_arcade
    "terminal" -> R.string.plat_terminal
    "android" -> R.string.plat_android
    "visual-novel" -> R.string.plat_visual_novel
    "multi" -> R.string.plat_multi
    "nc2000" -> R.string.plat_nc2000
    "bada" -> R.string.plat_bada
    "adventure" -> R.string.plat_adventure
    "web" -> R.string.plat_web
    else -> null
}

/** 用途分区顺序：与 registry 的 section 字段一致 */
internal val EMULATOR_SECTION_ORDER = listOf(
    "console-emulation", "windows-compat", "native-port", "frontend-tool",
    "terminal-env", "vn-engine", "ios-compat", "macos-compat"
)

/**
 * 分区标签（搜索索引专用，固定中文——中文搜索「原生移植」要命中）。
 * 用查表而非 when 分支：这些中文是数据（搜索索引），不是 UI 硬编码，
 * 挪出 when 可让 check-i18n 的「when 分支硬编码」正则不再误报（D-82）。
 * UI 显示请用 [sectionLabelRes] + appString，走双语资源。
 */
private val SECTION_SEARCH_ZH = mapOf(
    "console-emulation" to "主机模拟",
    "windows-compat" to "Windows 兼容层",
    "native-port" to "原生移植",
    "frontend-tool" to "前端与工具",
    "terminal-env" to "终端与 Linux 环境",
    "vn-engine" to "视觉小说引擎",
    "ios-compat" to "iOS 兼容",
    "macos-compat" to "macOS 兼容",
)
internal fun emulatorSectionLabel(section: String): String = SECTION_SEARCH_ZH[section] ?: section


/** 分区标签的资源键：UI 显示走 appString，中英各一份 */
internal fun sectionLabelRes(section: String): Int? = when (section) {
    "console-emulation" -> R.string.sec_console_emulation
    "windows-compat" -> R.string.sec_windows_compat
    "native-port" -> R.string.sec_native_port
    "frontend-tool" -> R.string.sec_frontend_tool
    "terminal-env" -> R.string.sec_terminal_env
    "vn-engine" -> R.string.sec_vn_engine
    "ios-compat" -> R.string.sec_ios_compat
    "macos-compat" -> R.string.sec_macos_compat
    else -> null
}

/**
 * 平台家族顺序：按条目数从多到少排（任天堂 89 / 索尼 46 在前），
 * 让最常点的两组落在拇指够得着的左侧。
 */
internal val EMULATOR_FAMILY_ORDER = listOf(
    "nintendo", "sony", "retro-computer", "sega",
    "arcade-handheld", "pc", "microsoft", "mobile-legacy"
)

/**
 * 二级轴按分区换。统一套平台家族会让两个分区失效：
 * windows-compat 49/50 全落 pc 一族（二级被「少于 3 族隐藏」吞掉），
 * frontend-tool 22 条无家族、剩下 10 条按「服务的主机」归类（PS5 工具落索尼系）。
 * 所以这些分区改按容器方案 / 类型 / 提供什么分，键值由 scripts/derive_subcategory.py 派生。
 */
internal val SECTION_FAMILY_ORDER = mapOf(
    "windows-compat" to listOf(
        "winlator", "gamehub", "bannerhub", "mobox", "other-container", "launcher-tool", "desktop"
    ),
    "frontend-tool" to listOf("frontend", "tool", "emulator"),
    "terminal-env" to listOf("terminal-app", "linux-env", "display-svc"),
)

/** 第三级「具体机型」只在这两个分区有意义；容器方案/类型分组下面没有机型可言 */
internal val SECTION_WITH_PLATFORM_ROW = setOf("all", "console-emulation", "native-port")

internal fun emulatorFamilyKeys(e: EmulatorEntry, section: String): List<String> =
    when (section) {
        "windows-compat", "frontend-tool", "terminal-env", "vn-engine" ->
            listOfNotNull(e.subcategory.takeIf { it.isNotBlank() })
        else -> e.platformFamilies
    }

/** 二级 chip 中文文案（搜索索引 / 兜底）：同一套 key 在不同分区含义不同（frontend 在前端区是「启动器」，不是平台） */
private val FAMILY_ZH_BY_SECTION = mapOf(
    "windows-compat" to mapOf(
        "winlator" to "Winlator 系",
        "gamehub" to "GameHub 系",
        "bannerhub" to "BannerHub 系",
        "mobox" to "Mobox 系",
        "other-container" to "其他容器",
        "launcher-tool" to "启动器与工具",
        "desktop" to "桌面 / 主机端",
    ),
    "frontend-tool" to mapOf(
        "frontend" to "前端启动器",
        "tool" to "工具",
        "emulator" to "独立模拟器",
    ),
    "terminal-env" to mapOf(
        "terminal-app" to "终端应用",
        "linux-env" to "Linux 环境",
        "display-svc" to "显示服务",
    ),
)
internal fun emulatorFamilyLabel(section: String, family: String): String {
    val m = FAMILY_ZH_BY_SECTION[section]
    return if (m != null) m[family] ?: family else emulatorFamilyLabel(family)
}

/** 二级 chip 资源键：UI 走 appString；无分区特化时回退一级家族标签资源 */
internal fun familyLabelRes(section: String, family: String): Int? = when (section) {
    "windows-compat" -> when (family) {
        "winlator" -> R.string.fam_wc_winlator
        "gamehub" -> R.string.fam_wc_gamehub
        "bannerhub" -> R.string.fam_wc_bannerhub
        "mobox" -> R.string.fam_wc_mobox
        "other-container" -> R.string.fam_wc_other_container
        "launcher-tool" -> R.string.fam_wc_launcher_tool
        "desktop" -> R.string.fam_wc_desktop
        else -> null
    }
    "frontend-tool" -> when (family) {
        "frontend" -> R.string.fam_ft_frontend
        "tool" -> R.string.fam_ft_tool
        "emulator" -> R.string.fam_ft_emulator
        else -> null
    }
    "terminal-env" -> when (family) {
        "terminal-app" -> R.string.fam_te_terminal_app
        "linux-env" -> R.string.fam_te_linux_env
        "display-svc" -> R.string.fam_te_display_svc
        else -> null
    }
    else -> familyLabelRes(family)
}

/** 家族标签（搜索索引 / 兜底）：一级分区太粗（主机模拟 223 条），家族是「先认厂商，再认机型」的中间层 */
private val FAMILY_ZH = mapOf(
    "sony" to "索尼系",
    "nintendo" to "任天堂系",
    "microsoft" to "微软系",
    "sega" to "世嘉系",
    "arcade-handheld" to "街机与掌机",
    "retro-computer" to "复古电脑",
    "mobile-legacy" to "老移动系统",
    "pc" to "PC 与移动端",
)
internal fun emulatorFamilyLabel(family: String): String = FAMILY_ZH[family] ?: family

/** 一级家族资源键：UI 走 appString */
internal fun familyLabelRes(family: String): Int? = when (family) {
    "sony" -> R.string.fam_sony
    "nintendo" -> R.string.fam_nintendo
    "microsoft" -> R.string.fam_microsoft
    "sega" -> R.string.fam_sega
    "arcade-handheld" -> R.string.fam_arcade_handheld
    "retro-computer" -> R.string.fam_retro_computer
    "mobile-legacy" -> R.string.fam_mobile_legacy
    "pc" -> R.string.fam_pc
    else -> null
}

/**
 * 家族 → 机型。用于「进了家族只看自家机型」：
 * 一条多机型条目可能 platforms=[dreamcast, gb]，落 sega + nintendo 两个家族，
 * 不按这张表过滤的话，「世嘉系」下面会冒出 GB，「微软系」下面会冒出 PS3。
 * 与 scripts/derive_platform_families.py 的 FAMILIES 一一对应，改一边要改两边。
 */
internal val EMULATOR_FAMILY_PLATFORMS: Map<String, Set<String>> = mapOf(
    "sony" to setOf("ps1", "ps2", "ps3", "ps4", "ps5", "psp", "psvita", "pocketstation"),
    "nintendo" to setOf(
        "nes", "snes", "n64", "gamecube", "wii", "wiiu", "switch", "switch2",
        "gb", "gbc", "gba", "nds", "3ds", "virtual-boy"
    ),
    "microsoft" to setOf("xbox", "xbox360"),
    "sega" to setOf(
        "dreamcast", "saturn", "mega-drive", "master-system", "game-gear",
        "sg-1000", "model3"
    ),
    "arcade-handheld" to setOf(
        "arcade", "neo-geo", "neo-geo-pocket", "wonderswan", "pc-engine",
        "atari-2600", "atari-jaguar", "atari-lynx", "colecovision"
    ),
    "retro-computer" to setOf(
        "dos", "amiga", "c64", "msx", "apple2", "pc-98", "zx-spectrum",
        "atari-st", "pc-6001", "amstrad-cpc", "philips-p2000", "nc2000", "pico-8"
    ),
    "mobile-legacy" to setOf("java-me", "symbian", "brew", "windows-mobile", "zeebo", "bada"),
    "pc" to setOf("windows-pc", "ios", "web"),
)

/**
 * 模拟器搜索文本：覆盖「用户实际会输入的东西」。
 * 原来只匹配 name/summary/description，搜「EX-Emulators.zip」「世嘉」「ps2」
 * 全部落空——用户以为库里没有，其实是没进匹配字段。
 * 平台、家族、分区、分类都同时写英文 key 和中文标签，中英文都能搜到。
 */
internal fun emulatorSearchText(e: EmulatorEntry): String = buildString {
    append(e.name).append(' ')
    append(e.nameZh).append(' ')
    append(e.summary).append(' ')
    append(e.description).append(' ')
    append(e.owner).append(' ')
    append(e.repo).append(' ')
    append(e.latestTag).append(' ')
    append(e.latestApkName).append(' ')
    e.platforms.forEach { append(it).append(' ').append(emulatorPlatformLabel(it)).append(' ') }
    e.platformFamilies.forEach { append(it).append(' ').append(emulatorFamilyLabel(it)).append(' ') }
    // Windows 兼容/前端工具的二级键（winlator / frontend…）也要能搜到中文标签
    if (e.subcategory.isNotBlank()) {
        append(e.subcategory).append(' ').append(emulatorFamilyLabel(e.section, e.subcategory)).append(' ')
    }
    append(e.section).append(' ').append(emulatorSectionLabel(e.section)).append(' ')
    append(e.category).append(' ').append(emulatorCategoryLabel(e.category))
}.lowercase()

/** gpuVendor 搜索关键词（中文别名；搜索索引数据，不随界面语言翻译） */
private val GPU_VENDOR_SEARCH_ZH = mapOf(
    "adreno" to "adreno 高通 骁龙 snapdragon",
    "mali" to "mali arm 马里",
    "xclipse" to "xclipse 三星 samsung rdna",
)

/** 驱动搜索文本：驱动包文件名（wrapper zip）是用户最常搜的东西，必须进匹配 */
internal fun driverSearchText(d: DriverRegistryEntry): String = buildString {
    append(d.name).append(' ')
    append(d.description).append(' ')
    append(d.notes).append(' ')
    append(d.owner).append(' ')
    append(d.repo).append(' ')
    // gpu_vendor 存的是 adreno / mali / xclipse，用户会输入「骁龙」「高通」
    append(GPU_VENDOR_SEARCH_ZH[d.gpuVendor] ?: d.gpuVendor).append(' ')
    append(d.driverType).append(' ')
    append(d.packageFormat).append(' ')
    append(d.frontend.orEmpty()).append(' ')
    append(d.targetEmulator).append(' ')
    append(d.latestTag).append(' ')
    d.gpuModels.forEach { append(it).append(' ') }
    d.gpuArch.forEach { append(it).append(' ') }
}.lowercase()

/** category 中文标签（搜索索引 / 兜底）：UI 显示请走 [categoryLabelRes] + appString */
private val CATEGORY_ZH = mapOf(
    "Winlator" to "Winlator 专区",
    "GameHub" to "GameHub 专区",
    "PC Emulator" to "PC 模拟器",
    "GameNative" to "GameNative 专区",
    "All In One" to "聚合前端",
    "Nintendo 3DS" to "任天堂 3DS",
    "PSVITA" to "PS Vita",
    "Emulator PS2" to "PS2 模拟",
    "Emulator PS3" to "PS3 模拟",
    "Emulator PS5" to "PS5 模拟",
    "Wii U Emulator" to "Wii U 模拟",
    "Sega Dreamcast" to "Dreamcast 模拟",
    "Nintendo GameCube / Wii" to "NGC / Wii 模拟",
    "Xbox" to "Xbox 模拟",
    "Nintendo Switch Emulator" to "Switch 模拟",
    "GAME" to "游戏",
    "PlayStation 1 Emulator" to "PS1 模拟",
    "Nintendo DS Emulator" to "NDS 模拟",
    "Game Boy Advance Emulator" to "GBA 模拟",
    "Nintendo 64 Emulator" to "N64 模拟",
    "Arcade Emulator" to "街机模拟",
    "Symbian Emulator" to "塞班模拟",
    "Java Emulator" to "Java 模拟",
    "iOS Emulator" to "iOS 模拟",
    "Game Port" to "游戏移植",
    "Super Nintendo Emulator" to "SFC 模拟",
    "Sega Model 3 Emulator" to "Model 3 模拟",
    "Atari Emulator" to "雅达利模拟",
    "Brew Emulator" to "Brew 模拟",
    "Pico-8 Emulator" to "Pico-8 模拟",
    "terminal" to "终端模拟",
    "console" to "主机模拟",
    "multi" to "多平台聚合",
)
internal fun emulatorCategoryLabel(category: String): String = CATEGORY_ZH[category] ?: category

/** category 标签资源键：UI 走 appString；搜索索引仍用 [emulatorCategoryLabel] 中文 */
internal fun categoryLabelRes(category: String): Int? = when (category) {
    "Winlator" -> R.string.cat_label_0
    "GameHub" -> R.string.cat_label_1
    "PC Emulator" -> R.string.cat_label_2
    "GameNative" -> R.string.cat_label_3
    "All In One" -> R.string.cat_label_4
    "Nintendo 3DS" -> R.string.cat_label_5
    "PSVITA" -> R.string.cat_label_6
    "Emulator PS2" -> R.string.cat_label_7
    "Emulator PS3" -> R.string.cat_label_8
    "Emulator PS5" -> R.string.cat_label_9
    "Wii U Emulator" -> R.string.cat_label_10
    "Sega Dreamcast" -> R.string.cat_label_11
    "Nintendo GameCube / Wii" -> R.string.cat_label_12
    "Xbox" -> R.string.cat_label_13
    "Nintendo Switch Emulator" -> R.string.cat_label_14
    "GAME" -> R.string.cat_label_15
    "PlayStation 1 Emulator" -> R.string.cat_label_16
    "Nintendo DS Emulator" -> R.string.cat_label_17
    "Game Boy Advance Emulator" -> R.string.cat_label_18
    "Nintendo 64 Emulator" -> R.string.cat_label_19
    "Arcade Emulator" -> R.string.cat_label_20
    "Symbian Emulator" -> R.string.cat_label_21
    "Java Emulator" -> R.string.cat_label_22
    "iOS Emulator" -> R.string.cat_label_23
    "Game Port" -> R.string.cat_label_24
    "Super Nintendo Emulator" -> R.string.cat_label_25
    "Sega Model 3 Emulator" -> R.string.cat_label_26
    "Atari Emulator" -> R.string.cat_label_27
    "Brew Emulator" -> R.string.cat_label_28
    "Pico-8 Emulator" -> R.string.cat_label_29
    "terminal" -> R.string.cat_label_30
    "console" -> R.string.cat_label_31
    "multi" -> R.string.cat_label_32
    // registry 的 category 字段实际存的是中文值（342 条 '原生移植'…，与 section 一一对应），
    // 英文键映射匹配不上会走 else 原样返回中文——英文模式实测泄漏（D-80 终审）。
    "原生移植" -> R.string.sec_native_port
    "主机模拟" -> R.string.sec_console_emulation
    "前端与工具" -> R.string.sec_frontend_tool
    "Windows 兼容层" -> R.string.sec_windows_compat
    "终端与 Linux 环境" -> R.string.sec_terminal_env
    "视觉小说引擎" -> R.string.sec_vn_engine
    "iOS 兼容层" -> R.string.sec_ios_compat
    "macOS 兼容层" -> R.string.sec_macos_compat
    else -> null
}

