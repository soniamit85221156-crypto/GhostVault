package com.ghostvault.app

import android.app.Notification
import android.content.Context
import android.content.Intent
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

class GhostNotificationService : NotificationListenerService() {

    private lateinit var db: ChatDbHelper

    private val appPackages = mapOf(
        "com.whatsapp" to "whatsapp",
        "com.whatsapp.w4b" to "whatsapp",
        "com.instagram.android" to "instagram",
        "org.telegram.messenger" to "telegram",
        "com.facebook.orca" to "facebook",
        "com.facebook.katana" to "facebook"
    )

    private val deletedKeywords = listOf(
        "this message was deleted",
        "message was deleted",
        "you deleted this message",
        "deleted a message",
        "unsent a message"
    )

    // Double "A message was deleted" entry rokne ke liye
    private val lastDeletedMap = HashMap<String, Long>()

    override fun onCreate() {
        super.onCreate()
        db = ChatDbHelper(this)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val pkg = sbn.packageName ?: return
        val appKey = appPackages[pkg] ?: return

        val prefs = getSharedPreferences("gv_prefs", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("capture_$appKey", true)) return

        val notification = sbn.notification ?: return
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val extras = notification.extras ?: return
        val sender = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim().orEmpty()

        if (sender.isBlank() || text.isBlank()) return
        if (text.contains("new messages", ignoreCase = true) && text.any { it.isDigit() }) return

        val isDeleted = deletedKeywords.any { text.contains(it, ignoreCase = true) }

        if (isDeleted) {
            recordDeletedMessage(appKey, sender, sbn.postTime)
            return
        }

        db.insertMessage(
            appKey = appKey,
            sender = sender,
            message = text,
            timestamp = sbn.postTime,
            isDeleted = false
        )

        val broadcast = Intent("com.ghostvault.NEW_MESSAGE").apply {
            setPackage(packageName)
            putExtra("appKey", appKey)
            putExtra("sender", sender)
        }
        sendBroadcast(broadcast)
    }

    override fun onNotificationRemoved(
        sbn: StatusBarNotification?,
        rankingMap: RankingMap?,
        reason: Int
    ) {
        if (sbn == null) return
        val pkg = sbn.packageName ?: return
        val appKey = appPackages[pkg] ?: return

        // Ab charon apps (WhatsApp, Facebook, Instagram, Telegram) ke liye
        if (reason != REASON_APP_CANCEL) return

        val prefs = getSharedPreferences("gv_prefs", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("capture_$appKey", true)) return

        val notification = sbn.notification ?: return
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val extras = notification.extras ?: return
        val sender = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        if (sender.isBlank()) return

        recordDeletedMessage(appKey, sender, System.currentTimeMillis())
    }

    private fun recordDeletedMessage(appKey: String, sender: String, timestamp: Long) {
        val key = "$appKey|$sender"
        val now = System.currentTimeMillis()
        val lastTime = lastDeletedMap[key] ?: 0L

        // Agar 15 second ke andar usi sender ka delete alert dubara aaye to ignore karein
        if (now - lastTime < 15_000L) return
        lastDeletedMap[key] = now

        db.insertMessage(
            appKey = appKey,
            sender = sender,
            message = "A message was deleted",
            timestamp = timestamp,
            isDeleted = true
        )

        val broadcast = Intent("com.ghostvault.NEW_MESSAGE").apply {
            setPackage(packageName)
            putExtra("appKey", appKey)
            putExtra("sender", sender)
        }
        sendBroadcast(broadcast)
    }
}
