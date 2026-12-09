// ===== [계좌 탭 화면 및 계좌 추가/수정 창] =====
package com.myledger.app

import android.app.Activity
import android.app.AlertDialog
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
import java.util.Locale

object GyejwaScreen {

    private const val PREF_RULE_ACCOUNT_LINK = "ledger_fixed_rule_account_link_prefs"
    private const val KEY_LINK_MAP = "rule_to_account_id_map"

    private fun loadLinkMap(context: Context): JSONObject {
        val prefs = context.getSharedPreferences(PREF_RULE_ACCOUNT_LINK, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_LINK_MAP, "{}").orEmpty()
        return try {
            JSONObject(raw)
        } catch (_: Exception) {
            JSONObject()
        }
    }

    private fun saveLinkMap(context: Context, map: JSONObject) {
        val prefs = context.getSharedPreferences(PREF_RULE_ACCOUNT_LINK, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_LINK_MAP, map.toString()).apply()
    }

    fun getLinkedAccountId(context: Context, ruleId: String): String {
        if (ruleId.isBlank()) return ""
        return loadLinkMap(context).optString(ruleId, "").trim()
    }

    fun setLinkedAccountId(context: Context, ruleId: String, accountId: String) {
        if (ruleId.isBlank()) return
        val map = loadLinkMap(context)
        val cleanAccId = accountId.trim()
        if (cleanAccId.isEmpty()) {
            map.remove(ruleId)
        } else {
            map.put(ruleId, cleanAccId)
        }
        saveLinkMap(context, map)
    }

