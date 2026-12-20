package com.ghostvault.app

import android.app.Notification
import android.app.Person
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.util.concurrent.ConcurrentHashMap

class GhostNotificationService : NotificationListenerService() {

    companion object {
        @Volatile
        var isConnected: Boolean = false
    }

    private lateinit var db: ChatDbHelper

    private val appPackages = mapOf(
        "com.whatsapp" to "whatsapp",
        "com.whatsapp.w4b" to "whatsapp",
        "com.instagram.android" to "instagram",
        "com.instagram.lite" to "instagram",
        "org.telegram.messenger" to "telegram",
        "org.telegram.messenger.web" to "telegram",
        "org.thunderdog.challegram" to "telegram",
        "com.facebook.orca" to "facebook",
        "com.facebook.mlite" to "facebook",
        "com.facebook.katana" to "facebook"
    )

    private val deletedKeywords = listOf(
        "this message was deleted",
        "message was deleted",
        "a message was deleted",
        "you deleted this message",
        "deleted a message",
        "unsent a message"
    )

    private val ignoredSenders = setOf(
        "whatsapp",
        "whatsapp business",
        "instagram",
        "telegram",
        "messenger",
        "facebook"
    )

    // Double "A message was deleted" entry rokne ke liye
    private val lastDeletedMap = ConcurrentHashMap<String, Long>()
    // Same notification re-post duplicate rokne ke liye
    private val lastMessageMap = ConcurrentHashMap<String, Pair<String, Long>>()
    // Active notification key se exact sender yaad rakhne ke liye (message aur delete alert ek hi chat mein rakhne ko)
    private val activeNotificationSenders = ConcurrentHashMap<String, String>()

    override fun onCreate() {
        super.onCreate()
        db = ChatDbHelper(this)
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        isConnected = true
        notifyListenerState(true)
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        isConnected = false
        notifyListenerState(false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                requestRebind(ComponentName(this, GhostNotificationService::class.java))
            } catch (_: Exception) {}
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        try {
            isConnected = true
            if (sbn == null) return
            val pkg = sbn.packageName ?: return
            val appKey = appPackages[pkg] ?: return

            val prefs = getSharedPreferences("gv_prefs", Context.MODE_PRIVATE)
            if (!prefs.getBoolean("capture_$appKey", true)) return

            val notification = sbn.notification ?: return
            if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

            val extras = notification.extras ?: return
            val notifKey = sbn.key
            val extractedSender = extractSender(appKey, extras)
            val text = extractMessageText(extras)

            if (extractedSender.isBlank() || text.isBlank()) return
            if (ignoredSenders.contains(extractedSender.lowercase())) return
            if (isSystemStatusText(text)) return

            val isDeleted = deletedKeywords.any { text.contains(it, ignoreCase = true) }

            if (isDeleted) {
                val targetSender = if (!notifKey.isNullOrBlank()) {
                    activeNotificationSenders[notifKey] ?: extractedSender
                } else {
                    extractedSender
                }
                recordDeletedMessage(appKey, targetSender, sbn.postTime)
                return
            }

            if (text.contains("new messages", ignoreCase = true) && text.any { it.isDigit() }) return

            if (!notifKey.isNullOrBlank()) {
                if (activeNotificationSenders.size > 400) {
                    activeNotificationSenders.clear()
                }
                activeNotificationSenders[notifKey] = extractedSender
            }

            val msgKey = "$appKey|$extractedSender"
            val now = System.currentTimeMillis()
            val prev = lastMessageMap[msgKey]
            if (prev != null && prev.first == text && (now - prev.second < 3_000L || prev.second == sbn.postTime)) {
                return
            }
            lastMessageMap[msgKey] = Pair(text, now)

            db.insertMessage(
                appKey = appKey,
                sender = extractedSender,
                message = text,
                timestamp = sbn.postTime,
                isDeleted = false
            )

            notifyNewMessage(appKey, extractedSender)
        } catch (_: Exception) {}
    }

