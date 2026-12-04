package com.novum.tv.ui.screen.player

import android.app.Activity
import android.hardware.display.DisplayManager
import android.os.Build
import android.util.Log
import android.view.Display
import android.view.Window
import java.util.Locale
import kotlin.math.abs
import kotlin.math.round

/**
 * 按片源尺寸和帧率请求系统公开的显示模式，离开播放会话时恢复原窗口偏好。
 * 刷新率优先精确整数倍，其次允许 23.976→120Hz 等小于 0.5% 的近似整数倍。
 * 请求可能被设备策略拒绝；信息抽屉始终读取 Display.mode 的实际值。
 * 换集时只允许最新会话还原，避免旧页面清除新页面的请求。
 */
internal object DisplayModeSwitcher {
    private var generation = 0
    private var originalModeId = PREFERRED_DEFAULT
    private var defaultMode: ModeCandidate? = null
    private var capturedWindow: Window? = null
    private var matchingEnabled = false
    private var sourceFrameRate: Float? = null
    private var requestedMode: ModeCandidate? = null

    fun beginSession(
        activity: Activity,
        sourceWidth: Int?,
        sourceHeight: Int?,
        sourceFps: Float?,
        frameRateMatching: Boolean = true,
    ): Session {
        generation++
        val session = Session(generation)
        val display = currentDisplay(activity) ?: return session
        val window = activity.window
        if (capturedWindow !== window) {
            capturedWindow = window
            originalModeId = window.attributes.preferredDisplayModeId
            defaultMode = display.mode.toCandidate()
        }
        val current = display.mode.toCandidate()
        val candidates = display.supportedModes.map { it.toCandidate() }
        // 帧率即使已知，也不能凭空补造设备没有公开的显示分辨率或刷新率。
        val width = sourceWidth?.takeIf { it > 0 } ?: current.width
        val height = sourceHeight?.takeIf { it > 0 } ?: current.height
        val restore = shouldRestorePreference(
            currentPreference = window.attributes.preferredDisplayModeId,
            originalPreference = originalModeId,
            defaultMode = defaultMode,
            sourceWidth = width,
            sourceHeight = height,
        )
        // 上一集请求的模式不应成为下一集的系统基准，否则关闭匹配后仍锁在 120Hz。
        val baseline = defaultMode?.takeIf { it.width >= width && it.height >= height } ?: current
        val target = matchDisplayMode(
            current = baseline,
            sourceWidth = width,
            sourceHeight = height,
            sourceFps = sourceFps,
            candidates = candidates,
            frameRateMatching = frameRateMatching,
            fallbackRefreshRate = defaultMode?.refreshRate ?: current.refreshRate,
        )
        val preference = target?.modeId ?: if (restore) originalModeId else window.attributes.preferredDisplayModeId
        matchingEnabled = frameRateMatching
        sourceFrameRate = sourceFps?.takeIf { it.isFinite() && it in 1f..240f }
        requestedMode = (target ?: baseline).takeIf {
            frameRateMatching && sourceFrameRate?.let { fps -> cadenceError(it.refreshRate, fps) <= 0.005f } == true
        }
        setPreference(window, preference)
        Log.i(
            LOG_TAG,
            "request mode=$preference matching=$frameRateMatching source=${width}x$height@${sourceFps ?: "-"} " +
                "actual=${modeText(current.width, current.height, current.refreshRate)} " +
                "supported=${candidates.joinToString { "${it.modeId}:${modeText(it.width, it.height, it.refreshRate)}" }}",
        )
        return session
    }

    fun endSession(activity: Activity, session: Session?) {
        if (!isLatestSession(session?.generation ?: return, generation)) return
        if (capturedWindow === activity.window) setPreference(activity.window, originalModeId)
        capturedWindow = null
        defaultMode = null
        requestedMode = null
        sourceFrameRate = null
        matchingEnabled = false
    }

    /** 系统报告的当前显示模式，独立于片源规格和应用已提交的偏好。 */
    fun currentModeText(activity: Activity): String? {
        val mode = currentDisplay(activity)?.mode ?: return null
        return modeText(mode.physicalWidth, mode.physicalHeight, mode.refreshRate)
    }

    /**
     * 公开 API 的请求/反馈快照。系统报告目标只说明框架反馈一致，不是面板实际时序的
     * 独立测量；部分厂商会用更高优先级的策略覆盖应用请求。
     */
    fun currentMatchStatus(activity: Activity): DisplayMatchStatus? {
        if (capturedWindow !== activity.window) return null
        val reported = currentDisplay(activity)?.mode?.toCandidate() ?: return null
        return displayMatchStatus(matchingEnabled, sourceFrameRate, requestedMode, reported)
    }

    private fun currentDisplay(activity: Activity): Display? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            activity.display
        } else {
            activity.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        }

    private fun setPreference(window: Window, modeId: Int) {
        val attrs = window.attributes
        if (attrs.preferredDisplayModeId == modeId) return
        attrs.preferredDisplayModeId = modeId
        window.attributes = attrs
    }

    private const val PREFERRED_DEFAULT = 0
    private const val LOG_TAG = "NovumDisplayMode"
    internal data class Session(val generation: Int)
}

