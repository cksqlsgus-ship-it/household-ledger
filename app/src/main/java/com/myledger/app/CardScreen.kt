// ===== [카드 탭 화면 및 카드 추가/수정/납부정산 창] =====
package com.myledger.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class CardCalculatedSummary(
    val pendingTotal: Long,
    val pendingCount: Int,
    val confirmedTotal: Long,
    val confirmedCount: Int,
    val matchedRecords: List<JSONObject>,
    val pendingRecords: List<JSONObject>,
    val confirmedRecords: List<JSONObject>
)

object CardScreen {

    private var detailFilterMode = "all"

    private fun formatPaymentDayLabel(day: Int): String {
        return if (day <= 0 || day >= 31) "매달 말일" else "매달 ${day.coerceIn(1, 30)}일"
    }

    private fun extractCardTokens(card: CardItem): List<String> {
        return mutableListOf<String>().apply {
            if (card.name.isNotBlank()) add(card.name.trim().lowercase(Locale.KOREA))
            if (card.issuer.isNotBlank()) add(card.issuer.trim().lowercase(Locale.KOREA))
            card.keywords.split(",", "\n", "|")
                .map { it.trim().lowercase(Locale.KOREA) }
                .filter { it.isNotEmpty() }
                .forEach { add(it) }
        }.distinct()
    }

    fun isRecordMatchedToCard(obj: JSONObject, card: CardItem): Boolean {
        val payMethod = obj.optString("paymentMethod", "").trim().lowercase(Locale.KOREA)
        val tokens = extractCardTokens(card)
        if (tokens.isEmpty()) return false

        if (payMethod.isNotEmpty()) {
            val cardNameLower = card.name.trim().lowercase(Locale.KOREA)
            if (payMethod == cardNameLower) return true
            return tokens.any { tok ->
                LedgerStorage.matchesWildcardToken(payMethod, tok) ||
                    (tok.length >= 2 && tok.contains(payMethod))
            }
        }

        val fromAcc = obj.optString("fromAccount", "").trim().lowercase(Locale.KOREA)
        val raw = obj.optString("raw", "").trim().lowercase(Locale.KOREA)
        val kwTokens = card.keywords.split(",", "\n", "|")
            .map { it.trim().lowercase(Locale.KOREA) }
            .filter { it.isNotEmpty() }
            .ifEmpty { listOf(card.name.trim().lowercase(Locale.KOREA)) }

        val hay = "$fromAcc $raw"
        return kwTokens.any { tok -> LedgerStorage.matchesWildcardToken(hay, tok) }
    }

    fun calculateCardMetrics(context: Context, card: CardItem): CardCalculatedSummary {
        val records = LedgerStorage.getRecords(context)
        val matched = mutableListOf<JSONObject>()
        val pendingList = mutableListOf<JSONObject>()
        val confirmedList = mutableListOf<JSONObject>()

        var pendingTotal = 0L
        var confirmedTotal = 0L

        for (i in 0 until records.length()) {
            val obj = records.optJSONObject(i) ?: continue
            val type = obj.optString("type", "exp")
            if (type == "inc") continue
            if (!isRecordMatchedToCard(obj, card)) continue

            val amount = obj.optLong("amount", 0L)
            val isPending = obj.optBoolean("isPending", false)

            matched.add(obj)
            if (isPending) {
                pendingTotal += amount
                pendingList.add(obj)
            } else {
                confirmedTotal += amount
                confirmedList.add(obj)
            }
        }

        return CardCalculatedSummary(
            pendingTotal = pendingTotal,
            pendingCount = pendingList.size,
            confirmedTotal = confirmedTotal,
            confirmedCount = confirmedList.size,
            matchedRecords = matched,
            pendingRecords = pendingList,
            confirmedRecords = confirmedList
        )
    }

