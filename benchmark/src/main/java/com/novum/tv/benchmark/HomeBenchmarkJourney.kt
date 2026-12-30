package com.novum.tv.benchmark

import android.content.Intent
import android.os.SystemClock
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import java.util.regex.Pattern
import org.junit.Assume.assumeTrue

internal const val PACKAGE = "com.novum.tv"
private val NON_EMPTY_DESCRIPTION = Pattern.compile(".+")

private fun UiDevice.headerTabFocusedAndSelected(label: String): Boolean =
    hasObject(By.pkg(PACKAGE).focused(true).selected(true).desc(label)) ||
        hasObject(By.pkg(PACKAGE).focused(true).selected(true).hasDescendant(By.desc(label)))

private fun UiObject2.labelDescription(): String =
    contentDescription.orEmpty().ifBlank {
        findObject(By.desc(NON_EMPTY_DESCRIPTION))?.contentDescription.orEmpty()
    }.ifBlank { text.orEmpty() }

private fun UiDevice.headerFocusDescription(): String {
    val focused = findObjects(By.pkg(PACKAGE).focused(true)).map { it.labelDescription() }.filter { it.isNotBlank() }
    val selected = findObjects(By.pkg(PACKAGE).selected(true)).map { it.labelDescription() }.filter { it.isNotBlank() }
    return "焦点页签 $focused，已选页签 $selected"
}

private fun UiDevice.waitForSettledHeaderTab(label: String) {
    val deadline = SystemClock.uptimeMillis() + 5_000
    var stableSince: Long? = null
    do {
        val now = SystemClock.uptimeMillis()
        if (headerTabFocusedAndSelected(label)) {
            val since = stableSince ?: now.also { stableSince = it }
            // Allow the 220 ms tab transition and its post-frame focus handoff to settle.
            if (now - since >= 300) return
        } else stableSince = null
        SystemClock.sleep(50)
    } while (SystemClock.uptimeMillis() < deadline)
    error("页签未稳定聚焦并选中，期望 $label，当前${headerFocusDescription()}")
}

private fun UiDevice.visibleHeaderTabs(): List<String> {
    check(headerTabFocusedAndSelected("首页")) { "读取页签顺序前必须聚焦并选中首页" }
    val homeBounds = findObject(By.pkg(PACKAGE).desc("首页")).visibleBounds
    val settingsBounds = findObject(By.pkg(PACKAGE).desc("设置")).visibleBounds
    // Read the rendered row. Optional tabs and labels do not determine the key count.
    val tabs = findObjects(By.pkg(PACKAGE).desc(NON_EMPTY_DESCRIPTION))
        .map { it.contentDescription.orEmpty() to it.visibleBounds }
        .filter { (_, bounds) ->
            !bounds.isEmpty && bounds.centerY() in homeBounds.top until homeBounds.bottom &&
                bounds.left >= homeBounds.left && bounds.right <= settingsBounds.right
        }
        .sortedBy { (_, bounds) -> bounds.centerX() }
        .map { (label, _) -> label }
    check(tabs.size == tabs.distinct().size && tabs.firstOrNull() == "首页" && tabs.lastOrNull() == "设置") {
        "无法识别可见顶栏页签顺序，当前 $tabs"
    }
    return tabs
}

private fun UiDevice.focusedText(text: String): Boolean =
    wait(
        Until.hasObject(By.pkg(PACKAGE).focused(true).text(text)),
        1_000,
    ) || wait(
        Until.hasObject(By.pkg(PACKAGE).focused(true).hasDescendant(By.text(text))),
        1_000,
    )

private fun UiDevice.resumeCardFocused(): Boolean =
    hasObject(By.pkg(PACKAGE).text("继续观看")) &&
        hasObject(
            By.pkg(PACKAGE).focused(true)
                .hasDescendant(By.desc(Pattern.compile(".+")))
                .hasDescendant(By.text(Pattern.compile("剩余 [0-9]+ 分钟"))),
        )

internal fun MacrobenchmarkScope.navigateToHome() {
    pressHome()
    startActivityAndWait(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setClassName(PACKAGE, "$PACKAGE.MainActivity")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
    )
    assumeTrue(
        "需要先登录并等首页推荐或媒体库加载完成",
        device.wait(Until.hasObject(By.pkg(PACKAGE).text(Pattern.compile("详情|查看全部"))), 20_000),
    )
    check(device.wait(Until.hasObject(By.pkg(PACKAGE).focused(true)), 2_000)) { "首页未获得焦点" }
    assumeTrue("需要含推荐内容的首页", device.wait(Until.hasObject(By.pkg(PACKAGE).text("详情")), 3_000))
    device.waitForIdle()
    check(device.focusedText("立即播放")) { "首页无法定位到立即播放按钮" }
}

