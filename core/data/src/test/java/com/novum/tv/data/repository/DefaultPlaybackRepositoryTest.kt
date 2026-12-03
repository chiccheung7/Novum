package com.novum.tv.data.repository

import com.novum.tv.core.dispatcher.DispatcherProvider
import com.novum.tv.core.error.NovumError
import com.novum.tv.core.log.NovumLogger
import com.novum.tv.core.result.NovumResult
import com.novum.tv.data.remote.emby.EmbyApi
import com.novum.tv.data.remote.emby.EmbyApiProvider
import com.novum.tv.data.remote.emby.ItemDto
import com.novum.tv.data.remote.emby.UserDataDto
import com.novum.tv.data.remote.emby.MediaSourceDto
import com.novum.tv.data.remote.emby.MediaStreamDto
import com.novum.tv.data.remote.emby.PlaybackInfoDto
import com.novum.tv.data.remote.emby.PlaybackInfoRequestDto
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.session.Session
import com.novum.tv.core.capability.DeviceCapabilities
import com.novum.tv.model.PlayMethod
import com.novum.tv.model.PlaybackPlan
import com.novum.tv.testing.FakeCapabilityProvider
import com.novum.tv.testing.EmbyApiStub
import com.novum.tv.testing.FakeMediaStrings
import com.novum.tv.testing.FakeSettingsRepository
import com.novum.tv.data.settings.PlaybackMode
import com.novum.tv.data.settings.AppSettings
import com.novum.tv.data.settings.SettingsRepository
import com.novum.tv.data.remote.emby.PlaybackProgressDto
import java.io.IOException
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import retrofit2.HttpException
import retrofit2.Response

