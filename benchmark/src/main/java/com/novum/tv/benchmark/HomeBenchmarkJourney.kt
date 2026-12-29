package com.novum.tv.benchmark

import android.content.Intent
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.util.regex.Pattern
import org.junit.Assume.assumeTrue

internal const val PACKAGE = "com.novum.tv"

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
    repeat(6) { device.pressDPadRight(); device.waitForIdle() }
    check(device.focusedText("设置")) { "无法定位设置导航" }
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
