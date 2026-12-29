package com.novum.tv.ui.screen.player

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import com.novum.tv.core.player.PlayerEngineFactory
import com.novum.tv.core.player.PlaybackHttpClient
import com.novum.tv.core.player.Http2RecoveryDataSource
import com.novum.tv.core.player.ParallelRangeDataSource
import com.novum.tv.core.player.memoryAwareLoadControl
import com.novum.tv.core.player.OffloadRenderersFactory
import com.novum.tv.core.player.LibassSession
import com.novum.tv.core.designsystem.R
import com.novum.tv.core.cast.CastSession
import com.novum.tv.core.cast.CastTransportState
import com.novum.tv.core.state.UiState
import com.novum.tv.data.remote.emby.EmbyClientFactory
import com.novum.tv.data.remote.emby.addCleartextOriginGuard
import com.novum.tv.data.remote.emby.addEmbySessionAuthentication
import com.novum.tv.data.remote.emby.PlanMediaUrlReuse
import com.novum.tv.data.remote.emby.addPlanMediaUrlReuse
import com.novum.tv.feature.player.BuildConfig
import com.novum.tv.ui.common.userMessage
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/**
 * 播放页入口：准备播放器实例、拉取播放计划、渲染播放舞台。
 *
 * 播放器实例由界面持有而不是 ViewModel：它强绑定 Surface 与音频焦点
 * 放进 ViewModel 会在页面销毁后继续持有解码器，属于典型泄漏。
 *
 * @param onBack 退出播放。
 * @param onOpenEpisode 换集（下一集浮钮/抽屉选集/自动连播）；第二参数为本次播放版本
 *   （null = 按画质策略/服务端默认），第三参数为本集是否已播完（收尾上报用）；
 *   替换当前播放页避免回退栈堆积。
 * @param viewModel 播放页 ViewModel。
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun PlayerScreen(
    onBack: () -> Unit,
    onOpenEpisode: (itemId: String, mediaSourceId: String?, finished: Boolean) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: PlayerViewModel = hiltViewModel(),
    watchPartyViewModel: WatchPartyViewModel = hiltViewModel(),
    externalCastSession: CastSession? = null,
    onCastProgress: (CastSession, Long, Long?, Boolean) -> Unit = { _, _, _, _ -> },
    onCastError: (String, Long) -> Unit = { _, _ -> },
    onRetryCast: (String) -> Unit = {},
    onStopCast: (String) -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val currentCast by rememberUpdatedState(externalCastSession)
    LaunchedEffect(viewModel, externalCastSession?.id, externalCastSession?.retryRevision) {
        externalCastSession?.let(viewModel::bindExternalCast)
    }
    // 本地设置就绪即可在等待网络计划时预热，避免按默认直通/缓冲配置构建后立即重建。
    if (!state.outputReady && !viewModel.isExternalCast) {
        BackHandler(onBack = onBack)
        Box(modifier.fillMaxSize().background(Color.Black)) {
            BufferingIndicator(visible = true, modifier = Modifier.align(Alignment.Center))
        }
        return
    }
    val party by watchPartyViewModel.state.collectAsStateWithLifecycle()
    // 音画同步微调：音频/字幕延迟毫秒（正=推迟），会话级
    var audioDelayMs by remember { mutableLongStateOf(0L) }
    var subtitleDelayMs by remember { mutableLongStateOf(0L) }
    val context = LocalContext.current
    val playbackView = LocalView.current
    val unsupportedDvNotice = stringResource(R.string.player_dv5_unsupported)
    val ffmpegVideoNotice = stringResource(R.string.player_try_ffmpeg_video)
    val pcmNotice = stringResource(R.string.player_try_pcm_audio)
    val lifecycleOwner = LocalLifecycleOwner.current
    val checkpoints = remember(viewModel) { PlaybackCheckpoints() }
    val continuity = remember(viewModel) { PlaybackContinuity(viewModel.resumeWhenReady) }
    val trackContinuity = remember(viewModel) { EngineTrackContinuity() }
    val markerSkipState = remember(viewModel) { PlayerMarkerAutoSkip() }
    val softwareVideo = remember(viewModel) { SoftwareVideoRecovery() }
    val preferSoftwareVideo = softwareVideo.prefersSoftware(state.data)
    val audioRecovery = remember(viewModel) { PassthroughRecovery() }
    val usePassthrough = state.audioPassthrough && !audioRecovery.prefersPcm(state.data)
    // Manual retry must also replace a failed player when the output settings stay the same.
    var failureRetryGeneration by remember(viewModel) { mutableIntStateOf(0) }
    // 播放数据与字幕都必须走和 API 相同的网络出口：
    // 网关按 UA / 来源站校验，ExoPlayer 默认栈会拿到 403，表现就是「字幕轨选中却没字」。
    // 带宽计（缓冲时显示网速）：注入自建实例才能读到估计值
    // （ExoPlayer.Builder 默认内部建的不外露）；Stage 轮询 bitrateEstimate 展示
    val bandwidthMeter = remember { DefaultBandwidthMeter.Builder(context).build() }
    val networkSpeed = remember { NetworkSpeedMeter() }
    val mediaRoute = remember(viewModel.sessionHolder) { PlanMediaUrlReuse(viewModel.sessionHolder) }
    val activeBufferPlan = remember(viewModel) { AtomicReference<com.novum.tv.model.PlaybackPlan?>(null) }
    // AudioSink 的直通能力只在构造时声明；用户切换直通也必须换成对应的新实例。
    val playback = remember(state.offloadCapable, usePassthrough, bandwidthMeter, mediaRoute,
        preferSoftwareVideo, state.playbackSettings.parallelBuffering,
        failureRetryGeneration) {
        val mediaHttp = PlaybackHttpClient {
            connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .addInterceptor { chain ->
                chain.proceed(
                    chain.request().newBuilder()
                        .header("User-Agent", EmbyClientFactory.BROWSER_USER_AGENT)
                        .build(),
                )
            }
            // PlaybackInfo URLs may omit api_key; authenticate only requests to the
            // active Emby origin and strip credentials on cross-origin redirects.
            .addEmbySessionAuthentication(viewModel.sessionHolder,
                uhdDeliveryOrigin = { activeBufferPlan.get()?.authorizationOrigin },
                uhdAccountNamespace = { activeBufferPlan.get()?.accountNamespace },
                skipAuthentication = { viewModel.isExternalCast })
            .addCleartextOriginGuard(viewModel.sessionHolder, allowExternalMedia = { viewModel.isExternalCast })
            .addPlanMediaUrlReuse(mediaRoute)
        }
        val httpFactory = ParallelRangeDataSource.Factory(
            upstreamFactory = Http2RecoveryDataSource.Factory(mediaHttp.client),
            enabled = state.playbackSettings.parallelBuffering,
            shouldParallelize = { uri ->
                val active = activeBufferPlan.get()
                active?.accountNamespace != null &&
                    active.accountNamespace == viewModel.sessionHolder.capture().playbackPrefsNamespace() &&
                    canParallelBuffer(active, uri.toString())
            },
        )
        val dataSourceFactory = DefaultDataSource.Factory(context, httpFactory)
            .setTransferListener(networkSpeed)
        val builder = ExoPlayer.Builder(context)
            .setLoadControl(memoryAwareLoadControl(context))
            .setBandwidthMeter(bandwidthMeter)
        // 保留现有音频 offload/直通和默认 MediaCodec 视频解码器。
        val videoOutput = RenderedVideoFormat()
        val renderers = OffloadRenderersFactory(
            context = context,
            offloadCapable = state.offloadCapable,
            passthrough = usePassthrough,
            preferSoftwareVideo = preferSoftwareVideo,
            onVideoCodecConfigured = videoOutput::onDecoderConfigured,
            audioDelayMs = { audioDelayMs },
        )
        val subtitles = LibassSession.createIfAvailable()
        continuity.prepareReplacement { previous ->
            if (previous.activePlaybackPlan() != null) trackContinuity.capture(previous)
        }
        val engine = PlayerEngineFactory.create(
            mediaHttp = mediaHttp,
            createMedia3 = {
                (subtitles?.buildPlayer(builder, dataSourceFactory, renderers)
                    ?: builder.setRenderersFactory(renderers)
                        .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory)).build()).apply {
                    setAudioAttributes(
                        AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true,
                    )
                    renderers.configureAudioOffload(this)
                    videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT
                    disableFrameRateRequests(this)
                }
            },
        )
        continuity.replace(engine.player)
        engine to videoOutput
    }
    val engine = playback.first
    val player = engine.player

    DisposableEffect(player, lifecycleOwner, playbackView) {
        val removeObserver = observePlayerLifecycle(player, lifecycleOwner.lifecycle,
            resumeAutomatically = !viewModel.isExternalCast) { intent ->
            continuity.onPlaybackIntent(player, intent)
        }
        val releaseScreenOn = observePlayerKeepScreenOn(player, lifecycleOwner.lifecycle, playbackView)
        onDispose {
            mediaRoute.clear()
            activeBufferPlan.set(null)
            removeObserver()
            releaseScreenOn()
        }
    }
    // release 跟随 player 身份：remember key 变化重建播放器时旧实例先释放（不泄漏 Surface）
    DisposableEffect(player) {
        checkpoints.attach(player)
        // Observe the replacement sink too, so PCM progress can be confirmed after an automatic retry.
        val audioPlayer = (player as? ExoPlayer)?.takeIf { state.audioPassthrough && !viewModel.isExternalCast }
        audioPlayer?.addAnalyticsListener(audioRecovery)
        onDispose {
            audioPlayer?.removeAnalyticsListener(audioRecovery)
            checkpoints.detach(player)
            continuity.detach(player)
            engine.release()
        }
    }
    // Error/Loading remove Stage. Disposal is the final guard for navigation paths
    // that never invoke a Stage callback; explicit exits and disposal share one budget.
    DisposableEffect(viewModel) {
        viewModel.onScreenAttached()
        onDispose {
            checkpoints.captureActive()?.let { checkpoint ->
                viewModel.onScreenDetached(checkpoint.positionMs, continuity.playWhenReady)
            }
        }
    }

    // 字幕/音轨语言偏好（详情页默认偏好 → 设置 → 起播生效）。
    // ExoPlayer 原生语言匹配（Emby Language 为 ISO 639-2，与偏好同口径）
    // 播放中手动切轨仍走 TrackSelectionOverride，二者不冲突。
    // zhdual（中英双语）无 ISO 码：语言匹配跳过，改由 onTracksChanged 按轨
    // 双语字幕按标题匹配；偏好变更时清除旧轨道选择。
    // 防止上一档的钉选压住新语言匹配。
    val subtitleLanguagePref by rememberUpdatedState(state.preferredSubtitleLanguage)
    val engineLanguagePreferences = remember(player) { EngineLanguagePreferences() }
    LaunchedEffect(player, state.preferredAudioLanguage, state.preferredSubtitleLanguage) {
        engineLanguagePreferences.apply(player, state.preferredAudioLanguage, state.preferredSubtitleLanguage)
    }

    // 视频宽高比：来自轨道格式（带旋转修正），决定画面呈现尺寸；未知时回落满屏
    var videoAspectRatio by remember { mutableStateOf<Float?>(null) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                networkSpeed.reset()
                val activePlan = mediaItem?.localConfiguration?.tag as? com.novum.tv.model.PlaybackPlan
                activeBufferPlan.set(activePlan)
                if (activePlan != null && activePlan.accountNamespace != null &&
                    activePlan.accountNamespace == viewModel.sessionHolder.capture().playbackPrefsNamespace()
                ) mediaRoute.activate(activePlan, activePlan.url) else mediaRoute.clear()
            }

            // 比例同时用于 Surface 定型与字幕黑边定位（见 PlayerStage）。
            // 来源用 onVideoSizeChanged（解码器上报帧尺寸 + SAR/DAR），
            // onTracksChanged 的 format 可能还没带尺寸。
            override fun onTracksChanged(tracks: Tracks) {
                // 手动切轨后的回调可能早于下一帧重组，直接读取同步更新的恢复快照。
                val rememberedPrefs = viewModel.state.value.rememberedPrefs
                if (trackContinuity.restore(player)) return
                val textEnabled = applySubtitleEnabledState(
                    player, remembered = rememberedPrefs, enabledByDefault = viewModel.state.value.subtitlesEnabled,
                )
                // 条目记忆优先（手动改过的字幕/音轨起播即恢复），未命中回落语言偏好
                if (textEnabled) {
                    val subtitleRemembered = applyRememberedSubtitle(player, rememberedPrefs)
                    if (!subtitleRemembered) applySubtitleLanguagePreference(player, subtitleLanguagePref)
                }
                applyRememberedAudio(player, rememberedPrefs)
                if (!BuildConfig.DEBUG) return
                tracks.groups
                    .firstOrNull { it.type == C.TRACK_TYPE_VIDEO }
                    ?.getTrackFormat(0)
                    ?.let { format ->
                        android.util.Log.i(
                            VIDEO_LOG_TAG,
                            "tracks: w=${format.width} h=${format.height} " +
                                "par=${format.pixelWidthHeightRatio} rot=${format.rotationDegrees} " +
                                "codecs=${format.codecs} fps=${format.frameRate}",
                        )
                    }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                val width = videoSize.width.takeIf { it > 0 } ?: return
                val height = videoSize.height.takeIf { it > 0 } ?: return
                val displayWidth = width * videoSize.pixelWidthHeightRatio
                // Media3 applies rotation internally before publishing VideoSize.
                videoAspectRatio = (displayWidth / height).coerceIn(0.5f, 4f)
                // 调试构建记录画面尺寸，便于排查比例异常。
                if (BuildConfig.DEBUG) {
                    android.util.Log.i(
                        VIDEO_LOG_TAG,
                        "size=${videoSize.width}x${videoSize.height} " +
                            "par=${videoSize.pixelWidthHeightRatio} " +
                            "aspect=$videoAspectRatio",
                    )
                }
            }

        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }

    val plan = state.data
    // 房间变更也会走换版逻辑。只有本机房主刚刚确认的版本才属于个人选择。
    var requestedPartyVersion by remember(party.room?.id, party.isHost, plan?.mediaSourceId) { mutableStateOf<String?>(null) }
    if (!viewModel.isExternalCast) WatchPartyPlayback(
        repository = watchPartyViewModel.repository, player = player,
        itemId = viewModel.itemId, plan = plan,
        versionSwitching = state.changingStream, versionSwitchError = state.versionSwitchError,
        onOpenMedia = { id, asset -> onOpenEpisode(id, asset, false) },
        onChangeVersion = { asset -> viewModel.selectMediaVersion(asset,
            party.room?.positionMs ?: 0L, player.activePlaybackPlan(), rememberSelection = requestedPartyVersion == asset) },
    )
    val versionSwitchErrorText = state.versionSwitchError?.userMessage()
    LaunchedEffect(state.versionSwitchFailureCount) {
        if (versionSwitchErrorText != null) {
            android.widget.Toast.makeText(context, versionSwitchErrorText, android.widget.Toast.LENGTH_LONG).show()
        }
    }
    val subtitlesEnabled = state.subtitlesEnabled
    LaunchedEffect(plan) {
        if (plan?.dolbyVisionWarning == true) {
            android.widget.Toast.makeText(context, unsupportedDvNotice, android.widget.Toast.LENGTH_LONG).show()
        }
    }
    val failed = state.plan is UiState.Error
    LaunchedEffect(player, failed) {
        if (failed) {
            val checkpoint = checkpoints.capture(player)
            if (player.activePlaybackPlan() != null) {
                continuity.prepareReplacement(checkpoint?.positionMs, trackContinuity::capture)
            }
            player.stopFailedPlayback()
        }
    }

    val activity = context.findActivity()
    var appliedSeek by remember(player) { mutableLongStateOf(-1L) }

    LaunchedEffect(player, plan, subtitlesEnabled, state.playbackAttempt) {
        if (plan != null) {
            softwareVideo.onPlanApplied(plan)
            audioRecovery.onPlanApplied(plan)
            prepareTrackSelection(player, viewModel.state.value.rememberedPrefs, subtitlesEnabled)
            if (BuildConfig.DEBUG) {
                android.util.Log.d(CUE_LOG_TAG, "prepare: subs=${plan.subtitles.size} method=${plan.method}")
            }
            val targetPlan = continuity.playbackPlan(plan)
            val savedPosition = continuity.startPosition(targetPlan)
            val cast = externalCastSession
            val startPosition = if (cast != null && appliedSeek != cast.seekRevision) {
                appliedSeek = cast.seekRevision
                cast.positionMs
            } else savedPosition
            if (cast != null) player.playWhenReady = false
            activeBufferPlan.set(targetPlan)
            player.preparePlayback(targetPlan, subtitlesEnabled, startPosition)
            viewModel.onStarted(startPosition)
        }
    }
    // Apply commands to a prepared player. Never echo an old position over a pending seek.
    LaunchedEffect(player, lifecycleOwner, plan, state.playbackAttempt, subtitlesEnabled,
        externalCastSession?.id, externalCastSession?.commandRevision) {
        if (!viewModel.isExternalCast || plan == null || externalCastSession == null) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val source = currentCast ?: return@repeatOnLifecycle
            if (source.transportState == CastTransportState.ERROR) return@repeatOnLifecycle
            if (appliedSeek != source.seekRevision) {
                player.seekTo(source.positionMs)
                appliedSeek = source.seekRevision
            }
            player.playWhenReady = source.transportState == CastTransportState.PLAYING
            while (isActive) {
                delay(1_000L)
                if (player.currentMediaItem != null && player.playerError == null && player.playbackState != Player.STATE_ENDED) {
                    onCastProgress(source, player.currentPosition, player.duration.takeIf { it > 0L }, player.playWhenReady)
                }
            }
        }
    }
    // 播放中定时回写进度：5 秒一次，异常退出时最多丢 5 秒
    LaunchedEffect(player, plan) {
        if (plan == null) return@LaunchedEffect
        while (isActive) {
            delay(PROGRESS_REPORT_INTERVAL_MS)
            if (player.isPlaying) viewModel.onProgress(player.mediaPositionMs(), activePlan = player.activePlaybackPlan())
        }
    }
    // Pausing (including Home/background) and seeking must save immediately;
    // a paused player never reaches the periodic isPlaying branch above.
    DisposableEffect(player, viewModel) {
        fun reportPosition() {
            val activePlan = player.activePlaybackPlan() ?: return
            if (player.playbackState != Player.STATE_READY && player.playbackState != Player.STATE_BUFFERING) return
            viewModel.onProgress(player.mediaPositionMs(), isPaused = !player.playWhenReady, activePlan = activePlan)
        }
        val listener = object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = reportPosition()
            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK || reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT) {
                    reportPosition()
                }
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }

    /** User exits and mid-play episode changes use the stopped event and preserve position. */
    val reportStopped: () -> Unit = {
        checkpoints.capture(player)
        checkpoints.reportStopped(viewModel::onStopped)
    }
    /** Natural end, autoplay, or the end-of-episode button use the provider's finished event. */
    val reportFinished: () -> Unit = {
        checkpoints.capture(player)
        checkpoints.reportFinished(viewModel::onFinished)
    }
    val exitPlayback: () -> Unit = {
        reportStopped()
        if (viewModel.isExternalCast) externalCastSession?.id?.let(onStopCast) else onBack()
    }
    BackHandler(enabled = plan == null) {
        exitPlayback()
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            // 视频画布底：纯黑是播放语义（非皮肤令牌），OLED 下与全站底色一致
            .background(Color.Black),
    ) {
        when (val planState = state.plan) {
            // 起播阶段就是黑场 + 一个低透明度圆弧，不放骨架屏：
            // 播放页没有「列表结构」可占位，骨架反而像加载失败
            UiState.Loading -> BufferingIndicator(
                visible = true,
                modifier = Modifier.align(Alignment.Center),
            )

            is UiState.Error -> PlaybackFailureDialog(
                title = stringResource(R.string.player_error_title),
                message = planState.error.userMessage(),
                onRetry = {
                    val checkpoint = checkpoints.latest
                    if (checkpoint == null) viewModel.load()
                    else viewModel.retryPlayback(checkpoint.positionMs, checkpoint.plan, showLoading = true)
                    failureRetryGeneration++
                },
                onReturn = {
                    exitPlayback()
                },
            )

            else -> if (plan != null) {
                PlayerStage(
                    player = player,
                    playbackItemId = viewModel.itemId,
                    checkpoints = checkpoints,
                    videoOutput = playback.second,
                    watchPartyAvailable = !viewModel.isExternalCast && viewModel.sessionHolder.capture().serviceKind == com.novum.tv.data.session.ServiceKind.UhdNow,
                    watchPartyActive = !viewModel.isExternalCast && party.room != null,
                    timelineLocked = !viewModel.isExternalCast && party.room != null && (!party.isHost || !party.connected),
                    markerSkipState = markerSkipState,
                    engine = engine,
                    playbackSettings = state.playbackSettings,
                    onPlaybackSettingsChanged = { settings ->
                        val outgoing = player.activePlaybackPlan() ?: plan
                        viewModel.setPlaybackSettings(settings, player.mediaPositionMs(), outgoing) {
                            checkpoints.positionFor(outgoing)
                        }
                    },
                    passthroughRecovery = audioRecovery.takeIf { usePassthrough && !viewModel.isExternalCast },
                    onTryLocalFallback = { error, positionMs ->
                        val notice = when {
                            usePassthrough && !viewModel.isExternalCast && audioRecovery.tryFallback(plan, error) -> pcmNotice
                            softwareVideo.tryFallback(plan, error, (player as? ExoPlayer)?.videoFormat) -> ffmpegVideoNotice
                            else -> null
                        }
                        if (notice != null) {
                            continuity.prepareReplacement(positionMs, trackContinuity::capture)
                            android.widget.Toast.makeText(context, notice, android.widget.Toast.LENGTH_SHORT).show()
                        }
                        notice != null
                    },
                    audioDelayMs = audioDelayMs,
                    onAudioDelayChanged = { audioDelayMs = it },
                    subtitleDelayMs = subtitleDelayMs,
                    onSubtitleDelayChanged = { subtitleDelayMs = it },
                    onRememberTrack = { option, isText ->
                        trackContinuity.onManualSelection(player, isText)
                        // 「关闭字幕」走 disabled 位；具体轨记「标题+语言」
                        if (option.id == TEXT_OFF_ID) {
                            viewModel.rememberManualTrack(isText = true, label = "", language = null, disabled = true)
                        } else {
                            viewModel.rememberManualTrack(
                                isText,
                                option.label,
                                option.language,
                                rawLabel = option.rawLabel,
                                channels = option.channels,
                                formatId = option.formatId,
                            )
                        }
                    },
                    plan = plan,
                    videoAspectRatio = videoAspectRatio,
                    title = state.title,
                    logoUrl = state.logoUrl,
                    artworkUrl = state.artworkUrl,
                    episodeTitle = state.episodeTitle,
                    overview = state.overview,
                    subtitle = state.subtitle,
                    subtitleSize = state.subtitleSize,
                    onSubtitleSizeChanged = viewModel::setSubtitleSize,
                    subtitleWeight = state.subtitleWeight,
                    preferredSubtitleLanguage = state.preferredSubtitleLanguage,
                    onSubtitleWeightChanged = viewModel::setSubtitleWeight,
                    subtitleOffsetLevel = state.subtitleOffsetLevel,
                    onSubtitleOffsetLevelChanged = viewModel::setSubtitleOffsetLevel,
                    introEndMs = state.introEndMs,
                    outroStartMs = state.outroStartMs,
                    seekForwardStepSeconds = state.seekForwardStepSeconds,
                    seekBackStepSeconds = state.seekBackStepSeconds,
                    onSeekForwardStepSecondsChanged = viewModel::setSeekForwardStepSeconds,
                    onSeekBackStepSecondsChanged = viewModel::setSeekBackStepSeconds,
                    onSetIntroEndMarker = viewModel::setIntroEndMarker,
                    onSetOutroStartMarker = viewModel::setOutroStartMarker,
                    subtitlesEnabled = subtitlesEnabled,
                    nextEpisodeId = state.nextEpisodeId,
                    onOpenEpisode = { nextId, sourceId, finished ->
                        if (viewModel.isExternalCast) return@PlayerStage
                        if (party.room != null) {
                            if (party.isHost) watchPartyViewModel.switchItem(nextId, sourceId)
                            return@PlayerStage
                        }
                        // 片尾自动切集按自然完成上报；用户中途选集仍上报停止。
                        if (finished) reportFinished() else reportStopped()
                        onOpenEpisode(nextId, sourceId, finished)
                    },
                    episodes = state.episodes,
                    rememberedEpisodeVersions = state.rememberedEpisodeVersions,
                    onRememberEpisodeVersion = viewModel::rememberEpisodeVersion,
                    onLoadEpisodeVersionChoice = viewModel::loadEpisodeVersionChoice,
                    currentEpisodeId = state.currentEpisodeId,
                    versions = state.versions,
                    versionTitlePrefix = buildString {
                        append(state.title)
                        state.episodeTitle?.takeIf { it.isNotBlank() }?.let { append(" · ").append(it) }
                    },
                    selectedVersionId = plan.mediaSourceId,
                    onSelectVersion = { sourceId ->
                        if (viewModel.isExternalCast || viewModel.state.value.changingStream) return@PlayerStage
                        if (party.room != null) {
                            if (party.isHost) {
                                requestedPartyVersion = sourceId
                                watchPartyViewModel.switchAsset(sourceId, player.mediaPositionMs(), player.playbackParameters.speed, player.playWhenReady)
                            }
                        } else {
                            val outgoing = player.activePlaybackPlan() ?: plan
                            val position = checkpoints.positionFor(outgoing) ?: player.mediaPositionMs()
                            viewModel.selectMediaVersion(sourceId, position, outgoing) { checkpoints.positionFor(outgoing) }
                        }
                    },
                    versionSwitching = state.versionSwitching,
                    lineRetryPositionMs = state.lineRetryPositionMs,
                    onLineRetrySeek = { target ->
                        viewModel.seekDuringLineRetry(target).also { accepted ->
                            if (accepted) checkpoints.holdFailedPosition(player, target)
                        }
                    },
                    versionStrategy = state.versionStrategy,
                    onExit = {
                        exitPlayback()
                    },
                    onPlaybackCompleted = {
                        reportFinished()
                        if (viewModel.isExternalCast) externalCastSession?.id?.let(onStopCast) else onBack()
                    },
                    onPlaybackFinished = reportFinished,
                    onRetryPlayback = { position, active ->
                        checkpoints.holdFailedPosition(player, position)
                        viewModel.retryNextLine(position, active)
                    },
                    onRetryFailedPlayback = { position, active ->
                        if (externalCastSession != null) onRetryCast(externalCastSession.id)
                        else viewModel.retryPlayback(position, active, showLoading = true)
                        failureRetryGeneration++
                    },
                    playbackAttempt = state.playbackAttempt,
                    onPlaybackFailed = { checkpoint ->
                        externalCastSession?.let { onCastError(it.id, checkpoint.positionMs) }
                        checkpoints.save(checkpoint)
                        continuity.prepareReplacement(checkpoint.positionMs, trackContinuity::capture)
                    },
                    audioPassthrough = usePassthrough,
                    passthroughCapable = state.offloadCapable,
                    onSetPassthrough = { enabled ->
                        if (viewModel.state.value.changingStream) return@PlayerStage
                        // Re-enabling after a local fallback only needs a new sink. The global
                        // preference is already on, and the current stream is still valid.
                        audioRecovery.reset()
                        if (enabled != state.audioPassthrough) {
                            val outgoing = player.activePlaybackPlan() ?: plan
                            viewModel.setAudioPassthrough(enabled, player.mediaPositionMs()) {
                                checkpoints.positionFor(outgoing)
                            }
                        }
                    },
                    initialSpeed = state.playbackSpeed,
                    onSpeedChanged = { speed -> viewModel.setPlaybackSpeed(speed) },
                    bandwidthEstimate = networkSpeed::sampleBitsPerSecond,
                    networkSample = networkSpeed::sample,
                    displayModeText = { activity?.let(::currentDisplayModeText) },
                    autoPlayNext = state.autoPlayNext,
                    danmu = state.danmu,
                    danmuActions = if (viewModel.isExternalCast) null else rememberDanmuActions(viewModel),
                    danmuSearchPrefill = state.title,
                )
            }
        }
    }
}

