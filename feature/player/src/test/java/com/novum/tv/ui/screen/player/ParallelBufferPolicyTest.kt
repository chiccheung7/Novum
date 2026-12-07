package com.novum.tv.ui.screen.player

import com.novum.tv.model.PlayMethod
import com.novum.tv.model.PlaybackPlan
import com.novum.tv.model.VideoSpec
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ParallelBufferPolicyTest {
    private val url = "https://media.example/Videos/id/stream.mkv?api_key=example"
    private val plan = PlaybackPlan(url, PlayMethod.DirectPlay, emptyList(), emptyList(), emptyList(),
        60_000L, 0L, videoSpec = VideoSpec(container = "mkv"))

    @Test fun onlyTheExactActiveFileUrlIsEligible() {
        assertTrue(canParallelBuffer(plan, url))
        assertFalse(canParallelBuffer(null, url))
        assertFalse(canParallelBuffer(plan, "$url&subtitle=1"))
        assertFalse(canParallelBuffer(plan, "https://media.example/subtitle.srt"))
    }

    @Test fun uhdExtensionlessDeliveryAssetUsesTheSameBoundedParallelPath() {
        val video = "https://delivery.example/play/video/01JABCDEF0123456789ABCDEFJ"
        val native = plan.copy(url = video, authorizationOrigin = "https://delivery.example", accountNamespace = "account")
        assertTrue(canParallelBuffer(native, video))
        assertFalse(canParallelBuffer(native, "https://delivery.example/play/subtitle/01JABCDEF0123456789ABCDEFJ"))
        assertFalse(canParallelBuffer(native, "https://different.example/play/video/01JABCDEF0123456789ABCDEFJ"))
    }

    @Test fun remuxUnknownDurationAndNonFileSourcesStaySequential() {
        assertFalse(canParallelBuffer(plan.copy(method = PlayMethod.DirectStream), url))
        assertFalse(canParallelBuffer(plan.copy(durationMs = null), url))
        assertFalse(canParallelBuffer(plan.copy(durationMs = 0), url))
    }

    @Test fun manifestLiveAndUnknownContainersStaySequentialEvenWithFileMetadata() {
        listOf("https://media.example/master.m3u8", "https://media.example/file.mpd",
            "https://media.example/hls/file.mkv", "https://media.example/livetv/file.mkv").forEach {
            assertFalse(canParallelBuffer(plan.copy(url = it), it))
        }
        assertFalse(canParallelBuffer(plan.copy(videoSpec = null), url))
        assertFalse(canParallelBuffer(plan.copy(videoSpec = VideoSpec(container = "hls")), url))
    }
}
