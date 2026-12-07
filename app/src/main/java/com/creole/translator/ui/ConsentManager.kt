package com.creole.translator.ui

import android.app.Activity
import com.google.android.ump.UserMessagingPlatform
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Thin helper for UMP consent — mirrors iOS DataPrivacyConsent + ATT flow.
 * Call [showPrivacyOptions] from Settings to let users revoke/change consent.
 */
object ConsentManager {
    private var adsInitialized = false

    private val _adsReady = MutableStateFlow(false)
    /** True once MobileAds.initialize has run (after the UMP consent flow). */
    val adsReady: StateFlow<Boolean> = _adsReady.asStateFlow()

    fun onAdsInitialized() {
        adsInitialized = true
        _adsReady.value = true
    }

    fun showPrivacyOptions(activity: Activity, onComplete: (Boolean) -> Unit = {}) {
        UserMessagingPlatform.showPrivacyOptionsForm(activity) { error ->
            onComplete(error == null)
        }
    }

    fun isAdsInitialized() = adsInitialized
}
