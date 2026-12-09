// ===== [계좌 탭 화면 및 계좌 추가/수정 창] =====
package com.myledger.app

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class RecordAccountBalance(
    val accountId: String,
    val accountName: String,
    val balanceAfter: Long,
    val isBeforeBase: Boolean
)

data class AccountCalculatedSummary(
    val balance: Long,
    val inflow: Long,
    val outflow: Long,
    val pendingOutflow: Long,
    val pendingCount: Int,
    val baseTimestamp: Long,
    val matchedRecords: List<JSONObject>,
    val pendingRecords: List<JSONObject>,
    val actualRecords: List<JSONObject>,
    val recordBalances: Map<String, RecordAccountBalance>
)

object GyejwaScreen {

    private const val PREF_RULE_ACCOUNT_LINK = "ledger_fixed_rule_account_link_prefs"
    private const val KEY_LINK_MAP = "rule_to_account_id_map"
    private const val KEY_BASE_TS_MAP = "account_balance_base_ts_map"

    private var detailFilterMode = "all"

    private fun loadJsonMap(context: Context, key: String): JSONObject {
        val prefs = context.getSharedPreferences(PREF_RULE_ACCOUNT_LINK, Context.MODE_PRIVATE)
        val raw = prefs.getString(key, "{}").orEmpty()
        return try {
            JSONObject(raw)
        } catch (_: Exception) {
            JSONObject()
        }
    }

    private fun saveJsonMap(context: Context, key: String, map: JSONObject) {
        val prefs = context.getSharedPreferences(PREF_RULE_ACCOUNT_LINK, Context.MODE_PRIVATE)
        prefs.edit().putString(key, map.toString()).apply()
    }

    fun getAccountBaseTimestamp(context: Context, accountId: String): Long {
        if (accountId.isBlank()) return 0L
        return loadJsonMap(context, KEY_BASE_TS_MAP).optLong(accountId, 0L).coerceAtLeast(0L)
    }

    fun setAccountBaseTimestamp(context: Context, accountId: String, timestamp: Long) {
        if (accountId.isBlank()) return
        val map = loadJsonMap(context, KEY_BASE_TS_MAP)
        if (timestamp <= 0L) {
            map.remove(accountId)
        } else {
            map.put(accountId, timestamp)
        }
        saveJsonMap(context, KEY_BASE_TS_MAP, map)
    }

    fun removeAccountBaseTimestamp(context: Context, accountId: String) {
        if (accountId.isBlank()) return
        val map = loadJsonMap(context, KEY_BASE_TS_MAP)
        if (map.has(accountId)) {
            map.remove(accountId)
            saveJsonMap(context, KEY_BASE_TS_MAP, map)
        }
    }

    fun getLinkedAccountId(context: Context, ruleId: String): String {
        if (ruleId.isBlank()) return ""
        return loadJsonMap(context, KEY_LINK_MAP).optString(ruleId, "").trim()
    }

    fun setLinkedAccountId(context: Context, ruleId: String, accountId: String) {
        if (ruleId.isBlank()) return
        val map = loadJsonMap(context, KEY_LINK_MAP)
        val cleanAccId = accountId.trim()
        if (cleanAccId.isEmpty()) {
            map.remove(ruleId)
        } else {
            map.put(ruleId, cleanAccId)
        }
        saveJsonMap(context, KEY_LINK_MAP, map)
    }

    fun removeLinkedAccountId(context: Context, ruleId: String) {
        if (ruleId.isBlank()) return
        val map = loadJsonMap(context, KEY_LINK_MAP)
        if (map.has(ruleId)) {
            map.remove(ruleId)
            saveJsonMap(context, KEY_LINK_MAP, map)
        }
    }

    private fun extractAccountTokens(account: AccountItem): List<String> {
        return mutableListOf<String>().apply {
            if (account.name.isNotBlank()) add(account.name.trim().lowercase(Locale.KOREA))
            if (account.institution.isNotBlank()) add(account.institution.trim().lowercase(Locale.KOREA))
            account.keywords.split(",", "\n", "|")
                .map { it.trim().lowercase(Locale.KOREA) }
                .filter { it.isNotEmpty() }
                .forEach { add(it) }
        }.distinct()
    }

    fun isRuleLinkedToAccount(
        context: Context,
        rule: FixedExpenseItem,
        account: AccountItem
    ): Boolean {
        val savedAccId = getLinkedAccountId(context, rule.id)
        if (savedAccId.isNotEmpty()) {
            return savedAccId == account.id
        }
        val targetAccText = if (rule.actionType == "inc") {
            rule.toAccount.ifBlank { rule.fromAccount }
        } else {
            rule.fromAccount
        }.trim().lowercase(Locale.KOREA)
        if (targetAccText.isEmpty()) return false

        val accTokens = extractAccountTokens(account)
        return accTokens.any { tok -> targetAccText.contains(tok) || tok.contains(targetAccText) }
    }

