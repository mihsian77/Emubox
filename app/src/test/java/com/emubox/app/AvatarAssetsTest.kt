package com.emubox.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 校验 avatar-manifest.json 和 assets/avatars/ 一一对应。
 *  这两者必须同进同出：清单里写了但文件没打进来，头像位置就是空白，
 *  比没有清单更糟（本来还能走网络）。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AvatarAssetsTest {

    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    // 注意：Robolectric 下 assets.list("子目录") 不稳定，逐个 open 才靠得住
    private fun assetExists(name: String): Boolean =
        runCatching {
            ctx.assets.open(name).use { val b = ByteArray(4); it.read(b) > 0 }
        }.getOrDefault(false)

    private fun manifest(): List<String> {
        val body = ctx.assets.open("avatar-manifest.json").bufferedReader().use { it.readText() }
        val arr = JSONArray(body)
        return (0 until arr.length()).map { arr.getString(it) }
    }

    @Test
    fun manifest_matches_asset_files() {
        val listed = manifest()
        assertTrue("头像是空包，清单没内容", listed.isNotEmpty())
        val missing = listed.filterNot { assetExists("avatars/$it.webp") }
        assertTrue("清单里有但 APK 包里没有：$missing", missing.isEmpty())
    }

    @Test
    fun local_path_only_for_packed_owner() {
        AvatarAssets.init(ctx)
        val sample = manifest().first()
        assertEquals("file:///android_asset/avatars/$sample.webp", AvatarAssets.local(sample.uppercase()))
        assertEquals(null, AvatarAssets.local("no-such-owner-xyz"))
    }
}
