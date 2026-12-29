package com.novum.tv.benchmark

import android.content.Intent
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import java.util.regex.Pattern
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 帧时序基线（流畅度规范 11.2）与 profile 旅程预备。
 * `connectedBenchmarkAndroidTest` 跑帧时序，产出 P50/P90/P99 报告。
 */
@RunWith(AndroidJUnit4::class)
class StartupBenchmark {

    @get:Rule
    val baselineRule = BaselineProfileRule()

    @get:Rule
    val benchmarkRule = MacrobenchmarkRule()

    /** 无需登录即可验证冷启动测量链路；已登录时同样覆盖会话恢复。 */
    @Test
    fun coldStartupTiming() = benchmarkRule.measureRepeated(
        packageName = PACKAGE,
        metrics = listOf(StartupTimingMetric()),
        compilationMode = CompilationMode.Partial(),
        startupMode = StartupMode.COLD,
        iterations = 5,
        setupBlock = { pressHome() },
    ) {
        startActivityAndWait()
    }

    /** Profile 生成旅程（baselineprofile 插件适配 AGP 9 后启用）。 */
    @Test
    fun generateBaselineProfile() = baselineRule.collect(
        packageName = PACKAGE,
        maxIterations = 5,
    ) {
        navigateToHome()
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        repeat(6) { execShell(ui, "input keyevent KEYCODE_DPAD_DOWN"); Thread.sleep(120) }
        repeat(6) { execShell(ui, "input keyevent KEYCODE_DPAD_RIGHT"); Thread.sleep(120) }
        execShell(ui, "input keyevent KEYCODE_DPAD_CENTER")
        Thread.sleep(1_500)
        execShell(ui, "input keyevent KEYCODE_BACK")
        Thread.sleep(500)
    }

    /** 帧时序基线：Down×10 + Right×12 连发（协议口径）。 */
    @Test
    fun dpadScrollFrameTiming() = benchmarkRule.measureRepeated(
        packageName = PACKAGE,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = CompilationMode.Partial(),
        startupMode = null,
        iterations = 5,
        setupBlock = {
            navigateToHome()
        },
    ) {
        repeat(10) {
            device.pressDPadDown()
            Thread.sleep(120)
        }
        repeat(12) {
            device.pressDPadRight()
            Thread.sleep(80)
        }
        device.waitForIdle()
    }

    /** 单独测量进程冷启动后首次横向浏览，图片磁盘缓存和登录状态保持不变。 */
    @Test
    fun resumeRowFirstScroll() = benchmarkRule.measureRepeated(
        packageName = PACKAGE,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = CompilationMode.Partial(),
        // COLD would kill the app after setup. Restart here so only scrolling is timed.
        startupMode = null,
        iterations = 5,
        setupBlock = {
            killProcess()
            navigateToHome()
            device.pressDPadDown()
            device.waitForIdle()
            assumeTrue("首页需要有可聚焦的继续观看卡片", resumeCardFocused())
        },
    ) {
        repeat(8) { device.pressDPadRight(); Thread.sleep(155) }
        repeat(8) { device.pressDPadLeft(); Thread.sleep(155) }
        device.waitForIdle()
    }

    private fun MacrobenchmarkScope.resumeCardFocused(): Boolean =
        device.hasObject(By.pkg(PACKAGE).text("继续观看")) &&
            device.hasObject(By.pkg(PACKAGE).focused(true).hasDescendant(By.desc(Pattern.compile(".+"))))

    private fun execShell(device: android.app.UiAutomation, cmd: String) {
        device.executeShellCommand(cmd).close()
    }

    private fun MacrobenchmarkScope.navigateToHome() {
        pressHome()
        // MainActivity uses singleTask. Reusing it can resume a detail screen or the last
        // scrolled row. Recreate only the task in setup, keeping the signed-in session.
        startActivityAndWait(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setClassName(PACKAGE, "$PACKAGE.MainActivity")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
        // The resume preview can gain focus before the full feed arrives. In that case
        // the Hero is above the viewport and its buttons are absent from the UI tree.
        assumeTrue(
            "需要先登录并等首页推荐或媒体库加载完成",
            device.wait(Until.hasObject(By.pkg(PACKAGE).text(Pattern.compile("详情|查看全部"))), 20_000),
        )
        check(device.wait(Until.hasObject(By.pkg(PACKAGE).focused(true)), 2_000)) { "首页未获得焦点" }
        // Back returns a scrolled home feed to the Hero before it exits the page.
        if (resumeCardFocused()) device.pressBack()
        assumeTrue(
            "需要先登录并加载含 Hero 的首页",
            device.wait(Until.hasObject(By.pkg(PACKAGE).text("详情")), 3_000),
        )
        // The first focus request follows layout. Compose may expose Text as a child of
        // its focusable TV button, depending on the device's accessibility hierarchy.
        check(
            device.wait(Until.hasObject(By.pkg(PACKAGE).focused(true).text("立即播放")), 2_000) ||
                device.wait(Until.hasObject(By.pkg(PACKAGE).focused(true).hasDescendant(By.text("立即播放"))), 2_000),
        ) { "首页无法定位到「立即播放」，无法从相同位置开始测量" }
        device.waitForIdle()
    }

    companion object {
        const val PACKAGE = "com.novum.tv"
    }
}