    fun resolveLinkedAccount(
        context: Context,
        rule: FixedExpenseItem,
        accounts: List<AccountItem>
    ): AccountItem? {
        val savedAccId = getLinkedAccountId(context, rule.id)
        if (savedAccId.isNotEmpty()) {
            val direct = accounts.firstOrNull { it.id == savedAccId }
            if (direct != null) return direct
        }
        return accounts.firstOrNull { isRuleLinkedToAccount(context, rule, it) }
    }

    fun getRecordTimestamp(obj: JSONObject): Long {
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

    private fun getSignedDeltaForAccount(obj: JSONObject, account: AccountItem): Long {
        val amount = obj.optLong("amount", 0L)
        if (amount <= 0L) return 0L
        val type = obj.optString("type", "exp")
        return when (type) {
            "inc" -> amount
            "exp" -> -amount
            "trn" -> {
                val accTokens = extractAccountTokens(account)
                val fromLower = obj.optString("fromAccount", "").trim().lowercase(Locale.KOREA)
                val toLower = obj.optString("toAccount", "").trim().lowercase(Locale.KOREA)
                val fromMatched = fromLower.isNotEmpty() && accTokens.any { tok -> fromLower.contains(tok) || tok.contains(fromLower) }
                val toMatched = toLower.isNotEmpty() && accTokens.any { tok -> toLower.contains(tok) || tok.contains(toLower) }
                when {
                    toMatched && !fromMatched -> amount
                    fromMatched && !toMatched -> -amount
                    else -> {
                        val combined = listOf(
                            obj.optString("title", ""),
                            obj.optString("merchant", ""),
                            obj.optString("raw", "")
                        ).joinToString(" ").lowercase(Locale.KOREA)
                        if (combined.contains("입금") && !combined.contains("출금")) amount else -amount
                    }
                }
            }
            else -> -amount
        }
    }

    fun calculateAccountMetrics(context: Context, account: AccountItem): AccountCalculatedSummary {
        val baseSummary = LedgerStorage.calculateAccountSummary(context, account)
        val baseTs = getAccountBaseTimestamp(context, account.id)
        val matched = baseSummary.matchedRecords

        val pendingRecords = mutableListOf<JSONObject>()
        val actualFlowRecords = mutableListOf<JSONObject>()
        var pendingOutflow = 0L

        for (r in matched) {
            val isPending = r.optBoolean("isPending", false)
            val isCardSettled = r.optBoolean("cardSettled", false)
            val rType = r.optString("type", "exp")
            val amt = r.optLong("amount", 0L)

            if (isPending) {
                pendingRecords.add(r)
                if (rType != "inc") {
                    pendingOutflow += amt
                }
            } else if (!isCardSettled) {
                actualFlowRecords.add(r)
            }
        }

        val sortedAsc = actualFlowRecords.sortedWith(
            compareBy<JSONObject> { getRecordTimestamp(it) }
                .thenBy { it.optString("id", "") }
        )

        val beforeList = if (baseTs > 0L) {
            sortedAsc.filter {
                val ts = getRecordTimestamp(it)
                ts > 0L && ts < baseTs
            }
        } else {
            emptyList()
        }

        val afterList = if (baseTs > 0L) {
            sortedAsc.filter {
                val ts = getRecordTimestamp(it)
                ts <= 0L || ts >= baseTs
            }
        } else {
            sortedAsc
        }

        val balanceMap = mutableMapOf<String, RecordAccountBalance>()

        var running = account.initialBalance
        var inflow = 0L
        var outflow = 0L

        for (r in afterList) {
            val delta = getSignedDeltaForAccount(r, account)
            if (delta >= 0L) {
                inflow += delta
            } else {
                outflow += -delta
            }
            running += delta
            val recId = r.optString("id", "").trim()
            if (recId.isNotEmpty()) {
                balanceMap[recId] = RecordAccountBalance(
                    accountId = account.id,
                    accountName = account.name,
                    balanceAfter = running,
                    isBeforeBase = false
                )
            }
        }

        val currentBalance = running

        var backRunning = account.initialBalance
        for (r in beforeList.asReversed()) {
            val recId = r.optString("id", "").trim()
            if (recId.isNotEmpty()) {
                balanceMap[recId] = RecordAccountBalance(
                    accountId = account.id,
                    accountName = account.name,
                    balanceAfter = backRunning,
                    isBeforeBase = true
                )
            }
            val delta = getSignedDeltaForAccount(r, account)
            backRunning -= delta
        }

        return AccountCalculatedSummary(
            balance = currentBalance,
            inflow = inflow,
            outflow = outflow,
            pendingOutflow = pendingOutflow,
            pendingCount = pendingRecords.size,
            baseTimestamp = baseTs,
            matchedRecords = matched,
            pendingRecords = pendingRecords,
            actualRecords = actualFlowRecords,
            recordBalances = balanceMap
        )
    }

    fun computeAllAccountRecordBalances(context: Context): Map<String, List<RecordAccountBalance>> {
        val result = mutableMapOf<String, MutableList<RecordAccountBalance>>()
        val accounts = LedgerStorage.getAccounts(context)
        for (acc in accounts) {
            val metrics = calculateAccountMetrics(context, acc)
            for ((recId, balInfo) in metrics.recordBalances) {
                val list = result.getOrPut(recId) { mutableListOf() }
                list.add(balInfo)
            }
        }
        return result
    }

    private fun formatBaseDateTimeLabel(ts: Long): String {
        if (ts <= 0L) return "전체 기간 (기준일 미설정)"
        val fmt = SimpleDateFormat("yyyy.MM.dd HH:mm", Locale.KOREA)
        return "${fmt.format(Date(ts))} 이후 반영"
    }

    private fun formatBaseDateShort(ts: Long): String {
        if (ts <= 0L) return "전체 기간"
        val fmt = SimpleDateFormat("yy.MM.dd HH:mm", Locale.KOREA)
        return "${fmt.format(Date(ts))}~"
    }

    fun render(
        activity: Activity,
        isDark: Boolean,
        container: LinearLayout,
        selectedAccountId: String?,
        onSelectAccount: (String?) -> Unit,
        onOpenAutoTransfer: (AccountItem) -> Unit,
        onRefresh: () -> Unit,
        onRenderRecords: (LinearLayout, List<JSONObject>, Map<String, List<RecordAccountBalance>>) -> Unit
    ) {
        val bgCard = if (isDark) Color.parseColor("#1C1C1E") else Color.WHITE
        val textPrimary = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#111827")
        val textSecondary = if (isDark) Color.parseColor("#98989D") else Color.parseColor("#6B7280")
        val incColor = if (isDark) Color.parseColor("#6495ED") else Color.parseColor("#2563EB")
        val expColor = if (isDark) Color.parseColor("#E56B6F") else Color.parseColor("#C83E4D")
        val trnColor = if (isDark) Color.parseColor("#A78BFA") else Color.parseColor("#7C3AED")
        val amberColor = Color.parseColor("#F59E0B")
        val nf = NumberFormat.getNumberInstance(Locale.KOREA)

        val accounts = LedgerStorage.getAccounts(activity)
        val activeAccount = selectedAccountId?.let { id -> accounts.firstOrNull { it.id == id } }

        if (activeAccount != null) {
            renderDetail(
                activity = activity,
                isDark = isDark,
                container = container,
                account = activeAccount,
                bgCard = bgCard,
                textPrimary = textPrimary,
                textSecondary = textSecondary,
                incColor = incColor,
                expColor = expColor,
                amberColor = amberColor,
                nf = nf,
                onBack = {
                    detailFilterMode = "all"
                    onSelectAccount(null)
                },
                onOpenAutoTransfer = { onOpenAutoTransfer(activeAccount) },
                onRefresh = onRefresh,
                onRenderRecords = onRenderRecords
            )
            return
        }

        val headerRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = CommonUi.dp(activity, 10) }
        }
        headerRow.addView(TextView(activity).apply {
            text = "계좌 목록 (${accounts.size}개)"
            setTextColor(textPrimary)
            textSize = CommonUi.sp(activity, 17f)
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        headerRow.addView(CommonUi.makePillButton(activity, isDark, "+ 계좌 추가", isActive = true) {
            showAddDialog(activity, isDark, onRefresh)
        })
        container.addView(headerRow)

        if (accounts.isEmpty()) {
            container.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                background = CommonUi.roundBg(activity, bgCard, 16)
                setPadding(
                    CommonUi.dp(activity, 20),
                    CommonUi.dp(activity, 28),
                    CommonUi.dp(activity, 20),
                    CommonUi.dp(activity, 28)
                )
                gravity = Gravity.CENTER
                addView(TextView(activity).apply {
                    text = "등록된 통장/계좌가 없습니다."
                    setTextColor(textPrimary)
                    textSize = CommonUi.sp(activity, 15f)
                    setTypeface(null, Typeface.BOLD)
                    gravity = Gravity.CENTER
                })
                addView(TextView(activity).apply {
                    text = "월급 통장, 생활비 통장, 여가 통장, 고정지출 통장 등을 추가하고\n시작 잔액과 적용 날짜를 입력해 통장별 흐름을 관리해 보세요."
                    setTextColor(textSecondary)
                    textSize = CommonUi.sp(activity, 12f)
                    gravity = Gravity.CENTER
                    setPadding(0, CommonUi.dp(activity, 6), 0, 0)
                })
            })
            return
        }

