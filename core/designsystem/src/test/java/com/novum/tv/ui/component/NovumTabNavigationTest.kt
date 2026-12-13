package com.novum.tv.ui.component

import org.junit.Assert.assertEquals
import org.junit.Test

class NovumTabNavigationTest {
    @Test
    fun tabsFollowContentOrderAndHideUhdOnlyPagesForEmbyAndJellyfin() {
        assertEquals(
            listOf(
                NovumNavTab.Home,
                NovumNavTab.Libraries,
                NovumNavTab.Search,
                NovumNavTab.Favorites,
                NovumNavTab.Settings,
            ),
            visibleNovumTabs(showCalendar = false, showWatchParty = false),
        )
        assertEquals(
            listOf(
                NovumNavTab.Home,
                NovumNavTab.Libraries,
                NovumNavTab.Search,
                NovumNavTab.Favorites,
                NovumNavTab.Calendar,
                NovumNavTab.WatchParty,
                NovumNavTab.Settings,
            ),
            visibleNovumTabs(showCalendar = true, showWatchParty = true),
        )
    }
}
