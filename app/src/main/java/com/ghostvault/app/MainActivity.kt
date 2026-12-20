// GhostVault v1.0 - Smart Setup & Brand Detection Build
package com.ghostvault.app

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var db: ChatDbHelper
    private lateinit var networkGuard: NetworkGuard
    private lateinit var adBrain: SmartAdBrain
    private lateinit var adManager: UnityAdManager

    private val mainHandler = Handler(Looper.getMainLooper())
    private var recoveryDialog: AlertDialog? = null
    private var userDismissedRecovery = false
    private var rebindAttempts = 0

    private val messageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                "com.ghostvault.NEW_MESSAGE" -> {
                    runOnUiThread {
                        webView.evaluateJavascript(
                            "if(window.onNewGhostMessage) window.onNewGhostMessage();",
                            null
                        )
                    }
                }
                "com.ghostvault.LISTENER_STATE" -> {
                    val connected = intent.getBooleanExtra("connected", false)
                    if (connected) {
                        runOnUiThread {
                            rebindAttempts = 0
                            userDismissedRecovery = false
                            if (recoveryDialog?.isShowing == true) {
                                recoveryDialog?.dismiss()
                                Toast.makeText(
                                    this@MainActivity,
                                    "GhostVault capture reconnected",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    }
                }
            }
        }
    }

    private val rebindCheckRunnable = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed) return
            if (!isNotificationAccessGranted() || GhostNotificationService.isConnected) {
                rebindAttempts = 0
                return
            }

            if (rebindAttempts < 2) {
                rebindAttempts++
                triggerServiceRebind()
                mainHandler.postDelayed(this, 2500L)
            } else if (!userDismissedRecovery && recoveryDialog?.isShowing != true) {
                showServiceRecoveryDialog()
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
        val filter = IntentFilter().apply {
            addAction("com.ghostvault.NEW_MESSAGE")
            addAction("com.ghostvault.LISTENER_STATE")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(messageReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(messageReceiver, filter)
        }

        val enabled = isNotificationAccessGranted()
        val batteryOk = isBatteryOptimizationIgnored()
        webView.evaluateJavascript(
            "if(window.onPermissionStatus) window.onPermissionStatus($enabled);",
            null
        )
        webView.evaluateJavascript(
            "if(window.onBatteryStatus) window.onBatteryStatus($batteryOk);",
            null
        )
        // Background mein aaye naye messages turant refresh karein
        webView.evaluateJavascript(
            "if(window.onNewGhostMessage) window.onNewGhostMessage();",
            null
        )

        // Auto-heal: agar permission ON hai lekin service disconnected hai to khud reconnect karein
        if (enabled && !GhostNotificationService.isConnected) {
            rebindAttempts = 0
            triggerServiceRebind()
            mainHandler.removeCallbacks(rebindCheckRunnable)
            mainHandler.postDelayed(rebindCheckRunnable, 2500L)
        } else if (GhostNotificationService.isConnected) {
            recoveryDialog?.dismiss()
        }
    }

    override fun onPause() {
        super.onPause()
        mainHandler.removeCallbacks(rebindCheckRunnable)
        try {
            unregisterReceiver(messageReceiver)
        } catch (_: Exception) {}
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(rebindCheckRunnable)
        recoveryDialog?.dismiss()
        networkGuard.stopMonitoring()
        super.onDestroy()
    }

    private fun isNotificationAccessGranted(): Boolean {
        return NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)
    }

    private fun isBatteryOptimizationIgnored(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                pm?.isIgnoringBatteryOptimizations(packageName) == true
            } catch (_: Exception) {
                false
            }
        } else {
            true
        }
    }

    private fun getDeviceInfoJson(): String {
        val mfg = (Build.MANUFACTURER ?: "").lowercase()
        val br = (Build.BRAND ?: "").lowercase()
        val combined = "$mfg $br"
        val brandKey = when {
            combined.contains("xiaomi") || combined.contains("redmi") || combined.contains("poco") -> "xiaomi"
            combined.contains("samsung") -> "samsung"
            combined.contains("vivo") || combined.contains("iqoo") -> "vivo"
            combined.contains("oppo") || combined.contains("realme") || combined.contains("oneplus") -> "oppo"
            else -> "other"
        }
        val brandLabel = when (brandKey) {
            "xiaomi" -> "Xiaomi / Redmi / Poco"
            "samsung" -> "Samsung"
            "vivo" -> "Vivo / iQOO"
            "oppo" -> "Realme / Oppo / OnePlus"
            else -> "Android"
        }
        return JSONObject().apply {
            put("brandKey", brandKey)
            put("brandLabel", brandLabel)
            put("sdkInt", Build.VERSION.SDK_INT)
            put("isAndroid13Plus", Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
            put("batteryUnrestricted", isBatteryOptimizationIgnored())
        }.toString()
    }

    private fun triggerServiceRebind() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                NotificationListenerService.requestRebind(
                    ComponentName(this, GhostNotificationService::class.java)
                )
            } catch (_: Exception) {}
        }
    }

    private fun openAppBatterySettings() {
        try {
            val intent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null)
            )
            startActivity(intent)
        } catch (_: Exception) {}
    }

    private fun openAutostartSettings() {
        val intents = listOf(
            Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")),
            Intent().setComponent(ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity")),
            Intent().setComponent(ComponentName("com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity")),
            Intent().setComponent(ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity")),
            Intent().setComponent(ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"))
        )
        for (intent in intents) {
            try {
                startActivity(intent)
                return
            } catch (_: Exception) {}
        }
        openAppBatterySettings()
    }

    private fun showServiceRecoveryDialog() {
        recoveryDialog = AlertDialog.Builder(this)
            .setTitle("Reconnect Message Capture")
            .setMessage(
                "Android paused GhostVault's background service (common after an app update or battery saving).\n\n" +
                    "1. Tap 'Fix Notification' and switch GhostVault OFF then ON.\n" +
                    "2. Tap 'Battery / Autostart' and set Battery to No restrictions."
            )
            .setCancelable(true)
            .setPositiveButton("Fix Notification") { _, _ ->
                userDismissedRecovery = false
                try {
                    startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                } catch (_: Exception) {}
            }
            .setNeutralButton("Battery / Autostart") { _, _ ->
                userDismissedRecovery = false
                openAppBatterySettings()
            }
            .setNegativeButton("Later") { dialog, _ ->
                userDismissedRecovery = true
                dialog.dismiss()
            }
            .show()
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
        fun openWhatsAppChatWithMessage(phone: String, message: String) {
            val clean = phone.replace(Regex("[^0-9]"), "")
            if (clean.isEmpty()) return
            db.addRecentNumber(clean)
            runOnUiThread {
                try {
                    val encoded = Uri.encode(message)
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$clean?text=$encoded"))
                    startActivity(intent)
                } catch (_: Exception) {}
            }
        }

        @JavascriptInterface
        fun isNotificationAccessEnabled(): Boolean = isNotificationAccessGranted()

        @JavascriptInterface
        fun isListenerConnected(): Boolean = GhostNotificationService.isConnected

        @JavascriptInterface
        fun isBatteryUnrestricted(): Boolean = isBatteryOptimizationIgnored()

        @JavascriptInterface
        fun getDeviceInfo(): String = getDeviceInfoJson()

        @JavascriptInterface
        fun forceRebindListener() {
            runOnUiThread { triggerServiceRebind() }
        }

        @JavascriptInterface
        fun openNotificationSettings() {
            runOnUiThread {
                try {
                    startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                } catch (_: Exception) {}
            }
        }

        @JavascriptInterface
        fun openAppInfoSettings() {
            runOnUiThread { openAppBatterySettings() }
        }

        @JavascriptInterface
        fun openAutostart() {
            runOnUiThread { openAutostartSettings() }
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
