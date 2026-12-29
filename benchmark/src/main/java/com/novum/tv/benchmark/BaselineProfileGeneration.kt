package com.novum.tv.benchmark

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Run separately on a device supported by BaselineProfileRule. Never opens media. */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGeneration {
    @get:Rule val baselineRule = BaselineProfileRule()

    @Test
    fun generateBaselineProfile() = baselineRule.collect(packageName = PACKAGE, maxIterations = 5) {
        navigateToHome()
        navigateToResumeRow()
        scrollResumeRow()
        device.pressBack()
        device.waitForIdle()
    }
}