    override fun onNotificationRemoved(
        sbn: StatusBarNotification?,
        rankingMap: RankingMap?,
        reason: Int
    ) {
        try {
            if (sbn == null) return
            val notifKey = sbn.key
            val rememberedSender = if (!notifKey.isNullOrBlank()) {
                activeNotificationSenders.remove(notifKey)
            } else {
                null
            }

            val pkg = sbn.packageName ?: return
            val appKey = appPackages[pkg] ?: return

            // Charon apps (WhatsApp, Facebook, Instagram, Telegram) ke liye
            if (reason != REASON_APP_CANCEL) return

            val prefs = getSharedPreferences("gv_prefs", Context.MODE_PRIVATE)
            if (!prefs.getBoolean("capture_$appKey", true)) return

            val notification = sbn.notification ?: return
            if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

            val extras = notification.extras ?: return
            val sender = if (!rememberedSender.isNullOrBlank()) {
                rememberedSender
            } else {
                extractSender(appKey, extras)
            }
            if (sender.isBlank() || ignoredSenders.contains(sender.lowercase())) return

            recordDeletedMessage(appKey, sender, System.currentTimeMillis())
        } catch (_: Exception) {}
    }

    private fun extractSender(appKey: String, extras: Bundle): String {
        val convTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim().orEmpty()
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()

        // WhatsApp ka purana stable logic bilkul same rahega
        if (appKey == "whatsapp") {
            val chosen = if (convTitle.isNotBlank()) convTitle else title
            return cleanSenderName(chosen)
        }

        // Instagram, Facebook, Telegram ke liye asli sender nikalne ka smart logic
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()
        val isGroup = extras.getBoolean("android.isGroupConversation", false)

        // Facebook aur Telegram group chats mein group ka naam safe rakhein
        if (isGroup && appKey != "instagram" && convTitle.isNotBlank() &&
            !ignoredSenders.contains(convTitle.lowercase()) &&
            (subText.isBlank() || !convTitle.equals(subText, ignoreCase = true))
        ) {
            return stripAccountPrefix(cleanSenderName(convTitle), subText, appKey, isGroup)
        }

        // 1. Pehle MessagingStyle (EXTRA_MESSAGES) ke andar se asli bhejne wale ka naam nikalein
        val msgSender = extractSenderFromMessagingStyle(extras)
        if (msgSender.isNotBlank() &&
            !ignoredSenders.contains(msgSender.lowercase()) &&
            (subText.isBlank() || !msgSender.equals(subText, ignoreCase = true))
        ) {
            return stripAccountPrefix(cleanSenderName(msgSender), subText, appKey, isGroup)
        }

        // 2. Agar title mein asli naam hai (aur wo khud ka account ya app name nahi hai)
        if (title.isNotBlank() &&
            !ignoredSenders.contains(title.lowercase()) &&
            (subText.isBlank() || !title.equals(subText, ignoreCase = true))
        ) {
            return stripAccountPrefix(cleanSenderName(title), subText, appKey, isGroup)
        }

        // 3. Agar title mein account ka naam aaya hai, to text ke "Name: message" se naam nikalein
        val prefixSender = extractSenderPrefixFromText(extras)
        if (prefixSender.isNotBlank() &&
            (subText.isBlank() || !prefixSender.equals(subText, ignoreCase = true))
        ) {
            return stripAccountPrefix(cleanSenderName(prefixSender), subText, appKey, isGroup)
        }

        // 4. Final fallback: agar andar kahin naam na mile to upar wala hi use karein
        val fallback = if (convTitle.isNotBlank()) convTitle else title
        return stripAccountPrefix(cleanSenderName(fallback), subText, appKey, isGroup)
    }