/**
 * 播放仓储测试：地址选择策略、轨映射、异常兜底、未登录短路。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DefaultPlaybackRepositoryTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun localDefaultNeverNegotiatesTranscodingEvenWhenTheLegacyRecoveryRequestsIt() = runTest(dispatcher) {
        val api = StubPlaybackApi(info = PlaybackInfoDto(MediaSources = listOf(MediaSourceDto(
            Id = "hi10p", SupportsDirectPlay = true, DirectStreamUrl = "/original",
            TranscodingUrl = "/encoded.m3u8",
            MediaStreams = listOf(MediaStreamDto(Type = "Video", Codec = "vc1")),
        ))))
        val settings = FakeSettingsRepository(AppSettings())
        val plan = (repository(api, settings).plan("movie", forceTranscode = true) as NovumResult.Success).value
        assertEquals(1, api.requests.size)
        assertEquals(true, api.requests.single().EnableDirectPlay)
        assertEquals(true, api.requests.single().EnableDirectStream)
        assertEquals(false, api.requests.single().EnableTranscoding)
        assertTrue(api.requests.single().DeviceProfile.TranscodingProfiles.isEmpty())
        assertTrue(api.requests.single().DeviceProfile.DirectPlayProfiles.single().VideoCodec.contains("vc1"))
        assertEquals(PlayMethod.DirectPlay, plan.method)
        assertEquals(PlaybackMode.LocalDirect, plan.effectivePlaybackMode)
        assertNull(plan.fallbackUrl)
    }

    @Test
    fun localModeDoesNotUseAnEncoderUrlEvenWhenTheServerIgnoresTheProfile() = runTest(dispatcher) {
        val api = StubPlaybackApi(info = PlaybackInfoDto(MediaSources = listOf(MediaSourceDto(
            Id = "chosen", SupportsDirectPlay = true, DirectStreamUrl = "/server/master.m3u8",
            TranscodingUrl = "/server/master.m3u8",
        ))))
        val plan = (repository(api, FakeSettingsRepository(AppSettings())).plan("movie") as NovumResult.Success).value
        assertEquals(PlayMethod.DirectPlay, plan.method)
        assertTrue(plan.url.contains("Static=true"))
        assertEquals("chosen", plan.mediaSourceId)
        assertNull(plan.fallbackUrl)
    }

    @Test
    fun forceModeHttpFailureRetriesLocalOnceWithoutChangingTheSavedMode() = runTest(dispatcher) {
        for (status in listOf(400, 500)) {
            val requests = mutableListOf<PlaybackInfoRequestDto>()
            val api = object : EmbyApiStub() {
                override suspend fun playbackInfo(itemId: String, userId: String, body: PlaybackInfoRequestDto): PlaybackInfoDto {
                    requests += body
                    if (body.EnableTranscoding != false) {
                        throw HttpException(Response.error<PlaybackInfoDto>(status, "encoder unavailable".toResponseBody()))
                    }
                    return PlaybackInfoDto(MediaSources = listOf(MediaSourceDto(
                        Id = "version-4k", SupportsDirectPlay = true, DirectStreamUrl = "/original",
                    )))
                }
            }
            val settings = FakeSettingsRepository(AppSettings(playbackMode = PlaybackMode.ForceTranscode))
            val plan = (repository(api, settings).plan("movie", 120_000, mediaSourceId = "version-4k") as NovumResult.Success).value
            assertEquals(2, requests.size)
            assertEquals(false, requests.first().EnableDirectPlay)
            assertTrue(requests.first().DeviceProfile.DirectPlayProfiles.isEmpty())
            assertEquals(false, requests.last().EnableTranscoding)
            assertEquals("version-4k", requests.last().MediaSourceId)
            assertEquals(120_000L, plan.startPositionMs)
            assertEquals(PlaybackMode.LocalDirect, plan.effectivePlaybackMode)
            assertTrue(plan.transcodeFallback)
            assertEquals(PlaybackMode.ForceTranscode, settings.settings.first().playbackMode)
        }
    }

    @Test
    fun localModeCannotStartAServerSubtitleEncoder() = runTest(dispatcher) {
        val api = StubPlaybackApi()
        val result = repository(api, FakeSettingsRepository(AppSettings())).plan(
            "movie", mediaSourceId = "version", subtitleStreamIndex = 7,
        )
        assertTrue(result is NovumResult.Failure)
        assertTrue(api.requests.isEmpty())
    }

    @Test
    fun transcodePolicyNeverRetriesAuthenticationFailuresAsAnonymousStaticPlayback() = runTest(dispatcher) {
        for (status in listOf(401, 403)) {
            val api = StubPlaybackApi(error = HttpException(Response.error<PlaybackInfoDto>(status, "denied".toResponseBody())))
            val result = repository(api, FakeSettingsRepository(AppSettings(playbackMode = PlaybackMode.ForceTranscode))).plan("movie")
            assertTrue(result is NovumResult.Failure)
            assertTrue((result as NovumResult.Failure).error is NovumError.Unauthorized)
            assertEquals(1, api.requests.size)
        }
    }

    @Test
    fun cancellingTranscodeNegotiationDoesNotCreateANewDirectPlayRequest() = runTest(dispatcher) {
        val api = StubPlaybackApi(error = CancellationException("screen disposed"))
        val failure = runCatching {
            repository(api, FakeSettingsRepository(AppSettings(playbackMode = PlaybackMode.ForceTranscode))).plan("movie")
        }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertEquals(1, api.requests.size)
    }

    @Test
    fun dvProfileFiveOnlyWarnsInLocalModeAndDoesNotRequestAnEncoder() = runTest(dispatcher) {
        val source = MediaSourceDto(
            Id = "dv", SupportsDirectPlay = true, DirectStreamUrl = "/original",
            MediaStreams = listOf(MediaStreamDto(Type = "Video", Codec = "hevc", CodecTag = "dvhe.05.06")),
        )
        val api = StubPlaybackApi(info = PlaybackInfoDto(MediaSources = listOf(source)))
        val plan = (repository(api, FakeSettingsRepository(AppSettings())).plan("movie") as NovumResult.Success).value
        assertTrue(plan.dolbyVisionWarning)
        assertEquals(1, api.requests.size)
        assertEquals(false, api.requests.single().EnableTranscoding)
        assertTrue(!source.copy(MediaStreams = listOf(MediaStreamDto(Type = "Video", CodecTag = "dvhe.08.06"))).isDolbyVisionProfile5())
    }

    @Test
    fun autoModeUsesTheConfiguredBitrateAndTheHardwareCodecList() = runTest(dispatcher) {
        val api = StubPlaybackApi(info = PlaybackInfoDto(MediaSources = listOf(MediaSourceDto(
            Id = "plain", SupportsDirectPlay = true, DirectStreamUrl = "/original",
        ))))
        val settings = FakeSettingsRepository(AppSettings(playbackMode = PlaybackMode.Auto, maxStreamingBitrate = 8_000_000))
        repository(api, settings, FakeCapabilityProvider(DeviceCapabilities(videoCodecs = setOf("h264")))).plan("movie")
        assertEquals(8_000_000L, api.requests.single().MaxStreamingBitrate)
        assertEquals(8_000_000L, api.requests.single().DeviceProfile.MaxStreamingBitrate)
        assertEquals("h264", api.requests.single().DeviceProfile.DirectPlayProfiles.single().VideoCodec)
        assertEquals(true, api.requests.single().EnableTranscoding)
    }

    @Test
    fun main10LimitationNegotiatesAnEncoderWithoutBlacklistingAllHevcPlayback() = runTest(dispatcher) {
        val source = MediaSourceDto(
            Id = "main10", SupportsDirectPlay = true, DirectStreamUrl = "/original",
            TranscodingUrl = "/encoded.m3u8",
            MediaStreams = listOf(MediaStreamDto(Type = "Video", Codec = "hevc", BitDepth = 10)),
        )
        val api = StubPlaybackApi(info = PlaybackInfoDto(MediaSources = listOf(source)))
        val settings = FakeSettingsRepository(AppSettings(playbackMode = PlaybackMode.Auto))
        val caps = FakeCapabilityProvider(DeviceCapabilities(videoCodecs = setOf("h264", "hevc"), supportsHevcMain10 = false))
        val plan = (repository(api, settings, caps).plan("movie") as NovumResult.Success).value
        assertEquals(PlayMethod.Transcode, plan.method)
        assertEquals(2, api.requests.size)
        assertEquals(false, api.requests.last().EnableDirectPlay)
        assertEquals("main10", api.requests.last().MediaSourceId)
        assertEquals("", settings.settings.first().failedVideoCodecs)
    }

    @Test
    fun assAndSsaAreAdvertisedAsExternalForLocalRendering() = runTest(dispatcher) {
        val api = StubPlaybackApi(info = PlaybackInfoDto(MediaSources = listOf(subtitleSource())))
        val plan = (repository(api).plan("movie") as NovumResult.Success).value

        val profile = api.requests.single().DeviceProfile
        assertEquals("External", profile.SubtitleProfiles.single { it.Format == "ass" }.Method)
        assertEquals("External", profile.SubtitleProfiles.single { it.Format == "ssa" }.Method)
        assertEquals("External", profile.SubtitleProfiles.single { it.Format == "srt" }.Method)
        assertEquals(PlayMethod.DirectPlay, plan.method)
        assertNull(plan.burnedInSubtitleLabel)
        assertNull(plan.burnedInSubtitleIndex)
        assertTrue(!plan.serverSubtitleSelection)
    }

    @Test
    fun localAssRenderingDoesNotRequestAnAutomaticEncodedStream() = runTest(dispatcher) {
        val api = StubPlaybackApi(info = PlaybackInfoDto(MediaSources = listOf(assSource())))
        val store = ItemPlaybackPrefsStore(File(folder.newFolder(), "prefs.json"), dispatcher)
        val plan = (repository(api, playbackPrefs = store).plan("movie", startPositionMs = 56_000L)
            as NovumResult.Success).value

        assertEquals(PlayMethod.DirectPlay, plan.method)
        assertNull(plan.burnedInSubtitleLabel)
        assertNull(plan.burnedInSubtitleIndex)
        assertTrue(!plan.serverSubtitleSelection)
        assertEquals(56_000L, plan.startPositionMs)
        assertEquals(1, api.requests.size)
        assertEquals("External", api.requests.single().DeviceProfile.SubtitleProfiles.single { it.Format == "ass" }.Method)
    }

    @Test
    fun actualEncodedSubtitleIsReadOnlyEvenWhenItsMetadataIsMissing() = runTest(dispatcher) {
        val api = StubPlaybackApi(info = PlaybackInfoDto(MediaSources = listOf(MediaSourceDto(
            Id = "src", SupportsDirectPlay = false,
            TranscodingUrl = "/play/master.m3u8?SubtitleMethod=Encode&SubtitleStreamIndex=7",
            MediaStreams = emptyList(),
        ))))
        val plan = (repository(api).plan("movie") as NovumResult.Success).value
        assertTrue(!plan.burnedInSubtitleLabel.isNullOrBlank())
        assertTrue(plan.subtitles.isEmpty())
        assertEquals("src", plan.mediaSourceId)
        assertEquals(7, plan.burnedInSubtitleIndex)
        assertEquals(7, plan.serverSubtitleStreamIndex)
        assertTrue(plan.serverSubtitleSelection)
    }

    @Test
    fun changingServerSubtitleRequestsTheExactVersionTrackAndCurrentPosition() = runTest(dispatcher) {
        val api = StubPlaybackApi(info = PlaybackInfoDto(
            PlaySessionId = "new-subtitle-session",
            MediaSources = listOf(
                subtitleSource().copy(Id = "default-version"),
                subtitleSource(),
            ),
        ))
        val plan = (repository(api).plan(
            "movie", startPositionMs = 123_456L, mediaSourceId = "source-4k", subtitleStreamIndex = 7,
        ) as NovumResult.Success).value
        val body = api.requests.single()

        assertEquals("source-4k", body.MediaSourceId)
        assertEquals(7, body.SubtitleStreamIndex)
        assertEquals(1_234_560_000L, body.StartTimeTicks)
        assertEquals(false, body.EnableDirectPlay)
        assertEquals(false, body.EnableDirectStream)
        assertEquals(false, body.AllowVideoStreamCopy)
        assertEquals(true, body.EnableTranscoding)
        assertTrue(body.DeviceProfile.DirectPlayProfiles.isEmpty())
        assertTrue(body.DeviceProfile.SubtitleProfiles.all { it.Method == "Encode" })
        assertEquals(PlayMethod.Transcode, plan.method)
        assertEquals("source-4k", plan.mediaSourceId)
        assertEquals("new-subtitle-session", plan.playSessionId)
        assertEquals(123_456L, plan.startPositionMs)
        assertEquals(0L, plan.streamStartPositionMs)
        assertEquals(7, plan.burnedInSubtitleIndex)
        assertTrue(plan.serverSubtitleSelection)
        assertEquals(7, plan.serverSubtitleStreamIndex)
        assertEquals(listOf(3, 7), plan.subtitleTracks.map { it.index })
        assertTrue(plan.subtitles.isEmpty())
        assertNull(plan.fallbackUrl)
    }

    @Test
    fun switchingOffBurnedSubtitlesRestoresDirectStreamAndDropsAnOldEncodedFallback() = runTest(dispatcher) {
        val api = StubPlaybackApi(info = PlaybackInfoDto(MediaSources = listOf(subtitleSource())))

        val plan = (repository(api).plan(
            "movie", startPositionMs = 71_000L, mediaSourceId = "source-4k", subtitleStreamIndex = -1,
        ) as NovumResult.Success).value

        assertEquals(-1, api.requests.single().SubtitleStreamIndex)
        assertEquals(710_000_000L, api.requests.single().StartTimeTicks)
        assertEquals(PlayMethod.DirectPlay, plan.method)
        assertEquals("https://smart.uhdnow.com/provider/movie?api_key=fixture", plan.url)
        assertNull(plan.burnedInSubtitleLabel)
        assertNull(plan.burnedInSubtitleIndex)
        assertNull(plan.fallbackUrl)
        assertTrue(plan.serverSubtitleSelection)
        assertEquals(-1, plan.serverSubtitleStreamIndex)
        assertEquals(listOf(3, 7), plan.subtitleTracks.map { it.index })
    }

    @Test
    fun switchingOffCanUseANewTranscodeWithoutSubtitlesWhenDirectIsUnavailable() = runTest(dispatcher) {
        val source = subtitleSource().copy(
            SupportsDirectPlay = false,
            DirectStreamUrl = null,
            TranscodingUrl = "/provider/master.m3u8?SubtitleStreamIndex=-1&SubtitleMethod=Encode",
        )
        val api = StubPlaybackApi(info = PlaybackInfoDto(MediaSources = listOf(source)))
        val plan = (repository(api).plan(
            "movie", startPositionMs = 60_000, mediaSourceId = "source-4k", subtitleStreamIndex = -1,
        ) as NovumResult.Success).value

        assertEquals(PlayMethod.Transcode, plan.method)
        assertEquals(-1, plan.serverSubtitleStreamIndex)
        assertNull(plan.burnedInSubtitleLabel)
        assertEquals(0L, plan.streamStartPositionMs)
    }

    @Test
    fun slicedTranscodeCarriesTheActualServerStartOffsetWithoutChangingAbsoluteResumePosition() = runTest(dispatcher) {
        val source = subtitleSource().copy(
            TranscodingUrl = "/provider/stream.ts?SubtitleStreamIndex=7&SubtitleMethod=Encode&StartTimeTicks=1200000000",
        )
        val api = StubPlaybackApi(info = PlaybackInfoDto(MediaSources = listOf(source)))
        val plan = (repository(api).plan(
            "movie", startPositionMs = 120_000, mediaSourceId = "source-4k", subtitleStreamIndex = 7,
        ) as NovumResult.Success).value

        assertEquals(120_000L, plan.startPositionMs)
        assertEquals(120_000L, plan.streamStartPositionMs)
        assertTrue(plan.url.endsWith("StartTimeTicks=1200000000"))
    }

    @Test
    fun explicitSubtitleChoiceNeverFallsBackToStaticAfterAPlaybackInfoFailure() = runTest(dispatcher) {
        val result = repository(StubPlaybackApi(error = IOException("offline"))).plan(
            "movie", mediaSourceId = "source-4k", subtitleStreamIndex = 7,
        )
        assertTrue(result is NovumResult.Failure)
        assertTrue((result as NovumResult.Failure).error is NovumError.Network)
    }

    @Test
    fun subtitleSwitchRejectsMissingVersionAndWrongOrMissingSubtitleInsteadOfUsingDefaults() = runTest(dispatcher) {
        val rejectedSources = listOf(
            subtitleSource().copy(Id = "different-version"),
            subtitleSource().copy(MediaStreams = emptyList()),
            subtitleSource().copy(TranscodingUrl = "/provider/master.m3u8?SubtitleStreamIndex=3&SubtitleMethod=Encode"),
            subtitleSource().copy(TranscodingUrl = "/provider/master.m3u8?SubtitleStreamIndex=7&SubtitleMethod=External"),
            subtitleSource().copy(TranscodingUrl = "/provider/master.m3u8?SubtitleStreamIndex=7&SubtitleMethod=Encode&MediaSourceId=wrong-version"),
            subtitleSource().copy(TranscodingUrl = "/provider/master.m3u8?SubtitleStreamIndex=7&SubtitleStreamIndex=3&SubtitleMethod=Encode"),
            subtitleSource().copy(TranscodingUrl = null),
        )
        for (source in rejectedSources) {
            val result = repository(StubPlaybackApi(info = PlaybackInfoDto(MediaSources = listOf(source)))).plan(
                "movie", mediaSourceId = "source-4k", subtitleStreamIndex = 7,
            )
            assertTrue("Must reject an unfulfilled subtitle switch: $source", result is NovumResult.Failure)
            val reason = if (source.Id == "source-4k") NovumError.PlaybackFailure.SubtitleUnavailable
                else NovumError.PlaybackFailure.SourceUnavailable
            assertEquals(NovumError.PlaybackUnavailable(reason), (result as NovumResult.Failure).error)
        }
    }

    @Test
    fun disablingSubtitlesRejectsTheOldBurnedStreamWhenNoCleanUrlIsReturned() = runTest(dispatcher) {
        val api = StubPlaybackApi(info = PlaybackInfoDto(MediaSources = listOf(
            subtitleSource().copy(SupportsDirectPlay = false, DirectStreamUrl = null),
        )))
        val result = repository(api).plan("movie", mediaSourceId = "source-4k", subtitleStreamIndex = -1)
        assertTrue(result is NovumResult.Failure)
        assertEquals(
            NovumError.PlaybackUnavailable(NovumError.PlaybackFailure.SubtitleUnavailable),
            (result as NovumResult.Failure).error,
        )
    }

    @Test
    fun explicitSubtitleNeedsAValidMediaSourceAndStreamIndexBeforeMakingARequest() = runTest(dispatcher) {
        val api = StubPlaybackApi(info = PlaybackInfoDto(MediaSources = listOf(subtitleSource())))
        for ((sourceId, index) in listOf(null to 7, "" to -1, "source-4k" to -2)) {
            val result = repository(api).plan("movie", mediaSourceId = sourceId, subtitleStreamIndex = index)
            assertTrue(result is NovumResult.Failure)
        }
        assertTrue(api.requests.isEmpty())
    }

    @Test
    fun automaticPlansKeepTheExistingProtocolAndExposeTheRealVersionForLaterSwitches() = runTest(dispatcher) {
        val api = StubPlaybackApi(info = PlaybackInfoDto(MediaSources = listOf(subtitleSource())))
        val plan = (repository(api).plan("movie") as NovumResult.Success).value
        assertNull(api.requests.single().SubtitleStreamIndex)
        assertEquals(0L, api.requests.single().StartTimeTicks)
        assertEquals(true, api.requests.single().IsPlayback)
        assertEquals("source-4k", plan.mediaSourceId)
        assertTrue(!plan.serverSubtitleSelection)
        assertEquals(7, plan.fallbackBurnedInSubtitleIndex)
    }

    @Test
    fun automaticResumeSendsThePositionWhileKeepingDirectPlaybackAvailable() = runTest(dispatcher) {
        val api = StubPlaybackApi(info = PlaybackInfoDto(MediaSources = listOf(subtitleSource())))

        val plan = (repository(api).plan("movie", startPositionMs = 60_000L) as NovumResult.Success).value

        assertEquals(60_000L, plan.startPositionMs)
        assertEquals(PlayMethod.DirectPlay, plan.method)
        assertEquals(600_000_000L, api.requests.single().StartTimeTicks)
        assertEquals(true, api.requests.single().IsPlayback)
        assertNull(api.requests.single().EnableDirectPlay)
        assertNull(api.requests.single().EnableDirectStream)
        assertTrue(api.requests.single().DeviceProfile.DirectPlayProfiles.isNotEmpty())
    }

    @Test
    fun automaticResumeCanUseTheOriginalDirectOnlySignedUrlAndNativeSeek() = runTest(dispatcher) {
        val signedUrl = "https://cdn.example/provider/movie.mkv?signature=fixture&expires=123"
        val api = StubPlaybackApi(info = PlaybackInfoDto(MediaSources = listOf(MediaSourceDto(
            Id = "source", SupportsDirectPlay = true, DirectStreamUrl = signedUrl,
        ))))

        val plan = (repository(api).plan("movie", startPositionMs = 60_000L) as NovumResult.Success).value

        assertEquals(600_000_000L, api.requests.single().StartTimeTicks)
        assertEquals(true, api.requests.single().IsPlayback)
        assertTrue(api.requests.single().DeviceProfile.DirectPlayProfiles.isNotEmpty())
        assertEquals(signedUrl, plan.url)
        assertEquals(PlayMethod.DirectPlay, plan.method)
        assertEquals(60_000L, plan.startPositionMs)
        assertEquals(0L, plan.streamStartPositionMs)
        assertNull(plan.fallbackUrl)
    }

    @Test
    fun automaticResumeUsesTheServersActualProgressiveOffsetWithoutSeekingItTwice() = runTest(dispatcher) {
        val api = StubPlaybackApi(info = PlaybackInfoDto(MediaSources = listOf(MediaSourceDto(
            Id = "source", TranscodingUrl = "/provider/stream.ts?StartTimeTicks=600000000",
        ))))

        val plan = (repository(api).plan("movie", startPositionMs = 60_000L) as NovumResult.Success).value

        assertEquals(600_000_000L, api.requests.single().StartTimeTicks)
        assertNull(api.requests.single().EnableDirectPlay)
        assertEquals(PlayMethod.Transcode, plan.method)
        assertEquals(60_000L, plan.startPositionMs)
        assertEquals(60_000L, plan.streamStartPositionMs)
    }

    @Test
    fun automaticResumeKeepsTheFullTimelineForHlsAndTimestampPreservingTranscodes() = runTest(dispatcher) {
        for (url in listOf(
            "/provider/master.m3u8?StartTimeTicks=600000000",
            "/provider/stream?StartTimeTicks=600000000&Protocol=hls",
            "/provider/stream.ts?StartTimeTicks=600000000&CopyTimestamps=true",
        )) {
            val api = StubPlaybackApi(info = PlaybackInfoDto(MediaSources = listOf(MediaSourceDto(
                Id = "source", TranscodingUrl = url,
            ))))

            val plan = (repository(api).plan("movie", startPositionMs = 60_000L) as NovumResult.Success).value

            assertEquals(600_000_000L, api.requests.single().StartTimeTicks)
            assertEquals(PlayMethod.Transcode, plan.method)
            assertEquals(60_000L, plan.startPositionMs)
            assertEquals(0L, plan.streamStartPositionMs)
        }
    }

    @Test
    fun positionedForcedTranscodeSendsTheTargetEvenWithoutAServerSubtitleSelection() = runTest(dispatcher) {
        val api = StubPlaybackApi(info = PlaybackInfoDto(MediaSources = listOf(MediaSourceDto(
            Id = "source", TranscodingUrl = "/stream.ts?StartTimeTicks=1234500000",
        ))))

        val plan = (repository(api).plan("movie", startPositionMs = 123_450L, forceTranscode = true)
            as NovumResult.Success).value

        assertEquals(1_234_500_000L, api.requests.single().StartTimeTicks)
        assertNull(api.requests.single().SubtitleStreamIndex)
        assertEquals(false, api.requests.single().EnableDirectPlay)
        assertEquals(PlayMethod.Transcode, plan.method)
        assertEquals(123_450L, plan.startPositionMs)
        assertEquals(123_450L, plan.streamStartPositionMs)
    }

    @Test
    fun positionedForcedTranscodeFailureRecoversLocalWithTheAbsoluteResumePosition() = runTest(dispatcher) {
        val result = repository(StubPlaybackApi(error = IOException("offline")))
            .plan("movie", startPositionMs = 45_000L, forceTranscode = true)

        val plan = (result as NovumResult.Success).value
        assertEquals(PlaybackMode.LocalDirect, plan.effectivePlaybackMode)
        assertEquals(45_000L, plan.startPositionMs)
        assertTrue(plan.transcodeFallback)
    }

    @Test
    fun positionedForcedTranscodeWithNoSourceRetriesWithAnEncoderFreeProfile() = runTest(dispatcher) {
        val result = repository(StubPlaybackApi(info = PlaybackInfoDto()))
            .plan("movie", startPositionMs = 45_000L, forceTranscode = true)

        val plan = (result as NovumResult.Success).value
        assertEquals(PlaybackMode.LocalDirect, plan.effectivePlaybackMode)
        assertTrue(plan.transcodeFallback)
        assertEquals(45_000L, plan.startPositionMs)
    }

    @Test
    fun positionedForcedTranscodeWithInvalidUrlsRecoversTheSourceLocally() = runTest(dispatcher) {
        for (url in listOf(null, "", " ", "http://")) {
            val api = StubPlaybackApi(info = PlaybackInfoDto(MediaSources = listOf(MediaSourceDto(
                Id = "source", SupportsDirectPlay = true, DirectStreamUrl = "/old-static", TranscodingUrl = url,
            ))))
            val result = repository(api).plan("movie", startPositionMs = 45_000L, forceTranscode = true)

            val plan = (result as NovumResult.Success).value
            assertEquals(PlaybackMode.LocalDirect, plan.effectivePlaybackMode)
            assertEquals(PlayMethod.DirectPlay, plan.method)
            assertTrue(plan.transcodeFallback)
            assertEquals(45_000L, plan.startPositionMs)
            assertEquals(false, api.requests.last().EnableTranscoding)
        }
    }

    @Test
    fun actualPlaybackInfoHttp502IsNotReclassifiedAsALocalPlaybackFailure() = runTest(dispatcher) {
        val httpFailure = HttpException(Response.error<PlaybackInfoDto>(502, "Bad Gateway".toResponseBody()))
        val positioned = repository(StubPlaybackApi(error = httpFailure)).plan(
            "movie", startPositionMs = 45_000L, forceTranscode = true,
        )
        val subtitle = repository(StubPlaybackApi(error = httpFailure)).plan(
            "movie", mediaSourceId = "source-4k", subtitleStreamIndex = 7,
        )

        assertTrue((positioned as NovumResult.Success).value.transcodeFallback)
        for (result in listOf(subtitle)) {
            assertTrue(result is NovumResult.Failure)
            val error = (result as NovumResult.Failure).error
            assertTrue(error is NovumError.Server)
            assertEquals(502, (error as NovumError.Server).code)
        }
    }

    @Test
    fun forcedTranscodeAtZeroKeepsTheExistingStaticStartupFallback() = runTest(dispatcher) {
        for (api in listOf(
            StubPlaybackApi(error = IOException("offline")),
            StubPlaybackApi(info = PlaybackInfoDto()),
            StubPlaybackApi(info = PlaybackInfoDto(MediaSources = listOf(MediaSourceDto(Id = "source")))),
        )) {
            val plan = (repository(api).plan("movie", startPositionMs = 0L, forceTranscode = true)
                as NovumResult.Success).value

            assertEquals(PlayMethod.DirectPlay, plan.method)
            assertTrue(plan.url.contains("/Videos/movie/stream?Static=true"))
        }
    }

    @Test
    fun serverSubtitleCatalogDoesNotInventIndicesForUnidentifiedTracks() = runTest(dispatcher) {
        val source = subtitleSource().copy(MediaStreams = listOf(
            MediaStreamDto(Type = "Subtitle", Index = null, DisplayTitle = "Missing index"),
            MediaStreamDto(Type = "Subtitle", Index = -1, DisplayTitle = "Invalid index"),
            MediaStreamDto(Type = "Subtitle", Index = 7, DisplayTitle = "Identified subtitle"),
        ))
        val api = StubPlaybackApi(info = PlaybackInfoDto(MediaSources = listOf(source)))
        val plan = (repository(api).plan("movie") as NovumResult.Success).value
        assertEquals(listOf(7), plan.subtitleTracks.map { it.index })
    }

    @Test
    fun localTimelineOffsetOnlyAppliesToSlicedNonHlsTranscoding() {
        val query = "?StartTimeTicks=1234500000"
        assertEquals(123_450L, transcodeStreamStartPositionMs("https://media/stream.ts$query", PlayMethod.Transcode))
        assertEquals(0L, transcodeStreamStartPositionMs("https://media/master.m3u8$query", PlayMethod.Transcode))
        assertEquals(0L, transcodeStreamStartPositionMs("https://media/stream$query&Protocol=hls", PlayMethod.Transcode))
        assertEquals(0L, transcodeStreamStartPositionMs("https://media/stream.ts$query&CopyTimestamps=true", PlayMethod.Transcode))
        assertEquals(0L, transcodeStreamStartPositionMs("https://media/stream.ts$query", PlayMethod.DirectPlay))
        assertEquals(0L, transcodeStreamStartPositionMs("https://media/stream.ts?StartTimeTicks=-1", PlayMethod.Transcode))
    }

    private fun assSource() = MediaSourceDto(
        Id = "source-ass", SupportsDirectPlay = true, DirectStreamUrl = "/provider/direct",
        TranscodingUrl = "/provider/master.m3u8?SubtitleMethod=Encode&SubtitleStreamIndex=3",
        MediaStreams = listOf(MediaStreamDto(
            Type = "Subtitle", Index = 3, Codec = "ass", Language = "zh-Hans", IsDefault = true,
            IsExternal = true, DisplayTitle = "ASS 简体", DeliveryUrl = "/subtitles/3.ass",
        )),
        DefaultSubtitleStreamIndex = 3,
    )

    private fun subtitleSource() = MediaSourceDto(
        Id = "source-4k", SupportsDirectPlay = true,
        DirectStreamUrl = "/provider/movie?api_key=fixture",
        TranscodingUrl = "/provider/master.m3u8?SubtitleStreamIndex=7&SubtitleMethod=Encode",
        MediaStreams = listOf(
            MediaStreamDto(Type = "Subtitle", Index = 3, Codec = "ass", Language = "zh-Hant", DisplayTitle = "繁体"),
            MediaStreamDto(Type = "Subtitle", Index = 7, Codec = "subrip", Language = "zh-Hans", DisplayTitle = "简体"),
        ),
    )

    private val dispatcher: CoroutineDispatcher = StandardTestDispatcher()

    private val dispatchers = object : DispatcherProvider {
        override val default = dispatcher
        override val io = dispatcher
        override val main = dispatcher
    }

    @Test
    fun bitrateStrategyComparesDeclaredAndEstimatedRatesInTheSameUnits() = runTest(dispatcher) {
        val declared = MediaSourceDto(
            Id = "declared-8mbps", SupportsDirectPlay = true, DirectStreamUrl = "/declared",
            MediaStreams = listOf(MediaStreamDto(Type = "Video", Codec = "h264", BitRate = 8_000_000)),
        )
        val smaller = MediaSourceDto(
            Id = "estimated-1mbps", SupportsDirectPlay = true, DirectStreamUrl = "/smaller",
            Size = 900_000_000L, RunTimeTicks = 72_000_000_000L,
        )
        val larger = smaller.copy(Id = "estimated-10mbps", DirectStreamUrl = "/larger", Size = 9_000_000_000L)
        val settings = FakeSettingsRepository(AppSettings(playbackMode = PlaybackMode.Auto, versionStrategy = "bitrate"))
        suspend fun selected(vararg sources: MediaSourceDto): PlaybackPlan =
            (repository(StubPlaybackApi(info = PlaybackInfoDto(MediaSources = sources.toList())), settings)
                .plan("movie-1") as NovumResult.Success).value

        assertEquals("declared-8mbps", selected(declared, smaller).mediaSourceId)
        assertEquals("estimated-10mbps", selected(declared, larger).mediaSourceId)
        assertEquals("declared-8mbps", selected(declared, larger.copy(RunTimeTicks = null)).mediaSourceId)
    }

    @Test
    fun bitrateStrategyUsesFileSizeOnlyWhenNoVersionHasAUsableRate() = runTest(dispatcher) {
        val api = StubPlaybackApi(info = PlaybackInfoDto(MediaSources = listOf(
            MediaSourceDto(Id = "small", SupportsDirectPlay = true, DirectStreamUrl = "/small", Size = 1_000L),
            MediaSourceDto(Id = "large", SupportsDirectPlay = true, DirectStreamUrl = "/large", Size = 2_000L),
        )))
        val settings = FakeSettingsRepository(AppSettings(playbackMode = PlaybackMode.Auto, versionStrategy = "bitrate"))

        val plan = (repository(api, settings).plan("movie-1") as NovumResult.Success).value

        assertEquals("large", plan.mediaSourceId)
    }

    @Test
    fun usesServerProvidedDirectUrlAsAbsoluteUrl() = runTest(dispatcher) {
        val api = StubPlaybackApi(
            info = PlaybackInfoDto(
                MediaSources = listOf(
                    MediaSourceDto(
                        Id = "src-1",
                        Container = "mkv",
                        SupportsDirectPlay = true,
                        SupportsDirectStream = true,
                        DirectStreamUrl = "/play/video/file-1?api_key=abc",
                        MediaStreams = listOf(
                            MediaStreamDto(Type = "Video", Index = 0, Codec = "h264"),
                            MediaStreamDto(
                                Type = "Audio",
                                Index = 1,
                                Codec = "aac",
                                Language = "zh",
                            ),
                            MediaStreamDto(
                                Type = "Subtitle",
                                Index = 2,
                                Codec = "subrip",
                                Language = "zh",
                            ),
                        ),
                        RunTimeTicks = 6_000_000_000L,
                    ),
                ),
            ),
        )

        val plan = (repository(api).plan("movie-1") as NovumResult.Success).value

        // 托管商自定义路径必须原样拼接，不能改写成标准 /Videos/{id}/stream
        assertEquals("https://smart.uhdnow.com/play/video/file-1?api_key=abc", plan.url)
        assertEquals(PlayMethod.DirectPlay, plan.method)
        assertEquals(600_000L, plan.durationMs)
        assertEquals(1, plan.audioTracks.size)
        assertEquals(1, plan.subtitleTracks.size)
        assertTrue(plan.audioTracks.first().label.contains("aac"))
    }

    @Test
    fun usesTranscodingUrlWhenPreferDirectDisabled() = runTest(dispatcher) {
        val api = StubPlaybackApi(
            info = PlaybackInfoDto(
                MediaSources = listOf(
                    MediaSourceDto(
                        Id = "src-3",
                        SupportsDirectPlay = true,
                        SupportsDirectStream = true,
                        DirectStreamUrl = "/play/video/file-2?api_key=abc",
                        TranscodingUrl = "/videos/movie-1/master.m3u8?api_key=abc",
                    ),
                ),
            ),
        )

        val settings = FakeSettingsRepository(AppSettings(playbackMode = PlaybackMode.Auto, preferDirect = false))
        val plan = (repository(api, settings).plan("movie-1") as NovumResult.Success).value

        assertEquals(
            "https://smart.uhdnow.com/videos/movie-1/master.m3u8?api_key=abc",
            plan.url,
        )
        assertEquals(PlayMethod.Transcode, plan.method)
    }

    @Test
    fun fallsBackToTranscodingWhenNoDirectUrl() = runTest(dispatcher) {
        val api = StubPlaybackApi(
            info = PlaybackInfoDto(
                MediaSources = listOf(
                    MediaSourceDto(
                        Id = "src-2",
                        SupportsDirectPlay = false,
                        SupportsTranscoding = true,
                        TranscodingUrl = "/videos/movie-1/master.m3u8?api_key=abc",
                    ),
                ),
            ),
        )

        val plan = (repository(api).plan("movie-1") as NovumResult.Success).value

        assertEquals("https://smart.uhdnow.com/videos/movie-1/master.m3u8?api_key=abc", plan.url)
        assertEquals(PlayMethod.Transcode, plan.method)
    }

    @Test
    fun exposesTranscodeUrlAsFallbackForDirectPlayAndMapsVideoSpec() = runTest(dispatcher) {
        val api = StubPlaybackApi(
            info = PlaybackInfoDto(
                MediaSources = listOf(
                    MediaSourceDto(
                        Id = "src-1",
                        Container = "mkv",
                        SupportsDirectPlay = true,
                        SupportsDirectStream = true,
                        DirectStreamUrl = "/play/video/file-1?api_key=abc",
                        TranscodingUrl = "/videos/movie-1/master.m3u8?api_key=abc",
                        MediaStreams = listOf(
                            MediaStreamDto(
                                Type = "Video",
                                Codec = "hevc",
                                Width = 3840,
                                Height = 2160,
                                BitRate = 15_000_000,
                                FrameRate = 23.976f,
                                VideoRange = "HDR",
                            ),
                            MediaStreamDto(Type = "Audio", Codec = "eac3", Channels = 6),
                        ),
                    ),
                ),
            ),
        )

        val plan = (repository(api).plan("movie-1") as NovumResult.Success).value

        assertEquals("https://smart.uhdnow.com/play/video/file-1?api_key=abc", plan.url)
        assertEquals(PlayMethod.DirectPlay, plan.method)
        // 直连为主时，转码地址必须作为兜底随计划一起下发，播放器才能在失败后无缝切换
        assertEquals(
            "https://smart.uhdnow.com/videos/movie-1/master.m3u8?api_key=abc",
            plan.fallbackUrl,
        )
        assertEquals(PlayMethod.Transcode, plan.fallbackMethod)
        assertEquals("3840×2160", plan.videoSpec?.resolution)
        assertEquals("HDR", plan.videoSpec?.hdr)
        assertEquals(6, plan.videoSpec?.audioChannels)
    }

    @Test
    fun hasNoFallbackWhenPrimaryIsAlreadyTranscode() = runTest(dispatcher) {
        val api = StubPlaybackApi(
            info = PlaybackInfoDto(
                MediaSources = listOf(
                    MediaSourceDto(
                        Id = "src-2",
                        SupportsDirectPlay = false,
                        TranscodingUrl = "/videos/movie-1/master.m3u8?api_key=abc",
                    ),
                ),
            ),
        )

        val plan = (repository(api).plan("movie-1") as NovumResult.Success).value

        assertEquals(PlayMethod.Transcode, plan.method)
        assertNull("已经是转码就没有兜底可切", plan.fallbackUrl)
    }

    @Test
    fun requestsTranscodeWhenDolbyVisionIsUnsupported() = runTest(dispatcher) {
        val api = object : EmbyApiStub() {
            val bodies = mutableListOf<PlaybackInfoRequestDto>()
            override suspend fun playbackInfo(
                itemId: String,
                userId: String,
                body: PlaybackInfoRequestDto,
            ): PlaybackInfoDto {
                bodies += body
                // 第一次按直连返回，第二次（只声明转码）返回转码地址
                val direct = bodies.size == 1
                return PlaybackInfoDto(
                    MediaSources = listOf(
                        MediaSourceDto(
                            Id = "src-dv",
                            SupportsDirectPlay = direct,
                            SupportsDirectStream = direct,
                            DirectStreamUrl = if (direct) "/play/video/dv" else null,
                            TranscodingUrl = "/videos/dv/master.m3u8?api_key=abc",
                            MediaStreams = listOf(
                                MediaStreamDto(
                                    Type = "Video",
                                    Codec = "hevc",
                                    VideoRangeType = "DOVIWithHDR10",
                                    Width = 3840,
                                    Height = 2160,
                                ),
                            ),
                        ),
                    ),
                )
            }
        }
        val noDv = FakeCapabilityProvider(
            DeviceCapabilities(
                videoCodecs = setOf("h264", "hevc"),
                supportsDolbyVision = false,
            ),
        )

        val settings = FakeSettingsRepository(AppSettings(playbackMode = PlaybackMode.Auto))

        val plan = (repository(api, settings = settings, capability = noDv).plan("movie-1") as NovumResult.Success).value

        assertEquals("应发起两次 PlaybackInfo（第二次强制转码）", 2, api.bodies.size)
        assertTrue(
            "第二次请求不能声明任何直连能力",
            api.bodies[1].DeviceProfile.DirectPlayProfiles.isEmpty(),
        )
        assertEquals(PlayMethod.Transcode, plan.method)
        assertEquals("https://smart.uhdnow.com/videos/dv/master.m3u8?api_key=abc", plan.url)
        // Dolby Vision 是刻意转码，hevc 本身并没有解不了：不能回写进 failedVideoCodecs，
        // 否则之后所有 HEVC 片源都会被排除直连
        assertEquals("DV 转码不得污染失败编码表", "", settings.settings.first().failedVideoCodecs)
    }

    @Test
    fun recordsVideoCodecWhenHardwareDecoderIsMissing() = runTest(dispatcher) {
        val api = object : EmbyApiStub() {
            val bodies = mutableListOf<PlaybackInfoRequestDto>()
            override suspend fun playbackInfo(
                itemId: String,
                userId: String,
                body: PlaybackInfoRequestDto,
            ): PlaybackInfoDto {
                bodies += body
                val direct = bodies.size == 1
                return PlaybackInfoDto(
                    MediaSources = listOf(
                        MediaSourceDto(
                            Id = "src-hevc",
                            SupportsDirectPlay = direct,
                            DirectStreamUrl = if (direct) "/play/video/hevc" else null,
                            TranscodingUrl = "/videos/hevc/master.m3u8?api_key=abc",
                            MediaStreams = listOf(
                                MediaStreamDto(Type = "Video", Codec = "hevc", Width = 3840, Height = 2160),
                            ),
                        ),
                    ),
                )
            }
        }
        val h264Only = FakeCapabilityProvider(DeviceCapabilities(videoCodecs = setOf("h264")))
        val settings = FakeSettingsRepository(AppSettings(playbackMode = PlaybackMode.Auto))

        val plan = (repository(api, settings = settings, capability = h264Only).plan("movie-1") as NovumResult.Success).value

        assertEquals("缺硬解的编码必须回写，下次协商直接排除", "hevc", settings.settings.first().failedVideoCodecs)
        assertEquals(PlayMethod.Transcode, plan.method)
    }

    @Test
    fun reportsDirectPlayWhenBothServerUrlsAreMissing() = runTest(dispatcher) {
        // 服务端既没给 DirectStreamUrl 也没给 TranscodingUrl：仓储回落 Emby 标准静态流，
        // 实际是直连播放——PlayMethod 不能上报成 Transcode（会话统计会失真）
        val api = StubPlaybackApi(
            info = PlaybackInfoDto(
                MediaSources = listOf(MediaSourceDto(Id = "src-bare", Container = "mkv")),
            ),
        )

        val plan = (repository(api).plan("movie-1") as NovumResult.Success).value

        assertEquals(PlayMethod.DirectPlay, plan.method)
        assertTrue("应回落静态流地址", plan.url.endsWith("/Videos/movie-1/stream?Static=true&api_key=token&MediaSourceId=src-bare"))
        assertNull(plan.fallbackUrl)
    }

    @Test
    fun synthesizedStaticStreamsKeepTheSelectedVersionAcrossResolutionBranches() = runTest(dispatcher) {
        val default = MediaSourceDto(Id = "default", SupportsDirectPlay = true, DirectStreamUrl = "/default")
        val selected = MediaSourceDto(Id = "selected +&version", SupportsDirectPlay = true)
        val api = StubPlaybackApi(info = PlaybackInfoDto(MediaSources = listOf(default, selected)))
        for ((preferDirect, forceTranscode) in listOf(true to false, false to false, true to true)) {
            val plan = (repository(api, FakeSettingsRepository(AppSettings(playbackMode = PlaybackMode.Auto, preferDirect = preferDirect))).plan(
                "movie-1", mediaSourceId = selected.Id, forceTranscode = forceTranscode,
            ) as NovumResult.Success).value
            assertEquals(selected.Id, plan.mediaSourceId)
            assertEquals(
                "https://smart.uhdnow.com/Videos/movie-1/stream?Static=true&api_key=token&MediaSourceId=selected%20%2B%26version",
                plan.url,
            )
        }
    }

    @Test
    fun playbackInfoFailureOrMissingSourcesKeepsTheExplicitStaticVersion() = runTest(dispatcher) {
        for (api in listOf(StubPlaybackApi(), StubPlaybackApi(error = IOException("offline")))) {
            val plan = (repository(api).plan("movie-1", mediaSourceId = "chosen-source") as NovumResult.Success).value
            assertEquals("chosen-source", plan.mediaSourceId)
            assertTrue(plan.url.endsWith("&MediaSourceId=chosen-source"))
        }
    }

    @Test
    fun constructedStaticStreamsKeepProxyPathAndRoutingQueryOutsideTheResourcePath() = runTest(dispatcher) {
        val sourceId = "source +&version"
        val token = "fixture+token&value"
        for (api in listOf(
            StubPlaybackApi(),
            StubPlaybackApi(error = IOException("fixture")),
            StubPlaybackApi(PlaybackInfoDto(MediaSources = listOf(MediaSourceDto(Id = sourceId)))),
        )) {
            val plan = (repository(api,
                server = "https://media.example/proxy/emby/?route=one%2Ftwo#section",
                token = token,
            ).plan("movie/id?#", mediaSourceId = sourceId) as NovumResult.Success).value
            val url = plan.url.toHttpUrl()

            assertEquals("/proxy/emby/Videos/movie%2Fid%3F%23/stream", url.encodedPath)
            assertEquals("one/two", url.queryParameter("route"))
            assertEquals("true", url.queryParameter("Static"))
            assertEquals(token, url.queryParameter("api_key"))
            assertEquals(sourceId, url.queryParameter("MediaSourceId"))
            assertNull(url.fragment)
        }
    }

    @Test
    fun playsDolbyVisionDirectlyWhenDisplaySupportsIt() = runTest(dispatcher) {
        val api = StubPlaybackApi(
            info = PlaybackInfoDto(
                MediaSources = listOf(
                    MediaSourceDto(
                        Id = "src-dv",
                        SupportsDirectPlay = true,
                        DirectStreamUrl = "/play/video/dv",
                        TranscodingUrl = "/videos/dv/master.m3u8?api_key=abc",
                        MediaStreams = listOf(
                            MediaStreamDto(Type = "Video", Codec = "hevc", VideoRangeType = "DOVI"),
                        ),
                    ),
                ),
            ),
        )
        val dvTv = FakeCapabilityProvider(
            DeviceCapabilities(
                videoCodecs = setOf("h264", "hevc"),
                supportsDolbyVision = true,
            ),
        )

        val plan = (repository(api, capability = dvTv).plan("movie-1") as NovumResult.Success).value

        // 显示端支持 DV 时保留服务端提供的直连地址与本地续播能力。
        assertEquals(PlayMethod.DirectPlay, plan.method)
        assertEquals("https://smart.uhdnow.com/play/video/dv", plan.url)
    }

    @Test
    fun fallsBackToStaticStreamWhenPlaybackInfoFails() = runTest(dispatcher) {
        val api = StubPlaybackApi(error = IOException("boom"))

        val plan = (repository(api).plan("movie-1") as NovumResult.Success).value

        assertEquals(
            "https://smart.uhdnow.com/Videos/movie-1/stream?Static=true&api_key=token",
            plan.url,
        )
        assertEquals(PlayMethod.DirectPlay, plan.method)
        assertTrue(plan.audioTracks.isEmpty())
    }

    @Test
    fun missingSourcesAndPlaybackInfoFailureKeepThePinnedLineWithoutLeakingLoginToken() = runTest(dispatcher) {
        val holder = SessionHolder().apply { update(holderSession("current")) }
        val settings = FakeSettingsRepository(AppSettings(playbackMode = PlaybackMode.Auto,
            pinnedLineUrl = "https://selected-cdn.example/emby",
            pinnedLineAccountKey = holder.playbackPrefsNamespace().orEmpty(),
        ))
        listOf(StubPlaybackApi(), StubPlaybackApi(error = IOException("fixture"))).forEach { api ->
            val plan = (repository(api, settings = settings, sessionHolder = holder).plan("movie-1") as NovumResult.Success).value
            assertEquals("https://selected-cdn.example/emby/Videos/movie-1/stream?Static=true", plan.url)
            assertEquals("https://selected-cdn.example/emby", plan.lineBaseUrl)
            assertEquals(holder.playbackPrefsNamespace(), plan.accountNamespace)
            assertTrue(!plan.lineLabel.orEmpty().contains("0ms"))
        }
    }

    @Test
    fun selectedLineDoesNotRewriteAbsoluteSignedMediaUrls() = runTest(dispatcher) {
        val holder = SessionHolder().apply { update(holderSession("current")) }
        val settings = FakeSettingsRepository(AppSettings(playbackMode = PlaybackMode.Auto,
            pinnedLineUrl = "https://selected-cdn.example",
            pinnedLineAccountKey = holder.playbackPrefsNamespace().orEmpty(),
        ))
        val signed = "https://signed-cdn.example/path/movie.mkv?signature=a%2Fb%2Bz&expires=9999999999"
        val api = StubPlaybackApi(PlaybackInfoDto(MediaSources = listOf(MediaSourceDto(
            Id = "src", SupportsDirectPlay = true, DirectStreamUrl = signed,
        ))))
        val plan = (repository(api, settings = settings, sessionHolder = holder).plan("movie-1") as NovumResult.Success).value
        assertEquals(signed, plan.url)
        assertEquals("https://selected-cdn.example", plan.lineBaseUrl)
        assertEquals(holder.playbackPrefsNamespace(), plan.accountNamespace)
    }

    @Test
    fun returnsUnauthorizedWithoutSession() = runTest(dispatcher) {
        val repository = DefaultPlaybackRepository(
            clients = FixedPlaybackProvider(StubPlaybackApi()),
            sessionHolder = SessionHolder(),
            settings = FakeSettingsRepository(),
            capability = FakeCapabilityProvider(),
            dispatchers = dispatchers,
            logger = NoopLogger,
            lineProbe = com.novum.tv.data.line.LineProbe(
                FixedPlaybackProvider(StubPlaybackApi()),
                SessionHolder(),
                NoopLogger,
            ),
            strings = FakeMediaStrings,
        )

        val result = repository.plan("movie-1")

        assertTrue(result is NovumResult.Failure)
        assertTrue((result as NovumResult.Failure).error is NovumError.Unauthorized)
    }

    @Test
    fun resolvesRootRelativePlaybackAndSubtitleUrlsWithoutDuplicatingProxyPath() = runTest(dispatcher) {
        listOf("/emby", "").forEach { deliveredPrefix ->
            val api = StubPlaybackApi(
                info = PlaybackInfoDto(
                    MediaSources = listOf(
                        MediaSourceDto(
                            Id = "source",
                            SupportsDirectPlay = true,
                            DirectStreamUrl = "$deliveredPrefix/Videos/movie-1/stream?api_key=signed",
                            MediaStreams = listOf(
                                MediaStreamDto(
                                    Type = "Subtitle",
                                    Index = 7,
                                    Codec = "subrip",
                                    DeliveryUrl = "$deliveredPrefix/Videos/movie-1/Subtitles/7/Stream.srt?api_key=signed",
                                ),
                            ),
                        ),
                    ),
                ),
            )

            val plan = (repository(api, server = "https://media.example/emby").plan("movie-1") as NovumResult.Success).value

            assertEquals("https://media.example/emby/Videos/movie-1/stream?api_key=signed", plan.url)
            assertEquals(
                "https://media.example/emby/Videos/movie-1/Subtitles/7/Stream.srt?api_key=signed",
                plan.subtitles.single().url,
            )
        }
    }

    @Test
    fun constructedExternalSubtitleUsesStreamIndexAndEncodedSessionToken() = runTest(dispatcher) {
        val api = StubPlaybackApi(
            info = PlaybackInfoDto(
                MediaSources = listOf(
                    MediaSourceDto(
                        Id = "source",
                        SupportsDirectPlay = true,
                        DirectStreamUrl = "/Videos/movie-1/stream",
                        MediaStreams = listOf(
                            MediaStreamDto(Type = "Video", Index = 0, Codec = "h264"),
                            MediaStreamDto(Type = "Audio", Index = 2, Codec = "aac"),
                            MediaStreamDto(Type = "Subtitle", Index = 7, Codec = "srt", IsExternal = true),
                        ),
                    ),
                ),
            ),
        )

        val plan = (repository(api, token = "fixture+token&value").plan("movie-1") as NovumResult.Success).value

        assertEquals(7, plan.subtitleTracks.single().index)
        assertEquals("sub-7-", plan.subtitles.single().id)
        assertEquals(
            "https://smart.uhdnow.com/Videos/movie-1/source/Subtitles/7/Stream.srt?api_key=fixture%2Btoken%26value",
            plan.subtitles.single().url,
        )
    }

    @Test
    fun constructedSubtitlesKeepProxyRoutingQueriesAndEscapeResourceIds() = runTest(dispatcher) {
        val signed = "https://signed-cdn.example/video?signature=a%2Fb%2Bz#source-fragment"
        val api = StubPlaybackApi(PlaybackInfoDto(MediaSources = listOf(MediaSourceDto(
            Id = "source/id?#",
            SupportsDirectPlay = true,
            DirectStreamUrl = signed,
            MediaStreams = listOf(MediaStreamDto(Type = "Subtitle", Index = 7, Codec = "srt", IsExternal = true)),
        ))))
        val token = "fixture+token&value"
        val plan = (repository(api,
            server = "https://media.example/proxy/emby?route=one%2Ftwo#section",
            token = token,
        ).plan("movie/id?#") as NovumResult.Success).value
        val subtitle = plan.subtitles.single().url.toHttpUrl()

        assertEquals("/proxy/emby/Videos/movie%2Fid%3F%23/source%2Fid%3F%23/Subtitles/7/Stream.srt", subtitle.encodedPath)
        assertEquals("one/two", subtitle.queryParameter("route"))
        assertEquals(token, subtitle.queryParameter("api_key"))
        assertNull(subtitle.fragment)
        assertEquals(signed, plan.url)
    }

    @Test
    fun fallbackNeverAddsTheNewSessionTokenToThePreviousServerUrl() = runTest(dispatcher) {
        val holder = SessionHolder().apply {
            update(Session("https://old.example/emby", "old-fixture-token", "fixture-user", "Fixture", "Fixture server", "fixture-device"))
        }
        val api = object : EmbyApiStub() {
            override suspend fun playbackInfo(
                itemId: String,
                userId: String,
                body: PlaybackInfoRequestDto,
            ): PlaybackInfoDto {
                holder.update(Session("https://new.example", "new-fixture-token", "fixture-user", "Fixture", "Fixture server", "fixture-device"))
                throw IOException("Fixture request failed after the session changed")
            }
        }

        val result = repository(api, sessionHolder = holder).plan("movie-1")

        assertTrue("A plan whose account changed must not publish any playback URL", result is NovumResult.Failure)
        assertTrue((result as NovumResult.Failure).error is NovumError.Unauthorized)
    }

    @Test
    fun latePlaybackInfoCannotPublishAPlanAfterSwitchingAccountsOnTheSameServer() = runTest(dispatcher) {
        val holder = activeHolder()
        val api = object : EmbyApiStub() {
            override suspend fun playbackInfo(itemId: String, userId: String, body: PlaybackInfoRequestDto): PlaybackInfoDto {
                holder.update(holderSession("second-user"))
                return PlaybackInfoDto(MediaSources = listOf(MediaSourceDto(
                    SupportsDirectPlay = true, DirectStreamUrl = "/play/movie?api_key=first-token",
                )))
            }
        }

        val result = repository(api, sessionHolder = holder).plan("movie-1")
        assertTrue(result is NovumResult.Failure)
        assertTrue((result as NovumResult.Failure).error is NovumError.Unauthorized)
    }

    @Test
    fun accountSwitchWhileReadingSettingsStopsThePlanBeforePlaybackInfo() = runTest(dispatcher) {
        val holder = activeHolder()
        var infoCalls = 0
        val settings = object : SettingsRepository {
            override val settings = flow {
                holder.update(holderSession("second-user"))
                emit(AppSettings(playbackMode = PlaybackMode.Auto, ))
            }
            override suspend fun update(transform: (AppSettings) -> AppSettings) = Unit
        }
        val api = object : EmbyApiStub() {
            override suspend fun playbackInfo(itemId: String, userId: String, body: PlaybackInfoRequestDto): PlaybackInfoDto {
                infoCalls++
                return PlaybackInfoDto()
            }
        }

        val result = repository(api, settings, sessionHolder = holder).plan("movie-1")
        assertTrue(result is NovumResult.Failure)
        assertEquals(0, infoCalls)
    }

    @Test
    fun playerBoundReporterDropsEventsAfterAnAccountSwitch() = runTest(dispatcher) {
        val holder = activeHolder()
        val calls = mutableListOf<String>()
        val reporter = repository(reportingApi(calls), sessionHolder = holder).sessionReporter()
        holder.update(holderSession("second-user"))

        reporter.reportStarted("movie-1", 0, PlayMethod.DirectPlay, "old-session")
        reporter.reportProgress("movie-1", 1_000, PlayMethod.DirectPlay, "old-session")
        reporter.reportStopped("movie-1", 2_000, PlayMethod.DirectPlay, "old-session")
        assertTrue("Old events must never be sent with the new account", calls.isEmpty())
    }

    @Test
    fun playerBoundReporterStillReportsForItsActiveAccount() = runTest(dispatcher) {
        val calls = mutableListOf<String>()
        val reporter = repository(reportingApi(calls), sessionHolder = activeHolder()).sessionReporter()
        reporter.reportStarted("movie-1", 0, PlayMethod.DirectPlay, "session")
        reporter.reportProgress("movie-1", 1_000, PlayMethod.DirectPlay, "session")
        reporter.reportStopped("movie-1", 2_000, PlayMethod.DirectPlay, "session")
        assertEquals(listOf("started", "progress", "stopped"), calls)
    }

    @Test
    fun finalStopWaitsForOlderProgressAndDetailWaitsForTheFinalSavedPosition() = runTest(dispatcher) {
        val holder = activeHolder()
        val sync = PlaybackProgressSync(holder)
        val releaseProgress = CompletableDeferred<Unit>()
        val calls = mutableListOf<String>()
        var savedTicks = 0L
        val api = object : EmbyApiStub() {
            override suspend fun reportPlaybackProgress(body: PlaybackProgressDto) {
                calls += "progress-start"
                releaseProgress.await()
                savedTicks = body.PositionTicks
                calls += "progress-end"
            }
            override suspend fun reportPlaybackStopped(body: PlaybackProgressDto) {
                savedTicks = body.PositionTicks
                calls += "stopped"
            }
            override suspend fun detail(uid: String, itemId: String, fields: String): ItemDto {
                calls += "detail"
                return ItemDto(Id = itemId, UserData = UserDataDto(PlaybackPositionTicks = savedTicks))
            }
        }
        val playback = repository(api, sessionHolder = holder, playbackSync = sync)
        val media = DefaultMediaRepository(FixedPlaybackProvider(api), holder, dispatchers, FakeMediaStrings, NoopLogger, sync)

        val progress = launch(start = CoroutineStart.UNDISPATCHED) {
            playback.reportProgress("movie", 5_000, PlayMethod.DirectPlay)
        }
        val stop = launch(start = CoroutineStart.UNDISPATCHED) {
            playback.reportStopped("movie", 7_000, PlayMethod.DirectPlay)
        }
        val detail = async(start = CoroutineStart.UNDISPATCHED) { media.detail("movie") }
        runCurrent()
        assertEquals(listOf("progress-start"), calls)
        assertTrue(!detail.isCompleted)

        releaseProgress.complete(Unit)
        advanceUntilIdle()

        progress.join()
        stop.join()
        assertEquals(listOf("progress-start", "progress-end", "stopped", "detail"), calls)
        assertEquals(7_000L, (detail.await() as NovumResult.Success).value.resumePositionMs)
    }

    @Test
    fun pausedStateAndSeekPositionAreSentWithoutWaitingForAnotherPlayingTick() = runTest(dispatcher) {
        var reported: PlaybackProgressDto? = null
        val api = object : EmbyApiStub() {
            override suspend fun reportPlaybackProgress(body: PlaybackProgressDto) { reported = body }
        }
        repository(api).sessionReporter().reportState("movie", 41_000, PlayMethod.Transcode, "session", isPaused = true)
        assertEquals(410_000_000L, reported?.PositionTicks)
        assertEquals(true, reported?.IsPaused)
        assertEquals("session", reported?.PlaySessionId)
        assertEquals("Transcode", reported?.PlayMethod)
    }

    @Test
    fun slowNetworkCoalescesQueuedProgressAndLetsFinalStopBypassObsoletePositions() = runTest(dispatcher) {
        for (stopping in listOf(false, true)) {
            val release = CompletableDeferred<Unit>()
            val calls = mutableListOf<Pair<String, PlaybackProgressDto>>()
            val api = object : EmbyApiStub() {
                override suspend fun reportPlaybackProgress(body: PlaybackProgressDto) {
                    calls += "progress" to body
                    if (calls.size == 1) release.await()
                }
                override suspend fun reportPlaybackStopped(body: PlaybackProgressDto) { calls += "stopped" to body }
            }
            val reporter = repository(api).sessionReporter()
            val first = launch(start = CoroutineStart.UNDISPATCHED) {
                reporter.reportProgress("movie", 1_000L, PlayMethod.DirectPlay, "session")
            }
            // This represents repeated polling/seek events while the first HTTP
            // write is blocked. None of these obsolete positions should hit HTTP.
            val queued = (2..101).map { position ->
                launch(start = CoroutineStart.UNDISPATCHED) {
                    reporter.reportProgress("movie", position * 1_000L, PlayMethod.DirectPlay, "session")
                }
            }
            val final = launch(start = CoroutineStart.UNDISPATCHED) {
                if (stopping) reporter.reportStopped("movie", 999_000L, PlayMethod.DirectPlay, "session")
                else reporter.reportState("movie", 999_000L, PlayMethod.DirectPlay, "session", isPaused = true)
            }
            runCurrent()
            assertEquals(1, calls.size)

            release.complete(Unit)
            advanceUntilIdle()
            first.join()
            queued.forEach { it.join() }
            final.join()

            // At most the in-flight write plus the latest progress/final stop,
            // regardless of how many old events accumulated during the delay.
            assertEquals(listOf("progress", if (stopping) "stopped" else "progress"), calls.map { it.first })
            assertEquals(listOf(10_000_000L, 9_990_000_000L), calls.map { it.second.PositionTicks })
            assertEquals(!stopping, calls.last().second.IsPaused)
        }
    }

    @Test
    fun coalescingCannotMoveProgressAcrossAStartedBoundaryOrAcrossPlaySessions() = runTest(dispatcher) {
        val release = CompletableDeferred<Unit>()
        val calls = mutableListOf<String>()
        val api = object : EmbyApiStub() {
            override suspend fun reportPlaybackProgress(body: PlaybackProgressDto) {
                calls += "progress:${body.PlaySessionId}:${body.PositionTicks}"
                if (calls.size == 1) release.await()
            }
            override suspend fun reportPlaybackStarted(body: PlaybackProgressDto) { calls += "started:${body.PlaySessionId}" }
            override suspend fun reportPlaybackStopped(body: PlaybackProgressDto) { calls += "stopped:${body.PlaySessionId}" }
        }
        val reporter = repository(api).sessionReporter()
        launch(start = CoroutineStart.UNDISPATCHED) { reporter.reportProgress("movie", 1L, PlayMethod.DirectPlay, "old") }
        launch(start = CoroutineStart.UNDISPATCHED) { reporter.reportProgress("movie", 2L, PlayMethod.DirectPlay, "same") }
        launch(start = CoroutineStart.UNDISPATCHED) { reporter.reportStarted("movie", 3L, PlayMethod.DirectPlay, "same") }
        launch(start = CoroutineStart.UNDISPATCHED) { reporter.reportProgress("movie", 4L, PlayMethod.DirectPlay, "same") }
        launch(start = CoroutineStart.UNDISPATCHED) { reporter.reportProgress("movie", 5L, PlayMethod.DirectPlay, "other") }
        launch(start = CoroutineStart.UNDISPATCHED) { reporter.reportStopped("movie", 6L, PlayMethod.DirectPlay, "same") }
        runCurrent()

        release.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf("progress:old:10000", "progress:same:20000", "started:same", "progress:other:50000", "stopped:same"), calls)
    }

    @Test
    fun directReportWaitingForIoDoesNotUseANewAccount() = runTest(dispatcher) {
        val holder = activeHolder()
        val calls = mutableListOf<String>()
        val queuedIo = StandardTestDispatcher(testScheduler)
        val queuedDispatchers = object : DispatcherProvider {
            override val default = dispatcher
            override val main = dispatcher
            override val io = queuedIo
        }
        val repository = repository(reportingApi(calls), sessionHolder = holder, dispatcherProvider = queuedDispatchers)
        val report = launch(start = CoroutineStart.UNDISPATCHED) {
            repository.reportStopped("movie-1", 1_000, PlayMethod.DirectPlay, "session")
        }
        holder.update(holderSession("second-user"))
        runCurrent()
        report.join()
        assertTrue(calls.isEmpty())
    }

    private fun activeHolder() = SessionHolder().apply { update(holderSession("first-user")) }

    @Test
    fun aPinOwnedByAnotherAccountCannotReceiveTheCurrentAccountsSignedMediaUrl() = runTest(dispatcher) {
        val holder = activeHolder()
        val oldOwner = SessionHolder().apply {
            update(holderSession("other-account").copy(server = "https://old.example"))
        }
        val settings = FakeSettingsRepository(AppSettings(playbackMode = PlaybackMode.Auto,
            pinnedLineUrl = "https://old-cdn.example",
            pinnedLineName = "Old account line",
            pinnedLineAccountKey = oldOwner.playbackPrefsNamespace().orEmpty(),
        ))
        val api = StubPlaybackApi(info = PlaybackInfoDto(MediaSources = listOf(MediaSourceDto(
            SupportsDirectPlay = true,
            DirectStreamUrl = "/play/movie?api_key=current-account-token",
        ))))

        val plan = (repository(api, settings, sessionHolder = holder).plan("movie-1") as NovumResult.Success).value
        assertEquals("https://media.example/play/movie?api_key=current-account-token", plan.url)
    }

    @Test
    fun aPinOwnedByTheCurrentAccountStillSelectsItsCdn() = runTest(dispatcher) {
        val holder = activeHolder()
        val settings = FakeSettingsRepository(AppSettings(playbackMode = PlaybackMode.Auto,
            pinnedLineUrl = "https://current-cdn.example",
            pinnedLineAccountKey = holder.playbackPrefsNamespace().orEmpty(),
        ))
        val api = StubPlaybackApi(info = PlaybackInfoDto(MediaSources = listOf(MediaSourceDto(
            SupportsDirectPlay = true, DirectStreamUrl = "/play/movie?api_key=current-account-token",
        ))))

        val plan = (repository(api, settings, sessionHolder = holder).plan("movie-1") as NovumResult.Success).value
        assertEquals("https://current-cdn.example/play/movie?api_key=current-account-token", plan.url)
    }

    private fun holderSession(user: String) = Session("https://media.example", "$user-token", user, user, "Fixture", "device")

    private fun reportingApi(calls: MutableList<String>) = object : EmbyApiStub() {
        override suspend fun reportPlaybackStarted(body: PlaybackProgressDto) { calls += "started" }
        override suspend fun reportPlaybackProgress(body: PlaybackProgressDto) { calls += "progress" }
        override suspend fun reportPlaybackStopped(body: PlaybackProgressDto) { calls += "stopped" }
    }

    @Test
    fun fallbackEncodesItsSameOriginSessionToken() = runTest(dispatcher) {
        val plan = (repository(
            StubPlaybackApi(error = IOException("Fixture request failed")),
            token = "fixture+token&value",
        ).plan("movie-1") as NovumResult.Success).value

        assertEquals(
            "https://smart.uhdnow.com/Videos/movie-1/stream?Static=true&api_key=fixture%2Btoken%26value",
            plan.url,
        )
    }

    private fun repository(
        api: EmbyApi,
        settings: SettingsRepository = FakeSettingsRepository(AppSettings(playbackMode = PlaybackMode.Auto)),
        capability: FakeCapabilityProvider = FakeCapabilityProvider(),
        server: String = "https://smart.uhdnow.com",
        token: String = "token",
        sessionHolder: SessionHolder? = null,
        dispatcherProvider: DispatcherProvider = dispatchers,
        playbackSync: PlaybackProgressSync? = null,
        playbackPrefs: ItemPlaybackPrefsStore? = null,
    ): DefaultPlaybackRepository {
        val holder = sessionHolder ?: SessionHolder().apply {
            update(
                Session(
                    server = server,
                    token = token,
                    userId = "uid-1",
                    userName = "chic",
                    serverName = "UHD",
                    deviceId = "device-1",
                ),
            )
        }
        val provider = FixedPlaybackProvider(api)
        return DefaultPlaybackRepository(
            clients = provider,
            sessionHolder = holder,
            settings = settings,
            capability = capability,
            dispatchers = dispatcherProvider,
            logger = NoopLogger,
            lineProbe = LevelProbeForTest(provider, holder),
            strings = FakeMediaStrings,
            playbackSync = playbackSync ?: PlaybackProgressSync(holder),
            playbackPrefs = playbackPrefs,
        )
    }
}

/** 固定 API 提供者。 */
private class FixedPlaybackProvider(private val api: EmbyApi) : EmbyApiProvider {
    override fun api(baseUrl: String): EmbyApi = api
}

/** 可配置返回值的播放信息桩。 */
private class StubPlaybackApi(
    private val info: PlaybackInfoDto = PlaybackInfoDto(),
    private val error: Throwable? = null,
) : EmbyApiStub() {

    val requests = mutableListOf<PlaybackInfoRequestDto>()

    override suspend fun playbackInfo(
        itemId: String,
        userId: String,
        body: PlaybackInfoRequestDto,
    ): PlaybackInfoDto {
        requests += body
        error?.let { throw it }
        return info
    }
}

/** 测试用静默日志。 */
private object NoopLogger : NovumLogger {
    override val isEnabled: Boolean = false
    override fun d(tag: String, message: String) = Unit
    override fun w(tag: String, message: String, throwable: Throwable?) = Unit
    override fun e(tag: String, message: String, throwable: Throwable?) = Unit
}

/**
 * 测试用线路探测：桩 API 的 serverDomains 会抛异常，LineProbe 直接退化为单线路，
 * 不发起任何真实网络测速。
 */
private fun LevelProbeForTest(
    provider: com.novum.tv.data.remote.emby.EmbyApiProvider,
    holder: SessionHolder,
) = com.novum.tv.data.line.LineProbe(provider, holder, NoopLogger)