/** 字幕日志标签。 */
internal const val CUE_LOG_TAG = "NovumPlayer"

/**
 * 打包弹幕操作回调束（组合期创建一次，随 ViewModel 生命周期复用）。
 *
 * @param viewModel 播放页 ViewModel，弹幕操作的实际执行者。
 */
@Composable
private fun rememberDanmuActions(viewModel: PlayerViewModel): DanmuActions = remember(viewModel) {
    DanmuActions(
        setEnabled = viewModel::setDanmuEnabled,
        updateConfig = viewModel::updateDanmuConfig,
        adjustOffset = viewModel::adjustDanmuOffset,
        resetOffset = viewModel::resetDanmuOffset,
        retry = viewModel::retryDanmu,
        searchAnime = viewModel::searchDanmuAnime,
        openAnime = viewModel::openDanmuAnime,
        selectEpisode = viewModel::selectDanmuEpisode,
        closeSearch = viewModel::closeDanmuSearch,
        dismissSearch = viewModel::dismissDanmuSearch,
        useAutoMatch = viewModel::useDanmuAutoMatch,
    )
}

/** 视频尺寸日志标签（画面比例排查用）。 */
private const val VIDEO_LOG_TAG = "NovumVideo"

/** 进度回写间隔。 */
private const val PROGRESS_REPORT_INTERVAL_MS = 5_000L

/** Compose commonly supplies a ContextThemeWrapper rather than the Activity itself. */
private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
