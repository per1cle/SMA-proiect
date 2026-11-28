package com.example.smishsmashsmosh.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Patterns
import com.example.smishsmashsmosh.MainActivity

class SmishNotificationListenerService : NotificationListenerService() {

    companion object {
        private const val ALERT_CHANNEL_ID = "smish_auto_alert_channel"
        private const val ALERT_NOTIFICATION_BASE_ID = 7200

        @Volatile
        var instance: SmishNotificationListenerService? = null
            private set

        @Volatile
        var autoScanEnabled: Boolean = false

        private var lastProcessedSignature: String = ""
        private var lastProcessedTimestamp: Long = 0L

        private val SMS_PACKAGES = setOf(
            "com.google.android.apps.messaging",
            "com.android.mms",
            "com.samsung.android.messaging",
            "com.android.messaging",
            "com.OnePlus.mms",
            "com.miui.mms"
        )

        private val EMAIL_PACKAGES = setOf(
            "com.google.android.gm",
            "com.microsoft.office.outlook",
            "com.yahoo.mobile.client.android.mail",
            "com.samsung.android.email.provider",
            "ch.protonmail.android",
            "com.fsck.k9"
        )

        fun showAutoVerdictNotification(
            context: Context,
            status: String,
            title: String,
            subtitle: String,
            advice: String
        ) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    ALERT_CHANNEL_ID,
                    "Alerte Automate SmishSmashSmosh",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Avertizari automate la primirea unui SMS sau Email suspect"
                    enableVibration(true)
                    lightColor = Color.RED
                }
                nm.createNotificationChannel(channel)
            }

            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                0,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val accentColor = when (status) {
                "DANGER" -> Color.parseColor("#DC2626")
                "SUSPICIOUS" -> Color.parseColor("#D97706")
                "SAFE" -> Color.parseColor("#15803D")
                else -> Color.parseColor("#4F46E5")
            }

            val fullText = if (subtitle.isNotBlank()) "$subtitle\n$advice" else advice

            val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(context, ALERT_CHANNEL_ID)
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(context)
            }

            val notification = builder
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle("SmishSmashSmosh: $title")
                .setContentText(fullText)
                .setStyle(Notification.BigTextStyle().bigText(fullText))
                .setColor(accentColor)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .build()

            val notifId = ALERT_NOTIFICATION_BASE_ID + (System.currentTimeMillis() % 500).toInt()
            nm.notify(notifId, notification)
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        if (instance === this) {
            instance = null
        }
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null || !autoScanEnabled) return

        val pkg = sbn.packageName ?: return
        if (pkg == packageName) return

        val notification = sbn.notification ?: return
        // Ignoram notificarile de tip grup-sumar sau ongoing (ex. apel in curs, download)
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        if ((notification.flags and Notification.FLAG_ONGOING_EVENT) != 0) return

        val isEmail = EMAIL_PACKAGES.contains(pkg) ||
            pkg.contains("mail", ignoreCase = true) ||
            pkg.contains("gm", ignoreCase = true) ||
            pkg.contains("outlook", ignoreCase = true)

        val isSms = !isEmail && (
            SMS_PACKAGES.contains(pkg) ||
                pkg.contains("messaging", ignoreCase = true) ||
                pkg.contains("mms", ignoreCase = true) ||
                pkg.contains("sms", ignoreCase = true) ||
                notification.category == Notification.CATEGORY_MESSAGE
            )

        if (!isSms && !isEmail) return

        val extras = notification.extras ?: return
        val rawTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()
            ?: extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim()
            ?: ""
        val rawText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim() ?: ""
        val rawBigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim() ?: ""
        val rawSubText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim() ?: ""

        // Extragem si din EXTRA_MESSAGES daca este o notificare de tip MessagingStyle
        val messageLines = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            @Suppress("DEPRECATION")
            val parcelables = extras.getParcelableArray(Notification.EXTRA_MESSAGES)
            if (parcelables != null) {
                for (p in parcelables) {
                    val bundle = p as? android.os.Bundle ?: continue
                    val msgText = bundle.getCharSequence("text")?.toString()?.trim()
                    if (!msgText.isNullOrBlank()) {
                        messageLines.add(msgText)
                    }
                }
            }
        }

        val detectedType = if (isEmail) "EMAIL" else "SMS"
        val sender = rawTitle.takeIf { it.isNotBlank() }

        var subject: String? = null
        val bodyText: String

        if (isEmail) {
            // In Gmail: EXTRA_TEXT este adesea subiectul, iar EXTRA_BIG_TEXT este "Subiect\nCorp email"
            if (rawBigText.isNotBlank() && rawText.isNotBlank() && rawBigText != rawText) {
                subject = rawText
                bodyText = if (rawBigText.startsWith(rawText)) {
                    rawBigText.removePrefix(rawText).trimStart('\n', ' ', '-', ':').ifBlank { rawBigText }
                } else {
                    rawBigText
                }
            } else {
                subject = rawSubText.takeIf { it.isNotBlank() && !it.contains("@") }
                bodyText = rawBigText.ifBlank { rawText }
            }
        } else {
            bodyText = when {
                messageLines.isNotEmpty() -> messageLines.last()
                rawBigText.isNotBlank() -> rawBigText
                else -> rawText
            }
        }

        if (bodyText.length < 3) return
        val lowerBody = bodyText.lowercase()
        if (lowerBody == "new message" || lowerBody == "mesaj nou" || lowerBody.contains("syncing mail")) {
            return
        }

        // Anti-duplicat in fereastra de 4 secunde pentru aceeasi notificare
        val signature = "$pkg|$sender|$subject|$bodyText"
        val now = System.currentTimeMillis()
        if (signature == lastProcessedSignature && (now - lastProcessedTimestamp) < 4000L) {
            return
        }
        lastProcessedSignature = signature
        lastProcessedTimestamp = now

        val links = extractLinks(bodyText)

        val content = ExtractedScreenContent(
            packageName = pkg,
            detectedType = detectedType,
            sender = sender,
            subject = subject,
            bodyText = bodyText,
            links = links
        )

        FloatingBubbleModule.emitIncomingNotificationToJS(content)
    }

    private fun extractLinks(text: String): List<String> {
        val found = linkedSetOf<String>()
        val matcher = Patterns.WEB_URL.matcher(text)
        while (matcher.find()) {
            val url = matcher.group()?.trim() ?: continue
            if (url.length >= 4) {
                found.add(url)
            }
        }
        return found.toList()
    }
}
