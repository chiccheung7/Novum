package com.novum.tv.benchmark

import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import java.util.regex.Pattern
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.AssumptionViolatedException
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Read-only navigation on an already signed-in TV. The only confirmation key opens
 * a verified Home resume card. Episode cards and playback controls are never clicked.
 * Run this class explicitly, separately from StartupBenchmark's timing samples.
 */
@RunWith(AndroidJUnit4::class)
class DetailEpisodeNavigationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val episodeTitle = Pattern.compile("S[0-9]+E[0-9]+ · .+")
    private val remaining = Pattern.compile("剩余 [0-9]+ 分钟")
    private val nonEmpty = Pattern.compile(".+")

    @Test
    fun repeatedAndHeldDirectionsKeepTheFinalEpisodeSelected() {
        val observations = JSONArray()
        val preparation = JSONArray()
        var origin: String? = null
        var detailOpened = false
        var restored = false
        var result = "failed"
        try {
            openHome()
            repeat(4) {
                if (!resumeCardFocused()) {
                    device.pressDPadDown()
                    device.waitForIdle()
                }
            }
            assumeTrue("需要首页继续观看行，未发送任何确认键，${resumeDiagnostics()}",
                waitForStableResumeCard() != null)

            // A resume card may be a film. Back out without confirming any detail
            // action and try the next card, retaining the exact source identity.
            for (candidate in 0 until 8) {
                val pending = JSONObject().put("candidateIndex", candidate).put("step", "waitingForResumeCard")
                preparation.put(pending)
                instrumentation.sendStatus(0, Bundle().apply {
                    putString("episodeNavigationStep", pending.toString())
                })
                origin = checkNotNull(waitForStableResumeCard()) {
                    "确认前未能稳定聚焦首页继续观看卡片，candidate=$candidate，${resumeDiagnostics()}"
                }
                preparation.put(JSONObject().put("candidateIndex", candidate).put("step", "openingDetail"))
                device.pressDPadCenter()
                detailOpened = true
                check(device.wait(Until.gone(By.pkg(PACKAGE).desc("首页")), 10_000)) {
                    "确认续播卡后未进入详情页"
                }
                check(device.wait(Until.hasObject(By.pkg(PACKAGE).text(
                    Pattern.compile("立即播放|继续播放|播放 S[0-9]+E[0-9]+"),
                )), 15_000)) { "详情未完成加载" }
                device.waitForIdle()
                // The primary action can appear before series episodes finish loading.
                if (device.wait(Until.hasObject(By.pkg(PACKAGE).text("选集")), 8_000)) break
                returnToOrigin(checkNotNull(origin))
                detailOpened = false
                if (candidate < 7) {
                    device.pressDPadRight()
                    device.waitForIdle()
                }
            }
            assumeTrue("前八张继续观看卡中没有可验收的剧集，未操作播放控件", detailOpened &&
                device.hasObject(By.pkg(PACKAGE).text("选集")))
            for (attempt in 0 until 4) {
                if (focusedEpisode() != null) break
                assertDetail()
                device.pressDPadDown()
                device.waitForIdle()
                // Wait for the asynchronous focus handoff and episode semantics
                // before another Down could move past the episode row.
                if (waitForEpisodeFocus() != null) break
            }
            val initial = requireEpisodeFocus()
            observations.put(observe("initial", initial))

            // Discrete quick repeats and a held key exercise different Android
            // KeyEvent paths. Each sequence contains direction keys only.
            val afterQuickLeft = quickDirections(KeyEvent.KEYCODE_DPAD_LEFT)
            observations.put(observe("quickLeft", afterQuickLeft))
            val afterQuickRight = quickDirections(KeyEvent.KEYCODE_DPAD_RIGHT)
            observations.put(observe("quickRight", afterQuickRight))
            val afterHeldLeft = heldDirection(KeyEvent.KEYCODE_DPAD_LEFT)
            observations.put(observe("heldLeft", afterHeldLeft))
            val afterHeldRight = heldDirection(KeyEvent.KEYCODE_DPAD_RIGHT)
            observations.put(observe("heldRight", afterHeldRight))
            check(setOf(initial, afterQuickLeft, afterQuickRight, afterHeldLeft, afterHeldRight).size > 1) {
                "方向输入没有移动焦点，无法完成多集导航验收"
            }
            returnToOrigin(checkNotNull(origin))
            detailOpened = false
            restored = true
            result = "passed"
        } catch (missing: AssumptionViolatedException) {
            result = "prerequisiteMissing"
            throw missing
        } finally {
            // Back is safe when a checked episode-detail surface remains visible.
            // Never confirm a modal, error, player control or unrecognised screen.
            if (detailOpened && isDetail() && origin != null) {
                returnToOrigin(origin)
                restored = true
            }
            val report = JSONObject()
                .put("status", result)
                .put("sourceCardRestored", restored)
                .put("preparation", preparation)
                .put("observations", observations)
                .put("realMediaPlayed", false)
                .put("playbackControlsConfirmed", false)
                .put("requestCountsMeasured", false)
                .put("visualArtworkVerified", false)
            instrumentation.sendStatus(0, Bundle().apply {
                putString("episodeNavigation", report.toString())
            })
        }
    }

    private fun openHome() {
        device.pressHome()
        instrumentation.context.startActivity(Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(ComponentName(PACKAGE, "$PACKAGE.MainActivity"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        assumeTrue("需要已登录且已加载的首页", device.wait(Until.hasObject(
            By.pkg(PACKAGE).text("详情"),
        ), 20_000))
        device.waitForIdle()
        check(device.hasObject(By.pkg(PACKAGE).desc("首页"))) { "当前不是首页" }
        val focus = requireSingleFocus()
        check(focus.text == "立即播放" || focus.hasObject(By.text("立即播放"))) {
            "首页首焦位置不符，停止导航"
        }
    }

    private fun resumeCardFocused(): Boolean {
        if (device.currentPackageName != PACKAGE ||
            !device.hasObject(By.pkg(PACKAGE).text("继续观看"))) return false
        // The header can leave the accessibility viewport while Home scrolls.
        // Verify the visible resume row and its unique focused card directly.
        // Episode cards use the different progress wording "剩 N 分钟".
        return device.findObjects(By.pkg(PACKAGE).focused(true)).size == 1 &&
            device.hasObject(resumeCardSelector())
    }

    private fun resumeCardSelector() = By.pkg(PACKAGE).focused(true)
        .hasDescendant(By.text(remaining)).hasDescendant(By.desc(nonEmpty))

    private fun waitForStableResumeCard(): String? {
        val deadline = SystemClock.uptimeMillis() + 15_000
        var previousIdentity: String? = null
        var stableSince = 0L
        do {
            val identity = try {
                if (resumeCardFocused()) device.findObject(resumeCardSelector())
                    ?.findObject(By.desc(nonEmpty))?.contentDescription?.takeIf(String::isNotBlank)
                else null
            } catch (_: StaleObjectException) {
                null // A moving LazyRow may replace its accessibility node between reads.
            }
            val now = SystemClock.uptimeMillis()
            if (identity == null || identity != previousIdentity) {
                previousIdentity = identity
                stableSince = now
            } else if (now - stableSince >= 300) {
                return identity
            }
            SystemClock.sleep(50)
        } while (SystemClock.uptimeMillis() < deadline)
        return null
    }

    private fun resumeDiagnostics(): String =
        "currentPackage=${device.currentPackageName}, " +
            "resumeHeading=${device.hasObject(By.pkg(PACKAGE).text("继续观看"))}, " +
            "focusCount=${device.findObjects(By.pkg(PACKAGE).focused(true)).size}, " +
            "resumeFocusCount=${device.findObjects(resumeCardSelector()).size}"

    private fun isDetail(): Boolean =
        !device.hasObject(By.pkg(PACKAGE).desc("首页")) &&
            device.hasObject(By.pkg(PACKAGE).text("选集"))

    private fun assertDetail() {
        check(device.currentPackageName == PACKAGE && isDetail()) {
            "未识别到应用内选集详情页，停止发送方向键"
        }
    }

    private fun singleFocus(): UiObject2? =
        device.findObjects(By.pkg(PACKAGE).focused(true)).singleOrNull()

    private fun requireSingleFocus(): UiObject2 = checkNotNull(singleFocus()) {
        "应用必须具有唯一焦点"
    }

    private fun focusedEpisode(): String? {
        val focus = singleFocus() ?: return null
        return focus.contentDescription?.takeIf { episodeTitle.matcher(it).matches() }
            ?: focus.findObject(By.desc(episodeTitle))?.contentDescription
            ?: focus.text?.takeIf { episodeTitle.matcher(it).matches() }
            ?: focus.findObject(By.text(episodeTitle))?.text
    }

    private fun waitForEpisodeFocus(): String? {
        val deadline = SystemClock.uptimeMillis() + 2_000
        do {
            val episode = try {
                focusedEpisode()
            } catch (_: StaleObjectException) {
                null
            }
            if (episode != null) return episode
            SystemClock.sleep(50)
        } while (SystemClock.uptimeMillis() < deadline)
        return null
    }

    private fun requireEpisodeFocus(): String {
        assertDetail()
        return checkNotNull(focusedEpisode()) { "焦点不在分集卡上，停止发送方向键" }
    }

    private fun quickDirections(keyCode: Int): String {
        requireEpisodeFocus()
        repeat(8) {
            val down = SystemClock.uptimeMillis()
            inject(keyCode, KeyEvent.ACTION_DOWN, down, 0)
            inject(keyCode, KeyEvent.ACTION_UP, down, 0)
            SystemClock.sleep(90)
        }
        return settleAndCheck()
    }

    private fun heldDirection(keyCode: Int): String {
        requireEpisodeFocus()
        val down = SystemClock.uptimeMillis()
        try {
            inject(keyCode, KeyEvent.ACTION_DOWN, down, 0)
            SystemClock.sleep(180)
            for (repeat in 1..14) {
                inject(keyCode, KeyEvent.ACTION_DOWN, down, repeat)
                SystemClock.sleep(90)
            }
        } finally {
            inject(keyCode, KeyEvent.ACTION_UP, down, 0)
        }
        return settleAndCheck()
    }

    private fun inject(keyCode: Int, action: Int, downTime: Long, repeat: Int) {
        check(keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)
        val flags = KeyEvent.FLAG_FROM_SYSTEM or
            (if (action == KeyEvent.ACTION_DOWN && repeat == 1) KeyEvent.FLAG_LONG_PRESS else 0)
        val event = KeyEvent(downTime, SystemClock.uptimeMillis(), action, keyCode, repeat,
            0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, flags, InputDevice.SOURCE_DPAD)
        check(instrumentation.uiAutomation.injectInputEvent(event, false)) { "方向键注入失败" }
    }

    private fun settleAndCheck(): String {
        device.waitForIdle()
        val focused = requireEpisodeFocus()
        val number = focused.substringBefore(" · ")
        check(device.wait(Until.hasObject(By.pkg(PACKAGE).text("播放 $number")), 8_000)) {
            "播放目标与当前聚焦集不一致"
        }
        // The production idle gate is 450 ms. Verify that finishing its work
        // does not move focus back to an earlier request's episode.
        SystemClock.sleep(900)
        device.waitForIdle()
        check(requireEpisodeFocus() == focused) { "停稳后焦点被迟到的数据更改" }
        check(device.hasObject(By.pkg(PACKAGE).text("播放 $number"))) { "停稳后播放目标变化" }
        return focused
    }

    private fun observe(step: String, episode: String): JSONObject = JSONObject()
        .put("step", step)
        .put("episodeNumber", episode.substringBefore(" · "))
        .put("focusRetained", true)

    private fun returnToOrigin(identity: String) {
        check(device.currentPackageName == PACKAGE) { "应用不在前台，停止返回导航" }
        device.pressBack()
        check(device.wait(Until.hasObject(By.pkg(PACKAGE).focused(true)
            .hasDescendant(By.desc(identity))), 10_000)) { "返回后未恢复来源续播卡片" }
        check(waitForStableResumeCard() == identity) {
            "返回后的续播卡片不一致，${resumeDiagnostics()}"
        }
    }
}
