package com.novum.tv.ui

import com.novum.tv.data.settings.AppSettings
import com.novum.tv.data.settings.SettingsRepository
import com.novum.tv.testing.FakeSettingsRepository
import com.novum.tv.testing.MainDispatcherRule
import kotlinx.coroutines.flow.flow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class AppearanceViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun settingsReadFailureKeepsTheEntryErrorScreenUsable() {
        val repository = object : SettingsRepository by FakeSettingsRepository() {
            override val settings = flow<AppSettings> {
                throw IllegalStateException("settings could not be read")
            }
        }

        val model = AppearanceViewModel(repository)

        assertEquals(1f, model.uiScale.value)
    }

    @Test
    fun readsTheSavedScale() {
        val model = AppearanceViewModel(FakeSettingsRepository(AppSettings(uiScale = 1.3f)))

        assertEquals(1.3f, model.uiScale.value)
    }
}
