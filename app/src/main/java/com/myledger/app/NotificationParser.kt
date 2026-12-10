package com.myledger.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Calendar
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
    val parsed: ParsedNotification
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
        val groups = expression.split("|", "\n")
            .map { grp ->
                grp.split(",")
                    .map { it.trim().lowercase(Locale.KOREA) }
                    .filter { it.isNotEmpty() }
            }
            .filter { it.isNotEmpty() }
        if (groups.isEmpty()) return false
        return groups.any { groupTokens ->
            groupTokens.all { tok -> LedgerStorage.matchesWildcardToken(haystackLower, tok) }
        }
    }

    fun findMatchingTemplate(templates: List<ParserTemplate>, text: String): ParserTemplate? {
        val lower = text.lowercase(Locale.KOREA)
        if (lower.isBlank()) return null
        for (tpl in templates) {
            if (tpl.includeWords.isBlank()) continue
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
            tpl.includeWords.isNotBlank() && matchesKeywordExpression(lower, tpl.includeWords)
        }
    }

    fun findMatchingFixedExpense(fixedList: List<FixedExpenseItem>, text: String): FixedExpenseItem? {
        val lower = text.lowercase(Locale.KOREA)
        if (lower.isBlank()) return null
        for (fe in fixedList) {
            val kw = fe.keyword.trim()
            if (kw.isEmpty()) continue
            if (matchesKeywordExpression(lower, kw)) {
                return fe
            }
        }
        return null
    }

    fun evaluateFilterDecision(
        context: Context,
        text: String,
        allowPreBillUpdate: Boolean = true
    ): FilterDecision {
        val lower = text.lowercase(Locale.KOREA)
        if (lower.isBlank()) return FilterDecision.UNMATCHED

        // 1. 자동이체 변동금액 사전 납부예정 알림 체크
        val fixedList = LedgerStorage.getFixedExpenses(context)
        for (fe in fixedList) {
            val meta = FixedRuleMetaStore.getMeta(context, fe.id)
            if (!meta.enabled) continue
            val preKw = meta.preBillKeyword.trim()
            if (preKw.isNotEmpty() && matchesKeywordExpression(lower, preKw)) {
                if (allowPreBillUpdate) {
                    val extractedAmt = extractFirstAmount(text)
                    if (extractedAmt > 0L) {
                        val ym = FixedRuleMetaStore.currentYearMonth()
                        FixedRuleMetaStore.saveMeta(
                            context,
                            fe.id,
                            meta.copy(expectedAmount = extractedAmt, expectedYm = ym)
                        )
                    }
                }
                return FilterDecision.IGNORE
            }
        }

        // 2. 양식 규칙(템플릿)에 직접 일치하는지 먼저 확인 (목록 위쪽 순서대로 우선 적용)
        val templates = LedgerStorage.getParserTemplates(context)
        val matchedTpl = findMatchingTemplate(templates, text)
        if (matchedTpl != null) {
            return if (matchedTpl.actionType == "delete") {
                FilterDecision.IGNORE
            } else {
                FilterDecision.PASS
            }
        }

        // 3. 자동이체·고정 규칙에 직접 일치하면 통과 (목록 위쪽 순서대로 우선 적용)
        val activeFixed = fixedList.filter { FixedRuleMetaStore.getMeta(context, it.id).enabled }
        if (findMatchingFixedExpense(activeFixed, text) != null) {
            return FilterDecision.PASS
        }

        // 4. 단어 통과·무시·자동분류 규칙 평가 (목록 위쪽 순서대로 우선 적용)
        val rules = LedgerStorage.getAutoRules(context)
        for (rule in rules) {
            val hasInclude = rule.keyword.isNotBlank()
            val hasIgnore = rule.ignoreKeywords.isNotBlank()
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
            val result = parseWithTemplate(context, matchedTpl, rawCombined, title.trim()).parsed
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
            val result = parseWithFixedRule(context, matchedFixed, rawCombined, title.trim())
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
                )
            )
        }
        val firstLine = trimmed.lineSequence().firstOrNull()?.trim().orEmpty()
        return parseWithTemplate(context, tpl, trimmed, firstLine)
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

    // ===== [NotificationParser.kt 1/2 끝 · 바로 아래 새 줄에 2/2를 이어서 붙여넣으세요] =====
    // ===== [NotificationParser.kt 2/2 시작 · 마지막 조각] =====

    private fun parseWithTemplate(
        context: Context,
        tpl: ParserTemplate,
        rawText: String,
        fallbackTitle: String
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

        val extractedItems = mutableListOf<ParsedItemEntry>()
        var workingText = itemExcludedText

        val orderSteps = parseExtractionOrder(tpl.extractionOrder)
        val runItemsFirst = orderSteps.contains("ITEMS") ||
            tpl.itemMode.uppercase(Locale.KOREA) != "AUTO"

        if (runItemsFirst && tpl.multiItemEnabled) {
            val (items, remaining) = extractMultipleItems(
                sourceText = itemExcludedText,
                tpl = tpl,
                defaultCategory = baseCategory
            )
            extractedItems.addAll(items)
            if (tpl.excludeExtractedItems) {
                workingText = remaining
            }
        }

        val remainingTextAfterItems = workingText
        val fieldSource = workingText.ifBlank { cleanedText }

        var outTitle = ""
        var outMerchant = ""
        var outFromAcc = ""
        var outPayMethod = ""
        var outToAcc = ""
        var outAmount = 0L
        var outQuantity = ""
        var outTimestamp: Long? = null
        var outDateLabel = ""

        for (step in orderSteps) {
            when (step) {
                "AMOUNT" -> {
                    outAmount = extractAmountByRule(
                        text = fieldSource,
                        fallbackText = cleanedText,
                        mode = tpl.amountMode,
                        value = tpl.amountValue,
                        start = tpl.amountStart,
                        end = tpl.amountEnd
                    )
                }
                "QUANTITY" -> {
                    outQuantity = extractTextByRule(
                        text = fieldSource,
                        mode = tpl.quantityMode,
                        value = tpl.quantityValue,
                        start = tpl.quantityStart,
                        end = tpl.quantityEnd
                    )
                }
                "TIME" -> {
                    val timeRaw = extractTextByRule(
                        text = fieldSource,
                        mode = tpl.timeMode,
                        value = tpl.timeValue,
                        start = tpl.timeStart,
                        end = tpl.timeEnd
                    )
                    if (timeRaw.isNotBlank()) {
                        val (ts, label) = parseTimeString(timeRaw)
                        outTimestamp = ts
                        outDateLabel = label
                    }
                }
                "TITLE" -> {
                    outTitle = extractTextByRule(
                        text = fieldSource,
                        mode = tpl.titleMode,
                        value = tpl.titleValue,
                        start = tpl.titleStart,
                        end = tpl.titleEnd
                    )
                }
                "MERCHANT" -> {
                    outMerchant = extractTextByRule(
                        text = fieldSource,
                        mode = tpl.merchantMode,
                        value = tpl.merchantValue,
                        start = tpl.merchantStart,
                        end = tpl.merchantEnd
                    )
                }
                "FROM_ACCOUNT" -> {
                    outFromAcc = resolveAccountField(
                        text = fieldSource,
                        mode = tpl.fromAccountMode,
                        value = tpl.fromAccountValue,
                        start = tpl.fromAccountStart,
                        end = tpl.fromAccountEnd,
                        accounts = accounts
                    )
                }
                "PAYMENT_METHOD" -> {
                    val (cardName, linkedAccName) = resolveCardField(
                        text = fieldSource,
                        mode = tpl.paymentMethodMode,
                        value = tpl.paymentMethodValue,
                        start = tpl.paymentMethodStart,
                        end = tpl.paymentMethodEnd,
                        cards = cards,
                        accounts = accounts
                    )
                    outPayMethod = cardName
                    if (outFromAcc.isBlank() && linkedAccName.isNotBlank()) {
                        outFromAcc = linkedAccName
                    }
                }
                "TO_ACCOUNT" -> {
                    outToAcc = resolveAccountField(
                        text = fieldSource,
                        mode = tpl.toAccountMode,
                        value = tpl.toAccountValue,
                        start = tpl.toAccountStart,
                        end = tpl.toAccountEnd,
                        accounts = accounts
                    )
                }
            }
        }

        // 누락된 필드 보완 (순서 목록에 빠져 있어도 설정되어 있으면 추출)
        if (outAmount <= 0L) {
            outAmount = extractAmountByRule(
                text = fieldSource,
                fallbackText = cleanedText,
                mode = tpl.amountMode,
                value = tpl.amountValue,
                start = tpl.amountStart,
                end = tpl.amountEnd
            )
        }
        if (outAmount <= 0L && extractedItems.isNotEmpty()) {
            outAmount = extractedItems.sumOf { it.amount }
        }
        if (outAmount <= 0L) {
            outAmount = extractFirstAmount(cleanedText)
        }

        if (outPayMethod.isBlank() && tpl.paymentMethodMode.uppercase(Locale.KOREA) != "AUTO") {
            val (cardName, linkedAccName) = resolveCardField(
                text = fieldSource,
                mode = tpl.paymentMethodMode,
                value = tpl.paymentMethodValue,
                start = tpl.paymentMethodStart,
                end = tpl.paymentMethodEnd,
                cards = cards,
                accounts = accounts
            )
            outPayMethod = cardName
            if (outFromAcc.isBlank() && linkedAccName.isNotBlank()) {
                outFromAcc = linkedAccName
            }
        }
        if (outFromAcc.isBlank() && tpl.fromAccountMode.uppercase(Locale.KOREA) != "AUTO") {
            outFromAcc = resolveAccountField(
                text = fieldSource,
                mode = tpl.fromAccountMode,
                value = tpl.fromAccountValue,
                start = tpl.fromAccountStart,
                end = tpl.fromAccountEnd,
                accounts = accounts
            )
        }
        if (outToAcc.isBlank() && tpl.toAccountMode.uppercase(Locale.KOREA) != "AUTO") {
            outToAcc = resolveAccountField(
                text = fieldSource,
                mode = tpl.toAccountMode,
                value = tpl.toAccountValue,
                start = tpl.toAccountStart,
                end = tpl.toAccountEnd,
                accounts = accounts
            )
        }

        // 카드가 선택됐는데 보낸 통장이 아직 비어 있으면 카드 연결 통장 자동 채움
        if (outPayMethod.isNotBlank() && outFromAcc.isBlank()) {
            val matchedCard = cards.firstOrNull {
                it.name.equals(outPayMethod, ignoreCase = true) ||
                    outPayMethod.contains(it.name, ignoreCase = true)
            }
            if (matchedCard != null && matchedCard.linkedAccountId.isNotBlank()) {
                val acc = accounts.firstOrNull { it.id == matchedCard.linkedAccountId }
                if (acc != null) {
                    outFromAcc = formatAccountName(acc)
                }
            }
        }

        if (outMerchant.isBlank()) {
            outMerchant = outTitle.ifBlank { guessMerchant(fieldSource, fallbackTitle, tpl.name) }
        }
        if (outTitle.isBlank()) {
            outTitle = outMerchant.ifBlank { tpl.name }
        }
        if (outQuantity.isBlank() && extractedItems.isNotEmpty()) {
            val totalQ = extractedItems.sumOf { it.qty.coerceAtLeast(1) }
            outQuantity = "${totalQ}개"
        }

        val itemsJson = serializeItems(extractedItems)
        val itemSummary = formatItemsSummary(extractedItems)
        val balanceInfo = extractBalanceInfo(cleanedText)
        val isPending = tpl.isPendingPayment && type != "inc"

        val parsed = ParsedNotification(
            shouldSave = outAmount > 0L,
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
            amount = outAmount,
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
            parsed = parsed
        )
    }

    private fun parseWithFixedRule(
        context: Context,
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
        val amount = if (extractedAmt > 0L) extractedAmt else fe.amount

        val title = fe.title.ifBlank { fallbackTitle }
        val merchant = fe.merchant.ifBlank { fe.title.ifBlank { guessMerchant(cleanedText, fallbackTitle, "자동이체") } }
        val fromAcc = fe.fromAccount
        val toAcc = if (type == "inc") fe.toAccount.ifBlank { fe.fromAccount } else fe.toAccount

        val items = listOf(ParsedItemEntry(title, 1, amount, category))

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
        val amount = extractFirstAmount(rawCombined)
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
            if (rule.keyword.isNotBlank() && matchesKeywordExpression(lower, rule.keyword)) {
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

        return ParsedNotification(
            shouldSave = true,
            type = type,
            category = category,
            title = title.ifBlank { merchant },
            merchant = merchant,
            fromAccount = if (type == "inc") "" else matchedFromAcc,
            paymentMethod = matchedCardName,
            toAccount = if (type == "inc") matchedFromAcc else "",
            balanceInfo = extractBalanceInfo(rawCombined),
            itemSummary = "",
            totalQuantity = "",
            amount = amount,
            cleanRawText = rawCombined,
            itemsJson = "[]",
            isPending = isPending,
            matchedTemplateId = "",
            matchedTemplateName = ""
        )
    }

    private fun parseExtractionOrder(rawOrder: String): List<String> {
        if (rawOrder.isBlank()) return DEFAULT_EXTRACTION_ORDER
        val tokens = rawOrder.split(",", "\n", "|")
            .map { it.trim().uppercase(Locale.KOREA) }
            .filter { it.isNotEmpty() && it != "NONE" }
            .distinct()
        return if (tokens.isEmpty()) DEFAULT_EXTRACTION_ORDER else tokens
    }

    private fun applyExclusionRules(source: String, rawRules: String): String {
        if (source.isBlank() || rawRules.isBlank()) return source
        var text = source
        val tokens = rawRules.split(",", "\n")
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        for (tok in tokens) {
            if (tok.contains("~")) {
                val parts = tok.split("~", limit = 2)
                val startKey = parts[0].trim()
                val endKey = parts.getOrNull(1)?.trim().orEmpty()
                if (startKey.isNotEmpty() && endKey.isNotEmpty()) {
                    var safety = 0
                    while (safety < 30) {
                        safety += 1
                        val sIdx = text.indexOf(startKey, ignoreCase = true)
                        if (sIdx < 0) break
                        val eIdx = text.indexOf(endKey, sIdx + startKey.length, ignoreCase = true)
                        if (eIdx < 0) break
                        text = text.removeRange(sIdx, eIdx + endKey.length)
                    }
                } else if (startKey.isNotEmpty()) {
                    val sIdx = text.indexOf(startKey, ignoreCase = true)
                    if (sIdx >= 0) {
                        text = text.substring(0, sIdx)
                    }
                } else if (endKey.isNotEmpty()) {
                    val eIdx = text.indexOf(endKey, ignoreCase = true)
                    if (eIdx >= 0) {
                        text = text.substring(eIdx + endKey.length)
                    }
                }
            } else if (tok.contains("*")) {
                val regexPattern = tok.split("*").joinToString(".*?") { Regex.escape(it) }
                text = Regex(regexPattern, setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                    .replace(text, " ")
            } else {
                text = text.replace(tok, " ", ignoreCase = true)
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
        defaultCategory: String
    ): Pair<List<ParsedItemEntry>, String> {
        val mode = tpl.itemMode.trim().uppercase(Locale.KOREA)
        if (mode == "AUTO") return emptyList<ParsedItemEntry>() to sourceText

        if (mode == "FIXED") {
            val fixedName = applyExclusionRules(tpl.itemValue.trim(), tpl.itemNameIgnoreWords).trim()
            if (fixedName.isEmpty()) return emptyList<ParsedItemEntry>() to sourceText
            val qty = extractQuantityInt(sourceText, tpl.itemQuantityMode, tpl.itemQuantityValue, tpl.itemQuantityStart, tpl.itemQuantityEnd)
            val amt = extractAmountByRule(sourceText, sourceText, tpl.itemAmountMode, tpl.itemAmountValue, tpl.itemAmountStart, tpl.itemAmountEnd)
            return listOf(ParsedItemEntry(fixedName, qty, amt, defaultCategory)) to sourceText
        }

        val blockEnd = tpl.multiItemBlockEnd.trim()
        val scanRegion = if (blockEnd.isNotEmpty()) {
            val endPos = sourceText.indexOf(blockEnd, ignoreCase = true)
            if (endPos > 0) sourceText.substring(0, endPos) else sourceText
        } else {
            sourceText
        }
        val tailAfterBlock = if (blockEnd.isNotEmpty()) {
            val endPos = sourceText.indexOf(blockEnd, ignoreCase = true)
            if (endPos > 0) sourceText.substring(endPos) else ""
        } else {
            ""
        }

        val items = mutableListOf<ParsedItemEntry>()
        val removedRanges = mutableListOf<IntRange>()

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

            val (extractedRaw, spanStart, spanEnd) = match
            val cleanedName = applyExclusionRules(extractedRaw, tpl.itemNameIgnoreWords)
                .replace("\n", " ")
                .replace(Regex("\\s{2,}"), " ")
                .trim()

            // 품목 뒤쪽 구간(다음 품목 시작 전까지)을 해당 품목 컨텍스트로 사용
            val nextPeek = findNextSpanByRule(
                text = scanRegion,
                fromIndex = spanEnd,
                mode = mode,
                value = tpl.itemValue,
                start = tpl.itemStart,
                end = tpl.itemEnd
            )
            val contextEnd = nextPeek?.second ?: scanRegion.length
            val itemContext = scanRegion.substring(spanStart, contextEnd)

            val itemQty = extractQuantityInt(
                itemContext,
                tpl.itemQuantityMode,
                tpl.itemQuantityValue,
                tpl.itemQuantityStart,
                tpl.itemQuantityEnd
            )
            val itemAmt = extractAmountByRule(
                text = itemContext,
                fallbackText = itemContext,
                mode = if (tpl.itemAmountMode.equals("AUTO", ignoreCase = true)) "FIRST" else tpl.itemAmountMode,
                value = tpl.itemAmountValue,
                start = tpl.itemAmountStart,
                end = tpl.itemAmountEnd
            )

            if (cleanedName.isNotEmpty() || itemAmt > 0L) {
                items.add(
                    ParsedItemEntry(
                        name = cleanedName.ifEmpty { "품목 ${items.size + 1}" },
                        qty = itemQty,
                        amount = itemAmt,
                        category = defaultCategory
                    )
                )
                removedRanges.add(spanStart until contextEnd)
            }

            if (spanEnd <= cursor) break
            cursor = spanEnd
        }

        if (items.isEmpty() || !tpl.excludeExtractedItems) {
            return items to sourceText
        }

        val sb = StringBuilder()
        var pos = 0
        for (r in removedRanges.sortedBy { it.first }) {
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
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")

        return items to remainingClean
    }

    private fun findNextSpanByRule(
        text: String,
        fromIndex: Int,
        mode: String,
        value: String,
        start: String,
        end: String
    ): Triple<String, Int, Int>? {
        val m = mode.trim().uppercase(Locale.KOREA)
        if (fromIndex >= text.length) return null

        return when (m) {
            "AFTER" -> {
                val anchor = value.trim().ifEmpty { start.trim() }
                if (anchor.isEmpty()) return null
                val idx = text.indexOf(anchor, fromIndex, ignoreCase = true)
                if (idx < 0) return null
                val contentStart = idx + anchor.length
                val lineEnd = text.indexOf('\n', contentStart).let { if (it < 0) text.length else it }
                val piece = text.substring(contentStart, lineEnd).trim()
                Triple(piece, idx, lineEnd)
            }
            "BEFORE" -> {
                val anchor = value.trim().ifEmpty { end.trim() }
                if (anchor.isEmpty()) return null
                val idx = text.indexOf(anchor, fromIndex, ignoreCase = true)
                if (idx < 0) return null
                val lineStart = text.lastIndexOf('\n', (idx - 1).coerceAtLeast(0)).let { if (it < fromIndex) fromIndex else it + 1 }
                val piece = text.substring(lineStart, idx).trim()
                Triple(piece, lineStart, idx + anchor.length)
            }
            "BETWEEN", "BETWEEN_INCLUDE_START", "BETWEEN_INCLUDE_END", "BETWEEN_INCLUDE_BOTH" -> {
                val sKey = start.trim()
                val eKey = end.trim()
                if (sKey.isEmpty() || eKey.isEmpty()) return null
                val sIdx = text.indexOf(sKey, fromIndex, ignoreCase = true)
                if (sIdx < 0) return null
                val afterStart = sIdx + sKey.length
                val eIdx = text.indexOf(eKey, afterStart, ignoreCase = true)
                if (eIdx < 0) return null
                val sliceStart = if (m == "BETWEEN_INCLUDE_START" || m == "BETWEEN_INCLUDE_BOTH") sIdx else afterStart
                val sliceEnd = if (m == "BETWEEN_INCLUDE_END" || m == "BETWEEN_INCLUDE_BOTH") eIdx + eKey.length else eIdx
                val piece = text.substring(sliceStart, sliceEnd).trim()
                Triple(piece, sIdx, eIdx + eKey.length)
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
    ): String {
        val m = mode.trim().uppercase(Locale.KOREA)
        return when (m) {
            "AUTO" -> ""
            "FIXED" -> value.trim()
            else -> findNextSpanByRule(text, 0, m, value, start, end)?.first.orEmpty()
        }
    }

    private fun resolveAccountField(
        text: String,
        mode: String,
        value: String,
        start: String,
        end: String,
        accounts: List<AccountItem>
    ): String {
        val m = mode.trim().uppercase(Locale.KOREA)
        if (m == "ACCOUNT_SELECT") {
            val id = value.trim()
            val acc = accounts.firstOrNull { it.id == id }
            return if (acc != null) formatAccountName(acc) else ""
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
    ): Pair<String, String> {
        val m = mode.trim().uppercase(Locale.KOREA)
        if (m == "CARD_SELECT") {
            val id = value.trim()
            val card = cards.firstOrNull { it.id == id } ?: return "" to ""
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
        fallbackText: String,
        mode: String,
        value: String,
        start: String,
        end: String
    ): Long {
        val m = mode.trim().uppercase(Locale.KOREA)
        return when (m) {
            "FIXED" -> value.replace(Regex("[^0-9]"), "").toLongOrNull() ?: 0L
            "FIRST", "AUTO" -> extractFirstAmount(text).let { if (it > 0L) it else extractFirstAmount(fallbackText) }
            "LAST" -> extractLastAmount(text).let { if (it > 0L) it else extractLastAmount(fallbackText) }
            else -> {
                val piece = extractTextByRule(text, m, value, start, end)
                    .ifBlank { extractTextByRule(fallbackText, m, value, start, end) }
                extractFirstAmount(piece)
            }
        }
    }

    private fun extractQuantityInt(
        text: String,
        mode: String,
        value: String,
        start: String,
        end: String
    ): Int {
        val m = mode.trim().uppercase(Locale.KOREA)
        if (m == "FIXED") {
            return value.replace(Regex("[^0-9]"), "").toIntOrNull()?.coerceAtLeast(1) ?: 1
        }
        if (m == "AUTO") {
            val autoMatch = Regex("([0-9]+)\\s*(?:개|EA|ea|수량|건|병|팩|박스)").find(text)
            return autoMatch?.groups?.get(1)?.value?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        }
        val piece = extractTextByRule(text, m, value, start, end)
        return Regex("([0-9]+)").find(piece)?.groups?.get(1)?.value?.toIntOrNull()?.coerceAtLeast(1) ?: 1
    }

    private fun extractAllAmounts(text: String): List<Long> {
        if (text.isBlank()) return emptyList()
        val results = mutableListOf<Long>()
        val wonRegex = Regex("([0-9]{1,3}(?:,[0-9]{3})+|[0-9]{2,9})\\s*(?:원|KRW|₩)")
        for (m in wonRegex.findAll(text)) {
            val v = m.groups[1]?.value?.replace(",", "")?.toLongOrNull() ?: continue
            if (v > 0L) results.add(v)
        }
        if (results.isNotEmpty()) return results

        val commaRegex = Regex("\\b([0-9]{1,3}(?:,[0-9]{3})+)\\b")
        for (m in commaRegex.findAll(text)) {
            val v = m.groups[1]?.value?.replace(",", "")?.toLongOrNull() ?: continue
            if (v > 0L) results.add(v)
        }
        if (results.isNotEmpty()) return results

        val plainRegex = Regex("(?<![0-9\\-:/])([0-9]{3,9})(?![0-9\\-:/])")
        for (m in plainRegex.findAll(text)) {
            val v = m.groups[1]?.value?.toLongOrNull() ?: continue
            if (v in 100L..999_999_999L) results.add(v)
        }
        return results
    }

    private fun extractFirstAmount(text: String): Long = extractAllAmounts(text).firstOrNull() ?: 0L
    private fun extractLastAmount(text: String): Long = extractAllAmounts(text).lastOrNull() ?: 0L

    private fun extractBalanceInfo(text: String): String {
        val m = Regex("(?:잔액|잔고)\\s*[:：]?\\s*([0-9,]+\\s*원?)").find(text)
        return m?.groups?.get(1)?.value?.trim().orEmpty()
    }

    private fun parseTimeString(rawTime: String): Pair<Long?, String> {
        val clean = rawTime.trim()
        if (clean.isEmpty()) return null to ""

        val now = Calendar.getInstance()
        val curYear = now.get(Calendar.YEAR)

        val patterns = listOf(
            "yyyy-MM-dd HH:mm:ss",
            "yyyy-MM-dd HH:mm",
            "yyyy.MM.dd HH:mm:ss",
            "yyyy.MM.dd HH:mm",
            "yyyy/MM/dd HH:mm:ss",
            "yyyy/MM/dd HH:mm",
            "yyyy년 M월 d일 HH:mm",
            "yyyy년 M월 d일 H시 m분"
        )
        for (pat in patterns) {
            try {
                val sdf = SimpleDateFormat(pat, Locale.KOREA)
                val dt = sdf.parse(clean)
                if (dt != null) {
                    val label = SimpleDateFormat("MM/dd HH:mm", Locale.KOREA).format(dt)
                    return dt.time to label
                }
            } catch (_: Exception) {
            }
        }

        val mdhm = Regex("([0-9]{1,2})[./\\-월]\\s*([0-9]{1,2})[일]?\\s+([0-9]{1,2}):([0-9]{2})").find(clean)
        if (mdhm != null) {
            val mo = mdhm.groups[1]?.value?.toIntOrNull() ?: 1
            val da = mdhm.groups[2]?.value?.toIntOrNull() ?: 1
            val ho = mdhm.groups[3]?.value?.toIntOrNull() ?: 0
            val mi = mdhm.groups[4]?.value?.toIntOrNull() ?: 0
            val cal = Calendar.getInstance().apply {
                set(curYear, (mo - 1).coerceIn(0, 11), da.coerceIn(1, 31), ho.coerceIn(0, 23), mi.coerceIn(0, 59), 0)
                set(Calendar.MILLISECOND, 0)
            }
            val label = SimpleDateFormat("MM/dd HH:mm", Locale.KOREA).format(Date(cal.timeInMillis))
            return cal.timeInMillis to label
        }

        val hm = Regex("([0-9]{1,2}):([0-9]{2})").find(clean)
        if (hm != null) {
            val ho = hm.groups[1]?.value?.toIntOrNull() ?: 0
            val mi = hm.groups[2]?.value?.toIntOrNull() ?: 0
            val cal = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, ho.coerceIn(0, 23))
                set(Calendar.MINUTE, mi.coerceIn(0, 59))
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            val label = SimpleDateFormat("MM/dd HH:mm", Locale.KOREA).format(Date(cal.timeInMillis))
            return cal.timeInMillis to label
        }

        return null to clean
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
