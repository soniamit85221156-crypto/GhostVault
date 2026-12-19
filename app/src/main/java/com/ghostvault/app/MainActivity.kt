package com.ghostvault.app

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var db: ChatDbHelper
    private lateinit var networkGuard: NetworkGuard
    private lateinit var adBrain: SmartAdBrain
    private lateinit var adManager: UnityAdManager

    private val messageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            runOnUiThread {
                webView.evaluateJavascript(
                    "if(window.onNewGhostMessage) window.onNewGhostMessage();",
                    null
                )
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        db = ChatDbHelper(this)
        networkGuard = NetworkGuard(this)
        adBrain = SmartAdBrain(this)
        adManager = UnityAdManager(this, adBrain)

        webView = WebView(this)
        setContentView(webView)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = true
            cacheMode = WebSettings.LOAD_DEFAULT
        }

        webView.webChromeClient = WebChromeClient()
                webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url?.toString() ?: return false
                if (url.startsWith("whatsapp://") || url.startsWith("https://wa.me/")) {
                    return try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        true
                    } catch (_: Exception) {
                        false
                    }
                }
                return false
            }
                }
                
        webView.addJavascriptInterface(GhostBridge(), "AndroidBridge")

        webView.loadUrl("file:///android_asset/index.html")

        networkGuard.startMonitoring { isOnline ->
            runOnUiThread {
                webView.evaluateJavascript(
                    "if(window.onNetworkChange) window.onNetworkChange($isOnline);",
                    null
                )
            }
        }

        adBrain.fetchRemoteConfig { configJson ->
            runOnUiThread {
                adManager.initialize(testMode = false)
                val escaped = JSONObject.quote(configJson)
                webView.evaluateJavascript(
                    "if(window.onRemoteConfig) window.onRemoteConfig($escaped);",
                    null
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val filter = IntentFilter("com.ghostvault.NEW_MESSAGE")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(messageReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(messageReceiver, filter)
        }
        val enabled = isNotificationAccessGranted()
        webView.evaluateJavascript(
            "if(window.onPermissionStatus) window.onPermissionStatus($enabled);",
            null
        )
    }

    override fun onPause() {
        super.onPause()
        try {
            unregisterReceiver(messageReceiver)
        } catch (_: Exception) {}
    }

    override fun onDestroy() {
        networkGuard.stopMonitoring()
        super.onDestroy()
    }

    private fun isNotificationAccessGranted(): Boolean {
        return NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)
    }

    inner class GhostBridge {

        @JavascriptInterface
        fun getChats(): String = db.getChatsJson()

        @JavascriptInterface
        fun getMessages(appKey: String, sender: String): String =
            db.getMessagesForChatJson(appKey, sender)

        @JavascriptInterface
        fun clearChats() {
            db.clearAllChats()
        }

        @JavascriptInterface
        fun addRecentNumber(phone: String) {
            db.addRecentNumber(phone)
        }

        @JavascriptInterface
        fun getRecentNumbers(): String = db.getRecentNumbersJson()

        @JavascriptInterface
        fun openWhatsAppChat(phone: String) {
            val clean = phone.replace(Regex("[^0-9]"), "")
            if (clean.isEmpty()) return
            db.addRecentNumber(clean)
            runOnUiThread {
                try {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$clean"))
                    startActivity(intent)
                } catch (_: Exception) {}
            }
        }

        @JavascriptInterface
        fun isNotificationAccessEnabled(): Boolean = isNotificationAccessGranted()

        @JavascriptInterface
        fun openNotificationSettings() {
            runOnUiThread {
                try {
                    startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                } catch (_: Exception) {}
            }
        }

        @JavascriptInterface
        fun setCaptureEnabled(appKey: String, enabled: Boolean) {
            getSharedPreferences("gv_prefs", Context.MODE_PRIVATE)
                .edit()
                .putBoolean("capture_$appKey", enabled)
                .apply()
        }

        @JavascriptInterface
        fun isCaptureEnabled(appKey: String): Boolean {
            return getSharedPreferences("gv_prefs", Context.MODE_PRIVATE)
                .getBoolean("capture_$appKey", true)
        }

        @JavascriptInterface
        fun isOnline(): Boolean = networkGuard.isOnline()

        @JavascriptInterface
        fun getConfig(): String = adBrain.getCachedConfigJson()

        @JavascriptInterface
        fun showInterstitial() {
            runOnUiThread { adManager.showInterstitial() }
        }

        @JavascriptInterface
        fun showRewarded() {
            runOnUiThread {
                adManager.showRewarded { rewarded ->
                    webView.evaluateJavascript(
                        "if(window.onRewardResult) window.onRewardResult($rewarded);",
                        null
                    )
                }
            }
        }
    }
}
