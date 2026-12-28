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
import com.novum.tv.model.preferredVersion
import com.novum.tv.testing.FakeCapabilityProvider
import com.novum.tv.testing.EmbyApiStub
import com.novum.tv.testing.FakeMediaStrings
import com.novum.tv.testing.FakeSettingsRepository
import com.novum.tv.data.settings.AppSettings
import com.novum.tv.data.settings.SettingsRepository
import com.novum.tv.data.remote.emby.PlaybackProgressDto
import java.io.IOException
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
import okhttp3.HttpUrl.Companion.toHttpUrl

/**
 * 播放仓储测试：地址选择策略、轨映射、异常兜底、未登录短路。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DefaultPlaybackRepositoryTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun rejectsAnHlsEncoderUrlAndUsesStaticDirectStream() = runTest(dispatcher) {
        val api = StubPlaybackApi(info = PlaybackInfoDto(MediaSources = listOf(MediaSourceDto(
            Id = "chosen", SupportsDirectPlay = true, DirectStreamUrl = "/server/master.m3u8",
        ))))
        val plan = (repository(api, FakeSettingsRepository(AppSettings())).plan("movie") as NovumResult.Success).value
        val request = api.requests.single()
        assertEquals(true, request.EnableDirectPlay)
        assertEquals(true, request.EnableDirectStream)
        assertEquals(false, request.EnableTranscoding)
        assertEquals(true, request.IsPlayback)
        assertEquals(PlayMethod.DirectPlay, plan.method)
        assertTrue(plan.url.contains("/Videos/movie/stream?Static=true"))
        assertEquals("chosen", plan.mediaSourceId)
    }
    @Test
    fun playbackInfoCancellationIsPropagatedWithoutStaticFallback() = runTest(dispatcher) {
        val api = StubPlaybackApi(error = CancellationException("screen disposed"))
        val failure = runCatching { repository(api).plan("movie") }.exceptionOrNull()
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
        assertEquals("Dolby Vision P5", plan.videoSpec?.hdr)
        assertEquals(1, api.requests.size)
        assertEquals(false, api.requests.single().EnableTranscoding)
        assertTrue(!source.copy(MediaStreams = listOf(MediaStreamDto(Type = "Video", CodecTag = "dvhe.08.06"))).isDolbyVisionProfile5())
    }

    @Test
    fun mapsOnlyServerConfirmedDolbyVisionProfilesAndKeepsOrdinaryHdrAndSdr() = runTest(dispatcher) {
        val video = MediaStreamDto(Type = "Video", Codec = "hevc")
        val cases = listOf(
            video.copy(DvProfile = 5) to "Dolby Vision P5",
            video.copy(DvProfile = 8, CodecTag = "dvhe.05.06") to "Dolby Vision P8",
            video.copy(CodecTag = "dvh1.08.05") to "Dolby Vision P8",
            video.copy(Profile = "Dolby Vision Profile 5") to "Dolby Vision P5",
            video.copy(VideoRangeType = "Dolby_Vision_P5") to "Dolby Vision P5",
            video.copy(VideoRangeType = "DOVI", Profile = "5") to "Dolby Vision P5",
            video.copy(VideoRangeType = "DOVIWithHDR10", Profile = "Main 10") to "Dolby Vision",
            video.copy(VideoRange = "Dolby Vision") to "Dolby Vision",
            video.copy(VideoRangeType = "HDR10+", VideoRange = "HDR") to "HDR10+",
            video.copy(VideoRangeType = "HLG") to "HLG",
            video.copy(VideoRange = "SDR", Profile = "Profile 5") to null,
            video.copy(VideoRange = "SDR", DvProfile = 0) to null,
        )
        for ((stream, expectedHdr) in cases) {
            val source = MediaSourceDto(Id = "src", MediaStreams = listOf(stream))
            val api = StubPlaybackApi(info = PlaybackInfoDto(MediaSources = listOf(source)))
            val plan = (repository(api).plan("movie") as NovumResult.Success).value
            assertEquals(stream.toString(), expectedHdr, plan.videoSpec?.hdr)
            assertEquals(stream.toString(), expectedHdr == "Dolby Vision P5", plan.dolbyVisionWarning)
        }
    }

    @Test
    fun externalAssSsaAndSrtRemainLocalSubtitleSources() = runTest(dispatcher) {
        val source = MediaSourceDto(
            Id = "subtitles", SupportsDirectPlay = true, DirectStreamUrl = "/direct",
            MediaStreams = listOf(
                MediaStreamDto(Type = "Subtitle", Index = 3, Codec = "ass", IsExternal = true, DeliveryUrl = "/sub/3.ass"),
                MediaStreamDto(Type = "Subtitle", Index = 4, Codec = "ssa", IsExternal = true, DeliveryUrl = "/sub/4.ssa"),
                MediaStreamDto(Type = "Subtitle", Index = 5, Codec = "srt", IsExternal = true, DeliveryUrl = "/sub/5.srt"),
            ),
        )
        val api = StubPlaybackApi(info = PlaybackInfoDto(MediaSources = listOf(source)))
        val plan = (repository(api).plan("movie") as NovumResult.Success).value

        assertEquals(PlayMethod.DirectPlay, plan.method)
        assertEquals(listOf(3, 4, 5), plan.subtitleTracks.map { it.index })
        assertEquals(3, plan.subtitles.size)
        assertTrue(plan.subtitles.all { it.url.startsWith("https://smart.uhdnow.com/sub/") })
        assertEquals(false, api.requests.single().EnableTranscoding)
    }
    @Test
    fun localAssSubtitleIsAttachedToTheSelectedMediaSource() = runTest(dispatcher) {
        val api = StubPlaybackApi(info = PlaybackInfoDto(MediaSources = listOf(assSource())))
        val plan = (repository(api).plan("movie", startPositionMs = 56_000L) as NovumResult.Success).value

        assertEquals(PlayMethod.DirectPlay, plan.method)
        assertEquals(56_000L, plan.startPositionMs)
        assertEquals(1, api.requests.size)
        assertEquals("source-ass", plan.mediaSourceId)
        assertEquals(3, plan.subtitleTracks.single().index)
        assertEquals("https://smart.uhdnow.com/subtitles/3.ass", plan.subtitles.single().url)
    }
    @Test
    fun directPlanKeepsTheResolvedVersionAndSubtitleTrackMetadata() = runTest(dispatcher) {
        val api = StubPlaybackApi(info = PlaybackInfoDto(MediaSources = listOf(subtitleSource())))
        val plan = (repository(api).plan("movie") as NovumResult.Success).value
        val request = api.requests.single()

        assertEquals(0L, request.StartTimeTicks)
        assertEquals(true, request.EnableDirectPlay)
        assertEquals(true, request.EnableDirectStream)
        assertEquals(false, request.EnableTranscoding)
        assertEquals(true, request.IsPlayback)
        assertEquals("source-4k", plan.mediaSourceId)
        assertEquals(listOf(3, 7), plan.subtitleTracks.map { it.index })
    }
    @Test
    fun resumePositionIsPassedToPlaybackInfoWithoutEnablingTranscoding() = runTest(dispatcher) {
        val api = StubPlaybackApi(info = PlaybackInfoDto(MediaSources = listOf(subtitleSource())))
        val plan = (repository(api).plan("movie", startPositionMs = 60_000L) as NovumResult.Success).value
        val request = api.requests.single()

        assertEquals(60_000L, plan.startPositionMs)
        assertEquals(PlayMethod.DirectPlay, plan.method)
        assertEquals(600_000_000L, request.StartTimeTicks)
        assertEquals(true, request.EnableDirectPlay)
        assertEquals(true, request.EnableDirectStream)
        assertEquals(false, request.EnableTranscoding)
        assertEquals(true, request.IsPlayback)
    }
    @Test
    fun resumeKeepsAnAbsoluteSignedDirectUrlUnchanged() = runTest(dispatcher) {
        val signedUrl = "https://cdn.example/provider/movie.mkv?signature=fixture&expires=123"
        val api = StubPlaybackApi(info = PlaybackInfoDto(MediaSources = listOf(MediaSourceDto(
            Id = "source", SupportsDirectPlay = true, DirectStreamUrl = signedUrl,
        ))))
        val plan = (repository(api).plan("movie", startPositionMs = 60_000L) as NovumResult.Success).value

        assertEquals(signedUrl, plan.url)
        assertEquals(PlayMethod.DirectPlay, plan.method)
        assertEquals(60_000L, plan.startPositionMs)
        assertEquals(false, api.requests.single().EnableTranscoding)
    }
    @Test
    fun localSubtitleCatalogDoesNotInventIndicesForUnidentifiedTracks() = runTest(dispatcher) {
        val source = subtitleSource().copy(MediaStreams = listOf(
            MediaStreamDto(Type = "Subtitle", Index = null, DisplayTitle = "Missing index"),
            MediaStreamDto(Type = "Subtitle", Index = -1, DisplayTitle = "Invalid index"),
            MediaStreamDto(Type = "Subtitle", Index = 7, DisplayTitle = "Identified subtitle"),
        ))
        val plan = (repository(StubPlaybackApi(info = PlaybackInfoDto(MediaSources = listOf(source))))
            .plan("movie") as NovumResult.Success).value
        assertEquals(listOf(7), plan.subtitleTracks.map { it.index })
    }
    private fun assSource() = MediaSourceDto(
        Id = "source-ass", SupportsDirectPlay = true, DirectStreamUrl = "/provider/direct",
        MediaStreams = listOf(MediaStreamDto(
            Type = "Subtitle", Index = 3, Codec = "ass", Language = "zh-Hans", IsDefault = true,
            IsExternal = true, DisplayTitle = "ASS 简体", DeliveryUrl = "/subtitles/3.ass",
        )),
        DefaultSubtitleStreamIndex = 3,
    )

    private fun subtitleSource() = MediaSourceDto(
        Id = "source-4k", SupportsDirectPlay = true,
        DirectStreamUrl = "/provider/movie?api_key=fixture",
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
    fun dolbyStrategyUsesVideoMetadataAndRespectsAnExplicitSource() = runTest(dispatcher) {
        val video = MediaStreamDto(Type = "Video", Codec = "hevc")
        val first = MediaSourceDto(Id = "hdr", MediaStreams = listOf(
            video.copy(VideoRangeType = "HDR10"), MediaStreamDto(Type = "Audio", Profile = "Dolby Atmos"),
        ))
        suspend fun selected(stream: MediaStreamDto, strategy: String = "dolby", requested: String? = null): String? {
            val other = MediaSourceDto(Id = "second", MediaStreams = listOf(stream))
            val sources = listOf(first, other)
            val api = StubPlaybackApi(info = PlaybackInfoDto(MediaSources = sources))
            val settings = FakeSettingsRepository(AppSettings(versionStrategy = strategy))
            val plan = (repository(api, settings).plan("movie", mediaSourceId = requested) as NovumResult.Success).value
            val detail = ItemDto(Id = "movie", MediaSources = sources).toDetail("https://server.example", "movie", FakeMediaStrings)
            assertEquals(plan.mediaSourceId, detail.versions.preferredVersion(strategy, requested)?.sourceId)
            return plan.mediaSourceId
        }
        for (stream in listOf(
            video.copy(VideoRangeType = "DOVIWithHDR10"), video.copy(VideoRange = "DOVI"),
            video.copy(DvProfile = 8), video.copy(CodecTag = "dvhe.08.05"), video.copy(Profile = "Dolby Vision Profile 5"),
        )) {
            assertEquals(stream.toString(), "second", selected(stream))
        }
        assertEquals("hdr", selected(video.copy(VideoRangeType = "Dolby Audio")))
        assertEquals("hdr", selected(video.copy(VideoRange = "DVD")))
        assertEquals("hdr", selected(video.copy(DvProfile = 8), requested = "hdr"))
        assertEquals("hdr", selected(video.copy(DvProfile = 8), strategy = "hdr"))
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
        val settings = FakeSettingsRepository(AppSettings(versionStrategy = "bitrate"))
        suspend fun selected(vararg sources: MediaSourceDto): PlaybackPlan {
            val plan = (repository(StubPlaybackApi(info = PlaybackInfoDto(MediaSources = sources.toList())), settings)
                .plan("movie-1") as NovumResult.Success).value
            val detail = ItemDto(Id = "movie-1", MediaSources = sources.toList())
                .toDetail("https://server.example", "movie-1", FakeMediaStrings)
            assertEquals(plan.mediaSourceId, detail.versions.preferredVersion("bitrate", null)?.sourceId)
            return plan
        }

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
        val settings = FakeSettingsRepository(AppSettings(versionStrategy = "bitrate"))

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
    fun fallsBackToStaticDirectStreamWhenTheSourceHasNoDirectUrl() = runTest(dispatcher) {
        val api = StubPlaybackApi(
            info = PlaybackInfoDto(
                MediaSources = listOf(
                    MediaSourceDto(
                        Id = "src-2",
                        SupportsDirectPlay = false,
                    ),
                ),
            ),
        )

        val plan = (repository(api).plan("movie-1") as NovumResult.Success).value

        assertTrue(plan.url.contains("/Videos/movie-1/stream?Static=true"))
        assertEquals(PlayMethod.DirectPlay, plan.method)
        assertEquals(false, api.requests.single().EnableTranscoding)
    }

    @Test
    fun directPlanMapsVideoSpecWithoutAnEncodedFallback() = runTest(dispatcher) {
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
        assertEquals("3840×2160", plan.videoSpec?.resolution)
        assertEquals("HDR", plan.videoSpec?.hdr)
        assertEquals(6, plan.videoSpec?.audioChannels)
    }

    @Test
    fun unavailableDirectUrlUsesStaticDirectStream() = runTest(dispatcher) {
        val api = StubPlaybackApi(
            info = PlaybackInfoDto(
                MediaSources = listOf(
                    MediaSourceDto(
                        Id = "src-2",
                        SupportsDirectPlay = false,
                    ),
                ),
            ),
        )

        val plan = (repository(api).plan("movie-1") as NovumResult.Success).value

        assertEquals(PlayMethod.DirectPlay, plan.method)
        assertTrue(plan.url.contains("/Videos/movie-1/stream?Static=true"))
    }

    @Test
    fun reportsDirectPlayWhenBothServerUrlsAreMissing() = runTest(dispatcher) {
        // 没有服务器直连地址时使用 Emby 静态直连流。
        val api = StubPlaybackApi(
            info = PlaybackInfoDto(
                MediaSources = listOf(MediaSourceDto(Id = "src-bare", Container = "mkv")),
            ),
        )

        val plan = (repository(api).plan("movie-1") as NovumResult.Success).value

        assertEquals(PlayMethod.DirectPlay, plan.method)
        assertTrue("应回落静态流地址", plan.url.endsWith("/Videos/movie-1/stream?Static=true&api_key=token&MediaSourceId=src-bare"))
    }

    @Test
    fun synthesizedStaticStreamsKeepTheSelectedVersionAcrossResolutionBranches() = runTest(dispatcher) {
        val default = MediaSourceDto(Id = "default", SupportsDirectPlay = true, DirectStreamUrl = "/default")
        val selected = MediaSourceDto(Id = "selected +&version", SupportsDirectPlay = true)
        val api = StubPlaybackApi(info = PlaybackInfoDto(MediaSources = listOf(default, selected)))
        val plan = (repository(api).plan("movie-1", mediaSourceId = selected.Id) as NovumResult.Success).value
        assertEquals(selected.Id, plan.mediaSourceId)
        assertEquals(
            "https://smart.uhdnow.com/Videos/movie-1/stream?Static=true&api_key=token&MediaSourceId=selected%20%2B%26version",
            plan.url,
        )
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
        val settings = FakeSettingsRepository(AppSettings(pinnedLineUrl = "https://selected-cdn.example/emby",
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
        val settings = FakeSettingsRepository(AppSettings(pinnedLineUrl = "https://selected-cdn.example",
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
                emit(AppSettings())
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
    fun catalogReadsBypassQueuedPlaybackWritesButWatchStateReadsWaitForTheFinalPosition() = runTest(dispatcher) {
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
        val seasons = async { media.seasons("series") }
        val filtered = async { media.items(null, 0, 10, filters = "IsPlayed") }
        val sorted = async { media.items(null, 0, 10, sortBy = "DatePlayed") }
        val catalog = async {
            assertTrue(media.libraries() is NovumResult.Success)
            assertTrue(media.items(null, 0, 10, filters = "IsFavorite") is NovumResult.Success)
            assertTrue(media.items(null, 0, 10, sortBy = "SortName", searchTerm = "movie") is NovumResult.Success)
            assertTrue(media.personWorks("person") is NovumResult.Success)
            assertTrue(media.seasonCast("series", "season") is NovumResult.Success)
        }
        runCurrent()
        assertEquals(listOf("progress-start"), calls)
        assertTrue(catalog.isCompleted)
        catalog.await()
        assertTrue(listOf(detail, seasons, filtered, sorted).none { it.isCompleted })

        releaseProgress.complete(Unit)
        advanceUntilIdle()

        progress.join()
        stop.join()
        assertEquals(listOf("progress-start", "progress-end", "stopped", "detail"), calls)
        assertEquals(7_000L, (detail.await() as NovumResult.Success).value.resumePositionMs)
        assertTrue(seasons.await() is NovumResult.Success)
        assertTrue(filtered.await() is NovumResult.Success)
        assertTrue(sorted.await() is NovumResult.Success)
    }

    @Test
    fun pausedStateAndSeekPositionAreSentWithoutWaitingForAnotherPlayingTick() = runTest(dispatcher) {
        var reported: PlaybackProgressDto? = null
        val api = object : EmbyApiStub() {
            override suspend fun reportPlaybackProgress(body: PlaybackProgressDto) { reported = body }
        }
        repository(api).sessionReporter().reportState("movie", 41_000, PlayMethod.DirectStream, "session", isPaused = true)
        assertEquals(410_000_000L, reported?.PositionTicks)
        assertEquals(true, reported?.IsPaused)
        assertEquals("session", reported?.PlaySessionId)
        assertEquals("DirectStream", reported?.PlayMethod)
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
        val settings = FakeSettingsRepository(AppSettings(pinnedLineUrl = "https://old-cdn.example",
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
        val settings = FakeSettingsRepository(AppSettings(pinnedLineUrl = "https://current-cdn.example",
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
        settings: SettingsRepository = FakeSettingsRepository(AppSettings()),
        capability: FakeCapabilityProvider = FakeCapabilityProvider(),
        server: String = "https://smart.uhdnow.com",
        token: String = "token",
        sessionHolder: SessionHolder? = null,
        dispatcherProvider: DispatcherProvider = dispatchers,
        playbackSync: PlaybackProgressSync? = null,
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
