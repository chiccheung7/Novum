package com.novum.tv.benchmark

import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.ExperimentalMacrobenchmarkApi
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Startup and remote-navigation measurements. Profile generation has its own test class. */
@OptIn(ExperimentalMacrobenchmarkApi::class)
@RunWith(AndroidJUnit4::class)
class StartupBenchmark {
    @get:Rule val benchmarkRule = MacrobenchmarkRule()

    // Partial/None/Full can uninstall the app on unrooted Android 13 and older.
    // Keep compilation state and app data intact. Record the installed compilation
    // state with each result instead of claiming a controlled compilation baseline.

    @Test
    fun coldStartupTiming() = benchmarkRule.measureRepeated(
        packageName = PACKAGE,
        metrics = listOf(StartupTimingMetric()),
        compilationMode = CompilationMode.Ignore(),
        startupMode = StartupMode.COLD,
        iterations = 5,
        setupBlock = { pressHome() },
    ) { startActivityAndWait() }

    @Test
    fun dpadScrollFrameTiming() = benchmarkRule.measureRepeated(
        packageName = PACKAGE,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = CompilationMode.Ignore(),
        startupMode = null,
        iterations = 5,
        setupBlock = { navigateToHome() },
    ) {
        repeat(10) { device.pressDPadDown(); Thread.sleep(120) }
        repeat(12) { device.pressDPadRight(); Thread.sleep(80) }
        device.waitForIdle()
    }

    /** Each sample starts after clearing image caches through the app's settings UI. */
    @Test
    fun resumeRowColdImageScroll() = benchmarkRule.measureRepeated(
        packageName = PACKAGE,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = CompilationMode.Ignore(),
        startupMode = null,
        iterations = 5,
        setupBlock = {
            clearImageCache()
            killProcess()
            navigateToHome()
            navigateToResumeRow()
        },
    ) { scrollResumeRow() }

    /** Preload the same navigation path, then recreate the process before each measured pass. */
    @Test
    fun resumeRowFirstScroll() = benchmarkRule.measureRepeated(
        packageName = PACKAGE,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = CompilationMode.Ignore(),
        startupMode = null,
        iterations = 5,
        setupBlock = {
            navigateToHome()
            navigateToResumeRow()
            scrollResumeRow()
            killProcess()
            navigateToHome()
            navigateToResumeRow()
        },
    ) { scrollResumeRow() }
}
