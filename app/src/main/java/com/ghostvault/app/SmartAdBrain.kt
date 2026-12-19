package com.ghostvault.app

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class SmartAdBrain(private val context: Context) {

    private val prefs = context.getSharedPreferences("gv_prefs", Context.MODE_PRIVATE)
    private val configUrl = "https://ghostvault-config.soniamit85221156.workers.dev"

    init {
        if (!prefs.contains("first_install_ts")) {
            prefs.edit().putLong("first_install_ts", System.currentTimeMillis()).apply()
        }
    }

    fun fetchRemoteConfig(onComplete: (String) -> Unit) {
        Thread {
            try {
                val url = URL(configUrl)
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 6000
                    readTimeout = 6000
                }
                if (conn.responseCode == 200) {
                    val response = conn.inputStream.bufferedReader().use { it.readText() }
                    val json = JSONObject(response)
                    prefs.edit().apply {
                        putInt("latest_version", json.optInt("latest_version", 1))
                        putString("update_url", json.optString("update_url", ""))
                        putInt("free_trial_days", json.optInt("free_trial_days", 3))
                        putBoolean("ads_enabled", json.optBoolean("ads_enabled", true))
                        putString("unity_game_id", json.optString("unity_game_id", ""))
                        putString("ad_interstitial_id", json.optString("ad_interstitial_id", "Interstitial_Android"))
                        putString("ad_rewarded_id", json.optString("ad_rewarded_id", "Rewarded_Android"))
                        apply()
                    }
                    onComplete(response)
                    return@Thread
                }
            } catch (_: Exception) {
            }
            onComplete(getCachedConfigJson())
        }.start()
    }

    fun getCachedConfigJson(): String {
        val obj = JSONObject().apply {
            put("latest_version", prefs.getInt("latest_version", 1))
            put("update_url", prefs.getString("update_url", ""))
            put("free_trial_days", prefs.getInt("free_trial_days", 3))
            put("ads_enabled", prefs.getBoolean("ads_enabled", true))
            put("is_trial_active", isTrialActive())
            put("should_show_ads", shouldShowAds())
            put("days_remaining", getTrialDaysRemaining())
        }
        return obj.toString()
    }

    fun isTrialActive(): Boolean {
        val installTs = prefs.getLong("first_install_ts", System.currentTimeMillis())
        val trialDays = prefs.getInt("free_trial_days", 3)
        val elapsedMs = System.currentTimeMillis() - installTs
        val trialMs = trialDays * 24L * 60L * 60L * 1000L
        return elapsedMs < trialMs
    }

    fun getTrialDaysRemaining(): Int {
        val installTs = prefs.getLong("first_install_ts", System.currentTimeMillis())
        val trialDays = prefs.getInt("free_trial_days", 3)
        val elapsedDays = (System.currentTimeMillis() - installTs) / (24L * 60L * 60L * 1000L)
        return (trialDays - elapsedDays).toInt().coerceAtLeast(0)
    }

    fun shouldShowAds(): Boolean {
        val adsEnabled = prefs.getBoolean("ads_enabled", true)
        return adsEnabled && !isTrialActive()
    }

    fun getUnityGameId(): String = prefs.getString("unity_game_id", "") ?: ""
    fun getInterstitialId(): String = prefs.getString("ad_interstitial_id", "Interstitial_Android") ?: "Interstitial_Android"
    fun getRewardedId(): String = prefs.getString("ad_rewarded_id", "Rewarded_Android") ?: "Rewarded_Android"

    fun canShowInterstitial(minGapSeconds: Long = 120L): Boolean {
        if (!shouldShowAds()) return false
        val lastShown = prefs.getLong("last_interstitial_ts", 0L)
        val now = System.currentTimeMillis()
        return (now - lastShown) >= (minGapSeconds * 1000L)
    }

    fun markInterstitialShown() {
        prefs.edit().putLong("last_interstitial_ts", System.currentTimeMillis()).apply()
    }
}