        val allFixed = LedgerStorage.getFixedExpenses(activity)
        val widthDp = (activity.resources.displayMetrics.widthPixels / activity.resources.displayMetrics.density).toInt()
        val columns = if (widthDp >= 600) 2 else 1

        var idx = 0
        while (idx < accounts.size) {
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = CommonUi.dp(activity, 10) }
            }

            for (col in 0 until columns) {
                val accIndex = idx + col
                if (accIndex < accounts.size) {
                    val acc = accounts[accIndex]
                    val summary = calculateAccountMetrics(activity, acc)
                    val linkedAutoCount = allFixed.count { isRuleLinkedToAccount(activity, it, acc) }

                    val card = LinearLayout(activity).apply {
                        orientation = LinearLayout.VERTICAL
                        background = CommonUi.roundBg(activity, bgCard, 16)
                        setPadding(
                            CommonUi.dp(activity, 16),
                            CommonUi.dp(activity, 15),
                            CommonUi.dp(activity, 16),
                            CommonUi.dp(activity, 15)
                        )
                        minimumHeight = CommonUi.dp(activity, 122)
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            if (columns > 1 && col == 0) rightMargin = CommonUi.dp(activity, 8)
                        }
                        setOnClickListener {
                            detailFilterMode = "all"
                            onSelectAccount(acc.id)
                        }
                    }

                    val topRow = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    val topMeta = if (acc.institution.isNotBlank()) "${acc.name} · ${acc.institution}" else acc.name
                    topRow.addView(TextView(activity).apply {
                        text = topMeta
                        setTextColor(textPrimary)
                        textSize = CommonUi.sp(activity, 14f)
                        setTypeface(null, Typeface.BOLD)
                        isSingleLine = true
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    if (linkedAutoCount > 0) {
                        topRow.addView(TextView(activity).apply {
                            text = "자동이체 ${linkedAutoCount}건"
                            setTextColor(trnColor)
                            textSize = CommonUi.sp(activity, 11f)
                            setTypeface(null, Typeface.BOLD)
                            isSingleLine = true
                        })
                    }
                    card.addView(topRow)

                    card.addView(TextView(activity).apply {
                        text = "${nf.format(summary.balance)}원"
                        setTextColor(textPrimary)
                        textSize = CommonUi.sp(activity, 21f)
                        setTypeface(null, Typeface.BOLD)
                        isSingleLine = true
                        setPadding(0, CommonUi.dp(activity, 6), 0, CommonUi.dp(activity, 4))
                    })

                    if (summary.pendingOutflow > 0L) {
                        val expectedBal = summary.balance - summary.pendingOutflow
                        card.addView(TextView(activity).apply {
                            text = "납부 예정 -${nf.format(summary.pendingOutflow)}원 (${summary.pendingCount}건) · 예상 ${nf.format(expectedBal)}원"
                            setTextColor(amberColor)
                            textSize = CommonUi.sp(activity, 11f)
                            setTypeface(null, Typeface.BOLD)
                            setPadding(0, 0, 0, CommonUi.dp(activity, 4))
                        })
                    }

                    if (summary.baseTimestamp > 0L) {
                        card.addView(TextView(activity).apply {
                            text = "적용 기준: ${formatBaseDateShort(summary.baseTimestamp)}"
                            setTextColor(textSecondary)
                            textSize = CommonUi.sp(activity, 10.5f)
                            isSingleLine = true
                            setPadding(0, 0, 0, CommonUi.dp(activity, 5))
                        })
                    }

                    val flowRow = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                    }
                    flowRow.addView(TextView(activity).apply {
                        text = "유입 +${nf.format(summary.inflow)}원"
                        setTextColor(incColor)
                        textSize = CommonUi.sp(activity, 11.5f)
                        setTypeface(null, Typeface.BOLD)
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    flowRow.addView(TextView(activity).apply {
                        text = "유출 -${nf.format(summary.outflow)}원"
                        setTextColor(expColor)
                        textSize = CommonUi.sp(activity, 11.5f)
                        setTypeface(null, Typeface.BOLD)
                    })
                    card.addView(flowRow)

                    row.addView(card)
                } else {
                    row.addView(View(activity).apply {
                        layoutParams = LinearLayout.LayoutParams(0, CommonUi.dp(activity, 122), 1f).apply {
                            leftMargin = CommonUi.dp(activity, 8)
                        }
                    })
                }
            }

            container.addView(row)
            idx += columns
        }
    }

    private fun renderDetail(
        activity: Activity,
        isDark: Boolean,
        container: LinearLayout,
        account: AccountItem,
        bgCard: Int,
        textPrimary: Int,
        textSecondary: Int,
        incColor: Int,
        expColor: Int,
        amberColor: Int,
        nf: NumberFormat,
        onBack: () -> Unit,
        onOpenAutoTransfer: () -> Unit,
        onRefresh: () -> Unit,
        onRenderRecords: (LinearLayout, List<JSONObject>, Map<String, List<RecordAccountBalance>>) -> Unit
    ) {
        val summary = calculateAccountMetrics(activity, account)
        val linkedRules = LedgerStorage.getFixedExpenses(activity).filter {
            isRuleLinkedToAccount(activity, it, account)
        }
        val autoBtnLabel = if (linkedRules.isNotEmpty()) {
            "자동이체 설정 (${linkedRules.size})"
        } else {
            "자동이체 설정"
        }

        val topBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = CommonUi.dp(activity, 10) }
        }
        topBar.addView(CommonUi.makePillButton(activity, isDark, "← 목록") { onBack() })
        topBar.addView(View(activity).apply {
            layoutParams = LinearLayout.LayoutParams(0, CommonUi.dp(activity, 1), 1f)
        })
        topBar.addView(CommonUi.makePillButton(activity, isDark, autoBtnLabel, isActive = linkedRules.isNotEmpty()) {
            onOpenAutoTransfer()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = CommonUi.dp(activity, 6) }
        })
        topBar.addView(CommonUi.makePillButton(activity, isDark, "정보 수정") {
            showEditDialog(activity, isDark, account, onDeleted = onBack, onSaved = onRefresh)
        })
        container.addView(topBar)

        val detailSummaryCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = CommonUi.roundBg(activity, bgCard, 16)
            setPadding(
                CommonUi.dp(activity, 16),
                CommonUi.dp(activity, 16),
                CommonUi.dp(activity, 16),
                CommonUi.dp(activity, 16)
            )
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = CommonUi.dp(activity, 10) }
        }

        val titleStr = if (account.institution.isNotBlank()) "${account.name} · ${account.institution}" else account.name
        detailSummaryCard.addView(TextView(activity).apply {
            text = titleStr
            setTextColor(textSecondary)
            textSize = CommonUi.sp(activity, 13f)
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
        })

        detailSummaryCard.addView(TextView(activity).apply {
            text = "${nf.format(summary.balance)}원"
            setTextColor(textPrimary)
            textSize = CommonUi.sp(activity, 25f)
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, CommonUi.dp(activity, 4), 0, CommonUi.dp(activity, 8))
        })

        val ioRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        ioRow.addView(TextView(activity).apply {
            text = "유입 +${nf.format(summary.inflow)}원"
            setTextColor(incColor)
            textSize = CommonUi.sp(activity, 13f)
            setTypeface(null, Typeface.BOLD)
            setPadding(CommonUi.dp(activity, 10), 0, CommonUi.dp(activity, 10), 0)
        })
        ioRow.addView(TextView(activity).apply {
            text = "유출 -${nf.format(summary.outflow)}원"
            setTextColor(expColor)
            textSize = CommonUi.sp(activity, 13f)
            setTypeface(null, Typeface.BOLD)
            setPadding(CommonUi.dp(activity, 10), 0, CommonUi.dp(activity, 10), 0)
        })
        detailSummaryCard.addView(ioRow)

        if (summary.pendingOutflow > 0L) {
            val expectedBal = summary.balance - summary.pendingOutflow
            val subBg = if (isDark) Color.parseColor("#2A2215") else Color.parseColor("#FEF3C7")
            detailSummaryCard.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = CommonUi.roundBg(activity, subBg, 10)
                setPadding(
                    CommonUi.dp(activity, 12),
                    CommonUi.dp(activity, 8),
                    CommonUi.dp(activity, 12),
                    CommonUi.dp(activity, 8)
                )
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = CommonUi.dp(activity, 10) }

                addView(TextView(activity).apply {
                    text = "⏳ 납부 예정금 -${nf.format(summary.pendingOutflow)}원 (${summary.pendingCount}건 · 잔액 미차감)"
                    setTextColor(amberColor)
                    textSize = CommonUi.sp(activity, 12f)
                    setTypeface(null, Typeface.BOLD)
                    gravity = Gravity.CENTER
                })
                addView(TextView(activity).apply {
                    text = "예정금 차감 후 예상 잔액: ${nf.format(expectedBal)}원"
                    setTextColor(textPrimary)
                    textSize = CommonUi.sp(activity, 11.5f)
                    gravity = Gravity.CENTER
                    setPadding(0, CommonUi.dp(activity, 2), 0, 0)
                })
            })
        }

        detailSummaryCard.addView(TextView(activity).apply {
            text = "시작 잔액 ${nf.format(account.initialBalance)}원 · 적용 기준: ${formatBaseDateTimeLabel(summary.baseTimestamp)}"
            setTextColor(textSecondary)
            textSize = CommonUi.sp(activity, 11f)
            gravity = Gravity.CENTER
            setPadding(0, CommonUi.dp(activity, 8), 0, 0)
        })

        detailSummaryCard.addView(TextView(activity).apply {
            text = "키워드: ${account.keywords}"
            setTextColor(textSecondary)
            textSize = CommonUi.sp(activity, 11f)
            gravity = Gravity.CENTER
            setPadding(0, CommonUi.dp(activity, 3), 0, 0)
        })
        container.addView(detailSummaryCard)

        if (summary.pendingCount > 0) {
            val filterRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = CommonUi.dp(activity, 8) }
            }
            filterRow.addView(CommonUi.makePillButton(activity, isDark, "전체 (${summary.matchedRecords.size})", detailFilterMode == "all") {
                detailFilterMode = "all"
                onRefresh()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = CommonUi.dp(activity, 6)
                }
            })
            filterRow.addView(CommonUi.makePillButton(activity, isDark, "납부 예정 (${summary.pendingCount})", detailFilterMode == "pending") {
                detailFilterMode = "pending"
                onRefresh()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = CommonUi.dp(activity, 6)
                }
            })
            filterRow.addView(CommonUi.makePillButton(activity, isDark, "실제 입출금 (${summary.actualRecords.size})", detailFilterMode == "actual") {
                detailFilterMode = "actual"
                onRefresh()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            container.addView(filterRow)
        } else {
            detailFilterMode = "all"
        }

        val targetRecords = when (detailFilterMode) {
            "pending" -> summary.pendingRecords
            "actual" -> summary.actualRecords
            else -> summary.matchedRecords
        }

        container.addView(TextView(activity).apply {
            text = "계좌 결제·이체 내역 ${targetRecords.size}건 (눌러서 세부 품목 · 수정)"
            setTextColor(textSecondary)
            textSize = CommonUi.sp(activity, 12f)
            setTypeface(null, Typeface.BOLD)
            setPadding(CommonUi.dp(activity, 4), CommonUi.dp(activity, 4), CommonUi.dp(activity, 4), CommonUi.dp(activity, 6))
        })

        val singleAccountBalMap = summary.recordBalances.mapValues { listOf(it.value) }
        onRenderRecords(container, targetRecords, singleAccountBalMap)
    }

    private fun addBaseTimestampPickerSection(
        activity: Activity,
        isDark: Boolean,
        parent: LinearLayout,
        labelColor: Int,
        initialTs: Long,
        onChanged: (Long) -> Unit
    ) {
        var currentTs = initialTs
        val boxBg = if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#E5E5EA")

        parent.addView(TextView(activity).apply {
            text = "시작 잔액 적용 날짜·시간 (이 시점 이후 내역만 잔액에 반영)"
            textSize = CommonUi.sp(activity, 12f)
            setTextColor(labelColor)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, CommonUi.dp(activity, 10), 0, CommonUi.dp(activity, 4))
        })

        val displayText = TextView(activity).apply {
            text = formatBaseDateTimeLabel(currentTs)
            textSize = CommonUi.sp(activity, 13f)
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setTextColor(if (currentTs > 0L) Color.parseColor("#34D399") else labelColor)
            background = CommonUi.roundBg(activity, boxBg, 10)
            setPadding(CommonUi.dp(activity, 10), CommonUi.dp(activity, 9), CommonUi.dp(activity, 10), CommonUi.dp(activity, 9))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = CommonUi.dp(activity, 6) }
        }
        parent.addView(displayText)

        fun updateTs(next: Long) {
            currentTs = next
            displayText.text = formatBaseDateTimeLabel(currentTs)
            displayText.setTextColor(if (currentTs > 0L) Color.parseColor("#34D399") else labelColor)
            onChanged(currentTs)
        }

        val btnRow1 = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = CommonUi.dp(activity, 6) }
        }

        btnRow1.addView(CommonUi.makePillButton(activity, isDark, "📅 날짜 선택") {
            val initCal = Calendar.getInstance().apply {
                if (currentTs > 0L) timeInMillis = currentTs
            }
            DatePickerDialog(
                activity,
                CommonUi.getDialogTheme(isDark),
                { _, y, m, d ->
                    val targetCal = Calendar.getInstance().apply {
                        if (currentTs > 0L) {
                            timeInMillis = currentTs
                            set(Calendar.YEAR, y)
                            set(Calendar.MONTH, m)
                            set(Calendar.DAY_OF_MONTH, d)
                        } else {
                            set(y, m, d, 0, 0, 0)
                            set(Calendar.MILLISECOND, 0)
                        }
                    }
                    updateTs(targetCal.timeInMillis)
                },
                initCal.get(Calendar.YEAR),
                initCal.get(Calendar.MONTH),
                initCal.get(Calendar.DAY_OF_MONTH)
            ).show()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = CommonUi.dp(activity, 6)
            }
        })

        btnRow1.addView(CommonUi.makePillButton(activity, isDark, "🕒 시간 선택") {
            val initCal = Calendar.getInstance().apply {
                if (currentTs > 0L) timeInMillis = currentTs
            }
            TimePickerDialog(
                activity,
                CommonUi.getDialogTheme(isDark),
                { _, hourOfDay, minute ->
                    val targetCal = Calendar.getInstance().apply {
                        if (currentTs > 0L) timeInMillis = currentTs
                        set(Calendar.HOUR_OF_DAY, hourOfDay)
                        set(Calendar.MINUTE, minute)
                        set(Calendar.SECOND, 0)
                        set(Calendar.MILLISECOND, 0)
                    }
                    updateTs(targetCal.timeInMillis)
                },
                initCal.get(Calendar.HOUR_OF_DAY),
                initCal.get(Calendar.MINUTE),
                true
            ).show()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        parent.addView(btnRow1)

        val btnRow2 = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        btnRow2.addView(CommonUi.makePillButton(activity, isDark, "현재 시각 기준", isActive = true) {
            val nowCal = Calendar.getInstance().apply {
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            updateTs(nowCal.timeInMillis)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = CommonUi.dp(activity, 6)
            }
        })

        btnRow2.addView(CommonUi.makePillButton(activity, isDark, "전체 기간 적용") {
            updateTs(0L)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        parent.addView(btnRow2)
    }

    private fun showAddDialog(activity: Activity, isDark: Boolean, onSaved: () -> Unit) {
        val labelColor = if (isDark) Color.parseColor("#E5E7EB") else Color.parseColor("#374151")
        var selectedBaseTs = Calendar.getInstance().apply {
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val scroll = ScrollView(activity)
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(CommonUi.dp(activity, 18), CommonUi.dp(activity, 14), CommonUi.dp(activity, 18), CommonUi.dp(activity, 10))
        }

        fun addField(label: String, hintStr: String, isSignedNumber: Boolean = false): EditText {
            box.addView(TextView(activity).apply {
                text = label
                textSize = CommonUi.sp(activity, 12f)
                setTextColor(labelColor)
                setTypeface(null, Typeface.BOLD)
                setPadding(0, CommonUi.dp(activity, 6), 0, CommonUi.dp(activity, 3))
            })
            val edit = EditText(activity).apply {
                hint = hintStr
                textSize = CommonUi.sp(activity, 14f)
                if (isSignedNumber) {
                    inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
                }
                CommonUi.styleDialogEditText(activity, this, isDark)
            }
            box.addView(edit)
            return edit
        }

        val nameEdit = addField("통장 이름", "예: 월급 통장, 생활비 통장, 여가 통장")
        val instEdit = addField("은행 / 증권사", "예: 토스뱅크, 국민은행, 한국투자증권")
        val initBalEdit = addField("시작 잔액 (원)", "숫자만 입력 (예: 1000000)", isSignedNumber = true)

        addBaseTimestampPickerSection(activity, isDark, box, labelColor, selectedBaseTs) { newTs ->
            selectedBaseTs = newTs
        }

        val kwEdit = addField("자동 매칭 키워드 (쉼표로 구분)", "예: 생활비, 토뱅, 이정*")

        scroll.addView(box)

        AlertDialog.Builder(activity, CommonUi.getDialogTheme(isDark))
            .setTitle("계좌 추가")
            .setView(scroll)
            .setPositiveButton("저장") { _, _ ->
                val name = nameEdit.text.toString().trim()
                val inst = instEdit.text.toString().trim()
                val initBal = initBalEdit.text.toString().trim().toLongOrNull() ?: 0L
                val kw = kwEdit.text.toString().trim().ifEmpty { name }
                if (name.isNotEmpty()) {
                    val beforeIds = LedgerStorage.getAccounts(activity).map { it.id }.toSet()
                    LedgerStorage.addAccount(activity, name, inst, initBal, kw, "")
                    val afterAccounts = LedgerStorage.getAccounts(activity)
                    val newAccId = afterAccounts.firstOrNull { !beforeIds.contains(it.id) }?.id
                        ?: afterAccounts.lastOrNull()?.id.orEmpty()
                    if (newAccId.isNotEmpty()) {
                        setAccountBaseTimestamp(activity, newAccId, selectedBaseTs)
                    }
                    onSaved()
                } else {
                    Toast.makeText(activity, "통장 이름을 입력해 주세요.", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun showEditDialog(
        activity: Activity,
        isDark: Boolean,
        account: AccountItem,
        onDeleted: () -> Unit,
        onSaved: () -> Unit
    ) {
        val labelColor = if (isDark) Color.parseColor("#E5E7EB") else Color.parseColor("#374151")
        var selectedBaseTs = getAccountBaseTimestamp(activity, account.id)

        val scroll = ScrollView(activity)
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(CommonUi.dp(activity, 18), CommonUi.dp(activity, 14), CommonUi.dp(activity, 18), CommonUi.dp(activity, 10))
        }

        fun addField(label: String, initial: String, isSignedNumber: Boolean = false): EditText {
            box.addView(TextView(activity).apply {
                text = label
                textSize = CommonUi.sp(activity, 12f)
                setTextColor(labelColor)
                setTypeface(null, Typeface.BOLD)
                setPadding(0, CommonUi.dp(activity, 6), 0, CommonUi.dp(activity, 3))
            })
            val edit = EditText(activity).apply {
                setText(initial)
                textSize = CommonUi.sp(activity, 14f)
                if (isSignedNumber) {
                    inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
                }
                CommonUi.styleDialogEditText(activity, this, isDark)
            }
            box.addView(edit)
            return edit
        }

        val nameEdit = addField("통장 이름", account.name)
        val instEdit = addField("은행 / 증권사", account.institution)
        val initBalEdit = addField("시작 잔액 (원)", account.initialBalance.toString(), isSignedNumber = true)

        addBaseTimestampPickerSection(activity, isDark, box, labelColor, selectedBaseTs) { newTs ->
            selectedBaseTs = newTs
        }

        val kwEdit = addField("자동 매칭 키워드 (쉼표로 구분)", account.keywords)

        var dialogRef: AlertDialog? = null
        val deleteBtn = CommonUi.makePillButton(activity, isDark, "계좌 삭제", isActive = false) {
            AlertDialog.Builder(activity, CommonUi.getDialogTheme(isDark))
                .setTitle("계좌 삭제")
                .setMessage("\"${account.name}\" 계좌를 삭제할까요?")
                .setPositiveButton("삭제") { _, _ ->
                    LedgerStorage.removeAccount(activity, account.id)
                    removeAccountBaseTimestamp(activity, account.id)
                    dialogRef?.dismiss()
                    onDeleted()
                }
                .setNegativeButton("취소", null)
                .show()
        }.apply {
            setTextColor(Color.parseColor("#E56B6F"))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = CommonUi.dp(activity, 14) }
        }
        box.addView(deleteBtn)

        scroll.addView(box)

        dialogRef = AlertDialog.Builder(activity, CommonUi.getDialogTheme(isDark))
            .setTitle("계좌 정보 수정")
            .setView(scroll)
            .setPositiveButton("저장") { _, _ ->
                val name = nameEdit.text.toString().trim()
                if (name.isEmpty()) {
                    Toast.makeText(activity, "통장 이름을 입력해 주세요.", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val inst = instEdit.text.toString().trim()
                val initBal = initBalEdit.text.toString().trim().toLongOrNull() ?: account.initialBalance
                val kw = kwEdit.text.toString().trim().ifEmpty { name }
                LedgerStorage.updateAccount(activity, account.id, name, inst, initBal, kw, "")
                setAccountBaseTimestamp(activity, account.id, selectedBaseTs)
                onSaved()
            }
            .setNegativeButton("취소", null)
            .show()
    }
}
