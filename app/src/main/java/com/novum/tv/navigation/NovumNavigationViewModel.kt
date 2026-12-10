package com.novum.tv.navigation

import androidx.lifecycle.ViewModel
import com.novum.tv.data.repository.MediaRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

/** Capability lookup remains shared with the pages and follows the active provider. */
@HiltViewModel
class NovumNavigationViewModel @Inject constructor(
    private val repository: MediaRepository,
) : ViewModel() {
    val nativeFeaturesAvailable: Boolean get() = repository.supportsNativeFeatures()
}
