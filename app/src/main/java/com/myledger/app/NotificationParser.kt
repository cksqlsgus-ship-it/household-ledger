package com.myledger.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class FilterDecision {
    PASS,
    IGNORE,
    UNMATCHED
}

data class ParsedMetaCacheEntry(
    val paymentMethod: String,
    val isPending: Boolean,
    val matchedTemplateId: String,
    val matchedTemplateName: String
)

data class ParsedItemEntry(
    val name: String,
    val qty: Int,
    val amount: Long,
    val category: String
)

data class ParsedNotification(
    val shouldSave: Boolean,
    val type: String,
    val category: String,
    val title: String,
    val merchant: String,
    val fromAccount: String,
    val paymentMethod: String,
    val toAccount: String,
    val balanceInfo: String,
    val itemSummary: String,
    val totalQuantity: String,
    val amount: Long,
    val cleanRawText: String,
    val itemsJson: String,
    val parsedTimestamp: Long? = null,
    val parsedDateLabel: String = "",
    val isPending: Boolean = false,
    val matchedTemplateId: String = "",
    val matchedTemplateName: String = ""
)

data class TemplatePreviewResult(
    val cleanedText: String,
    val itemExcludedText: String,
    val remainingTextAfterItems: String,
    val parsed: ParsedNotification,
    val extractionSources: Map<String, String> = emptyMap(),
    val warnings: List<String> = emptyList()
)

private data class SpanMatch(
    val text: String,
    val fullRange: IntRange,
    val valueRange: IntRange
)

private data class AmountCandidate(
    val value: Long,
    val range: IntRange,
    val hasCurrencyUnit: Boolean
)

private data class AmountExtractionOutcome(
    val amount: Long?,
    val range: IntRange?,
    val source: String
)

object NotificationParser {

    val DEFAULT_CATEGORIES = listOf(
        "식비",
        "카페/간식",
        "쇼핑/생활",
        "교통/차량",
        "구독/통신",
        "의료/건강",
        "고정 지출",
        "수입",
        "기타"
    )

    @Volatile
    var CATEGORIES: List<String> = DEFAULT_CATEGORIES

    val DEFAULT_EXTRACTION_ORDER = listOf(
        "ITEMS",
        "ITEM_AMOUNT",
        "ITEM_QUANTITY",
        "AMOUNT",
        "QUANTITY",
        "TIME",
        "TITLE",
        "MERCHANT",
        "FROM_ACCOUNT",
        "PAYMENT_METHOD",
        "TO_ACCOUNT"
    )

    private val NON_CURRENCY_UNIT_REGEX = Regex(
        "^\\s*(?:ml|mg|kg|cm|mm|kcal|oz|ea|g|l|m|개입|인분|개|입|봉|팩|병|박스|캔|매|장|권|회|차|년|월|일|시|분|초|%|점|명|인|호|층|번)(?![가-힣a-zA-Z0-9])",
        RegexOption.IGNORE_CASE
    )

