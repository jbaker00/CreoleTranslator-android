package com.creole.translator.ui

/**
 * Shared retry schedule for failed ad loads (banner, interstitial, rewarded).
 *
 * Every ad load in the app fires on a cold start that is also doing the UMP
 * consent round-trip and the Play Age Signals check, so a transient failure
 * (SDK not initialized yet, airplane mode, no fill) must never be the last
 * word — without a retry the slot stays empty for the rest of the session.
 */
internal object AdRetryBackoff {
    const val BASE_DELAY_MS = 5_000L
    const val MAX_DELAY_MS = 60_000L

    /**
     * Delay before retry number [attempt] (1-based): 5s, 10s, 20s, 40s,
     * then 60s capped. Attempts below 1 get the base delay.
     */
    fun delayForAttempt(attempt: Int): Long {
        if (attempt < 1) return BASE_DELAY_MS
        val shift = (attempt - 1).coerceAtMost(10)
        return (BASE_DELAY_MS shl shift).coerceAtMost(MAX_DELAY_MS)
    }
}
