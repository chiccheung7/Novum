package com.novum.tv.data.repository

import com.novum.tv.model.HomeFeed
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull

/** 快速响应保持推荐首焦。目录、推荐源或补充资料慢时，允许已合并的续播行先接收按键。 */
internal class HomePreview(
    scope: CoroutineScope,
    private val publish: suspend (HomeFeed) -> Unit,
    resume: suspend () -> HomeFeed,
) {
    private val ready = CompletableDeferred<Unit>()
    private val shownEarly = scope.async {
        // 只限时等待首屏信号。原始网络请求始终由本次首页加载持有，继续用于完整结果。
        if (withTimeoutOrNull(HERO_GRACE_MS) { ready.await() } != null) return@async false
        val feed = resume()
        if (ready.isCompleted || feed.isEmpty) return@async false
        publish(feed)
        true
    }

    /** 与提前显示共用一次回调，即使两条路径同时就绪也不会重复移焦。 */
    suspend fun show(preview: () -> HomeFeed?) {
        ready.complete(Unit)
        if (!shownEarly.await()) preview()?.takeUnless { it.isEmpty }?.let { publish(it) }
    }
}

private const val HERO_GRACE_MS = 350L
