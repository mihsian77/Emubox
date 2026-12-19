package com.emubox.app

import androidx.compose.runtime.Composable
import androidx.annotation.StringRes
import org.json.JSONArray
import org.json.JSONObject

/**
 * Windows 运行库条目（来自 The412Banner/winlator-contents components.json，Bottles 步骤格式）。
 * 一个组件可能包含多个安装步骤（install_exe / archive_extract / copy_dll 等），
 * 下载时取第一个可下载文件（url 非空）作为主文件。
 */
data class RuntimeComponent(
    val name: String,
    val description: String,
    val provider: String,
    val category: RuntimeCategory,
    val status: String, // ready / needs-upstream / pending-manual
    val dependencies: List<String>,
    val steps: List<RuntimeStep>,
    val primaryFile: RuntimeFile?
) {
    val isReady: Boolean get() = status == "ready"
    val fileSize: Long get() = primaryFile?.size ?: 0L
    val checksum: String get() = primaryFile?.checksum.orEmpty()
    val downloadUrl: String get() = primaryFile?.url.orEmpty()
    val fileName: String get() = primaryFile?.rename ?: primaryFile?.fileName ?: name

    /** 中文用途说明：按 name 匹配常见组件，无匹配返回原英文 description */
    val chineseHint: String get() = RuntimeChineseHints.lookup(name) ?: description

    /** 可溯源官网（规则函数，自动覆盖新增条目，无需维护映射表） */
    val sourceInfo: RuntimeSourceInfo get() = RuntimeSource.lookup(name, provider)

    /**
     * 「自动生效」：清单里只有 set_windows / override_dll 这类动作，没有文件要下载。
     * 这类条目原来既打「必需」又写「无需下载」，用户读起来是自相矛盾。
     */
    val isAutoApplied: Boolean
        get() = primaryFile == null && steps.isNotEmpty() &&
            steps.all { it.action.startsWith("set_") || it.action == "override_dll" }

    /** 总包组件：无自身文件，由 dependencies 子组件拼装（如 DirectMusic/DirectShow 全家桶） */
    val isBundle: Boolean get() = primaryFile == null && steps.isEmpty() && dependencies.isNotEmpty()
}

/** 安装方式子标签（双语）：字体包 / 安装包 / DLL 复制包 / 系统环境 */
@Composable
fun runtimeInstallTag(c: RuntimeComponent): String {
    val actions = c.steps.map { it.action }
    return when {
        actions.contains("install_fonts") || actions.contains("register_font") ||
            actions.contains("replace_font") -> appString(R.string.runtime_tag_fonts)
        // 标签要能塞进半屏卡片的窄列：原来写「安装包（解压拷贝）」，
        // 在 130dp 宽的推荐位里被折成「解压 / 拷贝」两行，还把右侧大小挤掉。
        // 解压拷贝是安装方式，属于详情页信息，标签只留「安装包」。
        actions.contains("install_exe") || actions.contains("install_msi") -> appString(R.string.runtime_tag_installer)
        actions.contains("archive_extract") || actions.contains("copy_dll") ||
            actions.contains("copy_file") -> appString(R.string.runtime_tag_dll_copy)
        actions.contains("set_windows") || actions.contains("set_register_key") -> appString(R.string.runtime_tag_system_env)
        else -> ""
    }
}

/** 无下载文件时的原因说明（双语） */
@Composable
fun runtimeNoDownloadReason(c: RuntimeComponent): String = when {
    c.isBundle -> appString(R.string.runtime_reason_bundle, c.dependencies.size)
    c.status == "pending-manual" -> appString(R.string.runtime_reason_pending_manual)
    c.status == "needs-upstream" -> appString(R.string.runtime_reason_needs_upstream)
    c.primaryFile == null && c.steps.isEmpty() -> appString(R.string.runtime_reason_no_steps)
    c.primaryFile == null && c.steps.all { it.action.startsWith("set_") || it.action == "override_dll" } ->
        appString(R.string.runtime_reason_auto_applied)
    c.primaryFile == null -> appString(R.string.runtime_reason_official_installer)
    else -> ""
}

/** 单个安装步骤 */
data class RuntimeStep(
    val action: String,
    val fileName: String,
    val url: String,
    val arguments: String,
    val checksum: String,
    val size: Long,
    val rename: String,
    val dll: String,
    val forArch: String
)

