// ===== [양식 규칙 추가 / 수정 창] =====
package com.myledger.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import java.text.NumberFormat
import java.util.Locale

object YangsikDialog {

    private data class ModeOption(
        val code: String,
        val koreanLabel: String
    )

    private data class FieldExtractorInputs(
        val options: List<ModeOption>,
        val spinner: Spinner,
        val valueEdit: EditText,
        val startEdit: EditText,
        val endEdit: EditText,
        val selectModeCode: String = "",
        val entitySpinner: Spinner? = null,
        val entityIds: List<String> = emptyList()
    )

    private data class ExcludeRangeDraft(
        var mode: String,
        var start: String,
        var end: String
    )

    private data class RangeRowInputs(
        val modeSpinner: Spinner,
        val startEdit: EditText,
        val endEdit: EditText
    )

    private val excludeRangeModeOptions = listOf(
        ModeOption("INC_B", "~사이 (둘 다 포함해서 지우기)"),
        ModeOption("EX", "~사이 (사이 글자만 지우기)"),
        ModeOption("INC_S", "~사이 (첫 글자 포함해서 지우기)"),
        ModeOption("INC_E", "~사이 (끝 문자 포함해서 지우기)")
    )

    private fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun Context.sp(base: Float): Float = base * LedgerStorage.getFontScale(this)
    private fun Context.roundBg(color: Int, radiusDp: Int): GradientDrawable {
        return GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
        }
    }

    private fun getDialogTheme(isDark: Boolean): Int {
        return if (isDark) {
            android.R.style.Theme_Material_Dialog_Alert
        } else {
            android.R.style.Theme_Material_Light_Dialog_Alert
        }
    }

    private fun makeThemedSpinner(context: Context, isDark: Boolean, items: List<String>, selectedIndex: Int = 0): Spinner {
        val textColor = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#111827")
        val dropBg = if (isDark) Color.parseColor("#1C1C1E") else Color.WHITE
        val boxBg = if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#E5E5EA")

        val adapter = object : ArrayAdapter<String>(context, android.R.layout.simple_spinner_item, items) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val tv = super.getView(position, convertView, parent) as TextView
                tv.setTextColor(textColor)
                tv.textSize = context.sp(14f)
                tv.setPadding(context.dp(12), context.dp(10), context.dp(12), context.dp(10))
                return tv
            }

            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                val tv = super.getDropDownView(position, convertView, parent) as TextView
                tv.setTextColor(textColor)
                tv.setBackgroundColor(dropBg)
                tv.textSize = context.sp(14f)
                tv.setPadding(context.dp(14), context.dp(12), context.dp(14), context.dp(12))
                return tv
            }
        }

        return Spinner(context).apply {
            this.adapter = adapter
            background = context.roundBg(boxBg, 10)
            if (selectedIndex in items.indices) {
                setSelection(selectedIndex)
            }
        }
    }

    private fun styleDialogEditText(context: Context, edit: EditText, isDark: Boolean) {
        val textColor = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#111827")
        val hintColor = if (isDark) Color.parseColor("#8E8E93") else Color.parseColor("#6B7280")
        val boxBg = if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#E5E5EA")
        edit.setTextColor(textColor)
        edit.setHintTextColor(hintColor)
        edit.background = context.roundBg(boxBg, 10)
        edit.setPadding(context.dp(12), context.dp(10), context.dp(12), context.dp(10))
    }

    private fun makePillButton(context: Context, isDark: Boolean, label: String, isActive: Boolean = false, onClick: () -> Unit): TextView {
        val activeBg = Color.parseColor("#B93844")
        val neutralBg = if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#E5E5EA")
        val neutralText = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#111827")

        return TextView(context).apply {
            text = if (isActive) "✓ $label" else label
            textSize = context.sp(12f)
            gravity = Gravity.CENTER
            setTypeface(null, if (isActive) Typeface.BOLD else Typeface.NORMAL)
            setTextColor(if (isActive) Color.WHITE else neutralText)
            background = context.roundBg(if (isActive) activeBg else neutralBg, 18)
            setPadding(context.dp(12), context.dp(7), context.dp(12), context.dp(7))
            setOnClickListener { onClick() }
        }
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

    private fun getResolvedFieldValue(inputs: FieldExtractorInputs): String {
        val mode = getSelectedModeCode(inputs)
        if (inputs.selectModeCode.isNotEmpty() && mode == inputs.selectModeCode) {
            val spn = inputs.entitySpinner ?: return ""
            val pos = spn.selectedItemPosition
            return inputs.entityIds.getOrElse(pos) { "" }
        }
        return inputs.valueEdit.text.toString().trim()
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

    private fun extractIncludeWordGroups(rawInclude: String): MutableList<String> {
        val groups = rawInclude.split("|", "\n")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toMutableList()
        if (groups.isEmpty()) {
            groups.add("")
        }
        return groups
    }

    private fun mergeIncludeWordGroups(groups: List<String>): String {
        return groups
            .map { group ->
                group.split(",")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .joinToString(", ")
            }
            .filter { it.isNotEmpty() }
            .joinToString(" | ")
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
                val prefix = when (r.mode) {
                    "EX" -> "[EX]"
                    "INC_S" -> "[INC_S]"
                    "INC_E" -> "[INC_E]"
                    else -> ""
                }
                parts.add("$prefix$s~$e")
            }
        }
        return parts.joinToString(", ")
    }

    private fun extractRangesFromExcludeWords(rawExclude: String): MutableList<ExcludeRangeDraft> {
        val result = mutableListOf<ExcludeRangeDraft>()
        for (tok in rawExclude.split(",", "\n", "|").map { it.trim() }.filter { it.isNotEmpty() }) {
            var mode = "INC_B"
            var body = tok
            when {
                body.startsWith("[EX]") -> {
                    mode = "EX"
                    body = body.removePrefix("[EX]")
                }
                body.startsWith("[INC_S]") -> {
                    mode = "INC_S"
                    body = body.removePrefix("[INC_S]")
                }
                body.startsWith("[INC_E]") -> {
                    mode = "INC_E"
                    body = body.removePrefix("[INC_E]")
                }
                body.startsWith("[INC_B]") -> {
                    mode = "INC_B"
                    body = body.removePrefix("[INC_B]")
                }
            }
            val idx = body.indexOf('~')
            if (idx >= 0) {
                val s = body.substring(0, idx).trim()
                val e = body.substring(idx + 1).trim()
                if (s.isNotEmpty() || e.isNotEmpty()) {
                    result.add(ExcludeRangeDraft(mode, s, e))
                }
            }
        }
        if (result.isEmpty()) {
            result.add(ExcludeRangeDraft("INC_B", "", ""))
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

    fun show(activity: Activity, existing: ParserTemplate?, onSaved: () -> Unit) {
        val isDark = LedgerStorage.isDarkMode(activity)
        val labelColor = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#111827")
        val secColor = if (isDark) Color.parseColor("#98989D") else Color.parseColor("#6B7280")
        val sectionBg = if (isDark) Color.parseColor("#232326") else Color.parseColor("#F3F4F6")
        val subCardBg = if (isDark) Color.parseColor("#1B1B1E") else Color.WHITE
        val previewBoxBg = if (isDark) Color.parseColor("#171719") else Color.WHITE
        val sidebarBg = if (isDark) Color.parseColor("#161618") else Color.parseColor("#ECECEF")

        val accounts = LedgerStorage.getAccounts(activity)
        val cards = LedgerStorage.getCards(activity)

        val metrics = activity.resources.displayMetrics
        val widthDp = (metrics.widthPixels / metrics.density).toInt()
        val heightDp = (metrics.heightPixels / metrics.density).toInt()
        val isWideFoldLayout = widthDp >= 600
        val bodyHeightPx = activity.dp((heightDp * 0.72f).toInt().coerceAtLeast(360))

        val outerRoot = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(12), activity.dp(10), activity.dp(12), activity.dp(8))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val bodyHost = LinearLayout(activity).apply {
            orientation = if (isWideFoldLayout) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                if (isWideFoldLayout) bodyHeightPx else ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val topTabScroll = HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
            visibility = if (isWideFoldLayout) View.GONE else View.VISIBLE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = activity.dp(8) }
        }
        val topTabRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topTabScroll.addView(topTabRow)

        val sideTabScroll = ScrollView(activity).apply {
            visibility = if (isWideFoldLayout) View.VISIBLE else View.GONE
            background = activity.roundBg(sidebarBg, 14)
            setPadding(activity.dp(6), activity.dp(6), activity.dp(6), activity.dp(6))
            layoutParams = LinearLayout.LayoutParams(
                activity.dp(136),
                ViewGroup.LayoutParams.MATCH_PARENT
            ).apply { rightMargin = activity.dp(10) }
        }
        val sideTabList = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        sideTabScroll.addView(sideTabList)

        val scroll = ScrollView(activity).apply {
            isFillViewport = true
            layoutParams = if (isWideFoldLayout) {
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            } else {
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, bodyHeightPx)
            }
        }

        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(2), activity.dp(2), activity.dp(2), activity.dp(8))
        }

        fun makeSectionCard(): LinearLayout {
            return LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                background = activity.roundBg(sectionBg, 14)
                setPadding(activity.dp(12), activity.dp(10), activity.dp(12), activity.dp(12))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = activity.dp(10) }
            }
        }

        fun addSectionTitle(parent: LinearLayout, title: String) {
            parent.addView(TextView(activity).apply {
                text = title
                textSize = activity.sp(13f)
                setTextColor(labelColor)
                setTypeface(null, Typeface.BOLD)
                setPadding(0, 0, 0, activity.dp(6))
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
            parent.addView(TextView(activity).apply {
                text = label
                textSize = activity.sp(11.5f)
                setTextColor(secColor)
                setTypeface(null, Typeface.BOLD)
                setPadding(0, activity.dp(4), 0, activity.dp(2))
            })
            val edit = EditText(activity).apply {
                setText(initial)
                hint = hintStr
                textSize = activity.sp(13.5f)
                if (isNumber) inputType = InputType.TYPE_CLASS_NUMBER
                if (multiLine) {
                    minLines = 4
                    isSingleLine = false
                    gravity = Gravity.TOP or Gravity.START
                }
                styleDialogEditText(activity, this, isDark)
            }
            parent.addView(edit)
            return edit
        }

        fun buildMultiRangeSection(
            parent: LinearLayout,
            sectionTitle: String,
            itemPrefix: String,
            ranges: MutableList<ExcludeRangeDraft>
        ): () -> Unit {
            val headerRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = activity.dp(8)
                    bottomMargin = activity.dp(4)
                }
            }
            headerRow.addView(TextView(activity).apply {
                text = sectionTitle
                textSize = activity.sp(11.5f)
                setTextColor(secColor)
                setTypeface(null, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })

            val rowsHost = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
            }
            val inputRows = mutableListOf<RangeRowInputs>()

            fun syncDrafts() {
                for (i in ranges.indices) {
                    if (i < inputRows.size) {
                        val pos = inputRows[i].modeSpinner.selectedItemPosition
                        ranges[i].mode = excludeRangeModeOptions.getOrElse(pos) { excludeRangeModeOptions.first() }.code
                        ranges[i].start = inputRows[i].startEdit.text.toString()
                        ranges[i].end = inputRows[i].endEdit.text.toString()
                    }
                }
            }

            fun rebuild() {
                rowsHost.removeAllViews()
                inputRows.clear()

                ranges.forEachIndexed { idx, draft ->
                    val rCard = LinearLayout(activity).apply {
                        orientation = LinearLayout.VERTICAL
                        background = activity.roundBg(subCardBg, 10)
                        setPadding(activity.dp(8), activity.dp(8), activity.dp(8), activity.dp(8))
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = activity.dp(6) }
                    }

                    val topBar = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = activity.dp(4) }
                    }
                    topBar.addView(TextView(activity).apply {
                        text = "$itemPrefix ${idx + 1}"
                        textSize = activity.sp(11f)
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(labelColor)
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    if (ranges.size > 1) {
                        topBar.addView(TextView(activity).apply {
                            text = "삭제"
                            textSize = activity.sp(11f)
                            setTypeface(null, Typeface.BOLD)
                            setTextColor(Color.parseColor("#E56B6F"))
                            setPadding(activity.dp(8), activity.dp(2), activity.dp(2), activity.dp(2))
                            setOnClickListener {
                                syncDrafts()
                                ranges.removeAt(idx)
                                rebuild()
                            }
                        })
                    }
                    rCard.addView(topBar)

                    val modeIdx = findModeIndex(excludeRangeModeOptions, draft.mode)
                    val modeSpinner = makeThemedSpinner(
                        activity,
                        isDark,
                        excludeRangeModeOptions.map { it.koreanLabel },
                        modeIdx
                    ).apply {
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = activity.dp(6) }
                    }
                    rCard.addView(modeSpinner)

                    val rangeRow = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    val exStartEdit = EditText(activity).apply {
                        setText(draft.start)
                        hint = "제외 시작 글자"
                        textSize = activity.sp(13f)
                        styleDialogEditText(activity, this, isDark)
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            rightMargin = activity.dp(4)
                        }
                    }
                    val exEndEdit = EditText(activity).apply {
                        setText(draft.end)
                        hint = "제외 끝 글자"
                        textSize = activity.sp(13f)
                        styleDialogEditText(activity, this, isDark)
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            leftMargin = activity.dp(4)
                        }
                    }
                    rangeRow.addView(exStartEdit)
                    rangeRow.addView(exEndEdit)
                    rCard.addView(rangeRow)

                    rowsHost.addView(rCard)
                    inputRows.add(RangeRowInputs(modeSpinner, exStartEdit, exEndEdit))
                }
            }

            headerRow.addView(makePillButton(activity, isDark, "+ 제외 범위 추가", isActive = true) {
                syncDrafts()
                ranges.add(ExcludeRangeDraft("INC_B", "", ""))
                rebuild()
            })

            parent.addView(headerRow)
            parent.addView(rowsHost)
            rebuild()

            return { syncDrafts() }
        }

        // 1. 기본·조건 카드
        val basicInfoCard = makeSectionCard()
        addSectionTitle(basicInfoCard, "기본 조건 및 분류")
        val nameEdit = addTextEdit(basicInfoCard, "규칙 이름", existing?.name ?: "", "예: 국민카드 결제 알림")

        val includeWordGroups = extractIncludeWordGroups(existing?.includeWords.orEmpty())
        val includeEditRows = mutableListOf<EditText>()

        val includeHeaderRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = activity.dp(8)
                bottomMargin = activity.dp(4)
            }
        }
        includeHeaderRow.addView(TextView(activity).apply {
            text = "포함 단어 (칸 안 쉼표=모두 일치 · 추가 칸=하나라도 일치)"
            textSize = activity.sp(11.5f)
            setTextColor(secColor)
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = activity.dp(6)
            }
        })

        val includeRowsHost = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }

        fun syncIncludeWordGroups() {
            for (i in includeWordGroups.indices) {
                if (i < includeEditRows.size) {
                    includeWordGroups[i] = includeEditRows[i].text.toString()
                }
            }
        }

        fun rebuildIncludeWordRows() {
            includeRowsHost.removeAllViews()
            includeEditRows.clear()

            includeWordGroups.forEachIndexed { idx, groupText ->
                val gCard = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    background = activity.roundBg(subCardBg, 10)
                    setPadding(activity.dp(8), activity.dp(8), activity.dp(8), activity.dp(8))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = activity.dp(6) }
                }

                val topBar = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = activity.dp(4) }
                }
                topBar.addView(TextView(activity).apply {
                    text = "포함 단어 ${idx + 1}"
                    textSize = activity.sp(11f)
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(labelColor)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                if (includeWordGroups.size > 1) {
                    topBar.addView(TextView(activity).apply {
                        text = "삭제"
                        textSize = activity.sp(11f)
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(Color.parseColor("#E56B6F"))
                        setPadding(activity.dp(8), activity.dp(2), activity.dp(2), activity.dp(2))
                        setOnClickListener {
                            syncIncludeWordGroups()
                            includeWordGroups.removeAt(idx)
                            rebuildIncludeWordRows()
                        }
                    })
                }
                gCard.addView(topBar)

                val gEdit = EditText(activity).apply {
                    setText(groupText)
                    hint = if (idx == 0) "예: KB국민카드, 승인" else "예: 현대카드, 결제"
                    textSize = activity.sp(13.5f)
                    styleDialogEditText(activity, this, isDark)
                }
                gCard.addView(gEdit)

                includeRowsHost.addView(gCard)
                includeEditRows.add(gEdit)
            }
        }

        includeHeaderRow.addView(makePillButton(activity, isDark, "+ 포함 단어 추가", isActive = true) {
            syncIncludeWordGroups()
            includeWordGroups.add("")
            rebuildIncludeWordRows()
        })

        basicInfoCard.addView(includeHeaderRow)
        basicInfoCard.addView(includeRowsHost)
        rebuildIncludeWordRows()

        basicInfoCard.addView(TextView(activity).apply {
            text = "종류 및 카테고리"
            textSize = activity.sp(11.5f)
            setTextColor(secColor)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, activity.dp(8), 0, activity.dp(3))
        })

        val actionKeys = listOf("exp", "inc", "trn", "delete")
        val actionLabels = listOf("- (지출)", "+ (수입)", "⇄ (이체)", "🗑 (자동삭제)")
        val initActionIdx = actionKeys.indexOf(existing?.actionType ?: "exp").coerceAtLeast(0)
        val actionSpinner = makeThemedSpinner(activity, isDark, actionLabels, initActionIdx).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = activity.dp(6) }
        }
        basicInfoCard.addView(actionSpinner)

        val normExistingCat = NotificationParser.normalizeCategory(existing?.category ?: "기타")
        val catIdx = NotificationParser.CATEGORIES.indexOf(normExistingCat).coerceAtLeast(0)
        val catSpinner = makeThemedSpinner(activity, isDark, NotificationParser.CATEGORIES, catIdx)
        basicInfoCard.addView(catSpinner)

        basicInfoCard.addView(TextView(activity).apply {
            text = "납부 예정 여부 (신용카드 결제 알림용)"
            textSize = activity.sp(11.5f)
            setTextColor(secColor)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, activity.dp(10), 0, activity.dp(4))
        })

        var isPendingOn = existing?.isPendingPayment ?: false
        val pendingToggleBtn = TextView(activity).apply {
            textSize = activity.sp(12.5f)
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setPadding(activity.dp(12), activity.dp(10), activity.dp(12), activity.dp(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        fun refreshPendingToggleVisual() {
            if (isPendingOn) {
                pendingToggleBtn.text = "✓ ⏳ 납부 예정으로 기록 (통장 잔액 미차감 · 예정금 집계)"
                pendingToggleBtn.setTextColor(Color.WHITE)
                pendingToggleBtn.background = activity.roundBg(Color.parseColor("#D97706"), 12)
            } else {
                pendingToggleBtn.text = "일반 확정 내역으로 기록 (눌러서 납부 예정으로 전환)"
                pendingToggleBtn.setTextColor(labelColor)
                pendingToggleBtn.background = activity.roundBg(
                    if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#E5E5EA"),
                    12
                )
            }
        }
        refreshPendingToggleVisual()
        pendingToggleBtn.setOnClickListener {
            isPendingOn = !isPendingOn
            refreshPendingToggleVisual()
        }
        basicInfoCard.addView(pendingToggleBtn)

        basicInfoCard.addView(TextView(activity).apply {
            text = "납부 예정을 켜면 실제 통장 잔액은 그대로 두고, 연결된 카드·통장·카테고리에서 납부 예정금으로 모아서 볼 수 있습니다."
            textSize = activity.sp(10.5f)
            setTextColor(secColor)
            setPadding(activity.dp(2), activity.dp(4), activity.dp(2), 0)
        })
        box.addView(basicInfoCard)

        // 2. 제외·범위 카드
        val excludeRanges = extractRangesFromExcludeWords(existing?.excludeWords.orEmpty())
        val initExWords = formatExcludeWordsWithoutRange(existing?.excludeWords.orEmpty())

        val excludeCard = makeSectionCard()
        addSectionTitle(excludeCard, "원본 전문 기준 제외 단어 및 범위")
        val excludeEdit = addTextEdit(excludeCard, "원본 전문 기준 제외 단어 (쉼표 구분)", initExWords, "예: 할인금액, 배송비")
        val syncExcludeRanges = buildMultiRangeSection(
            parent = excludeCard,
            sectionTitle = "원본 전문 기준 제외 범위",
            itemPrefix = "제외 범위",
            ranges = excludeRanges
        )
        box.addView(excludeCard)

        // 3. 분류·순서 카드
        val itemExcludeRanges = extractRangesFromExcludeWords(existing?.itemExcludeWords.orEmpty())
        val initItemExWords = formatExcludeWordsWithoutRange(existing?.itemExcludeWords.orEmpty())

        val orderCard = makeSectionCard()
        addSectionTitle(orderCard, "품목·가격 분류 전용 설정 및 인식 순서")
        val itemExcludeEdit = addTextEdit(
            orderCard,
            "분류 전용 제외 단어 (품목·가격 분류 시에만 적용 · 원본 유지)",
            initItemExWords,
            "예: 쿠팡가, 고객문의처, 구매상점명"
        )
        val syncItemExcludeRanges = buildMultiRangeSection(
            parent = orderCard,
            sectionTitle = "분류 전용 제외 범위",
            itemPrefix = "분류 제외 범위",
            ranges = itemExcludeRanges
        )

        var excludeItemsOn = existing?.excludeExtractedItems ?: true
        val blockEndEdit = addTextEdit(
            orderCard,
            "세부 품목 끝 기준 글자 (비우면 본문 끝까지 탐색)",
            existing?.multiItemBlockEnd ?: "",
            "예: 결제 정보 (비워두면 전체 탐색)"
        )

        val excludeItemsBtnView = TextView(activity).apply {
            text = if (excludeItemsOn) "✓ 뽑힌 품목 글자를 본문에서 지우기 (켜짐)" else "뽑힌 품목 글자를 본문에서 지우기 (꺼짐)"
            textSize = activity.sp(12f)
            setTypeface(null, Typeface.BOLD)
            setTextColor(if (excludeItemsOn) Color.WHITE else labelColor)
            background = activity.roundBg(
                if (excludeItemsOn) Color.parseColor("#B93844")
                else if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#E5E5EA"),
                12
            )
            setPadding(activity.dp(12), activity.dp(8), activity.dp(12), activity.dp(8))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = activity.dp(8)
                bottomMargin = activity.dp(8)
            }
        }
        orderCard.addView(excludeItemsBtnView)

        excludeItemsBtnView.setOnClickListener {
            excludeItemsOn = !excludeItemsOn
            excludeItemsBtnView.text = if (excludeItemsOn) "✓ 뽑힌 품목 글자를 본문에서 지우기 (켜짐)" else "뽑힌 품목 글자를 본문에서 지우기 (꺼짐)"
            excludeItemsBtnView.setTextColor(if (excludeItemsOn) Color.WHITE else labelColor)
            excludeItemsBtnView.background = activity.roundBg(
                if (excludeItemsOn) Color.parseColor("#B93844")
                else if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#E5E5EA"),
                12
            )
        }

        orderCard.addView(TextView(activity).apply {
            text = "인식 순서 (1순위 ~ 11순위 자유 선택 · 안 쓸 칸은 '선택 안 함')"
            textSize = activity.sp(11.5f)
            setTextColor(secColor)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, activity.dp(4), 0, activity.dp(6))
        })

        val orderOptionChoices = listOf(
            ModeOption("NONE", "선택 안 함"),
            ModeOption("ITEMS", "세부품목"),
            ModeOption("ITEM_AMOUNT", "세부품목가격"),
            ModeOption("ITEM_QUANTITY", "세부품목수량"),
            ModeOption("AMOUNT", "총금액"),
            ModeOption("QUANTITY", "총수량"),
            ModeOption("TIME", "알림시간"),
            ModeOption("TITLE", "제목"),
            ModeOption("MERCHANT", "결제처"),
            ModeOption("FROM_ACCOUNT", "보낸곳(통장)"),
            ModeOption("PAYMENT_METHOD", "결제수단(카드)"),
            ModeOption("TO_ACCOUNT", "받는곳(통장)")
        )
        val orderLabelsList = orderOptionChoices.map { it.koreanLabel }
        val initialOrderCodes = normalizeExtractionOrderCodes(
            existing?.extractionOrder ?: NotificationParser.DEFAULT_EXTRACTION_ORDER.joinToString(",")
        )

        val orderSpinners = mutableListOf<Spinner>()
        (0 until 11).forEach { slotIdx ->
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = activity.dp(6) }
            }

            row.addView(TextView(activity).apply {
                text = "${slotIdx + 1}순위"
                textSize = activity.sp(12f)
                setTypeface(null, Typeface.BOLD)
                setTextColor(labelColor)
                layoutParams = LinearLayout.LayoutParams(activity.dp(54), ViewGroup.LayoutParams.WRAP_CONTENT)
            })

            val initCode = initialOrderCodes.getOrElse(slotIdx) { "NONE" }
            val initChoiceIdx = orderOptionChoices.indexOfFirst { it.code == initCode }.coerceAtLeast(0)
            val spn = makeThemedSpinner(activity, isDark, orderLabelsList, initChoiceIdx).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            orderSpinners.add(spn)
            row.addView(spn)
            orderCard.addView(row)
        }
        box.addView(orderCard)

        // ===== [YangsikDialog.kt 1/2 끝 · 바로 아래 새 줄에 2/2를 이어서 붙여넣으세요] =====
        // ===== [YangsikDialog.kt 2/2 시작 · 마지막 조각] =====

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
            val spinner = makeThemedSpinner(activity, isDark, options.map { it.koreanLabel }, modeIdx)
            card.addView(spinner)

            val valueEdit = addTextEdit(card, "고정값 또는 기준 문자", initialValue, valueHint)

            val rangeRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = activity.dp(6) }
            }

            val startEdit = EditText(activity).apply {
                setText(initialStart)
                hint = startHint
                textSize = activity.sp(13f)
                styleDialogEditText(activity, this, isDark)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = activity.dp(4)
                }
            }

            val endEdit = EditText(activity).apply {
                setText(initialEnd)
                hint = endHint
                textSize = activity.sp(13f)
                styleDialogEditText(activity, this, isDark)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    leftMargin = activity.dp(4)
                }
            }

            rangeRow.addView(startEdit)
            rangeRow.addView(endEdit)
            card.addView(rangeRow)
            box.addView(card)

            return card to FieldExtractorInputs(options, spinner, valueEdit, startEdit, endEdit)
        }

        fun addEntityExtractorBlock(
            fieldLabel: String,
            options: List<ModeOption>,
            selectModeCode: String,
            entityLabelTitle: String,
            entityLabels: List<String>,
            entityIds: List<String>,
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
            val modeSpinner = makeThemedSpinner(activity, isDark, options.map { it.koreanLabel }, modeIdx)
            card.addView(modeSpinner)

            val selectContainer = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = activity.dp(6) }
            }
            selectContainer.addView(TextView(activity).apply {
                text = entityLabelTitle
                textSize = activity.sp(11.5f)
                setTextColor(secColor)
                setTypeface(null, Typeface.BOLD)
                setPadding(0, 0, 0, activity.dp(3))
            })
            val initEntityIdx = if (initialCode.trim().uppercase(Locale.KOREA) == selectModeCode) {
                entityIds.indexOf(initialValue.trim()).coerceAtLeast(0)
            } else {
                0
            }
            val entitySpinner = makeThemedSpinner(activity, isDark, entityLabels, initEntityIdx)
            selectContainer.addView(entitySpinner)
            card.addView(selectContainer)

            val textContainer = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            val initTextVal = if (initialCode.trim().uppercase(Locale.KOREA) == selectModeCode) "" else initialValue
            val valueEdit = addTextEdit(textContainer, "고정값 또는 기준 문자", initTextVal, valueHint)

            val rangeRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = activity.dp(6) }
            }
            val startEdit = EditText(activity).apply {
                setText(initialStart)
                hint = startHint
                textSize = activity.sp(13f)
                styleDialogEditText(activity, this, isDark)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = activity.dp(4)
                }
            }
            val endEdit = EditText(activity).apply {
                setText(initialEnd)
                hint = endHint
                textSize = activity.sp(13f)
                styleDialogEditText(activity, this, isDark)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    leftMargin = activity.dp(4)
                }
            }
            rangeRow.addView(startEdit)
            rangeRow.addView(endEdit)
            textContainer.addView(rangeRow)
            card.addView(textContainer)

            fun updateEntityVisibility(pos: Int) {
                val chosenCode = options.getOrElse(pos) { options.first() }.code
                val isSelect = (chosenCode == selectModeCode)
                selectContainer.visibility = if (isSelect) View.VISIBLE else View.GONE
                textContainer.visibility = if (isSelect) View.GONE else View.VISIBLE
            }
            updateEntityVisibility(modeIdx)

            modeSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    updateEntityVisibility(position)
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }

            box.addView(card)

            return card to FieldExtractorInputs(
                options = options,
                spinner = modeSpinner,
                valueEdit = valueEdit,
                startEdit = startEdit,
                endEdit = endEdit,
                selectModeCode = selectModeCode,
                entitySpinner = entitySpinner,
                entityIds = entityIds
            )
        }

        val textOptions = listOf(
            ModeOption("AUTO", "자동"),
            ModeOption("FIXED", "고정"),
            ModeOption("AFTER", "~뒤 (~다음)"),
            ModeOption("BEFORE", "~앞 (~이전)"),
            ModeOption("BETWEEN", "~사이 (두 문자 사이)"),
            ModeOption("BETWEEN_INCLUDE_START", "~사이 (첫 글자 포함)"),
            ModeOption("BETWEEN_INCLUDE_END", "~사이 (끝 문자 포함)"),
            ModeOption("BETWEEN_INCLUDE_BOTH", "~사이 (둘 다 포함)")
        )

        val accountFieldOptions = listOf(
            ModeOption("AUTO", "자동"),
            ModeOption("ACCOUNT_SELECT", "등록된 통장에서 선택"),
            ModeOption("FIXED", "고정 직접 입력"),
            ModeOption("AFTER", "~뒤 (~다음)"),
            ModeOption("BEFORE", "~앞 (~이전)"),
            ModeOption("BETWEEN", "~사이 (두 문자 사이)"),
            ModeOption("BETWEEN_INCLUDE_START", "~사이 (첫 글자 포함)"),
            ModeOption("BETWEEN_INCLUDE_END", "~사이 (끝 문자 포함)"),
            ModeOption("BETWEEN_INCLUDE_BOTH", "~사이 (둘 다 포함)")
        )

        val cardFieldOptions = listOf(
            ModeOption("AUTO", "자동"),
            ModeOption("CARD_SELECT", "등록된 카드에서 선택"),
            ModeOption("FIXED", "고정 직접 입력"),
            ModeOption("AFTER", "~뒤 (~다음)"),
            ModeOption("BEFORE", "~앞 (~이전)"),
            ModeOption("BETWEEN", "~사이 (두 문자 사이)"),
            ModeOption("BETWEEN_INCLUDE_START", "~사이 (첫 글자 포함)"),
            ModeOption("BETWEEN_INCLUDE_END", "~사이 (끝 문자 포함)"),
            ModeOption("BETWEEN_INCLUDE_BOTH", "~사이 (둘 다 포함)")
        )

        val amountOptions = listOf(
            ModeOption("FIRST", "첫 번째 금액"),
            ModeOption("LAST", "마지막 금액"),
            ModeOption("FIXED", "고정 금액"),
            ModeOption("AFTER", "~뒤 금액"),
            ModeOption("BEFORE", "~앞 금액"),
            ModeOption("BETWEEN", "~사이 금액"),
            ModeOption("BETWEEN_INCLUDE_START", "~사이 금액 (첫 글자 포함)"),
            ModeOption("BETWEEN_INCLUDE_END", "~사이 금액 (끝 문자 포함)"),
            ModeOption("BETWEEN_INCLUDE_BOTH", "~사이 금액 (둘 다 포함)")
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
            ModeOption("BETWEEN_INCLUDE_END", "~사이 금액 (끝 문자 포함)"),
            ModeOption("BETWEEN_INCLUDE_BOTH", "~사이 금액 (둘 다 포함)")
        )

        val timeOptions = listOf(
            ModeOption("AUTO", "자동 (알림 발생·현재 시간)"),
            ModeOption("FIXED", "고정 시간"),
            ModeOption("AFTER", "~뒤 시간"),
            ModeOption("BEFORE", "~앞 시간"),
            ModeOption("BETWEEN", "~사이 시간"),
            ModeOption("BETWEEN_INCLUDE_START", "~사이 시간 (첫 글자 포함)"),
            ModeOption("BETWEEN_INCLUDE_END", "~사이 시간 (끝 문자 포함)"),
            ModeOption("BETWEEN_INCLUDE_BOTH", "~사이 시간 (둘 다 포함)")
        )

        val (itemCard, itemInputs) = addExtractorBlock(
            fieldLabel = "품목 추가 기준 (같은 기준으로 반복 추출)",
            options = textOptions,
            initialCode = existing?.itemMode ?: "AUTO",
            initialValue = existing?.itemValue ?: "",
            initialStart = existing?.itemStart ?: "",
            initialEnd = existing?.itemEnd ?: "",
            valueHint = "고정 품목명 또는 ~뒤/~앞 기준 문자",
            startHint = "시작 문자 (예: 판매자)",
            endHint = "끝 문자 (예: 개)"
        )

        val itemNameIgnoreEdit = addTextEdit(
            itemCard,
            "세부품목 이름에서 무시할 단어 (쉼표 구분 · 시작~끝 범위 가능)",
            existing?.itemNameIgnoreWords ?: "",
            "예: (냉동), 로켓배송, 쿠팡(주)"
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

        val (titleCard, titleInputs) = addExtractorBlock(
            fieldLabel = "제목 추출",
            options = textOptions,
            initialCode = existing?.titleMode ?: "AUTO",
            initialValue = existing?.titleValue ?: "",
            initialStart = existing?.titleStart ?: "",
            initialEnd = existing?.titleEnd ?: "",
            valueHint = "고정 제목(예: Google Play 주문) 또는 ~뒤/~앞 기준 문자",
            startHint = "시작 문자",
            endHint = "끝 문자"
        )

        val (merchantCard, merchantInputs) = addExtractorBlock(
            fieldLabel = "결제처 추출",
            options = textOptions,
            initialCode = existing?.merchantMode ?: "AUTO",
            initialValue = existing?.merchantValue ?: "",
            initialStart = existing?.merchantStart ?: "",
            initialEnd = existing?.merchantEnd ?: "",
            valueHint = "고정 결제처(예: 쿠팡(주)) 또는 ~뒤/~앞 기준 문자",
            startHint = "시작 문자",
            endHint = "끝 문자"
        )

        val accountLabelsForSpinner = if (accounts.isEmpty()) {
            listOf("등록된 통장 없음 (계좌 탭에서 먼저 추가)")
        } else {
            accounts.map { acc ->
                if (acc.institution.isNotBlank()) "${acc.name} · ${acc.institution}" else acc.name
            }
        }
        val accountIdsForSpinner = if (accounts.isEmpty()) listOf("") else accounts.map { it.id }

        val cardLabelsForSpinner = if (cards.isEmpty()) {
            listOf("등록된 카드 없음 (카드 탭에서 먼저 추가)")
        } else {
            cards.map { c ->
                val typeTag = if (c.cardType == "debit") "체크" else "신용"
                if (c.issuer.isNotBlank()) "${c.name} · ${c.issuer} ($typeTag)" else "${c.name} ($typeTag)"
            }
        }
        val cardIdsForSpinner = if (cards.isEmpty()) listOf("") else cards.map { it.id }

        val (fromAccCard, fromAccInputs) = addEntityExtractorBlock(
            fieldLabel = "보낸 곳 (출금 통장)",
            options = accountFieldOptions,
            selectModeCode = "ACCOUNT_SELECT",
            entityLabelTitle = "출금 통장 선택 (카드 선택 시 카드에 연결된 통장이 자동 채워짐)",
            entityLabels = accountLabelsForSpinner,
            entityIds = accountIdsForSpinner,
            initialCode = existing?.fromAccountMode ?: "AUTO",
            initialValue = existing?.fromAccountValue ?: "",
            initialStart = existing?.fromAccountStart ?: "",
            initialEnd = existing?.fromAccountEnd ?: "",
            valueHint = "고정 통장명 또는 ~뒤/~앞 기준 문자",
            startHint = "시작 문자",
            endHint = "끝 문자"
        )

        val (paymentMethodCard, paymentMethodInputs) = addEntityExtractorBlock(
            fieldLabel = "결제수단 (카드)",
            options = cardFieldOptions,
            selectModeCode = "CARD_SELECT",
            entityLabelTitle = "결제 카드 선택 (카드 탭에 등록한 카드)",
            entityLabels = cardLabelsForSpinner,
            entityIds = cardIdsForSpinner,
            initialCode = existing?.paymentMethodMode ?: "AUTO",
            initialValue = existing?.paymentMethodValue ?: "",
            initialStart = existing?.paymentMethodStart ?: "",
            initialEnd = existing?.paymentMethodEnd ?: "",
            valueHint = "고정 카드명 또는 ~뒤/~앞 기준 문자",
            startHint = "시작 문자",
            endHint = "끝 문자"
        )

        val (toAccCard, toAccInputs) = addEntityExtractorBlock(
            fieldLabel = "받는 곳 (입금 통장 / 계좌)",
            options = accountFieldOptions,
            selectModeCode = "ACCOUNT_SELECT",
            entityLabelTitle = "입금 통장 선택",
            entityLabels = accountLabelsForSpinner,
            entityIds = accountIdsForSpinner,
            initialCode = existing?.toAccountMode ?: "AUTO",
            initialValue = existing?.toAccountValue ?: "",
            initialStart = existing?.toAccountStart ?: "",
            initialEnd = existing?.toAccountEnd ?: "",
            valueHint = "고정 계좌 또는 ~뒤/~앞 기준 문자",
            startHint = "시작 문자",
            endHint = "끝 문자"
        )

        val previewCard = makeSectionCard()
        addSectionTitle(previewCard, "예시 본문 테스트 (단계별 미리보기)")

        val sampleEdit = addTextEdit(
            previewCard,
            "예시 알림·영수증 본문 붙여넣기",
            "",
            "여기에 결제 알림이나 영수증 원문을 붙여넣고 '결과 미리보기 갱신'을 눌러보세요.",
            multiLine = true
        )

        fun makePreviewBox(title: String, titleColor: Int): Pair<LinearLayout, TextView> {
            val boxView = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                background = activity.roundBg(previewBoxBg, 10)
                setPadding(activity.dp(10), activity.dp(8), activity.dp(10), activity.dp(8))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = activity.dp(8) }
            }
            boxView.addView(TextView(activity).apply {
                text = title
                textSize = activity.sp(11.5f)
                setTypeface(null, Typeface.BOLD)
                setTextColor(titleColor)
            })
            val outView = TextView(activity).apply {
                text = "예시 본문을 입력하고 버튼을 누르면 표시됩니다."
                textSize = activity.sp(12f)
                setTextColor(labelColor)
                setPadding(0, activity.dp(4), 0, 0)
            }
            boxView.addView(outView)
            return boxView to outView
        }

        val (cleanedResultBox, cleanedOutputView) = makePreviewBox(
            "1. 원본 제외 후 본문",
            Color.parseColor("#A78BFA")
        )
        val (itemExcludedResultBox, itemExcludedOutputView) = makePreviewBox(
            "2. 분류 전용 제외 후 본문 (품목 추출 직전)",
            Color.parseColor("#F59E0B")
        )
        val (rawResultBox, rawOutputView) = makePreviewBox(
            "3. 품목·가격·수량 추출 후 남은 본문",
            Color.parseColor("#6495ED")
        )
        val (parsedResultBox, parsedOutputView) = makePreviewBox(
            "4. 결과 (추출된 결제 정보 및 개별 세부 품목)",
            Color.parseColor("#34D399")
        )

        fun collectSelectedOrderCodes(): String {
            return orderSpinners
                .map { spn -> orderOptionChoices.getOrElse(spn.selectedItemPosition) { orderOptionChoices.first() }.code }
                .filter { it != "NONE" }
                .distinct()
                .joinToString(",")
        }

        fun buildDraftTemplate(): ParserTemplate {
            syncIncludeWordGroups()
            syncExcludeRanges()
            syncItemExcludeRanges()
            val actionCode = actionKeys.getOrElse(actionSpinner.selectedItemPosition) { "exp" }
            val selectedCat = NotificationParser.normalizeCategory(catSpinner.selectedItem.toString())
            val mappedOrder = collectSelectedOrderCodes()
            val combinedIncWords = mergeIncludeWordGroups(includeWordGroups)
            val combinedExWords = mergeExcludeWordsWithRanges(
                baseWords = excludeEdit.text.toString().trim(),
                ranges = excludeRanges
            )
            val combinedItemExWords = mergeExcludeWordsWithRanges(
                baseWords = itemExcludeEdit.text.toString().trim(),
                ranges = itemExcludeRanges
            )
            return ParserTemplate(
                id = existing?.id ?: "",
                name = nameEdit.text.toString().trim().ifEmpty { "미리보기 규칙" },
                includeWords = combinedIncWords,
                excludeWords = combinedExWords,
                itemExcludeWords = combinedItemExWords,
                itemNameIgnoreWords = itemNameIgnoreEdit.text.toString().trim(),
                actionType = actionCode,
                category = selectedCat,
                isPendingPayment = isPendingOn,
                multiItemEnabled = true,
                multiItemBlockEnd = blockEndEdit.text.toString().trim(),
                excludeExtractedItems = excludeItemsOn,
                extractionOrder = mappedOrder,
                titleMode = getSelectedModeCode(titleInputs),
                titleValue = getResolvedFieldValue(titleInputs),
                titleStart = titleInputs.startEdit.text.toString().trim(),
                titleEnd = titleInputs.endEdit.text.toString().trim(),
                merchantMode = getSelectedModeCode(merchantInputs),
                merchantValue = getResolvedFieldValue(merchantInputs),
                merchantStart = merchantInputs.startEdit.text.toString().trim(),
                merchantEnd = merchantInputs.endEdit.text.toString().trim(),
                fromAccountMode = getSelectedModeCode(fromAccInputs),
                fromAccountValue = getResolvedFieldValue(fromAccInputs),
                fromAccountStart = fromAccInputs.startEdit.text.toString().trim(),
                fromAccountEnd = fromAccInputs.endEdit.text.toString().trim(),
                paymentMethodMode = getSelectedModeCode(paymentMethodInputs),
                paymentMethodValue = getResolvedFieldValue(paymentMethodInputs),
                paymentMethodStart = paymentMethodInputs.startEdit.text.toString().trim(),
                paymentMethodEnd = paymentMethodInputs.endEdit.text.toString().trim(),
                toAccountMode = getSelectedModeCode(toAccInputs),
                toAccountValue = getResolvedFieldValue(toAccInputs),
                toAccountStart = toAccInputs.startEdit.text.toString().trim(),
                toAccountEnd = toAccInputs.endEdit.text.toString().trim(),
                itemMode = getSelectedModeCode(itemInputs),
                itemValue = getResolvedFieldValue(itemInputs),
                itemStart = itemInputs.startEdit.text.toString().trim(),
                itemEnd = itemInputs.endEdit.text.toString().trim(),
                itemQuantityMode = getSelectedModeCode(itemQuantityInputs),
                itemQuantityValue = getResolvedFieldValue(itemQuantityInputs),
                itemQuantityStart = itemQuantityInputs.startEdit.text.toString().trim(),
                itemQuantityEnd = itemQuantityInputs.endEdit.text.toString().trim(),
                itemAmountMode = getSelectedModeCode(itemAmountInputs),
                itemAmountValue = getResolvedFieldValue(itemAmountInputs),
                itemAmountStart = itemAmountInputs.startEdit.text.toString().trim(),
                itemAmountEnd = itemAmountInputs.endEdit.text.toString().trim(),
                amountMode = getSelectedModeCode(amountInputs),
                amountValue = getResolvedFieldValue(amountInputs),
                amountStart = amountInputs.startEdit.text.toString().trim(),
                amountEnd = amountInputs.endEdit.text.toString().trim(),
                quantityMode = getSelectedModeCode(quantityInputs),
                quantityValue = getResolvedFieldValue(quantityInputs),
                quantityStart = quantityInputs.startEdit.text.toString().trim(),
                quantityEnd = quantityInputs.endEdit.text.toString().trim(),
                timeMode = getSelectedModeCode(timeInputs),
                timeValue = getResolvedFieldValue(timeInputs),
                timeStart = timeInputs.startEdit.text.toString().trim(),
                timeEnd = timeInputs.endEdit.text.toString().trim()
            )
        }

        val nf = NumberFormat.getNumberInstance(Locale.KOREA)
        lateinit var runPreviewBtn: TextView
        runPreviewBtn = makePillButton(activity, isDark, "결과 미리보기 갱신", isActive = true) {
            runPreviewBtn.clearFocus()
            sampleEdit.clearFocus()
            val sample = sampleEdit.text.toString()
            val draft = buildDraftTemplate()
            val preview = NotificationParser.previewTemplate(activity, draft, sample)
            val p = preview.parsed

            cleanedOutputView.text = if (preview.cleanedText.isBlank()) {
                "(남은 본문 없음)"
            } else {
                preview.cleanedText
            }

            itemExcludedOutputView.text = if (preview.itemExcludedText.isBlank()) {
                "(남은 본문 없음)"
            } else {
                preview.itemExcludedText
            }

            rawOutputView.text = if (preview.remainingTextAfterItems.isBlank()) {
                "(남은 본문 없음)"
            } else {
                preview.remainingTextAfterItems
            }

            val timeDesc = if (p.parsedDateLabel.isNotBlank()) {
                "${p.parsedDateLabel} (규칙 지정/추출)"
            } else {
                "자동 (알림 발생·현재 시간)"
            }

            val statusDesc = if (p.isPending) {
                "⏳ 납부 예정 (통장 잔액 미차감 · 카드/통장/카테고리 예정금 집계)"
            } else {
                "확정"
            }

            val separateItemsText = formatSeparateSubItemsPreview(p.itemsJson, nf)

            parsedOutputView.text = buildString {
                append("저장 여부: ${if (p.shouldSave) "기록됨" else "저장 안 됨 / 확인 필요"}\n")
                append("결제 상태: $statusDesc\n")
                append("종류/카테고리: ${p.type} / ${p.category}\n")
                append("제목: ${p.title.ifEmpty { "-" }}\n")
                append("결제처: ${p.merchant.ifEmpty { "-" }}\n")
                append("보낸 곳(출금 통장): ${p.fromAccount.ifEmpty { "-" }}\n")
                append("결제수단(카드): ${p.paymentMethod.ifEmpty { "-" }}\n")
                append("받는 곳(입금 계좌): ${p.toAccount.ifEmpty { "-" }}\n")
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
                topMargin = activity.dp(8)
                bottomMargin = activity.dp(8)
            }
        }

        previewCard.addView(runPreviewBtn)
        previewCard.addView(cleanedResultBox)
        previewCard.addView(itemExcludedResultBox)
        previewCard.addView(rawResultBox)
        previewCard.addView(parsedResultBox)
        box.addView(previewCard)

        var dialogRef: AlertDialog? = null
        val deleteRuleBtn: TextView? = if (existing != null) {
            makePillButton(activity, isDark, "규칙 삭제", isActive = false) {
                LedgerStorage.removeParserTemplate(activity, existing.id)
                dialogRef?.dismiss()
                onSaved()
                Toast.makeText(activity, "\"${existing.name}\" 규칙이 삭제되었습니다.", Toast.LENGTH_SHORT).show()
            }.apply {
                setTextColor(Color.parseColor("#E56B6F"))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = activity.dp(4) }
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
            "제목·결제처·통장·카드" to listOf(titleCard, merchantCard, fromAccCard, paymentMethodCard, toAccCard),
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
                btn.background = activity.roundBg(if (active) activeBg else inactiveBg, 16)
                btn.setTextColor(if (active) Color.WHITE else inactiveTxt)
                btn.setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
            }

            sideTabButtons.forEachIndexed { bIdx, btn ->
                val active = (bIdx == selectedTabIdx)
                btn.background = activity.roundBg(if (active) activeBg else inactiveBg, 12)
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
            val topBtn = TextView(activity).apply {
                text = tabLabel
                textSize = activity.sp(12f)
                gravity = Gravity.CENTER
                setPadding(activity.dp(11), activity.dp(7), activity.dp(11), activity.dp(7))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = activity.dp(6) }
                setOnClickListener { applySelectedSectionTab(idx) }
            }
            topTabButtons.add(topBtn)
            topTabRow.addView(topBtn)

            val sideBtn = TextView(activity).apply {
                text = tabLabel
                textSize = activity.sp(12.5f)
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setPadding(activity.dp(12), activity.dp(11), activity.dp(12), activity.dp(11))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = activity.dp(6) }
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

        dialogRef = AlertDialog.Builder(activity, getDialogTheme(isDark))
            .setTitle(if (existing == null) "양식 규칙 추가" else "양식 규칙 수정")
            .setView(outerRoot)
            .setPositiveButton("저장") { _, _ ->
                syncIncludeWordGroups()
                val tplName = nameEdit.text.toString().trim()
                val incWords = mergeIncludeWordGroups(includeWordGroups)
                if (tplName.isEmpty() || incWords.isEmpty()) {
                    Toast.makeText(activity, "규칙 이름과 포함 단어를 입력해 주세요.", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }

                val built = buildDraftTemplate().copy(name = tplName, includeWords = incWords)
                if (existing == null) {
                    LedgerStorage.addParserTemplate(activity, built)
                } else {
                    LedgerStorage.updateParserTemplate(activity, built)
                }
                onSaved()
                Toast.makeText(activity, "\"$tplName\" 규칙이 저장되었습니다.", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("취소", null)
            .create()

        dialogRef.show()
        dialogRef.window?.setLayout(
            (metrics.widthPixels * 0.96f).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }
}
