package com.creole.translator.ui

import android.app.Activity
import android.content.Context
import android.os.SystemClock
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.creole.translator.BuildConfig
import com.creole.translator.data.AnalyticsManager
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback

// An interstitial becomes due every INTERSTITIAL_INTERVAL successful translations,
// capped per session and spaced by a minimum time gap.
//
// 1.14 (AdMob "Site Behavior: Navigation", Dec 11 2026, third time): the ad is
// no longer shown the moment a translation appears. AdMob's interstitial rules
// forbid ads that pop up "right after a new page loads" or while the user is
// absorbed in a task, and ask for them only at logical breaks. A due ad now
// waits for the next screen change (Main <-> History / Phrasebook / Settings)
// and is shown as that change happens, so the translation the user asked for
// is never covered. Never on app open, deep link, or exit.
class InterstitialAdManager(private val context: Context) {

    companion object {
        const val INTERSTITIAL_INTERVAL = 4
        const val MAX_PER_SESSION = 6
        const val MIN_MS_BETWEEN_SHOWS = 120_000L
        // Android keeps the process alive across long pauses; without this,
        // heavy users hit the session cap once and never see interstitials again.
        const val SESSION_RESET_AFTER_BACKGROUND_MS = 30L * 60 * 1000

        // Google's test unit in debug — clicking real ads on our own devices risks AdMob invalid-traffic flags.
        private const val TEST_AD_UNIT_ID = "ca-app-pub-3940256099942544/1033173712"
        private const val PROD_AD_UNIT_ID = "ca-app-pub-7871017136061682/7673641342"
        private val AD_UNIT_ID = if (BuildConfig.DEBUG) TEST_AD_UNIT_ID else PROD_AD_UNIT_ID
    }

    private var interstitialAd: InterstitialAd? = null
    private var translationsSinceLastShow = 0
    private var shownThisSession = 0
    private var lastShownAtMs: Long? = null
    private var backgroundedAtMs: Long? = null
    // The screen change waiting on the ad that is being presented.
    private var pendingProceed: (() -> Unit)? = null

    init { preload() }

    fun appBackgrounded() {
        backgroundedAtMs = SystemClock.elapsedRealtime()
    }

    fun appForegrounded() {
        val bg = backgroundedAtMs ?: return
        if (SystemClock.elapsedRealtime() - bg < SESSION_RESET_AFTER_BACKGROUND_MS) return
        translationsSinceLastShow = 0
        shownThisSession = 0
        lastShownAtMs = null
    }

    /** Call after each successful translation. Only counts; never shows an ad. */
    fun translationCompleted() {
        translationsSinceLastShow++
    }

    private val isDue: Boolean get() = translationsSinceLastShow >= INTERSTITIAL_INTERVAL

    /**
     * Call at a logical break: the user asked to change screens. Shows a due ad
     * as the change happens, then runs [proceed] (the screen change itself).
     * [proceed] always runs exactly once, ad or no ad. Pass [isSpeaking] so an
     * ad never cuts off a spoken translation.
     */
    fun showAtBreak(activity: Activity, isSpeaking: Boolean, proceed: () -> Unit) {
        if (pendingProceed != null || !isDue) {
            proceed()
            return
        }
        val spacedOut = lastShownAtMs?.let {
            SystemClock.elapsedRealtime() - it >= MIN_MS_BETWEEN_SHOWS
        } ?: true
        val skipReason = when {
            shownThisSession >= MAX_PER_SESSION -> "max_per_session"
            isSpeaking -> "is_speaking"
            !spacedOut -> "min_spacing"
            interstitialAd == null -> "not_loaded"
            else -> null
        }
        if (skipReason != null) {
            AnalyticsManager.logInterstitialSkipped(skipReason)
            if (interstitialAd == null) preload()
            proceed()
            return
        }
        pendingProceed = proceed
        interstitialAd?.show(activity)
    }

    private fun runPendingProceed() {
        val proceed = pendingProceed ?: return
        pendingProceed = null
        proceed()
    }

    private fun preload() {
        InterstitialAd.load(
            context,
            AD_UNIT_ID,
            AdRequest.Builder().build(),
            object : InterstitialAdLoadCallback() {
                override fun onAdLoaded(ad: InterstitialAd) {
                    interstitialAd = ad
                    ad.fullScreenContentCallback = object : FullScreenContentCallback() {
                        // Count only when the ad actually reaches the screen, so a
                        // failed presentation doesn't burn a session slot.
                        override fun onAdShowedFullScreenContent() {
                            val count = translationsSinceLastShow
                            shownThisSession++
                            translationsSinceLastShow = 0
                            lastShownAtMs = SystemClock.elapsedRealtime()
                            AnalyticsManager.logInterstitialShown(count, shownThisSession)
                            // The next screen loads behind the ad, so closing the
                            // ad lands the user where they were going.
                            runPendingProceed()
                        }
                        override fun onAdDismissedFullScreenContent() {
                            interstitialAd = null
                            runPendingProceed()
                            preload()
                        }
                        override fun onAdFailedToShowFullScreenContent(error: AdError) {
                            interstitialAd = null
                            runPendingProceed()
                            preload()
                        }
                    }
                }
                override fun onAdFailedToLoad(error: LoadAdError) {
                    interstitialAd = null
                }
            }
        )
    }
}