/** 可下载文件（从步骤中提取） */
data class RuntimeFile(
    val fileName: String,
    val url: String,
    val size: Long,
    val checksum: String,
    val rename: String
)

/** 运行库来源信息（官网溯源）。
 *  只描述「这个组件是谁做的」——组件官方作者或项目官网，
 *  不写搬运/整合仓库的名字：The412Banner 这类只是打了包，不是作者。 */
data class RuntimeSourceInfo(
    val name: String,          // 官方作者/项目名（如 "Microsoft .NET"），仅用于无障碍描述
    val url: String            // 官网/项目地址，卡片右上角 ⤴ 跳这里
)

/** 运行库溯源规则：按组件名/提供方归类到可核实官网。
 *  纯规则函数，新增组件自动命中，无需维护映射表。
 *  下载文件本体走 winlator-contents 这份社区清单，但那只是搬运渠道，
 *  不是作者——卡片上只出现组件官方作者，⤴ 跳到对应的上游页。 */
object RuntimeSource {
    fun lookup(name: String, provider: String): RuntimeSourceInfo {
        val n = name.lowercase()
        val upstream = "上游清单" to "https://github.com/The412Banner/winlator-contents"
        return when {
            // .NET 全家（官方下载中心）
            n.contains("dotnet") -> RuntimeSourceInfo("Microsoft .NET", "https://dotnet.microsoft.com/download")
            // 微软系统组件（D3D/DirectX 运行库/媒体组件）
            n.contains("d3dcompiler") || n.contains("d3dx") || n.contains("d3d") ||
                n.contains("directplay") || n.contains("directmusic") || n.contains("directshow") ||
                n.contains("directsound") || n.contains("dsound") || n.contains("dmusic") ||
                n.contains("amstream") || n.contains("art2k") || n.contains("devenum") ||
                n.contains("avifil32") || n.contains("msvcp") || n.contains("msxml") ||
                n.contains("mfc") || n.contains("mdac") || n.contains("xact") ||
                n.contains("xinput") || n.contains("xaudio") || n.contains("x3daudio") ||
                n.contains("xapofx") || n.contains("dmband") || n.contains("dmcompos") ||
                n.contains("dmime") || n.contains("dmloader") || n.contains("dmscript") ||
                n.contains("dmstyle") || n.contains("dmsynth") || n.contains("dsdmo") ||
                n.contains("mediafoundation") || n.contains("wmdecoder") || n.contains("wmv") ||
                n.contains("wmadmod") || n.contains("wmasf") || n.contains("qasf") ||
                n.contains("webview2") -> RuntimeSourceInfo("Microsoft", "https://www.microsoft.com/download")
            // Vulkan 运行时
            n.contains("vulkanrt") || n.contains("vulkan") && provider.lowercase().contains("lunar") ->
                RuntimeSourceInfo("LunarG", "https://vulkan.lunarg.com")
            // CnCNet 社区补丁（cnc-ddraw）
            n.contains("cnc-ddraw") || n.contains("ddraw") -> RuntimeSourceInfo("CnCNet", "https://cncnet.org")
            // 编解码包
            n.contains("k-lite") || n.contains("codec") -> RuntimeSourceInfo("Codec Guide", "https://codecguide.com")
            // XLive（Games for Windows Live 兼容层）
            n.contains("xlive") || n.contains("xliveless") -> RuntimeSourceInfo("XLiveless/GFWL", "https://github.com/thirteenAG/Ultimate-ASI-Loader")
            // Adobe 字体库
            n.contains("atmlib") || n.contains("atm") -> RuntimeSourceInfo("Adobe", "https://www.adobe.com")
            // 中文字体（社区收集）
            n.contains("cjk") || n.contains("font") || n.contains("sourcehan") ->
                RuntimeSourceInfo("思源黑体", "https://github.com/adobe-fonts/source-han-sans")
            // PhysX 物理引擎
            n.contains("physx") -> RuntimeSourceInfo("NVIDIA", "https://www.nvidia.com/download")
            // 默认兜底：社区清单转载的二进制，没有可考的官方发布页
            else -> RuntimeSourceInfo(upstream.first, upstream.second)
        }
    }
}

/** 运行库分类。
 *
 *  [titleRes] 给界面显示，跟着语言走；
 *  [dirName] 是磁盘目录名，固定写死中文——以前把显示名直接当目录用，
 *  用户切到英文后，已下载的文件在「Runtime/VC++ runtime」下再也找不到。
 */
