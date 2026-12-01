package com.emubox.app

import android.content.Context
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.emubox.app.ui.theme.EmuBoxTheme
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 下载页运行时实证（D-10 复合键的渲染层证据）：
 * 造两个同名不同目录的真实下载任务，看界面到底显示几个、完成其一另一张是否还在。
 *
 * 管理器层断言在 [DownloadsActiveKeyTest]；这里补的是「界面真的各占一个卡」——
 * 此前 bug 的观感就是同名卡互相顶掉、进度来回跳。
 * 截图开关同其它渲染测试：-Pemubox.screenshots=true 才真截图，CI 只验证组合不崩 + 断言。
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h2400dp-xxhdpi", shadows = [ShadowNativeVulkanBridge::class])
class DownloadsUiProbeTest {

    private val screenshots = System.getProperty("emubox.screenshots") == "true"

    @get:Rule
    val compose = createComposeRule()

    private lateinit var ctx: Context

    @Before
    fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        ctx.getSharedPreferences("emu_hub_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        DownloadsManager.init(ctx)
        SettingsManager.init(ctx)
    }

    private fun texts(): List<String> = runCatching {
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text))
            .fetchSemanticsNodes()
            .flatMap { n -> (n.config.getOrNull(SemanticsProperties.Text) ?: emptyList()).map { it.text } }
    }.getOrDefault(emptyList())

    private fun shot(name: String) {
        if (!screenshots) return
        val dir = File("build/screenshots/dlui"); dir.mkdirs()
        val out = File(dir, "$name.png")
        compose.onRoot().captureRoboImage(filePath = out.absolutePath)
        println("DL_UI shot=${out.absolutePath}")
    }

    private fun render() {
        compose.setContent {
            ProvideAppLanguage(AppLanguage.CHINESE) {
                EmuBoxTheme(themeMode = ThemeMode.LIGHT, colorTheme = ColorTheme.EMUHUB) {
                    Surface(Modifier.fillMaxSize()) { DownloadsScreen(onBack = {}) }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun dl01_twoSameNameActiveDownloads() {
        DownloadsManager.startDownload(
            fileName = "mesa.zip", url = "https://example.com/a/mesa.zip",
            outputUri = "content://media/a", usesMediaStore = true, subPath = "Drivers/Turnip",
        )
        DownloadsManager.startDownload(
            fileName = "mesa.zip", url = "https://example.com/b/mesa.zip",
            outputUri = "content://media/b", usesMediaStore = true, subPath = "Components/Bundle-X",
        )
        assertEquals("两个同名跨目录下载应各占一个槽位", 2, DownloadsManager.activeDownloads.size)
        render()
        val t = texts()
        val nameHits = t.count { it.contains("mesa.zip") }
        assertEquals("界面应出现两张同名卡", 2, nameHits)
        shot("dl01-two-same-name")
    }

    @Test
    fun dl02_completeOneThenRender() {
        DownloadsManager.startDownload(
            fileName = "pkg.zip", url = "https://example.com/a/pkg.zip",
            outputUri = "content://media/a", usesMediaStore = true, subPath = "Drivers/A",
        )
        DownloadsManager.startDownload(
            fileName = "pkg.zip", url = "https://example.com/b/pkg.zip",
            outputUri = "content://media/b", usesMediaStore = true, subPath = "Components/B",
        )
        DownloadsManager.completeDownload(
            key = activeDownloadKey("pkg.zip", "Drivers/A"),
            filePath = "content://media/a", sizeBytes = 1024, subPath = "Drivers/A",
        )
        assertEquals("完成 A 后 B 仍应在进行中", 1, DownloadsManager.activeDownloads.size)
        assertEquals(
            "B 仍在下载", "Components/B",
            DownloadsManager.activeDownloads.values.first().subPath
        )
        val done = DownloadsManager.completedDownloads.first()
        assertEquals("完成记录归属应是 A 自己的直链", "https://example.com/a/pkg.zip", done.sourceUrl)
        render()
        shot("dl02-one-completed")
    }

    @Test
    fun dl03_emptyState() {
        render()
        shot("dl03-empty")
    }
}
