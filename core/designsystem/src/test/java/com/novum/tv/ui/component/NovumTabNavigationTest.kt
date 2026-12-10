package com.novum.tv.ui.component

import org.junit.Assert.assertEquals
import org.junit.Test

class NovumTabNavigationTest {
    @Test
    fun tabsFollowContentOrderAndHideUhdOnlyPagesForEmby() {
        assertEquals(
            listOf(
                NovumNavTab.Home,
                NovumNavTab.Libraries,
                NovumNavTab.Favorites,
                NovumNavTab.Search,
                NovumNavTab.Settings,
            ),
            visibleNovumTabs(showCalendar = false, showWatchParty = false),
        )
        assertEquals(
            listOf(
                NovumNavTab.Home,
                NovumNavTab.Libraries,
                NovumNavTab.Favorites,
                NovumNavTab.Calendar,
                NovumNavTab.WatchParty,
                NovumNavTab.Search,
                NovumNavTab.Settings,
            ),
            visibleNovumTabs(showCalendar = true, showWatchParty = true),
        )
    }
}
