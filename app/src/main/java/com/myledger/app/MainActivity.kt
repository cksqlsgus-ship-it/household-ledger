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

    private fun findModeIndex(options: List<ModeOption>, code: String): Int {
        val normalized = code.trim().uppercase(Locale.KOREA)
        val idx = options.indexOfFirst { it.code == normalized }
        return if (idx >= 0) idx else 0
    }

    private fun getSelectedModeCode(inputs: FieldExtractorInputs): String {
        val pos = inputs.spinner.selectedItemPosition
        return inputs.options.getOrElse(pos) { inputs.options.first() }.code
    }

    private fun orderCodesToKorean(rawOrder: String): String {
        val map = mapOf(
            "ITEMS" to "세부품목",
            "AMOUNT" to "총금액",
            "FROM_ACCOUNT" to "보낸곳",
            "TO_ACCOUNT" to "받는곳",
            "MERCHANT" to "결제처",
            "QUANTITY" to "총수량"
        )
        return rawOrder.split(",", "\n", "|")
            .map { it.trim().uppercase(Locale.KOREA) }
            .filter { it.isNotEmpty() }
            .distinct()
            .map { map[it] ?: it }
            .joinToString(", ")
    }

    private fun koreanOrderToCodes(rawOrder: String): String {
        val reverseMap = mapOf(
            "ITEMS" to "ITEMS",
            "세부품목" to "ITEMS",
            "품목" to "ITEMS",
            "AMOUNT" to "AMOUNT",
            "총금액" to "AMOUNT",
            "금액" to "AMOUNT",
            "FROM_ACCOUNT" to "FROM_ACCOUNT",
            "보낸곳" to "FROM_ACCOUNT",
            "결제수단" to "FROM_ACCOUNT",
            "출금" to "FROM_ACCOUNT",
            "TO_ACCOUNT" to "TO_ACCOUNT",
            "받는곳" to "TO_ACCOUNT",
            "입금계좌" to "TO_ACCOUNT",
            "입금" to "TO_ACCOUNT",
            "MERCHANT" to "MERCHANT",
            "결제처" to "MERCHANT",
            "제목" to "MERCHANT",
            "QUANTITY" to "QUANTITY",
            "총수량" to "QUANTITY",
            "수량" to "QUANTITY"
        )
        val defaultSteps = listOf("ITEMS", "AMOUNT", "FROM_ACCOUNT", "TO_ACCOUNT", "MERCHANT", "QUANTITY")
        val parsed = rawOrder.split(",", "\n", "|")
            .map { token ->
                val clean = token.trim()
                reverseMap[clean] ?: reverseMap[clean.uppercase(Locale.KOREA)]
            }
            .filterNotNull()
            .distinct()
            .toMutableList()

        for (step in defaultSteps) {
            if (!parsed.contains(step)) parsed.add(step)
        }
        return parsed.joinToString(",")
    }

    private fun showParserTemplateDialog(existing: ParserTemplate?) {
        val isDark = LedgerStorage.isDarkMode(this)
        val labelColor = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#111827")
        val secColor = if (isDark) Color.parseColor("#98989D") else Color.parseColor("#6B7280")
        val sectionBg = if (isDark) Color.parseColor("#232326") else Color.parseColor("#F3F4F6")

        var savedDialogScrollY = 0
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setOnScrollChangeListener { _, _, scrollY, _, _ ->
                if (scrollY > 0 || savedDialogScrollY == 0) {
                    savedDialogScrollY = scrollY
                }
            }
        }

        fun keepDialogScrollPosition() {
            val targetY = savedDialogScrollY
            if (targetY > 0) {
                scroll.post { scroll.scrollTo(0, targetY) }
                scroll.postDelayed({ scroll.scrollTo(0, targetY) }, 120L)
            }
        }

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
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
            isNumber: Boolean = false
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
                styleDialogEditText(this, isDark)
            }
            parent.addView(edit)
            return edit
        }

        fun attachScrollPreserveListener(spinner: Spinner) {
            spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    keepDialogScrollPosition()
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {
                    keepDialogScrollPosition()
                }
            }
        }

        // 1. 기본 조건 및 분류 카드
        val basicCard = makeSectionCard()
        addSectionTitle(basicCard, "1. 기본 조건 및 분류")
        val nameEdit = addTextEdit(basicCard, "규칙 이름", existing?.name ?: "", "예: 쿠팡 다품목 주문")
        val includeEdit = addTextEdit(basicCard, "포함 단어 (쉼표 구분)", existing?.includeWords ?: "", "예: 쿠팡, 구매금액, 판매자")
        val excludeEdit = addTextEdit(basicCard, "제외 단어 (해당 줄 제외)", existing?.excludeWords ?: "", "예: 할인금액, 배송비")

        basicCard.addView(TextView(this).apply {
            text = "종류 및 카테고리"
            textSize = sp(11.5f)
            setTextColor(secColor)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(6), 0, dp(3))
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
        attachScrollPreserveListener(actionSpinner)
        basicCard.addView(actionSpinner)

        val catIdx = NotificationParser.CATEGORIES.indexOf(existing?.category ?: "기타").coerceAtLeast(0)
        val catSpinner = makeThemedSpinner(isDark, NotificationParser.CATEGORIES, catIdx)
        attachScrollPreserveListener(catSpinner)
        basicCard.addView(catSpinner)
        box.addView(basicCard)

        // 2. 세부 품목 선추출 및 인식 순서 카드
        val orderCard = makeSectionCard()
        addSectionTitle(orderCard, "2. 세부 품목 선추출 및 인식 순서")

        var multiItemOn = existing?.multiItemEnabled ?: false
        var excludeItemsOn = existing?.excludeExtractedItems ?: true

        val multiBtnView = TextView(this).apply {
            text = if (multiItemOn) "✓ 여러 세부 품목 블록 자동 분리 (켜짐)" else "여러 세부 품목 블록 자동 분리 (꺼짐)"
            textSize = sp(12f)
            setTypeface(null, Typeface.BOLD)
            setTextColor(if (multiItemOn) Color.WHITE else labelColor)
            background = roundBg(
                if (multiItemOn) Color.parseColor("#B93844")
                else if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#E5E5EA"),
                12
            )
            setPadding(dp(12), dp(8), dp(12), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(4) }
        }
        orderCard.addView(multiBtnView)

        val blockEndEdit = addTextEdit(
            orderCard,
            "세부 품목 끝 기준 문자",
            existing?.multiItemBlockEnd ?: "판매자",
            "예: 판매자"
        )

        val excludeItemsBtnView = TextView(this).apply {
            text = if (excludeItemsOn) "✓ 추출된 세부 품목 문자를 원문에서 제외 (켜짐)" else "추출된 세부 품목 문자를 원문에서 제외 (꺼짐)"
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
                topMargin = dp(6)
                bottomMargin = dp(4)
            }
        }
        orderCard.addView(excludeItemsBtnView)

        multiBtnView.setOnClickListener {
            multiItemOn = !multiItemOn
            multiBtnView.text = if (multiItemOn) "✓ 여러 세부 품목 블록 자동 분리 (켜짐)" else "여러 세부 품목 블록 자동 분리 (꺼짐)"
            multiBtnView.setTextColor(if (multiItemOn) Color.WHITE else labelColor)
            multiBtnView.background = roundBg(
                if (multiItemOn) Color.parseColor("#B93844")
                else if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#E5E5EA"),
                12
            )
            keepDialogScrollPosition()
        }

        excludeItemsBtnView.setOnClickListener {
            excludeItemsOn = !excludeItemsOn
            excludeItemsBtnView.text = if (excludeItemsOn) "✓ 추출된 세부 품목 문자를 원문에서 제외 (켜짐)" else "추출된 세부 품목 문자를 원문에서 제외 (꺼짐)"
            excludeItemsBtnView.setTextColor(if (excludeItemsOn) Color.WHITE else labelColor)
            excludeItemsBtnView.background = roundBg(
                if (excludeItemsOn) Color.parseColor("#B93844")
                else if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#E5E5EA"),
                12
            )
            keepDialogScrollPosition()
        }

        val initialKoreanOrder = orderCodesToKorean(
            existing?.extractionOrder ?: "ITEMS,AMOUNT,FROM_ACCOUNT,TO_ACCOUNT,MERCHANT,QUANTITY"
        )
        val orderEdit = addTextEdit(
            orderCard,
            "인식 순서 (세부품목, 총금액, 보낸곳, 받는곳, 결제처, 총수량)",
            initialKoreanOrder,
            "예: 세부품목, 총금액, 결제처, 총수량"
        )
        box.addView(orderCard)

        // 3. 항목별 추출 기준 카드들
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
        ): FieldExtractorInputs {
            val card = makeSectionCard()
            addSectionTitle(card, fieldLabel)

            val modeIdx = findModeIndex(options, initialCode)
            val spinner = makeThemedSpinner(isDark, options.map { it.koreanLabel }, modeIdx)
            attachScrollPreserveListener(spinner)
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

            return FieldExtractorInputs(options, spinner, valueEdit, startEdit, endEdit)
        }

        val textOptions = listOf(
            ModeOption("AUTO", "자동"),
            ModeOption("FIXED", "고정"),
            ModeOption("AFTER", "~뒤 (~다음)"),
            ModeOption("BEFORE", "~앞 (~이전)"),
            ModeOption("BETWEEN", "~사이 (두 문자 사이)")
        )

        val amountOptions = listOf(
            ModeOption("FIRST", "첫 번째 금액"),
            ModeOption("LAST", "마지막 금액"),
            ModeOption("FIXED", "고정 금액"),
            ModeOption("AFTER", "~뒤 금액"),
            ModeOption("BEFORE", "~앞 금액"),
            ModeOption("BETWEEN", "~사이 금액")
        )

        val itemInputs = addExtractorBlock(
            fieldLabel = "단일 품목 추출",
            options = textOptions,
            initialCode = existing?.itemMode ?: "AUTO",
            initialValue = existing?.itemValue ?: "",
            initialStart = existing?.itemStart ?: "",
            initialEnd = existing?.itemEnd ?: "",
            valueHint = "고정 품목명 또는 ~뒤/~앞 기준 문자",
            startHint = "시작 문자 (예: 품목:)",
            endHint = "끝 문자 (예: ₩)"
        )

        val amountInputs = addExtractorBlock(
            fieldLabel = "총 금액 추출",
            options = amountOptions,
            initialCode = existing?.amountMode ?: "FIRST",
            initialValue = existing?.amountValue ?: "",
            initialStart = existing?.amountStart ?: "",
            initialEnd = existing?.amountEnd ?: "",
            valueHint = "고정 금액(숫자) 또는 ~뒤/~앞 기준 문자",
            startHint = "시작 문자 (예: 합계)",
            endHint = "끝 문자 (예: 원)"
        )

        val quantityInputs = addExtractorBlock(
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

        val merchantInputs = addExtractorBlock(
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

        val fromAccInputs = addExtractorBlock(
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

        val toAccInputs = addExtractorBlock(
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

        var dialogRef: AlertDialog? = null
        if (existing != null) {
            box.addView(makePillButton(isDark, "규칙 삭제", isActive = false) {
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
            })
        }

        scroll.addView(box)

        dialogRef = AlertDialog.Builder(this, getDialogTheme(isDark))
            .setTitle(if (existing == null) "양식 규칙 추가" else "양식 규칙 수정")
            .setView(scroll)
            .setPositiveButton("저장") { _, _ ->
                val tplName = nameEdit.text.toString().trim()
                val incWords = includeEdit.text.toString().trim()
                if (tplName.isEmpty() || incWords.isEmpty()) {
                    Toast.makeText(this, "규칙 이름과 포함 단어를 입력해 주세요.", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }

                val actionCode = actionKeys.getOrElse(actionSpinner.selectedItemPosition) { "exp" }
                val selectedCat = catSpinner.selectedItem.toString()
                val mappedOrder = koreanOrderToCodes(orderEdit.text.toString().trim())

                val built = ParserTemplate(
                    id = existing?.id ?: "",
                    name = tplName,
                    includeWords = incWords,
                    excludeWords = excludeEdit.text.toString().trim(),
                    actionType = actionCode,
                    category = selectedCat,
                    multiItemEnabled = multiItemOn,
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
                    amountMode = getSelectedModeCode(amountInputs),
                    amountValue = amountInputs.valueEdit.text.toString().trim(),
                    amountStart = amountInputs.startEdit.text.toString().trim(),
                    amountEnd = amountInputs.endEdit.text.toString().trim(),
                    quantityMode = getSelectedModeCode(quantityInputs),
                    quantityValue = quantityInputs.valueEdit.text.toString().trim(),
                    quantityStart = quantityInputs.startEdit.text.toString().trim(),
                    quantityEnd = quantityInputs.endEdit.text.toString().trim()
                )

                if (existing == null) {
                    LedgerStorage.addParserTemplate(this, built)
                } else {
                    LedgerStorage.updateParserTemplate(this, built)
                }
                refreshUI()
                Toast.makeText(this, "\"$tplName\" 규칙이 저장되었습니다.", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("취소", null)
            .show()
    }
