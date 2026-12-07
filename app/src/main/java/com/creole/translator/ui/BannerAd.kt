package com.creole.translator.ui

import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.creole.translator.BuildConfig
import com.creole.translator.data.AnalyticsManager
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.LoadAdError

// Google's test unit in debug — clicking real ads on our own devices risks AdMob invalid-traffic flags.
private const val TEST_BANNER_AD_UNIT_ID = "ca-app-pub-3940256099942544/9214589741"
private const val PROD_BANNER_AD_UNIT_ID = "ca-app-pub-7871017136061682/5853776375"
private val BANNER_AD_UNIT_ID = if (BuildConfig.DEBUG) TEST_BANNER_AD_UNIT_ID else PROD_BANNER_AD_UNIT_ID

// Adaptive anchored banner — pays significantly more than fixed BANNER (320x50)
// and respects gesture navigation insets so ads don't sit in the swipe zone.
//
// AdMob "Site Behavior: Navigation" (Nov 8 and Nov 20 2026, sample version 1.1 only):
// ads must not sit where they could be mistaken for app navigation. The banner
// lives in its own visually separate strip — 24dp clear gap above it, divider
// on top, distinct background, 12dp gap above the ad — so it never reads as
// part of the app's controls and
// a tap aimed at content can't land on it. Mirrors iOS ContentView's banner
// (Divider overlay + tertiarySystemBackground).
@Composable
fun BannerAd(modifier: Modifier = Modifier) {
    // 1.13: Just talk moved the mic, "Ekri" and
    // "Type instead" to the bottom of the screen, a few dp above this strip.
    // Keep a clear 24dp of plain background between any app control and the
    // ad strip on every screen, plus 12dp inside the strip above the ad.
    Column(modifier = modifier.fillMaxWidth()) {
        Spacer(Modifier.height(24.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .windowInsetsPadding(WindowInsets.navigationBars)
        ) {
            HorizontalDivider()
            Spacer(Modifier.height(12.dp))
            AdaptiveBanner()
        }
    }
}

/** Owns one AdView's load state: first load waits for SDK init, failures retry
 * with backoff instead of leaving the strip empty for the rest of the screen. */
private class BannerController {
    var adView: AdView? = null
    var loaded = false
    var attempt = 0
    private val handler = Handler(Looper.getMainLooper())
    private var pendingRetry: Runnable? = null

    fun requestLoad() {
        val view = adView ?: return
        if (loaded) return
        view.loadAd(AdRequests.build())
    }

    fun onLoaded(size: AdSize) {
        loaded = true
        attempt = 0
        cancelRetry()
        Log.d("BannerAd", "Loaded adaptive banner ${size.width}x${size.height}")
    }

    fun onFailed(error: LoadAdError) {
        loaded = false
        attempt++
        Log.w("BannerAd", "Failed to load (attempt $attempt): ${error.message} code=${error.code}")
        AnalyticsManager.logAdLoadFailed("banner", error.code, attempt)
        cancelRetry()
        val retry = Runnable { requestLoad() }
        pendingRetry = retry
        handler.postDelayed(retry, AdRetryBackoff.delayForAttempt(attempt))
    }

    fun sizeChanged() {
        loaded = false
        cancelRetry()
    }

    fun cancelRetry() {
        pendingRetry?.let { handler.removeCallbacks(it) }
        pendingRetry = null
    }
}

@Composable
private fun AdaptiveBanner() {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    // Width in dp for adaptive sizing (screen width minus window insets is handled by scaffold)
    val screenWidthDp = configuration.screenWidthDp
    // MobileAds.initialize runs after the UMP consent flow; loading before it
    // completes is a wasted request, so the first load waits for the signal.
    val adsReady by ConsentManager.adsReady.collectAsState()
    val controller = remember { BannerController() }

    // AdView.resume/pause keep the webview's timers tied to the activity, and
    // destroy() releases it — Google's docs require all three.
    DisposableEffect(context) {
        val lifecycle = (context as? LifecycleOwner)?.lifecycle
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> controller.adView?.resume()
                Lifecycle.Event.ON_PAUSE -> controller.adView?.pause()
                else -> Unit
            }
        }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer) }
    }

    LaunchedEffect(adsReady) {
        if (adsReady) controller.requestLoad()
    }

    AndroidView(
        modifier = Modifier.fillMaxWidth(),
        factory = { ctx ->
            AdView(ctx).apply {
                val adaptiveSize = AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(
                    ctx, screenWidthDp
                )
                setAdSize(adaptiveSize)
                adUnitId = BANNER_AD_UNIT_ID
                controller.adView = this
                adListener = object : AdListener() {
                    override fun onAdFailedToLoad(error: LoadAdError) = controller.onFailed(error)
                    override fun onAdLoaded() = controller.onLoaded(adaptiveSize)
                }
                // No loadAd here — LaunchedEffect above fires the first load
                // once the SDK is initialized, then only retries reload.
            }
        },
        update = { adView ->
            // Recompute on rotation / config change
            val adaptiveSize = AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(
                context, screenWidthDp
            )
            if (adView.adSize?.width != adaptiveSize.width || adView.adSize?.height != adaptiveSize.height) {
                controller.sizeChanged()
                adView.setAdSize(adaptiveSize)
                if (adsReady) adView.loadAd(AdRequests.build())
            }
        },
        onRelease = { adView ->
            controller.cancelRetry()
            controller.adView = null
            adView.destroy()
        }
    )
}