    private val parsedMetaCache = object : LinkedHashMap<String, ParsedMetaCacheEntry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ParsedMetaCacheEntry>?): Boolean {
            return size > 64
        }
    }

    @Synchronized
    fun peekParsedMeta(raw: String): ParsedMetaCacheEntry? {
        val key = raw.trim()
        if (key.isEmpty()) return null
        return parsedMetaCache[key]
    }

    @Synchronized
    private fun cacheParsedMeta(rawKeys: List<String>, entry: ParsedMetaCacheEntry) {
        for (raw in rawKeys) {
            val key = raw.trim()
            if (key.isNotEmpty()) {
                parsedMetaCache[key] = entry
            }
        }
    }

    fun normalizeCategory(raw: String): String {
        val clean = raw.trim()
        if (clean.isEmpty()) return "기타"
        if (DEFAULT_CATEGORIES.contains(clean)) return clean
        val lower = clean.lowercase(Locale.KOREA)
        return when {
            lower.contains("고정") || lower.contains("자동이체") || lower.contains("이체") || lower.contains("월세") || lower.contains("관리비") -> "고정 지출"
            lower.contains("식비") || lower.contains("음식") || lower.contains("배달") || lower.contains("식당") || lower.contains("마트") -> "식비"
            lower.contains("카페") || lower.contains("간식") || lower.contains("커피") || lower.contains("디저트") -> "카페/간식"
            lower.contains("쇼핑") || lower.contains("생활") || lower.contains("쿠팡") || lower.contains("네이버") -> "쇼핑/생활"
            lower.contains("교통") || lower.contains("차량") || lower.contains("주유") || lower.contains("택시") || lower.contains("지하철") || lower.contains("버스") -> "교통/차량"
            lower.contains("구독") || lower.contains("통신") || lower.contains("휴대폰") || lower.contains("인터넷") -> "구독/통신"
            lower.contains("의료") || lower.contains("건강") || lower.contains("병원") || lower.contains("약국") -> "의료/건강"
            lower.contains("수입") || lower.contains("급여") || lower.contains("월급") || lower.contains("입금") -> "수입"
            else -> "기타"
        }
    }

    private fun matchesKeywordExpression(haystackLower: String, expression: String): Boolean {
        return LedgerStorage.matchesKeywordGroups(haystackLower, expression)
    }

    fun findMatchingTemplate(templates: List<ParserTemplate>, text: String): ParserTemplate? {
        val lower = text.lowercase(Locale.KOREA)
        if (lower.isBlank()) return null
        for (tpl in templates) {
            if (!LedgerStorage.hasAnyKeyword(tpl.includeWords)) continue
            if (matchesKeywordExpression(lower, tpl.includeWords)) {
                return tpl
            }
        }
        return null
    }

    fun findAllMatchingTemplates(templates: List<ParserTemplate>, text: String): List<ParserTemplate> {
        val lower = text.lowercase(Locale.KOREA)
        if (lower.isBlank()) return emptyList()
        return templates.filter { tpl ->
            LedgerStorage.hasAnyKeyword(tpl.includeWords) && matchesKeywordExpression(lower, tpl.includeWords)
        }
    }

    fun findMatchingFixedExpense(fixedList: List<FixedExpenseItem>, text: String): FixedExpenseItem? {
        val lower = text.lowercase(Locale.KOREA)
        if (lower.isBlank()) return null
        for (fe in fixedList) {
            if (!LedgerStorage.hasAnyKeyword(fe.keyword)) continue
            if (matchesKeywordExpression(lower, fe.keyword)) {
                return fe
            }
        }
        return null
    }

    // 필터 판정 순서: 1) 단어 통과·무시 규칙 -> 2) 템플릿 -> 3) 자동이체 (사전 납부예정 제거)
    fun evaluateFilterDecision(
        context: Context,
        text: String,
        @Suppress("UNUSED_PARAMETER") allowPreBillUpdate: Boolean = true
    ): FilterDecision {
        val lower = text.lowercase(Locale.KOREA)
        if (lower.isBlank()) return FilterDecision.UNMATCHED

        // 1. 단어 통과·무시·자동분류 규칙 최우선 평가 (목록 위쪽 순서대로 우선 적용)
        val rules = LedgerStorage.getAutoRules(context)
        for (rule in rules) {
            val hasInclude = LedgerStorage.hasAnyKeyword(rule.keyword)
            val hasIgnore = LedgerStorage.hasAnyKeyword(rule.ignoreKeywords)
            val incMatched = hasInclude && matchesKeywordExpression(lower, rule.keyword)
            val ignMatched = hasIgnore && matchesKeywordExpression(lower, rule.ignoreKeywords)

            val isIgnoreAction = (rule.action == "ignore" || rule.action == "delete")
            if (isIgnoreAction) {
                if (ignMatched) return FilterDecision.IGNORE
                if (!hasIgnore && incMatched) return FilterDecision.IGNORE
            } else {
                if (incMatched) return FilterDecision.PASS
                if (ignMatched) return FilterDecision.IGNORE
            }
        }

        // 2. 양식 규칙(템플릿) 평가 (목록 위쪽 순서대로 우선 적용)
        val templates = LedgerStorage.getParserTemplates(context)
        val matchedTpl = findMatchingTemplate(templates, text)
        if (matchedTpl != null) {
            return if (matchedTpl.actionType == "delete") {
                FilterDecision.IGNORE
            } else {
                FilterDecision.PASS
            }
        }

        // 3. 자동이체·고정 규칙 평가 (목록 위쪽 순서대로 우선 적용)
        val activeFixed = LedgerStorage.getFixedExpenses(context).filter {
            FixedRuleMetaStore.getMeta(context, it.id).enabled
        }
        if (findMatchingFixedExpense(activeFixed, text) != null) {
            return FilterDecision.PASS
        }

        return FilterDecision.UNMATCHED
    }

    fun parse(context: Context, title: String, body: String): ParsedNotification {
        LedgerStorage.getCategories(context)
        val rawCombined = listOf(title.trim(), body.trim())
            .filter { it.isNotEmpty() }
            .joinToString("\n")

        if (rawCombined.isBlank()) {
            return emptyParsedResult(rawCombined)
        }

        val templates = LedgerStorage.getParserTemplates(context)
        val matchedTpl = findMatchingTemplate(templates, rawCombined)
        if (matchedTpl != null) {
            if (matchedTpl.actionType == "delete") {
                return emptyParsedResult(rawCombined).copy(
                    matchedTemplateId = matchedTpl.id,
                    matchedTemplateName = matchedTpl.name
                )
            }
            val result = parseWithTemplate(context, matchedTpl, rawCombined).parsed
            cacheParsedMeta(
                listOf(rawCombined, result.cleanRawText),
                ParsedMetaCacheEntry(
                    paymentMethod = result.paymentMethod,
                    isPending = result.isPending,
                    matchedTemplateId = result.matchedTemplateId,
                    matchedTemplateName = result.matchedTemplateName
                )
            )
            return result
        }

        val fixedList = LedgerStorage.getFixedExpenses(context).filter {
            FixedRuleMetaStore.getMeta(context, it.id).enabled
        }
        val matchedFixed = findMatchingFixedExpense(fixedList, rawCombined)
        if (matchedFixed != null) {
            val result = parseWithFixedRule(matchedFixed, rawCombined, title.trim())
            cacheParsedMeta(
                listOf(rawCombined, result.cleanRawText),
                ParsedMetaCacheEntry(
                    paymentMethod = result.paymentMethod,
                    isPending = result.isPending,
                    matchedTemplateId = result.matchedTemplateId,
                    matchedTemplateName = result.matchedTemplateName
                )
            )
            return result
        }

        val result = parseGeneric(context, title.trim(), body.trim(), rawCombined)
        cacheParsedMeta(
            listOf(rawCombined, result.cleanRawText),
            ParsedMetaCacheEntry(
                paymentMethod = result.paymentMethod,
                isPending = result.isPending,
                matchedTemplateId = result.matchedTemplateId,
                matchedTemplateName = result.matchedTemplateName
            )
        )
        return result
    }

    fun previewTemplate(context: Context, tpl: ParserTemplate, sampleText: String): TemplatePreviewResult {
        val trimmed = sampleText.trim()
        if (trimmed.isEmpty()) {
            return TemplatePreviewResult(
                cleanedText = "",
                itemExcludedText = "",
                remainingTextAfterItems = "",
                parsed = emptyParsedResult("").copy(
                    matchedTemplateId = tpl.id,
                    matchedTemplateName = tpl.name
                )
            )
        }
        if (tpl.actionType == "delete") {
            val cleaned = applyExclusionRules(trimmed, tpl.excludeWords)
            return TemplatePreviewResult(
                cleanedText = cleaned,
                itemExcludedText = cleaned,
                remainingTextAfterItems = cleaned,
                parsed = emptyParsedResult(cleaned).copy(
                    matchedTemplateId = tpl.id,
                    matchedTemplateName = tpl.name
                ),
                extractionSources = mapOf("ACTION" to "자동삭제 템플릿")
            )
        }
        return parseWithTemplate(context, tpl, trimmed)
    }

    private fun emptyParsedResult(raw: String): ParsedNotification {
        return ParsedNotification(
            shouldSave = false,
            type = "exp",
            category = "기타",
            title = "",
            merchant = "",
            fromAccount = "",
            paymentMethod = "",
            toAccount = "",
            balanceInfo = "",
            itemSummary = "",
            totalQuantity = "",
            amount = 0L,
            cleanRawText = raw,
            itemsJson = "[]"
        )
    }

    private fun normTextMode(raw: String): String {
        val m = raw.trim().uppercase(Locale.KOREA)
        return if (m.isEmpty() || m == "AUTO") "NONE" else m
    }

    private fun normAmountMode(raw: String): String {
        val m = raw.trim().uppercase(Locale.KOREA)
        return if (m.isEmpty() || m == "AUTO") "FIRST" else m
    }

    private fun normTimeMode(raw: String): String {
        val m = raw.trim().uppercase(Locale.KOREA)
        return if (m.isEmpty() || m == "AUTO") "RECEIPT_TIME" else m
    }

    private fun parseWithTemplate(
        context: Context,
        tpl: ParserTemplate,
        rawText: String
    ): TemplatePreviewResult {
        val cleanedText = applyExclusionRules(rawText, tpl.excludeWords)
        val itemExcludedText = applyExclusionRules(cleanedText, tpl.itemExcludeWords)

        val accounts = LedgerStorage.getAccounts(context)
        val cards = LedgerStorage.getCards(context)

        val type = when (tpl.actionType) {
            "inc" -> "inc"
            "trn" -> "trn"
            else -> "exp"
        }
        val baseCategory = normalizeCategory(tpl.category.ifBlank { if (type == "inc") "수입" else "기타" })

        val orderSteps = parseExtractionOrder(tpl.extractionOrder)
        val sources = linkedMapOf<String, String>()
        val warnings = mutableListOf<String>()

        val extractedItems = mutableListOf<ParsedItemEntry>()
        var workingText = itemExcludedText
        var remainingTextAfterItems = itemExcludedText
        var itemsExecuted = false

        var outTitle = ""
        var outMerchant = ""
        var outFromAcc = ""
        var outPayMethod = ""
        var outToAcc = ""
        var outAmount: Long? = null
        var outQuantity = ""
        var outTimestamp: Long? = null
        var outDateLabel = ""

        val itemModeNorm = normTextMode(tpl.itemMode)
        val itemAmtIdx = orderSteps.indexOf("ITEM_AMOUNT").let { if (it < 0) 99 else it }
        val itemQtyIdx = orderSteps.indexOf("ITEM_QUANTITY").let { if (it < 0) 99 else it }
        val extractQtyBeforeAmt = itemQtyIdx < itemAmtIdx

        fun runItemExtraction() {
            if (itemsExecuted) return
            itemsExecuted = true
            if (itemModeNorm == "NONE") {
                sources["ITEMS"] = "사용 안 함 (저장 시 단일 품목 1건으로 자동 저장)"
                return
            }
            val (items, remaining, itemWarn) = extractMultipleItems(
                sourceText = workingText,
                tpl = tpl,
                defaultCategory = baseCategory,
                extractQtyBeforeAmt = extractQtyBeforeAmt
            )
            extractedItems.addAll(items)
            warnings.addAll(itemWarn)
            if (tpl.excludeExtractedItems && items.isNotEmpty()) {
                workingText = remaining
            }
            remainingTextAfterItems = workingText
            sources["ITEMS"] = if (items.isNotEmpty()) {
                "${items.size}건 추출 성공 (${modeKoreanName(itemModeNorm)})"
            } else {
                "추출 실패 (${modeKoreanName(itemModeNorm)} 일치 없음)"
            }
        }

        fun runStep(step: String) {
            val currentSource = workingText
            when (step) {
                "ITEMS" -> runItemExtraction()
                "AMOUNT" -> {
                    val mode = normAmountMode(tpl.amountMode)
                    if (mode == "ITEM_SUM") {
                        if (!itemsExecuted && itemModeNorm != "NONE") runItemExtraction()
                        if (extractedItems.isNotEmpty()) {
                            outAmount = extractedItems.sumOf { it.amount }
                            sources["AMOUNT"] = "세부품목 합산 (${extractedItems.size}건)"
                        } else {
                            outAmount = null
                            sources["AMOUNT"] = "추출 실패 (세부품목 없음)"
                        }
                    } else {
                        val outcome = extractAmountByRule(
                            text = currentSource,
                            mode = mode,
                            value = tpl.amountValue,
                            start = tpl.amountStart,
                            end = tpl.amountEnd
                        )
                        outAmount = outcome.amount
                        sources["AMOUNT"] = outcome.source
                    }
                }
                "QUANTITY" -> {
                    val mode = normTextMode(tpl.quantityMode)
                    when (mode) {
                        "NONE" -> {
                            outQuantity = ""
                            sources["QUANTITY"] = "사용 안 함"
                        }
                        "ITEM_SUM" -> {
                            if (!itemsExecuted && itemModeNorm != "NONE") runItemExtraction()
                            if (extractedItems.isNotEmpty()) {
                                val sumQ = extractedItems.sumOf { it.qty.coerceAtLeast(1) }
                                outQuantity = "${sumQ}개"
                                sources["QUANTITY"] = "세부품목 수량 합산 (${sumQ}개)"
                            } else {
                                outQuantity = ""
                                sources["QUANTITY"] = "추출 실패 (세부품목 없음)"
                            }
                        }
                        else -> {
                            val hit = extractTextByRule(currentSource, mode, tpl.quantityValue, tpl.quantityStart, tpl.quantityEnd)
                            outQuantity = hit.orEmpty()
                            sources["QUANTITY"] = if (hit != null) "규칙 성공 (${modeKoreanName(mode)})" else "추출 실패 (${modeKoreanName(mode)} 일치 없음)"
                        }
                    }
                }
                "TIME" -> {
                    val mode = normTimeMode(tpl.timeMode)
                    if (mode == "RECEIPT_TIME" || mode == "NONE") {
                        outTimestamp = null
                        outDateLabel = ""
                        sources["TIME"] = "알림 수신 시각 사용"
                    } else {
                        val timeRaw = extractTextByRule(currentSource, mode, tpl.timeValue, tpl.timeStart, tpl.timeEnd)
                        if (timeRaw != null && timeRaw.isNotBlank()) {
                            val (ts, label) = parseTimeStringStrict(timeRaw)
                            outTimestamp = ts
                            outDateLabel = label
                            sources["TIME"] = if (ts != null) {
                                "규칙 성공 (${modeKoreanName(mode)} · 연·월·일 반영)"
                            } else {
                                "문자 추출됨 (${modeKoreanName(mode)} · 연/날짜 누락으로 수신시각 정렬)"
                            }
                        } else {
                            outTimestamp = null
                            outDateLabel = ""
                            sources["TIME"] = "추출 실패 (${modeKoreanName(mode)} 일치 없음)"
                        }
                    }
                }
                "TITLE" -> {
                    val mode = normTextMode(tpl.titleMode)
                    if (mode == "NONE") {
                        outTitle = ""
                        sources["TITLE"] = "사용 안 함"
                    } else {
                        val hit = extractTextByRule(currentSource, mode, tpl.titleValue, tpl.titleStart, tpl.titleEnd)
                        outTitle = hit.orEmpty()
                        sources["TITLE"] = if (hit != null) "규칙 성공 (${modeKoreanName(mode)})" else "추출 실패 (${modeKoreanName(mode)} 일치 없음)"
                    }
                }
                "MERCHANT" -> {
                    val mode = normTextMode(tpl.merchantMode)
                    if (mode == "NONE") {
                        outMerchant = ""
                        sources["MERCHANT"] = "사용 안 함"
                    } else {
                        val hit = extractTextByRule(currentSource, mode, tpl.merchantValue, tpl.merchantStart, tpl.merchantEnd)
                        outMerchant = hit.orEmpty()
                        sources["MERCHANT"] = if (hit != null) "규칙 성공 (${modeKoreanName(mode)})" else "추출 실패 (${modeKoreanName(mode)} 일치 없음)"
                    }
                }
                "FROM_ACCOUNT" -> {
                    val mode = normTextMode(tpl.fromAccountMode)
                    if (mode == "NONE") {
                        outFromAcc = ""
                        sources["FROM_ACCOUNT"] = "사용 안 함"
                    } else {
                        val hit = resolveAccountField(currentSource, mode, tpl.fromAccountValue, tpl.fromAccountStart, tpl.fromAccountEnd, accounts)
                        outFromAcc = hit.orEmpty()
                        sources["FROM_ACCOUNT"] = if (hit != null) "규칙 성공 (${modeKoreanName(mode)})" else "추출 실패 (${modeKoreanName(mode)} 일치 없음)"
                    }
                }
                "PAYMENT_METHOD" -> {
                    val mode = normTextMode(tpl.paymentMethodMode)
                    if (mode == "NONE") {
                        outPayMethod = ""
                        sources["PAYMENT_METHOD"] = "사용 안 함"
                    } else {
                        val (cardName, linkedAccName) = resolveCardField(
                            text = currentSource,
                            mode = mode,
                            value = tpl.paymentMethodValue,
                            start = tpl.paymentMethodStart,
                            end = tpl.paymentMethodEnd,
                            cards = cards,
                            accounts = accounts
                        )
                        outPayMethod = cardName.orEmpty()
                        sources["PAYMENT_METHOD"] = if (cardName != null) "규칙 성공 (${modeKoreanName(mode)})" else "추출 실패 (${modeKoreanName(mode)} 일치 없음)"
                        if (outFromAcc.isBlank() && linkedAccName.isNotBlank()) {
                            outFromAcc = linkedAccName
                            sources["FROM_ACCOUNT"] = "카드 연결 통장 자동 채움"
                        }
                    }
                }
                "TO_ACCOUNT" -> {
                    val mode = normTextMode(tpl.toAccountMode)
                    if (mode == "NONE") {
                        outToAcc = ""
                        sources["TO_ACCOUNT"] = "사용 안 함"
                    } else {
                        val hit = resolveAccountField(currentSource, mode, tpl.toAccountValue, tpl.toAccountStart, tpl.toAccountEnd, accounts)
                        outToAcc = hit.orEmpty()
                        sources["TO_ACCOUNT"] = if (hit != null) "규칙 성공 (${modeKoreanName(mode)})" else "추출 실패 (${modeKoreanName(mode)} 일치 없음)"
                    }
                }
            }
        }

        val executedSteps = mutableSetOf<String>()
        for (step in orderSteps) {
            if (executedSteps.add(step)) {
                runStep(step)
            }
        }

        // 순서 목록에서 빠져 있지만 규칙이 설정되어 있는 필드 보완 실행 (규칙 없는 항목은 빈칸 유지)
        val allFieldSteps = listOf(
            "ITEMS", "AMOUNT", "QUANTITY", "TIME", "TITLE", "MERCHANT",
            "FROM_ACCOUNT", "PAYMENT_METHOD", "TO_ACCOUNT"
        )
        for (step in allFieldSteps) {
            if (!executedSteps.contains(step)) {
                runStep(step)
            }
        }

        // 카드가 선택/추출됐는데 보낸 통장이 비어 있으면 카드 연결 통장 자동 채움 (유지)
        if (outPayMethod.isNotBlank() && outFromAcc.isBlank()) {
            val matchedCard = cards.firstOrNull {
                it.name.equals(outPayMethod, ignoreCase = true) ||
                    outPayMethod.contains(it.name, ignoreCase = true)
            }
            if (matchedCard != null && matchedCard.linkedAccountId.isNotBlank()) {
                val acc = accounts.firstOrNull { it.id == matchedCard.linkedAccountId }
                if (acc != null) {
                    outFromAcc = formatAccountName(acc)
                    sources["FROM_ACCOUNT"] = "카드 연결 통장 자동 채움"
                }
            }
        }

        val finalAmount = outAmount ?: 0L
        val itemsJson = serializeItems(extractedItems)
        val itemSummary = formatItemsSummary(extractedItems)
        val balanceInfo = extractBalanceInfo(cleanedText)
        val isPending = tpl.isPendingPayment && type != "inc"

        val parsed = ParsedNotification(
            shouldSave = (outAmount != null && finalAmount > 0L),
            type = type,
            category = baseCategory,
            title = outTitle,
            merchant = outMerchant,
            fromAccount = outFromAcc,
            paymentMethod = outPayMethod,
            toAccount = outToAcc,
            balanceInfo = balanceInfo,
            itemSummary = itemSummary,
            totalQuantity = outQuantity,
            amount = finalAmount,
            cleanRawText = cleanedText,
            itemsJson = itemsJson,
            parsedTimestamp = outTimestamp,
            parsedDateLabel = outDateLabel,
            isPending = isPending,
            matchedTemplateId = tpl.id,
            matchedTemplateName = tpl.name
        )

        return TemplatePreviewResult(
            cleanedText = cleanedText,
            itemExcludedText = itemExcludedText,
            remainingTextAfterItems = remainingTextAfterItems,
            parsed = parsed,
            extractionSources = sources,
            warnings = warnings
        )
    }

    private fun parseWithFixedRule(
        fe: FixedExpenseItem,
        rawText: String,
        fallbackTitle: String
    ): ParsedNotification {
        val cleanedText = applyExclusionRules(rawText, fe.excludeWords)
        val type = when (fe.actionType) {
            "inc" -> "inc"
            "trn" -> "trn"
            else -> "exp"
        }
        val defaultCat = if (type == "inc") "수입" else "고정 지출"
        val category = normalizeCategory(fe.category.ifBlank { defaultCat })

        val extractedAmt = extractFirstAmount(cleanedText)
        val amount = if (extractedAmt != null && extractedAmt > 0L) extractedAmt else fe.amount

        val title = fe.title.ifBlank { fallbackTitle }
        val merchant = fe.merchant.ifBlank { fe.title }
        val fromAcc = fe.fromAccount
        val toAcc = if (type == "inc") fe.toAccount.ifBlank { fe.fromAccount } else fe.toAccount

        val items = listOf(ParsedItemEntry(title.ifBlank { "자동이체" }, 1, amount, category))

        return ParsedNotification(
            shouldSave = amount > 0L,
            type = type,
            category = category,
            title = title,
            merchant = merchant,
            fromAccount = fromAcc,
            paymentMethod = "",
            toAccount = toAcc,
            balanceInfo = extractBalanceInfo(cleanedText),
            itemSummary = formatItemsSummary(items),
            totalQuantity = "1건",
            amount = amount,
            cleanRawText = cleanedText,
            itemsJson = serializeItems(items),
            isPending = false,
            matchedTemplateId = "",
            matchedTemplateName = ""
        )
    }

    private fun parseGeneric(
        context: Context,
        title: String,
        body: String,
        rawCombined: String
    ): ParsedNotification {
        val lower = rawCombined.lowercase(Locale.KOREA)
        val amount = extractFirstAmount(rawCombined) ?: 0L
        if (amount <= 0L) return emptyParsedResult(rawCombined)

        var type = when {
            lower.contains("입금") || lower.contains("급여") || lower.contains("월급") || lower.contains("환불") || lower.contains("취소") -> "inc"
            lower.contains("이체") || lower.contains("송금") -> "trn"
            else -> "exp"
        }
        var category = guessCategory(lower, type)

        // 자동 분류 규칙 반영
        val rules = LedgerStorage.getAutoRules(context)
        for (rule in rules) {
            if (rule.action != "transfer" && rule.action != "category") continue
            if (LedgerStorage.hasAnyKeyword(rule.keyword) && matchesKeywordExpression(lower, rule.keyword)) {
                if (rule.action == "transfer") {
                    type = "trn"
                    category = "고정 지출"
                } else {
                    category = normalizeCategory(rule.category.ifBlank { category })
                }
                break
            }
        }

        val merchant = guessMerchant(body, title, "결제 내역")
        val accounts = LedgerStorage.getAccounts(context)
        val cards = LedgerStorage.getCards(context)

        var matchedCardName = ""
        var matchedFromAcc = ""
        var isPending = false

        for (c in cards) {
            val kws = (c.keywords + "," + c.name + "," + c.issuer)
                .split(",", "\n", "|")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            if (kws.any { LedgerStorage.matchesWildcardToken(lower, it) }) {
                matchedCardName = c.name
                if (c.cardType == "credit" && type != "inc") {
                    isPending = true
                }
                if (c.linkedAccountId.isNotBlank()) {
                    val linked = accounts.firstOrNull { it.id == c.linkedAccountId }
                    if (linked != null) {
                        matchedFromAcc = formatAccountName(linked)
                    }
                }
                break
            }
        }

        if (matchedFromAcc.isBlank()) {
            for (acc in accounts) {
                val kws = (acc.keywords + "," + acc.name + "," + acc.institution)
                    .split(",", "\n", "|")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                if (kws.any { LedgerStorage.matchesWildcardToken(lower, it) }) {
                    matchedFromAcc = formatAccountName(acc)
                    break
                }
            }
        }

        val effectiveTitle = title.ifBlank { merchant }
        val singleItem = listOf(ParsedItemEntry(effectiveTitle, 1, amount, category))

        return ParsedNotification(
            shouldSave = true,
            type = type,
            category = category,
            title = effectiveTitle,
            merchant = merchant,
            fromAccount = if (type == "inc") "" else matchedFromAcc,
            paymentMethod = matchedCardName,
            toAccount = if (type == "inc") matchedFromAcc else "",
            balanceInfo = extractBalanceInfo(rawCombined),
            itemSummary = formatItemsSummary(singleItem),
            totalQuantity = "1개",
            amount = amount,
            cleanRawText = rawCombined,
            itemsJson = serializeItems(singleItem),
            isPending = isPending,
            matchedTemplateId = "",
            matchedTemplateName = ""
        )
    }

    // ===== [NotificationParser.kt 1/2 끝 · 바로 아래 새 줄에 2/2를 이어서 붙여넣으세요] =====
    // ===== [NotificationParser.kt 2/2 시작 · 마지막 조각] =====

    private fun parseExtractionOrder(rawOrder: String): List<String> {
        if (rawOrder.isBlank()) return DEFAULT_EXTRACTION_ORDER
        val tokens = rawOrder.split(",", "\n", "|")
            .map { it.trim().uppercase(Locale.KOREA) }
            .filter { it.isNotEmpty() && it != "NONE" }
            .distinct()
        return if (tokens.isEmpty()) DEFAULT_EXTRACTION_ORDER else tokens
    }

    private fun applyExclusionRules(source: String, rawRules: String): String {
        if (source.isEmpty() || rawRules.isEmpty()) return source
        var text = source
        val ruleSet = LedgerStorage.parseExcludeRuleSet(rawRules)

        // 1. 시작~끝 범위 제외 (양쪽 모두 입력된 범위만 안전하게 실행, 띄어쓰기 구분자 보존)
        for (range in ruleSet.ranges) {
            val startKey = range.start
            val endKey = range.end
            if (startKey.isEmpty() || endKey.isEmpty()) continue

            var safety = 0
            while (safety < 30) {
                safety += 1
                val sIdx = text.indexOf(startKey, ignoreCase = true)
                if (sIdx < 0) break
                val afterStart = sIdx + startKey.length
                val eIdx = text.indexOf(endKey, afterStart, ignoreCase = true)
                if (eIdx < 0) break

                val removeStart = when (range.mode.uppercase(Locale.KOREA)) {
                    "EX", "INC_E" -> afterStart
                    else -> sIdx
                }
                val removeEnd = when (range.mode.uppercase(Locale.KOREA)) {
                    "EX", "INC_S" -> eIdx
                    else -> eIdx + endKey.length
                }
                if (removeEnd <= removeStart) break
                text = text.removeRange(removeStart, removeEnd)
            }
        }

        // 2. 단일 제외 단어 (공백 치환 · 줄 전체 삭제 안 함 · 띄어쓰기/쉼표 보존)
        for (word in ruleSet.words) {
            if (word.isEmpty()) continue
            if (word.contains("*")) {
                val regexPattern = word.split("*").joinToString(".*?") { Regex.escape(it) }
                text = Regex(regexPattern, setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                    .replace(text, " ")
            } else {
                text = text.replace(word, " ", ignoreCase = true)
            }
        }

        return text.lines()
            .map { it.replace(Regex("[ \\t]{2,}"), " ").trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
    }

    private fun extractMultipleItems(
        sourceText: String,
        tpl: ParserTemplate,
        defaultCategory: String,
        extractQtyBeforeAmt: Boolean
    ): Triple<List<ParsedItemEntry>, String, List<String>> {
        val mode = normTextMode(tpl.itemMode)
        if (mode == "NONE") return Triple(emptyList(), sourceText, emptyList())

        val warnings = mutableListOf<String>()

        if (mode == "FIXED") {
            val fixedName = applyExclusionRules(tpl.itemValue, tpl.itemNameIgnoreWords).trim()
            if (fixedName.isEmpty()) return Triple(emptyList(), sourceText, emptyList())
            val qtyRes = extractQuantityByRule(sourceText, tpl.itemQuantityMode, tpl.itemQuantityValue, tpl.itemQuantityStart, tpl.itemQuantityEnd)
            val amtRes = extractAmountByRule(sourceText, normAmountMode(tpl.itemAmountMode), tpl.itemAmountValue, tpl.itemAmountStart, tpl.itemAmountEnd)
            return Triple(
                listOf(ParsedItemEntry(fixedName, qtyRes.first, amtRes.amount ?: 0L, defaultCategory)),
                sourceText,
                warnings
            )
        }

        val blockEnd = tpl.multiItemBlockEnd
        val blockEndPos = if (blockEnd.isNotEmpty()) {
            sourceText.indexOf(blockEnd, ignoreCase = true)
        } else {
            -1
        }
        val scanRegion = if (blockEndPos > 0) sourceText.substring(0, blockEndPos) else sourceText
        val tailAfterBlock = if (blockEndPos > 0) sourceText.substring(blockEndPos) else ""

        if (blockEnd.isEmpty()) {
            warnings.add("세부 품목 끝 기준 글자가 비어 있어 본문 끝까지 탐색했습니다. (추출된 조각만 정밀 삭제됨)")
        } else if (blockEndPos < 0) {
            warnings.add("세부 품목 끝 기준 글자 \"$blockEnd\"를 찾지 못해 본문 끝까지 탐색했습니다.")
        }

        // 사용자가 직접 설정한 총금액 기준 문자가 마지막 품목 뒤에 있으면 상한선으로만 활용 (숨은 단어 없음)
        val userAmountAnchor = getExplicitAmountAnchor(tpl)

        val items = mutableListOf<ParsedItemEntry>()
        val preciseRemovedRanges = mutableListOf<IntRange>()

        var cursor = 0
        var safety = 0
        while (cursor < scanRegion.length && safety < 40) {
            safety += 1
            val match = findNextSpanByRule(
                text = scanRegion,
                fromIndex = cursor,
                mode = mode,
                value = tpl.itemValue,
                start = tpl.itemStart,
                end = tpl.itemEnd
            ) ?: break

            val spanStart = match.fullRange.first
            val spanEndExclusive = match.fullRange.last + 1

            val cleanedName = applyExclusionRules(match.text, tpl.itemNameIgnoreWords)
                .replace("\n", " ")
                .replace(Regex("\\s{2,}"), " ")
                .trim()

            // 다음 품목 시작 전까지를 해당 품목 컨텍스트로 사용
            val nextPeek = findNextSpanByRule(
                text = scanRegion,
                fromIndex = spanEndExclusive,
                mode = mode,
                value = tpl.itemValue,
                start = tpl.itemStart,
                end = tpl.itemEnd
            )
            var contextEnd = nextPeek?.fullRange?.first ?: scanRegion.length

            // 마지막 품목이면서 사용자가 총금액 기준 문자를 직접 지정한 경우, 그 문자 앞까지만 탐색
            if (nextPeek == null && userAmountAnchor.isNotEmpty()) {
                val anchorPos = scanRegion.indexOf(userAmountAnchor, spanEndExclusive, ignoreCase = true)
                if (anchorPos > spanEndExclusive) {
                    contextEnd = anchorPos
                }
            }

            // 품목명 자체의 숫자(예: 160ml, 5개입)가 가격/수량 추출에 간섭하지 않도록 품목명 이후 구간을 우선 사용
            val afterNameStart = spanEndExclusive.coerceAtMost(contextEnd)
            val afterNameText = scanRegion.substring(afterNameStart, contextEnd)
            val useAfterName = afterNameText.isNotBlank()
            val ctxBaseOffset = if (useAfterName) afterNameStart else spanStart
            var ctxWorking = if (useAfterName) afterNameText else scanRegion.substring(spanStart, contextEnd)

            var itemQty = 1
            var qtyRangeLocal: IntRange? = null
            var itemAmt = 0L
            var amtRangeLocal: IntRange? = null

            val itemAmtMode = normAmountMode(tpl.itemAmountMode)

            if (extractQtyBeforeAmt) {
                val qRes = extractQuantityByRule(
                    ctxWorking,
                    tpl.itemQuantityMode,
                    tpl.itemQuantityValue,
                    tpl.itemQuantityStart,
                    tpl.itemQuantityEnd
                )
                itemQty = qRes.first
                qtyRangeLocal = qRes.second
                if (qtyRangeLocal != null) {
                    ctxWorking = maskRangeWithSpaces(ctxWorking, qtyRangeLocal)
                }
                if (itemAmtMode != "NONE") {
                    val aRes = extractAmountByRule(
                        ctxWorking,
                        itemAmtMode,
                        tpl.itemAmountValue,
                        tpl.itemAmountStart,
                        tpl.itemAmountEnd
                    )
                    itemAmt = aRes.amount ?: 0L
                    amtRangeLocal = aRes.range
                }
            } else {
                if (itemAmtMode != "NONE") {
                    val aRes = extractAmountByRule(
                        ctxWorking,
                        itemAmtMode,
                        tpl.itemAmountValue,
                        tpl.itemAmountStart,
                        tpl.itemAmountEnd
                    )
                    itemAmt = aRes.amount ?: 0L
                    amtRangeLocal = aRes.range
                    if (amtRangeLocal != null) {
                        ctxWorking = maskRangeWithSpaces(ctxWorking, amtRangeLocal)
                    }
                }
                val qRes = extractQuantityByRule(
                    ctxWorking,
                    tpl.itemQuantityMode,
                    tpl.itemQuantityValue,
                    tpl.itemQuantityStart,
                    tpl.itemQuantityEnd
                )
                itemQty = qRes.first
                qtyRangeLocal = qRes.second
            }

            if (cleanedName.isNotEmpty() || amtRangeLocal != null) {
                items.add(
                    ParsedItemEntry(
                        name = cleanedName,
                        qty = itemQty,
                        amount = itemAmt,
                        category = defaultCategory
                    )
                )
                // 통째 삭제 금지 -> 실제로 뽑힌 조각(품목명·수량·가격)만 정밀 삭제 목록에 추가
                preciseRemovedRanges.add(match.fullRange)
                if (qtyRangeLocal != null) {
                    preciseRemovedRanges.add((ctxBaseOffset + qtyRangeLocal.first)..(ctxBaseOffset + qtyRangeLocal.last))
                }
                if (amtRangeLocal != null) {
                    preciseRemovedRanges.add((ctxBaseOffset + amtRangeLocal.first)..(ctxBaseOffset + amtRangeLocal.last))
                }
            }

            if (spanEndExclusive <= cursor) break
            cursor = spanEndExclusive
        }

        if (items.isEmpty() || !tpl.excludeExtractedItems) {
            return Triple(items, sourceText, warnings)
        }

        val mergedRanges = mergeRanges(preciseRemovedRanges, scanRegion.length)
        val sb = StringBuilder()
        var pos = 0
        for (r in mergedRanges) {
            if (r.first > pos) {
                sb.append(scanRegion.substring(pos, r.first))
            }
            if (r.last + 1 > pos) {
                pos = r.last + 1
            }
        }
        if (pos < scanRegion.length) {
            sb.append(scanRegion.substring(pos))
        }
        if (tailAfterBlock.isNotEmpty()) {
            if (sb.isNotEmpty()) sb.append("\n")
            sb.append(tailAfterBlock)
        }

        val remainingClean = sb.toString()
            .lines()
            .map { it.replace(Regex("[ \\t]{2,}"), " ").trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")

        return Triple(items, remainingClean, warnings)
    }

    private fun getExplicitAmountAnchor(tpl: ParserTemplate): String {
        val m = normAmountMode(tpl.amountMode)
        return when (m) {
            "AFTER", "AFTER_LAST" -> tpl.amountValue.ifEmpty { tpl.amountStart }
            "BEFORE", "BEFORE_LAST" -> tpl.amountValue.ifEmpty { tpl.amountEnd }
            "BETWEEN", "BETWEEN_LAST", "BETWEEN_INCLUDE_START", "BETWEEN_INCLUDE_END", "BETWEEN_INCLUDE_BOTH" -> tpl.amountStart
            else -> ""
        }
    }

    private fun maskRangeWithSpaces(text: String, range: IntRange): String {
        val s = range.first.coerceIn(0, text.length)
        val e = (range.last + 1).coerceIn(s, text.length)
        if (e <= s) return text
        val arr = text.toCharArray()
        for (i in s until e) {
            if (arr[i] != '\n') arr[i] = ' '
        }
        return String(arr)
    }

    private fun mergeRanges(ranges: List<IntRange>, maxLen: Int): List<IntRange> {
        val valid = ranges
            .mapNotNull { r ->
                val s = r.first.coerceIn(0, maxLen)
                val e = r.last.coerceIn(-1, maxLen - 1)
                if (s <= e) s..e else null
            }
            .sortedBy { it.first }
        if (valid.isEmpty()) return emptyList()
        val out = mutableListOf<IntRange>()
        var cur = valid[0]
        for (i in 1 until valid.size) {
            val next = valid[i]
            if (next.first <= cur.last + 1) {
                cur = cur.first..maxOf(cur.last, next.last)
            } else {
                out.add(cur)
                cur = next
            }
        }
        out.add(cur)
        return out
    }

    // 기준 문자 앞뒤 공백(띄어쓰기)을 자르지 않고 그대로 구분자로 사용 + ~뒤/~앞 줄바꿈 허용
    private fun findNextSpanByRule(
        text: String,
        fromIndex: Int,
        mode: String,
        value: String,
        start: String,
        end: String
    ): SpanMatch? {
        val m = mode.trim().uppercase(Locale.KOREA)
        if (fromIndex >= text.length) return null

        return when (m) {
            "AFTER", "AFTER_LAST" -> {
                val anchor = value.ifEmpty { start }
                if (anchor.isEmpty()) return null
                val idx = if (m == "AFTER_LAST") {
                    text.lastIndexOf(anchor, text.length - 1, ignoreCase = true).let { if (it < fromIndex) -1 else it }
                } else {
                    text.indexOf(anchor, fromIndex, ignoreCase = true)
                }
                if (idx < 0) return null
                val contentStart = idx + anchor.length
                val lineEnd = text.indexOf('\n', contentStart).let { if (it < 0) text.length else it }
                val sameLinePiece = text.substring(contentStart, lineEnd).trim()
                if (sameLinePiece.isNotEmpty()) {
                    SpanMatch(
                        text = sameLinePiece,
                        fullRange = idx until lineEnd,
                        valueRange = contentStart until lineEnd
                    )
                } else {
                    // 같은 줄이 비어 있으면 다음 비어 있지 않은 줄까지 최대 2줄 탐색 (줄바꿈 허용)
                    var scanPos = lineEnd + 1
                    var linesChecked = 0
                    while (scanPos < text.length && linesChecked < 3) {
                        val nextEnd = text.indexOf('\n', scanPos).let { if (it < 0) text.length else it }
                        val candidate = text.substring(scanPos, nextEnd).trim()
                        linesChecked += 1
                        if (candidate.isNotEmpty()) {
                            return SpanMatch(
                                text = candidate,
                                fullRange = idx until nextEnd,
                                valueRange = scanPos until nextEnd
                            )
                        }
                        scanPos = nextEnd + 1
                    }
                    null
                }
            }
            "BEFORE", "BEFORE_LAST" -> {
                val anchor = value.ifEmpty { end }
                if (anchor.isEmpty()) return null
                val idx = if (m == "BEFORE_LAST") {
                    text.lastIndexOf(anchor, text.length - 1, ignoreCase = true).let { if (it < fromIndex) -1 else it }
                } else {
                    text.indexOf(anchor, fromIndex, ignoreCase = true)
                }
                if (idx < 0) return null
                val lineStart = if (idx == 0) {
                    0
                } else {
                    text.lastIndexOf('\n', idx - 1).let { if (it < fromIndex) fromIndex else it + 1 }
                }
                val sameLinePiece = text.substring(lineStart, idx).trim()
                if (sameLinePiece.isNotEmpty()) {
                    SpanMatch(
                        text = sameLinePiece,
                        fullRange = lineStart until (idx + anchor.length),
                        valueRange = lineStart until idx
                    )
                } else {
                    // 같은 줄 앞쪽이 비어 있으면 직전 비어 있지 않은 줄까지 최대 2줄 역탐색
                    var prevLineEnd = lineStart - 1
                    var linesChecked = 0
                    while (prevLineEnd > fromIndex && linesChecked < 3) {
                        val prevLineStart = text.lastIndexOf('\n', prevLineEnd - 1)
                            .let { if (it < fromIndex) fromIndex else it + 1 }
                        val candidate = text.substring(prevLineStart, prevLineEnd).trim()
                        linesChecked += 1
                        if (candidate.isNotEmpty()) {
                            return SpanMatch(
                                text = candidate,
                                fullRange = prevLineStart until (idx + anchor.length),
                                valueRange = prevLineStart until prevLineEnd
                            )
                        }
                        prevLineEnd = prevLineStart - 1
                    }
                    null
                }
            }
            "BETWEEN", "BETWEEN_LAST", "BETWEEN_INCLUDE_START", "BETWEEN_INCLUDE_END", "BETWEEN_INCLUDE_BOTH" -> {
                val sKey = start
                val eKey = end
                if (sKey.isEmpty() || eKey.isEmpty()) return null
                val sIdx = text.indexOf(sKey, fromIndex, ignoreCase = true)
                if (sIdx < 0) return null
                val afterStart = sIdx + sKey.length
                val eIdx = text.indexOf(eKey, afterStart, ignoreCase = true)
                if (eIdx < 0) return null
                val sliceStart = if (m == "BETWEEN_INCLUDE_START" || m == "BETWEEN_INCLUDE_BOTH") sIdx else afterStart
                val sliceEnd = if (m == "BETWEEN_INCLUDE_END" || m == "BETWEEN_INCLUDE_BOTH") eIdx + eKey.length else eIdx
                val piece = text.substring(sliceStart, sliceEnd).trim()
                SpanMatch(
                    text = piece,
                    fullRange = sIdx until (eIdx + eKey.length),
                    valueRange = sliceStart until sliceEnd
                )
            }
            else -> null
        }
    }

    private fun extractTextByRule(
        text: String,
        mode: String,
        value: String,
        start: String,
        end: String
    ): String? {
        val m = normTextMode(mode)
        return when (m) {
            "NONE" -> null
            "FIXED" -> value.trim().takeIf { it.isNotEmpty() }
            else -> findNextSpanByRule(text, 0, m, value, start, end)?.text?.takeIf { it.isNotEmpty() }
        }
    }

    private fun resolveAccountField(
        text: String,
        mode: String,
        value: String,
        start: String,
        end: String,
        accounts: List<AccountItem>
    ): String? {
        val m = normTextMode(mode)
        if (m == "ACCOUNT_SELECT") {
            val id = value.trim()
            val acc = accounts.firstOrNull { it.id == id }
            return acc?.let { formatAccountName(it) }
        }
        return extractTextByRule(text, m, value, start, end)
    }

    private fun resolveCardField(
        text: String,
        mode: String,
        value: String,
        start: String,
        end: String,
        cards: List<CardItem>,
        accounts: List<AccountItem>
    ): Pair<String?, String> {
        val m = normTextMode(mode)
        if (m == "CARD_SELECT") {
            val id = value.trim()
            val card = cards.firstOrNull { it.id == id } ?: return null to ""
            val linkedAcc = if (card.linkedAccountId.isNotBlank()) {
                accounts.firstOrNull { it.id == card.linkedAccountId }?.let { formatAccountName(it) }.orEmpty()
            } else {
                ""
            }
            return card.name to linkedAcc
        }
        val extracted = extractTextByRule(text, m, value, start, end)
        return extracted to ""
    }

    private fun formatAccountName(acc: AccountItem): String {
        return if (acc.institution.isNotBlank() && !acc.name.contains(acc.institution)) {
            "${acc.name} (${acc.institution})"
        } else {
            acc.name
        }
    }

    private fun extractAmountByRule(
        text: String,
        mode: String,
        value: String,
        start: String,
        end: String
    ): AmountExtractionOutcome {
        val m = normAmountMode(mode)
        return when (m) {
            "NONE" -> AmountExtractionOutcome(null, null, "사용 안 함")
            "FIXED" -> {
                val fixed = value.replace(Regex("[^0-9]"), "").toLongOrNull()
                if (fixed != null) {
                    AmountExtractionOutcome(fixed, null, "고정 금액 (${fixed}원)")
                } else {
                    AmountExtractionOutcome(null, null, "추출 실패 (고정 금액 미입력)")
                }
            }
            "FIRST" -> {
                val cand = extractAmountCandidates(text).firstOrNull()
                if (cand != null) {
                    AmountExtractionOutcome(cand.value, cand.range, "규칙 성공 (첫 번째 금액)")
                } else {
                    AmountExtractionOutcome(null, null, "추출 실패 (금액 후보 없음)")
                }
            }
            "LAST" -> {
                val cand = extractAmountCandidates(text).lastOrNull()
                if (cand != null) {
                    AmountExtractionOutcome(cand.value, cand.range, "규칙 성공 (마지막 금액)")
                } else {
                    AmountExtractionOutcome(null, null, "추출 실패 (금액 후보 없음)")
                }
            }
            else -> {
                val span = findNextSpanByRule(text, 0, m, value, start, end)
                if (span == null) {
                    AmountExtractionOutcome(null, null, "추출 실패 (${modeKoreanName(m)} 일치 없음)")
                } else {
                    val candidates = extractAmountCandidates(span.text)
                    val chosen = if (m == "BETWEEN_LAST") candidates.lastOrNull() else candidates.firstOrNull()
                    if (chosen != null) {
                        AmountExtractionOutcome(chosen.value, span.fullRange, "규칙 성공 (${modeKoreanName(m)})")
                    } else {
                        AmountExtractionOutcome(null, null, "추출 실패 (${modeKoreanName(m)} 구간 내 유효 금액 없음)")
                    }
                }
            }
        }
    }

    private fun extractQuantityByRule(
        text: String,
        mode: String,
        value: String,
        start: String,
        end: String
    ): Pair<Int, IntRange?> {
        val m = normTextMode(mode)
        if (m == "NONE") return 1 to null
        if (m == "FIXED") {
            val q = value.replace(Regex("[^0-9]"), "").toIntOrNull()?.coerceAtLeast(1) ?: 1
            return q to null
        }
        val span = findNextSpanByRule(text, 0, m, value, start, end) ?: return 1 to null
        val q = Regex("([0-9]+)").find(span.text)?.groups?.get(1)?.value?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        return q to span.fullRange
    }

    private fun isPrecededByMinus(text: String, startIdx: Int): Boolean {
        var i = startIdx - 1
        while (i >= 0 && (text[i] == ' ' || text[i] == '\t')) {
            i -= 1
        }
        return i >= 0 && (text[i] == '-' || text[i] == '−')
    }

    private fun isFollowedByNonCurrencyUnit(text: String, endExclusive: Int): Boolean {
        if (endExclusive >= text.length) return false
        val tail = text.substring(endExclusive, (endExclusive + 12).coerceAtMost(text.length))
        return NON_CURRENCY_UNIT_REGEX.containsMatchIn(tail)
    }

    // 음수(-410원) 차단, 비화폐 단위(ml/g/개/입/일/년/% 등) 차단, 0원 명시 허용
    private fun extractAmountCandidates(text: String): List<AmountCandidate> {
        if (text.isBlank()) return emptyList()

        // 1단계: 화폐 단위(원/KRW/₩)가 붙은 금액 (0원 포함 허용)
        val currencyResults = mutableListOf<AmountCandidate>()
        val wonRegex = Regex("([0-9]{1,3}(?:,[0-9]{3})+|[0-9]{1,9})\\s*(?:원|KRW|₩)")
        for (m in wonRegex.findAll(text)) {
            val numStart = m.groups[1]?.range?.first ?: m.range.first
            if (isPrecededByMinus(text, numStart)) continue
            val v = m.groups[1]?.value?.replace(",", "")?.toLongOrNull() ?: continue
            if (v in 0L..999_999_999L) {
                currencyResults.add(AmountCandidate(v, m.range, hasCurrencyUnit = true))
            }
        }
        if (currencyResults.isNotEmpty()) return currencyResults

        // 2단계: 쉼표 포함 금액 (1,000 이상, 음수·비화폐 단위 제외)
        val commaResults = mutableListOf<AmountCandidate>()
        val commaRegex = Regex("(?<![0-9\\-:/.,])([0-9]{1,3}(?:,[0-9]{3})+)(?![0-9\\-:/.,])")
        for (m in commaRegex.findAll(text)) {
            val numStart = m.groups[1]?.range?.first ?: m.range.first
            val numEndExcl = (m.groups[1]?.range?.last ?: m.range.last) + 1
            if (isPrecededByMinus(text, numStart)) continue
            if (isFollowedByNonCurrencyUnit(text, numEndExcl)) continue
            val v = m.groups[1]?.value?.replace(",", "")?.toLongOrNull() ?: continue
            if (v > 0L) {
                commaResults.add(AmountCandidate(v, m.range, hasCurrencyUnit = false))
            }
        }
        if (commaResults.isNotEmpty()) return commaResults

        // 3단계: 일반 정수 (음수·날짜·시각·비화폐 단위 제외)
        val plainResults = mutableListOf<AmountCandidate>()
        val plainRegex = Regex("(?<![0-9\\-:/.,])([0-9]{3,9})(?![0-9\\-:/.,])")
        for (m in plainRegex.findAll(text)) {
            val numStart = m.groups[1]?.range?.first ?: m.range.first
            val numEndExcl = (m.groups[1]?.range?.last ?: m.range.last) + 1
            if (isPrecededByMinus(text, numStart)) continue
            if (isFollowedByNonCurrencyUnit(text, numEndExcl)) continue
            val v = m.groups[1]?.value?.toLongOrNull() ?: continue
            if (v in 100L..999_999_999L) {
                plainResults.add(AmountCandidate(v, m.range, hasCurrencyUnit = false))
            }
        }
        return plainResults
    }

    private fun extractFirstAmount(text: String): Long? = extractAmountCandidates(text).firstOrNull()?.value

    private fun extractBalanceInfo(text: String): String {
        val m = Regex("(?:잔액|잔고)\\s*[:：]?\\s*([0-9,]+\\s*원?)").find(text)
        return m?.groups?.get(1)?.value?.trim().orEmpty()
    }

    // 없는 연도·날짜를 임의로 보정하지 않음 (완전한 연·월·일이 있을 때만 timestamp 생성)
    private fun parseTimeStringStrict(rawTime: String): Pair<Long?, String> {
        val clean = rawTime.trim()
        if (clean.isEmpty()) return null to ""

        val fullPatterns = listOf(
            "yyyy-MM-dd HH:mm:ss",
            "yyyy-MM-dd HH:mm",
            "yyyy.MM.dd HH:mm:ss",
            "yyyy.MM.dd HH:mm",
            "yyyy/MM/dd HH:mm:ss",
            "yyyy/MM/dd HH:mm",
            "yyyy년 M월 d일 HH:mm:ss",
            "yyyy년 M월 d일 HH:mm",
            "yyyy년 M월 d일 H시 m분",
            "yyyy-MM-dd",
            "yyyy.MM.dd",
            "yyyy/MM/dd"
        )
        for (pat in fullPatterns) {
            try {
                val sdf = SimpleDateFormat(pat, Locale.KOREA).apply { isLenient = false }
                val dt = sdf.parse(clean)
                if (dt != null) {
                    val label = SimpleDateFormat("MM/dd HH:mm", Locale.KOREA).format(dt)
                    return dt.time to label
                }
            } catch (_: Exception) {
            }
        }

        // 연·월·일이 빠진 경우 임의 보정 없이 원문 라벨만 반환하고 timestamp는 알림 수신 시각 사용
        return null to clean
    }

    private fun modeKoreanName(code: String): String {
        return when (code.trim().uppercase(Locale.KOREA)) {
            "NONE" -> "사용 안 함"
            "RECEIPT_TIME" -> "알림 수신 시각"
            "FIXED" -> "고정"
            "FIRST" -> "첫 번째 금액"
            "LAST" -> "마지막 금액"
            "ITEM_SUM" -> "세부품목 합산"
            "ACCOUNT_SELECT" -> "등록 통장 선택"
            "CARD_SELECT" -> "등록 카드 선택"
            "AFTER" -> "~뒤"
            "AFTER_LAST" -> "~뒤 (마지막 일치)"
            "BEFORE" -> "~앞"
            "BEFORE_LAST" -> "~앞 (마지막 일치)"
            "BETWEEN" -> "~사이"
            "BETWEEN_LAST" -> "~사이 (구간 내 마지막)"
            "BETWEEN_INCLUDE_START" -> "~사이 (첫 글자 포함)"
            "BETWEEN_INCLUDE_END" -> "~사이 (끝 문자 포함)"
            "BETWEEN_INCLUDE_BOTH" -> "~사이 (둘 다 포함)"
            else -> code
        }
    }

    private fun guessMerchant(body: String, title: String, fallback: String): String {
        val lines = body.lines().map { it.trim() }.filter { it.isNotEmpty() }
        for (line in lines) {
            if (line.length in 2..30 &&
                !line.contains("승인") &&
                !line.contains("결제") &&
                !line.contains("잔액") &&
                !line.matches(Regex("^[0-9,원\\s:./\\-]+$"))
            ) {
                return line
            }
        }
        return title.ifBlank { fallback }
    }

    private fun guessCategory(lower: String, type: String): String {
        if (type == "inc") return "수입"
        if (type == "trn") return "고정 지출"
        return when {
            lower.contains("배달의민족") || lower.contains("쿠팡이츠") || lower.contains("요기요") ||
                lower.contains("맥도날드") || lower.contains("버거킹") || lower.contains("롯데리아") ||
                lower.contains("김밥") || lower.contains("식당") || lower.contains("치킨") || lower.contains("피자") -> "식비"
            lower.contains("스타벅스") || lower.contains("메가커피") || lower.contains("컴포즈") ||
                lower.contains("투썸") || lower.contains("카페") || lower.contains("베이커리") || lower.contains("편의점") -> "카페/간식"
            lower.contains("쿠팡") || lower.contains("네이버페이") || lower.contains("다이소") ||
                lower.contains("올리브영") || lower.contains("무신사") || lower.contains("마트") -> "쇼핑/생활"
            lower.contains("택시") || lower.contains("카카오t") || lower.contains("주유") ||
                lower.contains("교통") || lower.contains("철도") || lower.contains("버스") -> "교통/차량"
            lower.contains("유튜브") || lower.contains("넷플릭스") || lower.contains("통신") ||
                lower.contains("skt") || lower.contains("kt") || lower.contains("lgu") || lower.contains("구독") || lower.contains("google play") -> "구독/통신"
            lower.contains("병원") || lower.contains("약국") || lower.contains("의원") || lower.contains("치과") -> "의료/건강"
            lower.contains("월세") || lower.contains("관리비") || lower.contains("보험") -> "고정 지출"
            else -> "기타"
        }
    }

    private fun serializeItems(items: List<ParsedItemEntry>): String {
        val arr = JSONArray()
        for (it in items) {
            arr.put(
                JSONObject().apply {
                    put("name", it.name.trim())
                    put("qty", it.qty.coerceAtLeast(1))
                    put("amount", it.amount.coerceAtLeast(0L))
                    put("category", normalizeCategory(it.category))
                }
            )
        }
        return arr.toString()
    }

    private fun formatItemsSummary(items: List<ParsedItemEntry>): String {
        if (items.isEmpty()) return ""
        val nf = NumberFormat.getNumberInstance(Locale.KOREA)
        return items.joinToString("\n") {
            val q = it.qty.coerceAtLeast(1)
            val cat = normalizeCategory(it.category)
            "• [$cat] ${it.name} (${q}개) : ${nf.format(it.amount)}원"
        }
    }
}