internal fun isLatestSession(sessionGeneration: Int, latestGeneration: Int): Boolean =
    sessionGeneration == latestGeneration

internal data class ModeCandidate(
    val modeId: Int,
    val width: Int,
    val height: Int,
    val refreshRate: Float,
)

private fun Display.Mode.toCandidate(): ModeCandidate =
    ModeCandidate(modeId = modeId, width = physicalWidth, height = physicalHeight, refreshRate = refreshRate)

internal fun modeText(width: Int, height: Int, refreshRate: Float): String =
    String.format(Locale.ROOT, "%d×%d @ %.2f Hz", width, height, refreshRate)

/**
 * 当前尺寸足够时保留该分辨率，在同尺寸模式中匹配帧率；尺寸不够才升级到能容纳
 * 片源的最小面积。设备没有足够分辨率时，仍可在当前尺寸匹配刷新率。
 * 精确整数倍优于近似整数倍，同档优先保留现状，再取最低刷新率；没有合适帧率时
 * 不为了“接近源 fps”改成另一种不均匀重复节奏。
 */
internal fun matchDisplayMode(
    current: ModeCandidate,
    sourceWidth: Int,
    sourceHeight: Int,
    sourceFps: Float?,
    candidates: List<ModeCandidate>,
    frameRateMatching: Boolean = true,
    fallbackRefreshRate: Float = current.refreshRate,
): ModeCandidate? {
    if (sourceWidth <= 0 || sourceHeight <= 0) return null
    val valid = (candidates + current).distinctBy { it.modeId }.filter {
        it.width > 0 && it.height > 0 && it.refreshRate.isFinite() && it.refreshRate > 0f
    }
    val geometry = if (current.width >= sourceWidth && current.height >= sourceHeight) {
        valid.filter { it.width == current.width && it.height == current.height }
    } else {
        val adequate = valid.filter { it.width >= sourceWidth && it.height >= sourceHeight }
        val area = adequate.minOfOrNull { it.width.toLong() * it.height }
        if (area == null) valid.filter { it.width == current.width && it.height == current.height }
        else adequate.filter { it.width.toLong() * it.height == area }
    }
    val fps = sourceFps?.takeIf { frameRateMatching && it.isFinite() && it in 1f..240f }
    val cadence = if (fps == null) emptyList() else {
        val exact = geometry.filter { cadenceError(it.refreshRate, fps) <= 0.0001f }
        exact.ifEmpty { geometry.filter { cadenceError(it.refreshRate, fps) <= 0.005f } }
    }
    val target = if (cadence.isNotEmpty()) {
        cadence.minWithOrNull(compareBy<ModeCandidate> { it.modeId != current.modeId }.thenBy { it.refreshRate })
    } else {
        geometry.minWithOrNull(compareBy<ModeCandidate> { abs(it.refreshRate - fallbackRefreshRate) }
            .thenBy { it.modeId != current.modeId })
    }
    return target?.takeUnless { it.modeId == current.modeId }
}

internal enum class DisplayMatchState {
    Disabled, SourceUnknown, NoCompatibleMode, RequestPending, ReportedAtTarget,
}

internal data class DisplayMatchStatus(
    val state: DisplayMatchState,
    val sourceFrameRate: Float?,
    val requestedMode: ModeCandidate?,
    val reportedMode: ModeCandidate,
)

internal fun displayMatchStatus(
    enabled: Boolean,
    sourceFrameRate: Float?,
    requestedMode: ModeCandidate?,
    reportedMode: ModeCandidate,
): DisplayMatchStatus {
    val fps = sourceFrameRate?.takeIf { it.isFinite() && it in 1f..240f }
    val state = when {
        !enabled -> DisplayMatchState.Disabled
        fps == null -> DisplayMatchState.SourceUnknown
        requestedMode == null -> DisplayMatchState.NoCompatibleMode
        requestedMode.modeId == reportedMode.modeId -> DisplayMatchState.ReportedAtTarget
        else -> DisplayMatchState.RequestPending
    }
    return DisplayMatchStatus(state, fps, requestedMode, reportedMode)
}

/** 以每个片源帧的时间为基准，整数倍重复显示所产生的相对时差。 */
private fun cadenceError(refreshRate: Float, sourceFps: Float): Float {
    val multiple = round(refreshRate / sourceFps)
    if (multiple < 1f) return Float.POSITIVE_INFINITY
    return abs(refreshRate / multiple - sourceFps) / sourceFps
}

internal fun shouldRestorePreference(
    currentPreference: Int,
    originalPreference: Int,
    defaultMode: ModeCandidate?,
    sourceWidth: Int,
    sourceHeight: Int,
): Boolean =
    currentPreference != originalPreference &&
        defaultMode != null &&
        defaultMode.width >= sourceWidth &&
        defaultMode.height >= sourceHeight
