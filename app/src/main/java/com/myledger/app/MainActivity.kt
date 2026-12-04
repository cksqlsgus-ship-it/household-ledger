package com.myledger.app

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
private fun Context.sp(base: Float): Float = base * LedgerStorage.getFontScale(this)
private fun Context.roundBg(color: Int, radiusDp: Int): GradientDrawable {
    return GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
    }
}

class MainActivity : Activity() {

    companion object {
        private const val REQ_PICK_IMAGE = 1001
        private const val PREF_ALLOWED_APPS = "ledger_allowed_apps_prefs"
        private const val KEY_ALLOWED_PACKAGES = "allowed_packages_csv"
        private const val KEY_DETECTED_PACKAGES = "detected_packages_csv"
    }

    private data class ModeOption(
        val code: String,
        val koreanLabel: String
    )

    private data class FieldExtractorInputs(
        val options: List<ModeOption>,
        val spinner: Spinner,
        val valueEdit: EditText,
        val startEdit: EditText,
        val endEdit: EditText
    )

    private data class SubItemDraft(
        var name: String,
        var qty: Int,
        var amount: Long,
        var category: String
    )

    private data class DetailedItemInput(
        val nameEdit: EditText,
        val qtyEdit: EditText,
        val catSpinner: Spinner,
        val amtEdit: EditText
    )

    private data class ExcludeRangeDraft(
        var start: String,
        var end: String
    )

    private data class InstalledAppEntry(
        val label: String,
        val packageName: String,
        val icon: Drawable?,
        val isAutoDetected: Boolean
    )

    private lateinit var rootLayout: LinearLayout
    private lateinit var contentHost: FrameLayout
    private lateinit var navDivider: View
    private lateinit var bottomNavBar: LinearLayout

    private var currentTab = "all"
    private var selectedAccountId: String? = null
    private var selectedAnalysisCategory = "전체"
    private var currentQuery = ""
    private var isSearchExpanded = false

    private var isUnmatchedExpanded = false
    private var isIgnoredExpanded = false

    private var lastAllScrollY = 0
    private var lastAnalysisRightScrollY = 0
    private var activeAllScrollView: ScrollView? = null
    private var activeAnalysisRightScrollView: ScrollView? = null

    private val pieIncludedCategories = linkedSetOf(
        "식비", "카페/간식", "쇼핑/생활", "교통/차량", "구독/통신", "의료/건강", "고정 지출", "기타"
    )

    private var filterStartMillis: Long? = null
    private var filterEndMillis: Long? = null

    private var pendingImagePath: String = ""
    private var dialogImageView: ImageView? = null

    private val updateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val incomingPkg = intent?.getStringExtra("package_name")?.trim().orEmpty()
            if (incomingPkg.isNotEmpty()) {
                recordDetectedPackage(incomingPkg)
            }
            refreshUI()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val isDark = LedgerStorage.isDarkMode(this)
        setTheme(
            if (isDark) android.R.style.Theme_Material_NoActionBar
            else android.R.style.Theme_Material_Light_NoActionBar
        )
        super.onCreate(savedInstanceState)

        LedgerStorage.ensureDefaultRules(this)
        LedgerStorage.ensureDefaultEmailPeriod(this)

        rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        contentHost = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        rootLayout.addView(contentHost)

