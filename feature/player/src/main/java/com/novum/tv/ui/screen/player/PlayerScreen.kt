package com.novum.tv.ui.screen.player

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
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
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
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
import com.novum.tv.core.player.CancelableOkHttpDataSourceFactory
import com.novum.tv.core.player.ParallelRangeDataSource
import com.novum.tv.core.player.PlayerEngineOptions
import com.novum.tv.core.player.memoryAwareLoadControl
import com.novum.tv.data.settings.PlayerEngineType
import com.novum.tv.data.settings.PlaybackMode
import com.novum.tv.core.player.OffloadRenderersFactory
import com.novum.tv.core.player.FfmpegVideoSupport
import com.novum.tv.core.player.LibassSession
import com.novum.tv.core.player.MpvDeviceCompatibility
import com.novum.tv.core.designsystem.R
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
import okhttp3.OkHttpClient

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
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // 音画同步微调：音频/字幕延迟毫秒（正=推迟），会话级
    var audioDelayMs by remember { mutableLongStateOf(0L) }
    var subtitleDelayMs by remember { mutableLongStateOf(0L) }
    val context = LocalContext.current
    val transcodeFallbackNotice = stringResource(R.string.player_transcode_unavailable_local)
    val unsupportedDvNotice = stringResource(R.string.player_dv5_unsupported)
    val localEngineNotice = stringResource(R.string.player_try_vlc)
    val ffmpegVideoNotice = stringResource(R.string.player_try_ffmpeg_video)
    val lifecycleOwner = LocalLifecycleOwner.current
    val checkpoints = remember(viewModel) { PlaybackCheckpoints() }
    val continuity = remember(viewModel) { PlaybackContinuity() }
    val trackContinuity = remember(viewModel) { EngineTrackContinuity() }
    val markerSkipState = remember(viewModel) { PlayerMarkerAutoSkip() }
    var sessionEngineOverride by remember(viewModel) { mutableStateOf<PlayerEngineType?>(null) }
    val localEnginesTried = remember(viewModel) { mutableSetOf<PlayerEngineType>() }
    var preferSoftwareVideo by remember(viewModel) { mutableStateOf(false) }
    var softwareVideoTried by remember(viewModel) { mutableStateOf(false) }
    // Only a deliberate retry after a final failure gets a fresh player. Automatic
    // network recovery retains its per-player retry budget.
    var failureRetryGeneration by remember(viewModel) { mutableIntStateOf(0) }
    val effectiveEngine = sessionEngineOverride ?: state.playbackSettings.playerEngine
    val mpvHighQuality = effectiveEngine == PlayerEngineType.Mpv && state.playbackSettings.mpvHighQuality
    // Keep the requested mode in settings/UI. A compatibility-induced effective-mode change
    // belongs in the player key below so HQ switches replace the decoder through continuity.
    val mpvDecodeMode = if (effectiveEngine == PlayerEngineType.Mpv) {
        MpvDeviceCompatibility.effectiveDecodeMode(
            requested = state.playbackSettings.mpvDecodeMode,
            highQuality = mpvHighQuality,
            model = Build.MODEL,
            board = Build.BOARD,
        )
    } else com.novum.tv.data.settings.MpvDecodeMode.Auto

    // 播放数据与字幕都必须走和 API 相同的网络出口：
    // 网关按 UA / 来源站校验，ExoPlayer 默认栈会拿到 403，表现就是「字幕轨选中却没字」。
    // offload 能力位进 remember key：能力位就绪即重建播放器
    // （load 前是默认 false，首帧计划到达时已带真实值——实际只构一次，不闪）
    // 带宽计（缓冲时显示网速）：注入自建实例才能读到估计值
    // （ExoPlayer.Builder 默认内部建的不外露）；Stage 轮询 bitrateEstimate 展示
    val bandwidthMeter = remember { DefaultBandwidthMeter.Builder(context).build() }
    val networkSpeed = remember { NetworkSpeedMeter() }
    val mediaRoute = remember(viewModel.sessionHolder) { PlanMediaUrlReuse(viewModel.sessionHolder) }
    val activeBufferPlan = remember(viewModel) { AtomicReference<com.novum.tv.model.PlaybackPlan?>(null) }
    // AudioSink 的直通能力只在构造时声明；用户切换直通也必须换成对应的新实例。
    val playback = remember(state.offloadCapable, state.audioPassthrough, bandwidthMeter, mediaRoute,
        effectiveEngine, mpvDecodeMode, preferSoftwareVideo, state.playbackSettings.parallelBuffering,
        failureRetryGeneration) {
        val okHttp = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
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
            .addEmbySessionAuthentication(viewModel.sessionHolder)
            .addCleartextOriginGuard(viewModel.sessionHolder)
            .addPlanMediaUrlReuse(mediaRoute)
            .build()
        val httpFactory = ParallelRangeDataSource.Factory(
            upstreamFactory = CancelableOkHttpDataSourceFactory(okHttp),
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
        val renderers = OffloadRenderersFactory(
            context = context,
            offloadCapable = state.offloadCapable,
            passthrough = state.audioPassthrough,
            preferSoftwareVideo = preferSoftwareVideo,
            audioDelayMs = { audioDelayMs },
        )
        val subtitles = if (effectiveEngine == PlayerEngineType.Media3) LibassSession.createIfAvailable() else null
        continuity.prepareReplacement { previous ->
            if (previous.activePlaybackPlan() != null) trackContinuity.capture(previous)
        }
        val engine = PlayerEngineFactory.create(
            type = effectiveEngine,
            context = context,
            dataSourceFactory = dataSourceFactory,
            options = PlayerEngineOptions(
                passthrough = state.audioPassthrough,
                subtitlesEnabled = state.subtitlesEnabled,
                highQuality = mpvHighQuality,
                mpvDecodeMode = mpvDecodeMode,
            ),
            createMedia3 = {
                (subtitles?.buildPlayer(builder, dataSourceFactory, renderers)
                    ?: builder.setRenderersFactory(renderers)
                        .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory)).build()).apply {
                    setAudioAttributes(
                        AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true,
                    )
                    videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT
                }
            },
        )
        continuity.replace(engine.player)
        engine to subtitles
    }
    val engine = playback.first
    val player = engine.player
    LaunchedEffect(engine, mpvHighQuality) {
        engine.setHighQuality(mpvHighQuality)
    }
    LaunchedEffect(engine, state.subtitleSize, state.subtitleWeight, state.subtitleOffsetLevel) {
        engine.setSubtitleStyle(state.subtitleSize, state.subtitleWeight, state.subtitleOffsetLevel)
    }
    LaunchedEffect(engine, audioDelayMs, subtitleDelayMs) {
        engine.setAudioDelayMs(audioDelayMs)
        engine.setSubtitleDelayMs(subtitleDelayMs)
    }
    DisposableEffect(player, lifecycleOwner) {
        val removeObserver = observePlayerLifecycle(player, lifecycleOwner.lifecycle) { intent ->
            continuity.onPlaybackIntent(player, intent)
        }
        onDispose {
            mediaRoute.clear()
            activeBufferPlan.set(null)
            removeObserver()
        }
    }
    // release 跟随 player 身份：remember key 变化重建播放器时旧实例先释放（不泄漏 Surface）
    DisposableEffect(player) {
        checkpoints.attach(player)
        onDispose {
            checkpoints.detach(player)
            continuity.detach(player)
            engine.release()
        }
    }
    // Error/Loading remove Stage. Disposal is the final guard for navigation paths
    // that never invoke a Stage callback; explicit exits and disposal share one budget.
    DisposableEffect(viewModel) {
        onDispose {
            checkpoints.captureActive()
            checkpoints.reportStopped(report = viewModel::onStopped)
        }
    }

    // 字幕/音轨语言偏好（详情页默认偏好 → 设置 → 起播生效）。
    // ExoPlayer 原生语言匹配（Emby Language 为 ISO 639-2，与偏好同口径）
    // 播放中手动切轨仍走 TrackSelectionOverride，二者不冲突。
    // zhdual（中英双语）无 ISO 码：语言匹配跳过，改由 onTracksChanged 按轨
    // 双语字幕按标题匹配；偏好变更时清除旧轨道选择。
    // 防止上一档的钉选压住新语言匹配。
    val subtitleLanguagePref by rememberUpdatedState(state.preferredSubtitleLanguage)
    LaunchedEffect(player, state.preferredAudioLanguage, state.preferredSubtitleLanguage) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setPreferredAudioLanguage(state.preferredAudioLanguage.ifBlank { null })
            .setPreferredTextLanguage(
                subtitleLanguageTag(state.preferredSubtitleLanguage),
            )
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .build()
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
                val activePlan = player.currentMediaItem?.localConfiguration?.tag as? com.novum.tv.model.PlaybackPlan
                // 手动切轨后的回调可能早于下一帧重组，直接读取同步更新的恢复快照。
                val rememberedPrefs = viewModel.state.value.rememberedPrefs
                if (trackContinuity.restore(player)) return
                val textEnabled = applySubtitleEnabledState(player,
                    burnedIn = activePlan?.serverSubtitleSelection == true || activePlan?.burnedInSubtitleLabel != null,
                    remembered = rememberedPrefs, enabledByDefault = viewModel.state.value.subtitlesEnabled)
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
                videoAspectRatio = if (videoSize.unappliedRotationDegrees == 90 ||
                    videoSize.unappliedRotationDegrees == 270
                ) {
                    height / displayWidth
                } else {
                    displayWidth / height
                }.coerceIn(0.5f, 4f)
                // 画面比例排查：解码器实际上报值全量落日志
                // 供 logcat 拉取定位《信号》变形问题；Release 自动静默
                if (BuildConfig.DEBUG) {
                    android.util.Log.i(
                        VIDEO_LOG_TAG,
                        "size=${videoSize.width}x${videoSize.height} " +
                            "par=${videoSize.pixelWidthHeightRatio} " +
                            "rot=${videoSize.unappliedRotationDegrees} " +
                            "aspect=$videoAspectRatio",
                    )
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    player.activePlaybackPlan()?.let(viewModel::onSubtitleStreamReady)
                }
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }

    val plan = state.data
    val subtitlesEnabled = state.subtitlesEnabled
    LaunchedEffect(plan) {
        if (plan?.transcodeFallback == true) {
            android.widget.Toast.makeText(context, transcodeFallbackNotice, android.widget.Toast.LENGTH_LONG).show()
        }
        if (plan?.dolbyVisionWarning == true) {
            android.widget.Toast.makeText(context, unsupportedDvNotice, android.widget.Toast.LENGTH_LONG).show()
        }
    }
    val failed = state.plan is UiState.Error
    LaunchedEffect(player, failed) {
        if (failed) {
            checkpoints.capture(player)
            if (player.activePlaybackPlan() != null) continuity.prepareReplacement(trackContinuity::capture)
            player.stopFailedPlayback()
        }
    }

    // 显示模式切换：起播黑场期按片源规格把窗口指到能 1:1
    // 容纳片源并匹配帧率的公开显示模式，播放会话离场还原。
    // 本副作用必须排在 prepare 之前——同一黑场期完成切换，首帧即目标模式
    val activity = context.findActivity()
    // 本次会话的显示模式句柄：离场还原只对「最新一代会话」生效——换集替换导航时
    // 旧页晚于新页起播离场，不能把新页刚切好的模式还原掉（详见 DisplayModeSwitcher）
    var displaySession by remember { mutableStateOf<DisplayModeSwitcher.Session?>(null) }
    DisposableEffect(activity) {
        onDispose {
            activity?.let { DisplayModeSwitcher.endSession(it, displaySession) }
        }
    }
    LaunchedEffect(plan, activity, state.playbackSettings.frameRateMatching, state.playbackSpeed) {
        if (plan == null || activity == null) return@LaunchedEffect
        val spec = plan.videoSpec
        displaySession = DisplayModeSwitcher.beginSession(
            activity, spec?.width, spec?.height,
            matchingFrameRate(true, spec?.frameRate, state.playbackSpeed).takeIf { it > 0f },
            frameRateMatching = state.playbackSettings.frameRateMatching,
        )
    }

    LaunchedEffect(player, plan, subtitlesEnabled, state.playbackAttempt) {
        if (plan != null) {
            applySubtitleEnabledState(player, plan.serverSubtitleSelection || plan.burnedInSubtitleLabel != null,
                viewModel.state.value.rememberedPrefs, subtitlesEnabled)
            if (BuildConfig.DEBUG) {
                android.util.Log.d(CUE_LOG_TAG, "prepare: subs=${plan.subtitles.size} method=${plan.method}")
            }
            val targetPlan = continuity.playbackPlan(plan)
            val startPosition = continuity.startPosition(targetPlan)
            activeBufferPlan.set(targetPlan)
            player.preparePlayback(targetPlan, subtitlesEnabled, startPosition)
            viewModel.onStarted(startPosition)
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

    /**
     * 收尾位置：决定服务端怎么记账。
     *
     * - `finished = true`（自动连播、片尾浮钮、自然播完）→ 上报完整时长：本集
     *   判为已看，NextUp 前进到下一集；
     * - `finished = false` 但已在该集最后 5% → 同样按看完上报（片尾处手动退出
     *   多半就是看完了，按 92% 上报会一直留在「看到一半」）；
     * - 其余 → 实际位置，避免把半集误标成已看。
     */
    val reportStopped: (finished: Boolean) -> Unit = { finished ->
        checkpoints.capture(player)
        checkpoints.reportStopped(finished, viewModel::onStopped)
    }
    BackHandler(enabled = plan == null) {
        reportStopped(false)
        onBack()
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
                    reportStopped(false)
                    onBack()
                },
            )

            else -> if (plan != null) {
                PlayerStage(
                    player = player,
                    markerSkipState = markerSkipState,
                    engine = engine,
                    playbackSettings = state.playbackSettings.copy(playerEngine = effectiveEngine),
                    onPlaybackSettingsChanged = { settings ->
                        playbackSettingsChange(state.playbackSettings, effectiveEngine, settings)?.let { change ->
                            if (change.engineChanged) {
                                sessionEngineOverride = settings.playerEngine
                                localEnginesTried.clear()
                                preferSoftwareVideo = false
                                softwareVideoTried = false
                            }
                            viewModel.setPlaybackSettings(change.persisted, player.mediaPositionMs(), player.activePlaybackPlan())
                        }
                    },
                    onTryLocalEngine = {
                        val failure = player.playerError
                        val format = (failure as? androidx.media3.exoplayer.ExoPlaybackException)?.rendererFormat
                            ?: (player as? ExoPlayer)?.videoFormat
                        if (effectiveEngine == PlayerEngineType.Media3 && !softwareVideoTried &&
                            isHardwareVideoDecoderFailure(failure) && FfmpegVideoSupport.supports(format)
                        ) {
                            softwareVideoTried = true
                            preferSoftwareVideo = true
                            android.widget.Toast.makeText(context, ffmpegVideoNotice, android.widget.Toast.LENGTH_SHORT).show()
                            true
                        } else if (effectiveEngine == PlayerEngineType.Media3 && PlayerEngineType.LibVlc !in localEnginesTried) {
                            localEnginesTried += PlayerEngineType.Media3
                            localEnginesTried += PlayerEngineType.LibVlc
                            sessionEngineOverride = PlayerEngineType.LibVlc
                            android.widget.Toast.makeText(context, localEngineNotice, android.widget.Toast.LENGTH_SHORT).show()
                            true
                        } else false
                    },
                    onRequestLocalDirect = { position -> viewModel.retryLocalDirect(position, player.activePlaybackPlan()) },
                    onUseMedia3 = {
                        // The failure checkpoint captured continuity before the old
                        // native player cleared its media item. Reuse that handoff
                        // without fetching a new plan or changing global settings.
                        preferSoftwareVideo = false
                        softwareVideoTried = false
                        localEnginesTried.clear()
                        sessionEngineOverride = PlayerEngineType.Media3
                    },
                    audioDelayMs = audioDelayMs,
                    onAudioDelayChanged = { audioDelayMs = it },
                    subtitleDelayMs = subtitleDelayMs,
                    onSubtitleDelayChanged = { subtitleDelayMs = it },
                    onRememberTrack = { option, isText ->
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
                    seekStepSeconds = state.seekStepSeconds,
                    onSeekStepSecondsChanged = viewModel::setSeekStepSeconds,
                    onSetIntroEndMarker = viewModel::setIntroEndMarker,
                    onSetOutroStartMarker = viewModel::setOutroStartMarker,
                    subtitlesEnabled = subtitlesEnabled,
                    nextEpisodeId = state.nextEpisodeId,
                    onOpenEpisode = { nextId, sourceId, finished ->
                        // 换集 = 本集结束：必须先上报停止再替换播放页，否则服务端
                        // 收不到结束位置（该集停在"看到一半"，NextUp 不前进）
                        reportStopped(finished)
                        onOpenEpisode(nextId, sourceId, finished)
                    },
                    episodes = state.episodes,
                    currentEpisodeId = state.currentEpisodeId,
                    versions = state.versions,
                    versionTitlePrefix = buildString {
                        append(state.title)
                        state.episodeTitle?.takeIf { it.isNotBlank() }?.let { append(" · ").append(it) }
                    },
                    selectedVersionId = plan.mediaSourceId,
                    onSelectVersion = { sourceId ->
                        viewModel.selectMediaVersion(sourceId, player.mediaPositionMs(), player.activePlaybackPlan())
                    },
                    versionSwitching = state.versionSwitching,
                    versionStrategy = state.versionStrategy,
                    onExit = {
                        reportStopped(false)
                        onBack()
                    },
                    onPlaybackCompleted = {
                        reportStopped(true)
                        onBack()
                    },
                    onMethodChanged = viewModel::onMethodChanged,
                    onRequestTranscode = viewModel::retryWithTranscode,
                    onRetryPlayback = { position, active -> viewModel.retryPlayback(position, active) },
                    onRetryFailedPlayback = { position, active ->
                        viewModel.retryPlayback(position, active, showLoading = true)
                        failureRetryGeneration++
                    },
                    playbackAttempt = state.playbackAttempt,
                    onPlaybackFailed = { checkpoint ->
                        checkpoints.save(checkpoint)
                        continuity.prepareReplacement(trackContinuity::capture)
                    },
                    onNativeBackendFailed = { checkpoint ->
                        checkpoints.save(checkpoint)
                        // stopFailedPlayback clears the item immediately after
                        // this callback; capture time, pause intent and tracks now.
                        continuity.prepareReplacement(trackContinuity::capture)
                    },
                    audioPassthrough = state.audioPassthrough,
                    passthroughCapable = state.offloadCapable,
                    onSetPassthrough = { enabled ->
                        viewModel.setAudioPassthrough(enabled, player.mediaPositionMs())
                    },
                    onRetryNextLine = { positionMs ->
                        viewModel.retryNextLine(positionMs, checkpoints.latest?.plan ?: player.activePlaybackPlan())
                    },
                    initialSpeed = state.playbackSpeed,
                    onSpeedChanged = { speed -> viewModel.setPlaybackSpeed(speed) },
                    bandwidthEstimate = networkSpeed::sampleBitsPerSecond,
                    networkSample = networkSpeed::sample,
                    displayModeText = { activity?.let(DisplayModeSwitcher::currentModeText) },
                    displayMatchStatus = { activity?.let(DisplayModeSwitcher::currentMatchStatus) },
                    autoPlayNext = state.autoPlayNext,
                    danmu = state.danmu,
                    danmuActions = rememberDanmuActions(viewModel),
                    danmuSearchPrefill = state.title,
                    onSelectServerSubtitle = { index ->
                        viewModel.selectServerSubtitle(index, player.mediaPositionMs(), player.activePlaybackPlan())
                    },
                    subtitleSwitching = state.subtitleSwitching || state.versionSwitching,
                    subtitleSwitchError = state.subtitleSwitchError?.userMessage(),
                    onSubtitleSwitchFailed = viewModel::onSubtitleStreamFailed,
                    onRebuildServerStream = { position -> viewModel.seekServerStream(position, player.activePlaybackPlan()) },
                )
            }
        }
    }
}

/** A session recovery override must survive unrelated edits without becoming a global preference. */
internal data class PlaybackSettingsChange(
    val persisted: com.novum.tv.data.settings.AppSettings,
    val engineChanged: Boolean,
)

internal fun playbackSettingsChange(
    saved: com.novum.tv.data.settings.AppSettings,
    effectiveEngine: PlayerEngineType,
    next: com.novum.tv.data.settings.AppSettings,
): PlaybackSettingsChange? {
    if (next == saved.copy(playerEngine = effectiveEngine)) return null
    val engineChanged = next.playerEngine != effectiveEngine
    return PlaybackSettingsChange(
        persisted = if (engineChanged) next else next.copy(playerEngine = saved.playerEngine),
        engineChanged = engineChanged,
    )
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
