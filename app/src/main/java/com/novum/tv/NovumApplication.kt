package com.novum.tv

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.bitmapFactoryMaxParallelism
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import okio.Path.Companion.toOkioPath
import com.novum.tv.data.remote.emby.EmbyClientFactory
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.remote.emby.addCleartextOriginGuard
import com.novum.tv.data.remote.emby.addEmbySessionAuthentication
import com.novum.tv.image.FastNavNetworkFetcherFactory
import kotlinx.coroutines.Dispatchers
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import okhttp3.OkHttpClient

/**
 * Novum 应用入口。
 *
 * 职责：
 * - Hilt 依赖图根；
 * - 配置 Coil 的全局 ImageLoader（海报必须带 Emby Token 与浏览器 UA，否则 403）。
 *
 * 注意：`newImageLoader` 首次加载图片时才调用，此时 Hilt 已完成字段注入。
 */
@HiltAndroidApp
class NovumApplication : Application(), SingletonImageLoader.Factory {

    @Inject
    lateinit var sessionHolder: SessionHolder

    /**
     * 图片请求共用同一个 OkHttpClient 连接池；callFactory 每张图都会被调用，
     * 如果每次 new 一个 client，海报网格快滚时连接与线程会迅速膨胀。
     */
    private val imageClient: OkHttpClient by lazy { buildImageHttpClient() }

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .decoderCoroutineContext(Dispatchers.Default.limitedParallelism(DECODE_CONCURRENCY))
            .bitmapFactoryMaxParallelism(DECODE_CONCURRENCY)
            // 显式配置缓存：TV 内存远小于手机，内存缓存压到 20%；
            // 磁盘缓存给到 256MB，海报密度高、翻页频繁，默认值偏小
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(context, MEMORY_CACHE_PERCENT)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(context.cacheDir.resolve(DISK_CACHE_DIR).toOkioPath())
                    .maxSizeBytes(DISK_CACHE_BYTES)
                    .build()
            }
            .components {
                add(
                    FastNavNetworkFetcherFactory(
                        OkHttpNetworkFetcherFactory(callFactory = { imageClient }),
                    ),
                )
            }
            .build()

    /**
     * 图片专用 OkHttp：补 UA，Token 只发给当前会话的服务器。
     *
     * 不复用 API 客户端的连接池，避免图片请求与 JSON 请求互相排队。
     */
    private fun buildImageHttpClient(): OkHttpClient = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .addInterceptor { chain ->
            val builder = chain.request().newBuilder()
                .header("User-Agent", EmbyClientFactory.BROWSER_USER_AGENT)
            chain.proceed(builder.build())
        }
        .addEmbySessionAuthentication(sessionHolder)
        .addCleartextOriginGuard(sessionHolder)
        .build()

    private companion object {
        /** 图片内存缓存占进程可用内存的比例。 */
        const val MEMORY_CACHE_PERCENT = 0.2

        /** 图片磁盘缓存目录（位于应用 cache 下，清缓存与系统清理都能回收）。 */
        const val DISK_CACHE_DIR = "novum_image_cache"

        /** 图片磁盘缓存上限：256MB。 */
        const val DISK_CACHE_BYTES = 256L * 1024 * 1024

        /** 解码是 CPU 工作。限制同时解码数，为主线程与 RenderThread 保留执行空间。 */
        const val DECODE_CONCURRENCY = 2
    }
}

