package com.novum.tv.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.novum.tv.data.line.LineProbe
import com.novum.tv.data.line.ServerLine
import com.novum.tv.data.remote.emby.SessionHolder
import com.novum.tv.data.remote.emby.SessionSnapshot
import com.novum.tv.data.settings.SettingsRepository
import com.novum.tv.data.settings.pinnedLineUrlFor
import com.novum.tv.data.settings.pinnedCleartextLineFor
import com.novum.tv.core.result.runCatchingSuspend
import com.novum.tv.ui.component.LineOption
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * 线路选择 ViewModel。
 *
 * 打开弹窗时优先复用线路缓存并立即展示已发现线路，延迟探测在后台更新。选择线路后持久化 pinnedLineUrl/Name，
 * 失效 LineProbe 缓存，下一次起播使用该媒体流域名；API 鉴权域不变，无需重新登录。
 */
@HiltViewModel
class LinePickerViewModel @Inject constructor(
    private val lineProbe: LineProbe,
    private val settings: SettingsRepository,
    private val sessionHolder: SessionHolder,
) : ViewModel() {

    /** 弹窗打开即拉列表；null = 未打开。 */
    private val _lines = MutableStateFlow<List<LineOption>?>(null)

    /** 拉取失败（官方口径：404/超时是常态，静默沿用当前地址）。 */
    private val _failed = MutableStateFlow(false)
    private val _currentUrl = MutableStateFlow<String?>(null)
    // Identity, rather than data equality, distinguishes even two equal-looking logins
    // and two refresh requests from the same session.
    private class LineOwner(val snapshot: SessionSnapshot)
    private val lineOwner = MutableStateFlow(LineOwner(sessionHolder.capture()))

    /** 界面状态：列表（null=加载中）+ 失败标记。 */
    val pickerState: StateFlow<LinePickerState> =
        combine(_lines, _failed, _currentUrl) { lines, failed, currentUrl ->
            LinePickerState(lines = lines, failed = failed, currentUrl = currentUrl)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), LinePickerState())

    /** 当前锁定的线路（url/name 成对；url 空 = 自动测速模式）。 */
    val pinned: StateFlow<PinnedLine> =
        combine(settings.settings, lineOwner) { preferences, owner ->
            val accountKey = owner.snapshot.takeIf { sessionHolder.capture() === it }?.playbackPrefsNamespace()
            val url = preferences.pinnedLineUrlFor(accountKey)?.takeUnless { pinned ->
                pinned.startsWith("http://") && preferences.pinnedCleartextLineFor(accountKey) == null
            }
            if (url == null) PinnedLine() else PinnedLine(url = url, name = preferences.pinnedLineName)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), PinnedLine())

    /** 在途测速任务：快速反复开关弹窗时只保留最后一次结果。 */
    private var refreshJob: Job? = null

    /** 设置行只补取一次名称；切换设置分区不重复测速，打开选择器仍可主动刷新。 */
    fun ensureLoaded() {
        if (lineOwner.value.snapshot === sessionHolder.capture() &&
            (refreshJob?.isActive == true || _lines.value != null || _failed.value)
        ) return
        loadLines(refreshLatency = false)
    }

    /** Explicit retries refresh latency, while keeping the last usable list on screen. */
    fun refresh() = loadLines(refreshLatency = true, keepExisting = true)

    private fun loadLines(refreshLatency: Boolean, keepExisting: Boolean = false) {
        val owner = LineOwner(sessionHolder.capture())
        val sameSession = lineOwner.value.snapshot === owner.snapshot
        if (sameSession && refreshJob?.isActive == true) return
        val preserveExisting = keepExisting && sameSession && _lines.value != null
        refreshJob?.cancel()
        lineOwner.value = owner
        _failed.value = false
        if (!preserveExisting) {
            _lines.value = null
            _currentUrl.value = null
        }
        refreshJob = viewModelScope.launch {
            if (!isCurrent(owner)) return@launch
            val accountKey = owner.snapshot.playbackPrefsNamespace()
            val pinnedSettings = try {
                settings.settings.first()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (!isCurrent(owner)) return@launch
            val pinnedLine = pinnedSettings?.pinnedLineUrlFor(accountKey)?.takeUnless {
                it.startsWith("http://") && pinnedSettings.pinnedCleartextLineFor(accountKey) == null
            }
            // 只吞真正的探测失败（404/超时是常态）；取消必须原样抛出，否则被取消的
            // 旧任务会继续往下走，把 _failed 置 true 盖掉新一次刷新正在加载的状态
            val probed = try {
                if (refreshLatency) lineProbe.invalidate()
                lineProbe.lines(
                    pinnedLine = pinnedLine,
                    pinnedLineCleartextConfirmed = pinnedSettings?.pinnedLineCleartextConfirmed == true,
                    includeUnapprovedHttp = true,
                    onDiscovered = { discovered ->
                        if (isCurrent(owner) && _lines.value == null) {
                            val discoveredState = linePickerResult(discovered, sessionHolder::isCleartextAllowed)
                            // Until probe completion, server order is not a measured
                            // automatic choice. The pinned row can still be marked.
                            // A single unpinned route is already definitive and should
                            // expose its current marker with the first fast render.
                            _currentUrl.value = if (pinnedLine == null && discovered.size == 1) {
                                discoveredState.currentUrl
                            } else {
                                null
                            }
                            _lines.value = discoveredState.lines
                        }
                    },
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (!isCurrent(owner)) return@launch
            if (probed == null || probed.isEmpty()) {
                // 单线路（接口未部署/退化）也视为失败态：列表里只有当前服务器，
                // 没有「选择」可言，不如明确告知沿用当前地址
                _failed.value = true
            } else {
                val resolved = linePickerResult(probed, sessionHolder::isCleartextAllowed)
                // Publish the resolved route before making the list focusable.
                _currentUrl.value = resolved.currentUrl
                _lines.value = resolved.lines
            }
        }
    }

    private fun isCurrent(owner: LineOwner): Boolean =
        lineOwner.value === owner && sessionHolder.capture() === owner.snapshot

    /**
     * 选中线路：null = 切回自动测速（清空锁定）。
     *
     * 写设置 + 失效 LineProbe 缓存——下一次起播立即按新策略出流。
     */
    fun select(
        option: LineOption?,
        cleartextConfirmed: Boolean = false,
        onFailure: () -> Unit = {},
    ) {
        // 在入队前绑定用户操作所属账号；异步写入不能把 A 的线路保存成 B 的偏好。
        val owner = sessionHolder.capture()
        val accountKey = owner.playbackPrefsNamespace() ?: return
        val httpLine = option?.baseUrl?.startsWith("http://") == true
        // The HTTP server and a previously confirmed pinned line already have consent.
        // Do not trust the UI flag: an unapproved origin must still require confirmation.
        val confirmed = httpLine && (cleartextConfirmed ||
            sessionHolder.isCleartextAllowed(option.baseUrl))
        if (httpLine && !confirmed) return
        viewModelScope.launch {
            runCatchingSuspend {
                settings.update {
                    it.copy(
                        pinnedLineUrl = option?.baseUrl.orEmpty(),
                        pinnedLineName = option?.displayName.orEmpty(),
                        pinnedLineAccountKey = if (option == null) "" else accountKey,
                        pinnedLineCleartextConfirmed = confirmed,
                    )
                }
            }.getOrElse {
                onFailure()
                return@launch
            }
            // A late write for A may retain A's preference, but must not replace or clear
            // the HTTP permission that B acquired while the DataStore write was pending.
            if (sessionHolder.capture() !== owner) return@launch
            sessionHolder.setPinnedLineCleartextPermission(
                option?.baseUrl,
                accountKey,
                confirmed = confirmed,
            )
            lineProbe.invalidate()
        }
    }
}

/** 线路弹窗状态：列表为 null 表示加载中；failed=true 显示失败提示。 */
data class LinePickerState(
    val lines: List<LineOption>? = null,
    val failed: Boolean = false,
    val currentUrl: String? = null,
) {
    /** 弹窗是否处于可交互的列表态。 */
    val showList: Boolean get() = lines != null && !failed
}

/** Preserve LineProbe's actual first eligible result before display-only deduplication/sorting. */
internal fun linePickerResult(probed: List<ServerLine>, isAllowed: (String) -> Boolean): LinePickerState {
    val resolvedKey = probed.firstOrNull { isAllowed(it.baseUrl) }?.let { lineKey(it.baseUrl) }
    val options = probed
        // Keep distinct reverse-proxy routes while preferring the server's display name.
        .groupBy { lineKey(it.baseUrl) }
        .map { (_, group) ->
            group.minWithOrNull(compareBy({ lineName(it.name, it.baseUrl).isBlank() }, { it.latencyMs })) ?: group.first()
        }
        .sortedBy { it.latencyMs }
        .map { line ->
            LineOption(
                baseUrl = line.baseUrl,
                // A missing/legacy address-shaped name is not a user-facing line name.
                // Keep the URL solely as its routing identity; the UI supplies “线路 N”.
                displayName = lineName(line.name, line.baseUrl),
                shortName = line.shortName,
                latencyMs = line.latencyMs,
                cleartextNeedsConfirmation = line.baseUrl.startsWith("http://") && !isAllowed(line.baseUrl),
            )
        }
    return LinePickerState(
        lines = options,
        currentUrl = options.firstOrNull { lineKey(it.baseUrl) == resolvedKey }?.baseUrl,
    )
}

/** 当前锁定线路（持久化快照的 UI 投影）。 */
data class PinnedLine(
    val url: String = "",
    val name: String = "",
) {
    /** 是否处于手动锁线模式。 */
    val isPinned: Boolean get() = url.isNotBlank()

    /** 旧版可能把 URL/域名存进 name；没有真名时交给界面显示「当前线路」。 */
    val displayLabel: String get() = lineName(name, url)
}

/** Resolve the selected route without changing the probe order or pinning an automatic choice. */
internal fun LinePickerState.currentLine(pinned: PinnedLine): IndexedValue<LineOption>? {
    val url = pinned.url.takeIf { pinned.isPinned } ?: currentUrl ?: return null
    return lines.orEmpty().withIndex().firstOrNull { lineKey(it.value.baseUrl) == lineKey(url) }
}

/** Server-provided friendly names only; address fallbacks from old preferences stay private. */
internal fun lineName(name: String?, url: String): String {
    val candidate = name?.trim().orEmpty()
    if (candidate.isEmpty() || candidate.contains("://") || candidate.startsWith("www.", ignoreCase = true)) return ""
    val parsed = url.toHttpUrlOrNull()
    val addressForms = listOfNotNull(url, url.substringAfter("://"), parsed?.host,
        parsed?.let { "${it.host}:${it.port}" })
    return candidate.takeUnless { label ->
        addressForms.any { label.trimEnd('/').equals(it.trimEnd('/'), ignoreCase = true) }
    }.orEmpty()
}

/**
 * 线路去重键：规范化协议、主机、默认端口与尾斜杠，保留区分反代路由的路径及查询参数。
 * URL 路径区分大小写，不能像主机名一样整体转为小写。
 */
internal fun lineKey(url: String): String = url.toHttpUrlOrNull()?.let { parsed ->
    parsed.newBuilder()
        .fragment(null)
        .encodedPath(parsed.encodedPath.trimEnd('/').ifEmpty { "/" })
        .build()
        .toString()
} ?: url.trimEnd('/')
