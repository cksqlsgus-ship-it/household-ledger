package com.myledger.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.text.NumberFormat
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

class PaymentNotificationListener : NotificationListenerService() {

    companion object {
        private const val PREF_ALLOWED_APPS = "ledger_allowed_apps_prefs"
        private const val KEY_ALLOWED_PACKAGES = "allowed_packages_csv"
        private const val KEY_DETECTED_PACKAGES = "detected_packages_csv"

        private const val PREF_RECORD_NOTIFY = "ledger_record_notify_prefs"
        private const val KEY_RECORD_NOTIFY_ENABLED = "record_notify_enabled"
        private const val NOTIFY_CHANNEL_ID = "ledger_recorded_channel"
        private val notifyIdSeed = AtomicInteger(3000)

        @Volatile
        private var instance: PaymentNotificationListener? = null

        fun isRecordNotifyEnabled(context: Context): Boolean {
            val prefs = context.getSharedPreferences(PREF_RECORD_NOTIFY, Context.MODE_PRIVATE)
            return prefs.getBoolean(KEY_RECORD_NOTIFY_ENABLED, true)
        }

        fun setRecordNotifyEnabled(context: Context, enabled: Boolean) {
            val prefs = context.getSharedPreferences(PREF_RECORD_NOTIFY, Context.MODE_PRIVATE)
            prefs.edit().putBoolean(KEY_RECORD_NOTIFY_ENABLED, enabled).apply()
        }

        fun hasPostNotificationPermission(context: Context): Boolean {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
        }

        private fun ensureNotificationChannel(context: Context, nm: NotificationManager) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val existing = nm.getNotificationChannel(NOTIFY_CHANNEL_ID)
                if (existing == null) {
                    val channel = NotificationChannel(
                        NOTIFY_CHANNEL_ID,
                        "가계부 자동 기록 알림",
                        NotificationManager.IMPORTANCE_DEFAULT
                    ).apply {
                        description = "결제·입출금 알림이 가계부에 기록되었을 때 상단 알림으로 알려줍니다."
                    }
                    nm.createNotificationChannel(channel)
                }
            }
        }

        fun sendRecordSavedNotification(
            context: Context,
            type: String,
            category: String,
            title: String,
            merchant: String,
            amount: Long,
            fromAccount: String = "",
            paymentMethod: String = "",
            isPending: Boolean = false,
            matchedTemplateName: String = ""
        ): Boolean {
            if (!isRecordNotifyEnabled(context)) return false
            if (!hasPostNotificationPermission(context)) return false

            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return false
            ensureNotificationChannel(context, nm)

            val nf = NumberFormat.getNumberInstance(Locale.KOREA)
            val sign = when (type) {
                "inc" -> "+"
                "trn" -> "⇄ "
                else -> "-"
            }
            val pendingTag = if (isPending && type != "inc") "⏳납부예정 · " else ""
            val displayName = title.trim().ifEmpty { merchant.trim().ifEmpty { "새 내역" } }
            val notifTitle = "[$pendingTag$category] $displayName"

            val line1 = buildString {
                append("$sign${nf.format(amount)}원 기록됨")
                if (matchedTemplateName.isNotBlank()) {
                    append(" · 🧩 $matchedTemplateName")
                }
            }
            val sourcePart = listOf(
                paymentMethod.trim().takeIf { it.isNotEmpty() }?.let { "💳$it" },
                fromAccount.trim().takeIf { it.isNotEmpty() }
            ).filterNotNull().distinct().joinToString(" · ")

            val bodyText = if (sourcePart.isNotEmpty()) "$line1\n$sourcePart" else line1

            val notifId = notifyIdSeed.incrementAndGet()
            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val piFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val contentIntent = PendingIntent.getActivity(context, notifId, openIntent, piFlags)

            val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(context, NOTIFY_CHANNEL_ID)
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(context)
            }

            val notification = builder
                .setSmallIcon(android.R.drawable.ic_menu_agenda)
                .setContentTitle(notifTitle)
                .setContentText(line1)
                .setStyle(Notification.BigTextStyle().bigText(bodyText))
                .setAutoCancel(true)
                .setContentIntent(contentIntent)
                .build()

            return try {
                nm.notify(notifId, notification)
                true
            } catch (_: Exception) {
                false
            }
        }

        fun sendTestNotification(context: Context): Boolean {
            return sendRecordSavedNotification(
                context = context,
                type = "exp",
                category = "테스트",
                title = "가계부 상단 알림 테스트",
                merchant = "가계부",
                amount = 10000L,
                matchedTemplateName = "예시 템플릿"
            )
        }

        fun scanActiveNotifications(context: Context): String {
            val service = instance
                ?: return "알림 감지 서비스가 연결되어 있지 않습니다. 설정에서 알림 접근 권한을 껐다 켜주세요."

            val activeList = try {
                service.activeNotifications ?: emptyArray()
            } catch (_: Exception) {
                return "현재 떠 있는 상단 알림을 읽지 못했습니다."
            }

            if (activeList.isEmpty()) {
                return "현재 상단에 떠 있는 알림이 없습니다."
            }

            val prefs = context.getSharedPreferences(PREF_ALLOWED_APPS, Context.MODE_PRIVATE)
            val allowedRaw = prefs.getString(KEY_ALLOWED_PACKAGES, "").orEmpty()
            val allowedPackages = allowedRaw.split(",", "\n", "|")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toSet()

            var savedCount = 0
            var unmatchedCount = 0
            var ignoredCount = 0
            var scannedCount = 0

            for (sbn in activeList) {
                val res = service.processStatusBarNotification(
                    sbn = sbn,
                    allowedPackages = allowedPackages,
                    ignoreTimeWindowMs = 60_000L,
                    postRecordAlert = false
                )
                when (res) {
                    ProcessResult.SAVED -> {
                        savedCount += 1
                        scannedCount += 1
                    }
                    ProcessResult.UNMATCHED -> {
                        unmatchedCount += 1
                        scannedCount += 1
                    }
                    ProcessResult.IGNORED -> {
                        ignoredCount += 1
                        scannedCount += 1
                    }
                    ProcessResult.SKIPPED -> Unit
                }
            }

            context.sendBroadcast(
                Intent("com.myledger.app.UPDATE_LEDGER").apply {
                    setPackage(context.packageName)
                }
            )

            return if (scannedCount == 0) {
                "상단 알림 ${activeList.size}개를 확인했지만 새로 처리할 대상 알림이 없습니다."
            } else {
                "상단 알림 ${scannedCount}개 처리 완료 (기록 ${savedCount}건 / 보류 ${unmatchedCount}건 / 무시 ${ignoredCount}건)"
            }
        }
    }

    private enum class ProcessResult {
        SAVED,
        UNMATCHED,
        IGNORED,
        SKIPPED
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
    }

    override fun onListenerDisconnected() {
        if (instance === this) {
            instance = null
        }
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    private fun getAllowedPackages(): Set<String> {
        val prefs = getSharedPreferences(PREF_ALLOWED_APPS, MODE_PRIVATE)
        val raw = prefs.getString(KEY_ALLOWED_PACKAGES, "").orEmpty()
        return raw.split(",", "\n", "|")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
    }

    private fun recordDetectedPackage(packageName: String) {
        val cleanPkg = packageName.trim()
        if (cleanPkg.isEmpty()) return
        val prefs = getSharedPreferences(PREF_ALLOWED_APPS, MODE_PRIVATE)
        val raw = prefs.getString(KEY_DETECTED_PACKAGES, "").orEmpty()
        val current = raw.split(",", "\n", "|")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toMutableSet()
        if (current.add(cleanPkg)) {
            prefs.edit().putString(KEY_DETECTED_PACKAGES, current.joinToString(",")).apply()
        }
    }

    private fun isAlreadyRecordedRecently(merchant: String, amount: Long, type: String, ts: Long, windowMs: Long): Boolean {
        val records = LedgerStorage.getRecords(this)
        for (i in 0 until records.length()) {
            val obj = records.optJSONObject(i) ?: continue
            val exTs = obj.optLong("timestamp", 0L)
            val exAmt = obj.optLong("amount", 0L)
            val exType = obj.optString("type", "exp")
            val exMerchant = obj.optString("merchant", obj.optString("desc", "")).trim()
            if (exAmt == amount &&
                exType == type &&
                exMerchant == merchant.trim() &&
                exTs > 0L &&
                kotlin.math.abs(ts - exTs) <= windowMs
            ) {
                return true
            }
        }
        return false
    }

    private fun processStatusBarNotification(
        sbn: StatusBarNotification,
        allowedPackages: Set<String>,
        ignoreTimeWindowMs: Long,
        postRecordAlert: Boolean
    ): ProcessResult {
        val pkg = sbn.packageName ?: return ProcessResult.SKIPPED
        if (pkg == packageName) return ProcessResult.SKIPPED

        recordDetectedPackage(pkg)

        if (allowedPackages.isNotEmpty() && !allowedPackages.contains(pkg)) {
            return ProcessResult.SKIPPED
        }

        val extras = sbn.notification?.extras ?: return ProcessResult.SKIPPED
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()
            ?: extras.getCharSequence("android.title")?.toString()?.trim()
            ?: ""
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()
            ?: extras.getCharSequence("android.bigText")?.toString()?.trim()
            ?: ""
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim()
            ?: extras.getCharSequence("android.text")?.toString()?.trim()
            ?: ""
        val body = if (bigText.isNotEmpty()) bigText else text
        val postedTs = if (sbn.postTime > 0L) sbn.postTime else System.currentTimeMillis()

        if (title.isEmpty() && body.isEmpty()) return ProcessResult.SKIPPED

        val combined = listOf(title, body).filter { it.isNotEmpty() }.joinToString("\n")
        val decision = NotificationParser.evaluateFilterDecision(this, combined)

        if (decision == FilterDecision.IGNORE) {
            LedgerStorage.addIgnoredAlert(
                context = this,
                packageName = pkg,
                title = title,
                body = body,
                timestamp = postedTs
            )
            return ProcessResult.IGNORED
        }

        if (decision == FilterDecision.UNMATCHED) {
            LedgerStorage.addUnmatchedAlert(
                context = this,
                packageName = pkg,
                title = title,
                body = body,
                timestamp = postedTs
            )
            return ProcessResult.UNMATCHED
        }

        val parsed = NotificationParser.parse(this, title, body)
        if (!parsed.shouldSave || parsed.amount <= 0L) {
            LedgerStorage.addUnmatchedAlert(
                context = this,
                packageName = pkg,
                title = title,
                body = body,
                timestamp = postedTs
            )
            return ProcessResult.UNMATCHED
        }

        val effectiveTs = parsed.parsedTimestamp ?: postedTs

        if (isAlreadyRecordedRecently(parsed.merchant, parsed.amount, parsed.type, effectiveTs, ignoreTimeWindowMs)) {
            return ProcessResult.SKIPPED
        }

        LedgerStorage.addOrMergeRecord(
            context = this,
            type = parsed.type,
            category = parsed.category,
            merchant = parsed.merchant,
            fromAccount = parsed.fromAccount,
            toAccount = parsed.toAccount,
            balanceInfo = parsed.balanceInfo,
            item = parsed.itemSummary,
            quantity = parsed.totalQuantity,
            amount = parsed.amount,
            raw = parsed.cleanRawText,
            itemsJson = parsed.itemsJson,
            imagePath = "",
            auto = true,
            customTimestamp = effectiveTs,
            title = parsed.title,
            paymentMethod = parsed.paymentMethod,
            isPending = parsed.isPending,
            matchedTemplateId = parsed.matchedTemplateId,
            matchedTemplateName = parsed.matchedTemplateName
        )

        if (postRecordAlert) {
            sendRecordSavedNotification(
                context = this,
                type = parsed.type,
                category = parsed.category,
                title = parsed.title,
                merchant = parsed.merchant,
                amount = parsed.amount,
                fromAccount = parsed.fromAccount,
                paymentMethod = parsed.paymentMethod,
                isPending = parsed.isPending,
                matchedTemplateName = parsed.matchedTemplateName
            )
        }

        return ProcessResult.SAVED
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        instance = this
        sbn ?: return
        val pkg = sbn.packageName ?: return
        if (pkg == packageName) return

        val allowedPackages = getAllowedPackages()
        val res = processStatusBarNotification(
            sbn = sbn,
            allowedPackages = allowedPackages,
            ignoreTimeWindowMs = 60_000L,
            postRecordAlert = true
        )
        if (res != ProcessResult.SKIPPED) {
            sendBroadcast(
                Intent("com.myledger.app.UPDATE_LEDGER").apply {
                    setPackage(packageName)
                    putExtra("package_name", pkg)
                }
            )
        }
    }
}
