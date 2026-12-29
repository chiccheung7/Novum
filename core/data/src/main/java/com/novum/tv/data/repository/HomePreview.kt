package com.novum.tv.data.repository

import com.novum.tv.model.HomeFeed
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull

/** 推荐源较慢时先发布带推荐占位的续播首屏，推荐就绪后再次发布，无需等待全部分库。 */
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
        publish(feed.copy(heroPending = true))
        true
    }

    /** 发布推荐就绪的首屏，较慢的其他分库不应继续阻挡推荐。 */
    suspend fun show(preview: () -> HomeFeed?) {
        ready.complete(Unit)
        shownEarly.await()
        preview()?.takeUnless { it.isEmpty }?.let { publish(it) }
    }
}

private const val HERO_GRACE_MS = 350L