internal fun MacrobenchmarkScope.navigateToResumeRow() {
    repeat(4) {
        if (device.resumeCardFocused()) return
        device.pressDPadDown()
        device.waitForIdle()
    }
    check(device.resumeCardFocused()) { "未能聚焦继续观看卡片" }
}

private fun UiDevice.focusedCardIdentity(): String =
    findObject(By.pkg(PACKAGE).focused(true))
        .findObject(By.desc(Pattern.compile(".+"))).contentDescription

internal fun MacrobenchmarkScope.waitForHomeFocus() {
    check(device.wait(Until.hasObject(By.pkg(PACKAGE).focused(true).hasDescendant(
        By.text(Pattern.compile("立即播放|推荐内容加载中")),
    )), 20_000)) { "首页未出现可操作的首焦控件" }
}

internal fun MacrobenchmarkScope.waitForHomeContent() {
    check(device.wait(Until.hasObject(By.pkg(PACKAGE).text("详情")), 20_000)) { "首页推荐未完成加载" }
    check(device.wait(Until.gone(By.pkg(PACKAGE).text("推荐内容加载中")), 2_000)) { "首页仍处于推荐加载状态" }
    device.waitForIdle()
}

internal fun MacrobenchmarkScope.openFocusedCardDetail(): String {
    check(device.resumeCardFocused()) { "仅允许从已核对的续播卡打开详情" }
    val identity = device.focusedCardIdentity()
    check(identity.isNotBlank()) { "无法识别详情来源卡片" }
    device.pressDPadCenter()
    check(device.wait(Until.gone(By.pkg(PACKAGE).desc("首页")), 10_000)) { "未离开首页导航" }
    // Dispose the outgoing Home before checking labels shared by both screens.
    device.waitForIdle()
    check(device.wait(Until.hasObject(By.pkg(PACKAGE).text(
        Pattern.compile("立即播放|继续播放|播放 S[0-9]+E[0-9]+"),
    )), 10_000)) { "详情页未完成播放目标加载" }
    // A series resume link may focus its current episode card instead of Play.
    check(device.wait(Until.hasObject(By.pkg(PACKAGE).focused(true)), 3_000)) { "详情页未获得焦点" }
    device.waitForIdle()
    check(!device.hasObject(By.pkg(PACKAGE).desc("首页"))) { "仍停留在首页" }
    return identity
}

internal fun MacrobenchmarkScope.returnToHomeCard(identity: String) {
    device.pressBack()
    check(device.wait(Until.hasObject(By.pkg(PACKAGE).focused(true).hasDescendant(By.desc(identity))), 10_000)) {
        "返回后未恢复原卡片 $identity"
    }
    check(device.focusedCardIdentity() == identity) { "返回后的焦点卡片不一致" }
}

internal fun MacrobenchmarkScope.scrollResumeRow() {
    check(device.resumeCardFocused()) { "横向测量必须从继续观看卡片开始" }
    val initialCard = device.focusedCardIdentity()
    check(initialCard.isNotEmpty()) { "无法识别起始卡片" }
    repeat(8) { device.pressDPadRight(); Thread.sleep(155) }
    repeat(8) { device.pressDPadLeft(); Thread.sleep(155) }
    device.waitForIdle()
    check(device.resumeCardFocused()) { "横向测量后焦点离开继续观看行" }
    val finalCard = device.focusedCardIdentity()
    check(finalCard == initialCard) { "横向往返后卡片变化 $initialCard → $finalCard" }
}

internal fun MacrobenchmarkScope.clearImageCache() {
    navigateToHome()
    device.pressDPadUp()
    check(device.focusedText("首页")) { "无法定位首页导航" }
    device.waitForSettledHeaderTab("首页")
    val tabs = device.visibleHeaderTabs()
    tabs.drop(1).forEach { label ->
        device.pressDPadRight()
        device.waitForSettledHeaderTab(label)
    }
    check(device.focusedText("设置")) { "无法定位设置导航" }
    // Lower categories enter the accessibility tree only after this pane scrolls.
    check(device.wait(Until.hasObject(By.pkg(PACKAGE).text("账户信息")), 10_000)) {
        "设置分类未加载完成，当前${device.headerFocusDescription()}"
    }
    device.pressDPadDown()
    repeat(8) {
        if (!device.hasObject(By.pkg(PACKAGE).focused(true).hasDescendant(By.text("关于"))) &&
            !device.hasObject(By.pkg(PACKAGE).focused(true).text("关于"))) {
            device.pressDPadDown()
            device.waitForIdle()
        }
    }
    check(device.focusedText("关于")) { "无法定位关于分类" }
    device.pressDPadRight()
    device.waitForIdle()
    check(device.focusedText("清除图片缓存")) { "无法定位图片缓存按钮" }
    device.pressDPadCenter()
    check(device.wait(Until.hasObject(By.pkg(PACKAGE).text("图片缓存已清除")), 10_000)) {
        "图片缓存清理未确认完成"
    }
}
