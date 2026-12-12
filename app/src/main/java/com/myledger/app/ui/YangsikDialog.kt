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

    data class KeywordGroupsController(
        val encode: () -> String,
        val hasAny: () -> Boolean
    )

    data class ExcludeRulesController(
        val encode: () -> String,
        val validateIncompleteRange: () -> String?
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

    // ===== 공용 UI 빌더: (+ 단어 추가[모두 포함] / + 그룹 추가[또는]) · 쉼표/띄어쓰기 보존 =====
    fun buildKeywordGroupsEditor(
        context: Context,
        isDark: Boolean,
        parent: LinearLayout,
        title: String,
        groupPrefix: String,
        initialRaw: String,
        wordHint: String,
        titleColor: Int? = null
    ): KeywordGroupsController {
        val labelColor = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#111827")
        val secColor = titleColor ?: if (isDark) Color.parseColor("#98989D") else Color.parseColor("#6B7280")
        val subCardBg = if (isDark) Color.parseColor("#1B1B1E") else Color.WHITE

        val groups: MutableList<MutableList<String>> = LedgerStorage.parseKeywordGroups(initialRaw)
            .map { it.toMutableList() }
            .toMutableList()
        if (groups.isEmpty()) {
            groups.add(mutableListOf(""))
        }

        val editMatrix = mutableListOf<MutableList<EditText>>()

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = context.dp(8)
                bottomMargin = context.dp(4)
            }
        }
        headerRow.addView(TextView(context).apply {
            text = title
            textSize = context.sp(11.5f)
            setTextColor(secColor)
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = context.dp(6)
            }
        })

        val groupsHost = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        fun syncEdits() {
            for (gIdx in groups.indices) {
                if (gIdx < editMatrix.size) {
                    val rowEdits = editMatrix[gIdx]
                    for (wIdx in groups[gIdx].indices) {
                        if (wIdx < rowEdits.size) {
                            // 쉼표 및 띄어쓰기 그대로 보존 (.trim() 미사용)
                            groups[gIdx][wIdx] = rowEdits[wIdx].text.toString()
                        }
                    }
                }
            }
        }

        fun rebuild() {
            groupsHost.removeAllViews()
            editMatrix.clear()

            groups.forEachIndexed { gIdx, words ->
                val gCard = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    background = context.roundBg(subCardBg, 10)
                    setPadding(context.dp(8), context.dp(8), context.dp(8), context.dp(8))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = context.dp(6) }
                }

                val topBar = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = context.dp(4) }
                }
                topBar.addView(TextView(context).apply {
                    text = "$groupPrefix ${gIdx + 1} (아래 단어 모두 포함)"
                    textSize = context.sp(11f)
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(labelColor)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                if (groups.size > 1) {
                    topBar.addView(TextView(context).apply {
                        text = "그룹 삭제"
                        textSize = context.sp(11f)
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(Color.parseColor("#E56B6F"))
                        setPadding(context.dp(8), context.dp(2), context.dp(2), context.dp(2))
                        setOnClickListener {
                            syncEdits()
                            groups.removeAt(gIdx)
                            rebuild()
                        }
                    })
                }
                gCard.addView(topBar)

                val rowEdits = mutableListOf<EditText>()
                words.forEachIndexed { wIdx, wordVal ->
                    val wRow = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = context.dp(5) }
                    }
                    val edit = EditText(context).apply {
                        setText(wordVal)
                        hint = if (wIdx == 0) wordHint else "함께 있어야 할 단어 (쉼표·띄어쓰기 그대로 인식)"
                        textSize = context.sp(13.5f)
                        isSingleLine = true
                        styleDialogEditText(context, this, isDark)
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    }
                    wRow.addView(edit)
                    if (words.size > 1) {
                        wRow.addView(TextView(context).apply {
                            text = "✕"
                            textSize = context.sp(13f)
                            setTypeface(null, Typeface.BOLD)
                            setTextColor(Color.parseColor("#E56B6F"))
                            setPadding(context.dp(10), context.dp(6), context.dp(4), context.dp(6))
                            setOnClickListener {
                                syncEdits()
                                groups[gIdx].removeAt(wIdx)
                                rebuild()
                            }
                        })
                    }
                    gCard.addView(wRow)
                    rowEdits.add(edit)
                }

                val addWordBtn = makePillButton(context, isDark, "+ 단어 추가 (모두 포함)") {
                    syncEdits()
                    groups[gIdx].add("")
                    rebuild()
                }.apply {
                    textSize = context.sp(11f)
                    setPadding(context.dp(10), context.dp(5), context.dp(10), context.dp(5))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = context.dp(2) }
                }
                gCard.addView(addWordBtn)

                groupsHost.addView(gCard)
                editMatrix.add(rowEdits)
            }
        }

        headerRow.addView(makePillButton(context, isDark, "+ 그룹 추가 (또는)", isActive = true) {
            syncEdits()
            groups.add(mutableListOf(""))
            rebuild()
        }.apply {
            textSize = context.sp(11f)
            setPadding(context.dp(10), context.dp(5), context.dp(10), context.dp(5))
        })

        parent.addView(headerRow)
        parent.addView(groupsHost)
        rebuild()

        return KeywordGroupsController(
            encode = {
                syncEdits()
                LedgerStorage.encodeKeywordGroups(groups)
            },
            hasAny = {
                syncEdits()
                groups.any { grp -> grp.any { it.isNotEmpty() } }
            }
        )
    }

    // ===== 공용 UI 빌더: (+ 제외 단어 추가 / + 제외 범위 추가[시작~끝]) · 쉼표/띄어쓰기 보존 =====
    fun buildExcludeRuleSetEditor(
        context: Context,
        isDark: Boolean,
        parent: LinearLayout,
        wordsTitle: String,
        rangesTitle: String,
        sectionLabelForError: String,
        initialRaw: String,
        wordHint: String
    ): ExcludeRulesController {
        val labelColor = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#111827")
        val secColor = if (isDark) Color.parseColor("#98989D") else Color.parseColor("#6B7280")
        val subCardBg = if (isDark) Color.parseColor("#1B1B1E") else Color.WHITE

        val parsed = LedgerStorage.parseExcludeRuleSet(initialRaw)
        val wordList = parsed.words.toMutableList()
        if (wordList.isEmpty()) wordList.add("")

        val rangeList = parsed.ranges.map { ExcludeRangeDraft(it.mode, it.start, it.end) }.toMutableList()
        if (rangeList.isEmpty()) rangeList.add(ExcludeRangeDraft("INC_B", "", ""))

        val wordEdits = mutableListOf<EditText>()
        val rangeInputs = mutableListOf<RangeRowInputs>()

        // 1) 단일 제외 단어 목록
        val wHeaderRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = context.dp(6)
                bottomMargin = context.dp(4)
            }
        }
        wHeaderRow.addView(TextView(context).apply {
            text = wordsTitle
            textSize = context.sp(11.5f)
            setTextColor(secColor)
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = context.dp(6)
            }
        })

        val wordsHost = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        fun syncWords() {
            for (i in wordList.indices) {
                if (i < wordEdits.size) {
                    wordList[i] = wordEdits[i].text.toString()
                }
            }
        }

        fun rebuildWords() {
            wordsHost.removeAllViews()
            wordEdits.clear()
            wordList.forEachIndexed { idx, wVal ->
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = context.dp(5) }
                }
                val edit = EditText(context).apply {
                    setText(wVal)
                    hint = if (idx == 0) wordHint else "제외할 단어 (쉼표·띄어쓰기 그대로 인식)"
                    textSize = context.sp(13.5f)
                    isSingleLine = true
                    styleDialogEditText(context, this, isDark)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                row.addView(edit)
                if (wordList.size > 1) {
                    row.addView(TextView(context).apply {
                        text = "✕"
                        textSize = context.sp(13f)
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(Color.parseColor("#E56B6F"))
                        setPadding(context.dp(10), context.dp(6), context.dp(4), context.dp(6))
                        setOnClickListener {
                            syncWords()
                            wordList.removeAt(idx)
                            rebuildWords()
                        }
                    })
                }
                wordsHost.addView(row)
                wordEdits.add(edit)
            }
        }

        wHeaderRow.addView(makePillButton(context, isDark, "+ 단어 추가", isActive = true) {
            syncWords()
            wordList.add("")
            rebuildWords()
        }.apply {
            textSize = context.sp(11f)
            setPadding(context.dp(10), context.dp(5), context.dp(10), context.dp(5))
        })

        parent.addView(wHeaderRow)
        parent.addView(wordsHost)
        rebuildWords()

        // 2) 시작~끝 제외 범위 목록
        val rHeaderRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = context.dp(10)
                bottomMargin = context.dp(4)
            }
        }
        rHeaderRow.addView(TextView(context).apply {
            text = rangesTitle
            textSize = context.sp(11.5f)
            setTextColor(secColor)
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = context.dp(6)
            }
        })

        val rangesHost = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        fun syncRanges() {
            for (i in rangeList.indices) {
                if (i < rangeInputs.size) {
                    val pos = rangeInputs[i].modeSpinner.selectedItemPosition
                    rangeList[i].mode = excludeRangeModeOptions.getOrElse(pos) { excludeRangeModeOptions.first() }.code
                    // 띄어쓰기 구분자 보존 (.trim() 미사용)
                    rangeList[i].start = rangeInputs[i].startEdit.text.toString()
                    rangeList[i].end = rangeInputs[i].endEdit.text.toString()
                }
            }
        }

        fun rebuildRanges() {
            rangesHost.removeAllViews()
            rangeInputs.clear()
            rangeList.forEachIndexed { idx, draft ->
                val rCard = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    background = context.roundBg(subCardBg, 10)
                    setPadding(context.dp(8), context.dp(8), context.dp(8), context.dp(8))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = context.dp(6) }
                }

                val topBar = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = context.dp(4) }
                }
                topBar.addView(TextView(context).apply {
                    text = "제외 범위 ${idx + 1} (시작·끝 모두 입력 · 띄어쓰기 가능)"
                    textSize = context.sp(11f)
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(labelColor)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                if (rangeList.size > 1) {
                    topBar.addView(TextView(context).apply {
                        text = "삭제"
                        textSize = context.sp(11f)
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(Color.parseColor("#E56B6F"))
                        setPadding(context.dp(8), context.dp(2), context.dp(2), context.dp(2))
                        setOnClickListener {
                            syncRanges()
                            rangeList.removeAt(idx)
                            rebuildRanges()
                        }
                    })
                }
                rCard.addView(topBar)

                val modeIdx = findModeIndex(excludeRangeModeOptions, draft.mode)
                val modeSpinner = makeThemedSpinner(
                    context,
                    isDark,
                    excludeRangeModeOptions.map { it.koreanLabel },
                    modeIdx
                ).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = context.dp(6) }
                }
                rCard.addView(modeSpinner)

                val rangeRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val exStartEdit = EditText(context).apply {
                    setText(draft.start)
                    hint = "시작 글자"
                    textSize = context.sp(13f)
                    isSingleLine = true
                    styleDialogEditText(context, this, isDark)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        rightMargin = context.dp(4)
                    }
                }
                val exEndEdit = EditText(context).apply {
                    setText(draft.end)
                    hint = "끝 글자"
                    textSize = context.sp(13f)
                    isSingleLine = true
                    styleDialogEditText(context, this, isDark)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        leftMargin = context.dp(4)
                    }
                }
                rangeRow.addView(exStartEdit)
                rangeRow.addView(exEndEdit)
                rCard.addView(rangeRow)

                rangesHost.addView(rCard)
                rangeInputs.add(RangeRowInputs(modeSpinner, exStartEdit, exEndEdit))
            }
        }

        rHeaderRow.addView(makePillButton(context, isDark, "+ 범위 추가", isActive = true) {
            syncRanges()
            rangeList.add(ExcludeRangeDraft("INC_B", "", ""))
            rebuildRanges()
        }.apply {
            textSize = context.sp(11f)
            setPadding(context.dp(10), context.dp(5), context.dp(10), context.dp(5))
        })

        parent.addView(rHeaderRow)
        parent.addView(rangesHost)
        rebuildRanges()

        return ExcludeRulesController(
            encode = {
                syncWords()
                syncRanges()
                LedgerStorage.encodeExcludeRuleSet(
                    words = wordList.filter { it.isNotEmpty() },
                    ranges = rangeList
                        .filter { it.start.isNotEmpty() && it.end.isNotEmpty() }
                        .map { ExcludeRangeRule(it.mode, it.start, it.end) }
                )
            },
            validateIncompleteRange = {
                syncRanges()
                var err: String? = null
                for ((idx, r) in rangeList.withIndex()) {
                    val hasStart = r.start.isNotEmpty()
                    val hasEnd = r.end.isNotEmpty()
                    if (hasStart != hasEnd) {
                        val missingSide = if (!hasStart) "시작 글자" else "끝 글자"
                        err = "[$sectionLabelForError] 제외 범위 ${idx + 1}의 ${missingSide} 빈칸을 채워주세요."
                        break
                    }
                }
                err
            }
        )
    }

    // ===== [YangsikDialog.kt 1/3 끝 · 바로 아래 새 줄에 2/3를 이어서 붙여넣으세요] =====
    // ===== [YangsikDialog.kt 2/3 시작] =====

    private fun findModeIndex(options: List<ModeOption>, code: String): Int {
        val raw = code.trim().uppercase(Locale.KOREA)
        val normalized = if (raw == "AUTO") {
            when {
                options.any { it.code == "NONE" } -> "NONE"
                options.any { it.code == "RECEIPT_TIME" } -> "RECEIPT_TIME"
                else -> "FIRST"
            }
        } else {
            raw
        }
        val idx = options.indexOfFirst { it.code == normalized }
        return if (idx >= 0) idx else 0
    }

    private fun getSelectedModeCode(inputs: FieldExtractorInputs): String {
        val pos = inputs.spinner.selectedItemPosition
        return inputs.options.getOrElse(pos) { inputs.options.first() }.code
    }

    // 띄어쓰기 구분자 보존: FIXED/SELECT가 아닌 기준 문자는 trim하지 않음
    private fun getResolvedFieldValue(inputs: FieldExtractorInputs): String {
        val mode = getSelectedModeCode(inputs)
        if (inputs.selectModeCode.isNotEmpty() && mode == inputs.selectModeCode) {
            val spn = inputs.entitySpinner ?: return ""
            val pos = spn.selectedItemPosition
            return inputs.entityIds.getOrElse(pos) { "" }
        }
        val raw = inputs.valueEdit.text.toString()
        return if (mode == "FIXED") raw.trim() else raw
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

    private fun formatSeparateSubItemsPreview(itemsJson: String, nf: NumberFormat): String {
        return try {
            val arr = JSONArray(itemsJson)
            if (arr.length() == 0) return "(없음 · 저장 시 단일 품목 1건으로 자동 저장)"
            val blocks = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val name = obj.optString("name", "").trim().ifEmpty { "(이름 없음)" }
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
        val previewBoxBg = if (isDark) Color.parseColor("#171719") else Color.WHITE
        val sidebarBg = if (isDark) Color.parseColor("#161618") else Color.parseColor("#ECECEF")

        val accounts = LedgerStorage.getAccounts(activity)
        val cards = LedgerStorage.getCards(activity)
        val orderedCats = LedgerStorage.getCategories(activity)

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

        // 1. 기본·조건 카드
        val basicInfoCard = makeSectionCard()
        addSectionTitle(basicInfoCard, "기본 조건 및 분류")
        val nameEdit = addTextEdit(basicInfoCard, "규칙 이름", existing?.name ?: "", "예: 쿠팡 영수증, 국민카드 결제")

        val includeController = buildKeywordGroupsEditor(
            context = activity,
            isDark = isDark,
            parent = basicInfoCard,
            title = "포함 단어 (칸마다 1단어 · 쉼표·띄어쓰기 그대로 인식)",
            groupPrefix = "조건 그룹",
            initialRaw = existing?.includeWords.orEmpty(),
            wordHint = "예: 쿠팡 (같은 그룹 단어 추가 = 모두 포함)"
        )

        basicInfoCard.addView(TextView(activity).apply {
            text = "종류 및 세부 품목 기본 카테고리"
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
        val catIdx = orderedCats.indexOf(normExistingCat).coerceAtLeast(0)
        val catSpinner = makeThemedSpinner(activity, isDark, orderedCats, catIdx)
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
        box.addView(basicInfoCard)

        // 2. 제외·범위 카드
        val excludeCard = makeSectionCard()
        addSectionTitle(excludeCard, "원본 전문 기준 제외 단어 및 범위")
        val excludeController = buildExcludeRuleSetEditor(
            context = activity,
            isDark = isDark,
            parent = excludeCard,
            wordsTitle = "원본 제외 단어 (일치한 글자만 공백 치환 · 쉼표/띄어쓰기 가능)",
            rangesTitle = "원본 제외 범위 (시작~끝 모두 입력)",
            sectionLabelForError = "제외·범위",
            initialRaw = existing?.excludeWords.orEmpty(),
            wordHint = "예: 할인금액, [WEB발신]"
        )
        box.addView(excludeCard)

        // 3. 분류·순서 카드
        val orderCard = makeSectionCard()
        addSectionTitle(orderCard, "품목·가격 분류 전용 설정 및 인식 순서")
        val itemExcludeController = buildExcludeRuleSetEditor(
            context = activity,
            isDark = isDark,
            parent = orderCard,
            wordsTitle = "분류 전용 제외 단어 (원본 유지 · 추출 시에만 제외)",
            rangesTitle = "분류 전용 제외 범위 (시작~끝 모두 입력)",
            sectionLabelForError = "분류·순서",
            initialRaw = existing?.itemExcludeWords.orEmpty(),
            wordHint = "예: 쿠팡가, 고객문의처"
        )

        var excludeItemsOn = existing?.excludeExtractedItems ?: true
        val blockEndEdit = addTextEdit(
            orderCard,
            "세부 품목 끝 기준 글자 (비우면 본문 끝까지 탐색 · 띄어쓰기 가능)",
            existing?.multiItemBlockEnd ?: "",
            "예: 결제 정보 (비워두면 전체 탐색)"
        )

        val excludeItemsBtnView = TextView(activity).apply {
            text = if (excludeItemsOn) "✓ 뽑힌 품목 조각을 본문에서 정밀 삭제 (켜짐)" else "뽑힌 품목 조각을 본문에서 정밀 삭제 (꺼짐)"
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
            excludeItemsBtnView.text = if (excludeItemsOn) "✓ 뽑힌 품목 조각을 본문에서 정밀 삭제 (켜짐)" else "뽑힌 품목 조각을 본문에서 정밀 삭제 (꺼짐)"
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

            val valueEdit = addTextEdit(card, "고정값 또는 기준 문자 (띄어쓰기 구분자 가능)", initialValue, valueHint)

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
                isSingleLine = true
                styleDialogEditText(activity, this, isDark)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = activity.dp(4)
                }
            }

            val endEdit = EditText(activity).apply {
                setText(initialEnd)
                hint = endHint
                textSize = activity.sp(13f)
                isSingleLine = true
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
            val valueEdit = addTextEdit(textContainer, "고정값 또는 기준 문자 (띄어쓰기 구분자 가능)", initTextVal, valueHint)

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
                isSingleLine = true
                styleDialogEditText(activity, this, isDark)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = activity.dp(4)
                }
            }
            val endEdit = EditText(activity).apply {
                setText(initialEnd)
                hint = endHint
                textSize = activity.sp(13f)
                isSingleLine = true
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

        // ===== [YangsikDialog.kt 2/3 끝 · 바로 아래 새 줄에 3/3을 이어서 붙여넣으세요] =====
        // ===== [YangsikDialog.kt 3/3 시작 · 마지막 조각] =====

        // 모든 '자동' 선택지 삭제 -> 명확한 동작 선택지만 제공
        val textOptions = listOf(
            ModeOption("NONE", "사용 안 함"),
            ModeOption("FIXED", "고정"),
            ModeOption("AFTER", "~뒤 (~다음)"),
            ModeOption("AFTER_LAST", "~뒤 (마지막 일치)"),
            ModeOption("BEFORE", "~앞 (~이전)"),
            ModeOption("BEFORE_LAST", "~앞 (마지막 일치)"),
            ModeOption("BETWEEN", "~사이 (두 문자 사이)"),
            ModeOption("BETWEEN_INCLUDE_START", "~사이 (첫 글자 포함)"),
            ModeOption("BETWEEN_INCLUDE_END", "~사이 (끝 문자 포함)"),
            ModeOption("BETWEEN_INCLUDE_BOTH", "~사이 (둘 다 포함)")
        )

        val itemQuantityOptions = listOf(
            ModeOption("NONE", "사용 안 함 (1개 고정)"),
            ModeOption("FIXED", "고정 수량"),
            ModeOption("AFTER", "~뒤 (~다음)"),
            ModeOption("AFTER_LAST", "~뒤 (마지막 일치)"),
            ModeOption("BEFORE", "~앞 (~이전)"),
            ModeOption("BEFORE_LAST", "~앞 (마지막 일치)"),
            ModeOption("BETWEEN", "~사이 (두 문자 사이)"),
            ModeOption("BETWEEN_INCLUDE_START", "~사이 (첫 글자 포함)"),
            ModeOption("BETWEEN_INCLUDE_END", "~사이 (끝 문자 포함)"),
            ModeOption("BETWEEN_INCLUDE_BOTH", "~사이 (둘 다 포함)")
        )

        val totalQuantityOptions = listOf(
            ModeOption("NONE", "사용 안 함"),
            ModeOption("ITEM_SUM", "세부품목 수량 합산"),
            ModeOption("FIXED", "고정 수량"),
            ModeOption("AFTER", "~뒤 (~다음)"),
            ModeOption("AFTER_LAST", "~뒤 (마지막 일치)"),
            ModeOption("BEFORE", "~앞 (~이전)"),
            ModeOption("BEFORE_LAST", "~앞 (마지막 일치)"),
            ModeOption("BETWEEN", "~사이 (두 문자 사이)"),
            ModeOption("BETWEEN_INCLUDE_START", "~사이 (첫 글자 포함)"),
            ModeOption("BETWEEN_INCLUDE_END", "~사이 (끝 문자 포함)"),
            ModeOption("BETWEEN_INCLUDE_BOTH", "~사이 (둘 다 포함)")
        )

        val accountFieldOptions = listOf(
            ModeOption("NONE", "사용 안 함"),
            ModeOption("ACCOUNT_SELECT", "등록된 통장에서 선택"),
            ModeOption("FIXED", "고정 직접 입력"),
            ModeOption("AFTER", "~뒤 (~다음)"),
            ModeOption("AFTER_LAST", "~뒤 (마지막 일치)"),
            ModeOption("BEFORE", "~앞 (~이전)"),
            ModeOption("BEFORE_LAST", "~앞 (마지막 일치)"),
            ModeOption("BETWEEN", "~사이 (두 문자 사이)"),
            ModeOption("BETWEEN_INCLUDE_START", "~사이 (첫 글자 포함)"),
            ModeOption("BETWEEN_INCLUDE_END", "~사이 (끝 문자 포함)"),
            ModeOption("BETWEEN_INCLUDE_BOTH", "~사이 (둘 다 포함)")
        )

        val cardFieldOptions = listOf(
            ModeOption("NONE", "사용 안 함"),
            ModeOption("CARD_SELECT", "등록된 카드에서 선택"),
            ModeOption("FIXED", "고정 직접 입력"),
            ModeOption("AFTER", "~뒤 (~다음)"),
            ModeOption("AFTER_LAST", "~뒤 (마지막 일치)"),
            ModeOption("BEFORE", "~앞 (~이전)"),
            ModeOption("BEFORE_LAST", "~앞 (마지막 일치)"),
            ModeOption("BETWEEN", "~사이 (두 문자 사이)"),
            ModeOption("BETWEEN_INCLUDE_START", "~사이 (첫 글자 포함)"),
            ModeOption("BETWEEN_INCLUDE_END", "~사이 (끝 문자 포함)"),
            ModeOption("BETWEEN_INCLUDE_BOTH", "~사이 (둘 다 포함)")
        )

        val amountOptions = listOf(
            ModeOption("FIRST", "첫 번째 금액"),
            ModeOption("LAST", "마지막 금액"),
            ModeOption("ITEM_SUM", "세부품목 합산"),
            ModeOption("FIXED", "고정 금액"),
            ModeOption("AFTER", "~뒤 금액"),
            ModeOption("AFTER_LAST", "~뒤 금액 (마지막 일치)"),
            ModeOption("BEFORE", "~앞 금액"),
            ModeOption("BEFORE_LAST", "~앞 금액 (마지막 일치)"),
            ModeOption("BETWEEN", "~사이 금액 (구간 내 첫 금액)"),
            ModeOption("BETWEEN_LAST", "~사이 금액 (구간 내 마지막 금액)"),
            ModeOption("BETWEEN_INCLUDE_START", "~사이 금액 (첫 글자 포함)"),
            ModeOption("BETWEEN_INCLUDE_END", "~사이 금액 (끝 문자 포함)"),
            ModeOption("BETWEEN_INCLUDE_BOTH", "~사이 금액 (둘 다 포함)")
        )

        val itemAmountOptions = listOf(
            ModeOption("FIRST", "첫 번째 금액"),
            ModeOption("LAST", "마지막 금액"),
            ModeOption("NONE", "사용 안 함 (0원)"),
            ModeOption("FIXED", "고정 금액"),
            ModeOption("AFTER", "~뒤 금액"),
            ModeOption("AFTER_LAST", "~뒤 금액 (마지막 일치)"),
            ModeOption("BEFORE", "~앞 금액"),
            ModeOption("BEFORE_LAST", "~앞 금액 (마지막 일치)"),
            ModeOption("BETWEEN", "~사이 금액 (구간 내 첫 금액)"),
            ModeOption("BETWEEN_LAST", "~사이 금액 (구간 내 마지막 금액)"),
            ModeOption("BETWEEN_INCLUDE_START", "~사이 금액 (첫 글자 포함)"),
            ModeOption("BETWEEN_INCLUDE_END", "~사이 금액 (끝 문자 포함)"),
            ModeOption("BETWEEN_INCLUDE_BOTH", "~사이 금액 (둘 다 포함)")
        )

        val timeOptions = listOf(
            ModeOption("RECEIPT_TIME", "알림 수신 시각 사용"),
            ModeOption("FIXED", "고정 시간"),
            ModeOption("AFTER", "~뒤 시간"),
            ModeOption("AFTER_LAST", "~뒤 시간 (마지막 일치)"),
            ModeOption("BEFORE", "~앞 시간"),
            ModeOption("BEFORE_LAST", "~앞 시간 (마지막 일치)"),
            ModeOption("BETWEEN", "~사이 시간"),
            ModeOption("BETWEEN_INCLUDE_START", "~사이 시간 (첫 글자 포함)"),
            ModeOption("BETWEEN_INCLUDE_END", "~사이 시간 (끝 문자 포함)"),
            ModeOption("BETWEEN_INCLUDE_BOTH", "~사이 시간 (둘 다 포함)")
        )

        val (itemCard, itemInputs) = addExtractorBlock(
            fieldLabel = "품목 추가 기준 (같은 기준으로 반복 추출)",
            options = textOptions,
            initialCode = existing?.itemMode ?: "NONE",
            initialValue = existing?.itemValue ?: "",
            initialStart = existing?.itemStart ?: "",
            initialEnd = existing?.itemEnd ?: "",
            valueHint = "고정 품목명 또는 ~뒤/~앞 기준 문자",
            startHint = "시작 문자 (예: 판매자)",
            endHint = "끝 문자 (예: 개)"
        )

        val itemNameIgnoreController = buildExcludeRuleSetEditor(
            context = activity,
            isDark = isDark,
            parent = itemCard,
            wordsTitle = "세부품목 이름에서 무시할 단어 (쉼표·띄어쓰기 가능)",
            rangesTitle = "세부품목 이름에서 무시할 범위 (시작~끝 모두 입력)",
            sectionLabelForError = "품목·수량",
            initialRaw = existing?.itemNameIgnoreWords.orEmpty(),
            wordHint = "예: (냉동), 로켓배송"
        )

        val (itemQuantityCard, itemQuantityInputs) = addExtractorBlock(
            fieldLabel = "세부 품목 수량 기준",
            options = itemQuantityOptions,
            initialCode = existing?.itemQuantityMode ?: "NONE",
            initialValue = existing?.itemQuantityValue ?: "",
            initialStart = existing?.itemQuantityStart ?: "",
            initialEnd = existing?.itemQuantityEnd ?: "",
            valueHint = "고정 수량(예: 2) 또는 ~뒤/~앞 기준 문자",
            startHint = "시작 문자 (예: 원)",
            endHint = "끝 문자 (예: 원)"
        )

        val (quantityCard, quantityInputs) = addExtractorBlock(
            fieldLabel = "총 수량 추출",
            options = totalQuantityOptions,
            initialCode = existing?.quantityMode ?: "NONE",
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
            initialCode = existing?.itemAmountMode ?: "FIRST",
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
            initialCode = existing?.timeMode ?: "RECEIPT_TIME",
            initialValue = existing?.timeValue ?: "",
            initialStart = existing?.timeStart ?: "",
            initialEnd = existing?.timeEnd ?: "",
            valueHint = "고정 시각(예: 2026-12-12 14:30) 또는 ~뒤/~앞 기준 문자",
            startHint = "시작 문자 (예: 결제일시)",
            endHint = "끝 문자"
        )

        val (titleCard, titleInputs) = addExtractorBlock(
            fieldLabel = "제목 추출",
            options = textOptions,
            initialCode = existing?.titleMode ?: "NONE",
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
            initialCode = existing?.merchantMode ?: "NONE",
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
                val typeTag = if (c.cardType == "debit" || c.cardType == "check") "체크" else "신용"
                if (c.issuer.isNotBlank()) "${c.name} · ${c.issuer} ($typeTag)" else "${c.name} ($typeTag)"
            }
        }
        val cardIdsForSpinner = if (cards.isEmpty()) listOf("") else cards.map { it.id }

        val (fromAccCard, fromAccInputs) = addEntityExtractorBlock(
            fieldLabel = "보낸 곳 (출금 통장)",
            options = accountFieldOptions,
            selectModeCode = "ACCOUNT_SELECT",
            entityLabelTitle = "출금 통장 선택 (카드 선택 시 연결 통장 자동 채움 유지)",
            entityLabels = accountLabelsForSpinner,
            entityIds = accountIdsForSpinner,
            initialCode = existing?.fromAccountMode ?: "NONE",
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
            initialCode = existing?.paymentMethodMode ?: "NONE",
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
            initialCode = existing?.toAccountMode ?: "NONE",
            initialValue = existing?.toAccountValue ?: "",
            initialStart = existing?.toAccountStart ?: "",
            initialEnd = existing?.toAccountEnd ?: "",
            valueHint = "고정 계좌 또는 ~뒤/~앞 기준 문자",
            startHint = "시작 문자",
            endHint = "끝 문자"
        )

        val previewCard = makeSectionCard()
        addSectionTitle(previewCard, "예시 본문 테스트 (단계별 미리보기 · 추출 출처 표시)")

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
            "3. 품목·가격·수량 조각 삭제 후 남은 본문",
            Color.parseColor("#6495ED")
        )
        val (parsedResultBox, parsedOutputView) = makePreviewBox(
            "4. 결과 (추출된 값 · 추출 출처 · 개별 세부 품목)",
            Color.parseColor("#34D399")
        )

        fun collectSelectedOrderCodes(): String {
            return orderSpinners
                .map { spn -> orderOptionChoices.getOrElse(spn.selectedItemPosition) { orderOptionChoices.first() }.code }
                .filter { it != "NONE" }
                .distinct()
                .joinToString(",")
        }

        fun validateAllRanges(): String? {
            excludeController.validateIncompleteRange()?.let { return it }
            itemExcludeController.validateIncompleteRange()?.let { return it }
            itemNameIgnoreController.validateIncompleteRange()?.let { return it }
            return null
        }

        fun buildDraftTemplate(): ParserTemplate {
            val actionCode = actionKeys.getOrElse(actionSpinner.selectedItemPosition) { "exp" }
            val selectedCat = NotificationParser.normalizeCategory(catSpinner.selectedItem.toString())
            val mappedOrder = collectSelectedOrderCodes()
            return ParserTemplate(
                id = existing?.id ?: "",
                name = nameEdit.text.toString().trim().ifEmpty { "미리보기 규칙" },
                includeWords = includeController.encode(),
                excludeWords = excludeController.encode(),
                itemExcludeWords = itemExcludeController.encode(),
                itemNameIgnoreWords = itemNameIgnoreController.encode(),
                actionType = actionCode,
                category = selectedCat,
                isPendingPayment = isPendingOn,
                multiItemEnabled = true,
                multiItemBlockEnd = blockEndEdit.text.toString(),
                excludeExtractedItems = excludeItemsOn,
                extractionOrder = mappedOrder,
                titleMode = getSelectedModeCode(titleInputs),
                titleValue = getResolvedFieldValue(titleInputs),
                titleStart = titleInputs.startEdit.text.toString(),
                titleEnd = titleInputs.endEdit.text.toString(),
                merchantMode = getSelectedModeCode(merchantInputs),
                merchantValue = getResolvedFieldValue(merchantInputs),
                merchantStart = merchantInputs.startEdit.text.toString(),
                merchantEnd = merchantInputs.endEdit.text.toString(),
                fromAccountMode = getSelectedModeCode(fromAccInputs),
                fromAccountValue = getResolvedFieldValue(fromAccInputs),
                fromAccountStart = fromAccInputs.startEdit.text.toString(),
                fromAccountEnd = fromAccInputs.endEdit.text.toString(),
                paymentMethodMode = getSelectedModeCode(paymentMethodInputs),
                paymentMethodValue = getResolvedFieldValue(paymentMethodInputs),
                paymentMethodStart = paymentMethodInputs.startEdit.text.toString(),
                paymentMethodEnd = paymentMethodInputs.endEdit.text.toString(),
                toAccountMode = getSelectedModeCode(toAccInputs),
                toAccountValue = getResolvedFieldValue(toAccInputs),
                toAccountStart = toAccInputs.startEdit.text.toString(),
                toAccountEnd = toAccInputs.endEdit.text.toString(),
                itemMode = getSelectedModeCode(itemInputs),
                itemValue = getResolvedFieldValue(itemInputs),
                itemStart = itemInputs.startEdit.text.toString(),
                itemEnd = itemInputs.endEdit.text.toString(),
                itemQuantityMode = getSelectedModeCode(itemQuantityInputs),
                itemQuantityValue = getResolvedFieldValue(itemQuantityInputs),
                itemQuantityStart = itemQuantityInputs.startEdit.text.toString(),
                itemQuantityEnd = itemQuantityInputs.endEdit.text.toString(),
                itemAmountMode = getSelectedModeCode(itemAmountInputs),
                itemAmountValue = getResolvedFieldValue(itemAmountInputs),
                itemAmountStart = itemAmountInputs.startEdit.text.toString(),
                itemAmountEnd = itemAmountInputs.endEdit.text.toString(),
                amountMode = getSelectedModeCode(amountInputs),
                amountValue = getResolvedFieldValue(amountInputs),
                amountStart = amountInputs.startEdit.text.toString(),
                amountEnd = amountInputs.endEdit.text.toString(),
                quantityMode = getSelectedModeCode(quantityInputs),
                quantityValue = getResolvedFieldValue(quantityInputs),
                quantityStart = quantityInputs.startEdit.text.toString(),
                quantityEnd = quantityInputs.endEdit.text.toString(),
                timeMode = getSelectedModeCode(timeInputs),
                timeValue = getResolvedFieldValue(timeInputs),
                timeStart = timeInputs.startEdit.text.toString(),
                timeEnd = timeInputs.endEdit.text.toString()
            )
        }

        val nf = NumberFormat.getNumberInstance(Locale.KOREA)
        lateinit var runPreviewBtn: TextView
        runPreviewBtn = makePillButton(activity, isDark, "결과 미리보기 갱신", isActive = true) {
            runPreviewBtn.clearFocus()
            sampleEdit.clearFocus()
            val rangeErr = validateAllRanges()
            if (rangeErr != null) {
                Toast.makeText(activity, rangeErr, Toast.LENGTH_LONG).show()
                return@makePillButton
            }
            val sample = sampleEdit.text.toString()
            val draft = buildDraftTemplate()
            val preview = NotificationParser.previewTemplate(activity, draft, sample)
            val p = preview.parsed
            val src = preview.extractionSources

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

            fun withSrc(key: String, displayVal: String): String {
                val s = src[key].orEmpty()
                return if (s.isNotEmpty()) "$displayVal  [$s]" else displayVal
            }

            val timeDesc = if (p.parsedDateLabel.isNotBlank()) p.parsedDateLabel else "(알림 수신 시각)"
            val statusDesc = if (p.isPending) "⏳ 납부 예정 (통장 잔액 미차감)" else "확정"
            val separateItemsText = formatSeparateSubItemsPreview(p.itemsJson, nf)

            parsedOutputView.text = buildString {
                if (preview.warnings.isNotEmpty()) {
                    for (w in preview.warnings) {
                        append("⚠ $w\n")
                    }
                    append("\n")
                }
                append("저장 여부: ${if (p.shouldSave) "기록됨" else "저장 안 됨 (총 금액 없음 또는 0원)"}\n")
                append("결제 상태: $statusDesc · 종류: ${p.type} · 품목 기본 카테고리: ${p.category}\n")
                append("총 금액: ${withSrc("AMOUNT", "${nf.format(p.amount)}원")}\n")
                append("총 수량: ${withSrc("QUANTITY", p.totalQuantity.ifEmpty { "(빈칸)" })}\n")
                append("알림시간: ${withSrc("TIME", timeDesc)}\n")
                append("제목: ${withSrc("TITLE", p.title.ifEmpty { "(빈칸)" })}\n")
                append("결제처: ${withSrc("MERCHANT", p.merchant.ifEmpty { "(빈칸)" })}\n")
                append("보낸 곳(통장): ${withSrc("FROM_ACCOUNT", p.fromAccount.ifEmpty { "(빈칸)" })}\n")
                append("결제수단(카드): ${withSrc("PAYMENT_METHOD", p.paymentMethod.ifEmpty { "(빈칸)" })}\n")
                append("받는 곳(통장): ${withSrc("TO_ACCOUNT", p.toAccount.ifEmpty { "(빈칸)" })}\n\n")
                append("세부 품목 (${src["ITEMS"].orEmpty()}):\n$separateItemsText")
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

        val dlg = AlertDialog.Builder(activity, getDialogTheme(isDark))
            .setTitle(if (existing == null) "양식 규칙 추가" else "양식 규칙 수정")
            .setView(outerRoot)
            .setPositiveButton("저장", null)
            .setNegativeButton("취소", null)
            .create()
        dialogRef = dlg

        // 저장 버튼 검증 실패 시 경고만 띄우고 편집 화면·작업 내용 그대로 유지
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val tplName = nameEdit.text.toString().trim()
                if (tplName.isEmpty() || !includeController.hasAny()) {
                    Toast.makeText(activity, "규칙 이름과 포함 단어를 하나 이상 입력해 주세요.", Toast.LENGTH_LONG).show()
                    applySelectedSectionTab(0)
                    return@setOnClickListener
                }
                val rangeErr = validateAllRanges()
                if (rangeErr != null) {
                    Toast.makeText(activity, rangeErr, Toast.LENGTH_LONG).show()
                    when {
                        rangeErr.startsWith("[제외·범위]") -> applySelectedSectionTab(1)
                        rangeErr.startsWith("[분류·순서]") -> applySelectedSectionTab(2)
                        rangeErr.startsWith("[품목·수량]") -> applySelectedSectionTab(3)
                    }
                    return@setOnClickListener
                }

                val built = buildDraftTemplate().copy(name = tplName)
                if (existing == null) {
                    LedgerStorage.addParserTemplate(activity, built)
                } else {
                    LedgerStorage.updateParserTemplate(activity, built)
                }
                dlg.dismiss()
                onSaved()
                Toast.makeText(activity, "\"$tplName\" 규칙이 저장되었습니다.", Toast.LENGTH_SHORT).show()
            }
        }

        dlg.show()
        dlg.window?.setLayout(
            (metrics.widthPixels * 0.96f).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }
}
