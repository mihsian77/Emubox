package com.emubox.app

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.emubox.app.ui.theme.EmuBoxTheme
import com.github.takahirom.roborazzi.captureRoboImage
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 发布前终审补缺渲染（D-80 终审批）：
 * 既有 4 个渲染文件全走 CHINESE，英文模式在 JVM 渲染层零覆盖——
 * 冒烟第 15 条「切英文后浏览首页/驱动/下载无中文泄漏」无图可验。
 * 另补空版本区三分支（8fde01b 修的假文案，必须有图证明三种情形都对）
 * 与空下载库边界态。
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi", shadows = [ShadowNativeVulkanBridge::class])
class FinalAuditRenderTest {
    private val screenshots = System.getProperty("emubox.screenshots") == "true"

    @get:Rule
    val compose = createComposeRule()

    @Before
    fun setUp() {
        SettingsManager.init(ApplicationProvider.getApplicationContext())
        runCatching { NewsRepository.loadFromAssets(ApplicationProvider.getApplicationContext()) }
        DownloadsManager.replaceCompletedForTest(emptyList())
    }

    private fun save(name: String) {
        if (!screenshots) return
        runCatching {
            compose.waitForIdle()
            Thread.sleep(1500)
            compose.waitForIdle()
        }
        val dir = File(System.getProperty("screenshot.dir") ?: "build/screenshots")
        dir.mkdirs()
        val out = File(dir, File(name).name)
        compose.onRoot().captureRoboImage(filePath = out.absolutePath)
        println("已保存 ${out.absolutePath}")
    }

    private fun repoFile(name: String): File {
        var d: File? = File(System.getProperty("user.dir"))
        while (d != null && !File(d, name).exists()) d = d.parentFile
        return File(d ?: File("."), name)
    }

    private fun onePlus13() = DeviceInfo(
        androidVersion = "15 (SDK 35)",
        ram = "16 GB",
        gpuRenderer = "Adreno (TM) 830",
        adrenoSeries = "8xx",
        gpuModel = "830",
        gpuVendor = GpuVendor.ADRENO,
        deviceBrand = "OnePlus",
        deviceModel = "PJZ110",
        socName = "Qualcomm Snapdragon 8 Elite"
    )

    /** 从真实注册表取一条卡片字段齐全的条目 */
    private fun sampleEntry(): EmulatorEntry {
        val text = repoFile("data/emulator-registry.json").readText().trimStart()
        val arr = if (text.startsWith("[")) JSONArray(text)
        else JSONObject(text).let { r -> r.getJSONArray(r.keys().asSequence().first { r.get(it) is JSONArray }) }
        // 取靠前且带安卓包的条目，保证详情页有「手机可直接安装」块
        for (i in 0 until minOf(200, arr.length())) {
            val o = arr.getJSONObject(i)
            if (o.optString("latest_apk_url").isNotBlank()) {
                return EmulatorEntry(
                    id = o.optString("id"),
                    name = o.optString("name"),
                    category = o.optString("category"),
                    description = o.optString("description"),
                    owner = o.optString("owner"),
                    repo = o.optString("repo"),
                    homepage = o.optString("homepage"),
                    repoUrl = o.optString("repo_url"),
                    official = o.optBoolean("official"),
                    channel = o.optString("channel", "stable"),
                    latestTag = o.optString("latest_tag"),
                    latestApkUrl = o.optString("latest_apk_url"),
                    latestApkName = o.optString("latest_apk_name"),
                    latestApkSize = o.optLong("latest_apk_size"),
                    latestApkTag = o.optString("latest_apk_tag"),
                    pushedAt = o.optString("pushed_at"),
                    stars = o.optLong("stars"),
                    forks = o.optLong("forks"),
                    watchers = o.optLong("watchers"),
                    downloads = o.optLong("downloads"),
                    latestDate = o.optString("latest_date"),
                    latestBody = o.optString("latest_body"),
                    logoUrl = o.optString("logo_url"),
                    nameZh = o.optString("name_zh"),
                    summary = o.optString("summary"),
                    status = o.optString("status", ""),
                    kind = o.optString("kind", ""),
                    runtime = o.optString("runtime", ""),
                    platforms = o.optJSONArray("platforms")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList(),
                    hosts = o.optJSONArray("hosts")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList(),
                    artifacts = o.optJSONObject("artifacts")?.let { a ->
                        EmulatorArtifacts(
                            apk = a.optInt("apk"), androidZip = a.optInt("android_zip"),
                            ipa = a.optInt("ipa"), libretroCore = a.optInt("libretro_core"),
                            desktop = a.optInt("desktop"), console = a.optInt("console"),
                            source = a.optInt("source"), total = a.optInt("total")
                        )
                    } ?: EmulatorArtifacts(),
                    androidReady = o.optBoolean("android_ready", false)
                )
            }
        }
        error("registry 前 200 条没有带安卓包的条目，夹具失效")
    }