enum class RuntimeCategory(
    @param:StringRes val titleRes: Int,
    val dirName: String,
    val order: Int
) {
    VC_RUNTIME(R.string.runtime_cat_vc, "VC++ 运行库", 0),
    DOTNET(R.string.runtime_cat_dotnet, ".NET / Mono", 1),
    CODEC(R.string.runtime_cat_codec, "解码器 / 媒体", 2),
    GAME_DEPS(R.string.runtime_cat_game, "游戏依赖", 3),
    FONTS(R.string.runtime_cat_fonts, "字体 / CJK", 4),
    SYSTEM(R.string.runtime_cat_system, "系统组件", 5),
    OTHER(R.string.runtime_cat_other, "其他", 6);

    companion object {
        fun fromName(name: String, description: String): RuntimeCategory {
            val n = name.lowercase()
            val d = description.lowercase()
            return when {
                n.contains("vcredist") || n.contains("vcrun") || d.contains("visual c++") -> VC_RUNTIME
                n.contains("dotnet") || d.contains(".net framework") || d.contains(".net core") ||
                    n.contains("mono") || n.contains("gecko") -> DOTNET
                n.contains("lavfilter") || n.contains("k-lite") || n.contains("klite") ||
                    n.contains("codec") || n.contains("mediafoundation") || n.contains("wmdecoder") ||
                    d.contains("decoder") || d.contains("codec pack") -> CODEC
                n.contains("xna") || n.contains("physx") || n.contains("xlive") || n.contains("xinput") ||
                    n.contains("xaudio") || n.contains("d3dx") || n.contains("d3dcompiler") ||
                    n.contains("vulkanrt") || n.contains("webview2") || n.contains("air") ||
                    n.contains("xact") || n.contains("x3daudio") || n.contains("xapofx") -> GAME_DEPS
                n.contains("font") || n.contains("cjk") || n.contains("sourcehan") -> FONTS
                n.contains("mdac") || n.contains("mfc") || n.contains("msxml") || n.contains("atmlib") ||
                    n.contains("art2k") || n.contains("cnc-ddraw") || n.contains("ddraw") -> SYSTEM
                else -> OTHER
            }
        }
    }
}

/** 解析 winlator-contents components.json */
object RuntimeLibraryParser {
    fun parse(json: String): List<RuntimeComponent> {
        val root = JSONObject(json)
        val arr = root.optJSONArray("components") ?: return emptyList()
        val result = mutableListOf<RuntimeComponent>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val name = obj.optString("name").trim()
            if (name.isBlank()) continue
            val description = obj.optString("description")
            val provider = obj.optString("provider")
            val status = obj.optString("status", "ready")
            val deps = parseStringList(obj.optJSONArray("dependencies"))
            val steps = parseSteps(obj.optJSONArray("steps"))
            val primaryFile = steps.firstOrNull { it.url.isNotBlank() }?.let {
                RuntimeFile(
                    fileName = it.fileName,
                    url = it.url,
                    size = it.size,
                    checksum = it.checksum,
                    rename = it.rename
                )
            }
            result += RuntimeComponent(
                name = name,
                description = description,
                provider = provider,
                category = RuntimeCategory.fromName(name, description),
                status = status,
                dependencies = deps,
                steps = steps,
                primaryFile = primaryFile
            )
        }
        return result
    }

    private fun parseSteps(arr: JSONArray?): List<RuntimeStep> {
        if (arr == null) return emptyList()
        val result = mutableListOf<RuntimeStep>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            // url/校验和/大小可能放在 environment 子对象里（如 .NET 官方直链），优先读顶层、回退读 environment
            val env = obj.optJSONObject("environment")
            val url = obj.optString("url").ifBlank { env?.optString("url").orEmpty() }
            val fileName = obj.optString("file_name").ifBlank { env?.optString("file_name").orEmpty() }
            val arguments = obj.optString("arguments").ifBlank { env?.optString("arguments").orEmpty() }
            val checksum = obj.optString("file_checksum").ifBlank { env?.optString("file_checksum").orEmpty() }
            val size = obj.optString("file_size").toLongOrNull()
                ?: env?.optString("file_size")?.toLongOrNull() ?: 0L
            result += RuntimeStep(
                action = obj.optString("action"),
                fileName = fileName,
                url = url,
                arguments = arguments,
                checksum = checksum,
                size = size,
                rename = obj.optString("rename"),
                dll = obj.optString("dll"),
                forArch = obj.optString("for")
            )
        }
        return result
    }

    private fun parseStringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val result = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            arr.optString(i).takeIf { it.isNotBlank() }?.let(result::add)
        }
        return result
    }
}

