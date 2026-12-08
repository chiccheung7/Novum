package com.novum.tv.navigation

import androidx.navigation.NavHostController

/** Saved tab stacks retain their ViewModels even after the visible stack is popped. */
internal fun NavHostController.resetForAuthentication(reauthenticate: Boolean = false) {
    clearBackStack<HomeRoute>()
    clearBackStack<FavoritesRoute>()
    clearBackStack<LibrariesRoute>()
    clearBackStack<CalendarRoute>()
    clearBackStack<WatchPartyRoute>()
    clearBackStack<SearchRoute>()
    clearBackStack<SettingsRoute>()
    navigate(LoginRoute(reauthenticate)) {
        popUpTo(graph.id) { inclusive = true }
        launchSingleTop = true
    }
}
