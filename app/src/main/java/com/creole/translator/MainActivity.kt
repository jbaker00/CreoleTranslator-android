package com.creole.translator

import android.Manifest
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.gms.ads.MobileAds
import com.google.android.ump.ConsentInformation
import com.google.android.ump.ConsentRequestParameters
import com.google.android.ump.UserMessagingPlatform
import com.google.android.play.core.review.ReviewManagerFactory
import com.creole.translator.data.AnalyticsManager
import com.creole.translator.data.AppAvailabilityManager
import com.creole.translator.ui.AppDisabledScreen
import com.creole.translator.ui.ConsentManager
import com.creole.translator.ui.HistoryScreen
import com.creole.translator.ui.PhrasebookScreen
import com.creole.translator.ui.InterstitialAdManager
import com.creole.translator.ui.MainScreen
import com.creole.translator.ui.MainViewModel
import com.creole.translator.ui.RewardedAdManager
import com.creole.translator.ui.Screen
import com.creole.translator.ui.SettingsScreen
import com.creole.translator.ui.theme.CreoleTranslatorTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()
    private val interstitialAdManager by lazy { InterstitialAdManager(this) }
    private val rewardedAdManager by lazy { RewardedAdManager(this) }
    private lateinit var consentInformation: ConsentInformation

    private val requestMicPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            // Permission denied; MainScreen will show an error when user tries to record
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleDeepLink(intent)
    }

    // creoletranslator://phrasebook — mirrors iOS ContentView.onOpenURL.
    private fun handleDeepLink(intent: Intent?) {
        val uri = intent?.data ?: return
        if (intent.action != Intent.ACTION_VIEW || uri.scheme != "creoletranslator") return
        AnalyticsManager.logDeepLinkOpen(uri.host ?: "")
        if (uri.host == "phrasebook") viewModel.openPhrasebookFromLink()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Edge-to-edge: lets BannerAd respect gesture nav insets. Must run
        // before super.onCreate so the window is configured before the
        // decor view is created. Replaces the deprecated
        // WindowCompat.setDecorFitsSystemWindows, which Play Console flags
        // on API 35+.
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        AnalyticsManager.init(this)
        AppAvailabilityManager.init(this)

        // Predictive back is enabled via AndroidManifest android:enableOnBackInvokedCallback.
        // System back returns to Main from History / Settings / Phrasebook. On Main
        // the callback is off, so back leaves the app as usual. (Before 1.14 it
        // turned itself off for good after the first back on Main; once Android
        // kept the activity alive, back on Phrasebook then left the app.)
        val backToMain = object : androidx.activity.OnBackPressedCallback(false) {
            override fun handleOnBackPressed() { viewModel.showMain() }
        }
        onBackPressedDispatcher.addCallback(this, backToMain)
        lifecycleScope.launch {
            viewModel.currentScreen.collect { backToMain.isEnabled = it != Screen.MAIN }
        }

        // A due interstitial shows only as the user changes screens. Before ads
        // are initialized (consent pending) nothing can be due, and touching the
        // lazy manager would load an ad too early.
        viewModel.screenChangeGate = { proceed ->
            if (ConsentManager.isAdsInitialized()) {
                interstitialAdManager.showAtBreak(this, viewModel.isSpeaking.value, proceed)
            } else {
                proceed()
            }
        }

        // UMP consent must be requested BEFORE MobileAds.initialize per Google
        requestConsentAndInitAds()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.interstitialEvent.collect {
                    interstitialAdManager.translationCompleted()
                }
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.reviewEvent.collect {
                    delay(1000)
                    val manager = ReviewManagerFactory.create(this@MainActivity)
                    manager.requestReviewFlow().addOnSuccessListener { info ->
                        manager.launchReviewFlow(this@MainActivity, info)
                    }
                }
            }
        }

        // Only on a fresh launch: after rotation the intent is the same and the
        // ViewModel already holds the screen the user navigated to since.
        if (savedInstanceState == null) handleDeepLink(intent)

        if (!viewModel.hasMicPermission()) {
            requestMicPermission.launch(Manifest.permission.RECORD_AUDIO)
        }

        setContent {
            CreoleTranslatorTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    val currentScreen by viewModel.currentScreen.collectAsState()
                    val isAppDisabled by viewModel.isAppDisabled.collectAsState()

                    if (isAppDisabled) {
                        val disabledMessage by viewModel.disabledMessage.collectAsState()
                        AppDisabledScreen(disabledMessage)
                    } else {
                        when (currentScreen) {
                            Screen.MAIN -> MainScreen(viewModel, rewardedAdManager)
                            Screen.HISTORY -> HistoryScreen(viewModel)
                            Screen.PHRASEBOOK -> PhrasebookScreen(viewModel)
                            Screen.SETTINGS -> SettingsScreen(viewModel)
                        }
                    }
                }
            }
        }
    }

    private fun requestConsentAndInitAds() {
        val params = ConsentRequestParameters.Builder().build()
        consentInformation = UserMessagingPlatform.getConsentInformation(this)
        consentInformation.requestConsentInfoUpdate(
            this,
            params,
            {
                UserMessagingPlatform.loadAndShowConsentFormIfRequired(this) { _ ->
                    // Consent gathered (or not required) — safe to init ads.
                    initMobileAds()
                }
            },
            { _ ->
                // Consent info update failed — proceed with limited ads rather than no ads
                initMobileAds()
            }
        )
        // If consent was already gathered on a prior launch, canRequestAds is true
        // and we still need to init (loadAndShow will be no-op and still calls init via success above)
        // No extra init here to avoid double-init
    }

    private fun initMobileAds() {
        MobileAds.initialize(this) {}
        // Re-initialize signal for ConsentManager if needed elsewhere
        ConsentManager.onAdsInitialized()
    }

    override fun onStart() {
        super.onStart()
        interstitialAdManager.appForegrounded()
        // A new day's free HD voice plays show up without relaunching.
        viewModel.hdCredits.refresh()
    }

    override fun onStop() {
        super.onStop()
        interstitialAdManager.appBackgrounded()
    }

    override fun onDestroy() {
        // The gate holds this activity; a rotated activity sets its own.
        viewModel.screenChangeGate = null
        super.onDestroy()
    }
}
