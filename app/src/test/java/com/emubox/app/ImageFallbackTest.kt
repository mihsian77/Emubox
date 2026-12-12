package com.emubox.app

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.emubox.app.ui.theme.EmuBoxTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 图片兜底的守门用例：地址必然连不上时，头像链路必须画出首字母。
 *
 * 用 127.0.0.1:1 而不是外网域名，是为了不让 CI 依赖网络——
 * 连不上才正好是这里要测的失败路径。
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h905dp-560dpi")
class ImageFallbackTest {

    @get:Rule
    val compose = createComposeRule()

    private val dead = "https://127.0.0.1:1/nope.png"

    @Test
    fun repoAvatarFallsBackToInitial() {
        compose.setContent {
            EmuBoxTheme {
                ProvideAppLanguage(AppLanguage.SYSTEM) {
                    Surface { RepoAvatar(avatarUrl = dead, fallbackName = "REF4IK", size = 34.dp) }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("R").assertExists()
    }

    @Test
    fun repoAvatarWithoutUrlStillDrawsInitial() {
        compose.setContent {
            EmuBoxTheme {
                ProvideAppLanguage(AppLanguage.SYSTEM) {
                    Surface { RepoAvatar(avatarUrl = null, fallbackName = "winlator", size = 34.dp) }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("W").assertExists()
    }

    @Test
    fun projectAvatarFallsBackThroughOwnerToInitial() {
        // owner 也取不到头像时，必须落到首字母，而不是留一格空白
        compose.setContent {
            EmuBoxTheme {
                ProvideAppLanguage(AppLanguage.SYSTEM) {
                    Surface {
                        ProjectAvatar(
                            logoUrl = dead,
                            owner = "",
                            fallbackName = "Cemu",
                            size = 34.dp,
                            shape = RoundedCornerShape(9.dp),
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("C").assertExists()
    }
}