    private fun makeThemedSpinner(activity: Activity, isDark: Boolean, items: List<String>, selectedIndex: Int = 0): Spinner {
        val textColor = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#111827")
        val dropBg = if (isDark) Color.parseColor("#1C1C1E") else Color.WHITE
        val boxBg = if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#E5E5EA")

        val adapter = object : ArrayAdapter<String>(activity, android.R.layout.simple_spinner_item, items) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val tv = super.getView(position, convertView, parent) as TextView
                tv.setTextColor(textColor)
                tv.textSize = CommonUi.sp(activity, 14f)
                tv.setPadding(
                    CommonUi.dp(activity, 12),
                    CommonUi.dp(activity, 10),
                    CommonUi.dp(activity, 12),
                    CommonUi.dp(activity, 10)
                )
                return tv
            }

            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                val tv = super.getDropDownView(position, convertView, parent) as TextView
                tv.setTextColor(textColor)
                tv.setBackgroundColor(dropBg)
                tv.textSize = CommonUi.sp(activity, 14f)
                tv.setPadding(
                    CommonUi.dp(activity, 14),
                    CommonUi.dp(activity, 12),
                    CommonUi.dp(activity, 14),
                    CommonUi.dp(activity, 12)
                )
                return tv
            }
        }

        return Spinner(activity).apply {
            this.adapter = adapter
            background = CommonUi.roundBg(activity, boxBg, 10)
            if (selectedIndex in items.indices) {
                setSelection(selectedIndex)
            }
        }
    }

    fun render(
        activity: Activity,
        isDark: Boolean,
        container: LinearLayout,
        selectedCardId: String?,
        onSelectCard: (String?) -> Unit,
        onRefresh: () -> Unit,
        onRenderRecords: (LinearLayout, List<JSONObject>) -> Unit
    ) {
        val bgCard = if (isDark) Color.parseColor("#1C1C1E") else Color.WHITE
        val textPrimary = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#111827")
        val textSecondary = if (isDark) Color.parseColor("#98989D") else Color.parseColor("#6B7280")
        val amberColor = Color.parseColor("#F59E0B")
        val expColor = if (isDark) Color.parseColor("#E56B6F") else Color.parseColor("#C83E4D")
        val trnColor = if (isDark) Color.parseColor("#A78BFA") else Color.parseColor("#7C3AED")
        val nf = NumberFormat.getNumberInstance(Locale.KOREA)

        val cards = LedgerStorage.getCards(activity)
        val accounts = LedgerStorage.getAccounts(activity)
        val activeCard = selectedCardId?.let { id -> cards.firstOrNull { it.id == id } }

        if (activeCard != null) {
            renderDetail(
                activity = activity,
                isDark = isDark,
                container = container,
                card = activeCard,
                accounts = accounts,
                bgCard = bgCard,
                textPrimary = textPrimary,
                textSecondary = textSecondary,
                amberColor = amberColor,
                expColor = expColor,
                trnColor = trnColor,
                nf = nf,
                onBack = {
                    detailFilterMode = "all"
                    onSelectCard(null)
                },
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
            text = "카드 목록 (${cards.size}개)"
            setTextColor(textPrimary)
            textSize = CommonUi.sp(activity, 17f)
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        headerRow.addView(CommonUi.makePillButton(activity, isDark, "+ 카드 추가", isActive = true) {
            showCardDialog(activity, isDark, null, onDeleted = {}, onSaved = onRefresh)
        })
        container.addView(headerRow)

        if (cards.isEmpty()) {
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
                    text = "등록된 카드가 없습니다."
                    setTextColor(textPrimary)
                    textSize = CommonUi.sp(activity, 15f)
                    setTypeface(null, Typeface.BOLD)
                    gravity = Gravity.CENTER
                })
                addView(TextView(activity).apply {
                    text = "신용카드·체크카드를 등록하고 출금 통장을 연결한 뒤,\n양식 규칙(템플릿)에서 [결제수단]과 [납부 예정]을 선택하면\n카드별 납부 예정금을 한눈에 모아서 확인할 수 있습니다."
                    setTextColor(textSecondary)
                    textSize = CommonUi.sp(activity, 12f)
                    gravity = Gravity.CENTER
                    setPadding(0, CommonUi.dp(activity, 6), 0, 0)
                })
            })
            return
        }

        val summaries = cards.associate { it.id to calculateCardMetrics(activity, it) }
        val totalPendingAll = summaries.values.sumOf { it.pendingTotal }
        val totalPendingCnt = summaries.values.sumOf { it.pendingCount }
        val totalConfirmedAll = summaries.values.sumOf { it.confirmedTotal }

        val topSummaryCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = CommonUi.roundBg(activity, bgCard, 16)
            setPadding(
                CommonUi.dp(activity, 16),
                CommonUi.dp(activity, 14),
                CommonUi.dp(activity, 16),
                CommonUi.dp(activity, 14)
            )
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = CommonUi.dp(activity, 10) }
        }
        topSummaryCard.addView(TextView(activity).apply {
            text = "전체 카드 납부 예정금 합계 (${totalPendingCnt}건)"
            setTextColor(textSecondary)
            textSize = CommonUi.sp(activity, 12f)
            gravity = Gravity.CENTER
        })
        topSummaryCard.addView(TextView(activity).apply {
            text = "${nf.format(totalPendingAll)}원"
            setTextColor(if (totalPendingAll > 0L) amberColor else textPrimary)
            textSize = CommonUi.sp(activity, 24f)
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, CommonUi.dp(activity, 4), 0, CommonUi.dp(activity, 4))
        })
        topSummaryCard.addView(TextView(activity).apply {
            text = "확정 결제 합계 ${nf.format(totalConfirmedAll)}원"
            setTextColor(textSecondary)
            textSize = CommonUi.sp(activity, 12f)
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
        })
        container.addView(topSummaryCard)

        val widthDp = (activity.resources.displayMetrics.widthPixels / activity.resources.displayMetrics.density).toInt()
        val columns = if (widthDp >= 600) 2 else 1

        var idx = 0
        while (idx < cards.size) {
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = CommonUi.dp(activity, 10) }
            }

            for (col in 0 until columns) {
                val cIdx = idx + col
                if (cIdx < cards.size) {
                    val card = cards[cIdx]
                    val sum = summaries[card.id] ?: calculateCardMetrics(activity, card)
                    val linkedAcc = accounts.firstOrNull { it.id == card.linkedAccountId }
                    val typeBadge = if (card.cardType == "debit") {
                        "체크카드"
                    } else {
                        "신용 · ${formatPaymentDayLabel(card.paymentDay)}"
                    }

                    val itemCard = LinearLayout(activity).apply {
                        orientation = LinearLayout.VERTICAL
                        background = CommonUi.roundBg(activity, bgCard, 16)
                        setPadding(
                            CommonUi.dp(activity, 16),
                            CommonUi.dp(activity, 15),
                            CommonUi.dp(activity, 16),
                            CommonUi.dp(activity, 15)
                        )
                        minimumHeight = CommonUi.dp(activity, 126)
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            if (columns > 1 && col == 0) rightMargin = CommonUi.dp(activity, 8)
                        }
                        setOnClickListener {
                            detailFilterMode = "all"
                            onSelectCard(card.id)
                        }
                    }

                    val topRow = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    val cardTitle = if (card.issuer.isNotBlank()) "${card.name} · ${card.issuer}" else card.name
                    topRow.addView(TextView(activity).apply {
                        text = cardTitle
                        setTextColor(textPrimary)
                        textSize = CommonUi.sp(activity, 14f)
                        setTypeface(null, Typeface.BOLD)
                        isSingleLine = true
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    topRow.addView(TextView(activity).apply {
                        text = typeBadge
                        setTextColor(trnColor)
                        textSize = CommonUi.sp(activity, 10.5f)
                        setTypeface(null, Typeface.BOLD)
                        isSingleLine = true
                    })
                    itemCard.addView(topRow)

                    itemCard.addView(TextView(activity).apply {
                        text = "납부 예정 ${nf.format(sum.pendingTotal)}원"
                        setTextColor(if (sum.pendingTotal > 0L) amberColor else textPrimary)
                        textSize = CommonUi.sp(activity, 19.5f)
                        setTypeface(null, Typeface.BOLD)
                        isSingleLine = true
                        setPadding(0, CommonUi.dp(activity, 6), 0, CommonUi.dp(activity, 4))
                    })

                    if (linkedAcc != null) {
                        val accLabel = if (linkedAcc.institution.isNotBlank()) {
                            "${linkedAcc.name} (${linkedAcc.institution})"
                        } else {
                            linkedAcc.name
                        }
                        itemCard.addView(TextView(activity).apply {
                            text = "출금 통장: $accLabel"
                            setTextColor(textSecondary)
                            textSize = CommonUi.sp(activity, 11f)
                            isSingleLine = true
                            setPadding(0, 0, 0, CommonUi.dp(activity, 5))
                        })
                    }

                    val bottomRow = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                    }
                    bottomRow.addView(TextView(activity).apply {
                        text = "예정 ${sum.pendingCount}건"
                        setTextColor(if (sum.pendingCount > 0) amberColor else textSecondary)
                        textSize = CommonUi.sp(activity, 11.5f)
                        setTypeface(null, Typeface.BOLD)
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    bottomRow.addView(TextView(activity).apply {
                        text = "확정 ${nf.format(sum.confirmedTotal)}원"
                        setTextColor(expColor)
                        textSize = CommonUi.sp(activity, 11.5f)
                        setTypeface(null, Typeface.BOLD)
                    })
                    itemCard.addView(bottomRow)

                    row.addView(itemCard)
                } else {
                    row.addView(View(activity).apply {
                        layoutParams = LinearLayout.LayoutParams(0, CommonUi.dp(activity, 126), 1f).apply {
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
        card: CardItem,
        accounts: List<AccountItem>,
        bgCard: Int,
        textPrimary: Int,
        textSecondary: Int,
        amberColor: Int,
        expColor: Int,
        trnColor: Int,
        nf: NumberFormat,
        onBack: () -> Unit,
        onRefresh: () -> Unit,
        onRenderRecords: (LinearLayout, List<JSONObject>) -> Unit
    ) {
        val summary = calculateCardMetrics(activity, card)
        val linkedAcc = accounts.firstOrNull { it.id == card.linkedAccountId }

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
        if (summary.pendingCount > 0) {
            topBar.addView(CommonUi.makePillButton(activity, isDark, "납부 완료 처리", isActive = true) {
                showSettlePendingDialog(activity, isDark, card, linkedAcc, summary, nf, onRefresh)
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = CommonUi.dp(activity, 6) }
            })
        }
        topBar.addView(CommonUi.makePillButton(activity, isDark, "정보 수정") {
            showCardDialog(activity, isDark, card, onDeleted = onBack, onSaved = onRefresh)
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

        val typeStr = if (card.cardType == "debit") {
            "체크카드"
        } else {
            "신용카드 · ${formatPaymentDayLabel(card.paymentDay)}"
        }
        val titleStr = if (card.issuer.isNotBlank()) "${card.name} · ${card.issuer} ($typeStr)" else "${card.name} ($typeStr)"
        detailSummaryCard.addView(TextView(activity).apply {
            text = titleStr
            setTextColor(textSecondary)
            textSize = CommonUi.sp(activity, 12.5f)
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
        })

        detailSummaryCard.addView(TextView(activity).apply {
            text = "납부 예정 ${nf.format(summary.pendingTotal)}원"
            setTextColor(if (summary.pendingTotal > 0L) amberColor else textPrimary)
            textSize = CommonUi.sp(activity, 24f)
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, CommonUi.dp(activity, 4), 0, CommonUi.dp(activity, 6))
        })

        val subRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        subRow.addView(TextView(activity).apply {
            text = "예정 ${summary.pendingCount}건"
            setTextColor(amberColor)
            textSize = CommonUi.sp(activity, 12.5f)
            setTypeface(null, Typeface.BOLD)
            setPadding(CommonUi.dp(activity, 10), 0, CommonUi.dp(activity, 10), 0)
        })
        subRow.addView(TextView(activity).apply {
            text = "확정 ${nf.format(summary.confirmedTotal)}원 (${summary.confirmedCount}건)"
            setTextColor(expColor)
            textSize = CommonUi.sp(activity, 12.5f)
            setTypeface(null, Typeface.BOLD)
            setPadding(CommonUi.dp(activity, 10), 0, CommonUi.dp(activity, 10), 0)
        })
        detailSummaryCard.addView(subRow)

        val linkedAccLabel = linkedAcc?.let {
            if (it.institution.isNotBlank()) "${it.name} (${it.institution})" else it.name
        } ?: "연결 통장 없음"
        detailSummaryCard.addView(TextView(activity).apply {
            text = "출금 통장: $linkedAccLabel · 키워드: ${card.keywords}"
            setTextColor(trnColor)
            textSize = CommonUi.sp(activity, 11f)
            gravity = Gravity.CENTER
            setPadding(0, CommonUi.dp(activity, 8), 0, 0)
        })
        container.addView(detailSummaryCard)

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
        filterRow.addView(CommonUi.makePillButton(activity, isDark, "확정 (${summary.confirmedCount})", detailFilterMode == "confirmed") {
            detailFilterMode = "confirmed"
            onRefresh()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        container.addView(filterRow)

        val targetRecords = when (detailFilterMode) {
            "pending" -> summary.pendingRecords
            "confirmed" -> summary.confirmedRecords
            else -> summary.matchedRecords
        }

        container.addView(TextView(activity).apply {
            text = "카드 결제 내역 ${targetRecords.size}건 (눌러서 세부 품목 · 납부 예정 수정)"
            setTextColor(textSecondary)
            textSize = CommonUi.sp(activity, 12f)
            setTypeface(null, Typeface.BOLD)
            setPadding(CommonUi.dp(activity, 4), CommonUi.dp(activity, 2), CommonUi.dp(activity, 4), CommonUi.dp(activity, 6))
        })

        onRenderRecords(container, targetRecords)
    }

    private fun showSettlePendingDialog(
        activity: Activity,
        isDark: Boolean,
        card: CardItem,
        linkedAccount: AccountItem?,
        summary: CardCalculatedSummary,
        nf: NumberFormat,
        onSaved: () -> Unit
    ) {
        val pendingIds = summary.pendingRecords
            .map { it.optString("id", "").trim() }
            .filter { it.isNotEmpty() }
            .toSet()
        if (pendingIds.isEmpty()) return

        val accDesc = linkedAccount?.name ?: "연결 통장 없음"
        val msg = "${card.name}의 납부 예정 ${summary.pendingCount}건 (총 ${nf.format(summary.pendingTotal)}원)을 납부 완료 처리할까요?\n\n" +
            "• [완료 + 통장 출금 기록]: 연결 통장($accDesc)에서 오늘 날짜로 이체 1건을 기록하고 예정금을 0원으로 정산합니다.\n" +
            "• [예정만 해제]: 이미 통장 출금 알림이 기록된 경우, 중복 출금 없이 예정 표시만 완료로 전환합니다."

        val builder = AlertDialog.Builder(activity, CommonUi.getDialogTheme(isDark))
            .setTitle("카드 납부 완료 처리")
            .setMessage(msg)
            .setNegativeButton("취소", null)
            .setNeutralButton("예정만 해제") { _, _ ->
                LedgerStorage.setRecordsPendingState(activity, pendingIds, isPending = false, cardSettled = true)
                onSaved()
                Toast.makeText(activity, "${card.name} 납부 예정 ${pendingIds.size}건을 완료 처리했습니다.", Toast.LENGTH_SHORT).show()
            }

        if (linkedAccount != null) {
            builder.setPositiveButton("완료 + 통장 출금 기록") { _, _ ->
                LedgerStorage.setRecordsPendingState(activity, pendingIds, isPending = false, cardSettled = true)
                val nowTs = System.currentTimeMillis()
                val dateStr = SimpleDateFormat("MM/dd HH:mm", Locale.KOREA).format(Date(nowTs))
                val fromName = if (linkedAccount.institution.isNotBlank() && !linkedAccount.name.contains(linkedAccount.institution)) {
                    "${linkedAccount.name} (${linkedAccount.institution})"
                } else {
                    linkedAccount.name
                }
                LedgerStorage.addManualRecordWithDate(
                    context = activity,
                    type = "trn",
                    category = "고정 지출",
                    merchant = "${card.name} 대금 납부",
                    fromAccount = fromName,
                    toAccount = card.name,
                    item = "• [고정 지출] ${card.name} 대금 정산 (${summary.pendingCount}건) : ${nf.format(summary.pendingTotal)}원",
                    quantity = "${summary.pendingCount}건",
                    amount = summary.pendingTotal,
                    dateStr = dateStr,
                    timestamp = nowTs,
                    title = "${card.name} 카드대금",
                    paymentMethod = "",
                    isPending = false,
                    cardSettled = false
                )
                onSaved()
                Toast.makeText(activity, "${linkedAccount.name}에서 ${nf.format(summary.pendingTotal)}원 출금 및 정산 완료!", Toast.LENGTH_LONG).show()
            }
        }
        builder.show()
    }

    private fun showCardDialog(
        activity: Activity,
        isDark: Boolean,
        existing: CardItem?,
        onDeleted: () -> Unit,
        onSaved: () -> Unit
    ) {
        val labelColor = if (isDark) Color.parseColor("#E5E7EB") else Color.parseColor("#374151")
        val accounts = LedgerStorage.getAccounts(activity)

        val scroll = ScrollView(activity)
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                CommonUi.dp(activity, 18),
                CommonUi.dp(activity, 14),
                CommonUi.dp(activity, 18),
                CommonUi.dp(activity, 10)
            )
        }

        fun addField(label: String, initial: String, hintStr: String): EditText {
            box.addView(TextView(activity).apply {
                text = label
                textSize = CommonUi.sp(activity, 12f)
                setTextColor(labelColor)
                setTypeface(null, Typeface.BOLD)
                setPadding(0, CommonUi.dp(activity, 6), 0, CommonUi.dp(activity, 3))
            })
            val edit = EditText(activity).apply {
                setText(initial)
                hint = hintStr
                textSize = CommonUi.sp(activity, 14f)
                CommonUi.styleDialogEditText(activity, this, isDark)
            }
            box.addView(edit)
            return edit
        }

        val nameEdit = addField("카드 이름", existing?.name ?: "", "예: 국민 톡톡카드, 현대카드 ZERO")
        val issuerEdit = addField("카드사", existing?.issuer ?: "", "예: KB국민, 현대카드, 삼성카드")

        box.addView(TextView(activity).apply {
            text = "카드 종류"
            textSize = CommonUi.sp(activity, 12f)
            setTextColor(labelColor)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, CommonUi.dp(activity, 8), 0, CommonUi.dp(activity, 3))
        })
        val typeSpinner = makeThemedSpinner(
            activity,
            isDark,
            listOf("신용카드 (납부 예정금 집계)", "체크카드"),
            if (existing?.cardType == "debit") 1 else 0
        )
        box.addView(typeSpinner)

        val payDayLabel = TextView(activity).apply {
            text = "매월 결제일 (신용카드)"
            textSize = CommonUi.sp(activity, 12f)
            setTextColor(labelColor)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, CommonUi.dp(activity, 8), 0, CommonUi.dp(activity, 3))
        }
        val dayItems = (1..30).map { "${it}일" } + listOf("말일")
        val initDayIdx = existing?.let {
            if (it.paymentDay <= 0 || it.paymentDay >= 31) 30 else (it.paymentDay - 1).coerceIn(0, 29)
        } ?: 13
        val payDaySpinner = makeThemedSpinner(activity, isDark, dayItems, initDayIdx)
        box.addView(payDayLabel)
        box.addView(payDaySpinner)

        fun updatePayDayVis(pos: Int) {
            val vis = if (pos == 0) View.VISIBLE else View.GONE
            payDayLabel.visibility = vis
            payDaySpinner.visibility = vis
        }
        updatePayDayVis(if (existing?.cardType == "debit") 1 else 0)
        typeSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                updatePayDayVis(position)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        box.addView(TextView(activity).apply {
            text = "연결 출금 통장 (이 카드의 납부 예정금이 해당 통장에도 표시됨)"
            textSize = CommonUi.sp(activity, 12f)
            setTextColor(labelColor)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, CommonUi.dp(activity, 8), 0, CommonUi.dp(activity, 3))
        })
        val accountLabels = listOf("연결 통장 없음") + accounts.map { acc ->
            if (acc.institution.isNotBlank()) "${acc.name} · ${acc.institution}" else acc.name
        }
        val initAccIdx = existing?.linkedAccountId?.let { id ->
            val found = accounts.indexOfFirst { it.id == id }
            if (found >= 0) found + 1 else 0
        } ?: 0
        val accountSpinner = makeThemedSpinner(activity, isDark, accountLabels, initAccIdx)
        box.addView(accountSpinner)

        val kwEdit = addField("자동 매칭 키워드 (쉼표로 구분)", existing?.keywords ?: "", "예: 국민카드, 톡톡, 1234")

        var dialogRef: AlertDialog? = null
        if (existing != null) {
            val deleteBtn = CommonUi.makePillButton(activity, isDark, "카드 삭제", isActive = false) {
                AlertDialog.Builder(activity, CommonUi.getDialogTheme(isDark))
                    .setTitle("카드 삭제")
                    .setMessage("\"${existing.name}\" 카드를 삭제할까요?")
                    .setPositiveButton("삭제") { _, _ ->
                        LedgerStorage.removeCard(activity, existing.id)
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
        }

        scroll.addView(box)

        dialogRef = AlertDialog.Builder(activity, CommonUi.getDialogTheme(isDark))
            .setTitle(if (existing == null) "카드 추가" else "카드 정보 수정")
            .setView(scroll)
            .setPositiveButton("저장") { _, _ ->
                val name = nameEdit.text.toString().trim()
                if (name.isEmpty()) {
                    Toast.makeText(activity, "카드 이름을 입력해 주세요.", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val issuer = issuerEdit.text.toString().trim()
                val cardType = if (typeSpinner.selectedItemPosition == 1) "debit" else "credit"
                val payDay = if (payDaySpinner.selectedItemPosition == 30) 0 else (payDaySpinner.selectedItemPosition + 1)
                val accPos = accountSpinner.selectedItemPosition
                val linkedAccId = if (accPos in 1..accounts.size) accounts[accPos - 1].id else ""
                val kw = kwEdit.text.toString().trim().ifEmpty { name }

                if (existing == null) {
                    LedgerStorage.addCard(activity, name, issuer, cardType, payDay, linkedAccId, kw)
                } else {
                    LedgerStorage.updateCard(activity, existing.id, name, issuer, cardType, payDay, linkedAccId, kw)
                }
                onSaved()
            }
            .setNegativeButton("취소", null)
            .show()
    }
}
