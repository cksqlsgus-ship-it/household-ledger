package com.myledger.app

import android.app.Notification
import android.content.Context
import android.content.Intent
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

class PaymentNotificationListener : NotificationListenerService() {

    companion object {
        private const val PREF_ALLOWED_APPS = "ledger_allowed_apps_prefs"
        private const val KEY_ALLOWED_PACKAGES = "allowed_packages_csv"
        private const val KEY_DETECTED_PACKAGES = "detected_packages_csv"

        @Volatile
        private var instance: PaymentNotificationListener? = null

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
                    ignoreTimeWindowMs = 60_000L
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
        ignoreTimeWindowMs: Long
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
            customTimestamp = effectiveTs
        )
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
            ignoreTimeWindowMs = 60_000L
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