    private fun stripAccountPrefix(
        name: String,
        subText: String,
        appKey: String,
        isGroup: Boolean
    ): String {
        var result = name.trim()
        if (result.isBlank()) return result

        // Multi-account prefix (subText) agar aage juda ho to hata dein (Instagram, Telegram, Facebook)
        if (subText.isNotBlank()) {
            val escapedSub = Regex.escape(subText.trim())
            val subPrefixRegex = Regex("^${escapedSub}\\s*[:\\-·|]\\s*(.+)$", RegexOption.IGNORE_CASE)
            val subMatch = subPrefixRegex.find(result)
            if (subMatch != null) {
                val cleaned = subMatch.groupValues[1].trim()
                if (cleaned.isNotBlank() && !ignoredSenders.contains(cleaned.lowercase())) {
                    result = cleaned
                }
            }
        }

        // "account_handle: sender" format se account prefix hata kar sirf asli sender rakhein
        if (appKey == "instagram" || !isGroup) {
            val colonIdx = result.indexOf(": ")
            if (colonIdx > 0 && colonIdx < result.length - 2) {
                val left = result.substring(0, colonIdx).trim()
                val right = result.substring(colonIdx + 2).trim()
                val isSingleHandle = left.isNotBlank() && !left.any { it.isWhitespace() }
                if (isSingleHandle && right.isNotBlank() && !ignoredSenders.contains(right.lowercase())) {
                    result = right
                }
            }
        }

        return result.trim()
    }

    @Suppress("DEPRECATION")
    private fun extractSenderFromMessagingStyle(extras: Bundle): String {
        val parcels = extras.getParcelableArray(Notification.EXTRA_MESSAGES) ?: return ""
        for (i in parcels.indices.reversed()) {
            val bundle = parcels[i] as? Bundle ?: continue
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                try {
                    val person = bundle.getParcelable<Person>("sender_person")
                    val personName = person?.name?.toString()?.trim().orEmpty()
                    if (personName.isNotBlank()) return personName
                } catch (_: Exception) {}
            }
            val legacySender = bundle.getCharSequence("sender")?.toString()?.trim().orEmpty()
            if (legacySender.isNotBlank()) return legacySender
        }
        return ""
    }

    private fun extractSenderPrefixFromText(extras: Bundle): String {
        val rawText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val idx = rawText.indexOf(": ")
        if (idx in 2..35) {
            val candidate = rawText.substring(0, idx).trim()
            val lower = candidate.lowercase()
            if (candidate.isNotBlank() &&
                !lower.contains("http") &&
                !ignoredSenders.contains(lower) &&
                candidate.any { it.isLetter() }
            ) {
                return candidate
            }
        }
        return ""
    }

    private fun cleanSenderName(raw: String): String {
        return raw
            .replace(Regex("\\s*\\(\\d+\\s+messages?\\)$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s*\\(\\d+\\s+unread.*\\)$", RegexOption.IGNORE_CASE), "")
            .trim()
    }

    private fun extractMessageText(extras: Bundle): String {
        val rawText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()

        if (deletedKeywords.any { rawText.contains(it, ignoreCase = true) }) return rawText
        if (deletedKeywords.any { bigText.contains(it, ignoreCase = true) }) return bigText

        val fromMessagingStyle = extractFromMessagingStyle(extras)
        if (fromMessagingStyle.isNotBlank()) return fromMessagingStyle
        if (bigText.isNotBlank()) return bigText
        return rawText
    }

    @Suppress("DEPRECATION")
    private fun extractFromMessagingStyle(extras: Bundle): String {
        val parcels = extras.getParcelableArray(Notification.EXTRA_MESSAGES) ?: return ""
        for (i in parcels.indices.reversed()) {
            val bundle = parcels[i] as? Bundle ?: continue
            val msg = bundle.getCharSequence("text")?.toString()?.trim().orEmpty()
            if (msg.isNotBlank()) return msg
        }
        return ""
    }

    private fun isSystemStatusText(text: String): Boolean {
        val lower = text.lowercase()
        return lower.contains("checking for new messages") ||
            lower.contains("backup in progress") ||
            lower.contains("chat backup") ||
            lower.contains("finished backup")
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

        notifyNewMessage(appKey, sender)
    }

    private fun notifyNewMessage(appKey: String, sender: String) {
        val broadcast = Intent("com.ghostvault.NEW_MESSAGE").apply {
            setPackage(packageName)
            putExtra("appKey", appKey)
            putExtra("sender", sender)
        }
        sendBroadcast(broadcast)
    }

    private fun notifyListenerState(connected: Boolean) {
        val broadcast = Intent("com.ghostvault.LISTENER_STATE").apply {
            setPackage(packageName)
            putExtra("connected", connected)
        }
        sendBroadcast(broadcast)
    }
}