        navDivider = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1))
        }
        rootLayout.addView(navDivider)

        bottomNavBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(8), dp(8), dp(8), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        rootLayout.addView(bottomNavBar)

        setContentView(rootLayout)
    }

    override fun onResume() {
        super.onResume()
        val filter = IntentFilter("com.myledger.app.UPDATE_LEDGER")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(updateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(updateReceiver, filter)
        }
        refreshUI()
    }

    override fun onPause() {
        super.onPause()
        captureScrollPositions()
        try {
            unregisterReceiver(updateReceiver)
        } catch (_: Exception) {
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (currentTab == "accounts" && selectedAccountId != null) {
            selectedAccountId = null
            refreshUI()
        } else if (currentTab != "all") {
            currentTab = "all"
            refreshUI()
        } else {
            super.onBackPressed()
        }
    }

    private fun getAllowedPackages(): List<String> {
        val prefs = getSharedPreferences(PREF_ALLOWED_APPS, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_ALLOWED_PACKAGES, "").orEmpty()
        return raw.split(",", "\n", "|")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    private fun saveAllowedPackages(packages: List<String>) {
        val cleaned = packages.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val prefs = getSharedPreferences(PREF_ALLOWED_APPS, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_ALLOWED_PACKAGES, cleaned.joinToString(",")).apply()
    }

    private fun getDetectedPackages(): Set<String> {
        val prefs = getSharedPreferences(PREF_ALLOWED_APPS, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_DETECTED_PACKAGES, "").orEmpty()
        return raw.split(",", "\n", "|")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
    }

    private fun recordDetectedPackage(packageName: String) {
        val cleanPkg = packageName.trim()
        if (cleanPkg.isEmpty()) return
        val prefs = getSharedPreferences(PREF_ALLOWED_APPS, Context.MODE_PRIVATE)
        val current = getDetectedPackages().toMutableSet()
        if (current.add(cleanPkg)) {
            prefs.edit().putString(KEY_DETECTED_PACKAGES, current.joinToString(",")).apply()
        }
    }

    private fun resolveAppLabel(packageName: String): String {
        return try {
            val pm = packageManager
            val appInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(packageName, 0)
            }
            pm.getApplicationLabel(appInfo).toString().ifBlank { packageName }
        } catch (_: Exception) {
            packageName
        }
    }

    private fun loadAllInstalledApps(): List<InstalledAppEntry> {
        val pm = packageManager
        val pkgSet = linkedSetOf<String>()

        try {
            val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val resolveList = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(mainIntent, PackageManager.ResolveInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(mainIntent, 0)
            }
            for (ri in resolveList) {
                val p = ri.activityInfo?.packageName?.trim().orEmpty()
                if (p.isNotEmpty()) pkgSet.add(p)
            }
        } catch (_: Exception) {
        }

        pkgSet.addAll(getAllowedPackages())
        pkgSet.addAll(getDetectedPackages())

        val allowedSet = getAllowedPackages().toSet()
        val detectedSet = getDetectedPackages()
        val autoDetectActive = isNotificationGranted()

        val result = mutableListOf<InstalledAppEntry>()
        for (pkg in pkgSet) {
            val label = resolveAppLabel(pkg)
            val icon = try {
                pm.getApplicationIcon(pkg)
            } catch (_: Exception) {
                try {
                    pm.getDefaultActivityIcon()
                } catch (_: Exception) {
                    null
                }
            }

            val isAuto = detectedSet.contains(pkg) || (autoDetectActive && allowedSet.contains(pkg))
            result.add(InstalledAppEntry(label, pkg, icon, isAuto))
        }

        return result.sortedWith(
            compareBy<InstalledAppEntry> { !allowedSet.contains(it.packageName) }
                .thenBy { !it.isAutoDetected }
                .thenBy { it.label.lowercase(Locale.KOREA) }
        )
    }

    private fun showAllowedAppsDialog() {
        val isDark = LedgerStorage.isDarkMode(this)
        val textPrimary = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#111827")
        val textSecondary = if (isDark) Color.parseColor("#98989D") else Color.parseColor("#6B7280")
        val rowBg = if (isDark) Color.parseColor("#1C1C1E") else Color.WHITE
        val dividerColor = if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#E5E5EA")
        val autoBadgeColor = Color.parseColor("#34D399")

        val selectedSet = getAllowedPackages().toMutableSet()
        val allApps = loadAllInstalledApps()

        val outerBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(8))
        }

        outerBox.addView(TextView(this).apply {
            text = "기록할 앱의 스위치를 켜주세요. (검색으로 앱을 바로 찾을 수 있습니다)"
            textSize = sp(12f)
            setTextColor(textSecondary)
            setPadding(dp(2), 0, dp(2), dp(8))
        })

        val searchEdit = EditText(this).apply {
            hint = "앱 이름 검색 (예: 카카오톡, 토스, 메일, 국민)"
            textSize = sp(14f)
            isSingleLine = true
            styleDialogEditText(this, isDark)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        outerBox.addView(searchEdit)

        val listScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(390)
            )
        }
        val listHost = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        listScroll.addView(listHost)
        outerBox.addView(listScroll)

        fun renderFilteredApps(keyword: String) {
            listHost.removeAllViews()
            val q = keyword.trim().lowercase(Locale.KOREA)
            val filtered = if (q.isEmpty()) {
                allApps
            } else {
                allApps.filter { it.label.lowercase(Locale.KOREA).contains(q) }
            }

            if (filtered.isEmpty()) {
                listHost.addView(TextView(this).apply {
                    text = "검색 결과가 없습니다."
                    textSize = sp(13f)
                    setTextColor(textSecondary)
                    gravity = Gravity.CENTER
                    setPadding(0, dp(24), 0, dp(24))
                })
                return
            }

            for (entry in filtered) {
                val isChecked = selectedSet.contains(entry.packageName)

                val itemRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = roundBg(rowBg, 12)
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(6) }
                }

                val iconView = ImageView(this).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply {
                        rightMargin = dp(12)
                    }
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    if (entry.icon != null) {
                        setImageDrawable(entry.icon)
                    }
                }
                itemRow.addView(iconView)

                val titleCol = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        rightMargin = dp(8)
                    }
                }

                titleCol.addView(TextView(this).apply {
                    text = entry.label
                    textSize = sp(14.5f)
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(textPrimary)
                })

                if (entry.isAutoDetected) {
                    titleCol.addView(TextView(this).apply {
                        text = "● 자동 감지"
                        textSize = sp(11f)
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(autoBadgeColor)
                        setPadding(0, dp(2), 0, 0)
                    })
                }
                itemRow.addView(titleCol)

                lateinit var toggleSwitch: LinearLayout
                fun updateSwitchVisual(state: Boolean) {
                    toggleSwitch.gravity = if (state) {
                        Gravity.END or Gravity.CENTER_VERTICAL
                    } else {
                        Gravity.START or Gravity.CENTER_VERTICAL
                    }
                    toggleSwitch.background = roundBg(
                        if (state) Color.parseColor("#3B82F6")
                        else if (isDark) Color.parseColor("#3A3A3C") else Color.parseColor("#D1D5DB"),
                        14
                    )
                }

                toggleSwitch = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(dp(3), dp(3), dp(3), dp(3))
                    layoutParams = LinearLayout.LayoutParams(dp(48), dp(26))
                    addView(View(this@MainActivity).apply {
                        background = roundBg(Color.WHITE, 10)
                        layoutParams = LinearLayout.LayoutParams(dp(20), dp(20))
                    })
                }
                updateSwitchVisual(isChecked)

                val toggleAction = {
                    val nowState = !selectedSet.contains(entry.packageName)
                    if (nowState) {
                        selectedSet.add(entry.packageName)
                    } else {
                        selectedSet.remove(entry.packageName)
                    }
                    updateSwitchVisual(nowState)
                }

                toggleSwitch.setOnClickListener { toggleAction() }
                itemRow.setOnClickListener { toggleAction() }

                itemRow.addView(toggleSwitch)
                listHost.addView(itemRow)
            }
        }

        renderFilteredApps("")

        searchEdit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                renderFilteredApps(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        val divider = View(this).apply {
            setBackgroundColor(dividerColor)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply {
                topMargin = dp(6)
            }
        }
        outerBox.addView(divider)

        AlertDialog.Builder(this, getDialogTheme(isDark))
            .setTitle("기록할 앱 선택")
            .setView(outerBox)
            .setPositiveButton("저장") { _, _ ->
                saveAllowedPackages(selectedSet.toList())
                refreshUI()
                Toast.makeText(this, "선택한 ${selectedSet.size}개 앱만 기록하도록 저장했습니다.", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("전체 해제") { _, _ ->
                saveAllowedPackages(emptyList())
                refreshUI()
                Toast.makeText(this, "모든 앱 검사로 돌렸습니다.", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun isNotificationGranted(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: ""
        return enabled.contains(packageName)
    }

    private fun captureScrollPositions() {
        activeAllScrollView?.let { lastAllScrollY = it.scrollY }
        activeAnalysisRightScrollView?.let { lastAnalysisRightScrollY = it.scrollY }
    }

    private fun deleteIgnoredExistingRecords(): Int {
        val rules = LedgerStorage.getAutoRules(this)
        if (rules.isEmpty()) return 0

        val allRecords = LedgerStorage.getRecords(this)
        val idsToDelete = mutableListOf<String>()

        for (i in 0 until allRecords.length()) {
            val obj = allRecords.optJSONObject(i) ?: continue
            val recordId = obj.optString("id", "").trim()
            if (recordId.isEmpty()) continue

            val hay = listOf(
                obj.optString("merchant", ""),
                obj.optString("desc", ""),
                obj.optString("fromAccount", ""),
                obj.optString("toAccount", ""),
                obj.optString("item", ""),
                obj.optString("raw", "")
            ).joinToString("\n").lowercase(Locale.KOREA)

            if (hay.isBlank()) continue

            val decision = NotificationParser.evaluateFilterDecision(this, hay)
            if (decision == FilterDecision.IGNORE) {
                idsToDelete.add(recordId)
            }
        }

        for (id in idsToDelete) {
            LedgerStorage.deleteRecordById(this, id)
        }
        return idsToDelete.size
    }

    private fun applyAndModeRulesToExistingRecords(): Int {
        val rules = LedgerStorage.getAutoRules(this)
        if (rules.isEmpty()) return 0

        val allRecords = LedgerStorage.getRecords(this)
        var changedCount = 0

        for (i in 0 until allRecords.length()) {
            val obj = allRecords.optJSONObject(i) ?: continue
            val recordId = obj.optString("id", "")
            if (recordId.isEmpty()) continue

            val currentType = obj.optString("type", "exp")
            val currentCat = obj.optString("category", "기타")
            val currentMerchant = obj.optString("merchant", obj.optString("desc", ""))
            val currentFrom = obj.optString("fromAccount", "")
            val currentTo = obj.optString("toAccount", "")
            val currentItem = obj.optString("item", "")
            val currentQty = obj.optString("quantity", "")
            val currentAmt = obj.optLong("amount", 0L)
            val currentRaw = obj.optString("raw", "")
            val currentItemsJson = obj.optString("itemsJson", "[]")
            val currentImg = obj.optString("imagePath", "")
            val currentDate = obj.optString("date", "")
            val currentTs = getRecordTimestamp(obj)

            val hay = "$currentMerchant\n$currentFrom\n$currentTo\n$currentItem\n$currentRaw".lowercase(Locale.KOREA)
            if (hay.isBlank()) continue

            var matchedRule: AutoRule? = null
            for (rule in rules) {
                if (rule.action != "transfer" && rule.action != "category") continue
                val tokens = rule.keyword.split(",", "\n", "|")
                    .map { it.trim().lowercase(Locale.KOREA) }
                    .filter { it.isNotEmpty() }
                if (tokens.isNotEmpty() && tokens.all { hay.contains(it) }) {
                    matchedRule = rule
                    break
                }
            }

            if (matchedRule != null) {
                val targetType = if (matchedRule.action == "transfer") "trn" else currentType
                val targetCat = if (matchedRule.action == "transfer") {
                    "이체/계좌이동"
                } else {
                    matchedRule.category.ifBlank { currentCat }
                }

                if (targetType != currentType || targetCat != currentCat) {
                    LedgerStorage.updateRecord(
                        context = this,
                        id = recordId,
                        type = targetType,
                        category = targetCat,
                        merchant = currentMerchant,
                        fromAccount = currentFrom,
                        toAccount = currentTo,
                        item = currentItem,
                        quantity = currentQty,
                        amount = currentAmt,
                        raw = currentRaw,
                        imagePath = currentImg,
                        dateStr = currentDate,
                        timestamp = currentTs,
                        itemsJson = currentItemsJson
                    )
                    changedCount += 1
                }
            }
        }

        return changedCount
    }

    private fun applyTemplatesToExistingRecords(): Int {
        val templates = LedgerStorage.getParserTemplates(this)
        if (templates.isEmpty()) return 0

        val allRecords = LedgerStorage.getRecords(this)
        var updatedCount = 0

        for (i in 0 until allRecords.length()) {
            val obj = allRecords.optJSONObject(i) ?: continue
            val rawText = obj.optString("raw", "").trim()
            if (rawText.isEmpty()) continue

            val recordId = obj.optString("id", "")
            if (recordId.isEmpty()) continue

            val parsed = NotificationParser.parse(this, "", rawText)
            if (!parsed.shouldSave || parsed.amount <= 0L) continue

            val currentType = obj.optString("type", "exp")
            val currentCat = obj.optString("category", "기타")
            val currentMerchant = obj.optString("merchant", obj.optString("desc", ""))
            val currentFrom = obj.optString("fromAccount", "")
            val currentTo = obj.optString("toAccount", "")
            val currentItem = obj.optString("item", "")
            val currentQty = obj.optString("quantity", "")
            val currentAmt = obj.optLong("amount", 0L)
            val currentItemsJson = obj.optString("itemsJson", "[]")
            val currentImg = obj.optString("imagePath", "")
            val currentDate = obj.optString("date", "")
            val currentTs = getRecordTimestamp(obj)

            val newMerchant = parsed.merchant.ifBlank { currentMerchant }
            val newItem = parsed.itemSummary.ifBlank { currentItem }
            val newQty = parsed.totalQuantity.ifBlank { currentQty }
            val newAmt = if (parsed.amount > 0L) parsed.amount else currentAmt
            val newItemsJson = if (parsed.itemsJson.isNotBlank() && parsed.itemsJson != "[]") {
                parsed.itemsJson
            } else {
                currentItemsJson
            }
            val newTs = parsed.parsedTimestamp ?: currentTs
            val newDate = if (parsed.parsedTimestamp != null && parsed.parsedDateLabel.isNotBlank()) {
                parsed.parsedDateLabel
            } else {
                currentDate
            }

            val changed = (parsed.type != currentType) ||
                (parsed.category != currentCat) ||
                (newMerchant != currentMerchant) ||
                (parsed.fromAccount != currentFrom) ||
                (parsed.toAccount != currentTo) ||
                (newItem != currentItem) ||
                (newQty != currentQty) ||
                (newAmt != currentAmt) ||
                (newItemsJson != currentItemsJson) ||
                (newTs != currentTs) ||
                (newDate != currentDate)

            if (changed) {
                LedgerStorage.updateRecord(
                    context = this,
                    id = recordId,
                    type = parsed.type,
                    category = parsed.category,
                    merchant = newMerchant,
                    fromAccount = parsed.fromAccount,
                    toAccount = parsed.toAccount,
                    item = newItem,
                    quantity = newQty,
                    amount = newAmt,
                    raw = rawText,
                    imagePath = currentImg,
                    dateStr = newDate,
                    timestamp = newTs,
                    itemsJson = newItemsJson
                )
                updatedCount += 1
            }
        }

        return updatedCount
    }

    private fun parseSubItems(recordObj: JSONObject): List<SubItemDraft> {
        val fallbackCat = recordObj.optString("category", "기타")
        val fallbackAmt = recordObj.optLong("amount", 0L)
        val rawJson = recordObj.optString("itemsJson", "[]")
        val result = mutableListOf<SubItemDraft>()

        try {
            val arr = JSONArray(rawJson)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val name = obj.optString("name", "").trim()
                val qty = obj.optInt("qty", 1).coerceAtLeast(1)
                val amt = obj.optLong("amount", 0L)
                val cat = obj.optString("category", fallbackCat).ifBlank { fallbackCat }
                if (name.isNotEmpty() || amt > 0L) {
                    result.add(SubItemDraft(name.ifEmpty { "품목 ${i + 1}" }, qty, amt, cat))
                }
            }
        } catch (_: Exception) {
        }

        if (result.isEmpty()) {
            val itemText = recordObj.optString("item", "").trim()
            if (itemText.isNotEmpty()) {
                for (line in itemText.lineSequence().map { it.trim().removePrefix("•").trim() }.filter { it.isNotEmpty() }) {
                    val lineAmt = extractAmountFromText(line).let { if (it > 0L) it else fallbackAmt }
                    val catMatch = NotificationParser.CATEGORIES.firstOrNull { line.startsWith("[$it]") } ?: fallbackCat
                    val qtyMatch = Regex("\\(([0-9]+)\\s*개\\)").find(line)?.groups?.get(1)?.value?.toIntOrNull() ?: 1
                    val cleanName = line.replace(Regex("^\\[[^\\]]+\\]\\s*"), "")
                        .replace(Regex("\\([0-9]+\\s*개\\)"), "")
                        .substringBefore(" : ")
                        .trim()
                        .ifEmpty { line }
                    result.add(SubItemDraft(cleanName, qtyMatch.coerceAtLeast(1), lineAmt, catMatch))
                }
            }
        }

        return result
    }

    private fun extractAmountFromText(text: String): Long {
        val m = Regex("([0-9]{1,3}(?:,[0-9]{3})+|[0-9]+)\\s*원").find(text)
        return m?.groups?.get(1)?.value?.replace(",", "")?.toLongOrNull() ?: 0L
    }

    private fun serializeSubItems(items: List<SubItemDraft>): String {
        val arr = JSONArray()
        for (it in items) {
            arr.put(
                JSONObject().apply {
                    put("name", it.name.trim())
                    put("qty", it.qty.coerceAtLeast(1))
                    put("amount", it.amount.coerceAtLeast(0L))
                    put("category", it.category)
                }
            )
        }
        return arr.toString()
    }

    private fun formatSubItemsSummary(items: List<SubItemDraft>): String {
        val nf = NumberFormat.getNumberInstance(Locale.KOREA)
        return items.joinToString("\n") {
            val q = it.qty.coerceAtLeast(1)
            "• [${it.category}] ${it.name} (${q}개) : ${nf.format(it.amount)}원"
        }
    }

    private fun formatSeparateSubItemsPreview(itemsJson: String, nf: NumberFormat): String {
        return try {
            val arr = JSONArray(itemsJson)
            if (arr.length() == 0) return "(없음)"
            val blocks = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val name = obj.optString("name", "").trim().ifEmpty { "품목 ${i + 1}" }
                val qty = obj.optInt("qty", 1).coerceAtLeast(1)
                val cat = obj.optString("category", "기타").ifBlank { "기타" }
                val amt = obj.optLong("amount", 0L)
                blocks.add(
                    "[${i + 1}] $name\n    · 카테고리: $cat · 수량: ${qty}개\n    · 가격: ${nf.format(amt)}원"
                )
            }
            if (blocks.isEmpty()) "(없음)" else blocks.joinToString("\n\n")
        } catch (_: Exception) {
            "(없음)"
        }
    }

    private fun formatCardCategorySummary(recordObj: JSONObject, subItems: List<SubItemDraft>): String {
        val baseCat = recordObj.optString("category", "기타")
        if (subItems.isEmpty()) return baseCat
        val cats = subItems.map { it.category.ifBlank { baseCat } }.distinct()
        return if (cats.isEmpty()) baseCat else cats.joinToString("·")
    }

    private fun formatPaymentFlowText(recordObj: JSONObject): String {
        val type = recordObj.optString("type", "exp")
        val fromAcc = recordObj.optString("fromAccount", "").trim()
        val toAcc = recordObj.optString("toAccount", "").trim()
        val merchant = recordObj.optString("merchant", recordObj.optString("desc", "")).trim()

        return when {
            type == "trn" -> "${fromAcc.ifEmpty { "출금 계좌" }} → ${toAcc.ifEmpty { merchant.ifEmpty { "입금 계좌" } }}"
            fromAcc.isNotEmpty() && toAcc.isNotEmpty() -> "$fromAcc → $toAcc"
            fromAcc.isNotEmpty() && merchant.isNotEmpty() -> "$fromAcc → $merchant"
            fromAcc.isNotEmpty() -> "$fromAcc → 결제"
            toAcc.isNotEmpty() -> "결제 → $toAcc"
            else -> ""
        }
    }

    private fun refreshUI() {
        captureScrollPositions()
        activeAllScrollView = null
        activeAnalysisRightScrollView = null

        val isDark = LedgerStorage.isDarkMode(this)

        val bgPage = if (isDark) Color.parseColor("#0F0F0F") else Color.parseColor("#F4F4F6")
        val bgNav = if (isDark) Color.parseColor("#141414") else Color.WHITE
        val dividerColor = if (isDark) Color.parseColor("#262629") else Color.parseColor("#E5E5EA")

        rootLayout.setBackgroundColor(bgPage)
        navDivider.setBackgroundColor(dividerColor)
        bottomNavBar.setBackgroundColor(bgNav)

        renderBottomNavBar(isDark)

        contentHost.removeAllViews()
        when (currentTab) {
            "all" -> {
                val scroll = ScrollView(this)
                activeAllScrollView = scroll
                val container = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(16), dp(10), dp(16), dp(24))
                }
                renderAllTab(isDark, container)
                scroll.addView(container)
                contentHost.addView(scroll)

                val restoreY = lastAllScrollY
                if (restoreY > 0) {
                    scroll.post { scroll.scrollTo(0, restoreY) }
                }
            }
            "accounts" -> {
                val scroll = ScrollView(this)
                val container = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(16), dp(10), dp(16), dp(24))
                }
                renderAccountsTab(isDark, container)
                scroll.addView(container)
                contentHost.addView(scroll)
            }
            "analysis" -> {
                renderCombinedAnalysisTab(isDark)
                val rightScroll = activeAnalysisRightScrollView
                val restoreY = lastAnalysisRightScrollY
                if (rightScroll != null && restoreY > 0) {
                    rightScroll.post { rightScroll.scrollTo(0, restoreY) }
                }
            }
            "settings" -> {
                val scroll = ScrollView(this)
                val container = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(16), dp(10), dp(16), dp(28))
                }
                renderSettingsTab(isDark, container)
                scroll.addView(container)
                contentHost.addView(scroll)
            }
        }
    }

    private fun renderBottomNavBar(isDark: Boolean) {
        bottomNavBar.removeAllViews()

        val unmatchedCount = LedgerStorage.getUnmatchedAlerts(this).size
        val settingsLabel = if (unmatchedCount > 0) "설정($unmatchedCount)" else "설정"

        val tabs = listOf(
            Triple("all", "▤", "전체"),
            Triple("accounts", "🏦", "계좌"),
            Triple("analysis", "◔", "분석"),
            Triple("settings", "⚙", settingsLabel)
        )

        val activeAccent = Color.parseColor("#C83E4D")
        val activeText = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#111827")
        val inactiveColor = if (isDark) Color.parseColor("#8E8E93") else Color.parseColor("#6B7280")

        for ((tabKey, iconGlyph, labelText) in tabs) {
            val isSelected = (currentTab == tabKey)

            val tabItem = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setPadding(dp(4), dp(2), dp(4), dp(2))
                setOnClickListener {
                    if (tabKey == "accounts") {
                        selectedAccountId = null
                    }
                    if (currentTab != tabKey || (tabKey == "accounts" && selectedAccountId != null)) {
                        currentTab = tabKey
                        refreshUI()
                    }
                }
            }

            val iconView = TextView(this).apply {
                text = iconGlyph
                textSize = sp(19f)
                gravity = Gravity.CENTER
                setTypeface(null, Typeface.BOLD)
                setTextColor(if (isSelected) activeAccent else inactiveColor)
            }
            tabItem.addView(iconView)

            val labelView = TextView(this).apply {
                text = labelText
                textSize = sp(11f)
                gravity = Gravity.CENTER
                setTypeface(null, if (isSelected) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(if (isSelected) activeText else inactiveColor)
                setPadding(0, dp(2), 0, 0)
            }
            tabItem.addView(labelView)

            bottomNavBar.addView(tabItem)
        }
    }

    private fun renderAccountsTab(isDark: Boolean, container: LinearLayout) {
        val bgCard = if (isDark) Color.parseColor("#1C1C1E") else Color.WHITE
        val bgPill = if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#E5E5EA")
        val textPrimary = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#111827")
        val textSecondary = if (isDark) Color.parseColor("#98989D") else Color.parseColor("#6B7280")
        val incColor = if (isDark) Color.parseColor("#6495ED") else Color.parseColor("#2563EB")
        val expColor = if (isDark) Color.parseColor("#E56B6F") else Color.parseColor("#C83E4D")
        val trnColor = if (isDark) Color.parseColor("#A78BFA") else Color.parseColor("#7C3AED")
        val nf = NumberFormat.getNumberInstance(Locale.KOREA)

        val accounts: List<AccountItem> = LedgerStorage.getAccounts(this)
        val activeAccount: AccountItem? = selectedAccountId?.let { id -> accounts.firstOrNull { it.id == id } }

        if (activeAccount != null) {
            renderAccountDetailScreen(
                container = container,
                account = activeAccount,
                bgCard = bgCard,
                bgPill = bgPill,
                textPrimary = textPrimary,
                textSecondary = textSecondary,
                incColor = incColor,
                expColor = expColor,
                trnColor = trnColor,
                nf = nf
            )
            return
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }
        headerRow.addView(TextView(this).apply {
            text = "계좌 목록 (${accounts.size}개)"
            setTextColor(textPrimary)
            textSize = sp(17f)
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        headerRow.addView(makePillButton(isDark, "+ 계좌 추가", isActive = true) {
            showAddAccountDialog()
        })
        container.addView(headerRow)

        if (accounts.isEmpty()) {
            container.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = roundBg(bgCard, 16)
                setPadding(dp(20), dp(28), dp(20), dp(28))
                gravity = Gravity.CENTER
                addView(TextView(this@MainActivity).apply {
                    text = "등록된 통장/계좌가 없습니다."
                    setTextColor(textPrimary)
                    textSize = sp(15f)
                    setTypeface(null, Typeface.BOLD)
                    gravity = Gravity.CENTER
                })
                addView(TextView(this@MainActivity).apply {
                    text = "월급 통장, 생활비 통장, 여가 통장, 고정지출 통장 등을 추가하고\n시작 잔액을 입력해 통장별 흐름을 관리해 보세요."
                    setTextColor(textSecondary)
                    textSize = sp(12f)
                    gravity = Gravity.CENTER
                    setPadding(0, dp(6), 0, 0)
                })
            })
            return
        }

        val widthDp = (resources.displayMetrics.widthPixels / resources.displayMetrics.density).toInt()
        val columns = if (widthDp >= 600) 2 else 1

        var idx = 0
        while (idx < accounts.size) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) }
            }

            for (col in 0 until columns) {
                val accIndex = idx + col
                if (accIndex < accounts.size) {
                    val acc: AccountItem = accounts[accIndex]
                    val summary: AccountFlowSummary = LedgerStorage.calculateAccountSummary(this, acc)
                    val card = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        background = roundBg(bgCard, 16)
                        setPadding(dp(16), dp(15), dp(16), dp(15))
                        minimumHeight = dp(122)
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            if (columns > 1 && col == 0) rightMargin = dp(8)
                        }
                        setOnClickListener {
                            selectedAccountId = acc.id
                            refreshUI()
                        }
                    }

                    val topMeta = if (acc.institution.isNotBlank()) "${acc.name} · ${acc.institution}" else acc.name
                    card.addView(TextView(this).apply {
                        text = topMeta
                        setTextColor(textPrimary)
                        textSize = sp(14f)
                        setTypeface(null, Typeface.BOLD)
                        isSingleLine = true
                    })

                    card.addView(TextView(this).apply {
                        text = "${nf.format(summary.balance.toLong())}원"
                        setTextColor(textPrimary)
                        textSize = sp(21f)
                        setTypeface(null, Typeface.BOLD)
                        isSingleLine = true
                        setPadding(0, dp(6), 0, dp(8))
                    })

                    val flowRow = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                    }
                    flowRow.addView(TextView(this).apply {
                        text = "유입 +${nf.format(summary.inflow.toLong())}원"
                        setTextColor(incColor)
                        textSize = sp(11.5f)
                        setTypeface(null, Typeface.BOLD)
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    flowRow.addView(TextView(this).apply {
                        text = "유출 -${nf.format(summary.outflow.toLong())}원"
                        setTextColor(expColor)
                        textSize = sp(11.5f)
                        setTypeface(null, Typeface.BOLD)
                    })
                    card.addView(flowRow)

                    row.addView(card)
                } else {
                    row.addView(View(this).apply {
                        layoutParams = LinearLayout.LayoutParams(0, dp(122), 1f).apply {
                            leftMargin = dp(8)
                        }
                    })
                }
            }

            container.addView(row)
            idx += columns
        }
    }

    private fun renderAccountDetailScreen(
        container: LinearLayout,
        account: AccountItem,
        bgCard: Int,
        bgPill: Int,
        textPrimary: Int,
        textSecondary: Int,
        incColor: Int,
        expColor: Int,
        trnColor: Int,
        nf: NumberFormat
    ) {
        val isDark = LedgerStorage.isDarkMode(this)
        val summary: AccountFlowSummary = LedgerStorage.calculateAccountSummary(this, account)

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }
        topBar.addView(makePillButton(isDark, "← 목록") {
            selectedAccountId = null
            refreshUI()
        })
        topBar.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(1), 1f)
        })
        topBar.addView(makePillButton(isDark, "자동이체 설정") {
            showAccountAutoTransferDialog(account)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(6) }
        })
        topBar.addView(makePillButton(isDark, "키워드 수정") {
            showAccountKeywordsDialog(account)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(6) }
        })
        topBar.addView(makePillButton(isDark, "정보 수정") {
            showEditAccountDialog(account)
        })
        container.addView(topBar)

        val detailSummaryCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg(bgCard, 16)
            setPadding(dp(16), dp(16), dp(16), dp(16))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }

        val titleStr = if (account.institution.isNotBlank()) "${account.name} · ${account.institution}" else account.name
        detailSummaryCard.addView(TextView(this).apply {
            text = titleStr
            setTextColor(textSecondary)
            textSize = sp(13f)
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
        })

        detailSummaryCard.addView(TextView(this).apply {
            text = "${nf.format(summary.balance.toLong())}원"
            setTextColor(textPrimary)
            textSize = sp(25f)
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(8))
        })

        val ioRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        ioRow.addView(TextView(this).apply {
            text = "유입 +${nf.format(summary.inflow.toLong())}원"
            setTextColor(incColor)
            textSize = sp(13f)
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(10), 0, dp(10), 0)
        })
        ioRow.addView(TextView(this).apply {
            text = "유출 -${nf.format(summary.outflow.toLong())}원"
            setTextColor(expColor)
            textSize = sp(13f)
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(10), 0, dp(10), 0)
        })
        detailSummaryCard.addView(ioRow)

        detailSummaryCard.addView(TextView(this).apply {
            text = "시작 잔액 ${nf.format(account.initialBalance.toLong())}원 · 키워드: ${account.keywords}"
            setTextColor(textSecondary)
            textSize = sp(11f)
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, 0)
        })

        if (account.autoTransferNote.isNotBlank()) {
            detailSummaryCard.addView(TextView(this).apply {
                text = "자동이체 메모: ${account.autoTransferNote}"
                setTextColor(trnColor)
                textSize = sp(11.5f)
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(0, dp(4), 0, 0)
            })
        }
        container.addView(detailSummaryCard)

        container.addView(TextView(this).apply {
            text = "계좌 결제·이체 내역 ${summary.matchedRecords.size}건 (눌러서 세부 품목 · 수정)"
            setTextColor(textSecondary)
            textSize = sp(12f)
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(4), dp(4), dp(4), dp(6))
        })

        renderRecordCards(
            targetContainer = container,
            records = summary.matchedRecords,
            bgCard = bgCard,
            textSecondary = textSecondary,
            incColor = incColor,
            expColor = expColor,
            trnColor = trnColor,
            nf = nf,
            compact = false
        )
    }

    private fun showAddAccountDialog() {
        val isDark = LedgerStorage.isDarkMode(this)
        val labelColor = if (isDark) Color.parseColor("#E5E7EB") else Color.parseColor("#374151")

        val scroll = ScrollView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(10))
        }

        fun addField(label: String, hintStr: String, isSignedNumber: Boolean = false): EditText {
            box.addView(TextView(this).apply {
                text = label
                textSize = sp(12f)
                setTextColor(labelColor)
                setTypeface(null, Typeface.BOLD)
                setPadding(0, dp(6), 0, dp(3))
            })
            val edit = EditText(this).apply {
                hint = hintStr
                textSize = sp(14f)
                if (isSignedNumber) {
                    inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
                }
                styleDialogEditText(this, isDark)
            }
            box.addView(edit)
            return edit
        }

        val nameEdit = addField("통장 이름", "예: 월급 통장, 생활비 통장, 여가 통장")
        val instEdit = addField("은행 / 증권사", "예: 토스뱅크, 국민은행, 한국투자증권")
        val initBalEdit = addField("시작 잔액 (원)", "숫자만 입력 (예: 1000000)", isSignedNumber = true)
        val kwEdit = addField("자동 매칭 키워드 (쉼표로 구분)", "예: 생활비, 토뱅, 이정*")
        val autoNoteEdit = addField("자동이체 설정 메모 (선택)", "예: 매월 25일 월급통장에서 80만원 입금")

        scroll.addView(box)

        AlertDialog.Builder(this, getDialogTheme(isDark))
            .setTitle("계좌 추가")
            .setView(scroll)
            .setPositiveButton("저장") { _, _ ->
                val name = nameEdit.text.toString().trim()
                val inst = instEdit.text.toString().trim()
                val initBal = initBalEdit.text.toString().trim().toLongOrNull() ?: 0L
                val kw = kwEdit.text.toString().trim().ifEmpty { name }
                val note = autoNoteEdit.text.toString().trim()
                if (name.isNotEmpty()) {
                    LedgerStorage.addAccount(this, name, inst, initBal, kw, note)
                    refreshUI()
                } else {
                    Toast.makeText(this, "통장 이름을 입력해 주세요.", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun showEditAccountDialog(account: AccountItem) {
        val isDark = LedgerStorage.isDarkMode(this)
        val labelColor = if (isDark) Color.parseColor("#E5E7EB") else Color.parseColor("#374151")

        val scroll = ScrollView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(10))
        }

        fun addField(label: String, initial: String, isSignedNumber: Boolean = false): EditText {
            box.addView(TextView(this).apply {
                text = label
                textSize = sp(12f)
                setTextColor(labelColor)
                setTypeface(null, Typeface.BOLD)
                setPadding(0, dp(6), 0, dp(3))
            })
            val edit = EditText(this).apply {
                setText(initial)
                textSize = sp(14f)
                if (isSignedNumber) {
                    inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
                }
                styleDialogEditText(this, isDark)
            }
            box.addView(edit)
            return edit
        }

        val nameEdit = addField("통장 이름", account.name)
        val instEdit = addField("은행 / 증권사", account.institution)
        val initBalEdit = addField("시작 잔액 (원)", account.initialBalance.toString(), isSignedNumber = true)
        val kwEdit = addField("자동 매칭 키워드", account.keywords)
        val autoNoteEdit = addField("자동이체 설정 메모", account.autoTransferNote)

        var dialogRef: AlertDialog? = null
        val deleteBtn = makePillButton(isDark, "계좌 삭제", isActive = false) {
            AlertDialog.Builder(this@MainActivity, getDialogTheme(isDark))
                .setTitle("계좌 삭제")
                .setMessage("\"${account.name}\" 계좌를 삭제할까요?")
                .setPositiveButton("삭제") { _, _ ->
                    LedgerStorage.removeAccount(this@MainActivity, account.id)
                    selectedAccountId = null
                    dialogRef?.dismiss()
                    refreshUI()
                }
                .setNegativeButton("취소", null)
                .show()
        }.apply {
            setTextColor(Color.parseColor("#E56B6F"))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) }
        }
        box.addView(deleteBtn)

        scroll.addView(box)

        dialogRef = AlertDialog.Builder(this, getDialogTheme(isDark))
            .setTitle("계좌 정보 수정")
            .setView(scroll)
            .setPositiveButton("저장") { _, _ ->
                val name = nameEdit.text.toString().trim()
                if (name.isEmpty()) {
                    Toast.makeText(this, "통장 이름을 입력해 주세요.", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val inst = instEdit.text.toString().trim()
                val initBal = initBalEdit.text.toString().trim().toLongOrNull() ?: account.initialBalance
                val kw = kwEdit.text.toString().trim().ifEmpty { name }
                val note = autoNoteEdit.text.toString().trim()
                LedgerStorage.updateAccount(this, account.id, name, inst, initBal, kw, note)
                refreshUI()
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun showAccountAutoTransferDialog(account: AccountItem) {
        val isDark = LedgerStorage.isDarkMode(this)
        val labelColor = if (isDark) Color.parseColor("#E5E7EB") else Color.parseColor("#374151")

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(10))
        }
        box.addView(TextView(this).apply {
            text = "${account.name} 자동이체 설정 / 메모"
            textSize = sp(12f)
            setTextColor(labelColor)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, dp(6))
        })
        val noteEdit = EditText(this).apply {
            setText(account.autoTransferNote)
            hint = "예: 매월 25일 월급통장에서 800,000원 이체"
            minLines = 2
            styleDialogEditText(this, isDark)
        }
        box.addView(noteEdit)

        AlertDialog.Builder(this, getDialogTheme(isDark))
            .setTitle("자동이체 설정")
            .setView(box)
            .setPositiveButton("저장") { _, _ ->
                LedgerStorage.updateAccount(
                    this,
                    account.id,
                    account.name,
                    account.institution,
                    account.initialBalance,
                    account.keywords,
                    noteEdit.text.toString().trim()
                )
                refreshUI()
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun showAccountKeywordsDialog(account: AccountItem) {
        val isDark = LedgerStorage.isDarkMode(this)
        val labelColor = if (isDark) Color.parseColor("#E5E7EB") else Color.parseColor("#374151")

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(10))
        }
        box.addView(TextView(this).apply {
            text = "알림/내역과 이 계좌를 연결할 키워드 (쉼표로 구분)"
            textSize = sp(12f)
            setTextColor(labelColor)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, dp(6))
        })
        val kwEdit = EditText(this).apply {
            setText(account.keywords)
            hint = "예: 생활비, 토뱅, 이정*"
            styleDialogEditText(this, isDark)
        }
        box.addView(kwEdit)

        AlertDialog.Builder(this, getDialogTheme(isDark))
            .setTitle("키워드 수정")
            .setView(box)
            .setPositiveButton("저장") { _, _ ->
                val kw = kwEdit.text.toString().trim().ifEmpty { account.name }
                LedgerStorage.updateAccount(
                    this,
                    account.id,
                    account.name,
                    account.institution,
                    account.initialBalance,
                    kw,
                    account.autoTransferNote
                )
                refreshUI()
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun getDialogTheme(isDark: Boolean): Int {
        return if (isDark) {
            android.R.style.Theme_Material_Dialog_Alert
        } else {
            android.R.style.Theme_Material_Light_Dialog_Alert
        }
    }

    private fun makeThemedSpinner(isDark: Boolean, items: List<String>, selectedIndex: Int = 0): Spinner {
        val textColor = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#111827")
        val dropBg = if (isDark) Color.parseColor("#1C1C1E") else Color.WHITE
        val boxBg = if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#E5E5EA")

        val adapter = object : ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, items) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val tv = super.getView(position, convertView, parent) as TextView
                tv.setTextColor(textColor)
                tv.textSize = sp(14f)
                tv.setPadding(dp(12), dp(10), dp(12), dp(10))
                return tv
            }

            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                val tv = super.getDropDownView(position, convertView, parent) as TextView
                tv.setTextColor(textColor)
                tv.setBackgroundColor(dropBg)
                tv.textSize = sp(14f)
                tv.setPadding(dp(14), dp(12), dp(14), dp(12))
                return tv
            }
        }

        return Spinner(this).apply {
            this.adapter = adapter
            background = roundBg(boxBg, 10)
            if (selectedIndex in items.indices) {
                setSelection(selectedIndex)
            }
        }
    }

    private fun styleDialogEditText(edit: EditText, isDark: Boolean) {
        val textColor = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#111827")
        val hintColor = if (isDark) Color.parseColor("#8E8E93") else Color.parseColor("#6B7280")
        val boxBg = if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#E5E5EA")
        edit.setTextColor(textColor)
        edit.setHintTextColor(hintColor)
        edit.background = roundBg(boxBg, 10)
        edit.setPadding(dp(12), dp(10), dp(12), dp(10))
    }

    private fun makeToggleSwitch(isDark: Boolean, isOn: Boolean, onToggle: () -> Unit): LinearLayout {
        val trackOn = Color.parseColor("#9E2A36")
        val trackOff = if (isDark) Color.parseColor("#3A3A3C") else Color.parseColor("#D1D5DB")
        val thumbColor = Color.WHITE

        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = if (isOn) (Gravity.END or Gravity.CENTER_VERTICAL) else (Gravity.START or Gravity.CENTER_VERTICAL)
            background = roundBg(if (isOn) trackOn else trackOff, 14)
            setPadding(dp(3), dp(3), dp(3), dp(3))
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(26))
            setOnClickListener { onToggle() }

            addView(View(this@MainActivity).apply {
                background = roundBg(thumbColor, 10)
                layoutParams = LinearLayout.LayoutParams(dp(20), dp(20))
            })
        }
    }

    private fun makePillButton(isDark: Boolean, label: String, isActive: Boolean = false, onClick: () -> Unit): TextView {
        val activeBg = Color.parseColor("#B93844")
        val neutralBg = if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#E5E5EA")
        val neutralText = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#111827")

        return TextView(this).apply {
            text = if (isActive) "✓ $label" else label
            textSize = sp(12f)
            gravity = Gravity.CENTER
            setTypeface(null, if (isActive) Typeface.BOLD else Typeface.NORMAL)
            setTextColor(if (isActive) Color.WHITE else neutralText)
            background = roundBg(if (isActive) activeBg else neutralBg, 18)
            setPadding(dp(12), dp(7), dp(12), dp(7))
            setOnClickListener { onClick() }
        }
    }

    private fun makeDivider(isDark: Boolean): View {
        val lineColor = if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#E5E5EA")
        return View(this).apply {
            setBackgroundColor(lineColor)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply {
                topMargin = dp(12)
                bottomMargin = dp(12)
            }
        }
    }

    private fun getRecordTimestamp(obj: JSONObject): Long {
        val ts = obj.optLong("timestamp", 0L)
        if (ts > 0L) return ts
        val idTs = obj.optString("id", "").toLongOrNull()
        if (idTs != null && idTs > 1_000_000_000_000L) return idTs
        val dateStr = obj.optString("date", "")
        return try {
            val year = Calendar.getInstance().get(Calendar.YEAR)
            val parsed = SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.KOREA).parse("$year/$dateStr")
            parsed?.time ?: 0L
        } catch (_: Exception) {
            0L
        }
    }

    private fun isWithinPeriod(obj: JSONObject): Boolean {
        val start = filterStartMillis
        val end = filterEndMillis
        if (start == null && end == null) return true
        val ts = getRecordTimestamp(obj)
        if (ts <= 0L) return true
        if (start != null && ts < start) return false
        if (end != null && ts > end) return false
        return true
    }

    private fun getPeriodDisplayLabel(): String {
        val fmt = SimpleDateFormat("yyyy.MM.dd", Locale.KOREA)
        val s = filterStartMillis
        val e = filterEndMillis
        return when {
            s == null && e == null -> "전체 기간"
            s != null && e != null -> "${fmt.format(Date(s))} ~ ${fmt.format(Date(e))}"
            s != null -> "${fmt.format(Date(s))} ~ 현재"
            else -> "처음 ~ ${fmt.format(Date(e!!))}"
        }
    }

    private fun startOfDay(year: Int, month: Int, day: Int): Long {
        return Calendar.getInstance().apply {
            set(year, month, day, 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    private fun endOfDay(year: Int, month: Int, day: Int): Long {
        return Calendar.getInstance().apply {
            set(year, month, day, 23, 59, 59)
            set(Calendar.MILLISECOND, 999)
        }.timeInMillis
    }

    private fun getMaxDayOfMonth(year: Int, month: Int): Int {
        return Calendar.getInstance().apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, month)
            set(Calendar.DAY_OF_MONTH, 1)
        }.getActualMaximum(Calendar.DAY_OF_MONTH)
    }

    private fun isEndOfMonthToken(day: Int): Boolean = day <= 0 || day >= 31

    private fun resolveBoundDay(year: Int, month: Int, rawDay: Int, isEnd: Boolean): Int {
        val maxDay = getMaxDayOfMonth(year, month)
        if (isEndOfMonthToken(rawDay)) return maxDay
        if (!isEnd && rawDay <= 0) return 1
        return rawDay.coerceIn(1, maxDay)
    }

    private fun parseStartDayInput(raw: String): Int {
        val trimmed = raw.trim()
        if (trimmed.contains("말일") || trimmed == "0") return 0
        val num = trimmed.replace(Regex("[^0-9]"), "").toIntOrNull() ?: 1
        return if (num >= 31) 0 else num.coerceIn(1, 30)
    }

    private fun parseEndDayInput(raw: String): Int {
        val trimmed = raw.trim()
        if (trimmed.contains("말일") || trimmed == "0") return 0
        val num = trimmed.replace(Regex("[^0-9]"), "").toIntOrNull() ?: 0
        return if (num >= 31) 0 else num.coerceIn(1, 30)
    }

    private fun formatBoundDayShort(day: Int): String {
        return if (isEndOfMonthToken(day)) "말일" else "${day.coerceIn(1, 30)}일"
    }

    private fun formatPayRangeLabel(startDay: Int, endDay: Int): String {
        val sIsEnd = isEndOfMonthToken(startDay)
        val eIsEnd = isEndOfMonthToken(endDay)
        if (sIsEnd && eIsEnd) return "매월 말일"
        if (sIsEnd) return "매월 말일 ~ ${formatBoundDayShort(endDay)}"
        if (eIsEnd) return "매월 ${formatBoundDayShort(startDay)} ~ 말일"
        val sLabel = formatBoundDayShort(startDay)
        val eLabel = formatBoundDayShort(endDay)
        return if (sLabel == eLabel) "매월 $sLabel" else "매월 $sLabel ~ $eLabel"
    }

    private fun buildPeriodFilterCard(isDark: Boolean, compact: Boolean = false): LinearLayout {
        val bgCard = if (isDark) Color.parseColor("#1C1C1E") else Color.WHITE
        val chipBg = if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#E5E5EA")
        val textPrimary = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#111827")
        val textSecondary = if (isDark) Color.parseColor("#98989D") else Color.parseColor("#6B7280")
        val activeColor = Color.parseColor("#B93844")

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg(bgCard, 14)
            setPadding(dp(if (compact) 8 else 10), dp(8), dp(if (compact) 8 else 10), dp(8))
        }

        val presetRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        fun makePresetBtn(label: String, isActive: Boolean, onClick: () -> Unit): TextView {
            return TextView(this).apply {
                text = label
                textSize = sp(if (compact) 11f else 12f)
                gravity = Gravity.CENTER
                setTypeface(null, if (isActive) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(if (isActive) Color.WHITE else textPrimary)
                background = roundBg(if (isActive) activeColor else chipBg, 14)
                setPadding(dp(4), dp(6), dp(4), dp(6))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = dp(4)
                }
                setOnClickListener { onClick() }
            }
        }

        val isAllTime = (filterStartMillis == null && filterEndMillis == null)
        presetRow.addView(makePresetBtn("전체", isAllTime) {
            filterStartMillis = null
            filterEndMillis = null
            lastAllScrollY = 0
            lastAnalysisRightScrollY = 0
            refreshUI()
        })

        presetRow.addView(makePresetBtn("오늘", false) {
            val cal = Calendar.getInstance()
            val y = cal.get(Calendar.YEAR)
            val m = cal.get(Calendar.MONTH)
            val d = cal.get(Calendar.DAY_OF_MONTH)
            filterStartMillis = startOfDay(y, m, d)
            filterEndMillis = endOfDay(y, m, d)
            lastAllScrollY = 0
            lastAnalysisRightScrollY = 0
            refreshUI()
        })

        presetRow.addView(makePresetBtn("이번 달", false) {
            val cal = Calendar.getInstance()
            val y = cal.get(Calendar.YEAR)
            val m = cal.get(Calendar.MONTH)
            val lastDay = cal.getActualMaximum(Calendar.DAY_OF_MONTH)
            filterStartMillis = startOfDay(y, m, 1)
            filterEndMillis = endOfDay(y, m, lastDay)
            lastAllScrollY = 0
            lastAnalysisRightScrollY = 0
            refreshUI()
        })

        presetRow.addView(makePresetBtn("최근 7일", false) {
            val endCal = Calendar.getInstance()
            val startCal = Calendar.getInstance().apply { add(Calendar.DAY_OF_MONTH, -6) }
            filterStartMillis = startOfDay(startCal.get(Calendar.YEAR), startCal.get(Calendar.MONTH), startCal.get(Calendar.DAY_OF_MONTH))
            filterEndMillis = endOfDay(endCal.get(Calendar.YEAR), endCal.get(Calendar.MONTH), endCal.get(Calendar.DAY_OF_MONTH))
            lastAllScrollY = 0
            lastAnalysisRightScrollY = 0
            refreshUI()
        })
        card.addView(presetRow)

        val customRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        }

        val btnFmt = SimpleDateFormat("yy.MM.dd", Locale.KOREA)
        val startLabel = if (filterStartMillis != null) btnFmt.format(Date(filterStartMillis!!)) else "시작일"
        val endLabel = if (filterEndMillis != null) btnFmt.format(Date(filterEndMillis!!)) else "종료일"

        val startBtn = TextView(this).apply {
            text = startLabel
            textSize = sp(if (compact) 11f else 12f)
            gravity = Gravity.CENTER
            setTextColor(if (filterStartMillis != null) textPrimary else textSecondary)
            setTypeface(null, if (filterStartMillis != null) Typeface.BOLD else Typeface.NORMAL)
            background = roundBg(chipBg, 14)
            setPadding(dp(6), dp(6), dp(6), dp(6))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                val initCal = Calendar.getInstance().apply {
                    if (filterStartMillis != null) timeInMillis = filterStartMillis!!
                }
                DatePickerDialog(
                    this@MainActivity,
                    getDialogTheme(isDark),
                    { _, y, m, d ->
                        val chosenStart = startOfDay(y, m, d)
                        filterStartMillis = chosenStart
                        if (filterEndMillis != null && filterEndMillis!! < chosenStart) {
                            filterEndMillis = endOfDay(y, m, d)
                        }
                        refreshUI()
                    },
                    initCal.get(Calendar.YEAR),
                    initCal.get(Calendar.MONTH),
                    initCal.get(Calendar.DAY_OF_MONTH)
                ).show()
            }
        }

        val tildeView = TextView(this).apply {
            text = "~"
            textSize = sp(13f)
            setTextColor(textSecondary)
            setPadding(dp(6), 0, dp(6), 0)
        }

        val endBtn = TextView(this).apply {
            text = endLabel
            textSize = sp(if (compact) 11f else 12f)
            gravity = Gravity.CENTER
            setTextColor(if (filterEndMillis != null) textPrimary else textSecondary)
            setTypeface(null, if (filterEndMillis != null) Typeface.BOLD else Typeface.NORMAL)
            background = roundBg(chipBg, 14)
            setPadding(dp(6), dp(6), dp(6), dp(6))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                val initCal = Calendar.getInstance().apply {
                    if (filterEndMillis != null) timeInMillis = filterEndMillis!!
                }
                DatePickerDialog(
                    this@MainActivity,
                    getDialogTheme(isDark),
                    { _, y, m, d ->
                        val chosenEnd = endOfDay(y, m, d)
                        filterEndMillis = chosenEnd
                        if (filterStartMillis != null && filterStartMillis!! > chosenEnd) {
                            filterStartMillis = startOfDay(y, m, d)
                        }
                        refreshUI()
                    },
                    initCal.get(Calendar.YEAR),
                    initCal.get(Calendar.MONTH),
                    initCal.get(Calendar.DAY_OF_MONTH)
                ).show()
            }
        }

        customRow.addView(startBtn)
        customRow.addView(tildeView)
        customRow.addView(endBtn)
        card.addView(customRow)

        return card
    }

    private fun renderAllTab(isDark: Boolean, container: LinearLayout) {
        val bgCard = if (isDark) Color.parseColor("#1C1C1E") else Color.WHITE
        val bgPill = if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#E5E5EA")
        val textPrimary = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#111827")
        val textSecondary = if (isDark) Color.parseColor("#98989D") else Color.parseColor("#6B7280")
        val incColor = if (isDark) Color.parseColor("#6495ED") else Color.parseColor("#2563EB")
        val expColor = if (isDark) Color.parseColor("#E56B6F") else Color.parseColor("#C83E4D")
        val trnColor = if (isDark) Color.parseColor("#A78BFA") else Color.parseColor("#7C3AED")

        val periodCard = buildPeriodFilterCard(isDark, compact = false).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        container.addView(periodCard)

        val allRecords = LedgerStorage.getRecords(this)
        val nf = NumberFormat.getNumberInstance(Locale.KOREA)
        val queryLower = currentQuery.lowercase(Locale.KOREA)

        var totalInc = 0L
        var totalExp = 0L
        var totalTrn = 0L
        val filteredList = mutableListOf<JSONObject>()

        for (i in 0 until allRecords.length()) {
            val obj = allRecords.getJSONObject(i)
            if (!isWithinPeriod(obj)) continue

            val type = obj.optString("type", "exp")
            val category = obj.optString("category", "기타")
            val merchant = obj.optString("merchant", obj.optString("desc", ""))
            val fromAcc = obj.optString("fromAccount", "")
            val toAcc = obj.optString("toAccount", "")
            val item = obj.optString("item", "")
            val amount = obj.optLong("amount", 0L)
            val date = obj.optString("date", "")
            val raw = obj.optString("raw", "")
            val itemsJson = obj.optString("itemsJson", "[]")

            if (queryLower.isNotEmpty()) {
                val searchable = "$merchant $fromAcc $toAcc $item $category $raw $date $itemsJson".lowercase(Locale.KOREA)
                if (!searchable.contains(queryLower)) continue
            }

            filteredList.add(obj)
            when (type) {
                "inc" -> totalInc += amount
                "trn" -> totalTrn += amount
                else -> totalExp += amount
            }
        }

        val summaryTitle = "${getPeriodDisplayLabel()} 순수익 (${filteredList.size}건)"
        container.addView(
            buildSummaryCard(
                title = summaryTitle,
                totalInc = totalInc,
                totalExp = totalExp,
                totalTrn = totalTrn,
                bgCard = bgCard,
                textPrimary = textPrimary,
                textSecondary = textSecondary,
                incColor = incColor,
                expColor = expColor,
                trnColor = trnColor,
                compact = false
            )
        )

        val actionBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }

        val isSearchingOrOpen = isSearchExpanded || currentQuery.isNotEmpty()
        val searchToggleBtn = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = roundBg(
                if (isSearchingOrOpen) Color.parseColor("#B93844") else bgCard,
                18
            )
            setPadding(dp(12), dp(9), dp(12), dp(9))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(8)
            }
            setOnClickListener {
                isSearchExpanded = !isSearchExpanded
                refreshUI()
            }
        }

        searchToggleBtn.addView(TextView(this).apply {
            text = if (currentQuery.isNotEmpty()) "🔍 $currentQuery" else if (isSearchExpanded) "검색 닫기" else "🔍 검색"
            textSize = sp(13f)
            setTypeface(null, Typeface.BOLD)
            setTextColor(if (isSearchingOrOpen) Color.WHITE else textPrimary)
            isSingleLine = true
        })

        if (currentQuery.isNotEmpty()) {
            searchToggleBtn.addView(TextView(this).apply {
                text = "  ✕"
                textSize = sp(13f)
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                setOnClickListener {
                    currentQuery = ""
                    isSearchExpanded = false
                    refreshUI()
                }
            })
        }
        actionBar.addView(searchToggleBtn)

        val addModalBtn = TextView(this).apply {
            text = "+ 내역 추가"
            textSize = sp(13f)
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setTextColor(textPrimary)
            background = roundBg(bgCard, 18)
            setPadding(dp(12), dp(9), dp(12), dp(9))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                showManualAddDialog()
            }
        }
        actionBar.addView(addModalBtn)
        container.addView(actionBar)

        if (isSearchExpanded || currentQuery.isNotEmpty()) {
            val searchBoxCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = roundBg(bgCard, 14)
                setPadding(dp(10), dp(8), dp(10), dp(8))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) }
            }

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val searchInput = EditText(this).apply {
                hint = "결제처, 통장명, 세부 품목 검색..."
                setText(currentQuery)
                textSize = sp(13f)
                isSingleLine = true
                styleDialogEditText(this, isDark)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val goBtn = TextView(this).apply {
                text = "검색"
                textSize = sp(13f)
                gravity = Gravity.CENTER
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                background = roundBg(Color.parseColor("#B93844"), 16)
                setPadding(dp(14), dp(8), dp(14), dp(8))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { leftMargin = dp(6) }
                setOnClickListener {
                    val q = searchInput.text.toString().trim()
                    currentQuery = q
                    if (q.isNotEmpty()) {
                        LedgerStorage.addSearchHistory(this@MainActivity, q)
                    }
                    refreshUI()
                }
            }
            row.addView(searchInput)
            row.addView(goBtn)
            searchBoxCard.addView(row)

            val history = LedgerStorage.getSearchHistory(this)
            if (history.isNotEmpty()) {
                val historyScroll = HorizontalScrollView(this).apply {
                    isHorizontalScrollBarEnabled = false
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(6) }
                }
                val historyRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                historyRow.addView(TextView(this).apply {
                    text = "최근:"
                    setTextColor(textSecondary)
                    textSize = sp(11f)
                    setPadding(0, 0, dp(6), 0)
                })
                for (word in history) {
                    historyRow.addView(TextView(this).apply {
                        text = word
                        setTextColor(textPrimary)
                        textSize = sp(11f)
                        background = roundBg(bgPill, 12)
                        setPadding(dp(9), dp(3), dp(9), dp(3))
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { rightMargin = dp(5) }
                        setOnClickListener {
                            currentQuery = word
                            refreshUI()
                        }
                    })
                }
                historyRow.addView(TextView(this).apply {
                    text = "삭제"
                    setTextColor(expColor)
                    textSize = sp(11f)
                    setPadding(dp(4), dp(3), dp(4), dp(3))
                    setOnClickListener {
                        LedgerStorage.clearSearchHistory(this@MainActivity)
                        refreshUI()
                    }
                })
                historyScroll.addView(historyRow)
                searchBoxCard.addView(historyScroll)
            }
            container.addView(searchBoxCard)
        }

        container.addView(TextView(this).apply {
            text = "결제 요약 ${filteredList.size}건 · 눌러서 세부 품목 보기/정리"
            setTextColor(textSecondary)
            textSize = sp(12f)
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(4), dp(12), dp(4), dp(6))
        })

        renderRecordCards(container, filteredList, bgCard, textSecondary, incColor, expColor, trnColor, nf, compact = false)
    }

    private fun renderCombinedAnalysisTab(isDark: Boolean) {
        val bgSidebar = if (isDark) Color.parseColor("#141414") else Color.parseColor("#EAEAEF")
        val bgCard = if (isDark) Color.parseColor("#1C1C1E") else Color.WHITE
        val bgPill = if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#E5E5EA")
        val textPrimary = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#111827")
        val textSecondary = if (isDark) Color.parseColor("#98989D") else Color.parseColor("#6B7280")
        val incColor = if (isDark) Color.parseColor("#6495ED") else Color.parseColor("#2563EB")
        val expColor = if (isDark) Color.parseColor("#E56B6F") else Color.parseColor("#C83E4D")
        val trnColor = if (isDark) Color.parseColor("#A78BFA") else Color.parseColor("#7C3AED")

        val splitRoot = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val allRecords = LedgerStorage.getRecords(this)
        val periodRecords = mutableListOf<JSONObject>()
        val catCountInPeriod = mutableMapOf<String, Int>()
        var periodAllExp = 0L

        for (i in 0 until allRecords.length()) {
            val obj = allRecords.getJSONObject(i)
            if (!isWithinPeriod(obj)) continue
            periodRecords.add(obj)
            val type = obj.optString("type", "exp")
            val amount = obj.optLong("amount", 0L)
            val subItems = parseSubItems(obj)

            if (subItems.isNotEmpty()) {
                val distinctCats = subItems.map { it.category }.distinct()
                for (c in distinctCats) {
                    catCountInPeriod[c] = (catCountInPeriod[c] ?: 0) + 1
                }
                if (type == "exp") {
                    periodAllExp += subItems.sumOf { it.amount }.let { if (it > 0L) it else amount }
                }
            } else {
                val cat = obj.optString("category", "기타")
                catCountInPeriod[cat] = (catCountInPeriod[cat] ?: 0) + 1
                if (type == "exp") {
                    periodAllExp += amount
                }
            }
        }

        val leftScroll = ScrollView(this).apply {
            setBackgroundColor(bgSidebar)
            layoutParams = LinearLayout.LayoutParams(dp(98), ViewGroup.LayoutParams.MATCH_PARENT)
        }
        val leftList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), dp(6), dp(6), dp(16))
        }

        val fixedItems = LedgerStorage.getFixedExpenses(this)
        val leftCategories = listOf("전체") + NotificationParser.CATEGORIES
        for (cat in leftCategories) {
            val isSelected = (cat == selectedAnalysisCategory)
            val cnt = if (cat == "고정 지출") {
                fixedItems.size
            } else if (cat == "전체") {
                periodRecords.size
            } else {
                catCountInPeriod[cat] ?: 0
            }

            val catItem = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = roundBg(
                    if (isSelected) Color.parseColor("#B93844") else bgCard,
                    12
                )
                setPadding(dp(3), dp(10), dp(3), dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6) }
                setOnClickListener {
                    selectedAnalysisCategory = cat
                    lastAnalysisRightScrollY = 0
                    refreshUI()
                }
            }

            catItem.addView(TextView(this).apply {
                text = cat
                textSize = sp(11.5f)
                gravity = Gravity.CENTER
                isSingleLine = true
                setTypeface(null, if (isSelected) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(if (isSelected) Color.WHITE else textPrimary)
            })

            catItem.addView(TextView(this).apply {
                text = if (cat == "고정 지출") "${cnt}개" else "${cnt}건"
                textSize = sp(10f)
                gravity = Gravity.CENTER
                setTextColor(if (isSelected) Color.parseColor("#FDE8E8") else textSecondary)
                setPadding(0, dp(2), 0, 0)
            })

            leftList.addView(catItem)
        }
        leftScroll.addView(leftList)
        splitRoot.addView(leftScroll)

        val rightScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        activeAnalysisRightScrollView = rightScroll

        val rightContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(6), dp(12), dp(24))
        }

        val nf = NumberFormat.getNumberInstance(Locale.KOREA)

        if (selectedAnalysisCategory == "고정 지출") {
            renderFixedExpensePanel(
                isDark = isDark,
                rightContent = rightContent,
                bgCard = bgCard,
                bgPill = bgPill,
                textPrimary = textPrimary,
                textSecondary = textSecondary,
                expColor = expColor,
                incColor = incColor,
                nf = nf
            )
            rightScroll.addView(rightContent)
            splitRoot.addView(rightScroll)
            contentHost.addView(splitRoot)
            return
        }

        rightContent.addView(
            buildPeriodFilterCard(isDark, compact = true).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
            }
        )

        var selInc = 0L
        var selExp = 0L
        var selTrn = 0L
        val targetRecords = mutableListOf<JSONObject>()
        val catAllAmtMap = mutableMapOf<String, Long>()
        val itemAmtMap = mutableMapOf<String, Long>()

        for (obj in periodRecords) {
            val cat = obj.optString("category", "기타")
            val type = obj.optString("type", "exp")
            val amount = obj.optLong("amount", 0L)
            val merchant = obj.optString("merchant", obj.optString("desc", "기타"))
            val subItems = parseSubItems(obj)

            if (subItems.isNotEmpty()) {
                for (si in subItems) {
                    val sCat = si.category.ifBlank { cat }
                    val sAmt = if (si.amount > 0L) si.amount else amount
                    catAllAmtMap[sCat] = (catAllAmtMap[sCat] ?: 0L) + sAmt

                    val matchesCat = (selectedAnalysisCategory == "전체" || sCat == selectedAnalysisCategory)
                    if (matchesCat) {
                        when (type) {
                            "inc" -> {
                                selInc += sAmt
                                if (selectedAnalysisCategory == "수입") {
                                    itemAmtMap[si.name] = (itemAmtMap[si.name] ?: 0L) + sAmt
                                }
                            }
                            "trn" -> {
                                selTrn += sAmt
                                if (selectedAnalysisCategory == "이체/계좌이동") {
                                    itemAmtMap[si.name] = (itemAmtMap[si.name] ?: 0L) + sAmt
                                }
                            }
                            else -> {
                                selExp += sAmt
                                itemAmtMap[si.name] = (itemAmtMap[si.name] ?: 0L) + sAmt
                            }
                        }
                    }
                }
                if (selectedAnalysisCategory == "전체" || subItems.any { it.category == selectedAnalysisCategory }) {
                    targetRecords.add(obj)
                }
            } else {
                catAllAmtMap[cat] = (catAllAmtMap[cat] ?: 0L) + amount
                if (selectedAnalysisCategory == "전체" || cat == selectedAnalysisCategory) {
                    targetRecords.add(obj)
                    when (type) {
                        "inc" -> {
                            selInc += amount
                            if (selectedAnalysisCategory == "수입") {
                                itemAmtMap[merchant] = (itemAmtMap[merchant] ?: 0L) + amount
                            }
                        }
                        "trn" -> {
                            selTrn += amount
                            if (selectedAnalysisCategory == "이체/계좌이동") {
                                itemAmtMap[merchant] = (itemAmtMap[merchant] ?: 0L) + amount
                            }
                        }
                        else -> {
                            selExp += amount
                            itemAmtMap[merchant] = (itemAmtMap[merchant] ?: 0L) + amount
                        }
                    }
                }
            }
        }

        val shareText = if (selectedAnalysisCategory != "전체" && selectedAnalysisCategory != "이체/계좌이동" && periodAllExp > 0L && selExp > 0L) {
            val sharePct = ((selExp.toDouble() / periodAllExp.toDouble()) * 100).toInt()
            " · 전체 지출의 $sharePct%"
        } else {
            ""
        }
        rightContent.addView(
            buildSummaryCard(
                title = "[$selectedAnalysisCategory] ${getPeriodDisplayLabel()}$shareText",
                totalInc = selInc,
                totalExp = selExp,
                totalTrn = selTrn,
                bgCard = bgCard,
                textPrimary = textPrimary,
                textSecondary = textSecondary,
                incColor = incColor,
                expColor = expColor,
                trnColor = trnColor,
                compact = true
            )
        )

        val pieCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg(bgCard, 14)
            setPadding(dp(12), dp(12), dp(12), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }

        val sliceColors = listOf(
            Color.parseColor("#C83E4D"),
            Color.parseColor("#3B82F6"),
            Color.parseColor("#10B981"),
            Color.parseColor("#F59E0B"),
            Color.parseColor("#8B5CF6"),
            Color.parseColor("#EC4899"),
            Color.parseColor("#14B8A6"),
            Color.parseColor("#F97316"),
            Color.parseColor("#6366F1")
        )

        val slices = mutableListOf<PieSlice>()

        if (selectedAnalysisCategory == "전체") {
            pieCard.addView(TextView(this).apply {
                text = "세부 품목 기준 카테고리 비중"
                setTextColor(textPrimary)
                textSize = sp(13f)
                setTypeface(null, Typeface.BOLD)
                setPadding(0, 0, 0, dp(6))
            })

            val selectorScroll = HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) }
            }
            val selectorRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }

            for (cat in NotificationParser.CATEGORIES) {
                val isChecked = pieIncludedCategories.contains(cat)
                val chip = TextView(this).apply {
                    text = if (isChecked) "✓ $cat" else cat
                    textSize = sp(11f)
                    setTypeface(null, if (isChecked) Typeface.BOLD else Typeface.NORMAL)
                    setTextColor(if (isChecked) Color.WHITE else textSecondary)
                    background = roundBg(if (isChecked) Color.parseColor("#B93844") else bgPill, 14)
                    setPadding(dp(10), dp(5), dp(10), dp(5))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { rightMargin = dp(5) }
                    setOnClickListener {
                        if (pieIncludedCategories.contains(cat)) {
                            if (pieIncludedCategories.size > 1) {
                                pieIncludedCategories.remove(cat)
                            }
                        } else {
                            pieIncludedCategories.add(cat)
                        }
                        refreshUI()
                    }
                }
                selectorRow.addView(chip)
            }
            selectorScroll.addView(selectorRow)
            pieCard.addView(selectorScroll)

            catAllAmtMap.entries
                .filter { pieIncludedCategories.contains(it.key) && it.value > 0L }
                .sortedByDescending { it.value }
                .forEachIndexed { idx, (cat, amt) ->
                    slices.add(PieSlice(cat, amt, sliceColors[idx % sliceColors.size]))
                }
        } else {
            pieCard.addView(TextView(this).apply {
                text = "[$selectedAnalysisCategory] 세부 품목별 비중"
                setTextColor(textPrimary)
                textSize = sp(13f)
                setTypeface(null, Typeface.BOLD)
                setPadding(0, 0, 0, dp(8))
            })

            itemAmtMap.entries
                .filter { it.value > 0L }
                .sortedByDescending { it.value }
                .take(7)
                .forEachIndexed { idx, (label, amt) ->
                    slices.add(PieSlice(label, amt, sliceColors[idx % sliceColors.size]))
                }
        }

        val pieTotal = slices.sumOf { it.value }

        val pieView = PieChartView(this, slices, bgCard, textPrimary, textSecondary).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(190)
            ).apply { bottomMargin = dp(8) }
        }
        pieCard.addView(pieView)

        if (pieTotal > 0L) {
            for (slice in slices) {
                val pct = (slice.value.toDouble() / pieTotal.toDouble()) * 100.0
                val pctStr = String.format(Locale.KOREA, "%.1f%%", pct)

                val legRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(2), dp(4), dp(2), dp(4))
                }

                legRow.addView(View(this).apply {
                    background = roundBg(slice.color, 5)
                    layoutParams = LinearLayout.LayoutParams(dp(10), dp(10)).apply {
                        rightMargin = dp(8)
                    }
                })

                legRow.addView(TextView(this).apply {
                    text = "${slice.label} ($pctStr)"
                    setTextColor(textPrimary)
                    textSize = sp(12f)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })

                legRow.addView(TextView(this).apply {
                    text = "${nf.format(slice.value.toLong())}원"
                    setTextColor(textSecondary)
                    textSize = sp(12f)
                    setTypeface(null, Typeface.BOLD)
                })

                pieCard.addView(legRow)
            }
        }
        rightContent.addView(pieCard)

        rightContent.addView(TextView(this).apply {
            text = "[$selectedAnalysisCategory] 내역 ${targetRecords.size}건 · 최신순"
            setTextColor(textSecondary)
            textSize = sp(12f)
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(2), dp(12), dp(2), dp(6))
        })

        renderRecordCards(rightContent, targetRecords, bgCard, textSecondary, incColor, expColor, trnColor, nf, compact = true)

        rightScroll.addView(rightContent)
        splitRoot.addView(rightScroll)
        contentHost.addView(splitRoot)
    }

    private fun renderFixedExpensePanel(
        isDark: Boolean,
        rightContent: LinearLayout,
        bgCard: Int,
        bgPill: Int,
        textPrimary: Int,
        textSecondary: Int,
        expColor: Int,
        incColor: Int,
        nf: NumberFormat
    ) {
        val nowCal = Calendar.getInstance()
        val curYear = nowCal.get(Calendar.YEAR)
        val curMonth = nowCal.get(Calendar.MONTH)
        val curDay = nowCal.get(Calendar.DAY_OF_MONTH)
        val monthLabel = "${curYear}.${String.format(Locale.KOREA, "%02d", curMonth + 1)}"

        val fixedList = LedgerStorage.getFixedExpenses(this)
        val allRecords = LedgerStorage.getRecords(this)

        val thisMonthExpRecords = mutableListOf<Pair<JSONObject, Int>>()
        for (i in 0 until allRecords.length()) {
            val r = allRecords.getJSONObject(i)
            if (r.optString("type", "exp") != "exp") continue
            val ts = getRecordTimestamp(r)
            if (ts <= 0L) continue
            val c = Calendar.getInstance().apply { timeInMillis = ts }
            if (c.get(Calendar.YEAR) == curYear && c.get(Calendar.MONTH) == curMonth) {
                thisMonthExpRecords.add(r to c.get(Calendar.DAY_OF_MONTH))
            }
        }

        var plannedTotal = 0L
        var doneTotal = 0L
        var remainingTotal = 0L

        val statusPairs = fixedList.map { fe ->
            val startD = resolveBoundDay(curYear, curMonth, fe.startDay, isEnd = false)
            val endD = resolveBoundDay(curYear, curMonth, fe.endDay, isEnd = true).coerceAtLeast(startD)
            val kw = fe.keyword.ifEmpty { fe.title }.lowercase(Locale.KOREA)
            val prefix = fe.title.take(2).lowercase(Locale.KOREA)

            val matchedEntry = thisMonthExpRecords.firstOrNull { (r, rDay) ->
                val m = r.optString("merchant", "").lowercase(Locale.KOREA)
                val itm = r.optString("item", "").lowercase(Locale.KOREA)
                val amt = r.optLong("amount", 0L)
                val inRange = rDay in startD..endD
                val nameMatched = (kw.isNotEmpty() && (m.contains(kw) || itm.contains(kw))) ||
                    (kotlin.math.abs(amt - fe.amount) <= 1000L && prefix.isNotEmpty() && m.contains(prefix))
                inRange && nameMatched
            }

            val isDone = matchedEntry != null
            val effectiveAmt = matchedEntry?.first?.optLong("amount", fe.amount) ?: fe.amount
            plannedTotal += fe.amount
            if (isDone) {
                doneTotal += effectiveAmt
            } else {
                remainingTotal += fe.amount
            }
            Triple(fe, isDone, effectiveAmt)
        }

        val summaryCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg(bgCard, 14)
            setPadding(dp(12), dp(14), dp(12), dp(14))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }

        summaryCard.addView(TextView(this).apply {
            text = "$monthLabel 고정 지출 예정 합계"
            setTextColor(textSecondary)
            textSize = sp(11f)
            gravity = Gravity.CENTER
        })
        summaryCard.addView(TextView(this).apply {
            text = "${nf.format(plannedTotal.toLong())}원"
            setTextColor(textPrimary)
            textSize = sp(22f)
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(6))
        })

        val subRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        subRow.addView(TextView(this).apply {
            text = "완료 ${nf.format(doneTotal.toLong())}원"
            setTextColor(incColor)
            textSize = sp(12f)
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(8), 0, dp(8), 0)
        })
        subRow.addView(TextView(this).apply {
            text = "남은 예정 ${nf.format(remainingTotal.toLong())}원"
            setTextColor(expColor)
            textSize = sp(12f)
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(8), 0, dp(8), 0)
        })
        summaryCard.addView(subRow)

        summaryCard.addView(TextView(this).apply {
            text = "항목별 지정 기간(시작일 ~ 종료일) 내 결제를 자동 확인합니다."
            setTextColor(textSecondary)
            textSize = sp(10.5f)
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, 0)
        })
        rightContent.addView(summaryCard)

        val topBtnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        topBtnRow.addView(makePillButton(isDark, "+ 고정비 추가", isActive = true) {
            showAddFixedExpenseDialog()
        })
        rightContent.addView(topBtnRow)

        if (statusPairs.isEmpty()) {
            rightContent.addView(TextView(this).apply {
                text = "등록된 고정 지출이 없습니다.\n'+ 고정비 추가'로 월세, 관리비, 통신비, 유튜브 등을 등록해 보세요."
                setTextColor(textSecondary)
                textSize = sp(12f)
                gravity = Gravity.CENTER
                setPadding(0, dp(24), 0, dp(24))
            })
            return
        }

        for ((fe, isDone, effectiveAmt) in statusPairs) {
            val startD = resolveBoundDay(curYear, curMonth, fe.startDay, isEnd = false)
            val endD = resolveBoundDay(curYear, curMonth, fe.endDay, isEnd = true).coerceAtLeast(startD)
            val dDiff = startD - curDay

            val dDayLabel = when {
                isDone -> "✓ 완료"
                curDay in startD..endD -> "결제 기간 중"
                dDiff > 0 -> "예정 (D-$dDiff)"
                else -> "기간 지남 (${curDay - endD}일)"
            }
            val badgeColor = when {
                isDone -> incColor
                curDay in startD..endD || dDiff in 0..2 -> expColor
                else -> textSecondary
            }

            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = roundBg(bgCard, 12)
                setPadding(dp(11), dp(10), dp(11), dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(7) }
            }

            val topLine = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val infoCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }

            val rangeLabel = formatPayRangeLabel(fe.startDay, fe.endDay)
            val hasMonthEnd = isEndOfMonthToken(fe.startDay) || isEndOfMonthToken(fe.endDay)
            val resolvedRangeHint = if (hasMonthEnd) " (${startD}~${endD}일)" else ""

            infoCol.addView(TextView(this).apply {
                text = "[$dDayLabel] · $rangeLabel$resolvedRangeHint"
                setTextColor(badgeColor)
                textSize = sp(10.5f)
                setTypeface(null, Typeface.BOLD)
            })

            infoCol.addView(TextView(this).apply {
                text = fe.title
                setTextColor(textPrimary)
                textSize = sp(14f)
                setTypeface(null, Typeface.BOLD)
                setPadding(0, dp(2), 0, 0)
            })

            val subMeta = if (fe.keyword.isNotEmpty() && fe.keyword != fe.title) {
                "매칭어: ${fe.keyword}"
            } else {
                "예상 고정비"
            }
            infoCol.addView(TextView(this).apply {
                text = subMeta
                setTextColor(textSecondary)
                textSize = sp(10.5f)
            })
            topLine.addView(infoCol)

            topLine.addView(TextView(this).apply {
                text = "${nf.format(effectiveAmt.toLong())}원"
                setTextColor(if (isDone) incColor else expColor)
                textSize = sp(14f)
                setTypeface(null, Typeface.BOLD)
            })
            card.addView(topLine)

            val btnRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) }
            }

            if (!isDone) {
                val recordNowBtn = TextView(this).apply {
                    text = "장부에 기록"
                    textSize = sp(11f)
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(Color.WHITE)
                    background = roundBg(Color.parseColor("#B93844"), 12)
                    setPadding(dp(10), dp(5), dp(10), dp(5))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { rightMargin = dp(6) }
                    setOnClickListener {
                        val targetDay = if (curDay in startD..endD) curDay else startD
                        val cal = Calendar.getInstance().apply {
                            set(Calendar.YEAR, curYear)
                            set(Calendar.MONTH, curMonth)
                            set(Calendar.DAY_OF_MONTH, targetDay)
                        }
                        val ts = cal.timeInMillis
                        val dStr = SimpleDateFormat("MM/dd HH:mm", Locale.KOREA).format(Date(ts))
                        LedgerStorage.addManualRecordWithDate(
                            context = this@MainActivity,
                            type = "exp",
                            category = "고정 지출",
                            merchant = fe.title,
                            fromAccount = "",
                            toAccount = "",
                            item = "• [고정 지출] ${fe.title} (1건) : ${nf.format(fe.amount.toLong())}원",
                            quantity = "1건",
                            amount = fe.amount,
                            dateStr = dStr,
                            timestamp = ts
                        )
                        refreshUI()
                        Toast.makeText(this@MainActivity, "\"${fe.title}\" 지출이 장부에 기록되었습니다.", Toast.LENGTH_SHORT).show()
                    }
                }
                btnRow.addView(recordNowBtn)
            }

            val editFixedBtn = TextView(this).apply {
                text = "수정"
                textSize = sp(11f)
                setTextColor(textPrimary)
                background = roundBg(bgPill, 12)
                setPadding(dp(10), dp(5), dp(10), dp(5))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = dp(6) }
                setOnClickListener {
                    showEditFixedExpenseDialog(fe)
                }
            }
            btnRow.addView(editFixedBtn)

            val delFixedBtn = TextView(this).apply {
                text = "삭제"
                textSize = sp(11f)
                setTextColor(textSecondary)
                background = roundBg(bgPill, 12)
                setPadding(dp(10), dp(5), dp(10), dp(5))
                setOnClickListener {
                    LedgerStorage.removeFixedExpense(this@MainActivity, fe.id)
                    refreshUI()
                }
            }
            btnRow.addView(delFixedBtn)
            card.addView(btnRow)

            rightContent.addView(card)
        }
    }

    private fun showAddFixedExpenseDialog() {
        val isDark = LedgerStorage.isDarkMode(this)
        val labelColor = if (isDark) Color.parseColor("#E5E7EB") else Color.parseColor("#374151")

        val scroll = ScrollView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(10))
        }

        fun addField(label: String, hintStr: String, isNumber: Boolean = false): EditText {
            box.addView(TextView(this).apply {
                text = label
                textSize = sp(12f)
                setTextColor(labelColor)
                setTypeface(null, Typeface.BOLD)
                setPadding(0, dp(6), 0, dp(3))
            })
            val edit = EditText(this).apply {
                hint = hintStr
                textSize = sp(14f)
                if (isNumber) inputType = InputType.TYPE_CLASS_NUMBER
                styleDialogEditText(this, isDark)
            }
            box.addView(edit)
            return edit
        }

        val titleEdit = addField("고정 지출 이름", "예: 월세, 관리비, 통신비, 유튜브")

        box.addView(TextView(this).apply {
            text = "결제 기간 (시작일 ~ 종료일 · 말일은 0 또는 말일)"
            textSize = sp(12f)
            setTextColor(labelColor)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(8), 0, dp(3))
        })

        val rangeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val startDayEdit = EditText(this).apply {
            hint = "시작일 (예: 20, 말일)"
            textSize = sp(14f)
            inputType = InputType.TYPE_CLASS_TEXT
            styleDialogEditText(this, isDark)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val tildeView = TextView(this).apply {
            text = "~"
            textSize = sp(16f)
            setTypeface(null, Typeface.BOLD)
            setTextColor(labelColor)
            setPadding(dp(8), 0, dp(8), 0)
        }

        val endDayEdit = EditText(this).apply {
            hint = "종료일 (예: 25, 말일)"
            textSize = sp(14f)
            inputType = InputType.TYPE_CLASS_TEXT
            styleDialogEditText(this, isDark)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        rangeRow.addView(startDayEdit)
        rangeRow.addView(tildeView)
        rangeRow.addView(endDayEdit)
        box.addView(rangeRow)

        val amtEdit = addField("예상 금액 (원)", "숫자만 입력", isNumber = true)
        val kwEdit = addField("알림/메일 자동 매칭 단어 (선택)", "비워두면 이름 기준으로 자동 확인")

        scroll.addView(box)

        AlertDialog.Builder(this, getDialogTheme(isDark))
            .setTitle("고정 지출 추가")
            .setView(scroll)
            .setPositiveButton("저장") { _, _ ->
                val title = titleEdit.text.toString().trim()
                val startRaw = startDayEdit.text.toString().trim()
                val endRaw = endDayEdit.text.toString().trim()
                val startD = when {
                    startRaw.isEmpty() && endRaw.isEmpty() -> 1
                    startRaw.isEmpty() -> parseEndDayInput(endRaw)
                    else -> parseStartDayInput(startRaw)
                }
                val endD = when {
                    endRaw.isEmpty() && isEndOfMonthToken(startD) -> 0
                    endRaw.isEmpty() -> startD
                    else -> parseEndDayInput(endRaw)
                }
                val amt = amtEdit.text.toString().trim().toLongOrNull() ?: 0L
                val kw = kwEdit.text.toString().trim().ifEmpty { title }

                if (title.isNotEmpty() && amt > 0L) {
                    LedgerStorage.addFixedExpense(this, title, startD, endD, amt, kw)
                    refreshUI()
                } else {
                    Toast.makeText(this, "항목 이름과 금액을 입력해 주세요.", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun showEditFixedExpenseDialog(item: FixedExpenseItem) {
        val isDark = LedgerStorage.isDarkMode(this)
        val labelColor = if (isDark) Color.parseColor("#E5E7EB") else Color.parseColor("#374151")

        val scroll = ScrollView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(10))
        }

        fun addField(label: String, initialValue: String, hintStr: String, isNumber: Boolean = false): EditText {
            box.addView(TextView(this).apply {
                text = label
                textSize = sp(12f)
                setTextColor(labelColor)
                setTypeface(null, Typeface.BOLD)
                setPadding(0, dp(6), 0, dp(3))
            })
            val edit = EditText(this).apply {
                setText(initialValue)
                hint = hintStr
                textSize = sp(14f)
                if (isNumber) inputType = InputType.TYPE_CLASS_NUMBER
                styleDialogEditText(this, isDark)
            }
            box.addView(edit)
            return edit
        }

        val titleEdit = addField("고정 지출 이름", item.title, "예: 월세, 관리비, 통신비, 유튜브")

        box.addView(TextView(this).apply {
            text = "결제 기간 (시작일 ~ 종료일 · 말일은 0 또는 말일)"
            textSize = sp(12f)
            setTextColor(labelColor)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(8), 0, dp(3))
        })

        val rangeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val startInitial = if (isEndOfMonthToken(item.startDay)) "말일" else item.startDay.toString()
        val startDayEdit = EditText(this).apply {
            setText(startInitial)
            hint = "시작일 (예: 20, 말일)"
            textSize = sp(14f)
            inputType = InputType.TYPE_CLASS_TEXT
            styleDialogEditText(this, isDark)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val tildeView = TextView(this).apply {
            text = "~"
            textSize = sp(16f)
            setTypeface(null, Typeface.BOLD)
            setTextColor(labelColor)
            setPadding(dp(8), 0, dp(8), 0)
        }

        val endInitial = if (isEndOfMonthToken(item.endDay)) "말일" else item.endDay.toString()
        val endDayEdit = EditText(this).apply {
            setText(endInitial)
            hint = "종료일 (예: 25, 말일)"
            textSize = sp(14f)
            inputType = InputType.TYPE_CLASS_TEXT
            styleDialogEditText(this, isDark)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        rangeRow.addView(startDayEdit)
        rangeRow.addView(tildeView)
        rangeRow.addView(endDayEdit)
        box.addView(rangeRow)

        val amtEdit = addField("예상 금액 (원)", item.amount.toString(), "숫자만 입력", isNumber = true)
        val kwEdit = addField("알림/메일 자동 매칭 단어 (선택)", item.keyword, "비워두면 이름 기준으로 자동 확인")

        scroll.addView(box)

        AlertDialog.Builder(this, getDialogTheme(isDark))
            .setTitle("고정 지출 수정")
            .setView(scroll)
            .setPositiveButton("저장") { _, _ ->
                val title = titleEdit.text.toString().trim()
                val startRaw = startDayEdit.text.toString().trim()
                val endRaw = endDayEdit.text.toString().trim()
                val startD = when {
                    startRaw.isEmpty() && endRaw.isEmpty() -> 1
                    startRaw.isEmpty() -> parseEndDayInput(endRaw)
                    else -> parseStartDayInput(startRaw)
                }
                val endD = when {
                    endRaw.isEmpty() && isEndOfMonthToken(startD) -> 0
                    endRaw.isEmpty() -> startD
                    else -> parseEndDayInput(endRaw)
                }
                val amt = amtEdit.text.toString().trim().toLongOrNull() ?: 0L
                val kw = kwEdit.text.toString().trim().ifEmpty { title }

                if (title.isNotEmpty() && amt > 0L) {
                    LedgerStorage.updateFixedExpense(this, item.id, title, startD, endD, amt, kw)
                    refreshUI()
                } else {
                    Toast.makeText(this, "항목 이름과 금액을 입력해 주세요.", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun renderSettingsTab(isDark: Boolean, container: LinearLayout) {
        val bgCard = if (isDark) Color.parseColor("#1C1C1E") else Color.WHITE
        val bgPill = if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#E5E5EA")
        val textPrimary = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#111827")
        val textSecondary = if (isDark) Color.parseColor("#98989D") else Color.parseColor("#6B7280")

        val groupCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg(bgCard, 18)
            setPadding(dp(18), dp(18), dp(18), dp(18))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val granted = isNotificationGranted()
        val rowNotif = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val notifTextCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(10)
            }
        }
        notifTextCol.addView(TextView(this).apply {
            text = "🔔  결제 알림 자동 감지"
            setTextColor(textPrimary)
            textSize = sp(15f)
            setTypeface(null, Typeface.BOLD)
        })
        notifTextCol.addView(TextView(this).apply {
            text = if (granted) "앱 종료 후에도 백그라운드에서 자동 감지 중" else "꺼짐 (스위치를 눌러 권한 허용)"
            setTextColor(textSecondary)
            textSize = sp(12f)
            setPadding(0, dp(3), 0, 0)
        })
        rowNotif.addView(notifTextCol)
        rowNotif.addView(makeToggleSwitch(isDark, granted) {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        })
        groupCard.addView(rowNotif)

        val scanActiveRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        scanActiveRow.addView(TextView(this).apply {
            text = "상단에 아직 안 지운 알림을 지금 바로 스캔해 인식합니다."
            setTextColor(textSecondary)
            textSize = sp(11.5f)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(8)
            }
        })
        scanActiveRow.addView(makePillButton(isDark, "상단 알림 탐색", isActive = granted) {
            val msg = PaymentNotificationListener.scanActiveNotifications(this)
            refreshUI()
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        })
        groupCard.addView(scanActiveRow)
        groupCard.addView(makeDivider(isDark))

        val allowedApps = getAllowedPackages()
        val rowAllowedApps = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val allowedTextCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(10)
            }
        }
        allowedTextCol.addView(TextView(this).apply {
            text = "📱  허용할 앱만 골라 기록"
            setTextColor(textPrimary)
            textSize = sp(15f)
            setTypeface(null, Typeface.BOLD)
        })
        val allowedSummary = if (allowedApps.isEmpty()) {
            "모든 앱 검사 중 (선택한 앱 없음)"
        } else {
            val names = allowedApps.take(3).map { resolveAppLabel(it) }
            val extra = if (allowedApps.size > 3) " 외 ${allowedApps.size - 3}개" else ""
            "허용 ${allowedApps.size}개: ${names.joinToString(", ")}$extra"
        }
        allowedTextCol.addView(TextView(this).apply {
            text = allowedSummary
            setTextColor(if (allowedApps.isNotEmpty()) Color.parseColor("#34D399") else textSecondary)
            textSize = sp(12f)
            setPadding(0, dp(3), 0, 0)
        })
        rowAllowedApps.addView(allowedTextCol)
        rowAllowedApps.addView(makePillButton(isDark, "앱 선택", isActive = allowedApps.isNotEmpty()) {
            showAllowedAppsDialog()
        })
        groupCard.addView(rowAllowedApps)
        groupCard.addView(makeDivider(isDark))

        val savedEmail = LedgerStorage.getEmailAddress(this)
        val savedProv = if (LedgerStorage.getEmailProvider(this) == "naver") "네이버 메일" else "Gmail"
        val emailPeriodLabel = LedgerStorage.getEmailPeriodLabel(this)

        val rowEmail = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val emailTextCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(10)
            }
        }
        emailTextCol.addView(TextView(this).apply {
            text = "✉️  이메일 영수증 직접 연동"
            setTextColor(textPrimary)
            textSize = sp(15f)
            setTypeface(null, Typeface.BOLD)
        })
        emailTextCol.addView(TextView(this).apply {
            text = if (savedEmail.isNotEmpty()) {
                "● 연결됨: $savedProv ($savedEmail)\n조회 기간: $emailPeriodLabel"
            } else {
                "연결된 이메일 없음"
            }
            setTextColor(if (savedEmail.isNotEmpty()) Color.parseColor("#34D399") else textSecondary)
            textSize = sp(12f)
            setPadding(0, dp(3), 0, 0)
        })
        rowEmail.addView(emailTextCol)
        rowEmail.addView(makePillButton(isDark, if (savedEmail.isNotEmpty()) "연동 설정" else "이메일 연결") {
            showEmailConfigDialog()
        })
        groupCard.addView(rowEmail)
        groupCard.addView(makeDivider(isDark))

        val rulesHeaderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val rulesTitleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(8)
            }
        }
        rulesTitleCol.addView(TextView(this).apply {
            text = "🏷️  단어 통과 · 무시 · 자동 분류 규칙"
            setTextColor(textPrimary)
            textSize = sp(15f)
            setTypeface(null, Typeface.BOLD)
        })
        rulesTitleCol.addView(TextView(this).apply {
            text = "고른 동작(통과/무시)이 우선 적용됨 · 미일치 시 보류함 이동"
            setTextColor(textSecondary)
            textSize = sp(12f)
            setPadding(0, dp(3), 0, 0)
        })
        rulesHeaderRow.addView(rulesTitleCol)
        rulesHeaderRow.addView(makePillButton(isDark, "+ 규칙 추가", isActive = true) {
            showRuleDialog(existing = null)
        })
        groupCard.addView(rulesHeaderRow)

        val rules = LedgerStorage.getAutoRules(this)
        if (rules.isNotEmpty()) {
            val rulesBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(10), 0, 0)
            }
            for (rule in rules) {
                val badgeLabel = when (rule.action) {
                    "pass" -> "✓ 통과 우선"
                    "ignore", "delete" -> "🚫 무시 우선"
                    "transfer" -> "⇄ 이체(통과 우선)"
                    else -> "${rule.category}(통과 우선)"
                }
                val badgeColor = when (rule.action) {
                    "pass" -> Color.parseColor("#6495ED")
                    "ignore", "delete" -> Color.parseColor("#E56B6F")
                    "transfer" -> Color.parseColor("#A78BFA")
                    else -> Color.parseColor("#34D399")
                }

                val rCard = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = roundBg(bgPill, 12)
                    setPadding(dp(12), dp(8), dp(12), dp(8))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(6) }
                    setOnClickListener {
                        showRuleDialog(existing = rule)
                    }
                }

                val topLine = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                topLine.addView(TextView(this).apply {
                    text = "[$badgeLabel]"
                    setTextColor(badgeColor)
                    textSize = sp(11f)
                    setTypeface(null, Typeface.BOLD)
                    setPadding(0, 0, dp(8), 0)
                })
                topLine.addView(TextView(this).apply {
                    text = if (rule.keyword.isNotBlank()) "포함: \"${rule.keyword}\"" else "무시 전용 규칙"
                    setTextColor(textPrimary)
                    textSize = sp(13f)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                topLine.addView(TextView(this).apply {
                    text = "삭제"
                    setTextColor(textSecondary)
                    textSize = sp(11f)
                    setPadding(dp(8), dp(2), dp(2), dp(2))
                    setOnClickListener {
                        LedgerStorage.removeAutoRule(this@MainActivity, rule.id)
                        refreshUI()
                    }
                })
                rCard.addView(topLine)

                if (rule.ignoreKeywords.isNotBlank()) {
                    rCard.addView(TextView(this).apply {
                        text = "무시: \"${rule.ignoreKeywords}\""
                        setTextColor(Color.parseColor("#E56B6F"))
                        textSize = sp(11.5f)
                        setPadding(0, dp(3), 0, 0)
                    })
                }

                rulesBox.addView(rCard)
            }

            val applyRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                setPadding(0, dp(4), 0, 0)
            }
            applyRow.addView(makePillButton(isDark, "바뀐 규칙 적용 (보류함 + 기존 내역)") {
                val (promoted, ignored) = LedgerStorage.reprocessUnmatchedAlerts(this)
                val deletedIgnored = deleteIgnoredExistingRecords()
                val existingChanged = applyAndModeRulesToExistingRecords()
                val tplUpdated = applyTemplatesToExistingRecords()
                refreshUI()
                Toast.makeText(
                    this,
                    "보류함 기록 ${promoted}건 / 무시이동 ${ignored}건 / 무시삭제 ${deletedIgnored}건 / 분류 ${existingChanged}건 / 양식 반영 ${tplUpdated}건",
                    Toast.LENGTH_LONG
                ).show()
            })
            rulesBox.addView(applyRow)
            groupCard.addView(rulesBox)
        }
        groupCard.addView(makeDivider(isDark))

        val timeFmt = SimpleDateFormat("MM/dd HH:mm", Locale.KOREA)

        val unmatchedAlerts = LedgerStorage.getUnmatchedAlerts(this)
        val unmatchedHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(2))
            setOnClickListener {
                isUnmatchedExpanded = !isUnmatchedExpanded
                refreshUI()
            }
        }
        val unmatchedTitleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(8)
            }
        }
        val unmatchedArrow = if (isUnmatchedExpanded) "▼" else "▶"
        unmatchedTitleCol.addView(TextView(this).apply {
            text = "$unmatchedArrow  📥 미분류·보류 알림 (${unmatchedAlerts.size}건)"
            setTextColor(textPrimary)
            textSize = sp(15f)
            setTypeface(null, Typeface.BOLD)
        })
        unmatchedTitleCol.addView(TextView(this).apply {
            text = if (isUnmatchedExpanded) {
                "눌러서 접기 · 제목과 내용 전체 표시됨 (눌러서 기록/무시 처리)"
            } else {
                "눌러서 펼치기 · 통과·무시 조건이 맞지 않았던 알림"
            }
            setTextColor(textSecondary)
            textSize = sp(12f)
            setPadding(0, dp(3), 0, 0)
        })
        unmatchedHeader.addView(unmatchedTitleCol)

        if (unmatchedAlerts.isNotEmpty() && isUnmatchedExpanded) {
            unmatchedHeader.addView(makePillButton(isDark, "전체 비우기") {
                LedgerStorage.clearUnmatchedAlerts(this)
                refreshUI()
            })
        }
        groupCard.addView(unmatchedHeader)

        if (isUnmatchedExpanded) {
            val unmatchedBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(10), 0, 0)
            }
            if (unmatchedAlerts.isEmpty()) {
                unmatchedBox.addView(TextView(this).apply {
                    text = "보류 중인 미분류 알림이 없습니다."
                    setTextColor(textSecondary)
                    textSize = sp(12f)
                    setPadding(dp(4), dp(4), dp(4), dp(4))
                })
            } else {
                for (alert in unmatchedAlerts) {
                    val uCard = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        background = roundBg(bgPill, 12)
                        setPadding(dp(12), dp(10), dp(12), dp(10))
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = dp(8) }
                        setOnClickListener {
                            showUnmatchedAlertActionDialog(alert)
                        }
                    }

                    val topRow = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    topRow.addView(TextView(this).apply {
                        text = alert.title.ifBlank { alert.packageName }
                        setTextColor(textPrimary)
                        textSize = sp(13.5f)
                        setTypeface(null, Typeface.BOLD)
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    topRow.addView(TextView(this).apply {
                        text = if (alert.timestamp > 0L) timeFmt.format(Date(alert.timestamp)) else ""
                        setTextColor(textSecondary)
                        textSize = sp(11f)
                    })
                    uCard.addView(topRow)

                    if (alert.body.isNotBlank()) {
                        uCard.addView(TextView(this).apply {
                            text = alert.body
                            setTextColor(textPrimary)
                            textSize = sp(12f)
                            setPadding(0, dp(5), 0, 0)
                        })
                    }
                    unmatchedBox.addView(uCard)
                }
            }
            groupCard.addView(unmatchedBox)
        }
        groupCard.addView(makeDivider(isDark))

        val ignoredAlerts = LedgerStorage.getIgnoredAlerts(this)
        val ignoredHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(2))
            setOnClickListener {
                isIgnoredExpanded = !isIgnoredExpanded
                refreshUI()
            }
        }
        val ignoredTitleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(8)
            }
        }
        val ignoredArrow = if (isIgnoredExpanded) "▼" else "▶"
        ignoredTitleCol.addView(TextView(this).apply {
            text = "$ignoredArrow  🚫 무시된 알림 (${ignoredAlerts.size}건)"
            setTextColor(textPrimary)
            textSize = sp(15f)
            setTypeface(null, Typeface.BOLD)
        })
        ignoredTitleCol.addView(TextView(this).apply {
            text = if (isIgnoredExpanded) {
                "눌러서 접기 · 제목과 내용 전체 표시됨 (눌러서 기록/삭제)"
            } else {
                "눌러서 펼치기 · 무시 규칙으로 걸러진 알림 확인"
            }
            setTextColor(textSecondary)
            textSize = sp(12f)
            setPadding(0, dp(3), 0, 0)
        })
        ignoredHeader.addView(ignoredTitleCol)

        if (ignoredAlerts.isNotEmpty() && isIgnoredExpanded) {
            ignoredHeader.addView(makePillButton(isDark, "전체 비우기") {
                LedgerStorage.clearIgnoredAlerts(this)
                refreshUI()
            })
        }
        groupCard.addView(ignoredHeader)

        if (isIgnoredExpanded) {
            val ignoredBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(10), 0, 0)
            }
            if (ignoredAlerts.isEmpty()) {
                ignoredBox.addView(TextView(this).apply {
                    text = "무시로 판정된 알림이 없습니다."
                    setTextColor(textSecondary)
                    textSize = sp(12f)
                    setPadding(dp(4), dp(4), dp(4), dp(4))
                })
            } else {
                for (ign in ignoredAlerts) {
                    val iCard = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        background = roundBg(bgPill, 12)
                        setPadding(dp(12), dp(10), dp(12), dp(10))
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = dp(8) }
                        setOnClickListener {
                            showIgnoredAlertActionDialog(ign)
                        }
                    }

                    val topRow = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    topRow.addView(TextView(this).apply {
                        text = ign.title.ifBlank { ign.packageName }
                        setTextColor(Color.parseColor("#E56B6F"))
                        textSize = sp(13.5f)
                        setTypeface(null, Typeface.BOLD)
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    topRow.addView(TextView(this).apply {
                        text = if (ign.timestamp > 0L) timeFmt.format(Date(ign.timestamp)) else ""
                        setTextColor(textSecondary)
                        textSize = sp(11f)
                    })
                    iCard.addView(topRow)

                    if (ign.body.isNotBlank()) {
                        iCard.addView(TextView(this).apply {
                            text = ign.body
                            setTextColor(textPrimary)
                            textSize = sp(12f)
                            setPadding(0, dp(5), 0, 0)
                        })
                    }
                    ignoredBox.addView(iCard)
                }
            }
            groupCard.addView(ignoredBox)
        }
        groupCard.addView(makeDivider(isDark))

        val tplHeaderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val tplTitleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(8)
            }
        }
        tplTitleCol.addView(TextView(this).apply {
            text = "🧩  양식 규칙 (템플릿)"
            setTextColor(textPrimary)
            textSize = sp(15f)
            setTypeface(null, Typeface.BOLD)
        })
        tplTitleCol.addView(TextView(this).apply {
            text = "다중 제외 범위 · 분류 전용 제외 · 품목/수량/가격/알림시간 기준"
            setTextColor(textSecondary)
            textSize = sp(12f)
            setPadding(0, dp(3), 0, 0)
        })
        tplHeaderRow.addView(tplTitleCol)
        tplHeaderRow.addView(makePillButton(isDark, "+ 규칙 추가") {
            showParserTemplateDialog(existing = null)
        })
        groupCard.addView(tplHeaderRow)

        val templates = LedgerStorage.getParserTemplates(this)
        val tplBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, 0)
        }
        if (templates.isEmpty()) {
            tplBox.addView(TextView(this).apply {
                text = "등록된 양식 규칙이 없습니다."
                setTextColor(textSecondary)
                textSize = sp(12f)
                setPadding(dp(4), dp(4), dp(4), dp(4))
            })
        } else {
            for (tpl in templates) {
                val typeBadge = when (tpl.actionType) {
                    "inc" -> "+ 수입"
                    "trn" -> "⇄ 이체"
                    "delete" -> "🗑 삭제"
                    else -> "- 지출"
                }
                val typeBadgeColor = when (tpl.actionType) {
                    "inc" -> Color.parseColor("#6495ED")
                    "trn" -> Color.parseColor("#A78BFA")
                    "delete" -> Color.parseColor("#E56B6F")
                    else -> Color.parseColor("#34D399")
                }

                val tCard = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = roundBg(bgPill, 12)
                    setPadding(dp(12), dp(9), dp(12), dp(9))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(6) }
                    setOnClickListener {
                        showParserTemplateDialog(existing = tpl)
                    }
                }

                val topLine = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                topLine.addView(TextView(this).apply {
                    text = tpl.name
                    setTextColor(textPrimary)
                    textSize = sp(13.5f)
                    setTypeface(null, Typeface.BOLD)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                topLine.addView(TextView(this).apply {
                    text = "$typeBadge · ${tpl.category}"
                    setTextColor(typeBadgeColor)
                    textSize = sp(11f)
                    setTypeface(null, Typeface.BOLD)
                })
                tCard.addView(topLine)

                tCard.addView(TextView(this).apply {
                    val exclPart = if (tpl.excludeWords.isNotBlank()) " / 제외: ${tpl.excludeWords}" else ""
                    val itemExclPart = if (tpl.itemExcludeWords.isNotBlank()) " / 분류제외: ${tpl.itemExcludeWords}" else ""
                    text = "포함: ${tpl.includeWords}$exclPart$itemExclPart"
                    setTextColor(textSecondary)
                    textSize = sp(11f)
                    setPadding(0, dp(3), 0, 0)
                })

                tCard.addView(TextView(this).apply {
                    val endMarkDesc = if (tpl.multiItemBlockEnd.isNotBlank()) "끝기준:${tpl.multiItemBlockEnd}" else "자동분리"
                    val exItemDesc = if (tpl.excludeExtractedItems) "품목글자 지우기" else "원문유지"
                    val timeDesc = if (tpl.timeMode.uppercase(Locale.KOREA) != "AUTO") "시간:${tpl.timeMode}" else "시간:자동"
                    val koOrder = orderCodesToKorean(tpl.extractionOrder)
                    text = "$endMarkDesc · $exItemDesc · $timeDesc · 순서:$koOrder"
                    setTextColor(textSecondary)
                    textSize = sp(10.5f)
                    setPadding(0, dp(2), 0, 0)
                })

                tplBox.addView(tCard)
            }
        }
        groupCard.addView(tplBox)
        groupCard.addView(makeDivider(isDark))

        val rowDark = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        rowDark.addView(TextView(this).apply {
            text = "🌙  다크 모드"
            setTextColor(textPrimary)
            textSize = sp(15f)
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        rowDark.addView(makeToggleSwitch(isDark, isDark) {
            LedgerStorage.setDarkMode(this, !isDark)
            recreate()
        })
        groupCard.addView(rowDark)
        groupCard.addView(makeDivider(isDark))

        groupCard.addView(TextView(this).apply {
            text = "A   글자 크기"
            setTextColor(textPrimary)
            textSize = sp(15f)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, dp(10))
        })

        val scaleOptions = listOf(
            "작게" to 0.85f,
            "보통" to 1.0f,
            "크게" to 1.15f,
            "아주 크게" to 1.30f
        )
        val currentScale = LedgerStorage.getFontScale(this)
        val scaleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        for ((label, scaleVal) in scaleOptions) {
            val isSelected = kotlin.math.abs(currentScale - scaleVal) < 0.02f
            val btn = makePillButton(isDark, label, isSelected) {
                LedgerStorage.setFontScale(this@MainActivity, scaleVal)
                refreshUI()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = dp(6)
                }
            }
            scaleRow.addView(btn)
        }
        groupCard.addView(scaleRow)

        container.addView(groupCard)
    }

    private fun showUnmatchedAlertActionDialog(alert: UnmatchedAlertItem) {
        val isDark = LedgerStorage.isDarkMode(this)
        val labelColor = if (isDark) Color.parseColor("#E5E7EB") else Color.parseColor("#374151")

        val scroll = ScrollView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(10))
        }

        box.addView(TextView(this).apply {
            text = "제목: ${alert.title}\n\n내용:\n${alert.body}"
            textSize = sp(13f)
            setTextColor(labelColor)
            setPadding(0, 0, 0, dp(12))
        })

        var dialogRef: AlertDialog? = null

        box.addView(makePillButton(isDark, "가계부에 바로 기록 (강제 통과)", isActive = true) {
            val parsed = NotificationParser.parse(this, alert.title, alert.body)
            val amt = if (parsed.amount > 0L) parsed.amount else 0L
            if (amt <= 0L) {
                Toast.makeText(this, "금액 숫자가 없어 자동 기록할 수 없습니다.", Toast.LENGTH_SHORT).show()
                return@makePillButton
            }
            val effectiveTs = parsed.parsedTimestamp
                ?: if (alert.timestamp > 0L) alert.timestamp else System.currentTimeMillis()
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
                amount = amt,
                raw = parsed.cleanRawText,
                itemsJson = parsed.itemsJson,
                imagePath = "",
                auto = true,
                customTimestamp = effectiveTs
            )
            LedgerStorage.removeUnmatchedAlert(this, alert.id)
            dialogRef?.dismiss()
            refreshUI()
            Toast.makeText(this, "가계부에 기록되었습니다.", Toast.LENGTH_SHORT).show()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        })

        box.addView(makePillButton(isDark, "무시 목록으로 이동 및 보류함에서 삭제") {
            LedgerStorage.addIgnoredAlert(this, alert.packageName, alert.title, alert.body, alert.timestamp)
            LedgerStorage.removeUnmatchedAlert(this, alert.id)
            dialogRef?.dismiss()
            refreshUI()
        }.apply {
            setTextColor(Color.parseColor("#E56B6F"))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        })

        scroll.addView(box)

        dialogRef = AlertDialog.Builder(this, getDialogTheme(isDark))
            .setTitle("미분류 알림 처리")
            .setView(scroll)
            .setNegativeButton("닫기", null)
            .show()
    }

    private fun showIgnoredAlertActionDialog(ign: IgnoredAlertItem) {
        val isDark = LedgerStorage.isDarkMode(this)
        val labelColor = if (isDark) Color.parseColor("#E5E7EB") else Color.parseColor("#374151")

        val scroll = ScrollView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(10))
        }

        box.addView(TextView(this).apply {
            text = "제목: ${ign.title}\n\n내용:\n${ign.body}"
            textSize = sp(13f)
            setTextColor(labelColor)
            setPadding(0, 0, 0, dp(12))
        })

        var dialogRef: AlertDialog? = null

        box.addView(makePillButton(isDark, "가계부에 바로 기록 (강제 통과)", isActive = true) {
            val parsed = NotificationParser.parse(this, ign.title, ign.body)
            val amt = if (parsed.amount > 0L) parsed.amount else 0L
            if (amt <= 0L) {
                Toast.makeText(this, "금액 숫자가 없어 자동 기록할 수 없습니다.", Toast.LENGTH_SHORT).show()
                return@makePillButton
            }
            val effectiveTs = parsed.parsedTimestamp
                ?: if (ign.timestamp > 0L) ign.timestamp else System.currentTimeMillis()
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
                amount = amt,
                raw = parsed.cleanRawText,
                itemsJson = parsed.itemsJson,
                imagePath = "",
                auto = true,
                customTimestamp = effectiveTs
            )
            LedgerStorage.removeIgnoredAlert(this, ign.id)
            dialogRef?.dismiss()
            refreshUI()
            Toast.makeText(this, "가계부에 기록되었습니다.", Toast.LENGTH_SHORT).show()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        })

        box.addView(makePillButton(isDark, "무시 목록에서 삭제") {
            LedgerStorage.removeIgnoredAlert(this, ign.id)
            dialogRef?.dismiss()
            refreshUI()
        }.apply {
            setTextColor(Color.parseColor("#E56B6F"))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        })

        scroll.addView(box)

        dialogRef = AlertDialog.Builder(this, getDialogTheme(isDark))
            .setTitle("무시된 알림 상세")
            .setView(scroll)
            .setNegativeButton("닫기", null)
            .show()
    }

    private fun showRuleDialog(existing: AutoRule?) {
        val isDark = LedgerStorage.isDarkMode(this)
        val labelColor = if (isDark) Color.parseColor("#E5E7EB") else Color.parseColor("#374151")

        val scroll = ScrollView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(10))
        }

        box.addView(TextView(this).apply {
            text = "실행할 동작 (선택한 쪽이 우선 적용됨)"
            textSize = sp(12f)
            setTextColor(labelColor)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, dp(4))
        })

        val actionCodes = listOf("pass", "ignore", "transfer", "category")
        val actionLabels = listOf(
            "✓ 통과 (통과 우선 · 무시 단어가 있어도 포함 단어 일치 시 기록)",
            "🚫 무시 (무시 우선 · 포함 단어가 있어도 무시 단어 일치 시 차단)",
            "⇄ 내 통장간 이동 (통과 우선 · 이체로 자동 분류 및 기록)",
            "🏷️ 특정 카테고리로 자동 분류 (통과 우선 · 지정 카테고리 기록)"
        )
        val normalizedAction = when (existing?.action) {
            "delete", "ignore" -> "ignore"
            "transfer" -> "transfer"
            "category" -> "category"
            else -> "pass"
        }
        val initActionIdx = actionCodes.indexOf(normalizedAction).coerceAtLeast(0)
        val actionSpinner = makeThemedSpinner(isDark, actionLabels, initActionIdx)
        box.addView(actionSpinner)

        box.addView(TextView(this).apply {
            text = "통과 / 분류할 포함 단어 (쉼표로 구분 · 모두 있어야 일치)"
            textSize = sp(12f)
            setTextColor(labelColor)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(12), 0, dp(4))
        })
        val keywordEdit = EditText(this).apply {
            setText(existing?.keyword ?: "")
            hint = "예: 쿠팡, 결제"
            textSize = sp(14f)
            styleDialogEditText(this, isDark)
        }
        box.addView(keywordEdit)

        box.addView(TextView(this).apply {
            text = "무시할 단어 (쉼표로 구분 · 모두 있어야 일치)"
            textSize = sp(12f)
            setTextColor(Color.parseColor("#E56B6F"))
            setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(12), 0, dp(4))
        })
        val ignoreEdit = EditText(this).apply {
            setText(existing?.ignoreKeywords ?: "")
            hint = "예: 쿠팡, 이지페이"
            textSize = sp(14f)
            styleDialogEditText(this, isDark)
        }
        box.addView(ignoreEdit)

        val catLabel = TextView(this).apply {
            text = "지정할 카테고리"
            textSize = sp(12f)
            setTextColor(labelColor)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(12), 0, dp(4))
        }
        val catIdx = NotificationParser.CATEGORIES.indexOf(existing?.category ?: "기타").coerceAtLeast(0)
        val catSpinner = makeThemedSpinner(isDark, NotificationParser.CATEGORIES, catIdx)
        box.addView(catLabel)
        box.addView(catSpinner)

        actionSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val showCat = (position == 3)
                catLabel.visibility = if (showCat) View.VISIBLE else View.GONE
                catSpinner.visibility = if (showCat) View.VISIBLE else View.GONE
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        scroll.addView(box)

        AlertDialog.Builder(this, getDialogTheme(isDark))
            .setTitle(if (existing == null) "단어 통과·무시 규칙 추가" else "단어 통과·무시 규칙 수정")
            .setView(scroll)
            .setPositiveButton("규칙 저장") { _, _ ->
                val kw = keywordEdit.text.toString().trim()
                val ign = ignoreEdit.text.toString().trim()
                if (kw.isEmpty() && ign.isEmpty()) {
                    Toast.makeText(this, "포함 단어 또는 무시 단어를 하나 이상 입력해 주세요.", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val action = actionCodes.getOrElse(actionSpinner.selectedItemPosition) { "pass" }
                val targetCat = if (action == "transfer") "이체/계좌이동" else catSpinner.selectedItem.toString()

                if (existing == null) {
                    LedgerStorage.addAutoRule(this, kw, ign, action, targetCat)
                } else {
                    LedgerStorage.updateAutoRule(this, existing.id, kw, ign, action, targetCat)
                }
                refreshUI()
                Toast.makeText(this, "규칙이 저장되었습니다. '바뀐 규칙 적용'을 누르면 즉시 반영됩니다.", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun findModeIndex(options: List<ModeOption>, code: String): Int {
        val normalized = code.trim().uppercase(Locale.KOREA)
        val idx = options.indexOfFirst { it.code == normalized }
        return if (idx >= 0) idx else 0
    }

    private fun getSelectedModeCode(inputs: FieldExtractorInputs): String {
        val pos = inputs.spinner.selectedItemPosition
        return inputs.options.getOrElse(pos) { inputs.options.first() }.code
    }

    private fun normalizeExtractionOrderCodes(rawOrder: String): List<String> {
        val reverseMap = mapOf(
            "ITEMS" to "ITEMS",
            "세부품목" to "ITEMS",
            "품목" to "ITEMS",
            "ITEM_QUANTITY" to "ITEM_QUANTITY",
            "세부품목수량" to "ITEM_QUANTITY",
            "품목수량" to "ITEM_QUANTITY",
            "ITEM_AMOUNT" to "ITEM_AMOUNT",
            "세부품목가격" to "ITEM_AMOUNT",
            "세부품목금액" to "ITEM_AMOUNT",
            "품목가격" to "ITEM_AMOUNT",
            "품목금액" to "ITEM_AMOUNT",
            "AMOUNT" to "AMOUNT",
            "총금액" to "AMOUNT",
            "금액" to "AMOUNT",
            "QUANTITY" to "QUANTITY",
            "총수량" to "QUANTITY",
            "수량" to "QUANTITY",
            "TIME" to "TIME",
            "알림시간" to "TIME",
            "시간" to "TIME",
            "MERCHANT" to "MERCHANT",
            "결제처" to "MERCHANT",
            "제목" to "MERCHANT",
            "FROM_ACCOUNT" to "FROM_ACCOUNT",
            "보낸곳" to "FROM_ACCOUNT",
            "결제수단" to "FROM_ACCOUNT",
            "출금" to "FROM_ACCOUNT",
            "TO_ACCOUNT" to "TO_ACCOUNT",
            "받는곳" to "TO_ACCOUNT",
            "입금계좌" to "TO_ACCOUNT",
            "입금" to "TO_ACCOUNT"
        )
        val parsed = rawOrder.split(",", "\n", "|")
            .mapNotNull { token ->
                val clean = token.trim()
                reverseMap[clean] ?: reverseMap[clean.uppercase(Locale.KOREA)]
            }
            .distinct()
            .toMutableList()

        for (step in NotificationParser.DEFAULT_EXTRACTION_ORDER) {
            if (!parsed.contains(step)) parsed.add(step)
        }
        return parsed
    }

    private fun orderCodesToKorean(rawOrder: String): String {
        val map = mapOf(
            "ITEMS" to "세부품목",
            "ITEM_QUANTITY" to "세부품목수량",
            "ITEM_AMOUNT" to "세부품목가격",
            "AMOUNT" to "총금액",
            "QUANTITY" to "총수량",
            "TIME" to "알림시간",
            "MERCHANT" to "결제처",
            "FROM_ACCOUNT" to "보낸곳",
            "TO_ACCOUNT" to "받는곳"
        )
        return normalizeExtractionOrderCodes(rawOrder)
            .map { map[it] ?: it }
            .joinToString(", ")
    }

    private fun mergeExcludeWordsWithRanges(baseWords: String, ranges: List<ExcludeRangeDraft>): String {
        val parts = baseWords.split(",", "\n", "|")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .filterNot { it.contains("~") }
            .toMutableList()

        for (r in ranges) {
            val s = r.start.trim()
            val e = r.end.trim()
            if (s.isNotEmpty() || e.isNotEmpty()) {
                parts.add("$s~$e")
            }
        }
        return parts.joinToString(", ")
    }

    private fun extractRangesFromExcludeWords(rawExclude: String): MutableList<ExcludeRangeDraft> {
        val result = mutableListOf<ExcludeRangeDraft>()
        for (tok in rawExclude.split(",", "\n", "|").map { it.trim() }.filter { it.isNotEmpty() }) {
            val idx = tok.indexOf('~')
            if (idx >= 0) {
                val s = tok.substring(0, idx).trim()
                val e = tok.substring(idx + 1).trim()
                if (s.isNotEmpty() || e.isNotEmpty()) {
                    result.add(ExcludeRangeDraft(s, e))
                }
            }
        }
        if (result.isEmpty()) {
            result.add(ExcludeRangeDraft("", ""))
        }
        return result
    }

    private fun formatExcludeWordsWithoutRange(rawExclude: String): String {
        return rawExclude.split(",", "\n", "|")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .filterNot { it.contains("~") }
            .joinToString(", ")
    }

    private fun showParserTemplateDialog(existing: ParserTemplate?) {
        val isDark = LedgerStorage.isDarkMode(this)
        val labelColor = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#111827")
        val secColor = if (isDark) Color.parseColor("#98989D") else Color.parseColor("#6B7280")
        val sectionBg = if (isDark) Color.parseColor("#232326") else Color.parseColor("#F3F4F6")
        val subCardBg = if (isDark) Color.parseColor("#1B1B1E") else Color.WHITE
        val previewBoxBg = if (isDark) Color.parseColor("#171719") else Color.WHITE
        val sidebarBg = if (isDark) Color.parseColor("#161618") else Color.parseColor("#ECECEF")

        val metrics = resources.displayMetrics
        val widthDp = (metrics.widthPixels / metrics.density).toInt()
        val heightDp = (metrics.heightPixels / metrics.density).toInt()
        val isWideFoldLayout = widthDp >= 600

        val bodyHeightPx = dp((heightDp * 0.72f).toInt().coerceAtLeast(360))

        val outerRoot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(8))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val bodyHost = LinearLayout(this).apply {
            orientation = if (isWideFoldLayout) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                if (isWideFoldLayout) bodyHeightPx else ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val topTabScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            visibility = if (isWideFoldLayout) View.GONE else View.VISIBLE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        val topTabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topTabScroll.addView(topTabRow)

        val sideTabScroll = ScrollView(this).apply {
            visibility = if (isWideFoldLayout) View.VISIBLE else View.GONE
            background = roundBg(sidebarBg, 14)
            setPadding(dp(6), dp(6), dp(6), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                dp(132),
                ViewGroup.LayoutParams.MATCH_PARENT
            ).apply { rightMargin = dp(10) }
        }
        val sideTabList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        sideTabScroll.addView(sideTabList)

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            layoutParams = if (isWideFoldLayout) {
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            } else {
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, bodyHeightPx)
            }
        }

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(2), dp(2), dp(2), dp(8))
        }

        fun makeSectionCard(): LinearLayout {
            return LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = roundBg(sectionBg, 14)
                setPadding(dp(12), dp(10), dp(12), dp(12))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) }
            }
        }

        fun addSectionTitle(parent: LinearLayout, title: String) {
            parent.addView(TextView(this).apply {
                text = title
                textSize = sp(13f)
                setTextColor(labelColor)
                setTypeface(null, Typeface.BOLD)
                setPadding(0, 0, 0, dp(6))
            })
        }

        fun addTextEdit(
            parent: LinearLayout,
            label: String,
            initial: String,
            hintStr: String,
            isNumber: Boolean = false,
            multiLine: Boolean = false
        ): EditText {
            parent.addView(TextView(this).apply {
                text = label
                textSize = sp(11.5f)
                setTextColor(secColor)
                setTypeface(null, Typeface.BOLD)
                setPadding(0, dp(4), 0, dp(2))
            })
            val edit = EditText(this).apply {
                setText(initial)
                hint = hintStr
                textSize = sp(13.5f)
                if (isNumber) inputType = InputType.TYPE_CLASS_NUMBER
                if (multiLine) {
                    minLines = 4
                    isSingleLine = false
                    gravity = Gravity.TOP or Gravity.START
                }
                styleDialogEditText(this, isDark)
            }
            parent.addView(edit)
            return edit
        }

        val excludeRanges = extractRangesFromExcludeWords(existing?.excludeWords.orEmpty())
        val initExWords = formatExcludeWordsWithoutRange(existing?.excludeWords.orEmpty())

        val basicInfoCard = makeSectionCard()
        addSectionTitle(basicInfoCard, "기본 조건 및 분류")
        val nameEdit = addTextEdit(basicInfoCard, "규칙 이름", existing?.name ?: "", "예: 쿠팡 다품목 주문")
        val includeEdit = addTextEdit(basicInfoCard, "포함 단어 (쉼표 구분)", existing?.includeWords ?: "", "예: 쿠팡, 구매금액, 판매자")

        basicInfoCard.addView(TextView(this).apply {
            text = "종류 및 카테고리"
            textSize = sp(11.5f)
            setTextColor(secColor)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(8), 0, dp(3))
        })

        val actionKeys = listOf("exp", "inc", "trn", "delete")
        val actionLabels = listOf("- (지출)", "+ (수입)", "⇄ (이체)", "🗑 (자동삭제)")
        val initActionIdx = actionKeys.indexOf(existing?.actionType ?: "exp").coerceAtLeast(0)
        val actionSpinner = makeThemedSpinner(isDark, actionLabels, initActionIdx).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
        }
        basicInfoCard.addView(actionSpinner)

        val catIdx = NotificationParser.CATEGORIES.indexOf(existing?.category ?: "기타").coerceAtLeast(0)
        val catSpinner = makeThemedSpinner(isDark, NotificationParser.CATEGORIES, catIdx)
        basicInfoCard.addView(catSpinner)
        box.addView(basicInfoCard)

        val excludeCard = makeSectionCard()
        addSectionTitle(excludeCard, "원본 전문 기준 제외 단어 및 범위")
        val excludeEdit = addTextEdit(excludeCard, "원본 전문 기준 제외 단어 (쉼표 구분)", initExWords, "예: 할인금액, 배송비")

        val rangeHeaderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8)
                bottomMargin = dp(4)
            }
        }
        rangeHeaderRow.addView(TextView(this).apply {
            text = "원본 전문 기준 제외 범위"
            textSize = sp(11.5f)
            setTextColor(secColor)
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })

        val rangeRowsHost = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val rangeInputPairs = mutableListOf<Pair<EditText, EditText>>()

        fun syncRangeDraftsFromInputs() {
            for (i in excludeRanges.indices) {
                if (i < rangeInputPairs.size) {
                    excludeRanges[i].start = rangeInputPairs[i].first.text.toString()
                    excludeRanges[i].end = rangeInputPairs[i].second.text.toString()
                }
            }
        }

        fun rebuildExcludeRangeViews() {
            rangeRowsHost.removeAllViews()
            rangeInputPairs.clear()

            excludeRanges.forEachIndexed { idx, draft ->
                val rCard = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = roundBg(subCardBg, 10)
                    setPadding(dp(8), dp(8), dp(8), dp(8))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(6) }
                }

                val topBar = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(4) }
                }
                topBar.addView(TextView(this).apply {
                    text = "제외 범위 ${idx + 1}"
                    textSize = sp(11f)
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(labelColor)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                if (excludeRanges.size > 1) {
                    topBar.addView(TextView(this).apply {
                        text = "삭제"
                        textSize = sp(11f)
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(Color.parseColor("#E56B6F"))
                        setPadding(dp(8), dp(2), dp(2), dp(2))
                        setOnClickListener {
                            syncRangeDraftsFromInputs()
                            excludeRanges.removeAt(idx)
                            rebuildExcludeRangeViews()
                        }
                    })
                }
                rCard.addView(topBar)

                val excludeRangeRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val exStartEdit = EditText(this).apply {
                    setText(draft.start)
                    hint = "제외 시작 글자"
                    textSize = sp(13f)
                    styleDialogEditText(this, isDark)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        rightMargin = dp(4)
                    }
                }
                val exEndEdit = EditText(this).apply {
                    setText(draft.end)
                    hint = "제외 끝 글자"
                    textSize = sp(13f)
                    styleDialogEditText(this, isDark)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        leftMargin = dp(4)
                    }
                }
                excludeRangeRow.addView(exStartEdit)
                excludeRangeRow.addView(exEndEdit)
                rCard.addView(excludeRangeRow)

                rangeRowsHost.addView(rCard)
                rangeInputPairs.add(exStartEdit to exEndEdit)
            }
        }

        rangeHeaderRow.addView(makePillButton(isDark, "+ 제외 범위 추가", isActive = true) {
            syncRangeDraftsFromInputs()
            excludeRanges.add(ExcludeRangeDraft("", ""))
            rebuildExcludeRangeViews()
        })

        excludeCard.addView(rangeHeaderRow)
        excludeCard.addView(rangeRowsHost)
        rebuildExcludeRangeViews()
        box.addView(excludeCard)

        val orderCard = makeSectionCard()
        addSectionTitle(orderCard, "품목·가격 분류 전용 설정 및 인식 순서")

        val itemExcludeEdit = addTextEdit(
            orderCard,
            "분류 전용 제외 단어 (품목·가격 분류 시에만 적용 · 원본 유지)",
            existing?.itemExcludeWords ?: "",
            "예: 쿠팡가, 고객문의처, 구매상점명"
        )

        var excludeItemsOn = existing?.excludeExtractedItems ?: true

        val blockEndEdit = addTextEdit(
            orderCard,
            "세부 품목 끝 기준 글자",
            existing?.multiItemBlockEnd ?: "판매자",
            "예: 판매자"
        )

        val excludeItemsBtnView = TextView(this).apply {
            text = if (excludeItemsOn) "✓ 뽑힌 품목 글자를 본문에서 지우기 (켜짐)" else "뽑힌 품목 글자를 본문에서 지우기 (꺼짐)"
            textSize = sp(12f)
            setTypeface(null, Typeface.BOLD)
            setTextColor(if (excludeItemsOn) Color.WHITE else labelColor)
            background = roundBg(
                if (excludeItemsOn) Color.parseColor("#B93844")
                else if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#E5E5EA"),
                12
            )
            setPadding(dp(12), dp(8), dp(12), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8)
                bottomMargin = dp(8)
            }
        }
        orderCard.addView(excludeItemsBtnView)

        excludeItemsBtnView.setOnClickListener {
            excludeItemsOn = !excludeItemsOn
            excludeItemsBtnView.text = if (excludeItemsOn) "✓ 뽑힌 품목 글자를 본문에서 지우기 (켜짐)" else "뽑힌 품목 글자를 본문에서 지우기 (꺼짐)"
            excludeItemsBtnView.setTextColor(if (excludeItemsOn) Color.WHITE else labelColor)
            excludeItemsBtnView.background = roundBg(
                if (excludeItemsOn) Color.parseColor("#B93844")
                else if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#E5E5EA"),
                12
            )
        }

        orderCard.addView(TextView(this).apply {
            text = "인식 순서 (1순위 ~ 9순위 선택 · 중복 선택 시 자동 자리 바꿈)"
            textSize = sp(11.5f)
            setTextColor(secColor)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(4), 0, dp(6))
        })

        val orderOptionChoices = listOf(
            ModeOption("ITEMS", "세부품목"),
            ModeOption("ITEM_QUANTITY", "세부품목수량"),
            ModeOption("ITEM_AMOUNT", "세부품목가격"),
            ModeOption("AMOUNT", "총금액"),
            ModeOption("QUANTITY", "총수량"),
            ModeOption("TIME", "알림시간"),
            ModeOption("MERCHANT", "결제처"),
            ModeOption("FROM_ACCOUNT", "보낸곳"),
            ModeOption("TO_ACCOUNT", "받는곳")
        )
        val orderLabelsList = orderOptionChoices.map { it.koreanLabel }
        val initialOrderCodes = normalizeExtractionOrderCodes(
            existing?.extractionOrder ?: NotificationParser.DEFAULT_EXTRACTION_ORDER.joinToString(",")
        )

        val orderSpinners = mutableListOf<Spinner>()
        var isSwappingOrder = false

        orderOptionChoices.indices.forEach { slotIdx ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6) }
            }

            row.addView(TextView(this).apply {
                text = "${slotIdx + 1}순위"
                textSize = sp(12f)
                setTypeface(null, Typeface.BOLD)
                setTextColor(labelColor)
                layoutParams = LinearLayout.LayoutParams(dp(54), ViewGroup.LayoutParams.WRAP_CONTENT)
            })

            val initCode = initialOrderCodes.getOrElse(slotIdx) { orderOptionChoices[slotIdx].code }
            val initChoiceIdx = orderOptionChoices.indexOfFirst { it.code == initCode }.coerceAtLeast(0)
            val spn = makeThemedSpinner(isDark, orderLabelsList, initChoiceIdx).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            orderSpinners.add(spn)
            row.addView(spn)
            orderCard.addView(row)
        }

        orderSpinners.forEachIndexed { slotIdx, spn ->
            spn.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    if (isSwappingOrder) return
                    val duplicateIdx = orderSpinners.indexOfFirst { other ->
                        other !== spn && other.selectedItemPosition == position
                    }
                    if (duplicateIdx >= 0) {
                        val usedSet = orderSpinners.mapIndexedNotNull { i, s ->
                            if (i == duplicateIdx) null else s.selectedItemPosition
                        }.toSet()
                        val missingChoiceIdx = orderOptionChoices.indices.firstOrNull { !usedSet.contains(it) }
                        if (missingChoiceIdx != null) {
                            isSwappingOrder = true
                            orderSpinners[duplicateIdx].setSelection(missingChoiceIdx)
                            isSwappingOrder = false
                        }
                    }
                }

                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }

        box.addView(orderCard)

        fun addExtractorBlock(
            fieldLabel: String,
            options: List<ModeOption>,
            initialCode: String,
            initialValue: String,
            initialStart: String,
            initialEnd: String,
            valueHint: String,
            startHint: String,
            endHint: String
        ): Pair<LinearLayout, FieldExtractorInputs> {
            val card = makeSectionCard()
            addSectionTitle(card, fieldLabel)

            val modeIdx = findModeIndex(options, initialCode)
            val spinner = makeThemedSpinner(isDark, options.map { it.koreanLabel }, modeIdx)
            card.addView(spinner)

            val valueEdit = addTextEdit(card, "고정값 또는 기준 문자", initialValue, valueHint)

            val rangeRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(6) }
            }

            val startEdit = EditText(this).apply {
                setText(initialStart)
                hint = startHint
                textSize = sp(13f)
                styleDialogEditText(this, isDark)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = dp(4)
                }
            }

            val endEdit = EditText(this).apply {
                setText(initialEnd)
                hint = endHint
                textSize = sp(13f)
                styleDialogEditText(this, isDark)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    leftMargin = dp(4)
                }
            }

            rangeRow.addView(startEdit)
            rangeRow.addView(endEdit)
            card.addView(rangeRow)
            box.addView(card)

            return card to FieldExtractorInputs(options, spinner, valueEdit, startEdit, endEdit)
        }

        val textOptions = listOf(
            ModeOption("AUTO", "자동"),
            ModeOption("FIXED", "고정"),
            ModeOption("AFTER", "~뒤 (~다음)"),
            ModeOption("BEFORE", "~앞 (~이전)"),
            ModeOption("BETWEEN", "~사이 (두 문자 사이)"),
            ModeOption("BETWEEN_INCLUDE_START", "~사이 (첫 글자 포함)"),
            ModeOption("BETWEEN_INCLUDE_END", "~사이 (끝 문자 포함)")
        )

        val amountOptions = listOf(
            ModeOption("FIRST", "첫 번째 금액"),
            ModeOption("LAST", "마지막 금액"),
            ModeOption("FIXED", "고정 금액"),
            ModeOption("AFTER", "~뒤 금액"),
            ModeOption("BEFORE", "~앞 금액"),
            ModeOption("BETWEEN", "~사이 금액"),
            ModeOption("BETWEEN_INCLUDE_START", "~사이 금액 (첫 글자 포함)"),
            ModeOption("BETWEEN_INCLUDE_END", "~사이 금액 (끝 문자 포함)")
        )

        val itemAmountOptions = listOf(
            ModeOption("AUTO", "자동 (품목 옆 금액)"),
            ModeOption("FIRST", "첫 번째 금액"),
            ModeOption("LAST", "마지막 금액"),
            ModeOption("FIXED", "고정 금액"),
            ModeOption("AFTER", "~뒤 금액"),
            ModeOption("BEFORE", "~앞 금액"),
            ModeOption("BETWEEN", "~사이 금액"),
            ModeOption("BETWEEN_INCLUDE_START", "~사이 금액 (첫 글자 포함)"),
            ModeOption("BETWEEN_INCLUDE_END", "~사이 금액 (끝 문자 포함)")
        )

        val timeOptions = listOf(
            ModeOption("AUTO", "자동 (알림 발생·현재 시간)"),
            ModeOption("FIXED", "고정 시간"),
            ModeOption("AFTER", "~뒤 시간"),
            ModeOption("BEFORE", "~앞 시간"),
            ModeOption("BETWEEN", "~사이 시간"),
            ModeOption("BETWEEN_INCLUDE_START", "~사이 시간 (첫 글자 포함)"),
            ModeOption("BETWEEN_INCLUDE_END", "~사이 시간 (끝 문자 포함)")
        )

        val (itemCard, itemInputs) = addExtractorBlock(
            fieldLabel = "품목 추가 기준 (같은 기준으로 반복 추출)",
            options = textOptions,
            initialCode = existing?.itemMode ?: "AUTO",
            initialValue = existing?.itemValue ?: "",
            initialStart = existing?.itemStart ?: "",
            initialEnd = existing?.itemEnd ?: "",
            valueHint = "고정 품목명 또는 ~뒤/~앞 기준 문자",
            startHint = "시작 문자 (예: 쿠팡(주))",
            endHint = "끝 문자 (예: 개)"
        )

        val (itemQuantityCard, itemQuantityInputs) = addExtractorBlock(
            fieldLabel = "세부 품목 수량 기준",
            options = textOptions,
            initialCode = existing?.itemQuantityMode ?: "AUTO",
            initialValue = existing?.itemQuantityValue ?: "",
            initialStart = existing?.itemQuantityStart ?: "",
            initialEnd = existing?.itemQuantityEnd ?: "",
            valueHint = "고정 수량(예: 2) 또는 ~뒤/~앞 기준 문자",
            startHint = "시작 문자 (예: 원)",
            endHint = "끝 문자 (예: 원)"
        )

        val (quantityCard, quantityInputs) = addExtractorBlock(
            fieldLabel = "총 수량 추출",
            options = textOptions,
            initialCode = existing?.quantityMode ?: "AUTO",
            initialValue = existing?.quantityValue ?: "",
            initialStart = existing?.quantityStart ?: "",
            initialEnd = existing?.quantityEnd ?: "",
            valueHint = "고정 수량(예: 1개) 또는 ~뒤/~앞 기준 문자",
            startHint = "시작 문자 (예: 수량:)",
            endHint = "끝 문자 (예: 개)"
        )

        val (itemAmountCard, itemAmountInputs) = addExtractorBlock(
            fieldLabel = "세부 품목 가격 기준",
            options = itemAmountOptions,
            initialCode = existing?.itemAmountMode ?: "AUTO",
            initialValue = existing?.itemAmountValue ?: "",
            initialStart = existing?.itemAmountStart ?: "",
            initialEnd = existing?.itemAmountEnd ?: "",
            valueHint = "고정 단가(숫자) 또는 ~뒤/~앞 기준 문자",
            startHint = "시작 문자 (예: 개)",
            endHint = "끝 문자 (예: 원)"
        )

        val (amountCard, amountInputs) = addExtractorBlock(
            fieldLabel = "총 금액 추출",
            options = amountOptions,
            initialCode = existing?.amountMode ?: "FIRST",
            initialValue = existing?.amountValue ?: "",
            initialStart = existing?.amountStart ?: "",
            initialEnd = existing?.amountEnd ?: "",
            valueHint = "고정 금액(숫자) 또는 ~뒤/~앞 기준 문자",
            startHint = "시작 문자 (예: 총 결제금액)",
            endHint = "끝 문자 (예: 원)"
        )

        val (timeCard, timeInputs) = addExtractorBlock(
            fieldLabel = "알림시간 설정 / 추출",
            options = timeOptions,
            initialCode = existing?.timeMode ?: "AUTO",
            initialValue = existing?.timeValue ?: "",
            initialStart = existing?.timeStart ?: "",
            initialEnd = existing?.timeEnd ?: "",
            valueHint = "고정 시각(예: 14:30) 또는 ~뒤/~앞 기준 문자",
            startHint = "시작 문자 (예: 결제일시)",
            endHint = "끝 문자"
        )

        val (merchantCard, merchantInputs) = addExtractorBlock(
            fieldLabel = "결제처 / 제목 추출",
            options = textOptions,
            initialCode = existing?.merchantMode ?: "AUTO",
            initialValue = existing?.merchantValue ?: "",
            initialStart = existing?.merchantStart ?: "",
            initialEnd = existing?.merchantEnd ?: "",
            valueHint = "고정 결제처(예: 쿠팡) 또는 ~뒤/~앞 기준 문자",
            startHint = "시작 문자",
            endHint = "끝 문자"
        )

        val (fromAccCard, fromAccInputs) = addExtractorBlock(
            fieldLabel = "보낸 곳 / 결제수단 추출",
            options = textOptions,
            initialCode = existing?.fromAccountMode ?: "AUTO",
            initialValue = existing?.fromAccountValue ?: "",
            initialStart = existing?.fromAccountStart ?: "",
            initialEnd = existing?.fromAccountEnd ?: "",
            valueHint = "고정 결제수단 또는 ~뒤/~앞 기준 문자",
            startHint = "시작 문자",
            endHint = "끝 문자"
        )

        val (toAccCard, toAccInputs) = addExtractorBlock(
            fieldLabel = "받는 곳 / 입금 계좌 추출",
            options = textOptions,
            initialCode = existing?.toAccountMode ?: "AUTO",
            initialValue = existing?.toAccountValue ?: "",
            initialStart = existing?.toAccountStart ?: "",
            initialEnd = existing?.toAccountEnd ?: "",
            valueHint = "고정 계좌 또는 ~뒤/~앞 기준 문자",
            startHint = "시작 문자",
            endHint = "끝 문자"
        )

        val previewCard = makeSectionCard()
        addSectionTitle(previewCard, "예시 본문 테스트 (원문 vs 추출 결과)")

        val sampleEdit = addTextEdit(
            previewCard,
            "예시 알림·영수증 본문 붙여넣기",
            "",
            "여기에 결제 알림이나 영수증 원문을 붙여넣고 '결과 미리보기 갱신'을 눌러보세요.",
            multiLine = true
        )

        val rawResultBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg(previewBoxBg, 10)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        rawResultBox.addView(TextView(this).apply {
            text = "원문 (분류 제외/품목 반영 후 남은 본문)"
            textSize = sp(11.5f)
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#6495ED"))
        })
        val rawOutputView = TextView(this).apply {
            text = "예시 본문을 입력하고 버튼을 누르면 표시됩니다."
            textSize = sp(12f)
            setTextColor(labelColor)
            setPadding(0, dp(4), 0, 0)
        }
        rawResultBox.addView(rawOutputView)

        val parsedResultBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg(previewBoxBg, 10)
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        parsedResultBox.addView(TextView(this).apply {
            text = "결과 (추출된 결제 정보 및 개별 세부 품목)"
            textSize = sp(11.5f)
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#34D399"))
        })
        val parsedOutputView = TextView(this).apply {
            text = "예시 본문을 입력하고 버튼을 누르면 표시됩니다."
            textSize = sp(12f)
            setTextColor(labelColor)
            setPadding(0, dp(4), 0, 0)
        }
        parsedResultBox.addView(parsedOutputView)

        fun collectSelectedOrderCodes(): String {
            return orderSpinners
                .map { spn -> orderOptionChoices.getOrElse(spn.selectedItemPosition) { orderOptionChoices.first() }.code }
                .distinct()
                .joinToString(",")
        }

        fun buildDraftTemplate(): ParserTemplate {
            syncRangeDraftsFromInputs()
            val actionCode = actionKeys.getOrElse(actionSpinner.selectedItemPosition) { "exp" }
            val selectedCat = catSpinner.selectedItem.toString()
            val mappedOrder = collectSelectedOrderCodes()
            val combinedExWords = mergeExcludeWordsWithRanges(
                baseWords = excludeEdit.text.toString().trim(),
                ranges = excludeRanges
            )
            return ParserTemplate(
                id = existing?.id ?: "",
                name = nameEdit.text.toString().trim().ifEmpty { "미리보기 규칙" },
                includeWords = includeEdit.text.toString().trim(),
                excludeWords = combinedExWords,
                itemExcludeWords = itemExcludeEdit.text.toString().trim(),
                actionType = actionCode,
                category = selectedCat,
                multiItemEnabled = true,
                multiItemBlockEnd = blockEndEdit.text.toString().trim().ifEmpty { "판매자" },
                excludeExtractedItems = excludeItemsOn,
                extractionOrder = mappedOrder,
                merchantMode = getSelectedModeCode(merchantInputs),
                merchantValue = merchantInputs.valueEdit.text.toString().trim(),
                merchantStart = merchantInputs.startEdit.text.toString().trim(),
                merchantEnd = merchantInputs.endEdit.text.toString().trim(),
                fromAccountMode = getSelectedModeCode(fromAccInputs),
                fromAccountValue = fromAccInputs.valueEdit.text.toString().trim(),
                fromAccountStart = fromAccInputs.startEdit.text.toString().trim(),
                fromAccountEnd = fromAccInputs.endEdit.text.toString().trim(),
                toAccountMode = getSelectedModeCode(toAccInputs),
                toAccountValue = toAccInputs.valueEdit.text.toString().trim(),
                toAccountStart = toAccInputs.startEdit.text.toString().trim(),
                toAccountEnd = toAccInputs.endEdit.text.toString().trim(),
                itemMode = getSelectedModeCode(itemInputs),
                itemValue = itemInputs.valueEdit.text.toString().trim(),
                itemStart = itemInputs.startEdit.text.toString().trim(),
                itemEnd = itemInputs.endEdit.text.toString().trim(),
                itemQuantityMode = getSelectedModeCode(itemQuantityInputs),
                itemQuantityValue = itemQuantityInputs.valueEdit.text.toString().trim(),
                itemQuantityStart = itemQuantityInputs.startEdit.text.toString().trim(),
                itemQuantityEnd = itemQuantityInputs.endEdit.text.toString().trim(),
                itemAmountMode = getSelectedModeCode(itemAmountInputs),
                itemAmountValue = itemAmountInputs.valueEdit.text.toString().trim(),
                itemAmountStart = itemAmountInputs.startEdit.text.toString().trim(),
                itemAmountEnd = itemAmountInputs.endEdit.text.toString().trim(),
                amountMode = getSelectedModeCode(amountInputs),
                amountValue = amountInputs.valueEdit.text.toString().trim(),
                amountStart = amountInputs.startEdit.text.toString().trim(),
                amountEnd = amountInputs.endEdit.text.toString().trim(),
                quantityMode = getSelectedModeCode(quantityInputs),
                quantityValue = quantityInputs.valueEdit.text.toString().trim(),
                quantityStart = quantityInputs.startEdit.text.toString().trim(),
                quantityEnd = quantityInputs.endEdit.text.toString().trim(),
                timeMode = getSelectedModeCode(timeInputs),
                timeValue = timeInputs.valueEdit.text.toString().trim(),
                timeStart = timeInputs.startEdit.text.toString().trim(),
                timeEnd = timeInputs.endEdit.text.toString().trim()
            )
        }

        val nf = NumberFormat.getNumberInstance(Locale.KOREA)
        lateinit var runPreviewBtn: TextView
        runPreviewBtn = makePillButton(isDark, "결과 미리보기 갱신", isActive = true) {
            runPreviewBtn.clearFocus()
            sampleEdit.clearFocus()
            val sample = sampleEdit.text.toString()
            val draft = buildDraftTemplate()
            val preview = NotificationParser.previewTemplate(this, draft, sample)
            val p = preview.parsed

            rawOutputView.text = if (preview.remainingTextAfterItems.isBlank()) {
                "(남은 본문 없음)"
            } else {
                preview.remainingTextAfterItems
            }

            val flowDesc = listOf(p.fromAccount.trim(), p.toAccount.trim())
                .filter { it.isNotEmpty() }
                .joinToString(" → ")
                .ifEmpty { "-" }

            val timeDesc = if (p.parsedDateLabel.isNotBlank()) {
                "${p.parsedDateLabel} (규칙 지정/추출)"
            } else {
                "자동 (알림 발생·현재 시간)"
            }

            val separateItemsText = formatSeparateSubItemsPreview(p.itemsJson, nf)

            parsedOutputView.text = buildString {
                append("저장 여부: ${if (p.shouldSave) "기록됨" else "저장 안 됨 / 확인 필요"}\n")
                append("종류/카테고리: ${p.type} / ${p.category}\n")
                append("결제처/제목: ${p.merchant.ifEmpty { "-" }}\n")
                append("경로(보낸곳→받는곳): $flowDesc\n")
                append("알림시간: $timeDesc\n")
                append("총 금액: ${nf.format(p.amount)}원 · 총 수량: ${p.totalQuantity.ifEmpty { "-" }}\n\n")
                append("세부 품목 (품목별 분리):\n$separateItemsText")
            }
        }.apply {
            isFocusableInTouchMode = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8)
                bottomMargin = dp(8)
            }
        }

        previewCard.addView(runPreviewBtn)
        previewCard.addView(rawResultBox)
        previewCard.addView(parsedResultBox)
        box.addView(previewCard)

        var dialogRef: AlertDialog? = null
        val deleteRuleBtn: TextView? = if (existing != null) {
            makePillButton(isDark, "규칙 삭제", isActive = false) {
                LedgerStorage.removeParserTemplate(this@MainActivity, existing.id)
                dialogRef?.dismiss()
                refreshUI()
                Toast.makeText(this@MainActivity, "\"${existing.name}\" 규칙이 삭제되었습니다.", Toast.LENGTH_SHORT).show()
            }.apply {
                setTextColor(Color.parseColor("#E56B6F"))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(4) }
            }.also { box.addView(it) }
        } else {
            null
        }

        val tabSections: List<Pair<String, List<View>>> = listOf(
            "기본·조건" to listOf(basicInfoCard),
            "제외·범위" to listOf(excludeCard),
            "분류·순서" to listOf(orderCard),
            "품목·수량" to listOf(itemCard, itemQuantityCard, quantityCard),
            "품목가격·총액" to listOf(itemAmountCard, amountCard),
            "알림시간" to listOf(timeCard),
            "결제처·계좌" to listOf(merchantCard, fromAccCard, toAccCard),
            "미리보기" to listOfNotNull(previewCard, deleteRuleBtn)
        )

        var selectedTabIdx = 0
        val topTabButtons = mutableListOf<TextView>()
        val sideTabButtons = mutableListOf<TextView>()

        topTabRow.removeAllViews()
        sideTabList.removeAllViews()

        fun applySelectedSectionTab(idx: Int) {
            selectedTabIdx = idx
            val activeBg = Color.parseColor("#B93844")
            val inactiveBg = if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#E5E5EA")
            val inactiveTxt = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#111827")

            topTabButtons.forEachIndexed { bIdx, btn ->
                val active = (bIdx == selectedTabIdx)
                btn.background = roundBg(if (active) activeBg else inactiveBg, 16)
                btn.setTextColor(if (active) Color.WHITE else inactiveTxt)
                btn.setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
            }

            sideTabButtons.forEachIndexed { bIdx, btn ->
                val active = (bIdx == selectedTabIdx)
                btn.background = roundBg(if (active) activeBg else inactiveBg, 12)
                btn.setTextColor(if (active) Color.WHITE else inactiveTxt)
                btn.setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
            }

            tabSections.forEachIndexed { sIdx, (_, views) ->
                val vis = if (sIdx == selectedTabIdx) View.VISIBLE else View.GONE
                for (v in views) {
                    v.visibility = vis
                }
            }
            scroll.scrollTo(0, 0)
        }

        tabSections.forEachIndexed { idx, (tabLabel, _) ->
            val topBtn = TextView(this).apply {
                text = tabLabel
                textSize = sp(12f)
                gravity = Gravity.CENTER
                setPadding(dp(11), dp(7), dp(11), dp(7))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = dp(6) }
                setOnClickListener { applySelectedSectionTab(idx) }
            }
            topTabButtons.add(topBtn)
            topTabRow.addView(topBtn)

            val sideBtn = TextView(this).apply {
                text = tabLabel
                textSize = sp(12.5f)
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(11), dp(12), dp(11))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6) }
                setOnClickListener { applySelectedSectionTab(idx) }
            }
            sideTabButtons.add(sideBtn)
            sideTabList.addView(sideBtn)
        }

        applySelectedSectionTab(0)

        scroll.addView(box)
        outerRoot.addView(topTabScroll)
        bodyHost.addView(sideTabScroll)
        bodyHost.addView(scroll)
        outerRoot.addView(bodyHost)

        dialogRef = AlertDialog.Builder(this, getDialogTheme(isDark))
            .setTitle(if (existing == null) "양식 규칙 추가" else "양식 규칙 수정")
            .setView(outerRoot)
            .setPositiveButton("저장") { _, _ ->
                val tplName = nameEdit.text.toString().trim()
                val incWords = includeEdit.text.toString().trim()
                if (tplName.isEmpty() || incWords.isEmpty()) {
                    Toast.makeText(this, "규칙 이름과 포함 단어를 입력해 주세요.", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }

                val built = buildDraftTemplate().copy(name = tplName)
                if (existing == null) {
                    LedgerStorage.addParserTemplate(this, built)
                } else {
                    LedgerStorage.updateParserTemplate(this, built)
                }
                refreshUI()
                Toast.makeText(this, "\"$tplName\" 규칙이 저장되었습니다.", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("취소", null)
            .create()

        dialogRef.show()
        dialogRef.window?.setLayout(
            (metrics.widthPixels * 0.96f).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    private fun buildSummaryCard(
        title: String,
        totalInc: Long,
        totalExp: Long,
        totalTrn: Long,
        bgCard: Int,
        textPrimary: Int,
        textSecondary: Int,
        incColor: Int,
        expColor: Int,
        trnColor: Int,
        compact: Boolean
    ): LinearLayout {
        val nf = NumberFormat.getNumberInstance(Locale.KOREA)
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg(bgCard, 14)
            setPadding(dp(if (compact) 10 else 16), dp(14), dp(if (compact) 10 else 16), dp(14))
            gravity = Gravity.CENTER

            addView(TextView(this@MainActivity).apply {
                text = title
                setTextColor(textSecondary)
                textSize = sp(if (compact) 11f else 12f)
                gravity = Gravity.CENTER
            })
            addView(TextView(this@MainActivity).apply {
                text = "${nf.format((totalInc - totalExp).toLong())}원"
                setTextColor(textPrimary)
                textSize = sp(if (compact) 21f else 25f)
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(0, dp(4), 0, dp(6))
            })

            val row = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            row.addView(TextView(this@MainActivity).apply {
                text = "+${nf.format(totalInc.toLong())}원"
                setTextColor(incColor)
                textSize = sp(if (compact) 12f else 14f)
                setTypeface(null, Typeface.BOLD)
                setPadding(dp(8), 0, dp(8), 0)
            })
            row.addView(TextView(this@MainActivity).apply {
                text = "-${nf.format(totalExp.toLong())}원"
                setTextColor(expColor)
                textSize = sp(if (compact) 12f else 14f)
                setTypeface(null, Typeface.BOLD)
                setPadding(dp(8), 0, dp(8), 0)
            })
            if (totalTrn > 0L) {
                row.addView(TextView(this@MainActivity).apply {
                    text = "⇄${nf.format(totalTrn.toLong())}원"
                    setTextColor(trnColor)
                    textSize = sp(if (compact) 12f else 14f)
                    setTypeface(null, Typeface.BOLD)
                    setPadding(dp(8), 0, dp(8), 0)
                })
            }
            addView(row)
        }
    }

    private fun renderRecordCards(
        targetContainer: LinearLayout,
        records: List<JSONObject>,
        bgCard: Int,
        textSecondary: Int,
        incColor: Int,
        expColor: Int,
        trnColor: Int,
        nf: NumberFormat,
        compact: Boolean
    ) {
        val sortedRecords = records.sortedByDescending { getRecordTimestamp(it) }

        if (sortedRecords.isEmpty()) {
            targetContainer.addView(TextView(this).apply {
                text = "해당 조건의 내역이 없습니다."
                setTextColor(textSecondary)
                textSize = sp(13f)
                gravity = Gravity.CENTER
                setPadding(0, dp(24), 0, dp(24))
            })
            return
        }

        for (obj in sortedRecords) {
            val type = obj.optString("type", "exp")
            val merchant = obj.optString("merchant", obj.optString("desc", ""))
            val amount = obj.optLong("amount", 0L)
            val date = obj.optString("date", "")
            val imagePath = obj.optString("imagePath", "")
            val isAuto = obj.optBoolean("auto", false)

            val subItems = parseSubItems(obj)
            val categorySummary = formatCardCategorySummary(obj, subItems)
            val flowText = formatPaymentFlowText(obj)
            val subCountText = if (subItems.isNotEmpty()) {
                val totalSubQty = subItems.sumOf { it.qty.coerceAtLeast(1) }
                "세부 품목 ${subItems.size}종 (총 ${totalSubQty}개)"
            } else {
                obj.optString("quantity", "").ifBlank { "세부 품목 0개" }
            }

            val sign = when (type) {
                "inc" -> "+"
                "trn" -> "⇄ "
                else -> "-"
            }
            val entryColor = when (type) {
                "inc" -> incColor
                "trn" -> trnColor
                else -> expColor
            }

            val itemCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = roundBg(bgCard, 12)
                setPadding(dp(if (compact) 10 else 14), dp(11), dp(if (compact) 10 else 14), dp(11))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(7) }
                setOnClickListener { showEditDialog(obj) }
            }

            val topRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val leftCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }

            val metaLine = buildString {
                append("[$categorySummary]")
                append(" · $subCountText")
                if (isAuto) append(" · 자동")
                if (imagePath.isNotEmpty() && File(imagePath).exists()) append(" · 첨부")
            }
            leftCol.addView(TextView(this).apply {
                text = metaLine
                setTextColor(textSecondary)
                textSize = sp(10.5f)
                setTypeface(null, Typeface.BOLD)
            })

            leftCol.addView(TextView(this).apply {
                text = merchant
                setTextColor(entryColor)
                textSize = sp(if (compact) 14f else 15.5f)
                setTypeface(null, Typeface.BOLD)
                setPadding(0, dp(2), 0, dp(2))
            })

            val subLine = buildString {
                append(date)
                if (flowText.isNotEmpty()) {
                    append(" · $flowText")
                }
            }
            leftCol.addView(TextView(this).apply {
                text = subLine
                setTextColor(textSecondary)
                textSize = sp(11f)
            })
            topRow.addView(leftCol)

            val rightCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.END
                setPadding(dp(8), 0, 0, 0)
            }
            rightCol.addView(TextView(this).apply {
                text = "$sign${nf.format(amount.toLong())}원"
                setTextColor(entryColor)
                textSize = sp(if (compact) 13.5f else 15.5f)
                setTypeface(null, Typeface.BOLD)
            })
            rightCol.addView(TextView(this).apply {
                text = "상세/품목 ▶"
                setTextColor(textSecondary)
                textSize = sp(10f)
                setPadding(0, dp(2), 0, 0)
            })
            topRow.addView(rightCol)
            itemCard.addView(topRow)

            targetContainer.addView(itemCard)
        }
    }

    private fun showManualAddDialog() {
        val isDark = LedgerStorage.isDarkMode(this)
        val labelColor = if (isDark) Color.parseColor("#E5E7EB") else Color.parseColor("#374151")

        var selectedTimestamp = System.currentTimeMillis()
        var selectedDateStr = SimpleDateFormat("MM/dd HH:mm", Locale.KOREA).format(Date(selectedTimestamp))

        val scroll = ScrollView(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(10))
        }

        val dateRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
        }
        val dateText = TextView(this).apply {
            text = "날짜: $selectedDateStr"
            textSize = sp(13f)
            setTextColor(labelColor)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        dateRow.addView(dateText)
        dateRow.addView(makePillButton(isDark, "날짜선택") {
            val cal = Calendar.getInstance().apply { timeInMillis = selectedTimestamp }
            DatePickerDialog(
                this@MainActivity,
                getDialogTheme(isDark),
                { _, y, m, d ->
                    cal.set(Calendar.YEAR, y)
                    cal.set(Calendar.MONTH, m)
                    cal.set(Calendar.DAY_OF_MONTH, d)
                    selectedTimestamp = cal.timeInMillis
                    selectedDateStr = SimpleDateFormat("MM/dd HH:mm", Locale.KOREA).format(Date(selectedTimestamp))
                    dateText.text = "날짜: $selectedDateStr"
                },
                cal.get(Calendar.YEAR),
                cal.get(Calendar.MONTH),
                cal.get(Calendar.DAY_OF_MONTH)
            ).show()
        })
        container.addView(dateRow)

        val row1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, dp(6))
        }
        val typeSpinner = makeThemedSpinner(isDark, listOf("- (지출)", "+ (수입)", "⇄ (이체)"), 0).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(6)
            }
        }
        val catSpinner = makeThemedSpinner(isDark, NotificationParser.CATEGORIES, 0).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f)
        }
        row1.addView(typeSpinner)
        row1.addView(catSpinner)
        container.addView(row1)

        fun makeInput(label: String, hintStr: String, isNumber: Boolean = false, multiLine: Boolean = false): EditText {
            container.addView(TextView(this).apply {
                text = label
                textSize = sp(12f)
                setTextColor(labelColor)
                setTypeface(null, Typeface.BOLD)
                setPadding(0, dp(6), 0, dp(3))
            })
            val edit = EditText(this).apply {
                hint = hintStr
                textSize = sp(14f)
                if (isNumber) inputType = InputType.TYPE_CLASS_NUMBER
                if (multiLine) {
                    minLines = 2
                    isSingleLine = false
                }
                styleDialogEditText(this, isDark)
            }
            container.addView(edit)
            return edit
        }

        val merchantInput = makeInput("제목 / 결제처", "예: 쿠팡, Google Play, 농협 → 토뱅이정현")
        val fromInput = makeInput("보낸 곳 / 결제수단 (선택)", "예: 국민 신용카드, Toss: 이정*")
        val toInput = makeInput("받는 곳 / 입금 계좌 (선택)", "예: 쿠팡 또는 토뱅이정현")
        val itemInput = makeInput("상세 품목 및 개별 금액 (선택)", "예: • [식비] 바나나 (1개) : 5,540원", multiLine = true)
        val qtyInput = makeInput("총 수량 (선택)", "예: 2개")
        val amountInput = makeInput("합산 금액 (원)", "숫자만 입력", isNumber = true)

        scroll.addView(container)

        AlertDialog.Builder(this, getDialogTheme(isDark))
            .setTitle("1회 결제 내역 추가")
            .setView(scroll)
            .setPositiveButton("저장") { _, _ ->
                val rawMerchant = merchantInput.text.toString().trim()
                val fromAcc = fromInput.text.toString().trim()
                val toAcc = toInput.text.toString().trim()
                val merchant = rawMerchant.ifEmpty {
                    if (fromAcc.isNotEmpty() || toAcc.isNotEmpty()) "${fromAcc.ifEmpty { "출금" }} → ${toAcc.ifEmpty { "입금" }}" else ""
                }
                val amt = amountInput.text.toString().trim().toLongOrNull() ?: 0L
                if (merchant.isNotEmpty() && amt > 0) {
                    val type = when (typeSpinner.selectedItemPosition) {
                        1 -> "inc"
                        2 -> "trn"
                        else -> "exp"
                    }
                    val cat = if (type == "trn" && catSpinner.selectedItemPosition == 0) {
                        "이체/계좌이동"
                    } else {
                        catSpinner.selectedItem.toString()
                    }
                    val item = itemInput.text.toString().trim()
                    val qty = qtyInput.text.toString().trim()

                    LedgerStorage.addManualRecordWithDate(
                        context = this,
                        type = type,
                        category = cat,
                        merchant = merchant,
                        fromAccount = fromAcc,
                        toAccount = toAcc,
                        item = item,
                        quantity = qty,
                        amount = amt,
                        dateStr = selectedDateStr,
                        timestamp = selectedTimestamp
                    )
                    refreshUI()
                } else {
                    Toast.makeText(this, "제목(또는 계좌)과 금액을 입력해 주세요.", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun showEmailConfigDialog() {
        val isDark = LedgerStorage.isDarkMode(this)
        val descColor = if (isDark) Color.parseColor("#E5E7EB") else Color.parseColor("#374151")
        val labelColor = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#111827")
        val statusBoxBg = if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#E5E5EA")

        var tempStart = LedgerStorage.getEmailPeriodStart(this)
        var tempEnd = LedgerStorage.getEmailPeriodEnd(this)

        val scroll = ScrollView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(10))
        }

        val savedProv = LedgerStorage.getEmailProvider(this)
        val savedAddr = LedgerStorage.getEmailAddress(this)
        val provLabel = if (savedProv == "naver") "네이버 메일" else "Gmail"

        val statusBanner = TextView(this).apply {
            text = if (savedAddr.isNotEmpty()) {
                "● 현재 연결된 이메일: $provLabel ($savedAddr)"
            } else {
                "○ 현재 연결된 이메일이 없습니다."
            }
            textSize = sp(13f)
            setTypeface(null, Typeface.BOLD)
            setTextColor(if (savedAddr.isNotEmpty()) Color.parseColor("#34D399") else descColor)
            background = roundBg(statusBoxBg, 10)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }
        box.addView(statusBanner)

        val providerSpinner = makeThemedSpinner(
            isDark,
            listOf("Gmail (imap.gmail.com)", "네이버 메일 (imap.naver.com)"),
            if (savedProv == "naver") 1 else 0
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        box.addView(providerSpinner)

        val emailEdit = EditText(this).apply {
            hint = "이메일 주소 (예: cksqlsgus@gmail.com)"
            inputType = InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            setText(savedAddr)
            textSize = sp(14f)
            styleDialogEditText(this, isDark)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        box.addView(emailEdit)

        val passEdit = EditText(this).apply {
            hint = "앱 비밀번호 (16자리, 띄어쓰기 없이 입력)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(LedgerStorage.getEmailPassword(this@MainActivity))
            textSize = sp(14f)
            styleDialogEditText(this, isDark)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }
        box.addView(passEdit)

        box.addView(TextView(this).apply {
            text = "자동으로 불러올 이메일 기간 설정"
            textSize = sp(12f)
            setTextColor(labelColor)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(2), 0, dp(6))
        })

        val fmt = SimpleDateFormat("yyyy.MM.dd", Locale.KOREA)
        val rangeDisplay = TextView(this).apply {
            text = "${fmt.format(Date(tempStart))} ~ ${fmt.format(Date(tempEnd))}"
            textSize = sp(13f)
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#34D399"))
            background = roundBg(statusBoxBg, 10)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
        }
        box.addView(rangeDisplay)

        fun updateRangeLabel() {
            rangeDisplay.text = "${fmt.format(Date(tempStart))} ~ ${fmt.format(Date(tempEnd))}"
        }

        val presetRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
        }

        fun addRangePreset(label: String, daysBack: Int, isThisMonth: Boolean = false) {
            val btn = makePillButton(isDark, label) {
                val nowCal = Calendar.getInstance()
                val y = nowCal.get(Calendar.YEAR)
                val m = nowCal.get(Calendar.MONTH)
                val d = nowCal.get(Calendar.DAY_OF_MONTH)
                if (isThisMonth) {
                    tempStart = startOfDay(y, m, 1)
                    tempEnd = endOfDay(y, m, nowCal.getActualMaximum(Calendar.DAY_OF_MONTH))
                } else {
                    val startCal = Calendar.getInstance().apply { add(Calendar.DAY_OF_MONTH, -daysBack) }
                    tempStart = startOfDay(startCal.get(Calendar.YEAR), startCal.get(Calendar.MONTH), startCal.get(Calendar.DAY_OF_MONTH))
                    tempEnd = endOfDay(y, m, d)
                }
                updateRangeLabel()
            }.apply {
                textSize = sp(11f)
                setPadding(dp(6), dp(6), dp(6), dp(6))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = dp(4)
                }
            }
            presetRow.addView(btn)
        }

        addRangePreset("오늘", 0)
        addRangePreset("7일", 6)
        addRangePreset("30일", 29)
        addRangePreset("이번 달", 0, isThisMonth = true)
        box.addView(presetRow)

        val datePickRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }
        val startPickBtn = makePillButton(isDark, "시작일 변경") {
            val cal = Calendar.getInstance().apply { timeInMillis = tempStart }
            DatePickerDialog(
                this@MainActivity,
                getDialogTheme(isDark),
                { _, y, m, d ->
                    tempStart = startOfDay(y, m, d)
                    if (tempEnd < tempStart) tempEnd = endOfDay(y, m, d)
                    updateRangeLabel()
                },
                cal.get(Calendar.YEAR),
                cal.get(Calendar.MONTH),
                cal.get(Calendar.DAY_OF_MONTH)
            ).show()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(6)
            }
        }
        val endPickBtn = makePillButton(isDark, "종료일 변경") {
            val cal = Calendar.getInstance().apply { timeInMillis = tempEnd }
            DatePickerDialog(
                this@MainActivity,
                getDialogTheme(isDark),
                { _, y, m, d ->
                    tempEnd = endOfDay(y, m, d)
                    if (tempStart > tempEnd) tempStart = startOfDay(y, m, d)
                    updateRangeLabel()
                },
                cal.get(Calendar.YEAR),
                cal.get(Calendar.MONTH),
                cal.get(Calendar.DAY_OF_MONTH)
            ).show()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        datePickRow.addView(startPickBtn)
        datePickRow.addView(endPickBtn)
        box.addView(datePickRow)

        fun triggerEmailSync(startMs: Long, endMs: Long) {
            Toast.makeText(this@MainActivity, "설정한 기간의 이메일 내역을 불러오는 중...", Toast.LENGTH_SHORT).show()
            Thread {
                val resultMsg = EmailImapFetcher.fetchEmailsInPeriod(this@MainActivity, startMs, endMs)
                runOnUiThread {
                    Toast.makeText(this@MainActivity, resultMsg, Toast.LENGTH_LONG).show()
                    refreshUI()
                }
            }.start()
        }

        val syncNowBtn = makePillButton(isDark, "설정한 기간 이메일 지금 가져오기", isActive = true) {
            val prov = if (providerSpinner.selectedItemPosition == 1) "naver" else "gmail"
            val addr = emailEdit.text.toString().trim()
            val pw = passEdit.text.toString().replace(" ", "").trim()
            if (addr.isEmpty() || pw.isEmpty()) {
                Toast.makeText(this@MainActivity, "이메일과 앱 비밀번호를 먼저 입력하세요.", Toast.LENGTH_SHORT).show()
                return@makePillButton
            }
            LedgerStorage.saveEmailConfig(this@MainActivity, prov, addr, pw)
            LedgerStorage.saveEmailPeriod(this@MainActivity, tempStart, tempEnd)
            val pName = if (prov == "naver") "네이버 메일" else "Gmail"
            statusBanner.text = "● 현재 연결된 이메일: $pName ($addr)"
            statusBanner.setTextColor(Color.parseColor("#34D399"))
            triggerEmailSync(tempStart, tempEnd)
        }
        box.addView(syncNowBtn)

        scroll.addView(box)

        AlertDialog.Builder(this, getDialogTheme(isDark))
            .setTitle("이메일 본문 직접 연동")
            .setView(scroll)
            .setPositiveButton("저장 및 가져오기") { _, _ ->
                val prov = if (providerSpinner.selectedItemPosition == 1) "naver" else "gmail"
                val addr = emailEdit.text.toString().trim()
                val pw = passEdit.text.toString().replace(" ", "").trim()
                LedgerStorage.saveEmailConfig(this, prov, addr, pw)
                LedgerStorage.saveEmailPeriod(this, tempStart, tempEnd)
                refreshUI()
                if (addr.isNotEmpty() && pw.isNotEmpty()) {
                    triggerEmailSync(tempStart, tempEnd)
                }
            }
            .setNeutralButton("연동 해제") { _, _ ->
                LedgerStorage.saveEmailConfig(this, "gmail", "", "")
                refreshUI()
            }
            .setNegativeButton("닫기", null)
            .show()
    }

    private fun showEditDialog(recordObj: JSONObject) {
        captureScrollPositions()
        val isDark = LedgerStorage.isDarkMode(this)
        val labelColor = if (isDark) Color.parseColor("#E5E7EB") else Color.parseColor("#374151")
        val cardBg = if (isDark) Color.parseColor("#252528") else Color.parseColor("#F3F4F6")
        val nf = NumberFormat.getNumberInstance(Locale.KOREA)

        val recordId = recordObj.optString("id", "")
        val oldType = recordObj.optString("type", "exp")
        val oldCat = recordObj.optString("category", "기타")
        val oldMerchant = recordObj.optString("merchant", recordObj.optString("desc", ""))
        val oldFrom = recordObj.optString("fromAccount", "")
        val oldTo = recordObj.optString("toAccount", "")
        val oldAmt = recordObj.optLong("amount", 0L)
        val oldRaw = recordObj.optString("raw", "")
        var editedDateStr = recordObj.optString("date", "")
        var editedTimestamp = getRecordTimestamp(recordObj).let { if (it > 0L) it else System.currentTimeMillis() }
        pendingImagePath = recordObj.optString("imagePath", "")

        val subItems = parseSubItems(recordObj).toMutableList()

        val scroll = ScrollView(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(10))
        }

        val dateRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
        }
        val dateText = TextView(this).apply {
            text = "기록 일시: $editedDateStr"
            textSize = sp(13f)
            setTextColor(labelColor)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        dateRow.addView(dateText)
        dateRow.addView(makePillButton(isDark, "날짜변경") {
            val cal = Calendar.getInstance().apply { timeInMillis = editedTimestamp }
            DatePickerDialog(
                this@MainActivity,
                getDialogTheme(isDark),
                { _, y, m, d ->
                    cal.set(Calendar.YEAR, y)
                    cal.set(Calendar.MONTH, m)
                    cal.set(Calendar.DAY_OF_MONTH, d)
                    editedTimestamp = cal.timeInMillis
                    editedDateStr = SimpleDateFormat("MM/dd HH:mm", Locale.KOREA).format(Date(editedTimestamp))
                    dateText.text = "기록 일시: $editedDateStr"
                },
                cal.get(Calendar.YEAR),
                cal.get(Calendar.MONTH),
                cal.get(Calendar.DAY_OF_MONTH)
            ).show()
        })
        container.addView(dateRow)

        val imgView = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(160)
            ).apply { bottomMargin = dp(8) }
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = View.GONE
        }
        if (pendingImagePath.isNotEmpty() && File(pendingImagePath).exists()) {
            val bmp = BitmapFactory.decodeFile(pendingImagePath)
            if (bmp != null) {
                imgView.setImageBitmap(bmp)
                imgView.visibility = View.VISIBLE
            }
        }
        dialogImageView = imgView
        container.addView(imgView)

        val attachBtn = makePillButton(isDark, "영수증 / 이미지 첨부") {
            val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                type = "image/*"
            }
            startActivityForResult(Intent.createChooser(intent, "이미지 선택"), REQ_PICK_IMAGE)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }
        container.addView(attachBtn)

        val spinnerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(4))
        }
        val initialTypeIdx = when (oldType) {
            "inc" -> 1
            "trn" -> 2
            else -> 0
        }
        val typeSpinner = makeThemedSpinner(
            isDark,
            listOf("- (지출)", "+ (수입)", "⇄ (이체)"),
            initialTypeIdx
        ).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(6)
            }
        }
        val catIdx = NotificationParser.CATEGORIES.indexOf(oldCat).coerceAtLeast(0)
        val catSpinner = makeThemedSpinner(isDark, NotificationParser.CATEGORIES, catIdx).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f)
        }
        spinnerRow.addView(typeSpinner)
        spinnerRow.addView(catSpinner)
        container.addView(spinnerRow)

        fun makeLabeledInput(label: String, initial: String, isNumber: Boolean = false, multiLine: Boolean = false): EditText {
            container.addView(TextView(this).apply {
                text = label
                textSize = sp(12f)
                setTextColor(labelColor)
                setTypeface(null, Typeface.BOLD)
                setPadding(0, dp(8), 0, dp(3))
            })
            val edit = EditText(this).apply {
                setText(initial)
                textSize = sp(14f)
                if (isNumber) inputType = InputType.TYPE_CLASS_NUMBER
                if (multiLine) {
                    minLines = 2
                    isSingleLine = false
                }
                styleDialogEditText(this, isDark)
            }
            container.addView(edit)
            return edit
        }

        val merchantEdit = makeLabeledInput("제목 / 결제처", oldMerchant)
        val fromEdit = makeLabeledInput("보낸 곳 / 결제수단", oldFrom)
        val toEdit = makeLabeledInput("받는 곳 / 결제처·계좌", oldTo)
        val amtEdit = makeLabeledInput("합산 금액 (원)", oldAmt.toString(), isNumber = true)

        container.addView(TextView(this).apply {
            text = "세부 품목 목록 (품목명·수량·카테고리·금액)"
            textSize = sp(12.5f)
            setTextColor(labelColor)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(12), 0, dp(6))
        })

        val subItemsHost = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        container.addView(subItemsHost)

        val itemEditsList = mutableListOf<DetailedItemInput>()

        fun rebuildSubItemViews() {
            subItemsHost.removeAllViews()
            itemEditsList.clear()

            subItems.forEachIndexed { idx, draft ->
                val itemBox = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = roundBg(cardBg, 12)
                    setPadding(dp(10), dp(10), dp(10), dp(10))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(8) }
                }

                val topRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(6) }
                }
                topRow.addView(TextView(this).apply {
                    text = "세부 품목 ${idx + 1}"
                    textSize = sp(11.5f)
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(labelColor)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                topRow.addView(TextView(this).apply {
                    text = "삭제"
                    textSize = sp(11.5f)
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(Color.parseColor("#E56B6F"))
                    setPadding(dp(8), dp(2), dp(2), dp(2))
                    setOnClickListener {
                        subItems.removeAt(idx)
                        rebuildSubItemViews()
                    }
                })
                itemBox.addView(topRow)

                val nameQtyRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(6) }
                }
                val nameEd = EditText(this).apply {
                    setText(draft.name)
                    hint = "품목명"
                    textSize = sp(13f)
                    styleDialogEditText(this, isDark)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.5f).apply {
                        rightMargin = dp(6)
                    }
                }
                val qtyEd = EditText(this).apply {
                    setText(draft.qty.coerceAtLeast(1).toString())
                    hint = "수량"
                    textSize = sp(13f)
                    inputType = InputType.TYPE_CLASS_NUMBER
                    styleDialogEditText(this, isDark)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.6f)
                }
                nameQtyRow.addView(nameEd)
                nameQtyRow.addView(qtyEd)
                itemBox.addView(nameQtyRow)

                val catAmtRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val sCatIdx = NotificationParser.CATEGORIES.indexOf(draft.category).coerceAtLeast(0)
                val sCatSp = makeThemedSpinner(isDark, NotificationParser.CATEGORIES, sCatIdx).apply {
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        rightMargin = dp(6)
                    }
                }
                val itemAmtEd = EditText(this).apply {
                    setText(draft.amount.toString())
                    hint = "금액(원)"
                    textSize = sp(13f)
                    inputType = InputType.TYPE_CLASS_NUMBER
                    styleDialogEditText(this, isDark)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                catAmtRow.addView(sCatSp)
                catAmtRow.addView(itemAmtEd)
                itemBox.addView(catAmtRow)

                subItemsHost.addView(itemBox)
                itemEditsList.add(DetailedItemInput(nameEd, qtyEd, sCatSp, itemAmtEd))
            }
        }

        rebuildSubItemViews()

        val addSubBtn = makePillButton(isDark, "+ 세부 품목 추가", isActive = true) {
            subItems.add(SubItemDraft("", 1, 0L, catSpinner.selectedItem.toString()))
            rebuildSubItemViews()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(2)
                bottomMargin = dp(6)
            }
        }
        container.addView(addSubBtn)

        val syncSumBtn = makePillButton(isDark, "세부 품목 합계로 총액 맞추기") {
            var sum = 0L
            for (q in itemEditsList) {
                sum += q.amtEdit.text.toString().trim().toLongOrNull() ?: 0L
            }
            if (sum > 0L) {
                amtEdit.setText(sum.toString())
                Toast.makeText(this, "합산 금액이 ${nf.format(sum)}원으로 반영되었습니다.", Toast.LENGTH_SHORT).show()
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        container.addView(syncSumBtn)

        val rawEdit = makeLabeledInput("원본 알림/영수증 전문", oldRaw, multiLine = true)

        scroll.addView(container)

        AlertDialog.Builder(this, getDialogTheme(isDark))
            .setTitle("1회 결제 상세 및 세부 품목 정리")
            .setView(scroll)
            .setPositiveButton("저장") { _, _ ->
                val newType = when (typeSpinner.selectedItemPosition) {
                    1 -> "inc"
                    2 -> "trn"
                    else -> "exp"
                }
                var newCat = catSpinner.selectedItem.toString()
                val newFrom = fromEdit.text.toString().trim()
                val newTo = toEdit.text.toString().trim()
                var newMerchant = merchantEdit.text.toString().trim().ifEmpty { oldMerchant }
                if (newType == "trn" && (newFrom != oldFrom || newTo != oldTo) && (newFrom.isNotEmpty() || newTo.isNotEmpty())) {
                    if (newMerchant.contains("→") || newMerchant.matches(Regex("^[0-9\\-]+$"))) {
                        newMerchant = "${newFrom.ifEmpty { "출금" }} → ${newTo.ifEmpty { "입금" }}"
                    }
                }

                val collectedItems = mutableListOf<SubItemDraft>()
                for (q in itemEditsList) {
                    val iName = q.nameEdit.text.toString().trim()
                    val iQty = q.qtyEdit.text.toString().trim().toIntOrNull()?.coerceAtLeast(1) ?: 1
                    val iCat = q.catSpinner.selectedItem.toString()
                    val iAmt = q.amtEdit.text.toString().trim().toLongOrNull() ?: 0L
                    if (iName.isNotEmpty() || iAmt > 0L) {
                        collectedItems.add(SubItemDraft(iName.ifEmpty { "세부 품목" }, iQty, iAmt, iCat))
                    }
                }

                if (collectedItems.isNotEmpty()) {
                    newCat = collectedItems.map { it.category }.distinct().joinToString("·")
                }

                val newItemsJson = serializeSubItems(collectedItems)
                val newItemText = if (collectedItems.isNotEmpty()) formatSubItemsSummary(collectedItems) else ""
                val newQtyText = if (collectedItems.isNotEmpty()) {
                    val totalQty = collectedItems.sumOf { it.qty.coerceAtLeast(1) }
                    "${totalQty}개"
                } else {
                    recordObj.optString("quantity", "")
                }
                val newAmt = amtEdit.text.toString().trim().toLongOrNull() ?: oldAmt
                val newRaw = rawEdit.text.toString().trim()

                LedgerStorage.updateRecord(
                    context = this,
                    id = recordId,
                    type = newType,
                    category = newCat,
                    merchant = newMerchant,
                    fromAccount = newFrom,
                    toAccount = newTo,
                    item = newItemText,
                    quantity = newQtyText,
                    amount = newAmt,
                    raw = newRaw,
                    imagePath = pendingImagePath,
                    dateStr = editedDateStr,
                    timestamp = editedTimestamp,
                    itemsJson = newItemsJson
                )
                dialogImageView = null
                refreshUI()
            }
            .setNeutralButton("삭제") { _, _ ->
                LedgerStorage.deleteRecordById(this, recordId)
                dialogImageView = null
                refreshUI()
            }
            .setNegativeButton("취소") { _, _ ->
                dialogImageView = null
            }
            .show()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri: Uri = data?.data ?: return

        if (requestCode == REQ_PICK_IMAGE) {
            try {
                contentResolver.openInputStream(uri)?.use { input ->
                    val bmp = BitmapFactory.decodeStream(input)
                    if (bmp != null) {
                        val savedPath = LedgerStorage.saveBitmapToFile(this, bmp)
                        if (savedPath.isNotEmpty()) {
                            pendingImagePath = savedPath
                            dialogImageView?.setImageBitmap(bmp)
                            dialogImageView?.visibility = View.VISIBLE
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
    }
}
