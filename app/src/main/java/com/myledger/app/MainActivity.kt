package com.myledger.app

import android.Manifest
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
import android.view.ViewTreeObserver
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
        private const val REQ_IMPORT_TEMPLATE_JSON = 9101
        private const val REQ_POST_NOTIFICATIONS = 9201
        private const val PREF_ALLOWED_APPS = "ledger_allowed_apps_prefs"
        private const val KEY_ALLOWED_PACKAGES = "allowed_packages_csv"
        private const val KEY_DETECTED_PACKAGES = "detected_packages_csv"
    }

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

    private data class InstalledAppEntry(
        val label: String,
        val packageName: String,
        val icon: Drawable?,
        val isAutoDetected: Boolean
    )

    private data class FixedRuleDisplayStatus(
        val item: FixedExpenseItem,
        val meta: FixedRuleMeta,
        val effectiveAmount: Long,
        val isDone: Boolean,
        val matchedActualAmt: Long?,
        val doneCountThisMonth: Int,
        val badgeText: String,
        val badgeColor: Int,
        val scheduleLabel: String
    )

    private data class ResolvedTemplateInfo(
        val id: String,
        val displayName: String,
        val activeTemplate: ParserTemplate?,
        val isDeleted: Boolean
    )

    private data class ReorderRowItem(
        val id: String,
        val title: String,
        val subtitle: String
    )

    private lateinit var rootLayout: LinearLayout
    private lateinit var contentHost: FrameLayout
    private lateinit var navDivider: View
    private lateinit var bottomNavBar: LinearLayout

    private var currentTab = "all"
    private var accountsSubTab = "list"
    private var selectedAccountId: String? = null
    private var selectedCardId: String? = null
    private var isViewingAccountAutoTransfer = false
    private var selectedAnalysisCategory = "전체"
    private var analysisPendingFilter = "all"
    private var currentQuery = ""
    private var isSearchExpanded = false

    private var isUnmatchedExpanded = false
    private var isIgnoredExpanded = false
    private var unmatchedPage = 0
    private var ignoredPage = 0

    private val savedScrollPositions = mutableMapOf<String, Int>()
    private val activeScrollViews = mutableMapOf<String, ScrollView>()
    private val pendingRestoreKeys = mutableSetOf<String>()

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

        LedgerStorage.getCategories(this)
        LedgerStorage.ensureDefaultRules(this)
        LedgerStorage.ensureDefaultEmailPeriod(this)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            PaymentNotificationListener.isRecordNotifyEnabled(this) &&
            !PaymentNotificationListener.hasPostNotificationPermission(this)
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_POST_NOTIFICATIONS)
        }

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
            setPadding(dp(4), dp(8), dp(4), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        rootLayout.addView(bottomNavBar)

        setContentView(rootLayout)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_POST_NOTIFICATIONS) {
            val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
            if (granted) {
                Toast.makeText(this, "상단 알림 권한이 허용되었습니다.", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "상단 알림을 받으려면 휴대폰 앱 설정에서 알림 권한을 허용해 주세요.", Toast.LENGTH_LONG).show()
            }
            refreshUI()
        }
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
        if (currentTab == "accounts" && accountsSubTab == "list" && isViewingAccountAutoTransfer) {
            isViewingAccountAutoTransfer = false
            refreshUI()
        } else if (currentTab == "accounts" && accountsSubTab == "auto") {
            accountsSubTab = "list"
            refreshUI()
        } else if (currentTab == "accounts" && selectedAccountId != null) {
            selectedAccountId = null
            isViewingAccountAutoTransfer = false
            refreshUI()
        } else if (currentTab == "cards" && selectedCardId != null) {
            selectedCardId = null
            refreshUI()
        } else if (currentTab != "all") {
            currentTab = "all"
            refreshUI()
        } else {
            super.onBackPressed()
        }
    }

    private fun resolveRecordTemplateInfo(
        recordObj: JSONObject,
        templates: List<ParserTemplate>
    ): ResolvedTemplateInfo? {
        val savedId = recordObj.optString("matchedTemplateId", "").trim()
        val savedName = recordObj.optString("matchedTemplateName", "").trim()

        if (savedId.isNotEmpty()) {
            val found = templates.firstOrNull { it.id == savedId }
            if (found != null) {
                return ResolvedTemplateInfo(found.id, found.name, found, isDeleted = false)
            }
            if (savedName.isNotEmpty()) {
                return ResolvedTemplateInfo(savedId, "$savedName (삭제됨)", null, isDeleted = true)
            }
        }

        if (savedName.isNotEmpty()) {
            val foundByName = templates.firstOrNull { it.name == savedName }
            if (foundByName != null) {
                return ResolvedTemplateInfo(foundByName.id, foundByName.name, foundByName, isDeleted = false)
            }
            return ResolvedTemplateInfo("", "$savedName (삭제됨)", null, isDeleted = true)
        }

        val rawText = recordObj.optString("raw", "").trim()
        if (rawText.isNotEmpty()) {
            val inferred = NotificationParser.findMatchingTemplate(templates, rawText)
            if (inferred != null) {
                return ResolvedTemplateInfo(inferred.id, inferred.name, inferred, isDeleted = false)
            }
        }

        return null
    }

    private fun makeSmallOrderBtn(
        isDark: Boolean,
        symbol: String,
        enabled: Boolean,
        onClick: () -> Unit
    ): TextView {
        val bg = if (isDark) Color.parseColor("#3A3A3C") else Color.parseColor("#D1D5DB")
        val fg = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#111827")
        return TextView(this).apply {
            text = symbol
            textSize = sp(11f)
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setTextColor(fg)
            background = roundBg(bg, 8)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            alpha = if (enabled) 1f else 0.32f
            isEnabled = enabled
            setOnClickListener { if (enabled) onClick() }
        }
    }

    private fun showReorderDialog(kind: String) {
        captureScrollPositions()
        val isDark = LedgerStorage.isDarkMode(this)
        val textPrimary = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#111827")
        val textSecondary = if (isDark) Color.parseColor("#98989D") else Color.parseColor("#6B7280")
        val rowBg = if (isDark) Color.parseColor("#252528") else Color.parseColor("#F3F4F6")
        val accentColor = Color.parseColor("#B93844")

        val dialogTitle = when (kind) {
            "templates" -> "🧩 양식 규칙 (템플릿) 순서 변경"
            "rules" -> "🏷️ 단어 자동 분류 규칙 순서 변경"
            "accounts" -> "🏦 통장 목록 순서 변경"
            "cards" -> "💳 카드 목록 순서 변경"
            "categories" -> "📂 카테고리 순서 변경"
            "fixed" -> "🔁 자동이체 · 고정 규칙 순서 변경"
            else -> "순서 변경"
        }

        val guideDesc = when (kind) {
            "templates" -> "위쪽에 있을수록 먼저 검사되어 우선 적용됩니다. 구체적인 규칙을 위로 올려주세요."
            "rules" -> "위쪽에 있을수록 먼저 적용됩니다. 중요한 통과·무시 규칙을 위쪽에 배치하세요."
            "accounts" -> "계좌 탭과 통장 선택 목록에 표시되는 순서가 변경됩니다."
            "cards" -> "카드 탭과 카드 선택 목록에 표시되는 순서가 변경됩니다."
            "categories" -> "분석 탭, 차트, 내역 입력·수정 창의 카테고리 순서가 함께 변경됩니다."
            "fixed" -> "자동이체 목록에 표시되고 알림과 매칭되는 우선순위가 변경됩니다."
            else -> ""
        }

        fun loadItems(): List<ReorderRowItem> {
            return when (kind) {
                "templates" -> LedgerStorage.getParserTemplates(this).map { t ->
                    val act = when (t.actionType) {
                        "inc" -> "+수입"
                        "trn" -> "⇄이체"
                        "delete" -> "삭제"
                        else -> "-지출"
                    }
                    val incDisp = LedgerStorage.formatKeywordGroupsForDisplay(t.includeWords)
                    ReorderRowItem(t.id, t.name, "$act · 포함: $incDisp")
                }
                "rules" -> LedgerStorage.getAutoRules(this).map { r ->
                    val badge = when (r.action) {
                        "pass" -> "통과"
                        "ignore", "delete" -> "무시"
                        "transfer" -> "이체"
                        else -> NotificationParser.normalizeCategory(r.category)
                    }
                    val kwDisp = LedgerStorage.formatKeywordGroupsForDisplay(r.keyword)
                    val ignDisp = LedgerStorage.formatKeywordGroupsForDisplay(r.ignoreKeywords)
                    val title = if (kwDisp.isNotBlank()) "포함: $kwDisp" else "무시: $ignDisp"
                    val sub = buildString {
                        append("[$badge]")
                        if (kwDisp.isNotBlank() && ignDisp.isNotBlank()) {
                            append(" · 무시: $ignDisp")
                        }
                    }
                    ReorderRowItem(r.id, title, sub)
                }
                "accounts" -> LedgerStorage.getAccounts(this).map { a ->
                    ReorderRowItem(a.id, a.name, a.institution.ifBlank { "통장" })
                }
                "cards" -> LedgerStorage.getCards(this).map { c ->
                    val tLabel = if (c.cardType == "check" || c.cardType == "debit") "체크카드" else "신용카드"
                    ReorderRowItem(c.id, c.name, "${c.issuer.ifBlank { "카드" }} · $tLabel")
                }
                "categories" -> LedgerStorage.getCategories(this).map { c ->
                    ReorderRowItem(c, c, "카테고리")
                }
                "fixed" -> LedgerStorage.getFixedExpenses(this).map { fe ->
                    val meta = FixedRuleMetaStore.getMeta(this, fe.id)
                    val sched = formatFixedScheduleLabel(fe, meta)
                    val st = if (meta.enabled) sched else "일시정지 · $sched"
                    val kwDisp = LedgerStorage.formatKeywordGroupsForDisplay(fe.keyword)
                    ReorderRowItem(fe.id, fe.title, "$st · $kwDisp")
                }
                else -> emptyList()
            }
        }

        fun moveDelta(id: String, delta: Int): Boolean {
            return when (kind) {
                "templates" -> LedgerStorage.moveParserTemplate(this, id, delta)
                "rules" -> LedgerStorage.moveAutoRule(this, id, delta)
                "accounts" -> LedgerStorage.moveAccount(this, id, delta)
                "cards" -> LedgerStorage.moveCard(this, id, delta)
                "categories" -> LedgerStorage.moveCategory(this, id, delta)
                "fixed" -> LedgerStorage.moveFixedExpense(this, id, delta)
                else -> false
            }
        }

        fun moveEdge(id: String, toTop: Boolean): Boolean {
            return when (kind) {
                "templates" -> LedgerStorage.moveParserTemplateToEdge(this, id, toTop)
                "rules" -> LedgerStorage.moveAutoRuleToEdge(this, id, toTop)
                "accounts" -> LedgerStorage.moveAccountToEdge(this, id, toTop)
                "cards" -> LedgerStorage.moveCardToEdge(this, id, toTop)
                "categories" -> LedgerStorage.moveCategoryToEdge(this, id, toTop)
                "fixed" -> LedgerStorage.moveFixedExpenseToEdge(this, id, toTop)
                else -> false
            }
        }

        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(8))
        }

        outer.addView(TextView(this).apply {
            text = guideDesc
            textSize = sp(11.5f)
            setTextColor(textSecondary)
            setPadding(dp(2), 0, dp(2), dp(8))
        })

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(380)
            )
        }
        val listHost = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(listHost)
        outer.addView(scroll)

        fun renderRows() {
            val savedY = scroll.scrollY
            listHost.removeAllViews()
            val items = loadItems()
            if (items.isEmpty()) {
                listHost.addView(TextView(this).apply {
                    text = "등록된 항목이 없습니다."
                    textSize = sp(13f)
                    setTextColor(textSecondary)
                    gravity = Gravity.CENTER
                    setPadding(0, dp(28), 0, dp(28))
                })
                return
            }

            items.forEachIndexed { idx, rowItem ->
                val isFirst = (idx == 0)
                val isLast = (idx == items.lastIndex)

                val rowCard = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = roundBg(rowBg, 12)
                    setPadding(dp(10), dp(8), dp(8), dp(8))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(6) }
                }

                rowCard.addView(TextView(this).apply {
                    text = "#${idx + 1}"
                    textSize = sp(11.5f)
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(accentColor)
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(dp(28), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        rightMargin = dp(6)
                    }
                })

                val infoCol = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        rightMargin = dp(6)
                    }
                }
                infoCol.addView(TextView(this).apply {
                    text = rowItem.title
                    textSize = sp(13.5f)
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(textPrimary)
                    maxLines = 1
                })
                if (rowItem.subtitle.isNotBlank() && rowItem.subtitle != "카테고리") {
                    infoCol.addView(TextView(this).apply {
                        text = rowItem.subtitle
                        textSize = sp(10.5f)
                        setTextColor(textSecondary)
                        maxLines = 1
                    })
                }
                rowCard.addView(infoCol)

                val btnRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                btnRow.addView(makeSmallOrderBtn(isDark, "⤒", !isFirst) {
                    if (moveEdge(rowItem.id, toTop = true)) {
                        renderRows()
                        refreshUI()
                    }
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { rightMargin = dp(3) }
                })
                btnRow.addView(makeSmallOrderBtn(isDark, "▲", !isFirst) {
                    if (moveDelta(rowItem.id, -1)) {
                        renderRows()
                        refreshUI()
                    }
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { rightMargin = dp(3) }
                })
                btnRow.addView(makeSmallOrderBtn(isDark, "▼", !isLast) {
                    if (moveDelta(rowItem.id, 1)) {
                        renderRows()
                        refreshUI()
                    }
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { rightMargin = dp(3) }
                })
                btnRow.addView(makeSmallOrderBtn(isDark, "⤓", !isLast) {
                    if (moveEdge(rowItem.id, toTop = false)) {
                        renderRows()
                        refreshUI()
                    }
                })
                rowCard.addView(btnRow)
                listHost.addView(rowCard)
            }
            scroll.post { scroll.scrollTo(0, savedY) }
        }

        renderRows()

        val builder = AlertDialog.Builder(this, getDialogTheme(isDark))
            .setTitle(dialogTitle)
            .setView(outer)
            .setPositiveButton("완료") { _, _ -> refreshUI() }

        if (kind == "categories") {
            builder.setNeutralButton("기본 순서 복원") { _, _ ->
                LedgerStorage.saveCategoryOrder(this, NotificationParser.DEFAULT_CATEGORIES)
                refreshUI()
                Toast.makeText(this, "카테고리를 기본 순서로 복원했습니다.", Toast.LENGTH_SHORT).show()
            }
        }

        builder.show()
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

    // ===== [MainActivity.kt 1/9 끝 · 바로 아래 새 줄에 2/9를 이어서 붙여넣으세요] =====
    // ===== [MainActivity.kt 2/9 시작] =====

    private fun isNotificationGranted(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: ""
        return enabled.contains(packageName)
    }

    private fun captureScrollPositions() {
        for ((key, sv) in activeScrollViews) {
            if (!pendingRestoreKeys.contains(key)) {
                savedScrollPositions[key] = sv.scrollY
            }
        }
    }

    private fun resetScrollPosition(key: String) {
        savedScrollPositions[key] = 0
        pendingRestoreKeys.remove(key)
    }

    private fun attachScrollMemory(key: String, scrollView: ScrollView) {
        scrollView.descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
        scrollView.isFocusableInTouchMode = true
        activeScrollViews[key] = scrollView
        val targetY = savedScrollPositions[key] ?: 0
        if (targetY <= 0) return

        pendingRestoreKeys.add(key)
        scrollView.viewTreeObserver.addOnGlobalLayoutListener(object : ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                if (scrollView.childCount > 0 && scrollView.height > 0) {
                    val child = scrollView.getChildAt(0)
                    if (child.height > 0) {
                        scrollView.viewTreeObserver.removeOnGlobalLayoutListener(this)
                        val maxScroll = (child.height - scrollView.height).coerceAtLeast(0)
                        val clamped = targetY.coerceAtMost(maxScroll)
                        scrollView.scrollTo(0, clamped)
                        scrollView.post {
                            if (scrollView.childCount > 0) {
                                val max2 = (scrollView.getChildAt(0).height - scrollView.height).coerceAtLeast(0)
                                scrollView.scrollTo(0, targetY.coerceAtMost(max2))
                            }
                            pendingRestoreKeys.remove(key)
                        }
                    }
                }
            }
        })
    }

    private fun deleteIgnoredExistingRecords(): Int {
        val rules = LedgerStorage.getAutoRules(this)
        val templates = LedgerStorage.getParserTemplates(this)
        if (rules.isEmpty() && templates.isEmpty()) return 0

        val allRecords = LedgerStorage.getRecords(this)
        val idsToDelete = mutableListOf<String>()

        for (i in 0 until allRecords.length()) {
            val obj = allRecords.optJSONObject(i) ?: continue
            val recordId = obj.optString("id", "").trim()
            if (recordId.isEmpty()) continue

            val hay = listOf(
                obj.optString("title", ""),
                obj.optString("merchant", ""),
                obj.optString("desc", ""),
                obj.optString("fromAccount", ""),
                obj.optString("paymentMethod", ""),
                obj.optString("toAccount", ""),
                obj.optString("item", ""),
                obj.optString("raw", "")
            ).joinToString("\n").lowercase(Locale.KOREA)

            if (hay.isBlank()) continue

            val decision = NotificationParser.evaluateFilterDecision(this, hay, allowPreBillUpdate = false)
            if (decision == FilterDecision.IGNORE) {
                idsToDelete.add(recordId)
            }
        }

        for (id in idsToDelete) {
            LedgerStorage.deleteRecordById(this, id)
        }
        return idsToDelete.size
    }

    // 실시간 파싱과 동일하게 | (OR 그룹) · + (AND 단어) 구조로 기존 일반 내역 재분류
    private fun applyAndModeRulesToExistingRecords(): Int {
        val rules = LedgerStorage.getAutoRules(this)
        if (rules.isEmpty()) return 0
        val templates = LedgerStorage.getParserTemplates(this)
        val activeFixed = LedgerStorage.getFixedExpenses(this).filter {
            FixedRuleMetaStore.getMeta(this, it.id).enabled
        }

        val allRecords = LedgerStorage.getRecords(this)
        var changedCount = 0

        for (i in 0 until allRecords.length()) {
            val obj = allRecords.optJSONObject(i) ?: continue
            val recordId = obj.optString("id", "")
            if (recordId.isEmpty()) continue

            val currentType = obj.optString("type", "exp")
            val currentTitle = obj.optString("title", "")
            val currentMerchant = obj.optString("merchant", obj.optString("desc", ""))
            val currentFrom = obj.optString("fromAccount", "")
            val currentTo = obj.optString("toAccount", "")
            val currentItem = obj.optString("item", "")
            val currentQty = obj.optString("quantity", "")
            val currentAmt = obj.optLong("amount", 0L)
            val currentRaw = obj.optString("raw", "")
            val currentImg = obj.optString("imagePath", "")
            val currentDate = obj.optString("date", "")
            val currentTs = getRecordTimestamp(obj)

            // 템플릿 또는 활성 자동이체에 매칭된 내역은 일반 단어 분류로 덮어쓰지 않음
            if (obj.optString("matchedTemplateId", "").isNotBlank()) continue
            if (currentRaw.isNotBlank() && NotificationParser.findMatchingTemplate(templates, currentRaw) != null) continue
            val rawForFixed = listOf(currentTitle, currentMerchant, currentFrom, currentTo, currentItem, currentRaw)
                .filter { it.isNotBlank() }
                .joinToString("\n")
            if (rawForFixed.isNotBlank() && NotificationParser.findMatchingFixedExpense(activeFixed, rawForFixed) != null) continue

            val hay = rawForFixed.lowercase(Locale.KOREA)
            if (hay.isBlank()) continue

            var matchedRule: AutoRule? = null
            for (rule in rules) {
                if (rule.action != "transfer" && rule.action != "category") continue
                if (LedgerStorage.hasAnyKeyword(rule.keyword) && LedgerStorage.matchesKeywordGroups(hay, rule.keyword)) {
                    matchedRule = rule
                    break
                }
            }

            if (matchedRule != null) {
                val targetType = if (matchedRule.action == "transfer") "trn" else currentType
                val targetCat = if (matchedRule.action == "transfer") {
                    "고정 지출"
                } else {
                    NotificationParser.normalizeCategory(matchedRule.category.ifBlank { "기타" })
                }

                val subItems = parseSubItems(obj)
                val updatedSubItems = subItems.map { it.copy(category = targetCat) }
                val newItemsJson = serializeSubItems(updatedSubItems)
                val newItemText = formatSubItemsSummary(updatedSubItems)

                if (targetType != currentType || newItemsJson != obj.optString("itemsJson", "[]")) {
                    LedgerStorage.updateRecord(
                        context = this,
                        id = recordId,
                        type = targetType,
                        category = targetCat,
                        merchant = currentMerchant,
                        fromAccount = currentFrom,
                        toAccount = currentTo,
                        item = newItemText,
                        quantity = currentQty,
                        amount = currentAmt,
                        raw = currentRaw,
                        imagePath = currentImg,
                        dateStr = currentDate,
                        timestamp = currentTs,
                        itemsJson = newItemsJson,
                        title = currentTitle
                    )
                    changedCount += 1
                }
            }
        }

        return changedCount
    }

    private fun applyFixedRulesToExistingRecords(): Int {
        val activeFixedList = LedgerStorage.getFixedExpenses(this).filter {
            FixedRuleMetaStore.getMeta(this, it.id).enabled
        }
        if (activeFixedList.isEmpty()) return 0
        val templates = LedgerStorage.getParserTemplates(this)

        val allRecords = LedgerStorage.getRecords(this)
        var changedCount = 0

        for (i in 0 until allRecords.length()) {
            val obj = allRecords.optJSONObject(i) ?: continue
            val recordId = obj.optString("id", "")
            if (recordId.isEmpty()) continue

            val currentRaw = obj.optString("raw", "")
            // 템플릿이 우선이므로 템플릿 매칭 내역은 자동이체 규칙으로 덮어쓰지 않음
            if (obj.optString("matchedTemplateId", "").isNotBlank()) continue
            if (currentRaw.isNotBlank() && NotificationParser.findMatchingTemplate(templates, currentRaw) != null) continue

            val currentType = obj.optString("type", "exp")
            val currentTitle = obj.optString("title", "")
            val currentMerchant = obj.optString("merchant", obj.optString("desc", ""))
            val currentFrom = obj.optString("fromAccount", "")
            val currentTo = obj.optString("toAccount", "")
            val currentItem = obj.optString("item", "")
            val currentQty = obj.optString("quantity", "")
            val currentAmt = obj.optLong("amount", 0L)
            val currentImg = obj.optString("imagePath", "")
            val currentDate = obj.optString("date", "")
            val currentTs = getRecordTimestamp(obj)

            val hay = listOf(currentTitle, currentMerchant, currentFrom, currentTo, currentItem, currentRaw)
                .filter { it.isNotBlank() }
                .joinToString("\n")
            if (hay.isBlank()) continue

            val matchedFixed = NotificationParser.findMatchingFixedExpense(activeFixedList, hay) ?: continue
            val targetType = when (matchedFixed.actionType) {
                "inc" -> "inc"
                "trn" -> "trn"
                else -> "exp"
            }
            val defaultCat = if (targetType == "inc") "수입" else "고정 지출"
            val targetCat = NotificationParser.normalizeCategory(matchedFixed.category.ifBlank { defaultCat })
            val targetFrom = currentFrom.ifBlank { matchedFixed.fromAccount }
            val targetTo = if (targetType == "inc") {
                currentTo.ifBlank { matchedFixed.toAccount.ifBlank { matchedFixed.fromAccount } }
            } else {
                currentTo.ifBlank { matchedFixed.toAccount }
            }

            val subItems = parseSubItems(obj).map { it.copy(category = targetCat) }
            val newItemsJson = serializeSubItems(subItems)
            val newItemText = formatSubItemsSummary(subItems)

            val changed = (targetType != currentType) ||
                (targetFrom != currentFrom) ||
                (targetTo != currentTo) ||
                (newItemsJson != obj.optString("itemsJson", "[]"))

            if (changed) {
                LedgerStorage.updateRecord(
                    context = this,
                    id = recordId,
                    type = targetType,
                    category = targetCat,
                    merchant = currentMerchant,
                    fromAccount = targetFrom,
                    toAccount = targetTo,
                    item = newItemText,
                    quantity = currentQty,
                    amount = currentAmt,
                    raw = currentRaw,
                    imagePath = currentImg,
                    dateStr = currentDate,
                    timestamp = currentTs,
                    itemsJson = newItemsJson,
                    title = currentTitle
                )
                changedCount += 1
            }
        }
        return changedCount
    }

    private fun applyTemplatesToExistingRecords(): Int {
        val templates = LedgerStorage.getParserTemplates(this)
        val fixedRules = LedgerStorage.getFixedExpenses(this)
        if (templates.isEmpty() && fixedRules.isEmpty()) return 0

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
            val currentTitle = obj.optString("title", "")
            val currentMerchant = obj.optString("merchant", obj.optString("desc", ""))
            val currentFrom = obj.optString("fromAccount", "")
            val currentPayMethod = obj.optString("paymentMethod", "")
            val currentTo = obj.optString("toAccount", "")
            val currentItem = obj.optString("item", "")
            val currentQty = obj.optString("quantity", "")
            val currentAmt = obj.optLong("amount", 0L)
            val currentItemsJson = obj.optString("itemsJson", "[]")
            val currentImg = obj.optString("imagePath", "")
            val currentDate = obj.optString("date", "")
            val currentTs = getRecordTimestamp(obj)
            val currentPending = obj.optBoolean("isPending", false)
            val isAlreadySettled = obj.optBoolean("cardSettled", false)
            val currentTplId = obj.optString("matchedTemplateId", "")
            val currentTplName = obj.optString("matchedTemplateName", "")

            // 템플릿 매칭 시 빈칸 유지 원칙 반영 (억지로 예전 값을 남기지 않음)
            val isTemplateMatch = parsed.matchedTemplateId.isNotBlank()
            val newTitle = if (isTemplateMatch) parsed.title else parsed.title.ifBlank { currentTitle }
            val newMerchant = if (isTemplateMatch) parsed.merchant else parsed.merchant.ifBlank { currentMerchant }
            val newFrom = if (isTemplateMatch) parsed.fromAccount else parsed.fromAccount.ifBlank { currentFrom }
            val newPayMethod = if (isTemplateMatch) parsed.paymentMethod else parsed.paymentMethod.ifBlank { currentPayMethod }
            val newTo = if (isTemplateMatch) parsed.toAccount else parsed.toAccount.ifBlank { currentTo }
            val newItem = if (isTemplateMatch) parsed.itemSummary else parsed.itemSummary.ifBlank { currentItem }
            val newQty = if (isTemplateMatch) parsed.totalQuantity else parsed.totalQuantity.ifBlank { currentQty }
            val newAmt = parsed.amount
            val newItemsJson = if (isTemplateMatch) {
                parsed.itemsJson
            } else if (parsed.itemsJson.isNotBlank() && parsed.itemsJson != "[]") {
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
            val newRaw = parsed.cleanRawText.ifBlank { rawText }
            val newPending = if (isAlreadySettled) false else parsed.isPending
            val newTplId = parsed.matchedTemplateId
            val newTplName = parsed.matchedTemplateName

            val changed = (parsed.type != currentType) ||
                (newTitle != currentTitle) ||
                (parsed.category != currentCat) ||
                (newMerchant != currentMerchant) ||
                (newFrom != currentFrom) ||
                (newPayMethod != currentPayMethod) ||
                (newTo != currentTo) ||
                (newItem != currentItem) ||
                (newQty != currentQty) ||
                (newAmt != currentAmt) ||
                (newItemsJson != currentItemsJson) ||
                (newDate != currentDate) ||
                (newRaw != rawText) ||
                (newPending != currentPending) ||
                (newTplId != currentTplId) ||
                (newTplName != currentTplName)

            if (changed) {
                LedgerStorage.updateRecord(
                    context = this,
                    id = recordId,
                    type = parsed.type,
                    category = parsed.category,
                    merchant = newMerchant,
                    fromAccount = newFrom,
                    toAccount = newTo,
                    item = newItem,
                    quantity = newQty,
                    amount = newAmt,
                    raw = newRaw,
                    imagePath = currentImg,
                    dateStr = newDate,
                    timestamp = newTs,
                    itemsJson = newItemsJson,
                    title = newTitle,
                    paymentMethod = newPayMethod,
                    isPending = newPending,
                    matchedTemplateId = newTplId,
                    matchedTemplateName = newTplName
                )
                updatedCount += 1
            }
        }

        return updatedCount
    }

    private fun reprocessIgnoredAlerts(): Int {
        val ignoredList = LedgerStorage.getIgnoredAlerts(this)
        if (ignoredList.isEmpty()) return 0

        var restoredCount = 0
        for (ign in ignoredList) {
            val combined = listOf(ign.title.trim(), ign.body.trim())
                .filter { it.isNotEmpty() }
                .joinToString("\n")
            if (combined.isBlank()) continue

            val decision = NotificationParser.evaluateFilterDecision(this, combined)
            if (decision == FilterDecision.PASS) {
                val parsed = NotificationParser.parse(this, ign.title, ign.body)
                if (parsed.shouldSave && parsed.amount > 0L) {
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
                    LedgerStorage.removeIgnoredAlert(this, ign.id)
                    restoredCount += 1
                }
            }
        }
        return restoredCount
    }

    // 방식 A: 모든 내역은 최소 1개 이상의 세부 품목으로 표현 (대표 카테고리 미사용)
    private fun parseSubItems(recordObj: JSONObject): List<SubItemDraft> {
        val fallbackCat = NotificationParser.normalizeCategory(recordObj.optString("category", "기타"))
        val fallbackAmt = recordObj.optLong("amount", 0L).coerceAtLeast(0L)
        val rawJson = recordObj.optString("itemsJson", "[]")
        val result = mutableListOf<SubItemDraft>()

        try {
            val arr = JSONArray(rawJson)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val name = obj.optString("name", "").trim()
                val qty = obj.optInt("qty", 1).coerceAtLeast(1)
                val amt = obj.optLong("amount", 0L).coerceAtLeast(0L)
                val cat = NotificationParser.normalizeCategory(obj.optString("category", fallbackCat).ifBlank { fallbackCat })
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
                    val rawTag = Regex("^\\[([^\\]]+)\\]").find(line)?.groups?.get(1)?.value.orEmpty()
                    val catMatch = if (rawTag.isNotEmpty()) {
                        NotificationParser.normalizeCategory(rawTag)
                    } else {
                        NotificationParser.CATEGORIES.firstOrNull { line.startsWith("[$it]") } ?: fallbackCat
                    }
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

        if (result.isEmpty()) {
            val fallbackTitle = recordObj.optString("title", "").trim()
                .ifEmpty { recordObj.optString("merchant", recordObj.optString("desc", "")).trim() }
                .ifEmpty { "결제 내역" }
            result.add(SubItemDraft(fallbackTitle, 1, fallbackAmt, fallbackCat))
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
                    put("category", NotificationParser.normalizeCategory(it.category))
                }
            )
        }
        return arr.toString()
    }

    private fun formatSubItemsSummary(items: List<SubItemDraft>): String {
        val nf = NumberFormat.getNumberInstance(Locale.KOREA)
        return items.joinToString("\n") {
            val q = it.qty.coerceAtLeast(1)
            val normCat = NotificationParser.normalizeCategory(it.category)
            "• [$normCat] ${it.name} (${q}개) : ${nf.format(it.amount)}원"
        }
    }

    // 오직 세부 품목 카테고리만으로 카드 카테고리 요약 표시
    private fun formatCardCategorySummary(subItems: List<SubItemDraft>): String {
        val cats = subItems.map { NotificationParser.normalizeCategory(it.category) }.distinct()
        return if (cats.isEmpty()) "기타" else cats.joinToString("·")
    }

    private fun formatPaymentFlowText(recordObj: JSONObject): String {
        val type = recordObj.optString("type", "exp")
        val fromAcc = recordObj.optString("fromAccount", "").trim()
        val payMethod = recordObj.optString("paymentMethod", "").trim()
        val toAcc = recordObj.optString("toAccount", "").trim()
        val merchant = recordObj.optString("merchant", recordObj.optString("desc", "")).trim()

        val sourcePart = when {
            payMethod.isNotEmpty() && fromAcc.isNotEmpty() && !fromAcc.equals(payMethod, ignoreCase = true) ->
                "💳$payMethod($fromAcc)"
            payMethod.isNotEmpty() -> "💳$payMethod"
            else -> fromAcc
        }

        return when {
            type == "trn" -> "${sourcePart.ifEmpty { "출금 계좌" }} → ${toAcc.ifEmpty { merchant.ifEmpty { "입금 계좌" } }}"
            sourcePart.isNotEmpty() && toAcc.isNotEmpty() -> "$sourcePart → $toAcc"
            sourcePart.isNotEmpty() && merchant.isNotEmpty() -> "$sourcePart → $merchant"
            sourcePart.isNotEmpty() -> "$sourcePart → 결제"
            toAcc.isNotEmpty() -> "결제 → $toAcc"
            else -> ""
        }
    }

    private fun refreshUI() {
        captureScrollPositions()
        activeScrollViews.clear()
        LedgerStorage.getCategories(this)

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
                val container = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(16), dp(10), dp(16), dp(24))
                }
                renderAllTab(isDark, container)
                scroll.addView(container)
                contentHost.addView(scroll)
                attachScrollMemory("all", scroll)
            }
            "accounts" -> {
                val scroll = ScrollView(this)
                val container = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(16), dp(10), dp(16), dp(24))
                }

                val bgCard = if (isDark) Color.parseColor("#1C1C1E") else Color.WHITE
                val bgPill = if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#E5E5EA")
                val textPrimary = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#111827")
                val textSecondary = if (isDark) Color.parseColor("#98989D") else Color.parseColor("#6B7280")
                val incColor = if (isDark) Color.parseColor("#6495ED") else Color.parseColor("#2563EB")
                val expColor = if (isDark) Color.parseColor("#E56B6F") else Color.parseColor("#C83E4D")
                val trnColor = if (isDark) Color.parseColor("#A78BFA") else Color.parseColor("#7C3AED")

                val allFixed = LedgerStorage.getFixedExpenses(this)
                val activeFixedCount = allFixed.count { FixedRuleMetaStore.getMeta(this, it.id).enabled }
                val autoTabLabel = if (allFixed.isEmpty()) {
                    "🔁 전체 자동이체 (0)"
                } else if (activeFixedCount == allFixed.size) {
                    "🔁 전체 자동이체 ($activeFixedCount)"
                } else {
                    "🔁 전체 자동이체 ($activeFixedCount/${allFixed.size})"
                }

                val subTabBar = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    background = roundBg(bgCard, 14)
                    setPadding(dp(5), dp(5), dp(5), dp(5))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(10) }
                }

                fun makeSubTabBtn(label: String, isActive: Boolean, onClick: () -> Unit): TextView {
                    return TextView(this).apply {
                        text = label
                        textSize = sp(13f)
                        gravity = Gravity.CENTER
                        setTypeface(null, if (isActive) Typeface.BOLD else Typeface.NORMAL)
                        setTextColor(if (isActive) Color.WHITE else textSecondary)
                        background = roundBg(if (isActive) Color.parseColor("#B93844") else Color.TRANSPARENT, 10)
                        setPadding(dp(8), dp(8), dp(8), dp(8))
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        setOnClickListener { onClick() }
                    }
                }

                subTabBar.addView(makeSubTabBtn("🏦 계좌 목록", accountsSubTab == "list") {
                    if (accountsSubTab != "list" || selectedAccountId != null || isViewingAccountAutoTransfer) {
                        accountsSubTab = "list"
                        selectedAccountId = null
                        isViewingAccountAutoTransfer = false
                        refreshUI()
                    }
                })
                subTabBar.addView(makeSubTabBtn(autoTabLabel, accountsSubTab == "auto") {
                    if (accountsSubTab != "auto") {
                        accountsSubTab = "auto"
                        selectedAccountId = null
                        isViewingAccountAutoTransfer = false
                        refreshUI()
                    }
                })
                container.addView(subTabBar)

                val accountsScrollKey: String
                if (accountsSubTab == "auto") {
                    accountsScrollKey = "accounts_auto"
                    renderAutoTransferAndFixedPanel(
                        isDark = isDark,
                        rightContent = container,
                        bgCard = bgCard,
                        bgPill = bgPill,
                        textPrimary = textPrimary,
                        textSecondary = textSecondary,
                        expColor = expColor,
                        incColor = incColor,
                        trnColor = trnColor,
                        nf = NumberFormat.getNumberInstance(Locale.KOREA),
                        filterAccount = null,
                        onBackToAccount = null
                    )
                } else {
                    val activeAcc = selectedAccountId?.let { id ->
                        LedgerStorage.getAccounts(this).firstOrNull { it.id == id }
                    }
                    if (activeAcc != null && isViewingAccountAutoTransfer) {
                        accountsScrollKey = "accounts_acc_auto_${activeAcc.id}"
                        renderAutoTransferAndFixedPanel(
                            isDark = isDark,
                            rightContent = container,
                            bgCard = bgCard,
                            bgPill = bgPill,
                            textPrimary = textPrimary,
                            textSecondary = textSecondary,
                            expColor = expColor,
                            incColor = incColor,
                            trnColor = trnColor,
                            nf = NumberFormat.getNumberInstance(Locale.KOREA),
                            filterAccount = activeAcc,
                            onBackToAccount = {
                                isViewingAccountAutoTransfer = false
                                refreshUI()
                            }
                        )
                    } else {
                        isViewingAccountAutoTransfer = false
                        accountsScrollKey = if (activeAcc != null) "accounts_detail_${activeAcc.id}" else "accounts_list"
                        if (activeAcc == null && LedgerStorage.getAccounts(this).size > 1) {
                            val accOrderBar = LinearLayout(this).apply {
                                orientation = LinearLayout.HORIZONTAL
                                gravity = Gravity.END
                                layoutParams = LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.WRAP_CONTENT
                                ).apply { bottomMargin = dp(8) }
                            }
                            accOrderBar.addView(makePillButton(isDark, "↕ 통장 순서 변경") {
                                showReorderDialog("accounts")
                            })
                            container.addView(accOrderBar)
                        }
                        GyejwaScreen.render(
                            activity = this,
                            isDark = isDark,
                            container = container,
                            selectedAccountId = selectedAccountId,
                            onSelectAccount = { id ->
                                if (id != null && id != selectedAccountId) {
                                    resetScrollPosition("accounts_detail_$id")
                                }
                                selectedAccountId = id
                                isViewingAccountAutoTransfer = false
                                refreshUI()
                            },
                            onOpenAutoTransfer = { acc ->
                                resetScrollPosition("accounts_acc_auto_${acc.id}")
                                selectedAccountId = acc.id
                                isViewingAccountAutoTransfer = true
                                refreshUI()
                            },
                            onRefresh = { refreshUI() },
                            onRenderRecords = { target, list, balMap ->
                                renderRecordCards(
                                    target,
                                    list,
                                    bgCard,
                                    textSecondary,
                                    incColor,
                                    expColor,
                                    trnColor,
                                    NumberFormat.getNumberInstance(Locale.KOREA),
                                    compact = false,
                                    recordBalanceMap = balMap
                                )
                            }
                        )
                    }
                }
                scroll.addView(container)
                contentHost.addView(scroll)
                attachScrollMemory(accountsScrollKey, scroll)
            }
            "cards" -> {
                val scroll = ScrollView(this)
                val container = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(16), dp(10), dp(16), dp(24))
                }
                val bgCard = if (isDark) Color.parseColor("#1C1C1E") else Color.WHITE
                val textSecondary = if (isDark) Color.parseColor("#98989D") else Color.parseColor("#6B7280")
                val incColor = if (isDark) Color.parseColor("#6495ED") else Color.parseColor("#2563EB")
                val expColor = if (isDark) Color.parseColor("#E56B6F") else Color.parseColor("#C83E4D")
                val trnColor = if (isDark) Color.parseColor("#A78BFA") else Color.parseColor("#7C3AED")
                val allBalMap = GyejwaScreen.computeAllAccountRecordBalances(this)

                if (selectedCardId == null && LedgerStorage.getCards(this).size > 1) {
                    val cardOrderBar = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.END
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = dp(8) }
                    }
                    cardOrderBar.addView(makePillButton(isDark, "↕ 카드 순서 변경") {
                        showReorderDialog("cards")
                    })
                    container.addView(cardOrderBar)
                }

                val cardsScrollKey = if (selectedCardId != null) "cards_detail_$selectedCardId" else "cards_list"
                CardScreen.render(
                    activity = this,
                    isDark = isDark,
                    container = container,
                    selectedCardId = selectedCardId,
                    onSelectCard = { id ->
                        if (id != null && id != selectedCardId) {
                            resetScrollPosition("cards_detail_$id")
                        }
                        selectedCardId = id
                        refreshUI()
                    },
                    onRefresh = { refreshUI() },
                    onRenderRecords = { target, list ->
                        renderRecordCards(
                            target,
                            list,
                            bgCard,
                            textSecondary,
                            incColor,
                            expColor,
                            trnColor,
                            NumberFormat.getNumberInstance(Locale.KOREA),
                            compact = false,
                            recordBalanceMap = allBalMap
                        )
                    }
                )
                scroll.addView(container)
                contentHost.addView(scroll)
                attachScrollMemory(cardsScrollKey, scroll)
            }
            "analysis" -> {
                renderCombinedAnalysisTab(isDark)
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
                attachScrollMemory("settings", scroll)
            }
        }
    }

    // ===== [MainActivity.kt 2/9 끝 · 바로 아래 새 줄에 3/9를 이어서 붙여넣으세요] =====
    // ===== [MainActivity.kt 3/9 시작] =====

    private fun renderBottomNavBar(isDark: Boolean) {
        bottomNavBar.removeAllViews()

        val unmatchedCount = LedgerStorage.getUnmatchedAlerts(this).size
        val settingsLabel = if (unmatchedCount > 0) "설정($unmatchedCount)" else "설정"

        val tabs = listOf(
            Triple("all", "▤", "전체"),
            Triple("accounts", "🏦", "계좌"),
            Triple("cards", "💳", "카드"),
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
                setPadding(dp(2), dp(2), dp(2), dp(2))
                setOnClickListener {
                    if (tabKey == "accounts") {
                        val needsReset = (selectedAccountId != null || isViewingAccountAutoTransfer)
                        selectedAccountId = null
                        isViewingAccountAutoTransfer = false
                        if (currentTab != tabKey || needsReset) {
                            currentTab = tabKey
                            refreshUI()
                        }
                    } else if (tabKey == "cards") {
                        val needsReset = (selectedCardId != null)
                        selectedCardId = null
                        if (currentTab != tabKey || needsReset) {
                            currentTab = tabKey
                            refreshUI()
                        }
                    } else if (currentTab != tabKey) {
                        currentTab = tabKey
                        refreshUI()
                    }
                }
            }

            val iconView = TextView(this).apply {
                text = iconGlyph
                textSize = sp(18f)
                gravity = Gravity.CENTER
                setTypeface(null, Typeface.BOLD)
                setTextColor(if (isSelected) activeAccent else inactiveColor)
            }
            tabItem.addView(iconView)

            val labelView = TextView(this).apply {
                text = labelText
                textSize = sp(10.5f)
                gravity = Gravity.CENTER
                isSingleLine = true
                setTypeface(null, if (isSelected) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(if (isSelected) activeText else inactiveColor)
                setPadding(0, dp(2), 0, 0)
            }
            tabItem.addView(labelView)

            bottomNavBar.addView(tabItem)
        }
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

    private fun makePaginationBar(
        isDark: Boolean,
        currentPage: Int,
        totalPages: Int,
        onPrev: () -> Unit,
        onNext: () -> Unit
    ): LinearLayout {
        val textPrimary = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#111827")
        val textSecondary = if (isDark) Color.parseColor("#98989D") else Color.parseColor("#6B7280")

        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(4))

            addView(makePillButton(isDark, "◀ 이전", isActive = currentPage > 0) {
                if (currentPage > 0) onPrev()
            }.apply {
                alpha = if (currentPage > 0) 1f else 0.4f
            })

            addView(TextView(this@MainActivity).apply {
                text = "${currentPage + 1} / $totalPages 페이지"
                textSize = sp(12f)
                setTypeface(null, Typeface.BOLD)
                setTextColor(if (totalPages > 1) textPrimary else textSecondary)
                setPadding(dp(14), 0, dp(14), 0)
            })

            addView(makePillButton(isDark, "다음 ▶", isActive = currentPage < totalPages - 1) {
                if (currentPage < totalPages - 1) onNext()
            }.apply {
                alpha = if (currentPage < totalPages - 1) 1f else 0.4f
            })
        }
    }

    private fun getRecordTimestamp(obj: JSONObject): Long {
        return GyejwaScreen.getRecordTimestamp(obj)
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

    private fun formatBoundDayShort(day: Int): String {
        return if (isEndOfMonthToken(day)) "말일" else "${day.coerceIn(1, 30)}일"
    }

    private fun formatFixedScheduleLabel(fe: FixedExpenseItem, meta: FixedRuleMeta): String {
        return when (meta.cycle) {
            "DAILY" -> {
                val hh = String.format(Locale.KOREA, "%02d", meta.payHour)
                val mm = String.format(Locale.KOREA, "%02d", meta.payMinute)
                "매일 ${hh}:${mm}"
            }
            "YEARLY" -> "매년 ${meta.payMonth}월 ${formatBoundDayShort(fe.startDay)}"
            else -> "매달 ${formatBoundDayShort(fe.startDay)}"
        }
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
            resetScrollPosition("all")
            resetScrollPosition("analysis_right")
            refreshUI()
        })

        presetRow.addView(makePresetBtn("오늘", false) {
            val cal = Calendar.getInstance()
            val y = cal.get(Calendar.YEAR)
            val m = cal.get(Calendar.MONTH)
            val d = cal.get(Calendar.DAY_OF_MONTH)
            filterStartMillis = startOfDay(y, m, d)
            filterEndMillis = endOfDay(y, m, d)
            resetScrollPosition("all")
            resetScrollPosition("analysis_right")
            refreshUI()
        })

        presetRow.addView(makePresetBtn("이번 달", false) {
            val cal = Calendar.getInstance()
            val y = cal.get(Calendar.YEAR)
            val m = cal.get(Calendar.MONTH)
            val lastDay = cal.getActualMaximum(Calendar.DAY_OF_MONTH)
            filterStartMillis = startOfDay(y, m, 1)
            filterEndMillis = endOfDay(y, m, lastDay)
            resetScrollPosition("all")
            resetScrollPosition("analysis_right")
            refreshUI()
        })

        presetRow.addView(makePresetBtn("최근 7일", false) {
            val endCal = Calendar.getInstance()
            val startCal = Calendar.getInstance().apply { add(Calendar.DAY_OF_MONTH, -6) }
            filterStartMillis = startOfDay(startCal.get(Calendar.YEAR), startCal.get(Calendar.MONTH), startCal.get(Calendar.DAY_OF_MONTH))
            filterEndMillis = endOfDay(endCal.get(Calendar.YEAR), endCal.get(Calendar.MONTH), endCal.get(Calendar.DAY_OF_MONTH))
            resetScrollPosition("all")
            resetScrollPosition("analysis_right")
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
                        resetScrollPosition("all")
                        resetScrollPosition("analysis_right")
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
                        resetScrollPosition("all")
                        resetScrollPosition("analysis_right")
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
        val templates = LedgerStorage.getParserTemplates(this)
        val nf = NumberFormat.getNumberInstance(Locale.KOREA)
        val queryLower = currentQuery.lowercase(Locale.KOREA)

        var totalInc = 0L
        var totalExp = 0L
        var totalTrn = 0L
        var totalPending = 0L
        var pendingCnt = 0
        val filteredList = mutableListOf<JSONObject>()

        for (i in 0 until allRecords.length()) {
            val obj = allRecords.getJSONObject(i)
            if (!isWithinPeriod(obj)) continue

            val type = obj.optString("type", "exp")
            val subItems = parseSubItems(obj)
            val category = formatCardCategorySummary(subItems)
            val recTitle = obj.optString("title", "")
            val merchant = obj.optString("merchant", obj.optString("desc", ""))
            val fromAcc = obj.optString("fromAccount", "")
            val payMethod = obj.optString("paymentMethod", "")
            val toAcc = obj.optString("toAccount", "")
            val item = obj.optString("item", "")
            val amount = obj.optLong("amount", 0L)
            val date = obj.optString("date", "")
            val raw = obj.optString("raw", "")
            val itemsJson = obj.optString("itemsJson", "[]")
            val isPending = obj.optBoolean("isPending", false)

            if (queryLower.isNotEmpty()) {
                val pendingKw = if (isPending) "납부예정 예정" else ""
                val tplNameKw = resolveRecordTemplateInfo(obj, templates)?.displayName.orEmpty()
                val searchable = "$recTitle $merchant $fromAcc $payMethod $toAcc $item $category $raw $date $itemsJson $pendingKw $tplNameKw".lowercase(Locale.KOREA)
                if (!searchable.contains(queryLower)) continue
            }

            filteredList.add(obj)
            if (isPending && type != "inc") {
                totalPending += amount
                pendingCnt += 1
            }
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
                compact = false,
                totalPending = totalPending,
                pendingCount = pendingCnt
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
                    resetScrollPosition("all")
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
                hint = "결제처, 통장명, 카드명, 템플릿명, 세부 품목 검색..."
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
                    resetScrollPosition("all")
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
                            resetScrollPosition("all")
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
            text = "결제 요약 ${filteredList.size}건 · 눌러서 세부 품목·템플릿 보기"
            setTextColor(textSecondary)
            textSize = sp(12f)
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(4), dp(12), dp(4), dp(6))
        })

        val allBalMap = GyejwaScreen.computeAllAccountRecordBalances(this)
        renderRecordCards(container, filteredList, bgCard, textSecondary, incColor, expColor, trnColor, nf, compact = false, recordBalanceMap = allBalMap)
    }

    // ===== [MainActivity.kt 3/9 끝 · 바로 아래 새 줄에 4/9를 이어서 붙여넣으세요] =====
    // ===== [MainActivity.kt 4/9 시작] =====

    private fun renderCombinedAnalysisTab(isDark: Boolean) {
        val bgSidebar = if (isDark) Color.parseColor("#141414") else Color.parseColor("#EAEAEF")
        val bgCard = if (isDark) Color.parseColor("#1C1C1E") else Color.WHITE
        val bgPill = if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#E5E5EA")
        val textPrimary = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#111827")
        val textSecondary = if (isDark) Color.parseColor("#98989D") else Color.parseColor("#6B7280")
        val incColor = if (isDark) Color.parseColor("#6495ED") else Color.parseColor("#2563EB")
        val expColor = if (isDark) Color.parseColor("#E56B6F") else Color.parseColor("#C83E4D")
        val trnColor = if (isDark) Color.parseColor("#A78BFA") else Color.parseColor("#7C3AED")
        val amberColor = Color.parseColor("#F59E0B")

        if (selectedAnalysisCategory != "전체") {
            selectedAnalysisCategory = NotificationParser.normalizeCategory(selectedAnalysisCategory)
        }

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
        val catPendingCountInPeriod = mutableMapOf<String, Int>()
        var periodAllExp = 0L
        var periodPendingCountAll = 0

        for (i in 0 until allRecords.length()) {
            val obj = allRecords.getJSONObject(i)
            if (!isWithinPeriod(obj)) continue
            periodRecords.add(obj)
            val type = obj.optString("type", "exp")
            val amount = obj.optLong("amount", 0L)
            val isPending = obj.optBoolean("isPending", false)
            val subItems = parseSubItems(obj)

            if (isPending && type != "inc") {
                periodPendingCountAll += 1
            }

            val distinctCats = subItems.map { NotificationParser.normalizeCategory(it.category) }.distinct()
            for (c in distinctCats) {
                catCountInPeriod[c] = (catCountInPeriod[c] ?: 0) + 1
                if (isPending && type != "inc") {
                    catPendingCountInPeriod[c] = (catPendingCountInPeriod[c] ?: 0) + 1
                }
            }
            if (type == "exp") {
                periodAllExp += subItems.sumOf { it.amount }.let { if (it > 0L) it else amount }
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

        leftList.addView(TextView(this).apply {
            text = "↕ 순서"
            textSize = sp(11f)
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setTextColor(textPrimary)
            background = roundBg(bgPill, 10)
            setPadding(dp(4), dp(6), dp(4), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
            setOnClickListener { showReorderDialog("categories") }
        })

        val orderedCats = LedgerStorage.getCategories(this)
        val leftCategories = listOf("전체") + orderedCats
        for (cat in leftCategories) {
            val isSelected = (cat == selectedAnalysisCategory)
            val cnt = if (cat == "전체") {
                periodRecords.size
            } else {
                catCountInPeriod[cat] ?: 0
            }
            val pCnt = if (cat == "전체") {
                periodPendingCountAll
            } else {
                catPendingCountInPeriod[cat] ?: 0
            }

            val catItem = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = roundBg(
                    if (isSelected) Color.parseColor("#B93844") else bgCard,
                    12
                )
                setPadding(dp(3), dp(9), dp(3), dp(9))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6) }
                setOnClickListener {
                    selectedAnalysisCategory = cat
                    resetScrollPosition("analysis_right")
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
                text = "${cnt}건"
                textSize = sp(10f)
                gravity = Gravity.CENTER
                setTextColor(if (isSelected) Color.parseColor("#FDE8E8") else textSecondary)
                setPadding(0, dp(2), 0, 0)
            })

            if (pCnt > 0) {
                catItem.addView(TextView(this).apply {
                    text = "예정 ${pCnt}"
                    textSize = sp(9.5f)
                    gravity = Gravity.CENTER
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(if (isSelected) Color.parseColor("#FDE68A") else amberColor)
                })
            }

            leftList.addView(catItem)
        }
        leftScroll.addView(leftList)
        splitRoot.addView(leftScroll)

        val rightScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }

        val rightContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(6), dp(12), dp(24))
        }

        val nf = NumberFormat.getNumberInstance(Locale.KOREA)

        rightContent.addView(
            buildPeriodFilterCard(isDark, compact = true).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6) }
            }
        )

        var totalCatRecCount = 0
        var selPendingAmt = 0L
        var selPendingCnt = 0
        var selConfirmedCnt = 0

        for (obj in periodRecords) {
            val type = obj.optString("type", "exp")
            val amount = obj.optLong("amount", 0L)
            val isPending = obj.optBoolean("isPending", false)
            val subItems = parseSubItems(obj)

            val matchesCategory = if (selectedAnalysisCategory == "전체") {
                true
            } else {
                subItems.any { NotificationParser.normalizeCategory(it.category) == selectedAnalysisCategory }
            }

            if (!matchesCategory) continue
            totalCatRecCount += 1

            if (isPending && type != "inc") {
                selPendingCnt += 1
                for (si in subItems) {
                    val sCat = NotificationParser.normalizeCategory(si.category)
                    if (selectedAnalysisCategory == "전체" || sCat == selectedAnalysisCategory) {
                        val sAmt = if (subItems.size == 1 && si.amount <= 0L) amount else si.amount
                        selPendingAmt += sAmt
                    }
                }
            } else {
                selConfirmedCnt += 1
            }
        }

        val pendingFilterRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        pendingFilterRow.addView(makePillButton(isDark, "전체($totalCatRecCount)", analysisPendingFilter == "all") {
            analysisPendingFilter = "all"
            refreshUI()
        }.apply {
            textSize = sp(11f)
            setPadding(dp(6), dp(6), dp(6), dp(6))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(4)
            }
        })
        pendingFilterRow.addView(makePillButton(isDark, "예정($selPendingCnt)", analysisPendingFilter == "pending") {
            analysisPendingFilter = "pending"
            refreshUI()
        }.apply {
            textSize = sp(11f)
            setPadding(dp(6), dp(6), dp(6), dp(6))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(4)
            }
        })
        pendingFilterRow.addView(makePillButton(isDark, "확정($selConfirmedCnt)", analysisPendingFilter == "confirmed") {
            analysisPendingFilter = "confirmed"
            refreshUI()
        }.apply {
            textSize = sp(11f)
            setPadding(dp(6), dp(6), dp(6), dp(6))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        rightContent.addView(pendingFilterRow)

        var selInc = 0L
        var selExp = 0L
        var selTrn = 0L
        val targetRecords = mutableListOf<JSONObject>()
        val catAllAmtMap = mutableMapOf<String, Long>()
        val itemAmtMap = mutableMapOf<String, Long>()

        for (obj in periodRecords) {
            val type = obj.optString("type", "exp")
            val amount = obj.optLong("amount", 0L)
            val isPending = obj.optBoolean("isPending", false)

            if (analysisPendingFilter == "pending" && !(isPending && type != "inc")) continue
            if (analysisPendingFilter == "confirmed" && (isPending && type != "inc")) continue

            val subItems = parseSubItems(obj)
            for (si in subItems) {
                val sCat = NotificationParser.normalizeCategory(si.category)
                val sAmt = if (subItems.size == 1 && si.amount <= 0L) amount else si.amount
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
                            if (selectedAnalysisCategory == "고정 지출") {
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
            if (selectedAnalysisCategory == "전체" || subItems.any { NotificationParser.normalizeCategory(it.category) == selectedAnalysisCategory }) {
                targetRecords.add(obj)
            }
        }

        val shareText = if (selectedAnalysisCategory != "전체" && periodAllExp > 0L && selExp > 0L && analysisPendingFilter == "all") {
            val sharePct = ((selExp.toDouble() / periodAllExp.toDouble()) * 100).toInt()
            " · 전체 지출의 $sharePct%"
        } else {
            ""
        }
        val filterSuffix = when (analysisPendingFilter) {
            "pending" -> " · 납부 예정만"
            "confirmed" -> " · 확정만"
            else -> ""
        }
        val sectionHeaderTitle = selectedAnalysisCategory
        rightContent.addView(
            buildSummaryCard(
                title = "[$sectionHeaderTitle] ${getPeriodDisplayLabel()}$filterSuffix$shareText",
                totalInc = selInc,
                totalExp = selExp,
                totalTrn = selTrn,
                bgCard = bgCard,
                textPrimary = textPrimary,
                textSecondary = textSecondary,
                incColor = incColor,
                expColor = expColor,
                trnColor = trnColor,
                compact = true,
                totalPending = if (analysisPendingFilter == "confirmed") 0L else selPendingAmt,
                pendingCount = if (analysisPendingFilter == "confirmed") 0 else selPendingCnt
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
                text = "세부 품목 기준 카테고리 비중$filterSuffix"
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

            for (cat in orderedCats) {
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
                text = "[$sectionHeaderTitle] 세부 품목별 비중$filterSuffix"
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
            text = "[$sectionHeaderTitle] 내역 ${targetRecords.size}건 · 최신순"
            setTextColor(textSecondary)
            textSize = sp(12f)
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(2), dp(12), dp(2), dp(6))
        })

        val allBalMap = GyejwaScreen.computeAllAccountRecordBalances(this)
        renderRecordCards(rightContent, targetRecords, bgCard, textSecondary, incColor, expColor, trnColor, nf, compact = true, recordBalanceMap = allBalMap)

        rightScroll.addView(rightContent)
        splitRoot.addView(rightScroll)
        contentHost.addView(splitRoot)
        attachScrollMemory("analysis_left", leftScroll)
        attachScrollMemory("analysis_right", rightScroll)
    }

    // ===== [MainActivity.kt 4/9 끝 · 바로 아래 새 줄에 5/9를 이어서 붙여넣으세요] =====
    // ===== [MainActivity.kt 5/9 시작] =====

    private fun renderAutoTransferAndFixedPanel(
        isDark: Boolean,
        rightContent: LinearLayout,
        bgCard: Int,
        bgPill: Int,
        textPrimary: Int,
        textSecondary: Int,
        expColor: Int,
        incColor: Int,
        trnColor: Int,
        nf: NumberFormat,
        filterAccount: AccountItem? = null,
        onBackToAccount: (() -> Unit)? = null
    ) {
        val subCardBg = if (isDark) Color.parseColor("#252528") else Color.parseColor("#F3F4F6")

        val nowCal = Calendar.getInstance()
        val curYear = nowCal.get(Calendar.YEAR)
        val curMonth = nowCal.get(Calendar.MONTH)
        val curDay = nowCal.get(Calendar.DAY_OF_MONTH)
        val daysInCurMonth = getMaxDayOfMonth(curYear, curMonth)
        val monthLabel = "${curYear}.${String.format(Locale.KOREA, "%02d", curMonth + 1)}"

        val accounts = LedgerStorage.getAccounts(this)
        val allFixedList = LedgerStorage.getFixedExpenses(this)
        val fixedList = if (filterAccount != null) {
            allFixedList.filter { GyejwaScreen.isRuleLinkedToAccount(this, it, filterAccount) }
        } else {
            allFixedList
        }

        if (filterAccount != null && onBackToAccount != null) {
            val accTitle = if (filterAccount.institution.isNotBlank()) {
                "${filterAccount.name} · ${filterAccount.institution}"
            } else {
                filterAccount.name
            }
            val headerBar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
            }
            headerBar.addView(makePillButton(isDark, "← $accTitle") {
                onBackToAccount()
            })
            headerBar.addView(View(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(1), 1f)
            })
            headerBar.addView(TextView(this).apply {
                text = "자동이체 설정 (${fixedList.size})"
                setTextColor(textSecondary)
                textSize = sp(12f)
                setTypeface(null, Typeface.BOLD)
            })
            rightContent.addView(headerBar)
        }

        val allRecords = LedgerStorage.getRecords(this)

        val thisMonthRecords = mutableListOf<Pair<JSONObject, Int>>()
        val thisYearRecords = mutableListOf<Triple<JSONObject, Int, Int>>()
        for (i in 0 until allRecords.length()) {
            val r = allRecords.getJSONObject(i)
            val ts = getRecordTimestamp(r)
            if (ts <= 0L) continue
            val c = Calendar.getInstance().apply { timeInMillis = ts }
            if (c.get(Calendar.YEAR) == curYear) {
                val rMonth = c.get(Calendar.MONTH)
                val rDay = c.get(Calendar.DAY_OF_MONTH)
                thisYearRecords.add(Triple(r, rMonth, rDay))
                if (rMonth == curMonth) {
                    thisMonthRecords.add(r to rDay)
                }
            }
        }

        fun matchesFixedRecord(fe: FixedExpenseItem, r: JSONObject): Boolean {
            val rType = r.optString("type", "exp")
            val isIncRule = (fe.actionType == "inc")
            if (isIncRule && rType != "inc") return false
            if (!isIncRule && rType == "inc") return false

            val hay = listOf(
                r.optString("title", ""),
                r.optString("merchant", ""),
                r.optString("fromAccount", ""),
                r.optString("toAccount", ""),
                r.optString("item", ""),
                r.optString("raw", "")
            ).joinToString(" ").lowercase(Locale.KOREA)

            if (LedgerStorage.hasAnyKeyword(fe.keyword)) {
                return LedgerStorage.matchesKeywordGroups(hay, fe.keyword)
            }

            val titleLower = fe.title.trim().lowercase(Locale.KOREA)
            val merchantLower = fe.merchant.trim().lowercase(Locale.KOREA)
            val toAccLower = fe.toAccount.trim().lowercase(Locale.KOREA)
            val amt = r.optLong("amount", 0L)

            val titleMatched = titleLower.isNotEmpty() && hay.contains(titleLower)
            val merchantMatched = merchantLower.isNotEmpty() && hay.contains(merchantLower)
            val accountAmtMatched = toAccLower.isNotEmpty() && hay.contains(toAccLower) &&
                kotlin.math.abs(amt - fe.amount) <= 1000L

            return titleMatched || merchantMatched || accountAmtMatched
        }

        var plannedOutTotal = 0L
        var doneOutTotal = 0L
        var remainingOutTotal = 0L
        var plannedIncTotal = 0L
        var doneIncTotal = 0L
        var remainingIncTotal = 0L

        val statusList = fixedList.map { fe ->
            val meta = FixedRuleMetaStore.getMeta(this, fe.id)
            val scheduleLabel = formatFixedScheduleLabel(fe, meta)
            val isIncRule = (fe.actionType == "inc")
            val effectiveAmt = fe.amount

            if (!meta.enabled) {
                FixedRuleDisplayStatus(
                    item = fe,
                    meta = meta,
                    effectiveAmount = effectiveAmt,
                    isDone = false,
                    matchedActualAmt = null,
                    doneCountThisMonth = 0,
                    badgeText = "⏸ 일시정지",
                    badgeColor = textSecondary,
                    scheduleLabel = scheduleLabel
                )
            } else {
                when (meta.cycle) {
                    "DAILY" -> {
                        val monthMatches = thisMonthRecords.filter { (r, _) -> matchesFixedRecord(fe, r) }
                        val todayMatch = monthMatches
                            .filter { (_, rDay) -> rDay == curDay }
                            .minByOrNull { (r, _) -> kotlin.math.abs(r.optLong("amount", effectiveAmt) - effectiveAmt) }
                        val isDoneToday = todayMatch != null
                        val monthDoneAmt = monthMatches.sumOf { (r, _) -> r.optLong("amount", effectiveAmt) }
                        val monthPlannedAmt = effectiveAmt * daysInCurMonth
                        if (isIncRule) {
                            plannedIncTotal += monthPlannedAmt
                            doneIncTotal += monthDoneAmt
                            remainingIncTotal += (monthPlannedAmt - monthDoneAmt).coerceAtLeast(0L)
                        } else {
                            plannedOutTotal += monthPlannedAmt
                            doneOutTotal += monthDoneAmt
                            remainingOutTotal += (monthPlannedAmt - monthDoneAmt).coerceAtLeast(0L)
                        }

                        val badge = if (isDoneToday) {
                            "✓ 오늘 완료 (이번 달 ${monthMatches.size}회)"
                        } else {
                            "오늘 예정 (이번 달 ${monthMatches.size}회)"
                        }
                        FixedRuleDisplayStatus(
                            item = fe,
                            meta = meta,
                            effectiveAmount = effectiveAmt,
                            isDone = isDoneToday,
                            matchedActualAmt = todayMatch?.first?.optLong("amount", effectiveAmt),
                            doneCountThisMonth = monthMatches.size,
                            badgeText = badge,
                            badgeColor = if (isDoneToday) incColor else if (isIncRule) incColor else expColor,
                            scheduleLabel = scheduleLabel
                        )
                    }
                    "YEARLY" -> {
                        val targetMonthIdx = (meta.payMonth - 1).coerceIn(0, 11)
                        val targetDay = resolveBoundDay(curYear, targetMonthIdx, fe.startDay, isEnd = false)
                        val yearMatch = thisYearRecords
                            .filter { (r, _, _) -> matchesFixedRecord(fe, r) }
                            .minByOrNull { (r, _, _) -> kotlin.math.abs(r.optLong("amount", effectiveAmt) - effectiveAmt) }
                        val isTargetMonthNow = (targetMonthIdx == curMonth)
                        val isDone = yearMatch != null
                        val matchedAmt = yearMatch?.first?.optLong("amount", effectiveAmt)

                        if (isTargetMonthNow) {
                            if (isIncRule) {
                                plannedIncTotal += effectiveAmt
                                if (isDone) doneIncTotal += (matchedAmt ?: effectiveAmt)
                                else remainingIncTotal += effectiveAmt
                            } else {
                                plannedOutTotal += effectiveAmt
                                if (isDone) doneOutTotal += (matchedAmt ?: effectiveAmt)
                                else remainingOutTotal += effectiveAmt
                            }
                        }

                        val (badge, bColor) = when {
                            isDone -> "✓ 올해 완료" to incColor
                            isTargetMonthNow -> {
                                val dDiff = targetDay - curDay
                                val prefix = if (isIncRule) "입금 예정" else "예정"
                                when {
                                    dDiff == 0 -> "오늘 $prefix" to (if (isIncRule) incColor else expColor)
                                    dDiff > 0 -> "$prefix (D-$dDiff)" to (if (isIncRule) incColor else if (dDiff <= 2) expColor else textSecondary)
                                    else -> "지남 (${curDay - targetDay}일)" to expColor
                                }
                            }
                            else -> "매년 ${meta.payMonth}월 예정" to textSecondary
                        }
                        FixedRuleDisplayStatus(
                            item = fe,
                            meta = meta,
                            effectiveAmount = effectiveAmt,
                            isDone = isDone,
                            matchedActualAmt = matchedAmt,
                            doneCountThisMonth = if (isDone) 1 else 0,
                            badgeText = badge,
                            badgeColor = bColor,
                            scheduleLabel = scheduleLabel
                        )
                    }
                    else -> {
                        val targetDay = resolveBoundDay(curYear, curMonth, fe.startDay, isEnd = false)
                        val matchedEntry = thisMonthRecords
                            .filter { (r, _) -> matchesFixedRecord(fe, r) }
                            .minByOrNull { (r, _) -> kotlin.math.abs(r.optLong("amount", effectiveAmt) - effectiveAmt) }
                        val isDone = matchedEntry != null
                        val matchedAmt = matchedEntry?.first?.optLong("amount", effectiveAmt)

                        if (isIncRule) {
                            plannedIncTotal += effectiveAmt
                            if (isDone) doneIncTotal += (matchedAmt ?: effectiveAmt)
                            else remainingIncTotal += effectiveAmt
                        } else {
                            plannedOutTotal += effectiveAmt
                            if (isDone) doneOutTotal += (matchedAmt ?: effectiveAmt)
                            else remainingOutTotal += effectiveAmt
                        }

                        val dDiff = targetDay - curDay
                        val prefix = if (isIncRule) "입금 예정" else "예정"
                        val (badge, bColor) = when {
                            isDone -> "✓ 완료" to incColor
                            dDiff == 0 -> "오늘 $prefix" to (if (isIncRule) incColor else expColor)
                            dDiff > 0 -> "$prefix (D-$dDiff)" to (if (isIncRule) incColor else if (dDiff <= 2) expColor else textSecondary)
                            else -> "지남 (${curDay - targetDay}일)" to expColor
                        }
                        FixedRuleDisplayStatus(
                            item = fe,
                            meta = meta,
                            effectiveAmount = effectiveAmt,
                            isDone = isDone,
                            matchedActualAmt = matchedAmt,
                            doneCountThisMonth = if (isDone) 1 else 0,
                            badgeText = badge,
                            badgeColor = bColor,
                            scheduleLabel = scheduleLabel
                        )
                    }
                }
            }
        }

        val activeCount = statusList.count { it.meta.enabled }
        val pausedCount = statusList.size - activeCount

        val summaryCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg(bgCard, 14)
            setPadding(dp(10), dp(12), dp(10), dp(12))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }

        summaryCard.addView(TextView(this).apply {
            val scopePrefix = if (filterAccount != null) "[${filterAccount.name}] " else "전체 "
            val statusSummary = if (pausedCount > 0) " · 활성 ${activeCount} / 중지 ${pausedCount}" else ""
            text = "$monthLabel ${scopePrefix}정기 자동이체 · 고정 입출금 예정$statusSummary"
            setTextColor(textSecondary)
            textSize = sp(11f)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(8))
        })

        val splitSumRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val outBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg(subCardBg, 10)
            setPadding(dp(10), dp(9), dp(10), dp(9))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(5)
            }
        }
        outBox.addView(TextView(this).apply {
            text = "정기 지출·이체 예정"
            setTextColor(textSecondary)
            textSize = sp(10.5f)
            setTypeface(null, Typeface.BOLD)
        })
        outBox.addView(TextView(this).apply {
            text = "${nf.format(plannedOutTotal)}원"
            setTextColor(textPrimary)
            textSize = sp(16.5f)
            setTypeface(null, Typeface.BOLD)
            isSingleLine = true
            setPadding(0, dp(3), 0, dp(3))
        })
        outBox.addView(TextView(this).apply {
            text = "완료 ${nf.format(doneOutTotal)}원\n남은 ${nf.format(remainingOutTotal)}원"
            setTextColor(expColor)
            textSize = sp(10.5f)
            setTypeface(null, Typeface.BOLD)
        })
        splitSumRow.addView(outBox)

        val incBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg(subCardBg, 10)
            setPadding(dp(10), dp(9), dp(10), dp(9))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = dp(5)
            }
        }
        incBox.addView(TextView(this).apply {
            text = "정기 고정 수입 예정"
            setTextColor(textSecondary)
            textSize = sp(10.5f)
            setTypeface(null, Typeface.BOLD)
        })
        incBox.addView(TextView(this).apply {
            text = "+${nf.format(plannedIncTotal)}원"
            setTextColor(incColor)
            textSize = sp(16.5f)
            setTypeface(null, Typeface.BOLD)
            isSingleLine = true
            setPadding(0, dp(3), 0, dp(3))
        })
        incBox.addView(TextView(this).apply {
            text = "입금 ${nf.format(doneIncTotal)}원\n남은 ${nf.format(remainingIncTotal)}원"
            setTextColor(incColor)
            textSize = sp(10.5f)
            setTypeface(null, Typeface.BOLD)
        })
        splitSumRow.addView(incBox)

        summaryCard.addView(splitSumRow)
        rightContent.addView(summaryCard)

        val topBtnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        if (allFixedList.size > 1) {
            topBtnRow.addView(makePillButton(isDark, "↕ 순서 변경") {
                showReorderDialog("fixed")
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = dp(6) }
            })
        }
        topBtnRow.addView(makePillButton(isDark, "+ 자동이체·고정 규칙 추가", isActive = true) {
            showFixedExpenseTemplateDialog(null, filterAccount)
        })
        rightContent.addView(topBtnRow)

        if (statusList.isEmpty()) {
            rightContent.addView(TextView(this).apply {
                text = if (filterAccount != null) {
                    "\"${filterAccount.name}\" 통장에 등록된 자동이체가 없습니다.\n'+ 자동이체·고정 규칙 추가'로 이 통장의 고정 지출·수입을 등록해 보세요."
                } else {
                    "등록된 자동이체 · 고정 규칙이 없습니다.\n각 통장 안의 [자동이체 설정]이나 위 버튼으로 규칙을 추가해 보세요."
                }
                setTextColor(textSecondary)
                textSize = sp(12f)
                gravity = Gravity.CENTER
                setPadding(0, dp(18), 0, dp(18))
            })
            return
        }

        statusList.forEachIndexed { idx, st ->
            val fe = st.item
            val meta = st.meta
            val isIncRule = (fe.actionType == "inc")
            val isTransferRule = (fe.actionType == "trn")
            val isVariable = (fe.amountMode == "VARIABLE")
            val defaultCat = if (isIncRule) "수입" else "고정 지출"
            val normCat = NotificationParser.normalizeCategory(fe.category.ifBlank { defaultCat })
            val typeTagText = when {
                isIncRule -> "+ 수입"
                isTransferRule -> "⇄ 이체"
                else -> "- 지출"
            }
            val typeTagColor = when {
                !meta.enabled -> textSecondary
                isIncRule -> incColor
                isTransferRule -> trnColor
                else -> expColor
            }
            val linkedAcc = GyejwaScreen.resolveLinkedAccount(this, fe, accounts)

            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = roundBg(bgCard, 12)
                alpha = if (meta.enabled) 1f else 0.58f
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
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = dp(8)
                }
            }

            val badgeRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            badgeRow.addView(TextView(this).apply {
                text = "#${idx + 1} [${st.badgeText}] · ${st.scheduleLabel}  "
                setTextColor(st.badgeColor)
                textSize = sp(10.5f)
                setTypeface(null, Typeface.BOLD)
            })
            badgeRow.addView(TextView(this).apply {
                val varTag = if (isVariable) " · 변동" else ""
                text = "$typeTagText · $normCat$varTag"
                setTextColor(typeTagColor)
                textSize = sp(10.5f)
                setTypeface(null, Typeface.BOLD)
            })
            infoCol.addView(badgeRow)

            infoCol.addView(TextView(this).apply {
                text = fe.title
                setTextColor(textPrimary)
                textSize = sp(14f)
                setTypeface(null, Typeface.BOLD)
                setPadding(0, dp(2), 0, 0)
            })

            if (filterAccount == null && linkedAcc != null) {
                val accLabel = if (linkedAcc.institution.isNotBlank()) {
                    "${linkedAcc.name} (${linkedAcc.institution})"
                } else {
                    linkedAcc.name
                }
                val linkPrefix = if (isIncRule) "입금 통장" else "연결 통장"
                infoCol.addView(TextView(this).apply {
                    text = "$linkPrefix: $accLabel"
                    setTextColor(if (isIncRule) incColor else trnColor)
                    textSize = sp(11f)
                    setTypeface(null, Typeface.BOLD)
                    setPadding(0, dp(2), 0, 0)
                })
            }

            val flowSummary = when {
                isIncRule && fe.toAccount.isNotEmpty() -> "입금 계좌: ${fe.toAccount}"
                fe.fromAccount.isNotEmpty() && fe.toAccount.isNotEmpty() ->
                    "경로: ${fe.fromAccount} → ${fe.toAccount}"
                fe.fromAccount.isNotEmpty() && fe.merchant.isNotEmpty() ->
                    "경로: ${fe.fromAccount} → ${fe.merchant}"
                fe.fromAccount.isNotEmpty() ->
                    "출금/결제 통장: ${fe.fromAccount}"
                fe.toAccount.isNotEmpty() ->
                    "입금 계좌: ${fe.toAccount}"
                fe.merchant.isNotEmpty() && fe.merchant != fe.title ->
                    "결제처: ${fe.merchant}"
                else -> ""
            }
            if (flowSummary.isNotEmpty()) {
                infoCol.addView(TextView(this).apply {
                    text = flowSummary
                    setTextColor(textPrimary)
                    textSize = sp(11f)
                    setPadding(0, dp(2), 0, 0)
                })
            }

            val kwDisp = LedgerStorage.formatKeywordGroupsForDisplay(fe.keyword)
            infoCol.addView(TextView(this).apply {
                text = "매칭어: $kwDisp"
                setTextColor(textSecondary)
                textSize = sp(10.5f)
            })
            topLine.addView(infoCol)

            val rightCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.END
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            rightCol.addView(makeToggleSwitch(isDark, meta.enabled) {
                val nextState = !meta.enabled
                FixedRuleMetaStore.setEnabled(this@MainActivity, fe.id, nextState)
                refreshUI()
                val msg = if (nextState) "\"${fe.title}\" 규칙을 활성화했습니다." else "\"${fe.title}\" 규칙을 일시정지했습니다."
                Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
            })

            val amtDisplayText = if (st.effectiveAmount > 0L) {
                val prefix = if (isIncRule) "+" else ""
                "$prefix${nf.format(st.effectiveAmount)}원"
            } else {
                "변동 (대기)"
            }
            val amtColor = when {
                !meta.enabled -> textSecondary
                st.isDone -> incColor
                else -> typeTagColor
            }
            rightCol.addView(TextView(this).apply {
                text = amtDisplayText
                setTextColor(amtColor)
                textSize = sp(14f)
                setTypeface(null, Typeface.BOLD)
                isSingleLine = true
                maxLines = 1
                gravity = Gravity.END
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
                setPadding(0, dp(6), 0, 0)
            })
            if (st.isDone && st.matchedActualAmt != null && st.matchedActualAmt != st.effectiveAmount) {
                rightCol.addView(TextView(this).apply {
                    text = "실결제 ${nf.format(st.matchedActualAmt)}원"
                    setTextColor(textSecondary)
                    textSize = sp(10.5f)
                    isSingleLine = true
                    maxLines = 1
                    gravity = Gravity.END
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                    setPadding(0, dp(1), 0, 0)
                })
            }
            topLine.addView(rightCol)
            card.addView(topLine)

            val btnRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) }
            }

            if (statusList.size > 1) {
                btnRow.addView(makeSmallOrderBtn(isDark, "▲", idx > 0) {
                    if (LedgerStorage.swapFixedExpenses(this@MainActivity, fe.id, statusList[idx - 1].item.id)) {
                        refreshUI()
                    }
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { rightMargin = dp(4) }
                })
                btnRow.addView(makeSmallOrderBtn(isDark, "▼", idx < statusList.lastIndex) {
                    if (LedgerStorage.swapFixedExpenses(this@MainActivity, fe.id, statusList[idx + 1].item.id)) {
                        refreshUI()
                    }
                })
            }

            btnRow.addView(View(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(1), 1f)
            })

            if (meta.enabled && !st.isDone && st.effectiveAmount > 0L) {
                val recordNowBtn = TextView(this).apply {
                    text = "장부에 기록"
                    textSize = sp(11f)
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(Color.WHITE)
                    background = roundBg(if (isIncRule) incColor else Color.parseColor("#B93844"), 12)
                    setPadding(dp(10), dp(5), dp(10), dp(5))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { rightMargin = dp(6) }
                    setOnClickListener {
                        val cal = Calendar.getInstance()
                        when (meta.cycle) {
                            "DAILY" -> {
                                cal.set(Calendar.HOUR_OF_DAY, meta.payHour)
                                cal.set(Calendar.MINUTE, meta.payMinute)
                            }
                            "YEARLY" -> {
                                val targetMonthIdx = (meta.payMonth - 1).coerceIn(0, 11)
                                val targetDay = resolveBoundDay(curYear, targetMonthIdx, fe.startDay, isEnd = false)
                                cal.set(Calendar.YEAR, curYear)
                                cal.set(Calendar.MONTH, targetMonthIdx)
                                cal.set(Calendar.DAY_OF_MONTH, targetDay)
                            }
                            else -> {
                                val targetDay = resolveBoundDay(curYear, curMonth, fe.startDay, isEnd = false)
                                cal.set(Calendar.YEAR, curYear)
                                cal.set(Calendar.MONTH, curMonth)
                                cal.set(Calendar.DAY_OF_MONTH, targetDay)
                            }
                        }
                        val ts = cal.timeInMillis
                        val dStr = SimpleDateFormat("MM/dd HH:mm", Locale.KOREA).format(Date(ts))
                        val recType = when {
                            isIncRule -> "inc"
                            isTransferRule -> "trn"
                            else -> "exp"
                        }
                        val recCat = NotificationParser.normalizeCategory(fe.category.ifBlank { defaultCat })
                        val recMerchant = fe.merchant.ifBlank { fe.title }
                        val recAmt = st.effectiveAmount
                        val singleSub = listOf(SubItemDraft(fe.title, 1, recAmt, recCat))

                        LedgerStorage.addManualRecordWithDate(
                            context = this@MainActivity,
                            type = recType,
                            category = recCat,
                            merchant = recMerchant,
                            fromAccount = fe.fromAccount,
                            toAccount = if (isIncRule) fe.toAccount.ifBlank { fe.fromAccount } else fe.toAccount,
                            item = formatSubItemsSummary(singleSub),
                            quantity = "1건",
                            amount = recAmt,
                            dateStr = dStr,
                            timestamp = ts,
                            title = fe.title,
                            itemsJson = serializeSubItems(singleSub)
                        )
                        refreshUI()
                        Toast.makeText(this@MainActivity, "\"${fe.title}\" 내역이 [${recCat}]로 기록되었습니다.", Toast.LENGTH_SHORT).show()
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
                    showFixedExpenseTemplateDialog(fe, filterAccount)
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
                    FixedRuleMetaStore.removeMeta(this@MainActivity, fe.id)
                    GyejwaScreen.removeLinkedAccountId(this@MainActivity, fe.id)
                    refreshUI()
                }
            }
            btnRow.addView(delFixedBtn)
            card.addView(btnRow)

            rightContent.addView(card)
        }
    }

    // ===== [MainActivity.kt 5/9 끝 · 바로 아래 새 줄에 6/9를 이어서 붙여넣으세요] =====
    // ===== [MainActivity.kt 6/9 시작] =====

    private fun showFixedExpenseTemplateDialog(existing: FixedExpenseItem?, defaultAccount: AccountItem? = null) {
        captureScrollPositions()
        val accounts = LedgerStorage.getAccounts(this)
        if (accounts.isEmpty()) {
            Toast.makeText(this, "먼저 [계좌 목록]에서 통장을 하나 이상 추가해 주세요.", Toast.LENGTH_LONG).show()
            return
        }

        val isDark = LedgerStorage.isDarkMode(this)
        val labelColor = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#111827")
        val secColor = if (isDark) Color.parseColor("#98989D") else Color.parseColor("#6B7280")
        val sectionBg = if (isDark) Color.parseColor("#232326") else Color.parseColor("#F3F4F6")
        val greenColor = Color.parseColor("#34D399")
        val amberColor = Color.parseColor("#F59E0B")
        val orderedCats = LedgerStorage.getCategories(this)

        val nowCal = Calendar.getInstance()
        val existingLinkedAcc = if (existing != null) {
            GyejwaScreen.resolveLinkedAccount(this, existing, accounts) ?: defaultAccount
        } else {
            defaultAccount
        }

        val initMeta = if (existing != null) {
            FixedRuleMetaStore.getMeta(this, existing.id)
        } else {
            FixedRuleMeta(
                enabled = true,
                cycle = "MONTHLY",
                payMonth = nowCal.get(Calendar.MONTH) + 1,
                payHour = 9,
                payMinute = 0
            )
        }
        var isRuleEnabled = initMeta.enabled
        var isVariableAmount = (existing?.amountMode == "VARIABLE")

        val scroll = ScrollView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(10))
        }

        fun makeCard(): LinearLayout {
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

        fun addField(parent: LinearLayout, label: String, initialValue: String, hintStr: String, isNumber: Boolean = false): EditText {
            parent.addView(TextView(this).apply {
                text = label
                textSize = sp(11.5f)
                setTextColor(secColor)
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
            parent.addView(edit)
            return edit
        }

        fun formatAccountDisplay(acc: AccountItem): String {
            return if (acc.institution.isNotBlank()) "${acc.name} · ${acc.institution}" else acc.name
        }

        fun formatAccountStorageName(acc: AccountItem): String {
            return if (acc.institution.isNotBlank() && !acc.name.contains(acc.institution)) {
                "${acc.name} (${acc.institution})"
            } else {
                acc.name
            }
        }

        val basicCard = makeCard()
        val basicHeaderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(4))
        }
        basicHeaderRow.addView(TextView(this).apply {
            text = "1. 기본 조건 및 반복 주기"
            textSize = sp(13f)
            setTextColor(labelColor)
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })

        val statusLabel = TextView(this).apply {
            text = if (isRuleEnabled) "활성" else "일시정지"
            textSize = sp(11.5f)
            setTypeface(null, Typeface.BOLD)
            setTextColor(if (isRuleEnabled) greenColor else secColor)
            setPadding(0, 0, dp(8), 0)
        }
        basicHeaderRow.addView(statusLabel)

        val switchHost = FrameLayout(this)
        fun rebuildDialogSwitch() {
            switchHost.removeAllViews()
            switchHost.addView(makeToggleSwitch(isDark, isRuleEnabled) {
                isRuleEnabled = !isRuleEnabled
                statusLabel.text = if (isRuleEnabled) "활성" else "일시정지"
                statusLabel.setTextColor(if (isRuleEnabled) greenColor else secColor)
                rebuildDialogSwitch()
            })
        }
        rebuildDialogSwitch()
        basicHeaderRow.addView(switchHost)
        basicCard.addView(basicHeaderRow)

        val titleEdit = addField(basicCard, "규칙 이름 (목록 제목)", existing?.title ?: "", "예: 국민카드 대금, 월급, 적금 자동이체, 월세")

        basicCard.addView(TextView(this).apply {
            text = "거래 종류 및 세부 품목 카테고리 (지출 / 고정 수입 / 이체)"
            textSize = sp(11.5f)
            setTextColor(secColor)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(8), 0, dp(3))
        })

        val typeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val initTypeIdx = when (existing?.actionType) {
            "inc" -> 1
            "trn" -> 2
            else -> 0
        }
        val typeSpinner = makeThemedSpinner(
            isDark,
            listOf("- 지출 (고정지출)", "+ 수입 (고정수입)", "⇄ 이체 (카드대금·이동)"),
            initTypeIdx
        ).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.25f).apply {
                rightMargin = dp(6)
            }
        }
        val defaultInitCat = if (existing?.actionType == "inc") "수입" else "고정 지출"
        val initCatName = NotificationParser.normalizeCategory(existing?.category?.ifBlank { defaultInitCat } ?: defaultInitCat)
        val initCatIdx = orderedCats.indexOf(initCatName).let {
            if (it >= 0) it else orderedCats.indexOf(defaultInitCat).coerceAtLeast(0)
        }
        val catSpinner = makeThemedSpinner(isDark, orderedCats, initCatIdx).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.05f)
        }
        typeRow.addView(typeSpinner)
        typeRow.addView(catSpinner)
        basicCard.addView(typeRow)

        val scheduleTitleLabel = TextView(this).apply {
            text = "반복 주기 및 결제·입금 일정 (매일=시간 / 매달=날짜 / 매년=월·일)"
            textSize = sp(11.5f)
            setTextColor(secColor)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(10), 0, dp(4))
        }
        basicCard.addView(scheduleTitleLabel)

        val cycleOptions = listOf("매일", "매달", "매년")
        val initCycleIdx = when (initMeta.cycle) {
            "DAILY" -> 0
            "YEARLY" -> 2
            else -> 1
        }
        val cycleSpinner = makeThemedSpinner(isDark, cycleOptions, initCycleIdx).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
        }
        basicCard.addView(cycleSpinner)

        val hourItems = (0..23).map { String.format(Locale.KOREA, "%02d시", it) }
        val minItems = (0..59).map { String.format(Locale.KOREA, "%02d분", it) }
        val monthItems = (1..12).map { "${it}월" }
        val dayItems = (1..30).map { "${it}일" } + listOf("말일")

        val initDayIdx = if (existing != null) {
            if (isEndOfMonthToken(existing.startDay)) 30 else (existing.startDay - 1).coerceIn(0, 29)
        } else {
            (nowCal.get(Calendar.DAY_OF_MONTH) - 1).coerceIn(0, 29)
        }
        val initMonthIdx = (initMeta.payMonth - 1).coerceIn(0, 11)
        val initHourIdx = initMeta.payHour.coerceIn(0, 23)
        val initMinIdx = initMeta.payMinute.coerceIn(0, 59)

        val dailyPickerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val hourSpinner = makeThemedSpinner(isDark, hourItems, initHourIdx).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(6)
            }
        }
        val minuteSpinner = makeThemedSpinner(isDark, minItems, initMinIdx).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        dailyPickerRow.addView(hourSpinner)
        dailyPickerRow.addView(minuteSpinner)

        val monthlyDaySpinner = makeThemedSpinner(isDark, dayItems, initDayIdx).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val yearlyPickerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val yearMonthSpinner = makeThemedSpinner(isDark, monthItems, initMonthIdx).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(6)
            }
        }
        val yearDaySpinner = makeThemedSpinner(isDark, dayItems, initDayIdx).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        yearlyPickerRow.addView(yearMonthSpinner)
        yearlyPickerRow.addView(yearDaySpinner)

        val scheduleDetailHost = FrameLayout(this).apply {
            addView(dailyPickerRow)
            addView(monthlyDaySpinner)
            addView(yearlyPickerRow)
        }
        basicCard.addView(scheduleDetailHost)

        fun updateSchedulePickerVisibility(cyclePos: Int) {
            dailyPickerRow.visibility = if (cyclePos == 0) View.VISIBLE else View.GONE
            monthlyDaySpinner.visibility = if (cyclePos == 1) View.VISIBLE else View.GONE
            yearlyPickerRow.visibility = if (cyclePos == 2) View.VISIBLE else View.GONE
        }
        updateSchedulePickerVisibility(initCycleIdx)

        cycleSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                updateSchedulePickerVisibility(position)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        box.addView(basicCard)

        val presetCard = makeCard()
        presetCard.addView(TextView(this).apply {
            text = "2. 금액 방식 및 통장 연결 (등록된 통장 필수 연결)"
            textSize = sp(13f)
            setTextColor(labelColor)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, dp(4))
        })

        presetCard.addView(TextView(this).apply {
            text = "금액 방식 (카드값·공과금처럼 매달 다르면 변동 금액 선택)"
            textSize = sp(11.5f)
            setTextColor(secColor)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(4), 0, dp(4))
        })

        val amtModeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(4) }
        }
        val fixedModeBtn = TextView(this).apply {
            textSize = sp(12f)
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(6)
            }
        }
        val varModeBtn = TextView(this).apply {
            textSize = sp(12f)
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        amtModeRow.addView(fixedModeBtn)
        amtModeRow.addView(varModeBtn)
        presetCard.addView(amtModeRow)

        val amtLabel = TextView(this).apply {
            textSize = sp(11.5f)
            setTextColor(secColor)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(4), 0, dp(3))
        }
        presetCard.addView(amtLabel)

        val amtEdit = EditText(this).apply {
            val initAmtStr = existing?.amount?.let { if (it > 0L) it.toString() else "" } ?: ""
            setText(initAmtStr)
            textSize = sp(14f)
            inputType = InputType.TYPE_CLASS_NUMBER
            styleDialogEditText(this, isDark)
        }
        presetCard.addView(amtEdit)

        val primaryAccLabel = TextView(this).apply {
            textSize = sp(11.5f)
            setTextColor(secColor)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(8), 0, dp(3))
        }
        presetCard.addView(primaryAccLabel)

        val accountDisplayLabels = accounts.map { formatAccountDisplay(it) }
        val initPrimaryAccIdx = existingLinkedAcc?.let { linked ->
            accounts.indexOfFirst { it.id == linked.id }.coerceAtLeast(0)
        } ?: 0
        val primaryAccountSpinner = makeThemedSpinner(isDark, accountDisplayLabels, initPrimaryAccIdx).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        presetCard.addView(primaryAccountSpinner)

        val toAccSectionHost = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        toAccSectionHost.addView(TextView(this).apply {
            text = "받는 곳 / 입금 통장 (등록 통장 선택 또는 직접 입력)"
            textSize = sp(11.5f)
            setTextColor(secColor)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(8), 0, dp(3))
        })

        val toAccountLabels = listOf("직접 입력 (외부 결제처 / 타인 계좌)") + accountDisplayLabels
        val existingToLower = existing?.toAccount?.trim()?.lowercase(Locale.KOREA).orEmpty()
        val matchedToAccIdx = if (existing?.actionType != "inc" && existingToLower.isNotEmpty()) {
            val idx = accounts.indexOfFirst { acc ->
                val nameL = acc.name.trim().lowercase(Locale.KOREA)
                val dispL = formatAccountDisplay(acc).lowercase(Locale.KOREA)
                val storL = formatAccountStorageName(acc).lowercase(Locale.KOREA)
                existingToLower == nameL || existingToLower == dispL || existingToLower == storL
            }
            if (idx >= 0) idx + 1 else 0
        } else {
            0
        }

        val toAccountSpinner = makeThemedSpinner(isDark, toAccountLabels, matchedToAccIdx).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
        }
        toAccSectionHost.addView(toAccountSpinner)

        val toAccDirectEdit = EditText(this).apply {
            setText(if (existing?.actionType != "inc" && matchedToAccIdx == 0) (existing?.toAccount ?: "") else "")
            hint = "외부 받는 곳 / 입금처 직접 입력 (예: 국민카드, 관리사무소)"
            textSize = sp(14f)
            styleDialogEditText(this, isDark)
            visibility = if (matchedToAccIdx == 0) View.VISIBLE else View.GONE
        }
        toAccSectionHost.addView(toAccDirectEdit)

        toAccountSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                toAccDirectEdit.visibility = if (position == 0) View.VISIBLE else View.GONE
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        presetCard.addView(toAccSectionHost)

        val merchantEdit = addField(
            presetCard,
            "결제처 / 입금처 표시명 (선택)",
            existing?.merchant ?: "",
            "비워두면 규칙 이름과 동일하게 기록"
        )
        box.addView(presetCard)

        val matchCard = makeCard()
        matchCard.addView(TextView(this).apply {
            text = "3. 알림 · 이메일 자동 인식 조건"
            textSize = sp(13f)
            setTextColor(labelColor)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, dp(4))
        })

        val includeController = YangsikDialog.buildKeywordGroupsEditor(
            context = this,
            isDark = isDark,
            parent = matchCard,
            title = "출금/입금 알림 인식 단어 (칸마다 1단어 · 쉼표·띄어쓰기 그대로 인식)",
            groupPrefix = "조건 그룹",
            initialRaw = existing?.keyword.orEmpty(),
            wordHint = "예: 국민카드 (같은 그룹 단어 추가 = 모두 포함)"
        )

        val excludeController = YangsikDialog.buildExcludeRuleSetEditor(
            context = this,
            isDark = isDark,
            parent = matchCard,
            wordsTitle = "제외 단어 (원문에서 공백 치환 · 쉼표/띄어쓰기 가능)",
            rangesTitle = "제외 범위 (시작~끝 모두 입력)",
            sectionLabelForError = "자동이체 제외",
            initialRaw = existing?.excludeWords.orEmpty(),
            wordHint = "예: 잔액, 광고"
        )
        box.addView(matchCard)

        fun refreshAmountModeUI() {
            val neutralBg = if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#E5E5EA")
            if (!isVariableAmount) {
                fixedModeBtn.text = "✓ 고정 금액"
                fixedModeBtn.setTextColor(Color.WHITE)
                fixedModeBtn.setTypeface(null, Typeface.BOLD)
                fixedModeBtn.background = roundBg(Color.parseColor("#B93844"), 10)

                varModeBtn.text = "변동 금액 (카드값 등)"
                varModeBtn.setTextColor(secColor)
                varModeBtn.setTypeface(null, Typeface.NORMAL)
                varModeBtn.background = roundBg(neutralBg, 10)

                amtLabel.text = "고정 금액 (원 · 알림에 금액이 있으면 실제 금액 우선)"
                amtEdit.hint = "숫자만 입력"
            } else {
                fixedModeBtn.text = "고정 금액"
                fixedModeBtn.setTextColor(secColor)
                fixedModeBtn.setTypeface(null, Typeface.NORMAL)
                fixedModeBtn.background = roundBg(neutralBg, 10)

                varModeBtn.text = "✓ 변동 금액 (카드값 등)"
                varModeBtn.setTextColor(Color.parseColor("#111827"))
                varModeBtn.setTypeface(null, Typeface.BOLD)
                varModeBtn.background = roundBg(amberColor, 10)

                amtLabel.text = "기본 예상 금액 (원 · 비워두면 0원, 알림에 금액이 있으면 실제 금액 기록)"
                amtEdit.hint = "비워두기 가능"
            }
        }
        refreshAmountModeUI()
        fixedModeBtn.setOnClickListener {
            isVariableAmount = false
            refreshAmountModeUI()
        }
        varModeBtn.setOnClickListener {
            isVariableAmount = true
            refreshAmountModeUI()
        }

        fun refreshActionTypeUI(pos: Int) {
            val isInc = (pos == 1)
            primaryAccLabel.text = if (isInc) {
                "입금 통장 (필수 · 등록된 통장에서 선택)"
            } else {
                "출금 / 결제 통장 (필수 · 등록된 통장에서 선택)"
            }
            toAccSectionHost.visibility = if (isInc) View.GONE else View.VISIBLE
        }
        refreshActionTypeUI(initTypeIdx)

        var typeUserInteracted = false
        typeSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                refreshActionTypeUI(position)
                if (typeUserInteracted) {
                    val autoCat = if (position == 1) "수입" else "고정 지출"
                    val idx = orderedCats.indexOf(autoCat)
                    if (idx >= 0) catSpinner.setSelection(idx)
                }
                typeUserInteracted = true
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        scroll.addView(box)

        val dlg = AlertDialog.Builder(this, getDialogTheme(isDark))
            .setTitle(if (existing == null) "자동이체 · 고정 규칙 추가" else "자동이체 · 고정 규칙 수정")
            .setView(scroll)
            .setPositiveButton("저장", null)
            .setNegativeButton("취소", null)
            .create()

        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val rangeErr = excludeController.validateIncompleteRange()
                if (rangeErr != null) {
                    Toast.makeText(this, rangeErr, Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                val title = titleEdit.text.toString().trim()
                val amt = amtEdit.text.toString().trim().toLongOrNull() ?: 0L
                if (title.isEmpty() || (amt <= 0L && !isVariableAmount)) {
                    Toast.makeText(this, "규칙 이름과 금액을 입력해 주세요. (변동 금액은 0원 가능)", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }

                val encodedKw = includeController.encode().ifEmpty {
                    LedgerStorage.encodeKeywordGroups(listOf(listOf(title)))
                }
                val encodedExcl = excludeController.encode()

                val actionCode = when (typeSpinner.selectedItemPosition) {
                    1 -> "inc"
                    2 -> "trn"
                    else -> "exp"
                }
                val selectedCat = NotificationParser.normalizeCategory(catSpinner.selectedItem.toString())
                val amountModeCode = if (isVariableAmount) "VARIABLE" else "FIXED"

                val chosenPrimaryAcc = accounts[primaryAccountSpinner.selectedItemPosition.coerceIn(0, accounts.lastIndex)]
                val primaryAccName = formatAccountStorageName(chosenPrimaryAcc)

                val resolvedFromAcc: String
                val resolvedToAcc: String
                if (actionCode == "inc") {
                    resolvedFromAcc = ""
                    resolvedToAcc = primaryAccName
                } else {
                    resolvedFromAcc = primaryAccName
                    val chosenToPos = toAccountSpinner.selectedItemPosition
                    resolvedToAcc = if (chosenToPos in 1..accounts.size) {
                        formatAccountStorageName(accounts[chosenToPos - 1])
                    } else {
                        toAccDirectEdit.text.toString().trim()
                    }
                }

                val chosenCyclePos = cycleSpinner.selectedItemPosition
                val cycleCode = when (chosenCyclePos) {
                    0 -> "DAILY"
                    2 -> "YEARLY"
                    else -> "MONTHLY"
                }
                val chosenDay = when (chosenCyclePos) {
                    0 -> 1
                    2 -> if (yearDaySpinner.selectedItemPosition == 30) 0 else (yearDaySpinner.selectedItemPosition + 1)
                    else -> if (monthlyDaySpinner.selectedItemPosition == 30) 0 else (monthlyDaySpinner.selectedItemPosition + 1)
                }
                val chosenMonth = (yearMonthSpinner.selectedItemPosition + 1).coerceIn(1, 12)
                val chosenHour = hourSpinner.selectedItemPosition.coerceIn(0, 23)
                val chosenMin = minuteSpinner.selectedItemPosition.coerceIn(0, 59)

                val item = FixedExpenseItem(
                    id = existing?.id ?: "",
                    title = title,
                    startDay = chosenDay,
                    endDay = chosenDay,
                    amount = amt.coerceAtLeast(0L),
                    keyword = encodedKw,
                    actionType = actionCode,
                    category = selectedCat,
                    merchant = merchantEdit.text.toString().trim(),
                    fromAccount = resolvedFromAcc,
                    toAccount = resolvedToAcc,
                    excludeWords = encodedExcl,
                    amountMode = amountModeCode
                )
                val savedId = if (existing == null) {
                    val beforeIds = LedgerStorage.getFixedExpenses(this).map { it.id }.toSet()
                    LedgerStorage.addFixedExpense(this, item)
                    val afterList = LedgerStorage.getFixedExpenses(this)
                    afterList.firstOrNull { !beforeIds.contains(it.id) }?.id
                        ?: afterList.lastOrNull()?.id.orEmpty()
                } else {
                    LedgerStorage.updateFixedExpense(this, item)
                    existing.id
                }

                if (savedId.isNotEmpty()) {
                    FixedRuleMetaStore.saveMeta(
                        this,
                        savedId,
                        FixedRuleMeta(
                            enabled = isRuleEnabled,
                            cycle = cycleCode,
                            payMonth = chosenMonth,
                            payHour = chosenHour,
                            payMinute = chosenMin
                        )
                    )
                    GyejwaScreen.setLinkedAccountId(this, savedId, chosenPrimaryAcc.id)
                }

                val fixedApplied = if (isRuleEnabled) applyFixedRulesToExistingRecords() else 0
                dlg.dismiss()
                refreshUI()
                val extraMsg = if (fixedApplied > 0) " (기존 내역 ${fixedApplied}건 $selectedCat 반영)" else ""
                Toast.makeText(this, "\"$title\" 규칙이 저장되었습니다.$extraMsg", Toast.LENGTH_LONG).show()
            }
        }
        dlg.show()
    }

    // ===== [MainActivity.kt 6/9 끝 · 바로 아래 새 줄에 7/9를 이어서 붙여넣으세요] =====
    // ===== [MainActivity.kt 7/9 시작] =====

    private fun renderSettingsTab(isDark: Boolean, container: LinearLayout) {
        val bgCard = if (isDark) Color.parseColor("#1C1C1E") else Color.WHITE
        val bgPill = if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#E5E5EA")
        val textPrimary = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#111827")
        val textSecondary = if (isDark) Color.parseColor("#98989D") else Color.parseColor("#6B7280")
        val amberColor = Color.parseColor("#F59E0B")
        val greenColor = Color.parseColor("#34D399")
        val accentColor = Color.parseColor("#B93844")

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

        val recordNotifyOn = PaymentNotificationListener.isRecordNotifyEnabled(this)
        val hasPostPerm = PaymentNotificationListener.hasPostNotificationPermission(this)
        val effectiveRecordNotifyOn = recordNotifyOn && hasPostPerm

        val rowRecordPush = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val recordPushTextCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(10)
            }
        }
        recordPushTextCol.addView(TextView(this).apply {
            text = "📩  기록 시 상단 알림 보내기"
            setTextColor(textPrimary)
            textSize = sp(15f)
            setTypeface(null, Typeface.BOLD)
        })
        recordPushTextCol.addView(TextView(this).apply {
            text = when {
                effectiveRecordNotifyOn -> "● 켜짐 · 알림이 장부에 기록될 때마다 상단에 표시"
                recordNotifyOn && !hasPostPerm -> "알림 권한 필요 (스위치를 눌러 권한 허용)"
                else -> "꺼짐 · 기록 시 상단 알림을 보내지 않음"
            }
            setTextColor(
                when {
                    effectiveRecordNotifyOn -> greenColor
                    recordNotifyOn && !hasPostPerm -> amberColor
                    else -> textSecondary
                }
            )
            textSize = sp(12f)
            setPadding(0, dp(3), 0, 0)
        })
        rowRecordPush.addView(recordPushTextCol)
        rowRecordPush.addView(makeToggleSwitch(isDark, effectiveRecordNotifyOn) {
            if (effectiveRecordNotifyOn) {
                PaymentNotificationListener.setRecordNotifyEnabled(this, false)
                refreshUI()
                Toast.makeText(this, "기록 시 상단 알림을 껐습니다.", Toast.LENGTH_SHORT).show()
            } else {
                PaymentNotificationListener.setRecordNotifyEnabled(this, true)
                if (!PaymentNotificationListener.hasPostNotificationPermission(this) &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                ) {
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_POST_NOTIFICATIONS)
                } else {
                    refreshUI()
                    Toast.makeText(this, "기록 시 상단 알림을 켰습니다.", Toast.LENGTH_SHORT).show()
                }
            }
        })
        groupCard.addView(rowRecordPush)

        val testPushRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        testPushRow.addView(TextView(this).apply {
            text = "가계부 상단 알림이 정상적으로 뜨는지 바로 확인합니다."
            setTextColor(textSecondary)
            textSize = sp(11.5f)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(8)
            }
        })
        testPushRow.addView(makePillButton(isDark, "알림 테스트", isActive = effectiveRecordNotifyOn) {
            if (!PaymentNotificationListener.hasPostNotificationPermission(this) &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
            ) {
                PaymentNotificationListener.setRecordNotifyEnabled(this, true)
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_POST_NOTIFICATIONS)
                Toast.makeText(this, "먼저 알림 권한을 허용해 주세요.", Toast.LENGTH_SHORT).show()
                return@makePillButton
            }
            if (!PaymentNotificationListener.isRecordNotifyEnabled(this)) {
                Toast.makeText(this, "먼저 위 스위치를 켜주세요.", Toast.LENGTH_SHORT).show()
                return@makePillButton
            }
            val ok = PaymentNotificationListener.sendTestNotification(this)
            Toast.makeText(
                this,
                if (ok) "테스트 상단 알림을 보냈습니다." else "알림을 보내지 못했습니다. 기기 알림 설정을 확인해 주세요.",
                Toast.LENGTH_SHORT
            ).show()
        })
        groupCard.addView(testPushRow)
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
            setTextColor(if (allowedApps.isNotEmpty()) greenColor else textSecondary)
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
            setTextColor(if (savedEmail.isNotEmpty()) greenColor else textSecondary)
            textSize = sp(12f)
            setPadding(0, dp(3), 0, 0)
        })
        rowEmail.addView(emailTextCol)
        rowEmail.addView(makePillButton(isDark, if (savedEmail.isNotEmpty()) "연동 설정" else "이메일 연결") {
            showEmailConfigDialog()
        })
        groupCard.addView(rowEmail)
        groupCard.addView(makeDivider(isDark))

        groupCard.addView(TextView(this).apply {
            text = "↕  목록 순서 한꺼번에 관리"
            setTextColor(textPrimary)
            textSize = sp(15f)
            setTypeface(null, Typeface.BOLD)
        })
        groupCard.addView(TextView(this).apply {
            text = "필터 우선순위: 단어 규칙 → 템플릿 → 자동이체 (각 목록 위쪽 우선)"
            setTextColor(textSecondary)
            textSize = sp(12f)
            setPadding(0, dp(3), 0, dp(8))
        })

        val orderRow1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
        }
        orderRow1.addView(makePillButton(isDark, "🧩 템플릿") {
            showReorderDialog("templates")
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(5)
            }
        })
        orderRow1.addView(makePillButton(isDark, "🏷️ 단어분류") {
            showReorderDialog("rules")
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(5)
            }
        })
        orderRow1.addView(makePillButton(isDark, "🔁 자동이체") {
            showReorderDialog("fixed")
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        groupCard.addView(orderRow1)

        val orderRow2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        orderRow2.addView(makePillButton(isDark, "🏦 통장") {
            showReorderDialog("accounts")
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(5)
            }
        })
        orderRow2.addView(makePillButton(isDark, "💳 카드") {
            showReorderDialog("cards")
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(5)
            }
        })
        orderRow2.addView(makePillButton(isDark, "📂 카테고리") {
            showReorderDialog("categories")
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        groupCard.addView(orderRow2)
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
            text = "템플릿·자동이체보다 최우선 검사 · 위쪽 규칙부터 적용"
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
        val rulesBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, 0)
        }
        if (rules.isEmpty()) {
            rulesBox.addView(TextView(this).apply {
                text = "등록된 단어 통과·무시 규칙이 없습니다."
                setTextColor(textSecondary)
                textSize = sp(12f)
                setPadding(dp(4), 0, dp(4), dp(8))
            })
        } else {
            rules.forEachIndexed { idx, rule ->
                val badgeLabel = when (rule.action) {
                    "pass" -> "✓ 통과 우선"
                    "ignore", "delete" -> "🚫 무시 우선"
                    "transfer" -> "⇄ 고정지출(통과 우선)"
                    else -> "${NotificationParser.normalizeCategory(rule.category)}(통과 우선)"
                }
                val badgeColor = when (rule.action) {
                    "pass" -> Color.parseColor("#6495ED")
                    "ignore", "delete" -> Color.parseColor("#E56B6F")
                    "transfer" -> Color.parseColor("#A78BFA")
                    else -> greenColor
                }
                val kwDisp = LedgerStorage.formatKeywordGroupsForDisplay(rule.keyword)
                val ignDisp = LedgerStorage.formatKeywordGroupsForDisplay(rule.ignoreKeywords)

                val rCard = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = roundBg(bgPill, 12)
                    setPadding(dp(12), dp(8), dp(10), dp(8))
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
                    text = "#${idx + 1} "
                    setTextColor(accentColor)
                    textSize = sp(11f)
                    setTypeface(null, Typeface.BOLD)
                })
                topLine.addView(TextView(this).apply {
                    text = "[$badgeLabel]"
                    setTextColor(badgeColor)
                    textSize = sp(11f)
                    setTypeface(null, Typeface.BOLD)
                    setPadding(0, 0, dp(6), 0)
                })
                topLine.addView(TextView(this).apply {
                    text = if (kwDisp.isNotBlank()) "포함: $kwDisp" else "무시 전용 규칙"
                    setTextColor(textPrimary)
                    textSize = sp(13f)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                if (rules.size > 1) {
                    topLine.addView(makeSmallOrderBtn(isDark, "▲", idx > 0) {
                        if (LedgerStorage.moveAutoRule(this@MainActivity, rule.id, -1)) {
                            refreshUI()
                        }
                    }.apply {
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { rightMargin = dp(3) }
                    })
                    topLine.addView(makeSmallOrderBtn(isDark, "▼", idx < rules.lastIndex) {
                        if (LedgerStorage.moveAutoRule(this@MainActivity, rule.id, 1)) {
                            refreshUI()
                        }
                    }.apply {
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { rightMargin = dp(4) }
                    })
                }
                topLine.addView(TextView(this).apply {
                    text = "삭제"
                    setTextColor(textSecondary)
                    textSize = sp(11f)
                    setPadding(dp(6), dp(2), dp(2), dp(2))
                    setOnClickListener {
                        LedgerStorage.removeAutoRule(this@MainActivity, rule.id)
                        refreshUI()
                    }
                })
                rCard.addView(topLine)

                if (ignDisp.isNotBlank()) {
                    rCard.addView(TextView(this).apply {
                        text = "무시: $ignDisp"
                        setTextColor(Color.parseColor("#E56B6F"))
                        textSize = sp(11.5f)
                        setPadding(0, dp(3), 0, 0)
                    })
                }

                rulesBox.addView(rCard)
            }
        }

        val applyRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        applyRow.addView(makePillButton(isDark, "바뀐 규칙 적용 (보류·무시함 + 기존 내역)") {
            val (promoted, ignored) = LedgerStorage.reprocessUnmatchedAlerts(this)
            val restoredFromIgnored = reprocessIgnoredAlerts()
            val deletedIgnored = deleteIgnoredExistingRecords()
            val tplUpdated = applyTemplatesToExistingRecords()
            val fixedUpdated = applyFixedRulesToExistingRecords()
            val existingChanged = applyAndModeRulesToExistingRecords()
            refreshUI()
            Toast.makeText(
                this,
                "보류함 기록 ${promoted}건 / 무시복구 ${restoredFromIgnored}건 / 무시이동 ${ignored}건 / 무시삭제 ${deletedIgnored}건 / 양식 반영 ${tplUpdated}건 / 분류 ${existingChanged + fixedUpdated}건",
                Toast.LENGTH_LONG
            ).show()
        })

        rulesBox.addView(applyRow)
        groupCard.addView(rulesBox)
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
                "눌러서 접기 · 10건씩 페이지로 보기 (눌러서 기록/무시 처리)"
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
                unmatchedPage = 0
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
                val pageSize = 10
                val totalPages = ((unmatchedAlerts.size + pageSize - 1) / pageSize).coerceAtLeast(1)
                unmatchedPage = unmatchedPage.coerceIn(0, totalPages - 1)
                val pageAlerts = unmatchedAlerts.drop(unmatchedPage * pageSize).take(pageSize)

                for (alert in pageAlerts) {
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

                if (totalPages > 1) {
                    unmatchedBox.addView(
                        makePaginationBar(
                            isDark = isDark,
                            currentPage = unmatchedPage,
                            totalPages = totalPages,
                            onPrev = {
                                unmatchedPage -= 1
                                refreshUI()
                            },
                            onNext = {
                                unmatchedPage += 1
                                refreshUI()
                            }
                        )
                    )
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
                "눌러서 접기 · 10건씩 페이지로 보기 (눌러서 기록/삭제)"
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
                ignoredPage = 0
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
                val pageSize = 10
                val totalPages = ((ignoredAlerts.size + pageSize - 1) / pageSize).coerceAtLeast(1)
                ignoredPage = ignoredPage.coerceIn(0, totalPages - 1)
                val pageIgnored = ignoredAlerts.drop(ignoredPage * pageSize).take(pageSize)

                for (ign in pageIgnored) {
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

                if (totalPages > 1) {
                    ignoredBox.addView(
                        makePaginationBar(
                            isDark = isDark,
                            currentPage = ignoredPage,
                            totalPages = totalPages,
                            onPrev = {
                                ignoredPage -= 1
                                refreshUI()
                            },
                            onNext = {
                                ignoredPage += 1
                                refreshUI()
                            }
                        )
                    )
                }
            }
            groupCard.addView(ignoredBox)
        }
        groupCard.addView(makeDivider(isDark))

        val templates = LedgerStorage.getParserTemplates(this)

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
            text = "위쪽 규칙부터 우선 적용 · 구체적인 규칙을 위로 올려주세요"
            setTextColor(textSecondary)
            textSize = sp(12f)
            setPadding(0, dp(3), 0, 0)
        })
        tplHeaderRow.addView(tplTitleCol)
        groupCard.addView(tplHeaderRow)

        val tplActionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        if (templates.size > 1) {
            tplActionRow.addView(makePillButton(isDark, "↕ 순서 변경") {
                showReorderDialog("templates")
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = dp(6) }
            })
        }
        tplActionRow.addView(makePillButton(isDark, "가져오기") {
            showImportTemplateDialog()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(6) }
        })
        tplActionRow.addView(makePillButton(isDark, "+ 규칙 추가", isActive = true) {
            captureScrollPositions()
            YangsikDialog.show(this, null) { refreshUI() }
        })
        groupCard.addView(tplActionRow)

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
            templates.forEachIndexed { idx, tpl ->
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
                    else -> greenColor
                }

                val tCard = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = roundBg(bgPill, 12)
                    setPadding(dp(12), dp(9), dp(10), dp(9))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(6) }
                    setOnClickListener {
                        captureScrollPositions()
                        YangsikDialog.show(this@MainActivity, tpl) { refreshUI() }
                    }
                }

                val topLine = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                topLine.addView(TextView(this).apply {
                    text = "#${idx + 1} "
                    setTextColor(accentColor)
                    textSize = sp(12f)
                    setTypeface(null, Typeface.BOLD)
                })
                topLine.addView(TextView(this).apply {
                    text = tpl.name
                    setTextColor(textPrimary)
                    textSize = sp(13.5f)
                    setTypeface(null, Typeface.BOLD)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        rightMargin = dp(6)
                    }
                })
                if (tpl.isPendingPayment) {
                    topLine.addView(TextView(this).apply {
                        text = "⏳납부예정 · "
                        setTextColor(amberColor)
                        textSize = sp(11f)
                        setTypeface(null, Typeface.BOLD)
                    })
                }
                topLine.addView(TextView(this).apply {
                    text = "$typeBadge · ${NotificationParser.normalizeCategory(tpl.category)}"
                    setTextColor(typeBadgeColor)
                    textSize = sp(11f)
                    setTypeface(null, Typeface.BOLD)
                    setPadding(0, 0, dp(4), 0)
                })
                if (templates.size > 1) {
                    topLine.addView(makeSmallOrderBtn(isDark, "▲", idx > 0) {
                        if (LedgerStorage.moveParserTemplate(this@MainActivity, tpl.id, -1)) {
                            refreshUI()
                        }
                    }.apply {
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { rightMargin = dp(3) }
                    })
                    topLine.addView(makeSmallOrderBtn(isDark, "▼", idx < templates.lastIndex) {
                        if (LedgerStorage.moveParserTemplate(this@MainActivity, tpl.id, 1)) {
                            refreshUI()
                        }
                    })
                }
                tCard.addView(topLine)

                tCard.addView(TextView(this).apply {
                    val incDisp = LedgerStorage.formatKeywordGroupsForDisplay(tpl.includeWords)
                    val exclDisp = LedgerStorage.formatExcludeRulesForDisplay(tpl.excludeWords)
                    val itemExclDisp = LedgerStorage.formatExcludeRulesForDisplay(tpl.itemExcludeWords)
                    val exclPart = if (exclDisp.isNotBlank()) " / 제외: $exclDisp" else ""
                    val itemExclPart = if (itemExclDisp.isNotBlank()) " / 분류제외: $itemExclDisp" else ""
                    text = "포함: $incDisp$exclPart$itemExclPart"
                    setTextColor(textSecondary)
                    textSize = sp(11f)
                    setPadding(0, dp(3), 0, 0)
                })

                tCard.addView(TextView(this).apply {
                    val endMarkDesc = if (tpl.multiItemBlockEnd.isNotEmpty()) "끝기준:${tpl.multiItemBlockEnd}" else "끝까지 탐색"
                    val exItemDesc = if (tpl.excludeExtractedItems) "품목조각 정밀삭제" else "원문유지"
                    val tmUpper = tpl.timeMode.trim().uppercase(Locale.KOREA)
                    val timeDesc = if (tmUpper == "RECEIPT_TIME" || tmUpper == "AUTO" || tmUpper == "NONE") "시간:수신시각" else "시간:$tmUpper"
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

    // ===== [MainActivity.kt 7/9 끝 · 바로 아래 새 줄에 8/9를 이어서 붙여넣으세요] =====
    // ===== [MainActivity.kt 8/9 시작] =====

    private fun showUnmatchedAlertActionDialog(alert: UnmatchedAlertItem) {
        captureScrollPositions()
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
                customTimestamp = effectiveTs,
                title = parsed.title,
                paymentMethod = parsed.paymentMethod,
                isPending = parsed.isPending,
                matchedTemplateId = parsed.matchedTemplateId,
                matchedTemplateName = parsed.matchedTemplateName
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
        captureScrollPositions()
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
                customTimestamp = effectiveTs,
                title = parsed.title,
                paymentMethod = parsed.paymentMethod,
                isPending = parsed.isPending,
                matchedTemplateId = parsed.matchedTemplateId,
                matchedTemplateName = parsed.matchedTemplateName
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
        captureScrollPositions()
        val isDark = LedgerStorage.isDarkMode(this)
        val labelColor = if (isDark) Color.parseColor("#E5E7EB") else Color.parseColor("#374151")
        val orderedCats = LedgerStorage.getCategories(this)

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
            "⇄ 이체 / 자동이체 (통과 우선 · 고정 지출로 자동 분류 및 기록)",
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

        val includeController = YangsikDialog.buildKeywordGroupsEditor(
            context = this,
            isDark = isDark,
            parent = box,
            title = "통과 / 분류할 포함 단어 (쉼표·띄어쓰기 그대로 인식)",
            groupPrefix = "포함 그룹",
            initialRaw = existing?.keyword.orEmpty(),
            wordHint = "예: 쿠팡 (같은 그룹 단어 추가 = 모두 포함)",
            titleColor = labelColor
        )

        val ignoreController = YangsikDialog.buildKeywordGroupsEditor(
            context = this,
            isDark = isDark,
            parent = box,
            title = "무시할 단어 (쉼표·띄어쓰기 그대로 인식)",
            groupPrefix = "무시 그룹",
            initialRaw = existing?.ignoreKeywords.orEmpty(),
            wordHint = "예: 결제예정, 광고",
            titleColor = Color.parseColor("#E56B6F")
        )

        val catLabel = TextView(this).apply {
            text = "지정할 카테고리"
            textSize = sp(12f)
            setTextColor(labelColor)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(12), 0, dp(4))
        }
        val initRuleCat = NotificationParser.normalizeCategory(existing?.category ?: "기타")
        val catIdx = orderedCats.indexOf(initRuleCat).coerceAtLeast(0)
        val catSpinner = makeThemedSpinner(isDark, orderedCats, catIdx)
        box.addView(catLabel)
        box.addView(catSpinner)

        val initShowCat = (initActionIdx == 3)
        catLabel.visibility = if (initShowCat) View.VISIBLE else View.GONE
        catSpinner.visibility = if (initShowCat) View.VISIBLE else View.GONE

        actionSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val showCat = (position == 3)
                catLabel.visibility = if (showCat) View.VISIBLE else View.GONE
                catSpinner.visibility = if (showCat) View.VISIBLE else View.GONE
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        scroll.addView(box)

        val dlg = AlertDialog.Builder(this, getDialogTheme(isDark))
            .setTitle(if (existing == null) "단어 통과·무시 규칙 추가" else "단어 통과·무시 규칙 수정")
            .setView(scroll)
            .setPositiveButton("규칙 저장", null)
            .setNegativeButton("취소", null)
            .create()

        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (!includeController.hasAny() && !ignoreController.hasAny()) {
                    Toast.makeText(this, "포함 단어 또는 무시 단어를 하나 이상 입력해 주세요.", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val kw = includeController.encode()
                val ign = ignoreController.encode()
                val action = actionCodes.getOrElse(actionSpinner.selectedItemPosition) { "pass" }
                val targetCat = if (action == "transfer") "고정 지출" else NotificationParser.normalizeCategory(catSpinner.selectedItem.toString())

                if (existing == null) {
                    LedgerStorage.addAutoRule(this, kw, ign, action, targetCat)
                } else {
                    LedgerStorage.updateAutoRule(this, existing.id, kw, ign, action, targetCat)
                }
                dlg.dismiss()
                refreshUI()
                Toast.makeText(this, "규칙이 저장되었습니다. '바뀐 규칙 적용'을 누르면 즉시 반영됩니다.", Toast.LENGTH_SHORT).show()
            }
        }
        dlg.show()
    }

    private fun normalizeExtractionOrderCodes(rawOrder: String): List<String> {
        if (rawOrder.isBlank()) return NotificationParser.DEFAULT_EXTRACTION_ORDER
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
            "TITLE" to "TITLE",
            "제목" to "TITLE",
            "MERCHANT" to "MERCHANT",
            "결제처" to "MERCHANT",
            "FROM_ACCOUNT" to "FROM_ACCOUNT",
            "보낸곳" to "FROM_ACCOUNT",
            "보낸곳(통장)" to "FROM_ACCOUNT",
            "출금통장" to "FROM_ACCOUNT",
            "출금" to "FROM_ACCOUNT",
            "PAYMENT_METHOD" to "PAYMENT_METHOD",
            "결제수단" to "PAYMENT_METHOD",
            "결제수단(카드)" to "PAYMENT_METHOD",
            "카드" to "PAYMENT_METHOD",
            "TO_ACCOUNT" to "TO_ACCOUNT",
            "받는곳" to "TO_ACCOUNT",
            "받는곳(통장)" to "TO_ACCOUNT",
            "입금계좌" to "TO_ACCOUNT",
            "입금" to "TO_ACCOUNT"
        )
        return rawOrder.split(",", "\n", "|")
            .mapNotNull { token ->
                val clean = token.trim()
                reverseMap[clean] ?: reverseMap[clean.uppercase(Locale.KOREA)]
            }
            .distinct()
    }

    private fun orderCodesToKorean(rawOrder: String): String {
        val map = mapOf(
            "ITEMS" to "세부품목",
            "ITEM_QUANTITY" to "세부품목수량",
            "ITEM_AMOUNT" to "세부품목가격",
            "AMOUNT" to "총금액",
            "QUANTITY" to "총수량",
            "TIME" to "알림시간",
            "TITLE" to "제목",
            "MERCHANT" to "결제처",
            "FROM_ACCOUNT" to "보낸곳(통장)",
            "PAYMENT_METHOD" to "결제수단(카드)",
            "TO_ACCOUNT" to "받는곳(통장)"
        )
        return normalizeExtractionOrderCodes(rawOrder)
            .map { map[it] ?: it }
            .joinToString(", ")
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
        compact: Boolean,
        totalPending: Long = 0L,
        pendingCount: Int = 0
    ): LinearLayout {
        val nf = NumberFormat.getNumberInstance(Locale.KOREA)
        val amberColor = Color.parseColor("#F59E0B")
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

            if (totalPending > 0L && pendingCount > 0) {
                addView(TextView(this@MainActivity).apply {
                    text = "⏳ 납부 예정 ${nf.format(totalPending)}원 (${pendingCount}건)"
                    setTextColor(amberColor)
                    textSize = sp(if (compact) 11f else 12.5f)
                    setTypeface(null, Typeface.BOLD)
                    gravity = Gravity.CENTER
                    setPadding(0, dp(6), 0, 0)
                })
            }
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
        compact: Boolean,
        recordBalanceMap: Map<String, List<RecordAccountBalance>> = emptyMap()
    ) {
        val sortedRecords = records.sortedByDescending { getRecordTimestamp(it) }
        val amberColor = Color.parseColor("#F59E0B")
        val tplAccentColor = Color.parseColor("#2DD4BF")
        val templates = LedgerStorage.getParserTemplates(this)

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
            val recId = obj.optString("id", "").trim()
            val type = obj.optString("type", "exp")
            val merchant = obj.optString("merchant", obj.optString("desc", ""))
            val amount = obj.optLong("amount", 0L)
            val date = obj.optString("date", "")
            val imagePath = obj.optString("imagePath", "")
            val isAuto = obj.optBoolean("auto", false)
            val isPending = obj.optBoolean("isPending", false)
            val tplInfo = resolveRecordTemplateInfo(obj, templates)

            val subItems = parseSubItems(obj)
            val categorySummary = formatCardCategorySummary(subItems)
            val flowText = formatPaymentFlowText(obj)
            val totalSubQty = subItems.sumOf { it.qty.coerceAtLeast(1) }
            val subCountText = "세부 품목 ${subItems.size}종 (총 ${totalSubQty}개)"

            val sign = when (type) {
                "inc" -> "+"
                "trn" -> "⇄ "
                else -> "-"
            }
            val entryColor = when {
                isPending && type != "inc" -> amberColor
                type == "inc" -> incColor
                type == "trn" -> trnColor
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
                if (isPending && type != "inc") append("[⏳납부예정] ")
                append("[$categorySummary]")
                append(" · $subCountText")
                if (isAuto) append(" · 자동")
                if (imagePath.isNotEmpty() && File(imagePath).exists()) append(" · 첨부")
            }
            leftCol.addView(TextView(this).apply {
                text = metaLine
                setTextColor(if (isPending && type != "inc") amberColor else textSecondary)
                textSize = sp(10.5f)
                setTypeface(null, Typeface.BOLD)
            })

            val recTitle = obj.optString("title", "").trim()
            val displayHeadline = recTitle.ifEmpty { merchant }.ifEmpty { subItems.firstOrNull()?.name.orEmpty() }
            leftCol.addView(TextView(this).apply {
                text = displayHeadline.ifEmpty { "(제목 없음)" }
                setTextColor(entryColor)
                textSize = sp(if (compact) 14f else 15.5f)
                setTypeface(null, Typeface.BOLD)
                setPadding(0, dp(2), 0, dp(2))
            })

            val subLine = buildString {
                append(date)
                if (recTitle.isNotEmpty() && merchant.isNotEmpty() && merchant != recTitle && !flowText.contains(merchant)) {
                    append(" · $merchant")
                }
                if (flowText.isNotEmpty()) {
                    append(" · $flowText")
                }
            }

            leftCol.addView(TextView(this).apply {
                text = subLine
                setTextColor(textSecondary)
                textSize = sp(11f)
            })

            if (tplInfo != null) {
                leftCol.addView(TextView(this).apply {
                    text = "🧩 템플릿: ${tplInfo.displayName}"
                    setTextColor(if (tplInfo.isDeleted) textSecondary else tplAccentColor)
                    textSize = sp(if (compact) 10f else 11f)
                    setTypeface(null, Typeface.BOLD)
                    setPadding(0, dp(2), 0, 0)
                })
            }

            val balList = recordBalanceMap[recId].orEmpty()
            if (balList.isNotEmpty()) {
                val balLine = balList.joinToString(" · ") { b ->
                    val preTag = if (b.isBeforeBase) " (기준 이전)" else ""
                    "${b.accountName} 잔액 ${nf.format(b.balanceAfter)}원$preTag"
                }
                leftCol.addView(TextView(this).apply {
                    text = balLine
                    setTextColor(if (balList.all { it.isBeforeBase }) textSecondary else trnColor)
                    textSize = sp(if (compact) 10.5f else 11.5f)
                    setTypeface(null, Typeface.BOLD)
                    setPadding(0, dp(3), 0, 0)
                })
            } else if (isPending && type != "inc") {
                leftCol.addView(TextView(this).apply {
                    text = "통장 잔액 미차감 (납부 예정)"
                    setTextColor(amberColor)
                    textSize = sp(if (compact) 10f else 11f)
                    setTypeface(null, Typeface.BOLD)
                    setPadding(0, dp(3), 0, 0)
                })
            }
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
                isSingleLine = true
                maxLines = 1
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

    // 대표 카테고리 제거 (방식 A): 모든 수동 내역도 세부 품목 단위로 카테고리 설정
    private fun showManualAddDialog() {
        captureScrollPositions()
        val isDark = LedgerStorage.isDarkMode(this)
        val labelColor = if (isDark) Color.parseColor("#E5E7EB") else Color.parseColor("#374151")
        val cardBg = if (isDark) Color.parseColor("#252528") else Color.parseColor("#F3F4F6")
        val accounts = LedgerStorage.getAccounts(this)
        val cards = LedgerStorage.getCards(this)
        val orderedCats = LedgerStorage.getCategories(this)
        val nf = NumberFormat.getNumberInstance(Locale.KOREA)

        var selectedTimestamp = System.currentTimeMillis()
        var selectedDateStr = SimpleDateFormat("MM/dd HH:mm", Locale.KOREA).format(Date(selectedTimestamp))
        var isPendingManual = false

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

        val typeSpinner = makeThemedSpinner(isDark, listOf("- (지출)", "+ (수입)", "⇄ (이체)"), 0).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
        }
        container.addView(typeSpinner)

        val pendingBtn = TextView(this).apply {
            textSize = sp(12f)
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(2)
                bottomMargin = dp(6)
            }
        }
        fun refreshManualPendingBtn() {
            if (isPendingManual) {
                pendingBtn.text = "✓ ⏳ 납부 예정으로 기록 (통장 잔액 미차감)"
                pendingBtn.setTextColor(Color.WHITE)
                pendingBtn.background = roundBg(Color.parseColor("#D97706"), 10)
            } else {
                pendingBtn.text = "일반 확정 내역 (눌러서 납부 예정 전환)"
                pendingBtn.setTextColor(labelColor)
                pendingBtn.background = roundBg(
                    if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#E5E5EA"),
                    10
                )
            }
        }
        refreshManualPendingBtn()
        pendingBtn.setOnClickListener {
            isPendingManual = !isPendingManual
            refreshManualPendingBtn()
        }
        container.addView(pendingBtn)

        fun makeInput(label: String, hintStr: String, isNumber: Boolean = false): EditText {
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
                styleDialogEditText(this, isDark)
            }
            container.addView(edit)
            return edit
        }

        val merchantInput = makeInput("제목 / 결제처", "예: 쿠팡, Google Play, 농협 → 토뱅이정현")

        container.addView(TextView(this).apply {
            text = "보낸 곳 (출금 통장 · 선택)"
            textSize = sp(12f)
            setTextColor(labelColor)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(6), 0, dp(3))
        })
        val fromLabels = listOf("직접 입력 / 없음") + accounts.map { acc ->
            if (acc.institution.isNotBlank()) "${acc.name} (${acc.institution})" else acc.name
        }
        val fromAccSpinner = makeThemedSpinner(isDark, fromLabels, 0).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(4) }
        }
        container.addView(fromAccSpinner)
        val fromInput = EditText(this).apply {
            hint = "직접 입력 (예: 토스 일반)"
            textSize = sp(14f)
            styleDialogEditText(this, isDark)
        }
        container.addView(fromInput)
        fromAccSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                fromInput.visibility = if (position == 0) View.VISIBLE else View.GONE
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        container.addView(TextView(this).apply {
            text = "결제수단 (카드 · 선택)"
            textSize = sp(12f)
            setTextColor(labelColor)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(6), 0, dp(3))
        })
        val cardLabels = listOf("직접 입력 / 없음") + cards.map { c ->
            if (c.issuer.isNotBlank()) "${c.name} (${c.issuer})" else c.name
        }
        val cardSpinner = makeThemedSpinner(isDark, cardLabels, 0).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(4) }
        }
        container.addView(cardSpinner)
        val payMethodInput = EditText(this).apply {
            hint = "직접 입력 (예: 국민 신용카드)"
            textSize = sp(14f)
            styleDialogEditText(this, isDark)
        }
        container.addView(payMethodInput)
        cardSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                payMethodInput.visibility = if (position == 0) View.VISIBLE else View.GONE
                if (position in 1..cards.size) {
                    val chosenCard = cards[position - 1]
                    if (chosenCard.cardType == "credit" && !isPendingManual) {
                        isPendingManual = true
                        refreshManualPendingBtn()
                    }
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        val toInput = makeInput("받는 곳 / 입금 계좌 (선택)", "예: 쿠팡 또는 토뱅이정현")
        val amountInput = makeInput("총 결제 금액 (원)", "숫자만 입력", isNumber = true)

        container.addView(TextView(this).apply {
            text = "세부 품목 및 카테고리 (단일 결제면 품목명·금액 비워도 자동 채움)"
            textSize = sp(12f)
            setTextColor(labelColor)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(10), 0, dp(6))
        })

        val manualSubItems = mutableListOf(SubItemDraft("", 1, 0L, orderedCats.firstOrNull() ?: "기타"))
        val manualSubHost = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        container.addView(manualSubHost)
        val manualItemInputs = mutableListOf<DetailedItemInput>()

        fun syncManualSubDrafts() {
            for (i in manualSubItems.indices) {
                if (i < manualItemInputs.size) {
                    val inp = manualItemInputs[i]
                    manualSubItems[i].name = inp.nameEdit.text.toString()
                    manualSubItems[i].qty = inp.qtyEdit.text.toString().trim().toIntOrNull()?.coerceAtLeast(1) ?: 1
                    manualSubItems[i].category = NotificationParser.normalizeCategory(inp.catSpinner.selectedItem.toString())
                    manualSubItems[i].amount = inp.amtEdit.text.toString().trim().toLongOrNull() ?: 0L
                }
            }
        }

        fun rebuildManualSubViews() {
            manualSubHost.removeAllViews()
            manualItemInputs.clear()
            manualSubItems.forEachIndexed { idx, draft ->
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
                if (manualSubItems.size > 1) {
                    topRow.addView(TextView(this).apply {
                        text = "삭제"
                        textSize = sp(11.5f)
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(Color.parseColor("#E56B6F"))
                        setPadding(dp(8), dp(2), dp(2), dp(2))
                        setOnClickListener {
                            syncManualSubDrafts()
                            manualSubItems.removeAt(idx)
                            rebuildManualSubViews()
                        }
                    })
                }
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
                    hint = if (manualSubItems.size == 1) "품목명 (비우면 제목 사용)" else "품목명"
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
                val sCatIdx = orderedCats.indexOf(NotificationParser.normalizeCategory(draft.category)).coerceAtLeast(0)
                val sCatSp = makeThemedSpinner(isDark, orderedCats, sCatIdx).apply {
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        rightMargin = dp(6)
                    }
                }
                val itemAmtEd = EditText(this).apply {
                    setText(if (draft.amount > 0L) draft.amount.toString() else "")
                    hint = if (manualSubItems.size == 1) "금액 (비우면 총액 사용)" else "금액(원)"
                    textSize = sp(13f)
                    inputType = InputType.TYPE_CLASS_NUMBER
                    styleDialogEditText(this, isDark)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                catAmtRow.addView(sCatSp)
                catAmtRow.addView(itemAmtEd)
                itemBox.addView(catAmtRow)

                manualSubHost.addView(itemBox)
                manualItemInputs.add(DetailedItemInput(nameEd, qtyEd, sCatSp, itemAmtEd))
            }
        }
        rebuildManualSubViews()

        container.addView(makePillButton(isDark, "+ 세부 품목 추가", isActive = true) {
            syncManualSubDrafts()
            val lastCat = manualSubItems.lastOrNull()?.category ?: (orderedCats.firstOrNull() ?: "기타")
            manualSubItems.add(SubItemDraft("", 1, 0L, lastCat))
            rebuildManualSubViews()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
        })

        container.addView(makePillButton(isDark, "세부 품목 합계로 총액 맞추기") {
            syncManualSubDrafts()
            val sum = manualSubItems.sumOf { it.amount }
            if (sum > 0L) {
                amountInput.setText(sum.toString())
                Toast.makeText(this, "총 결제 금액이 ${nf.format(sum)}원으로 반영되었습니다.", Toast.LENGTH_SHORT).show()
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        })

        scroll.addView(container)

        AlertDialog.Builder(this, getDialogTheme(isDark))
            .setTitle("1회 결제 내역 추가")
            .setView(scroll)
            .setPositiveButton("저장") { _, _ ->
                syncManualSubDrafts()
                val rawMerchant = merchantInput.text.toString().trim()
                val chosenCardObj = if (cardSpinner.selectedItemPosition in 1..cards.size) {
                    cards[cardSpinner.selectedItemPosition - 1]
                } else {
                    null
                }
                val payMethod = chosenCardObj?.name ?: payMethodInput.text.toString().trim()

                var fromAcc = if (fromAccSpinner.selectedItemPosition in 1..accounts.size) {
                    val acc = accounts[fromAccSpinner.selectedItemPosition - 1]
                    if (acc.institution.isNotBlank() && !acc.name.contains(acc.institution)) "${acc.name} (${acc.institution})" else acc.name
                } else {
                    fromInput.text.toString().trim()
                }
                if (fromAcc.isEmpty() && chosenCardObj != null && chosenCardObj.linkedAccountId.isNotBlank()) {
                    val linkedAcc = accounts.firstOrNull { it.id == chosenCardObj.linkedAccountId }
                    if (linkedAcc != null) {
                        fromAcc = if (linkedAcc.institution.isNotBlank() && !linkedAcc.name.contains(linkedAcc.institution)) {
                            "${linkedAcc.name} (${linkedAcc.institution})"
                        } else {
                            linkedAcc.name
                        }
                    }
                }

                val toAcc = toInput.text.toString().trim()
                val merchant = rawMerchant.ifEmpty {
                    if (fromAcc.isNotEmpty() || toAcc.isNotEmpty()) "${fromAcc.ifEmpty { "출금" }} → ${toAcc.ifEmpty { "입금" }}" else ""
                }
                val subSum = manualSubItems.sumOf { it.amount }
                val amt = amountInput.text.toString().trim().toLongOrNull() ?: subSum
                if (merchant.isNotEmpty() && amt > 0L) {
                    val type = when (typeSpinner.selectedItemPosition) {
                        1 -> "inc"
                        2 -> "trn"
                        else -> "exp"
                    }

                    val finalSubItems = if (manualSubItems.size == 1) {
                        val only = manualSubItems[0]
                        listOf(
                            SubItemDraft(
                                name = only.name.trim().ifEmpty { merchant },
                                qty = only.qty.coerceAtLeast(1),
                                amount = if (only.amount > 0L) only.amount else amt,
                                category = NotificationParser.normalizeCategory(only.category)
                            )
                        )
                    } else {
                        manualSubItems
                            .filter { it.name.trim().isNotEmpty() || it.amount > 0L }
                            .mapIndexed { idx, d ->
                                SubItemDraft(
                                    name = d.name.trim().ifEmpty { "세부 품목 ${idx + 1}" },
                                    qty = d.qty.coerceAtLeast(1),
                                    amount = d.amount.coerceAtLeast(0L),
                                    category = NotificationParser.normalizeCategory(d.category)
                                )
                            }
                            .ifEmpty {
                                listOf(SubItemDraft(merchant, 1, amt, manualSubItems.first().category))
                            }
                    }

                    val derivedCat = formatCardCategorySummary(finalSubItems)
                    val totalQty = "${finalSubItems.sumOf { it.qty }}개"

                    LedgerStorage.addManualRecordWithDate(
                        context = this,
                        type = type,
                        category = derivedCat,
                        merchant = merchant,
                        fromAccount = fromAcc,
                        toAccount = toAcc,
                        item = formatSubItemsSummary(finalSubItems),
                        quantity = totalQty,
                        amount = amt,
                        dateStr = selectedDateStr,
                        timestamp = selectedTimestamp,
                        title = rawMerchant,
                        paymentMethod = payMethod,
                        isPending = isPendingManual && type != "inc",
                        itemsJson = serializeSubItems(finalSubItems)
                    )
                    refreshUI()
                } else {
                    Toast.makeText(this, "제목(또는 계좌)과 금액을 입력해 주세요.", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("취소", null)
            .show()
    }

    // ===== [MainActivity.kt 8/9 끝 · 바로 아래 새 줄에 9/9를 이어서 붙여넣으세요] =====
    // ===== [MainActivity.kt 9/9 시작 · 마지막 조각] =====

    private fun showEmailConfigDialog() {
        captureScrollPositions()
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

    // 대표 카테고리 완전 제거 (방식 A): 세부 품목 카테고리만 표시·편집
    private fun showEditDialog(recordObj: JSONObject) {
        captureScrollPositions()
        val isDark = LedgerStorage.isDarkMode(this)
        val labelColor = if (isDark) Color.parseColor("#E5E7EB") else Color.parseColor("#374151")
        val secColor = if (isDark) Color.parseColor("#98989D") else Color.parseColor("#6B7280")
        val cardBg = if (isDark) Color.parseColor("#252528") else Color.parseColor("#F3F4F6")
        val tplAccentColor = Color.parseColor("#2DD4BF")
        val amberColor = Color.parseColor("#F59E0B")
        val nf = NumberFormat.getNumberInstance(Locale.KOREA)
        val orderedCats = LedgerStorage.getCategories(this)

        val recordId = recordObj.optString("id", "")
        val oldType = recordObj.optString("type", "exp")
        val oldMerchant = recordObj.optString("merchant", recordObj.optString("desc", ""))
        val oldFrom = recordObj.optString("fromAccount", "")
        val oldPayMethod = recordObj.optString("paymentMethod", "")
        val oldTo = recordObj.optString("toAccount", "")
        val oldAmt = recordObj.optLong("amount", 0L)
        val oldRaw = recordObj.optString("raw", "")
        val oldIsPending = recordObj.optBoolean("isPending", false)
        var editedIsPending = oldIsPending
        var editedDateStr = recordObj.optString("date", "")
        var editedTimestamp = getRecordTimestamp(recordObj).let { if (it > 0L) it else System.currentTimeMillis() }
        pendingImagePath = recordObj.optString("imagePath", "")

        val allTemplates = LedgerStorage.getParserTemplates(this)
        val tplInfo = resolveRecordTemplateInfo(recordObj, allTemplates)
        val overlappingTpls = if (oldRaw.isNotBlank()) {
            NotificationParser.findAllMatchingTemplates(allTemplates, oldRaw)
        } else {
            emptyList()
        }
        val subItems = parseSubItems(recordObj).toMutableList()
        var editDialogRef: AlertDialog? = null

        val scroll = ScrollView(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(10))
        }

        val tplBanner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg(cardBg, 12)
            setPadding(dp(12), dp(9), dp(10), dp(9))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }

        val tplTopRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val tplTextCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(8)
            }
        }
        tplTextCol.addView(TextView(this).apply {
            text = "🧩 적용된 양식 규칙 (템플릿)"
            textSize = sp(11f)
            setTextColor(secColor)
            setTypeface(null, Typeface.BOLD)
        })
        tplTextCol.addView(TextView(this).apply {
            text = when {
                tplInfo != null -> tplInfo.displayName
                recordObj.optBoolean("auto", false) -> "없음 (기본 자동 인식 / 고정 규칙)"
                else -> "없음 (직접 입력)"
            }
            textSize = sp(13.5f)
            setTypeface(null, Typeface.BOLD)
            setTextColor(
                when {
                    tplInfo != null && !tplInfo.isDeleted -> tplAccentColor
                    else -> labelColor
                }
            )
            setPadding(0, dp(2), 0, 0)
        })
        tplTopRow.addView(tplTextCol)

        if (tplInfo?.activeTemplate != null) {
            val targetTpl = tplInfo.activeTemplate
            tplTopRow.addView(makePillButton(isDark, "템플릿 수정", isActive = true) {
                dialogImageView = null
                editDialogRef?.dismiss()
                YangsikDialog.show(this@MainActivity, targetTpl) { refreshUI() }
            })
        }
        tplBanner.addView(tplTopRow)

        if (overlappingTpls.size > 1) {
            val overlapRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(6) }
            }
            val namesChain = overlappingTpls.mapIndexed { idx, t -> "${idx + 1}.${t.name}" }.joinToString(" > ")
            overlapRow.addView(TextView(this).apply {
                text = "⚠ 조건 겹침 (${overlappingTpls.size}개): $namesChain"
                textSize = sp(10.5f)
                setTextColor(amberColor)
                setTypeface(null, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = dp(6)
                }
            })
            overlapRow.addView(makePillButton(isDark, "↕ 순서변경") {
                dialogImageView = null
                editDialogRef?.dismiss()
                showReorderDialog("templates")
            }.apply {
                textSize = sp(10.5f)
                setPadding(dp(8), dp(4), dp(8), dp(4))
            })
            tplBanner.addView(overlapRow)
        }

        container.addView(tplBanner)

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
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(4) }
        }
        container.addView(typeSpinner)

        val editPendingBtn = TextView(this).apply {
            textSize = sp(12f)
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(4)
                bottomMargin = dp(4)
            }
        }
        fun refreshEditPendingBtn() {
            if (editedIsPending) {
                editPendingBtn.text = "✓ ⏳ 납부 예정 (통장 잔액 미차감 · 눌러서 확정 전환)"
                editPendingBtn.setTextColor(Color.WHITE)
                editPendingBtn.background = roundBg(Color.parseColor("#D97706"), 10)
            } else {
                editPendingBtn.text = "일반 확정 내역 (눌러서 납부 예정으로 전환)"
                editPendingBtn.setTextColor(labelColor)
                editPendingBtn.background = roundBg(
                    if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#E5E5EA"),
                    10
                )
            }
        }
        refreshEditPendingBtn()
        editPendingBtn.setOnClickListener {
            editedIsPending = !editedIsPending
            refreshEditPendingBtn()
        }
        container.addView(editPendingBtn)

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

        val oldTitle = recordObj.optString("title", "")
        val titleEdit = makeLabeledInput("제목", oldTitle)
        val merchantEdit = makeLabeledInput("결제처", oldMerchant)
        val fromEdit = makeLabeledInput("보낸 곳 (출금 통장)", oldFrom)
        val payMethodEdit = makeLabeledInput("결제수단 (카드)", oldPayMethod)
        val toEdit = makeLabeledInput("받는 곳 (입금 계좌 / 결제처)", oldTo)
        val amtEdit = makeLabeledInput("합산 금액 (원)", oldAmt.toString(), isNumber = true)

        container.addView(TextView(this).apply {
            text = "세부 품목 목록 (카테고리·통계는 아래 세부 품목 기준)"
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

        fun syncSubItemsFromInputs() {
            for (i in subItems.indices) {
                if (i < itemEditsList.size) {
                    val inp = itemEditsList[i]
                    subItems[i].name = inp.nameEdit.text.toString()
                    subItems[i].qty = inp.qtyEdit.text.toString().trim().toIntOrNull()?.coerceAtLeast(1) ?: 1
                    subItems[i].category = NotificationParser.normalizeCategory(inp.catSpinner.selectedItem.toString())
                    subItems[i].amount = inp.amtEdit.text.toString().trim().toLongOrNull() ?: 0L
                }
            }
        }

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
                if (subItems.size > 1) {
                    topRow.addView(TextView(this).apply {
                        text = "삭제"
                        textSize = sp(11.5f)
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(Color.parseColor("#E56B6F"))
                        setPadding(dp(8), dp(2), dp(2), dp(2))
                        setOnClickListener {
                            syncSubItemsFromInputs()
                            subItems.removeAt(idx)
                            rebuildSubItemViews()
                        }
                    })
                }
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
                val normDraftCat = NotificationParser.normalizeCategory(draft.category)
                val sCatIdx = orderedCats.indexOf(normDraftCat).coerceAtLeast(0)
                val sCatSp = makeThemedSpinner(isDark, orderedCats, sCatIdx).apply {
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
            syncSubItemsFromInputs()
            val lastCat = subItems.lastOrNull()?.category ?: (orderedCats.firstOrNull() ?: "기타")
            subItems.add(SubItemDraft("", 1, 0L, lastCat))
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
            syncSubItemsFromInputs()
            val sum = subItems.sumOf { it.amount }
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

        editDialogRef = AlertDialog.Builder(this, getDialogTheme(isDark))
            .setTitle("1회 결제 상세 및 세부 품목 정리")
            .setView(scroll)
            .setPositiveButton("저장") { _, _ ->
                syncSubItemsFromInputs()
                val newType = when (typeSpinner.selectedItemPosition) {
                    1 -> "inc"
                    2 -> "trn"
                    else -> "exp"
                }
                val newTitle = titleEdit.text.toString().trim()
                val newFrom = fromEdit.text.toString().trim()
                val newPayMethod = payMethodEdit.text.toString().trim()
                val newTo = toEdit.text.toString().trim()
                var newMerchant = merchantEdit.text.toString().trim()
                if (newType == "trn" && (newFrom != oldFrom || newTo != oldTo) && (newFrom.isNotEmpty() || newTo.isNotEmpty())) {
                    if (newMerchant.contains("→") || newMerchant.matches(Regex("^[0-9\\-]+$"))) {
                        newMerchant = "${newFrom.ifEmpty { "출금" }} → ${newTo.ifEmpty { "입금" }}"
                    }
                }
                val newAmt = amtEdit.text.toString().trim().toLongOrNull() ?: oldAmt

                val collectedItems = subItems
                    .filter { it.name.trim().isNotEmpty() || it.amount > 0L }
                    .mapIndexed { idx, d ->
                        SubItemDraft(
                            name = d.name.trim().ifEmpty { "세부 품목 ${idx + 1}" },
                            qty = d.qty.coerceAtLeast(1),
                            amount = d.amount.coerceAtLeast(0L),
                            category = NotificationParser.normalizeCategory(d.category)
                        )
                    }
                    .ifEmpty {
                        val fallbackCat = subItems.firstOrNull()?.category ?: "기타"
                        val fallbackName = newTitle.ifEmpty { newMerchant }.ifEmpty { "결제 내역" }
                        listOf(SubItemDraft(fallbackName, 1, newAmt, NotificationParser.normalizeCategory(fallbackCat)))
                    }

                val newCat = formatCardCategorySummary(collectedItems)
                val newItemsJson = serializeSubItems(collectedItems)
                val newItemText = formatSubItemsSummary(collectedItems)
                val totalQty = collectedItems.sumOf { it.qty.coerceAtLeast(1) }
                val newQtyText = "${totalQty}개"
                val newRaw = rawEdit.text.toString().trim()
                val finalPending = editedIsPending && newType != "inc"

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
                    itemsJson = newItemsJson,
                    title = newTitle,
                    paymentMethod = newPayMethod,
                    isPending = finalPending,
                    cardSettled = if (finalPending) false else null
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
        if (requestCode == REQ_IMPORT_TEMPLATE_JSON) {
            try {
                val text = contentResolver.openInputStream(uri)
                    ?.bufferedReader()
                    ?.use { it.readText() }
                    .orEmpty()
                importTemplatesFromJsonText(text)
            } catch (e: Exception) {
                Toast.makeText(this, "파일 읽기 실패: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showImportTemplateDialog() {
        captureScrollPositions()
        val isDark = LedgerStorage.isDarkMode(this)
        val edit = EditText(this).apply {
            hint = "여기에 템플릿 JSON 코드를 붙여넣거나 아래에서 파일을 선택하세요."
            minLines = 6
            gravity = Gravity.TOP or Gravity.START
            textSize = sp(12f)
            styleDialogEditText(this, isDark)
        }

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(8))
            addView(edit)
        }

        AlertDialog.Builder(this, getDialogTheme(isDark))
            .setTitle("양식 규칙 (템플릿) 가져오기")
            .setView(box)
            .setPositiveButton("붙여넣기 적용") { _, _ ->
                importTemplatesFromJsonText(edit.text.toString())
            }
            .setNeutralButton("파일에서 불러오기") { _, _ ->
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }
                startActivityForResult(intent, REQ_IMPORT_TEMPLATE_JSON)
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun importTemplatesFromJsonText(rawJson: String) {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) {
            Toast.makeText(this, "JSON 내용이 비어 있습니다.", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val arr = if (trimmed.startsWith("[")) {
                JSONArray(trimmed)
            } else {
                JSONArray().put(JSONObject(trimmed))
            }

            fun normTextMode(raw: String): String {
                val m = raw.trim().uppercase(Locale.KOREA)
                return if (m.isEmpty() || m == "AUTO") "NONE" else m
            }
            fun normAmtMode(raw: String): String {
                val m = raw.trim().uppercase(Locale.KOREA)
                return if (m.isEmpty() || m == "AUTO") "FIRST" else m
            }
            fun normTimeMode(raw: String): String {
                val m = raw.trim().uppercase(Locale.KOREA)
                return if (m.isEmpty() || m == "AUTO") "RECEIPT_TIME" else m
            }

            var added = 0
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val name = obj.optString("name", "").trim()
                val includeWords = obj.optString("includeWords", "").trim()
                if (name.isEmpty() || includeWords.isEmpty()) continue

                val tpl = ParserTemplate(
                    id = "",
                    name = name,
                    includeWords = includeWords,
                    excludeWords = obj.optString("excludeWords", ""),
                    itemExcludeWords = obj.optString("itemExcludeWords", ""),
                    itemNameIgnoreWords = obj.optString("itemNameIgnoreWords", ""),
                    actionType = obj.optString("actionType", "exp"),
                    category = NotificationParser.normalizeCategory(obj.optString("category", "기타")),
                    isPendingPayment = obj.optBoolean("isPendingPayment", false),
                    multiItemEnabled = obj.optBoolean("multiItemEnabled", true),
                    multiItemBlockEnd = obj.optString("multiItemBlockEnd", ""),
                    excludeExtractedItems = obj.optBoolean("excludeExtractedItems", true),
                    extractionOrder = obj.optString("extractionOrder", ""),
                    titleMode = normTextMode(obj.optString("titleMode", "NONE")),
                    titleValue = obj.optString("titleValue", ""),
                    titleStart = obj.optString("titleStart", ""),
                    titleEnd = obj.optString("titleEnd", ""),
                    merchantMode = normTextMode(obj.optString("merchantMode", "NONE")),
                    merchantValue = obj.optString("merchantValue", ""),
                    merchantStart = obj.optString("merchantStart", ""),
                    merchantEnd = obj.optString("merchantEnd", ""),
                    fromAccountMode = normTextMode(obj.optString("fromAccountMode", "NONE")),
                    fromAccountValue = obj.optString("fromAccountValue", ""),
                    fromAccountStart = obj.optString("fromAccountStart", ""),
                    fromAccountEnd = obj.optString("fromAccountEnd", ""),
                    paymentMethodMode = normTextMode(obj.optString("paymentMethodMode", "NONE")),
                    paymentMethodValue = obj.optString("paymentMethodValue", ""),
                    paymentMethodStart = obj.optString("paymentMethodStart", ""),
                    paymentMethodEnd = obj.optString("paymentMethodEnd", ""),
                    toAccountMode = normTextMode(obj.optString("toAccountMode", "NONE")),
                    toAccountValue = obj.optString("toAccountValue", ""),
                    toAccountStart = obj.optString("toAccountStart", ""),
                    toAccountEnd = obj.optString("toAccountEnd", ""),
                    itemMode = normTextMode(obj.optString("itemMode", "NONE")),
                    itemValue = obj.optString("itemValue", ""),
                    itemStart = obj.optString("itemStart", ""),
                    itemEnd = obj.optString("itemEnd", ""),
                    itemQuantityMode = normTextMode(obj.optString("itemQuantityMode", "NONE")),
                    itemQuantityValue = obj.optString("itemQuantityValue", ""),
                    itemQuantityStart = obj.optString("itemQuantityStart", ""),
                    itemQuantityEnd = obj.optString("itemQuantityEnd", ""),
                    itemAmountMode = normAmtMode(obj.optString("itemAmountMode", "FIRST")),
                    itemAmountValue = obj.optString("itemAmountValue", ""),
                    itemAmountStart = obj.optString("itemAmountStart", ""),
                    itemAmountEnd = obj.optString("itemAmountEnd", ""),
                    amountMode = normAmtMode(obj.optString("amountMode", "FIRST")),
                    amountValue = obj.optString("amountValue", ""),
                    amountStart = obj.optString("amountStart", ""),
                    amountEnd = obj.optString("amountEnd", ""),
                    quantityMode = normTextMode(obj.optString("quantityMode", "NONE")),
                    quantityValue = obj.optString("quantityValue", ""),
                    quantityStart = obj.optString("quantityStart", ""),
                    quantityEnd = obj.optString("quantityEnd", ""),
                    timeMode = normTimeMode(obj.optString("timeMode", "RECEIPT_TIME")),
                    timeValue = obj.optString("timeValue", ""),
                    timeStart = obj.optString("timeStart", ""),
                    timeEnd = obj.optString("timeEnd", "")
                )
                LedgerStorage.addParserTemplate(this, tpl)
                added++
            }

            refreshUI()
            Toast.makeText(this, "양식 규칙 ${added}건을 가져왔습니다.", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "JSON 형식이 올바르지 않습니다: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }
}
