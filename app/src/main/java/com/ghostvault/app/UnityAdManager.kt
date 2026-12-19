package com.ghostvault.app

import android.app.Activity
import com.unity3d.ads.IUnityAdsInitializationListener
import com.unity3d.ads.IUnityAdsLoadListener
import com.unity3d.ads.IUnityAdsShowListener
import com.unity3d.ads.UnityAds
import com.unity3d.ads.UnityAdsShowOptions

class UnityAdManager(
    private val activity: Activity,
    private val adBrain: SmartAdBrain
) {

    private var isInitialized = false
    private var isInitializing = false

    fun initialize(testMode: Boolean = true) {
        val gameId = adBrain.getUnityGameId().trim()
        if (gameId.isEmpty() || isInitialized || isInitializing) return

        isInitializing = true
        UnityAds.initialize(
            activity.applicationContext,
            gameId,
            testMode,
            object : IUnityAdsInitializationListener {
                override fun onInitializationComplete() {
                    isInitialized = true
                    isInitializing = false
                }

                override fun onInitializationFailed(
                    error: UnityAds.UnityAdsInitializationError?,
                    message: String?
                ) {
                    isInitializing = false
                }
            }
        )
    }

    fun showInterstitial(onClosed: () -> Unit = {}) {
        if (!adBrain.canShowInterstitial() || !isInitialized) {
            onClosed()
            return
        }

        val placementId = adBrain.getInterstitialId()
        UnityAds.load(placementId, object : IUnityAdsLoadListener {
            override fun onUnityAdsAdLoaded(id: String) {
                UnityAds.show(
                    activity,
                    id,
                    UnityAdsShowOptions(),
                    object : IUnityAdsShowListener {
                        override fun onUnityAdsShowFailure(
                            id: String,
                            error: UnityAds.UnityAdsShowError,
                            message: String
                        ) {
                            onClosed()
                        }

                        override fun onUnityAdsShowStart(id: String) {
                            adBrain.markInterstitialShown()
                        }

                        override fun onUnityAdsShowClick(id: String) {}

                        override fun onUnityAdsShowComplete(
                            id: String,
                            state: UnityAds.UnityAdsShowCompletionState
                        ) {
                            onClosed()
                        }
                    }
                )
            }

            override fun onUnityAdsFailedToLoad(
                id: String,
                error: UnityAds.UnityAdsLoadError,
                message: String
            ) {
                onClosed()
            }
        })
    }

    fun showRewarded(onRewarded: (Boolean) -> Unit) {
        if (!adBrain.shouldShowAds() || !isInitialized) {
            onRewarded(true)
            return
        }

        val placementId = adBrain.getRewardedId()
        UnityAds.load(placementId, object : IUnityAdsLoadListener {
            override fun onUnityAdsAdLoaded(id: String) {
                UnityAds.show(
                    activity,
                    id,
                    UnityAdsShowOptions(),
                    object : IUnityAdsShowListener {
                        override fun onUnityAdsShowFailure(
                            id: String,
                            error: UnityAds.UnityAdsShowError,
                            message: String
                        ) {
                            onRewarded(false)
                        }

                        override fun onUnityAdsShowStart(id: String) {}
                        override fun onUnityAdsShowClick(id: String) {}

                        override fun onUnityAdsShowComplete(
                            id: String,
                            state: UnityAds.UnityAdsShowCompletionState
                        ) {
                            onRewarded(state == UnityAds.UnityAdsShowCompletionState.COMPLETED)
                        }
                    }
                )
            }

            override fun onUnityAdsFailedToLoad(
                id: String,
                error: UnityAds.UnityAdsLoadError,
                message: String
            ) {
                onRewarded(false)
            }
        })
    }
}