/**
 * 运行库中文用途说明映射。
 * 按组件 name（小写、去标点）匹配，覆盖 winlator-contents 常见 120 个组件。
 * 无匹配时返回 null，UI 层回退到原英文 description。
 */
/**
 * 运行库中文用途说明映射。
 * 按组件 name（小写、去标点）匹配，覆盖 winlator-contents 全部 123 个组件。
 * 无匹配时返回 null，UI 层回退到原英文 description。
 */
object RuntimeChineseHints {
    private val hints = mapOf(
        "aairruntime" to "Adobe AIR 运行库，AIR 桌面应用必需",
        "air" to "Adobe AIR 运行库，AIR 应用必需",
        "allfonts" to "全部常用字体包",
        "allruntimes" to "全部运行库合集",
        "amstream" to "ActiveMovie 流媒体组件，老媒体程序需要",
        "art2k7min" to "Access 2007 运行库精简版",
        "art2kmin" to "Access 2002 运行库精简版",
        "atmlib" to "atmLib 库",
        "cjkfonts" to "CJK 思源黑体，解决中文/日文/韩文乱码问题，强烈推荐安装",
        "cnc-ddraw" to "cnc-ddraw DirectDraw 修复层，老 2D 游戏（红警/帝国时代）花屏修复",
        "d3dcompiler" to "D3DCompiler 着色器编译器",
        "d3dx11" to "DirectX 11 扩展库（d3dx11_xx.dll）",
        "d3dx9" to "DirectX 9 扩展库（d3dx9_xx.dll），大量老游戏必需",
        "d3dx943" to "DirectX 9.0c 2010 完整版，含所有 d3dx9/xaudio/xinput DLL",
        "ddrawcompat" to "DDrawCompat DirectDraw 兼容层，老游戏修复",
        "devenum" to "设备枚举组件，媒体播放程序需要",
        "dirac" to "Dirac 音频解码器",
        "directmusic" to "DirectMusic 音频合成组件，老游戏背景音乐需要",
        "directplay" to "DirectPlay 网络对战组件，老游戏联机需要",
        "directshow" to "DirectShow 媒体框架，视频播放必需",
        "directx" to "DirectX 最终用户运行库（2010 完整版）",
        "directx9" to "DirectX 9.0c 运行库",
        "dmband" to "DirectMusic 乐队合成器",
        "dmcompos" to "DirectMusic 合成器",
        "dmime" to "DirectMusic 交互引擎",
        "dmloader" to "DirectMusic 加载器",
        "dmscript" to "DirectMusic 脚本",
        "dmstyle" to "DirectMusic 风格",
        "dmsynth" to "DirectMusic 合成器",
        "dmusic" to "DirectMusic 总包，游戏音乐支持",
        "dmusic32" to "DirectMusic 32 位兼容",
        "dotnet11" to ".NET Framework 1.1，极老程序",
        "dotnet20" to ".NET Framework 2.0",
        "dotnet30" to ".NET Framework 3.0",
        "dotnet35" to ".NET Framework 3.5（含 2.0/3.0），很多老软件需要",
        "dotnet40" to ".NET Framework 4.0，老 .NET 程序必需",
        "dotnet45" to ".NET Framework 4.5",
        "dotnet451" to ".NET Framework 4.5.1",
        "dotnet452" to ".NET Framework 4.5.2",
        "dotnet46" to ".NET Framework 4.6（微软官方直链）",
        "dotnet461" to ".NET Framework 4.6.1",
        "dotnet462" to ".NET Framework 4.6.2",
        "dotnet471" to ".NET Framework 4.7.1",
        "dotnet472" to ".NET Framework 4.7.2",
        "dotnet48" to ".NET Framework 4.8，最新完整版，兼容 4.0~4.8 所有程序",
        "dotnet50" to ".NET 5.0 桌面运行库",
        "dotnetcore3" to ".NET Core 3.1 运行库",
        "dotnetcore31" to ".NET Core 3.1 运行库",
        "dotnetcoredesktop3" to ".NET Core 3.1 桌面运行库",
        "dotnetcoredesktop6" to ".NET 6.0 桌面运行库",
        "dotnetcoredesktop7" to ".NET 7.0 桌面运行库",
        "dotnetcoredesktop8" to ".NET 8.0 桌面运行库",
        "dsdmo" to "DirectSound 内存对象",
        "dsound" to "DirectSound 音频库，游戏音效必需",
        "dswave" to "DirectSound 波形合成器",
        "dx8vb" to "DirectX 8 Visual Basic 扩展，VB 老程序需要",
        "dxvk" to "DXVK：DirectX 9/10/11 转 Vulkan，提升游戏性能和兼容性",
        "ffdshow" to "ffdshow 解码器，老视频格式支持",
        "flash" to "Adobe Flash Player，老网页游戏/动画需要",
        "fontfix" to "字体修复包",
        "gdiplus" to "GDI+ 图形库，老程序界面渲染需要",
        "gecko" to "Gecko 渲染引擎，老程序内嵌浏览器需要",
        "gfw" to "Games for Windows Live，部分老游戏（GTA4、生化危机5）需要",
        "gfwl" to "Games for Windows Live 市场",
        "gmdls" to "GM 音色库（MIDI 合成）",
        "ie8_kb2936068" to "IE8 补丁包（KB2936068）",
        "iertutil" to "IE 运行时工具库",
        "jet40" to "Jet 4.0 数据库引擎，老 Access 数据库程序需要",
        "k-lite" to "K-Lite Codec Pack 编解码包",
        "klite" to "K-Lite Codec Pack 编解码包，几乎支持所有视频格式",
        "klite196" to "K-Lite Codec Pack 19.6 标准版",
        "klitemega" to "K-Lite Mega Codec Pack 完整版，含全部编解码器",
        "l3codecx" to "MP3 编解码器（Fraunhofer L3）",
        "lavfilters" to "LAV Filters 解码器套装，解决视频/音频无法播放问题",
        "lavfilters0702" to "LAV Filters 0.70.2 解码器套装",
        "lavfilters0741" to "LAV Filters 0.74.1 解码器套装",
        "mdac" to "MDAC 数据库访问组件",
        "mediafoundation" to "Media Foundation 媒体框架组件",
        "mfc" to "MFC 库，老 MFC 程序需要",
        "mono" to "Mono 跨平台 .NET 运行时，替代 .NET Framework",
        "mono-10.1.0" to "Mono 10.1.0 跨平台 .NET 运行时",
        "mono-10.3.0" to "Mono 10.3.0 跨平台 .NET 运行时",
        "mono-10.4.1" to "Mono 10.4.1 跨平台 .NET 运行时",
        "msasn1" to "Microsoft ASN.1 库",
        "msftedit" to "Microsoft 富文本编辑控件，新版记事本需要",
        "msls31" to "Microsoft Line Services 文本排版库",
        "mspatcha" to "Microsoft 补丁引擎",
        "msxml" to "MSXML XML 解析器",
        "notocjk" to "Noto CJK 字体",
        "oalinst" to "OpenAL 安装版，3D 音效游戏需要",
        "oalinst_dll" to "OpenAL 纯 DLL 包",
        "ogg" to "Ogg Vorbis 音频解码器",
        "openal" to "OpenAL 音频库，部分游戏 3D 音效需要",
        "physx" to "NVIDIA PhysX 物理引擎，支持 PhysX 的游戏需要",
        "powershell" to "PowerShell 运行环境",
        "powershell_core" to "PowerShell Core 跨平台版本",
        "qasf" to "ASF 媒体格式过滤器",
        "qcap" to "视频捕获过滤器",
        "qdvd" to "DVD 播放过滤器",
        "qedit" to "DirectShow 编辑组件",
        "quartz" to "DirectShow 核心组件（quartz.dll），视频播放必需",
        "quicktime72" to "QuickTime 7.2，老 QuickTime 媒体需要",
        "riched20" to "RichEdit 富文本控件 2.0，老编辑器需要",
        "silverlight" to "Silverlight 插件",
        "sourcehan" to "思源黑体 CJK 字体",
        "sqlite3" to "SQLite 3 数据库，部分程序内嵌使用",
        "ue4" to "Unreal Engine 4 先决条件",
        "ue5" to "Unreal Engine 5 先决条件",
        "unity" to "Unity 播放器先决条件",
        "urlmon" to "URL Moniker 下载库，老程序网络功能需要",
        "vbrun6" to "Visual Basic 6 运行库",
        "vc2005" to "VC++ 2005 纯 DLL 包",
        "vc2008" to "VC++ 2008 纯 DLL 包",
        "vc2010" to "VC++ 2010 纯 DLL 包",
        "vc2013" to "VC++ 2013 纯 DLL 包",
        "vc2015" to "VC++ 2015 纯 DLL 包",
        "vc2017" to "VC++ 2017 纯 DLL 包",
        "vc2019" to "VC++ 2019 纯 DLL 包",
        "vc2022" to "VC++ 2022 纯 DLL 包（Proton 11 arm64ec 适配），无需安装直接复制",
        "vcredist2005" to "VC++ 2005 运行库，老游戏必需",
        "vcredist2008" to "VC++ 2008 运行库，老游戏/老软件必需",
        "vcredist2010" to "VC++ 2010 运行库，很多 2010 年代游戏需要",
        "vcredist2012" to "VC++ 2012 运行库",
        "vcredist2013" to "VC++ 2013 运行库，部分老游戏需要",
        "vcredist2015" to "VC++ 2015 运行库",
        "vcredist2017" to "VC++ 2017 运行库",
        "vcredist2019" to "VC++ 2015-2019 运行库，兼容 2015/2017/2019 编译的程序",
        "vcredist2022" to "VC++ 2015-2022 运行库，绝大多数新游戏和软件必需",
        "vcredist6" to "VC++ 6.0 运行库",
        "vcredist6sp6" to "VC++ 6.0 SP6 运行库",
        "vkd3d" to "VKD3D-Proton：DirectX 12 转 Vulkan",
        "vulkanrt" to "Vulkan Runtime 运行时，Vulkan 游戏/应用必需",
        "webview2" to "WebView2 运行库，基于 Edge 的嵌入式网页组件",
        "win7" to "Windows 7 环境模拟包（系统组件）",
        "winXP" to "Windows XP 环境模拟包（系统组件）",
        "winhttp" to "WinHTTP 网络库，HTTP 请求程序需要",
        "wininet" to "WinINet 网络库，IE 内核程序需要",
        "wmdecoder" to "Windows Media 解码器",
        "wsh57" to "Windows Script Host 5.7，脚本程序需要",
        "x3daudio" to "X3DAudio 3D 音频库",
        "xact" to "XACT 音频引擎，老游戏音频支持",
        "xapofx" to "XAPOFX 音频效果库",
        "xaudio" to "XAudio2 音频库，部分游戏音频需要",
        "xinput" to "XInput 手柄支持库，Xbox 手柄兼容",
        "xlive" to "Games for Windows Live，部分老游戏（如 GTA4、生化危机5）需要",
        "xna31" to "XNA Framework 3.1，老 XNA 游戏必需",
        "xna40" to "XNA Framework 4.0，XNA 游戏（如 Stardew Valley）必需",
        "dotnet9" to ".NET 9.0 桌面运行库（LTS），微软官方直链",
        "vcredist2026" to "VC++ 2026 运行库 x64，微软官方直链（兼容 2015~2026 编译程序）",
        "vcredist2026_x86" to "VC++ 2026 运行库 x86，微软官方直链（32 位程序必需）",
        "dotnet481" to ".NET Framework 4.8.1，微软官方直链（最新版，兼容 4.0~4.8）",
        "wmv9vcm" to "WMV9 解码器，解决游戏过场动画/媒体 WMV 无法播放问题，微软官方直链",
        "zink" to "Zink：OpenGL 转 Vulkan",
    )

    /** 归一化键索引：mono-10.1.0 → mono1010，与 lookup 归一化输入一致 */
    private val normalizedHints: Map<String, String> = hints.entries.associate { (k, v) ->
        k.lowercase().replace(Regex("[^a-z0-9]"), "") to v
    }

    fun lookup(name: String): String? {
        val key = name.lowercase().replace(Regex("[^a-z0-9]"), "")
        normalizedHints[key]?.let { return it }
        for ((k, v) in normalizedHints) {
            if (key.startsWith(k) && key.length > k.length && k.length >= 4) return v
        }
        for ((k, v) in normalizedHints) {
            if (key.contains(k) && k.length >= 4) return v
        }
        return null
    }
}