    // ── 英文模式（冒烟第 15 条的图证）────────────────────────────

    @Test
    fun enDevice() {
        compose.setContent {
            ProvideAppLanguage(AppLanguage.ENGLISH) {
                EmuBoxTheme(themeMode = ThemeMode.LIGHT, colorTheme = ColorTheme.EMUHUB) {
                    Surface(Modifier.fillMaxSize()) {
                        DeviceScreen(deviceInfo = onePlus13(), isLoading = false)
                    }
                }
            }
        }
        save("en-1-device.png")
    }

    @Test
    fun enEmulators() {
        val entry = sampleEntry()
        val entries = listOf(entry, entry.copy(id = "x2", name = "Winlator", nameZh = "温拉特容器"), entry.copy(id = "x3", name = "Long Family Name Emulator With Suffix（ADEMOLA200）"))
        compose.setContent {
            ProvideAppLanguage(AppLanguage.ENGLISH) {
                EmuBoxTheme(themeMode = ThemeMode.LIGHT, colorTheme = ColorTheme.EMUHUB) {
                    Surface(Modifier.fillMaxSize()) {
                        EmulatorScreen(entries = entries, onDownload = {})
                    }
                }
            }
        }
        save("en-2-emulators.png")
    }

    @Test
    fun enDownloads() {
        compose.setContent {
            ProvideAppLanguage(AppLanguage.ENGLISH) {
                EmuBoxTheme(themeMode = ThemeMode.LIGHT, colorTheme = ColorTheme.EMUHUB) {
                    Surface(Modifier.fillMaxSize()) {
                        DownloadsScreen(onBack = {}, showBack = false)
                    }
                }
            }
        }
        save("en-3-downloads.png")
    }

    @Test
    fun enSettings() {
        compose.setContent {
            ProvideAppLanguage(AppLanguage.ENGLISH) {
                EmuBoxTheme(themeMode = ThemeMode.LIGHT, colorTheme = ColorTheme.EMUHUB) {
                    Surface(Modifier.fillMaxSize()) {
                        SettingsScreen(
                            onBack = {},
                            themeMode = ThemeMode.SYSTEM,
                            colorTheme = ColorTheme.EMUHUB,
                            onThemeModeChange = {},
                            onColorThemeChange = {},
                            appLanguage = AppLanguage.ENGLISH,
                            onAppLanguageChange = {},
                            uiScale = UiScale.STANDARD,
                            onUiScaleChange = {},
                            onSourceCatalogChanged = {}
                        )
                    }
                }
            }
        }
        save("en-4-settings.png")
    }

    @Test
    fun enDetail() {
        val entry = sampleEntry()
        compose.setContent {
            ProvideAppLanguage(AppLanguage.ENGLISH) {
                EmuBoxTheme(themeMode = ThemeMode.LIGHT, colorTheme = ColorTheme.EMUHUB) {
                    Surface(Modifier.fillMaxSize()) {
                        EmulatorDetailDialog(
                            initialEntry = entry,
                            onDismiss = {},
                            onDownloadAsset = { _, _ -> }
                        )
                    }
                }
            }
        }
        save("en-5-detail.png")
    }

    // ── 空版本区三分支（8fde01b 修复的图证）──────────────────────

    /**
     * 分支 A：artifacts.total > 0 但分片没拉到 →「版本明细需联网加载」。
     * 这是修假文案的主场景：上面说共 N 个文件、下面绝不能再说「暂无发布版本」。
     */
    @Test
    fun emptyReleasesBranchOnlineLoad() {
        val entry = sampleEntry().copy(
            releases = emptyList(),
            artifacts = EmulatorArtifacts(apk = 1, androidZip = 0, total = 3)
        )
        compose.setContent {
            ProvideAppLanguage(AppLanguage.CHINESE) {
                EmuBoxTheme(themeMode = ThemeMode.LIGHT, colorTheme = ColorTheme.EMUHUB) {
                    Surface(Modifier.fillMaxSize()) {
                        EmulatorDetailDialog(initialEntry = entry, onDismiss = {}, onDownloadAsset = { _, _ -> })
                    }
                }
            }
        }
        save("empty-a-online-load.png")
    }

