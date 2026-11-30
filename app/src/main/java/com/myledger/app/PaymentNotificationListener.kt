
package com.myledger.app

import android.content.Intent
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

class PaymentNotificationListener : NotificationListenerService() {

    companion object {
        private const val PREF_ALLOWED_APPS = "ledger_allowed_apps_prefs"
        private const val KEY_ALLOWED_PACKAGES = "allowed_packages_csv"
        private const val KEY_DETECTED_PACKAGES = "detected_packages_csv"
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

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        val pkg = sbn.packageName ?: return
        if (pkg == packageName) return

        recordDetectedPackage(pkg)

        val allowedPackages = getAllowedPackages()
        if (allowedPackages.isNotEmpty() && !allowedPackages.contains(pkg)) {
            return
        }

        val extras = sbn.notification?.extras ?: return
        val title = extras.getCharSequence("android.title")?.toString()?.trim() ?: ""
        val bigText = extras.getCharSequence("android.bigText")?.toString()?.trim() ?: ""
        val text = extras.getCharSequence("android.text")?.toString()?.trim() ?: ""
        val body = if (bigText.isNotEmpty()) bigText else text
        val ts = if (sbn.postTime > 0L) sbn.postTime else System.currentTimeMillis()

        if (title.isEmpty() && body.isEmpty()) return

        val combined = listOf(title, body).filter { it.isNotEmpty() }.joinToString("\n")
        val decision = NotificationParser.evaluateFilterDecision(this, combined)

        if (decision == FilterDecision.IGNORE) {
            LedgerStorage.addIgnoredAlert(
                context = this,
                packageName = pkg,
                title = title,
                body = body,
                timestamp = ts
            )
            sendBroadcast(
                Intent("com.myledger.app.UPDATE_LEDGER").apply {
                    setPackage(packageName)
                    putExtra("package_name", pkg)
                }
            )
            return
        }

        if (decision == FilterDecision.UNMATCHED) {
            LedgerStorage.addUnmatchedAlert(
                context = this,
                packageName = pkg,
                title = title,
                body = body,
                timestamp = ts
            )
            sendBroadcast(
                Intent("com.myledger.app.UPDATE_LEDGER").apply {
                    setPackage(packageName)
                    putExtra("package_name", pkg)
                }
            )
            return
        }

        val parsed = NotificationParser.parse(this, title, body)
        if (!parsed.shouldSave || parsed.amount <= 0L) {
            LedgerStorage.addUnmatchedAlert(
                context = this,
                packageName = pkg,
                title = title,
                body = body,
                timestamp = ts
            )
            sendBroadcast(
                Intent("com.myledger.app.UPDATE_LEDGER").apply {
                    setPackage(packageName)
                    putExtra("package_name", pkg)
                }
            )
            return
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
            customTimestamp = ts
        )

        sendBroadcast(
            Intent("com.myledger.app.UPDATE_LEDGER").apply {
                setPackage(packageName)
                putExtra("package_name", pkg)
            }
        )
    }
}
