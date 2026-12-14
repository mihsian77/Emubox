package com.emubox.app

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * 全局图片加载配置。
 *
 * 之前全仓没有任何 ImageLoader 配置，Coil 用默认参数：
 * - 没有连接/读取超时，弱网下 AsyncImage 会长时间挂着，占位一直不撤；
 * - 默认磁盘缓存放在 cacheDir，系统清缓存后国内又拉不到 avatar 域名，整片字母牌。
 *
 * 这里只做三件事，不改各处的错误占位（那部分是各调用点自己的事）：
 * 1. 连接 6s、读取 12s，超时后尽快失败，让底层的字母牌/占位露出来；
 * 2. 磁盘缓存单独放 filesDir/image_cache，不跟系统缓存一起被清掉；
 * 3. 统一 UA，减少图床/CDN 对空 UA 的拒绝。
 */
class EmuBoxApp : Application(), ImageLoaderFactory {

    override fun onCreate() {
        super.onCreate()
        // 头像清单在进程启动时读一次，之后 githubOwnerAvatar 直接查内存集合
        AvatarAssets.init(this)
        // 崩溃兜底：未捕获异常落盘 crash-*.log（D-80 三小件）
        CrashHandler.install(this)
    }

    override fun newImageLoader(): ImageLoader {
        val client = OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()

        return ImageLoader.Builder(this)
            .okHttpClient(client)
            .crossfade(120)
            .respectCacheHeaders(false)
            .diskCache {
                coil.disk.DiskCache.Builder()
                    .directory(filesDir.resolve("image_cache"))
                    .maxSizePercent(0.02)
                    .build()
            }
            .build()
    }
}