    /** 分支 B：有直链包但版本列表未收录（gitea/官网直链）→「安装包可直接下载」 */
    @Test
    fun emptyReleasesBranchDirect() {
        val entry = sampleEntry().copy(
            releases = emptyList(),
            artifacts = EmulatorArtifacts(),
            latestApkUrl = "https://example.com/direct.apk",
            dead = false
        )
        compose.setContent {
            ProvideAppLanguage(AppLanguage.CHINESE) {
                EmuBoxTheme(themeMode = ThemeMode.LIGHT, colorTheme = ColorTheme.EMUHUB) {
                    Surface(Modifier.fillMaxSize()) {
                        EmulatorDetailDialog(initialEntry = entry, onDismiss = {}, onDownloadAsset = { _, _ -> })
                    }
                }
            }
        }
        save("empty-b-direct.png")
    }

    /** 分支 C：真没有（dead 无归档）→「暂无发布版本」 */
    @Test
    fun emptyReleasesBranchNone() {
        val entry = sampleEntry().copy(
            releases = emptyList(),
            artifacts = EmulatorArtifacts(),
            latestApkUrl = "",
            dead = true,
            source = ""
        )
        compose.setContent {
            ProvideAppLanguage(AppLanguage.CHINESE) {
                EmuBoxTheme(themeMode = ThemeMode.LIGHT, colorTheme = ColorTheme.EMUHUB) {
                    Surface(Modifier.fillMaxSize()) {
                        EmulatorDetailDialog(initialEntry = entry, onDismiss = {}, onDownloadAsset = { _, _ -> })
                    }
                }
            }
        }
        save("empty-c-none.png")
    }

    // ── 空下载库边界态 ─────────────────────────────────────────

    @Test
    fun emptyDownloads() {
        DownloadsManager.replaceCompletedForTest(emptyList())
        compose.setContent {
            ProvideAppLanguage(AppLanguage.CHINESE) {
                EmuBoxTheme(themeMode = ThemeMode.LIGHT, colorTheme = ColorTheme.EMUHUB) {
                    Surface(Modifier.fillMaxSize()) {
                        DownloadsScreen(onBack = {}, showBack = false)
                    }
                }
            }
        }
        save("empty-downloads.png")
    }

    // ── 反馈表单：日志三小件新增「附带最近日志」开关（D-83）────────

    /**
     * 英文模式反馈表单——两个开关都在，新词条 feedback_logs_attach 不得泄漏中文。
     * 渲染内容层 FeedbackFormFields 而非整个 AlertDialog：弹窗窗口里放
     * OutlinedTextField 在 Robolectric 下无限重组（DialogBisect 二分实测），
     * 内容层在 Activity 窗口渲染正常；按钮标签一并放进画面补全词条覆盖。
     */
    @Test
    fun feedbackFormEn() {
        compose.setContent {
            ProvideAppLanguage(AppLanguage.ENGLISH) {
                EmuBoxTheme(themeMode = ThemeMode.LIGHT, colorTheme = ColorTheme.EMUHUB) {
                    Surface(Modifier.fillMaxSize()) {
                        Column {
                            FeedbackFormFields(
                                mode = FeedbackManager.Type.BUG,
                                relatedEntry = "Winlator",
                                relatedSection = "windows-compat",
                                title = "Crash on launch",
                                onTitleChange = {},
                                detail = "",
                                onDetailChange = {},
                                type = FeedbackManager.Type.BUG,
                                onTypeChange = {},
                                attachDevice = true,
                                onAttachDeviceChange = {},
                                attachLogs = true,
                                onAttachLogsChange = {}
                            )
                            Row {
                                Text(appString(R.string.feedback_submit))
                                Text(appString(R.string.feedback_copy))
                                Text(appString(R.string.close))
                            }
                        }
                    }
                }
            }
        }
        save("feedback-form-en.png")
    }
}