    fun removeLinkedAccountId(context: Context, ruleId: String) {
        if (ruleId.isBlank()) return
        val map = loadLinkMap(context)
        if (map.has(ruleId)) {
            map.remove(ruleId)
            saveLinkMap(context, map)
        }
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
        val fromLower = rule.fromAccount.trim().lowercase(Locale.KOREA)
        if (fromLower.isEmpty()) return false

        val accTokens = mutableListOf<String>().apply {
            if (account.name.isNotBlank()) add(account.name.trim().lowercase(Locale.KOREA))
            if (account.institution.isNotBlank()) add(account.institution.trim().lowercase(Locale.KOREA))
            account.keywords.split(",", "\n", "|")
                .map { it.trim().lowercase(Locale.KOREA) }
                .filter { it.isNotEmpty() }
                .forEach { add(it) }
        }.distinct()

        return accTokens.any { tok -> fromLower.contains(tok) || tok.contains(fromLower) }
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

    fun render(
        activity: Activity,
        isDark: Boolean,
        container: LinearLayout,
        selectedAccountId: String?,
        onSelectAccount: (String?) -> Unit,
        onOpenAutoTransfer: (AccountItem) -> Unit,
        onRefresh: () -> Unit,
        onRenderRecords: (LinearLayout, List<JSONObject>) -> Unit
    ) {
        val bgCard = if (isDark) Color.parseColor("#1C1C1E") else Color.WHITE
        val textPrimary = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#111827")
        val textSecondary = if (isDark) Color.parseColor("#98989D") else Color.parseColor("#6B7280")
        val incColor = if (isDark) Color.parseColor("#6495ED") else Color.parseColor("#2563EB")
        val expColor = if (isDark) Color.parseColor("#E56B6F") else Color.parseColor("#C83E4D")
        val trnColor = if (isDark) Color.parseColor("#A78BFA") else Color.parseColor("#7C3AED")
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
                trnColor = trnColor,
                nf = nf,
                onBack = { onSelectAccount(null) },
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
                    text = "월급 통장, 생활비 통장, 여가 통장, 고정지출 통장 등을 추가하고\n시작 잔액을 입력해 통장별 흐름을 관리해 보세요."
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
                    val summary = LedgerStorage.calculateAccountSummary(activity, acc)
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
                        setOnClickListener { onSelectAccount(acc.id) }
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
                        setPadding(0, CommonUi.dp(activity, 6), 0, CommonUi.dp(activity, 8))
                    })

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
        trnColor: Int,
        nf: NumberFormat,
        onBack: () -> Unit,
        onOpenAutoTransfer: () -> Unit,
        onRefresh: () -> Unit,
        onRenderRecords: (LinearLayout, List<JSONObject>) -> Unit
    ) {
        val summary = LedgerStorage.calculateAccountSummary(activity, account)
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
        topBar.addView(CommonUi.makePillButton(activity, isDark, "키워드 수정") {
            showKeywordsDialog(activity, isDark, account, onRefresh)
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

        detailSummaryCard.addView(TextView(activity).apply {
            text = "시작 잔액 ${nf.format(account.initialBalance)}원 · 키워드: ${account.keywords}"
            setTextColor(textSecondary)
            textSize = CommonUi.sp(activity, 11f)
            gravity = Gravity.CENTER
            setPadding(0, CommonUi.dp(activity, 8), 0, 0)
        })

        if (account.autoTransferNote.isNotBlank()) {
            detailSummaryCard.addView(TextView(activity).apply {
                text = "자동이체 메모: ${account.autoTransferNote}"
                setTextColor(trnColor)
                textSize = CommonUi.sp(activity, 11.5f)
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(0, CommonUi.dp(activity, 4), 0, 0)
            })
        }
        container.addView(detailSummaryCard)

        container.addView(TextView(activity).apply {
            text = "계좌 결제·이체 내역 ${summary.matchedRecords.size}건 (눌러서 세부 품목 · 수정)"
            setTextColor(textSecondary)
            textSize = CommonUi.sp(activity, 12f)
            setTypeface(null, Typeface.BOLD)
            setPadding(CommonUi.dp(activity, 4), CommonUi.dp(activity, 4), CommonUi.dp(activity, 4), CommonUi.dp(activity, 6))
        })

        onRenderRecords(container, summary.matchedRecords)
    }

    private fun showAddDialog(activity: Activity, isDark: Boolean, onSaved: () -> Unit) {
        val labelColor = if (isDark) Color.parseColor("#E5E7EB") else Color.parseColor("#374151")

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
        val kwEdit = addField("자동 매칭 키워드 (쉼표로 구분)", "예: 생활비, 토뱅, 이정*")
        val autoNoteEdit = addField("자동이체 설정 메모 (선택)", "예: 매월 25일 월급통장에서 80만원 입금")

        scroll.addView(box)

        AlertDialog.Builder(activity, CommonUi.getDialogTheme(isDark))
            .setTitle("계좌 추가")
            .setView(scroll)
            .setPositiveButton("저장") { _, _ ->
                val name = nameEdit.text.toString().trim()
                val inst = instEdit.text.toString().trim()
                val initBal = initBalEdit.text.toString().trim().toLongOrNull() ?: 0L
                val kw = kwEdit.text.toString().trim().ifEmpty { name }
                val note = autoNoteEdit.text.toString().trim()
                if (name.isNotEmpty()) {
                    LedgerStorage.addAccount(activity, name, inst, initBal, kw, note)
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
        val kwEdit = addField("자동 매칭 키워드", account.keywords)
        val autoNoteEdit = addField("자동이체 설정 메모", account.autoTransferNote)

        var dialogRef: AlertDialog? = null
        val deleteBtn = CommonUi.makePillButton(activity, isDark, "계좌 삭제", isActive = false) {
            AlertDialog.Builder(activity, CommonUi.getDialogTheme(isDark))
                .setTitle("계좌 삭제")
                .setMessage("\"${account.name}\" 계좌를 삭제할까요?")
                .setPositiveButton("삭제") { _, _ ->
                    LedgerStorage.removeAccount(activity, account.id)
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
                val note = autoNoteEdit.text.toString().trim()
                LedgerStorage.updateAccount(activity, account.id, name, inst, initBal, kw, note)
                onSaved()
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun showKeywordsDialog(activity: Activity, isDark: Boolean, account: AccountItem, onSaved: () -> Unit) {
        val labelColor = if (isDark) Color.parseColor("#E5E7EB") else Color.parseColor("#374151")

        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(CommonUi.dp(activity, 18), CommonUi.dp(activity, 14), CommonUi.dp(activity, 18), CommonUi.dp(activity, 10))
        }
        box.addView(TextView(activity).apply {
            text = "알림/내역과 이 계좌를 연결할 키워드 (쉼표로 구분)"
            textSize = CommonUi.sp(activity, 12f)
            setTextColor(labelColor)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, CommonUi.dp(activity, 6))
        })
        val kwEdit = EditText(activity).apply {
            setText(account.keywords)
            hint = "예: 생활비, 토뱅, 이정*"
            CommonUi.styleDialogEditText(activity, this, isDark)
        }
        box.addView(kwEdit)

        AlertDialog.Builder(activity, CommonUi.getDialogTheme(isDark))
            .setTitle("키워드 수정")
            .setView(box)
            .setPositiveButton("저장") { _, _ ->
                val kw = kwEdit.text.toString().trim().ifEmpty { account.name }
                LedgerStorage.updateAccount(
                    activity,
                    account.id,
                    account.name,
                    account.institution,
                    account.initialBalance,
                    kw,
                    account.autoTransferNote
                )
                onSaved()
            }
            .setNegativeButton("취소", null)
            .show()
    }
}
