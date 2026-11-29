package com.novum.tv.ui.component

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NovumToastControllerTest {
    @Test
    fun stoppingClearsTheVisibleMessageAndDiscardsBackgroundMessages() {
        val owner = Owner(Lifecycle.State.STARTED)
        val controller = NovumToastController()
        val detach = controller.attachHost(owner.lifecycle)
        controller.show("播放设置已保存")
        assertNotNull(controller.current.value)

        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        assertNull(controller.current.value)
        controller.show("后台完成的旧操作")
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        assertNull("Returning to the app must not replay either message", controller.current.value)

        controller.show("重新打开后的新操作")
        assertEquals("重新打开后的新操作", controller.current.value?.text)
        detach()
    }

    @Test
    fun leavingTheHostClearsSingletonStateBeforeAReplacementHostStarts() {
        val controller = NovumToastController()
        controller.show("宿主出现之前")
        val first = Owner(Lifecycle.State.STARTED)
        val detach = controller.attachHost(first.lifecycle)
        assertNull(controller.current.value)
        controller.show("退出时的消息")

        detach()
        assertNull(controller.current.value)
        controller.show("没有界面时的消息")
        val replacement = Owner(Lifecycle.State.STARTED)
        val detachReplacement = controller.attachHost(replacement.lifecycle)
        assertNull(controller.current.value)
        detachReplacement()
    }

    @Test
    fun oldActivityCleanupCannotClearANewActivitysToast() {
        val controller = NovumToastController()
        val old = Owner(Lifecycle.State.STARTED)
        val detachOld = controller.attachHost(old.lifecycle)
        controller.show("旧Activity")
        val replacement = Owner(Lifecycle.State.STARTED)
        val detachReplacement = controller.attachHost(replacement.lifecycle)
        controller.show("新Activity")

        old.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        detachOld()
        assertEquals("新Activity", controller.current.value?.text)
        detachReplacement()
    }

    @Test
    fun aStaleDismissCannotClearANewerToastEvenWhenItsTextMatches() {
        val controller = NovumToastController()
        val owner = Owner(Lifecycle.State.CREATED)
        val detach = controller.attachHost(owner.lifecycle)
        controller.show("已保存")
        assertNull(controller.current.value)
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        controller.show("已保存")
        val first = requireNotNull(controller.current.value)
        controller.show("已保存")
        val second = requireNotNull(controller.current.value)
        assertNotEquals(first.id, second.id)

        controller.dismiss(first.id)
        assertEquals(second, controller.current.value)
        controller.dismiss(second.id)
        assertNull(controller.current.value)
        detach()
    }

    private class Owner(initialState: Lifecycle.State) : LifecycleOwner {
        val registry = LifecycleRegistry(this).apply { currentState = initialState }
        override val lifecycle: Lifecycle get() = registry
    }
}
