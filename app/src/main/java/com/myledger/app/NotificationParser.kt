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

data class FixedRuleMeta(
    val enabled: Boolean = true,
    val cycle: String = "MONTHLY",
    val payMonth: Int = 1,
    val payHour: Int = 9,
    val payMinute: Int = 0,
    val preBillKeyword: String = "",
    val expectedAmount: Long = 0L,
    val expectedYm: String = ""
)

object FixedRuleMetaStore {
    private const val PREF_NAME = "ledger_fixed_rule_meta_prefs"
    private const val KEY_JSON = "fixed_rule_meta_map"

    private fun loadMap(context: Context): JSONObject {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_JSON, "{}").orEmpty()
        return try {
            JSONObject(raw)
        } catch (_: Exception) {
            JSONObject()
        }
    }

    private fun saveMap(context: Context, map: JSONObject) {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_JSON, map.toString()).apply()
    }

    private fun normalizeCycle(raw: String): String {
        return when (raw.trim().uppercase(Locale.KOREA)) {
            "DAILY" -> "DAILY"
            "YEARLY" -> "YEARLY"
            else -> "MONTHLY"
        }
    }

    fun currentYearMonth(): String {
        val cal = Calendar.getInstance()
        return String.format(Locale.KOREA, "%04d-%02d", cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1)
    }

    fun getMeta(context: Context, ruleId: String): FixedRuleMeta {
        if (ruleId.isBlank()) return FixedRuleMeta()
        val map = loadMap(context)
        val obj = map.optJSONObject(ruleId) ?: return FixedRuleMeta()
        val enabled = obj.optBoolean("enabled", true)
        val cycle = normalizeCycle(obj.optString("cycle", "MONTHLY"))
        val payMonth = obj.optInt("payMonth", 1).coerceIn(1, 12)
        val payHour = obj.optInt("payHour", 9).coerceIn(0, 23)
        val payMinute = obj.optInt("payMinute", 0).coerceIn(0, 59)
        val preBillKeyword = obj.optString("preBillKeyword", "").trim()
        val expectedAmount = obj.optLong("expectedAmount", 0L).coerceAtLeast(0L)
        val expectedYm = obj.optString("expectedYm", "").trim()
        return FixedRuleMeta(
            enabled = enabled,
            cycle = cycle,
            payMonth = payMonth,
            payHour = payHour,
            payMinute = payMinute,
            preBillKeyword = preBillKeyword,
            expectedAmount = expectedAmount,
            expectedYm = expectedYm
        )
    }

    fun saveMeta(context: Context, ruleId: String, meta: FixedRuleMeta) {
        if (ruleId.isBlank()) return
        val map = loadMap(context)
        val obj = JSONObject().apply {
            put("enabled", meta.enabled)
            put("cycle", normalizeCycle(meta.cycle))
            put("payMonth", meta.payMonth.coerceIn(1, 12))
            put("payHour", meta.payHour.coerceIn(0, 23))
            put("payMinute", meta.payMinute.coerceIn(0, 59))
            put("preBillKeyword", meta.preBillKeyword.trim())
            put("expectedAmount", meta.expectedAmount.coerceAtLeast(0L))
            put("expectedYm", meta.expectedYm.trim())
        }
        map.put(ruleId, obj)
        saveMap(context, map)
    }

    fun updateExpectedAmount(context: Context, ruleId: String, amount: Long, ym: String = currentYearMonth()) {
        if (ruleId.isBlank() || amount <= 0L) return
        val cur = getMeta(context, ruleId)
        saveMeta(context, ruleId, cur.copy(expectedAmount = amount, expectedYm = ym))
    }

    fun setEnabled(context: Context, ruleId: String, enabled: Boolean) {
        val cur = getMeta(context, ruleId)
        saveMeta(context, ruleId, cur.copy(enabled = enabled))
    }

    fun removeMeta(context: Context, ruleId: String) {
        if (ruleId.isBlank()) return
        val map = loadMap(context)
        if (map.has(ruleId)) {
            map.remove(ruleId)
            saveMap(context, map)
        }
    }
}

data class ParsedEntry(
    val shouldSave: Boolean,
    val type: String,
    val category: String,
    val title: String = "",
    val merchant: String,
    val fromAccount: String,
    val toAccount: String,
    val balanceInfo: String,
    val itemSummary: String,
    val totalQuantity: String,
    val amount: Long,
    val cleanRawText: String,
    val itemsJson: String = "[]",
    val parsedTimestamp: Long? = null,
    val parsedDateLabel: String = "",
    val paymentMethod: String = "",
    val isPending: Boolean = false
)

data class TemplatePreviewResult(
    val cleanedText: String,
    val itemExcludedText: String = "",
    val remainingTextAfterItems: String,
    val parsed: ParsedEntry
)

object NotificationParser {

    val CATEGORIES = listOf(
        "식비",
        "카페/간식",
        "쇼핑/생활",
        "교통/차량",
        "구독/통신",
        "의료/건강",
        "수입",
        "고정 지출",
        "기타"
    )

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

    private val recentParsedMeta = linkedMapOf<String, Pair<String, Boolean>>()

    private fun recordParsedMeta(raw: String, paymentMethod: String, isPending: Boolean) {
        val key = raw.trim()
        if (key.isEmpty()) return
        synchronized(recentParsedMeta) {
            if (recentParsedMeta.size > 120) {
                val firstKey = recentParsedMeta.keys.firstOrNull()
                if (firstKey != null) recentParsedMeta.remove(firstKey)
            }
            recentParsedMeta[key] = paymentMethod.trim() to isPending
        }
    }

    fun peekParsedMeta(raw: String): Pair<String, Boolean>? {
        val key = raw.trim()
        if (key.isEmpty()) return null
        synchronized(recentParsedMeta) {
            return recentParsedMeta[key]
        }
    }

    fun normalizeCategory(raw: String): String {
        val trimmed = raw.trim()
        return when {
            trimmed.isEmpty() -> "기타"
            trimmed == "이체/계좌이동" || trimmed == "자동이체" || trimmed == "자동이체·이체" -> "고정 지출"
            else -> trimmed
        }
    }

    private data class ItemCandidate(
        val name: String,
        var qty: Int,
        var amount: Long,
        val category: String
    )

    private data class MatchSpan(
        val text: String,
        val startIndex: Int,
        val endIndex: Int
    )

    private data class ParsedRangeToken(
        val start: String,
        val end: String,
        val includeStart: Boolean,
        val includeEnd: Boolean
    )

    private fun parseRangeToken(rawToken: String): ParsedRangeToken? {
        var includeStart = true
        var includeEnd = true
        var body = rawToken.trim()

        when {
            body.startsWith("[EX]") -> {
                includeStart = false
                includeEnd = false
                body = body.removePrefix("[EX]")
            }
            body.startsWith("[INC_S]") -> {
                includeStart = true
                includeEnd = false
                body = body.removePrefix("[INC_S]")
            }
            body.startsWith("[INC_E]") -> {
                includeStart = false
                includeEnd = true
                body = body.removePrefix("[INC_E]")
            }
            body.startsWith("[INC_B]") -> {
                includeStart = true
                includeEnd = true
                body = body.removePrefix("[INC_B]")
            }
        }

        val tildeIdx = body.indexOf('~')
        if (tildeIdx < 0) return null
        val startPart = body.substring(0, tildeIdx).trim()
        val endPart = body.substring(tildeIdx + 1).trim()
        return ParsedRangeToken(startPart, endPart, includeStart, includeEnd)
    }

    private fun matchesAllTokens(lowerHaystack: String, rawTokens: String): Boolean {
        val tokens = splitTokens(rawTokens).map { it.lowercase(Locale.KOREA) }
        if (tokens.isEmpty()) return false
        return tokens.all { lowerHaystack.contains(it) }
    }

    fun isProtectedByPassPriorityRule(rules: List<AutoRule>, lowerHaystack: String): Boolean {
        if (lowerHaystack.isBlank()) return false
        return rules.any { rule ->
            val isPassPriority = (rule.action == "pass" || rule.action == "transfer" || rule.action == "category")
            if (!isPassPriority) return@any false
            matchesAllTokens(lowerHaystack, rule.keyword)
        }
    }

    private fun matchesPreBillNotice(context: Context, text: String, updateExpected: Boolean): FixedExpenseItem? {
        if (text.isBlank()) return null
        val lowerText = text.lowercase(Locale.KOREA)
        val activeFixedList = LedgerStorage.getFixedExpenses(context).filter {
            FixedRuleMetaStore.getMeta(context, it.id).enabled
        }
        for (fe in activeFixedList) {
            val meta = FixedRuleMetaStore.getMeta(context, fe.id)
            if (meta.preBillKeyword.isBlank()) continue
            val groups = splitIncludeWordGroups(meta.preBillKeyword)
            if (groups.isEmpty()) continue
            val matched = groups.any { grp -> grp.all { tok -> lowerText.contains(tok.lowercase(Locale.KOREA)) } }
            if (matched) {
                val cleaned = removeExcludedLines(text, fe.excludeWords)
                val amt = extractFirstNumber(cleaned)
                if (updateExpected && amt > 0L) {
                    FixedRuleMetaStore.updateExpectedAmount(context, fe.id, amt)
                }
                return fe
            }
        }
        return null
    }

    fun evaluateFilterDecision(context: Context, text: String, allowPreBillUpdate: Boolean = true): FilterDecision {
        val lower = text.lowercase(Locale.KOREA)
        if (lower.isBlank()) return FilterDecision.IGNORE

        val activeFixedList = LedgerStorage.getFixedExpenses(context).filter {
            FixedRuleMetaStore.getMeta(context, it.id).enabled
        }
        val matchedPreBill = matchesPreBillNotice(context, text, allowPreBillUpdate)
        val matchedExecFixed = findMatchingFixedExpense(activeFixedList, text)
        if (matchedPreBill != null && matchedExecFixed == null) {
            return FilterDecision.IGNORE
        }

        val rules = LedgerStorage.getAutoRules(context)

        for (rule in rules) {
            val includeTokens = splitTokens(rule.keyword).map { it.lowercase(Locale.KOREA) }
            val ignoreTokens = splitTokens(rule.ignoreKeywords).map { it.lowercase(Locale.KOREA) }

            val includeMatched = includeTokens.isNotEmpty() && includeTokens.all { lower.contains(it) }
            val ignoreMatched = ignoreTokens.isNotEmpty() && ignoreTokens.all { lower.contains(it) }

            val isIgnoreAction = (rule.action == "ignore" || rule.action == "delete")

            if (isIgnoreAction) {
                if (ignoreMatched) return FilterDecision.IGNORE
                if (includeMatched && ignoreTokens.isEmpty()) return FilterDecision.IGNORE
            } else {
                if (includeMatched) return FilterDecision.PASS
                if (ignoreMatched) return FilterDecision.IGNORE
            }
        }

        if (isProtectedByPassPriorityRule(rules, lower)) {
            return FilterDecision.PASS
        }

        val templates = LedgerStorage.getParserTemplates(context)
        val matchedTemplate = findMatchingTemplate(templates, text)
        if (matchedTemplate != null) {
            return if (matchedTemplate.actionType == "delete") {
                FilterDecision.IGNORE
            } else {
                FilterDecision.PASS
            }
        }

        if (matchedExecFixed != null) {
            return FilterDecision.PASS
        }

        return FilterDecision.UNMATCHED
    }

    private fun applyFixedRuleToParsedEntry(base: ParsedEntry, fixed: FixedExpenseItem): ParsedEntry {
        val resolvedType = when (fixed.actionType) {
            "inc" -> "inc"
            "trn" -> "trn"
            else -> "exp"
        }
        val defaultCat = if (resolvedType == "inc") "수입" else "고정 지출"
        val resolvedCategory = normalizeCategory(fixed.category.ifBlank { defaultCat })
        val resolvedTitle = fixed.title.ifBlank { base.title }
        val resolvedMerchant = fixed.merchant.ifBlank { base.merchant.ifBlank { fixed.title } }
        val resolvedFrom = base.fromAccount.ifBlank { fixed.fromAccount }
        val resolvedTo = if (resolvedType == "inc") {
            base.toAccount.ifBlank { fixed.toAccount.ifBlank { fixed.fromAccount } }
        } else {
            base.toAccount.ifBlank { fixed.toAccount }
        }
        val finalAmount = if (base.amount > 0L) base.amount else fixed.amount

        val nf = NumberFormat.getNumberInstance(Locale.KOREA)
        val updatedItemsArr = JSONArray()
        val updatedLines = mutableListOf<String>()

        try {
            val existingArr = JSONArray(base.itemsJson)
            for (i in 0 until existingArr.length()) {
                val obj = existingArr.optJSONObject(i) ?: continue
                val name = obj.optString("name", "").trim().ifEmpty { fixed.title.ifBlank { resolvedMerchant } }
                val qty = obj.optInt("qty", 1).coerceAtLeast(1)
                val amt = obj.optLong("amount", 0L).let { if (it > 0L) it else finalAmount }
                updatedItemsArr.put(
                    JSONObject().apply {
                        put("name", name)
                        put("qty", qty)
                        put("amount", amt)
                        put("category", resolvedCategory)
                    }
                )
                updatedLines.add("• [$resolvedCategory] $name (${qty}개) : ${nf.format(amt)}원")
            }
        } catch (_: Exception) {
        }

        if (updatedItemsArr.length() == 0) {
            val itemTitle = fixed.title.ifBlank { resolvedMerchant }
            updatedItemsArr.put(
                JSONObject().apply {
                    put("name", itemTitle)
                    put("qty", 1)
                    put("amount", finalAmount)
                    put("category", resolvedCategory)
                }
            )
            updatedLines.add("• [$resolvedCategory] $itemTitle (1건) : ${nf.format(finalAmount)}원")
        }

        return base.copy(
            shouldSave = base.shouldSave && finalAmount > 0L,
            type = resolvedType,
            category = resolvedCategory,
            title = resolvedTitle,
            merchant = resolvedMerchant,
            fromAccount = resolvedFrom,
            toAccount = resolvedTo,
            itemSummary = updatedLines.joinToString("\n"),
            totalQuantity = base.totalQuantity.ifBlank { "1건" },
            amount = finalAmount,
            itemsJson = updatedItemsArr.toString()
        )
    }

    fun parse(context: Context, title: String, text: String): ParsedEntry {
        val cleanInputTitle = title.trim()
        val rawCombined = listOf(cleanInputTitle, text.trim())
            .filter { it.isNotEmpty() }
            .joinToString("\n")
            .trim()

        val templates = LedgerStorage.getParserTemplates(context)
        val matchedTemplate = findMatchingTemplate(templates, rawCombined)

        val cleanedText = removeExcludedLines(rawCombined, matchedTemplate?.excludeWords.orEmpty())
        val fallbackMerchant = cleanInputTitle.ifEmpty {
            cleanedText.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: "기타 내역"
        }

        val rules = LedgerStorage.getAutoRules(context)
        val decision = evaluateFilterDecision(context, rawCombined)

        if (decision == FilterDecision.IGNORE) {
            return ParsedEntry(
                shouldSave = false,
                type = "exp",
                category = "기타",
                title = cleanInputTitle,
                merchant = fallbackMerchant,
                fromAccount = "",
                toAccount = "",
                balanceInfo = "",
                itemSummary = "",
                totalQuantity = "",
                amount = 0L,
                cleanRawText = rawCombined
            )
        }

        val classifyRule = findMatchingClassifyRule(rules, rawCombined, cleanedText)
        val activeFixedList = LedgerStorage.getFixedExpenses(context).filter {
            FixedRuleMetaStore.getMeta(context, it.id).enabled
        }
        val matchedFixed = findMatchingFixedExpense(activeFixedList, rawCombined)

        if (matchedTemplate != null) {
            val exec = executeTemplatePipeline(
                context = context,
                template = matchedTemplate,
                rawCombined = rawCombined,
                cleanedText = cleanedText,
                fallbackTitle = cleanInputTitle,
                fallbackMerchant = fallbackMerchant,
                classifyRule = classifyRule
            )
            val finalEntry = if (matchedFixed != null) {
                applyFixedRuleToParsedEntry(exec.parsed, matchedFixed)
            } else {
                exec.parsed
            }
            if (finalEntry.shouldSave) {
                recordParsedMeta(finalEntry.cleanRawText, finalEntry.paymentMethod, finalEntry.isPending)
            }
            return finalEntry
        }

        if (matchedFixed != null) {
            val fixedCleaned = removeExcludedLines(rawCombined, matchedFixed.excludeWords)
            val resolvedType = when (matchedFixed.actionType) {
                "inc" -> "inc"
                "trn" -> "trn"
                else -> "exp"
            }
            val defaultCat = if (resolvedType == "inc") "수입" else "고정 지출"
            val resolvedCategory = normalizeCategory(matchedFixed.category.ifBlank { defaultCat })
            val resolvedTitle = matchedFixed.title.ifBlank { cleanInputTitle }
            val resolvedMerchant = matchedFixed.merchant.ifBlank {
                matchedFixed.title.ifBlank { fallbackMerchant }
            }
            val extractedAmt = extractFirstNumber(fixedCleaned)
            val finalAmount = if (extractedAmt > 0L) extractedAmt else matchedFixed.amount

            val nf = NumberFormat.getNumberInstance(Locale.KOREA)
            val itemTitle = matchedFixed.title.ifBlank { resolvedMerchant }
            val itemsArr = JSONArray().apply {
                put(
                    JSONObject().apply {
                        put("name", itemTitle)
                        put("qty", 1)
                        put("amount", finalAmount)
                        put("category", resolvedCategory)
                    }
                )
            }
            val itemSummary = "• [$resolvedCategory] $itemTitle (1건) : ${nf.format(finalAmount)}원"
            val toAcc = if (resolvedType == "inc") {
                matchedFixed.toAccount.ifBlank { matchedFixed.fromAccount }
            } else {
                matchedFixed.toAccount
            }

            val entry = ParsedEntry(
                shouldSave = (finalAmount > 0L),
                type = resolvedType,
                category = resolvedCategory,
                title = resolvedTitle,
                merchant = resolvedMerchant,
                fromAccount = matchedFixed.fromAccount,
                toAccount = toAcc,
                balanceInfo = "",
                itemSummary = itemSummary,
                totalQuantity = "1건",
                amount = finalAmount,
                cleanRawText = rawCombined,
                itemsJson = itemsArr.toString()
            )
            if (entry.shouldSave) {
                recordParsedMeta(entry.cleanRawText, entry.paymentMethod, entry.isPending)
            }
            return entry
        }

        val amount = extractFirstNumber(cleanedText)
        val (resolvedType, resolvedCategory) = applyRuleOverride("exp", "기타", classifyRule)

        val fallbackEntry = ParsedEntry(
            shouldSave = (decision == FilterDecision.PASS && amount > 0L),
            type = resolvedType,
            category = resolvedCategory,
            title = cleanInputTitle,
            merchant = fallbackMerchant,
            fromAccount = "",
            toAccount = "",
            balanceInfo = "",
            itemSummary = "",
            totalQuantity = "",
            amount = amount,
            cleanRawText = rawCombined
        )
        if (fallbackEntry.shouldSave) {
            recordParsedMeta(fallbackEntry.cleanRawText, fallbackEntry.paymentMethod, fallbackEntry.isPending)
        }
        return fallbackEntry
    }

    fun previewTemplate(context: Context, template: ParserTemplate, sampleText: String): TemplatePreviewResult {
        val rawCombined = sampleText.trim()
        if (rawCombined.isEmpty()) {
            return TemplatePreviewResult(
                cleanedText = "",
                itemExcludedText = "",
                remainingTextAfterItems = "",
                parsed = ParsedEntry(
                    shouldSave = false,
                    type = when (template.actionType) {
                        "inc" -> "inc"
                        "trn" -> "trn"
                        else -> "exp"
                    },
                    category = normalizeCategory(template.category),
                    title = "",
                    merchant = "",
                    fromAccount = "",
                    toAccount = "",
                    balanceInfo = "",
                    itemSummary = "",
                    totalQuantity = "",
                    amount = 0L,
                    cleanRawText = "",
                    itemsJson = "[]",
                    paymentMethod = "",
                    isPending = template.isPendingPayment
                )
            )
        }

        val cleanedText = removeExcludedLines(rawCombined, template.excludeWords)
        val fallbackMerchant = cleanedText.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() } ?: "기타 내역"

        val classifyRule = findMatchingClassifyRule(LedgerStorage.getAutoRules(context), rawCombined, cleanedText)
        return executeTemplatePipeline(
            context = context,
            template = template,
            rawCombined = rawCombined,
            cleanedText = cleanedText,
            fallbackTitle = "",
            fallbackMerchant = fallbackMerchant,
            classifyRule = classifyRule
        )
    }

    private fun resolveSelectedAccountName(context: Context, rawValue: String): String {
        val clean = rawValue.trim()
        if (clean.isEmpty()) return ""
        val accounts = LedgerStorage.getAccounts(context)
        val byId = accounts.firstOrNull { it.id == clean }
        if (byId != null) {
            return if (byId.institution.isNotBlank() && !byId.name.contains(byId.institution)) {
                "${byId.name} (${byId.institution})"
            } else {
                byId.name
            }
        }
        return clean
    }

    private fun resolveSelectedCard(context: Context, rawValue: String): CardItem? {
        val clean = rawValue.trim()
        if (clean.isEmpty()) return null
        val cards = LedgerStorage.getCards(context)
        return cards.firstOrNull { it.id == clean }
            ?: cards.firstOrNull { it.name.equals(clean, ignoreCase = true) }
    }

    private fun extractAccountFieldValue(
        context: Context,
        source: String,
        mode: String,
        value: String,
        startMarker: String,
        endMarker: String,
        fullSourceFallback: String
    ): String {
        val cleanMode = mode.trim().uppercase(Locale.KOREA)
        if (cleanMode == "ACCOUNT_SELECT") {
            return resolveSelectedAccountName(context, value)
        }
        return extractTextField(
            source = source,
            mode = mode,
            fixedOrSingle = value,
            startMarker = startMarker,
            endMarker = endMarker,
            fallback = "",
            fullSourceFallback = fullSourceFallback,
            stripAmountsIfRange = false
        )
    }

    private fun extractPaymentMethodFieldValue(
        context: Context,
        source: String,
        mode: String,
        value: String,
        startMarker: String,
        endMarker: String,
        fullSourceFallback: String
    ): Pair<String, CardItem?> {
        val cleanMode = mode.trim().uppercase(Locale.KOREA)
        if (cleanMode == "CARD_SELECT") {
            val card = resolveSelectedCard(context, value)
            val name = card?.name ?: value.trim()
            return name to card
        }
        val extracted = extractTextField(
            source = source,
            mode = mode,
            fixedOrSingle = value,
            startMarker = startMarker,
            endMarker = endMarker,
            fallback = "",
            fullSourceFallback = fullSourceFallback,
            stripAmountsIfRange = false
        )
        val matchedCard = if (extracted.isNotEmpty()) {
            LedgerStorage.getCards(context).firstOrNull { card ->
                val lower = extracted.lowercase(Locale.KOREA)
                val kwTokens = (card.keywords + "," + card.name + "," + card.issuer)
                    .split(",", "\n", "|")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                kwTokens.any { tok -> LedgerStorage.matchesWildcardToken(lower, tok) }
            }
        } else {
            null
        }
        return extracted to matchedCard
    }

    private fun parseTimeFromSnippet(rawSnippet: String, baseMillis: Long = System.currentTimeMillis()): Pair<Long?, String> {
        val snippet = rawSnippet.trim()
        if (snippet.isEmpty()) return null to ""

        val baseCal = Calendar.getInstance().apply { timeInMillis = baseMillis }
        var year = baseCal.get(Calendar.YEAR)
        var month = baseCal.get(Calendar.MONTH)
        var day = baseCal.get(Calendar.DAY_OF_MONTH)
        var hasDate = false

        val ymdMatch = Regex("(20[0-9]{2})[./-]\\s*([0-9]{1,2})[./-]\\s*([0-9]{1,2})").find(snippet)
        if (ymdMatch != null) {
            val y = ymdMatch.groups[1]?.value?.toIntOrNull()
            val m = ymdMatch.groups[2]?.value?.toIntOrNull()
            val d = ymdMatch.groups[3]?.value?.toIntOrNull()
            if (y != null && m != null && d != null && m in 1..12 && d in 1..31) {
                year = y
                month = m - 1
                day = d
                hasDate = true
            }
        } else {
            val mdMatch = Regex("([0-9]{1,2})\\s*[/월.-]\\s*([0-9]{1,2})\\s*일?").find(snippet)
            if (mdMatch != null) {
                val m = mdMatch.groups[1]?.value?.toIntOrNull()
                val d = mdMatch.groups[2]?.value?.toIntOrNull()
                if (m != null && d != null && m in 1..12 && d in 1..31) {
                    month = m - 1
                    day = d
                    hasDate = true
                }
            }
        }

        var hour = baseCal.get(Calendar.HOUR_OF_DAY)
        var minute = baseCal.get(Calendar.MINUTE)
        var hasTime = false

        val amPmMatch = Regex("(오전|오후)\\s*([0-9]{1,2})\\s*[:시]\\s*([0-9]{1,2})?").find(snippet)
        if (amPmMatch != null) {
            val period = amPmMatch.groups[1]?.value.orEmpty()
            var h = amPmMatch.groups[2]?.value?.toIntOrNull() ?: 0
            val min = amPmMatch.groups[3]?.value?.toIntOrNull() ?: 0
            if (period == "오후" && h in 1..11) h += 12
            if (period == "오전" && h == 12) h = 0
            if (h in 0..23 && min in 0..59) {
                hour = h
                minute = min
                hasTime = true
            }
        } else {
            val hmMatch = Regex("([0-9]{1,2})\\s*[:시]\\s*([0-9]{1,2})").find(snippet)
            if (hmMatch != null) {
                val h = hmMatch.groups[1]?.value?.toIntOrNull() ?: -1
                val min = hmMatch.groups[2]?.value?.toIntOrNull() ?: -1
                if (h in 0..23 && min in 0..59) {
                    hour = h
                    minute = min
                    hasTime = true
                }
            }
        }

        if (!hasDate && !hasTime) return null to ""

        val targetMillis = Calendar.getInstance().apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, month)
            set(Calendar.DAY_OF_MONTH, day)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val formatted = SimpleDateFormat("MM/dd HH:mm", Locale.KOREA).format(Date(targetMillis))
        return targetMillis to formatted
    }

    private fun resolveTemplateTime(
        template: ParserTemplate,
        source: String,
        fullSourceFallback: String
    ): Pair<Long?, String> {
        val mode = template.timeMode.trim().uppercase(Locale.KOREA)
        if (mode == "AUTO" || mode.isBlank()) {
            return null to ""
        }
        val rawSnippet = extractTextField(
            source = source,
            mode = mode,
            fixedOrSingle = template.timeValue,
            startMarker = template.timeStart,
            endMarker = template.timeEnd,
            fallback = template.timeValue.trim(),
            fullSourceFallback = fullSourceFallback,
            stripAmountsIfRange = false
        ).trim()
        return parseTimeFromSnippet(rawSnippet)
    }

    private fun resolveTemplateTitle(
        template: ParserTemplate,
        source: String,
        fallbackTitle: String,
        fullSourceFallback: String
    ): String {
        val tMode = template.titleMode.trim().uppercase(Locale.KOREA)
        val isRangeMode = (
            tMode == "AFTER" ||
                tMode == "BEFORE" ||
                tMode == "BETWEEN" ||
                tMode == "BETWEEN_INCLUDE_END" ||
                tMode == "BETWEEN_INCLUSIVE" ||
                tMode == "BETWEEN_INCLUDE_START" ||
                tMode == "BETWEEN_INCLUDE_BOTH"
            )
        return extractTextField(
            source = source,
            mode = template.titleMode,
            fixedOrSingle = template.titleValue,
            startMarker = template.titleStart,
            endMarker = template.titleEnd,
            fallback = if (tMode == "AUTO" || tMode.isBlank()) fallbackTitle else "",
            fullSourceFallback = fullSourceFallback,
            stripAmountsIfRange = isRangeMode
        )
    }

    private fun cleanItemName(rawName: String, ignoreWordsRaw: String): String {
        val tokens = splitTokens(ignoreWordsRaw)
        if (tokens.isEmpty()) return rawName.trim()
        var current = rawName
        for (tok in tokens) {
            val parsedRange = parseRangeToken(tok)
            if (parsedRange != null) {
                current = removeRangeFromText(
                    current,
                    parsedRange.start,
                    parsedRange.end,
                    parsedRange.includeStart,
                    parsedRange.includeEnd
                )
            } else {
                current = current.replace(tok, "", ignoreCase = true)
            }
        }
        return current
            .replace(Regex("[ \\t]+"), " ")
            .replace(Regex("\\s*,\\s*,+"), ", ")
            .trim()
            .trim(',', '-', '·', '/')
            .trim()
    }

    private fun eraseSpan(source: String, startIndex: Int, endIndex: Int): String {
        if (startIndex < 0 || endIndex <= startIndex || endIndex > source.length) return source
        val combined = source.substring(0, startIndex) + "\n" + source.substring(endIndex)
        return combined.lineSequence()
            .map { it.replace(Regex("[ \\t]+"), " ").trim() }
            .filter { it.isNotEmpty() }
            .filterNot { it == ":" || it == "：" || it == "-" || it == "•" }
            .joinToString("\n")
    }

    private fun findFirstCustomSpan(
        source: String,
        mode: String,
        fixedOrSingle: String,
        startMarker: String,
        endMarker: String
    ): MatchSpan? {
        val cleanMode = mode.trim().uppercase(Locale.KOREA)
        when (cleanMode) {
            "FIXED" -> {
                val v = fixedOrSingle.trim()
                return if (v.isNotEmpty()) MatchSpan(v, -1, -1) else null
            }
            "AFTER" -> {
                val anchor = startMarker.trim().ifEmpty { fixedOrSingle.trim() }
                if (anchor.isEmpty()) return null
                val sIdx = findMarkerIndex(source, anchor, 0)
                if (sIdx < 0) return null
                val contentStart = sIdx + anchor.length
                val afterText = source.substring(contentStart)
                val firstLine = afterText.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return null
                val localIdx = afterText.indexOf(firstLine)
                val absStart = contentStart + localIdx
                return MatchSpan(firstLine, absStart, absStart + firstLine.length)
            }
            "BEFORE" -> {
                val anchor = endMarker.trim().ifEmpty { fixedOrSingle.trim() }
                if (anchor.isEmpty()) return null
                val eIdx = findMarkerIndex(source, anchor, 0)
                if (eIdx <= 0) return null
                val beforeText = source.substring(0, eIdx)
                val lastLine = beforeText.lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() } ?: return null
                val absStart = beforeText.lastIndexOf(lastLine)
                return MatchSpan(lastLine, absStart, absStart + lastLine.length)
            }
            "BETWEEN", "BETWEEN_INCLUDE_START", "BETWEEN_INCLUDE_END", "BETWEEN_INCLUSIVE", "BETWEEN_INCLUDE_BOTH" -> {
                val s = startMarker.trim()
                val e = endMarker.trim()
                if (s.isEmpty() && e.isEmpty()) return null

                val incStart = (cleanMode == "BETWEEN_INCLUDE_START" || cleanMode == "BETWEEN_INCLUDE_BOTH")
                val incEnd = (cleanMode == "BETWEEN_INCLUDE_END" || cleanMode == "BETWEEN_INCLUSIVE" || cleanMode == "BETWEEN_INCLUDE_BOTH")

                val sIdx = if (s.isNotEmpty()) findMarkerIndex(source, s, 0) else 0
                if (s.isNotEmpty() && sIdx < 0) return null

                val searchEndFrom = if (s.isNotEmpty()) sIdx + s.length else 0
                val eIdx = if (e.isNotEmpty()) findMarkerIndex(source, e, searchEndFrom) else source.length
                if (e.isNotEmpty() && eIdx < 0) return null

                val contentStart = if (s.isNotEmpty()) {
                    if (incStart) sIdx else sIdx + s.length
                } else {
                    0
                }
                val contentEnd = if (e.isNotEmpty()) {
                    if (incEnd) (eIdx + e.length).coerceAtMost(source.length) else eIdx
                } else {
                    source.length
                }

                var trimmedStart = contentStart
                var trimmedEnd = contentEnd
                while (trimmedStart < trimmedEnd && source[trimmedStart].isWhitespace()) {
                    trimmedStart++
                }
                while (trimmedEnd > trimmedStart && source[trimmedEnd - 1].isWhitespace()) {
                    trimmedEnd--
                }
                if (trimmedEnd <= trimmedStart) return null
                val chunk = source.substring(trimmedStart, trimmedEnd)
                return MatchSpan(chunk, trimmedStart, trimmedEnd)
            }
            else -> return null
        }
    }

    private fun extractFirstAmountSpanInText(source: String, fromIndex: Int = 0): Pair<Long, MatchSpan?> {
        val sub = if (fromIndex > 0 && fromIndex < source.length) source.substring(fromIndex) else source
        val base = if (fromIndex > 0 && fromIndex < source.length) fromIndex else 0

        val currencyMatch = Regex("(?:₩|\\$|USD|JPY|EUR|GBP)?\\s*[0-9]{1,3}(?:,[0-9]{3})+(?:\\.[0-9]+)?\\s*(?:원|KRW|USD|JPY|EUR|GBP)?").find(sub)
        if (currencyMatch != null) {
            val v = extractNumbersList(currencyMatch.value).firstOrNull() ?: 0L
            if (v > 0L) {
                return v to MatchSpan(
                    currencyMatch.value.trim(),
                    base + currencyMatch.range.first,
                    base + currencyMatch.range.last + 1
                )
            }
        }
        val plainMatch = Regex("[0-9]{1,3}(?:,[0-9]{3})+|[0-9]+\\s*원").find(sub)
        if (plainMatch != null) {
            val v = extractNumbersList(plainMatch.value).firstOrNull() ?: 0L
            if (v > 0L) {
                return v to MatchSpan(
                    plainMatch.value.trim(),
                    base + plainMatch.range.first,
                    base + plainMatch.range.last + 1
                )
            }
        }
        return 0L to null
    }

    private fun extractQuantitySpanFromSnippet(snippet: String, baseOffset: Int): Pair<Int, MatchSpan?> {
        if (snippet.isBlank()) return 0 to null

        var offset = 0
        for (rawLine in snippet.split("\n")) {
            val lineStart = offset
            offset += rawLine.length + 1
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) continue

            if (Regex("^[0-9]{1,3}$").matches(trimmed)) {
                val v = trimmed.toIntOrNull() ?: 0
                if (v in 1..999) {
                    val localIdx = rawLine.indexOf(trimmed)
                    val s = baseOffset + lineStart + localIdx
                    return v to MatchSpan(trimmed, s, s + trimmed.length)
                }
            }

            val unitMatch = Regex("^(?:수량\\s*[:：]?\\s*)?([0-9]{1,3})\\s*(?:개|건|ea|EA)$").find(trimmed)
            if (unitMatch != null) {
                val v = unitMatch.groups[1]?.value?.toIntOrNull() ?: 0
                if (v in 1..999) {
                    val localIdx = rawLine.indexOf(trimmed)
                    val s = baseOffset + lineStart + localIdx
                    return v to MatchSpan(trimmed, s, s + trimmed.length)
                }
            }
        }

        val unitAny = Regex("(?:수량\\s*[:：]?\\s*)?([0-9]{1,3})\\s*(?:개|건|ea|EA)").find(snippet)
        if (unitAny != null) {
            val v = unitAny.groups[1]?.value?.toIntOrNull() ?: 0
            if (v in 1..999) {
                return v to MatchSpan(unitAny.value, baseOffset + unitAny.range.first, baseOffset + unitAny.range.last + 1)
            }
        }

        return 0 to null
    }

    // ===== [NotificationParser.kt 1/2 끝 · 바로 아래 새 줄에 2/2를 이어서 붙여넣으세요] =====
    // ===== [NotificationParser.kt 2/2 시작 · 마지막 조각] =====

    private fun executeTemplatePipeline(
        context: Context,
        template: ParserTemplate,
        rawCombined: String,
        cleanedText: String,
        fallbackTitle: String,
        fallbackMerchant: String,
        classifyRule: AutoRule?
    ): TemplatePreviewResult {
        val baseType = when (template.actionType) {
            "inc" -> "inc"
            "trn" -> "trn"
            "delete" -> "exp"
            else -> "exp"
        }
        val baseCategory = if (baseType == "trn" && template.category == "기타") {
            "고정 지출"
        } else {
            normalizeCategory(template.category)
        }
        val (resolvedType, resolvedCategory) = applyRuleOverride(baseType, baseCategory, classifyRule)

        if (template.actionType == "delete") {
            return TemplatePreviewResult(
                cleanedText = cleanedText,
                itemExcludedText = cleanedText,
                remainingTextAfterItems = cleanedText,
                parsed = ParsedEntry(
                    shouldSave = false,
                    type = resolvedType,
                    category = resolvedCategory,
                    title = fallbackTitle,
                    merchant = fallbackMerchant,
                    fromAccount = "",
                    toAccount = "",
                    balanceInfo = "",
                    itemSummary = "",
                    totalQuantity = "",
                    amount = 0L,
                    cleanRawText = rawCombined,
                    itemsJson = "[]",
                    paymentMethod = "",
                    isPending = false
                )
            )
        }

        var workingText = if (template.itemExcludeWords.isNotBlank()) {
            removeExcludedLines(cleanedText, template.itemExcludeWords)
        } else {
            cleanedText
        }
        val itemExcludedSnapshot = workingText
        val classificationSource = cleanedText

        val itemCandidates = mutableListOf<ItemCandidate>()
        var itemLoopExecuted = false

        var title = ""
        var titleStepExecuted = false
        var merchant = ""
        var fromAccount = ""
        var paymentMethod = ""
        var matchedCardForPayment: CardItem? = null
        var paymentMethodStepExecuted = false
        var toAccount = ""
        var amount = 0L
        var totalQuantity = ""
        var customTs: Long? = null
        var customDateLabel = ""
        var timeStepExecuted = false

        val rawOrderTokens = template.extractionOrder
            .split(",", "\n", "|")
            .map { it.trim().uppercase(Locale.KOREA) }
            .filter { it.isNotEmpty() && it != "NONE" }
            .distinct()

        val orderedSteps = if (rawOrderTokens.isNotEmpty()) {
            rawOrderTokens
        } else {
            DEFAULT_EXTRACTION_ORDER
        }

        val itemPhaseSteps = orderedSteps.filter { it == "ITEMS" || it == "ITEM_AMOUNT" || it == "ITEM_QUANTITY" }
            .ifEmpty { listOf("ITEMS", "ITEM_AMOUNT", "ITEM_QUANTITY") }

        fun runSequentialItemExtraction() {
            if (itemLoopExecuted) return
            itemLoopExecuted = true

            val blockEnd = template.multiItemBlockEnd.trim()
            val itemMode = template.itemMode.trim().uppercase(Locale.KOREA)

            if (itemMode == "AUTO" || itemMode.isBlank()) {
                val autoExtracted = extractMultiItemsWithPositions(
                    source = workingText,
                    blockEndMarker = blockEnd,
                    defaultCategory = resolvedCategory
                )
                itemCandidates.addAll(autoExtracted.candidates)
                if (template.excludeExtractedItems && autoExtracted.consumedLineIndices.isNotEmpty()) {
                    workingText = removeLinesByIndex(
                        source = workingText,
                        consumedLineIndices = autoExtracted.consumedLineIndices
                    )
                }
                return
            }

            if (itemMode == "FIXED") {
                val fixedName = template.itemValue.trim()
                if (fixedName.isNotEmpty()) {
                    val amt = extractAmountField(
                        source = workingText,
                        mode = template.itemAmountMode.ifBlank { "FIRST" },
                        fixedOrMarker = template.itemAmountValue,
                        startMarker = template.itemAmountStart,
                        endMarker = template.itemAmountEnd,
                        fullSourceFallback = classificationSource
                    )
                    val qty = extractQuantityFromText(template.itemQuantityValue.ifBlank { fixedName })
                    itemCandidates.add(ItemCandidate(fixedName, qty, amt, resolvedCategory))
                }
                return
            }

            var guard = 0
            while (guard < 50 && workingText.isNotBlank()) {
                guard++
                val searchScope = if (blockEnd.isNotEmpty()) {
                    val endIdx = findMarkerIndex(workingText, blockEnd, 0)
                    if (endIdx > 0) workingText.substring(0, endIdx) else workingText
                } else {
                    workingText
                }

                val itemSpan = findFirstCustomSpan(
                    source = searchScope,
                    mode = itemMode,
                    fixedOrSingle = template.itemValue,
                    startMarker = template.itemStart,
                    endMarker = template.itemEnd
                ) ?: break

                val candName = itemSpan.text.trim()
                if (candName.isEmpty()) break

                var candAmount = 0L
                var candQty = 1

                if (template.excludeExtractedItems && itemSpan.startIndex >= 0 && itemSpan.endIndex > itemSpan.startIndex) {
                    workingText = eraseSpan(workingText, itemSpan.startIndex, itemSpan.endIndex)
                }

                for (subStep in itemPhaseSteps) {
                    when (subStep) {
                        "ITEM_AMOUNT" -> {
                            val aMode = template.itemAmountMode.trim().uppercase(Locale.KOREA)
                            if (aMode == "AUTO" || aMode.isBlank() || aMode == "FIRST") {
                                val (amtVal, span) = extractFirstAmountSpanInText(workingText, 0)
                                if (amtVal > 0L) {
                                    candAmount = amtVal
                                    if (template.excludeExtractedItems && span != null && span.startIndex >= 0) {
                                        workingText = eraseSpan(workingText, span.startIndex, span.endIndex)
                                    }
                                }
                            } else if (aMode == "FIXED") {
                                candAmount = parseDigitsToLong(template.itemAmountValue)
                            } else {
                                val amtRegion = findFirstCustomSpan(
                                    source = workingText,
                                    mode = aMode,
                                    fixedOrSingle = template.itemAmountValue,
                                    startMarker = template.itemAmountStart,
                                    endMarker = template.itemAmountEnd
                                )
                                if (amtRegion != null) {
                                    val (amtVal, localSpan) = extractFirstAmountSpanInText(amtRegion.text, 0)
                                    if (amtVal > 0L) {
                                        candAmount = amtVal
                                        if (template.excludeExtractedItems && localSpan != null && amtRegion.startIndex >= 0) {
                                            val absS = amtRegion.startIndex + localSpan.startIndex
                                            val absE = amtRegion.startIndex + localSpan.endIndex
                                            workingText = eraseSpan(workingText, absS, absE)
                                        }
                                    }
                                }
                            }
                        }
                        "ITEM_QUANTITY" -> {
                            val qMode = template.itemQuantityMode.trim().uppercase(Locale.KOREA)
                            if (qMode == "AUTO" || qMode.isBlank()) {
                                val (qVal, span) = extractQuantitySpanFromSnippet(workingText, 0)
                                if (qVal in 1..999) {
                                    candQty = qVal
                                    if (template.excludeExtractedItems && span != null && span.startIndex >= 0) {
                                        workingText = eraseSpan(workingText, span.startIndex, span.endIndex)
                                    }
                                }
                            } else if (qMode == "FIXED") {
                                val v = extractIntegerValue(template.itemQuantityValue)
                                if (v in 1..999) candQty = v
                            } else {
                                val qRegion = findFirstCustomSpan(
                                    source = workingText,
                                    mode = qMode,
                                    fixedOrSingle = template.itemQuantityValue,
                                    startMarker = template.itemQuantityStart,
                                    endMarker = template.itemQuantityEnd
                                )
                                if (qRegion != null) {
                                    val (qVal, span) = extractQuantitySpanFromSnippet(qRegion.text, qRegion.startIndex.coerceAtLeast(0))
                                    if (qVal in 1..999) {
                                        candQty = qVal
                                        if (template.excludeExtractedItems && span != null && span.startIndex >= 0) {
                                            workingText = eraseSpan(workingText, span.startIndex, span.endIndex)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                itemCandidates.add(ItemCandidate(candName, candQty.coerceAtLeast(1), candAmount.coerceAtLeast(0L), resolvedCategory))

                if (!template.excludeExtractedItems) {
                    break
                }
            }
        }

        for (step in orderedSteps) {
            when (step) {
                "ITEMS", "ITEM_AMOUNT", "ITEM_QUANTITY" -> {
                    runSequentialItemExtraction()
                }
                "AMOUNT" -> {
                    amount = extractAmountField(
                        source = workingText,
                        mode = template.amountMode,
                        fixedOrMarker = template.amountValue,
                        startMarker = template.amountStart,
                        endMarker = template.amountEnd,
                        fullSourceFallback = classificationSource
                    )
                }
                "QUANTITY" -> {
                    val qMode = template.quantityMode.trim().uppercase(Locale.KOREA)
                    if (qMode != "FIXED" || template.quantityValue.isNotBlank()) {
                        val q = extractTextField(
                            source = workingText,
                            mode = template.quantityMode,
                            fixedOrSingle = template.quantityValue,
                            startMarker = template.quantityStart,
                            endMarker = template.quantityEnd,
                            fallback = "",
                            fullSourceFallback = classificationSource,
                            stripAmountsIfRange = false
                        )
                        if (q.isNotBlank()) {
                            val intVal = extractIntegerValue(q)
                            totalQuantity = if (intVal in 1..999 && !q.endsWith("개") && !q.endsWith("건")) {
                                "${intVal}개"
                            } else {
                                q
                            }
                        }
                    }
                }
                "TIME" -> {
                    timeStepExecuted = true
                    val res = resolveTemplateTime(
                        template = template,
                        source = workingText,
                        fullSourceFallback = classificationSource
                    )
                    customTs = res.first
                    customDateLabel = res.second
                }
                "TITLE" -> {
                    titleStepExecuted = true
                    title = resolveTemplateTitle(
                        template = template,
                        source = workingText,
                        fallbackTitle = fallbackTitle,
                        fullSourceFallback = classificationSource
                    )
                }
                "MERCHANT" -> {
                    val mMode = template.merchantMode.trim().uppercase(Locale.KOREA)
                    val isRangeMode = (
                        mMode == "AFTER" ||
                            mMode == "BEFORE" ||
                            mMode == "BETWEEN" ||
                            mMode == "BETWEEN_INCLUDE_END" ||
                            mMode == "BETWEEN_INCLUSIVE" ||
                            mMode == "BETWEEN_INCLUDE_START" ||
                            mMode == "BETWEEN_INCLUDE_BOTH"
                        )
                    merchant = extractTextField(
                        source = workingText,
                        mode = template.merchantMode,
                        fixedOrSingle = template.merchantValue,
                        startMarker = template.merchantStart,
                        endMarker = template.merchantEnd,
                        fallback = if (mMode == "AUTO") fallbackMerchant else "",
                        fullSourceFallback = classificationSource,
                        stripAmountsIfRange = isRangeMode
                    )
                }
                "FROM_ACCOUNT" -> {
                    fromAccount = extractAccountFieldValue(
                        context = context,
                        source = workingText,
                        mode = template.fromAccountMode,
                        value = template.fromAccountValue,
                        startMarker = template.fromAccountStart,
                        endMarker = template.fromAccountEnd,
                        fullSourceFallback = classificationSource
                    )
                }
                "PAYMENT_METHOD" -> {
                    paymentMethodStepExecuted = true
                    val res = extractPaymentMethodFieldValue(
                        context = context,
                        source = workingText,
                        mode = template.paymentMethodMode,
                        value = template.paymentMethodValue,
                        startMarker = template.paymentMethodStart,
                        endMarker = template.paymentMethodEnd,
                        fullSourceFallback = classificationSource
                    )
                    paymentMethod = res.first
                    matchedCardForPayment = res.second
                }
                "TO_ACCOUNT" -> {
                    toAccount = extractAccountFieldValue(
                        context = context,
                        source = workingText,
                        mode = template.toAccountMode,
                        value = template.toAccountValue,
                        startMarker = template.toAccountStart,
                        endMarker = template.toAccountEnd,
                        fullSourceFallback = classificationSource
                    )
                }
            }
        }

        if (!timeStepExecuted) {
            val res = resolveTemplateTime(
                template = template,
                source = workingText,
                fullSourceFallback = classificationSource
            )
            customTs = res.first
            customDateLabel = res.second
        }

        if (!titleStepExecuted) {
            title = resolveTemplateTitle(
                template = template,
                source = workingText,
                fallbackTitle = fallbackTitle,
                fullSourceFallback = classificationSource
            )
        }

        if (!paymentMethodStepExecuted) {
            val res = extractPaymentMethodFieldValue(
                context = context,
                source = workingText,
                mode = template.paymentMethodMode,
                value = template.paymentMethodValue,
                startMarker = template.paymentMethodStart,
                endMarker = template.paymentMethodEnd,
                fullSourceFallback = classificationSource
            )
            paymentMethod = res.first
            matchedCardForPayment = res.second
        }

        if (fromAccount.isBlank() && matchedCardForPayment != null && matchedCardForPayment!!.linkedAccountId.isNotBlank()) {
            fromAccount = resolveSelectedAccountName(context, matchedCardForPayment!!.linkedAccountId)
        }

        val nf = NumberFormat.getNumberInstance(Locale.KOREA)
        val itemsArr = JSONArray()
        val summaryLines = mutableListOf<String>()
        var itemQtySum = 0
        var itemAmtSum = 0L

        for (c in itemCandidates) {
            val cleanName = cleanItemName(c.name, template.itemNameIgnoreWords)
            if (cleanName.isEmpty()) continue
            val q = c.qty.coerceAtLeast(1)
            val a = c.amount.coerceAtLeast(0L)
            itemQtySum += q
            itemAmtSum += a
            itemsArr.put(
                JSONObject().apply {
                    put("name", cleanName)
                    put("qty", q)
                    put("amount", a)
                    put("category", c.category)
                }
            )
            summaryLines.add("• [${c.category}] $cleanName (${q}개) : ${nf.format(a)}원")
        }

        val itemSummary = summaryLines.joinToString("\n")

        if (merchant.isBlank()) {
            merchant = fallbackMerchant
        }

        if (amount <= 0L && itemAmtSum > 0L) {
            amount = itemAmtSum
        }

        if (totalQuantity.isBlank() && itemQtySum > 0) {
            totalQuantity = "${itemQtySum}개"
        }

        val ignCheck = evaluateFilterDecision(context, rawCombined, allowPreBillUpdate = false)
        val canSave = (ignCheck != FilterDecision.IGNORE) && amount > 0L

        return TemplatePreviewResult(
            cleanedText = cleanedText,
            itemExcludedText = itemExcludedSnapshot,
            remainingTextAfterItems = workingText,
            parsed = ParsedEntry(
                shouldSave = canSave,
                type = resolvedType,
                category = resolvedCategory,
                title = title,
                merchant = merchant,
                fromAccount = fromAccount,
                toAccount = toAccount,
                balanceInfo = "",
                itemSummary = itemSummary,
                totalQuantity = totalQuantity,
                amount = amount,
                cleanRawText = rawCombined,
                itemsJson = itemsArr.toString(),
                parsedTimestamp = customTs,
                parsedDateLabel = customDateLabel,
                paymentMethod = paymentMethod,
                isPending = template.isPendingPayment && resolvedType != "inc"
            )
        )
    }

    private data class MultiItemPositionedResult(
        val candidates: List<ItemCandidate>,
        val consumedLineIndices: Set<Int>
    )

    private fun extractIntegerValue(text: String): Int {
        val m = Regex("([0-9]{1,3})").find(text)
        val n = m?.groups?.get(1)?.value?.toIntOrNull() ?: 0
        return if (n in 1..999) n else 0
    }

    private fun extractQuantityFromText(text: String): Int {
        val unitMatch = Regex("(?:수량\\s*[:：]?\\s*)?([0-9]{1,3})\\s*(?:개|건|ea|EA)").find(text)
        val unitNum = unitMatch?.groups?.get(1)?.value?.toIntOrNull() ?: 0
        if (unitNum in 1..999) return unitNum

        if (text.contains("원") || Regex("[0-9]{1,3}(?:,[0-9]{3})+").containsMatchIn(text)) {
            return 1
        }

        val intNum = extractIntegerValue(text)
        return if (intNum in 1..999) intNum else 1
    }

    private fun extractMultiItemsWithPositions(
        source: String,
        blockEndMarker: String,
        defaultCategory: String
    ): MultiItemPositionedResult {
        val candidates = mutableListOf<ItemCandidate>()
        val consumedLines = mutableSetOf<Int>()
        if (source.isBlank()) return MultiItemPositionedResult(candidates, consumedLines)

        val labelOnlyWords = setOf(
            "결제 정보",
            "결제정보",
            "상품 가격",
            "할인금액",
            "배송비",
            "총 결제금액",
            "결제금액",
            "결제일시",
            "카드종류",
            "승인번호",
            "주문번호",
            "할부기간",
            "구매상점명",
            "주문상품명",
            "사이트주소",
            "고객문의처",
            "받으시는 분",
            "쿠팡가",
            "수량",
            "구매금액",
            "판매자",
            "상점정보",
            "연락처"
        )

        var candidateName = ""
        var candidateNameIdx = -1
        var candidateQty = 1
        var candidateQtyIdx = -1
        var lastConfirmedItem: ItemCandidate? = null
        var lastConfirmedNonEmptyIdx = -1

        val allLines = source.split("\n")
        for ((lineIdx, rawLine) in allLines.withIndex()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue

            if (blockEndMarker.isNotBlank() && line.contains(blockEndMarker, ignoreCase = true)) {
                break
            }

            if (line == ":" || line == "：") {
                continue
            }

            if (labelOnlyWords.contains(line) || labelOnlyWords.any { line.startsWith("$it:") || line.startsWith("$it：") }) {
                candidateName = ""
                candidateNameIdx = -1
                candidateQty = 1
                candidateQtyIdx = -1
                lastConfirmedItem = null
                lastConfirmedNonEmptyIdx = -1
                continue
            }

            val hasMoney = extractFirstNumber(line) > 0L &&
                (line.contains("원") || Regex("^[+-]?[0-9]{1,3}(?:,[0-9]{3})+$").matches(line))
            val isPureIntegerLine = Regex("^[+-]?[0-9]{1,3}$").matches(line)
            val isPureNumber = Regex("^[+-]?[0-9]+(?:\\.[0-9]+)?$").matches(line)
            val isQtyOnlyLine = Regex("^(?:수량\\s*[:：]?\\s*)?[0-9]{1,3}\\s*(?:개|건|ea|EA)$").matches(line)

            if (hasMoney) {
                val amt = extractFirstNumber(line)
                if (amt > 0L && candidateName.isNotEmpty()) {
                    val item = ItemCandidate(candidateName, candidateQty.coerceAtLeast(1), amt, defaultCategory)
                    candidates.add(item)
                    if (candidateNameIdx >= 0) consumedLines.add(candidateNameIdx)
                    if (candidateQtyIdx >= 0) consumedLines.add(candidateQtyIdx)
                    consumedLines.add(lineIdx)
                    lastConfirmedItem = item
                    lastConfirmedNonEmptyIdx = lineIdx
                    candidateName = ""
                    candidateNameIdx = -1
                    candidateQty = 1
                    candidateQtyIdx = -1
                } else if (amt > 0L && candidateName.isEmpty() && lastConfirmedItem != null && lastConfirmedNonEmptyIdx >= 0) {
                    val expectedTotal = lastConfirmedItem.amount * lastConfirmedItem.qty.coerceAtLeast(1)
                    if (amt == lastConfirmedItem.amount || amt == expectedTotal) {
                        lastConfirmedItem.amount = amt
                        consumedLines.add(lineIdx)
                        lastConfirmedNonEmptyIdx = lineIdx
                    } else {
                        lastConfirmedItem = null
                        lastConfirmedNonEmptyIdx = -1
                    }
                }
            } else if (isQtyOnlyLine || isPureIntegerLine) {
                val q = if (isPureIntegerLine) {
                    line.replace("+", "").toIntOrNull() ?: 0
                } else {
                    extractQuantityFromText(line)
                }
                if (q in 1..999) {
                    if (candidateName.isEmpty() && lastConfirmedItem != null && lastConfirmedNonEmptyIdx >= 0) {
                        lastConfirmedItem.qty = q
                        consumedLines.add(lineIdx)
                        lastConfirmedNonEmptyIdx = lineIdx
                    } else {
                        candidateQty = q
                        candidateQtyIdx = lineIdx
                    }
                }
            } else if (!isPureNumber) {
                candidateName = line
                candidateNameIdx = lineIdx
                candidateQty = extractQuantityFromText(line)
                candidateQtyIdx = -1
                lastConfirmedItem = null
                lastConfirmedNonEmptyIdx = -1
            }
        }

        return MultiItemPositionedResult(candidates, consumedLines)
    }

    private fun removeLinesByIndex(
        source: String,
        consumedLineIndices: Set<Int>
    ): String {
        if (consumedLineIndices.isEmpty()) return source.trim()
        val remaining = source.split("\n")
            .filterIndexed { idx, _ -> !consumedLineIndices.contains(idx) }
            .map { it.replace(Regex("[ \\t]+"), " ").trim() }
            .filter { it.isNotEmpty() }
            .filterNot { it == ":" || it == "：" || it == "-" || it == "•" }

        return remaining.joinToString("\n")
    }

    private fun stripAmountStrings(text: String): String {
        val noCurrencyAmt = text.replace(
            Regex("(?:₩|\\$|USD|JPY|EUR|GBP)?\\s*[+-]?[0-9]{1,3}(?:,[0-9]{3})+(?:\\.[0-9]+)?\\s*(?:원|KRW|USD|JPY|EUR|GBP)|[+-]?[0-9]{1,3}(?:,[0-9]{3})+(?:\\.[0-9]+)?\\s*원"),
            ""
        )
        val noPlainAmt = noCurrencyAmt.replace(Regex("[+-]?[0-9]{1,3}(?:,[0-9]{3})+"), "")
        return noPlainAmt
            .lineSequence()
            .map { it.replace(Regex("[ \\t]+"), " ").trim() }
            .filter { it.isNotEmpty() }
            .filterNot { it.matches(Regex("^[+-]?[0-9]+(?:\\.[0-9]+)?\\s*원?$")) }
            .joinToString("\n")
            .trim()
    }

    private fun findMatchingClassifyRule(
        rules: List<AutoRule>,
        rawText: String,
        cleanedText: String
    ): AutoRule? {
        val hay = "$rawText\n$cleanedText".lowercase(Locale.KOREA)
        if (hay.isBlank()) return null

        for (rule in rules) {
            if (rule.action != "transfer" && rule.action != "category") continue
            if (matchesAllTokens(hay, rule.keyword)) {
                return rule
            }
        }
        return null
    }

    private fun applyRuleOverride(
        baseType: String,
        baseCategory: String,
        rule: AutoRule?
    ): Pair<String, String> {
        rule ?: return baseType to normalizeCategory(baseCategory)
        return when (rule.action) {
            "transfer" -> "trn" to "고정 지출"
            "category" -> baseType to normalizeCategory(rule.category.ifBlank { baseCategory })
            else -> baseType to normalizeCategory(baseCategory)
        }
    }

    private fun splitIncludeWordGroups(raw: String): List<List<String>> {
        return raw.split("|", "\n")
            .map { group ->
                group.split(",")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
            }
            .filter { it.isNotEmpty() }
    }

    private fun findMatchingTemplate(templates: List<ParserTemplate>, text: String): ParserTemplate? {
        if (text.isBlank()) return null
        val lowerText = text.lowercase(Locale.KOREA)

        var bestTemplate: ParserTemplate? = null
        var bestTokenCount = -1
        var bestCharLength = -1

        for (tpl in templates) {
            val includeGroups = splitIncludeWordGroups(tpl.includeWords)
            if (includeGroups.isEmpty()) continue

            val matchedGroups = includeGroups.filter { group ->
                group.all { token -> lowerText.contains(token.lowercase(Locale.KOREA)) }
            }
            if (matchedGroups.isEmpty()) continue

            val groupBestCount = matchedGroups.maxOf { it.size }
            val groupBestChars = matchedGroups
                .filter { it.size == groupBestCount }
                .maxOf { grp -> grp.sumOf { it.length } }

            if (
                groupBestCount > bestTokenCount ||
                (groupBestCount == bestTokenCount && groupBestChars > bestCharLength)
            ) {
                bestTemplate = tpl
                bestTokenCount = groupBestCount
                bestCharLength = groupBestChars
            }
        }
        return bestTemplate
    }

    fun findMatchingFixedExpense(fixedList: List<FixedExpenseItem>, text: String): FixedExpenseItem? {
        if (text.isBlank()) return null
        val lowerText = text.lowercase(Locale.KOREA)

        for (fe in fixedList) {
            val rawKw = fe.keyword.ifBlank { fe.title }
            val includeGroups = splitIncludeWordGroups(rawKw)
            if (includeGroups.isEmpty()) continue
            val anyGroupMatched = includeGroups.any { group ->
                group.all { token -> lowerText.contains(token.lowercase(Locale.KOREA)) }
            }
            if (anyGroupMatched) return fe
        }
        return null
    }

    private fun removeRangeFromText(
        source: String,
        startToken: String,
        endToken: String,
        includeStart: Boolean = true,
        includeEnd: Boolean = true
    ): String {
        val s = startToken.trim()
        val e = endToken.trim()
        if (s.isEmpty() && e.isEmpty()) return source

        if (s.isNotEmpty() && e.isNotEmpty()) {
            var current = source
            var searchFrom = 0
            var guard = 0
            while (guard < 50 && searchFrom < current.length) {
                guard++
                val sIdx = findMarkerIndex(current, s, searchFrom)
                if (sIdx < 0) break
                val eIdx = findMarkerIndex(current, e, sIdx + s.length)
                if (eIdx < 0) break

                val cutStart = if (includeStart) sIdx else sIdx + s.length
                val cutEnd = if (includeEnd) (eIdx + e.length).coerceAtMost(current.length) else eIdx

                if (cutEnd > cutStart) {
                    current = current.substring(0, cutStart) + "\n" + current.substring(cutEnd)
                    searchFrom = if (includeEnd) {
                        (cutStart + 1).coerceAtMost(current.length)
                    } else {
                        (cutStart + 1 + e.length).coerceAtMost(current.length)
                    }
                } else {
                    searchFrom = (eIdx + e.length).coerceAtMost(current.length)
                }
            }
            return current.replace(Regex("\\n\\s*\\n+"), "\n").trim()
        }

        if (s.isNotEmpty()) {
            val sIdx = findMarkerIndex(source, s, 0)
            if (sIdx < 0) return source
            val cutStart = if (includeStart) sIdx else sIdx + s.length
            return source.substring(0, cutStart).trim()
        }

        val eIdx = findMarkerIndex(source, e, 0)
        if (eIdx < 0) return source
        val cutEnd = if (includeEnd) (eIdx + e.length).coerceAtMost(source.length) else eIdx
        return source.substring(cutEnd).trim()
    }

    private fun removeExcludedLines(text: String, excludeWordsRaw: String): String {
        val tokens = splitTokens(excludeWordsRaw)
        if (tokens.isEmpty()) return text.trim()

        var current = text.trim()
        val lineWords = mutableListOf<String>()

        for (tok in tokens) {
            val parsedRange = parseRangeToken(tok)
            if (parsedRange != null) {
                current = removeRangeFromText(
                    current,
                    parsedRange.start,
                    parsedRange.end,
                    parsedRange.includeStart,
                    parsedRange.includeEnd
                )
            } else {
                lineWords.add(tok.lowercase(Locale.KOREA))
            }
        }

        if (lineWords.isNotEmpty() && current.isNotEmpty()) {
            val filtered = current.lineSequence()
                .filter { line ->
                    val lowerLine = line.lowercase(Locale.KOREA)
                    lineWords.none { word -> lowerLine.contains(word) }
                }
                .joinToString("\n")
                .trim()
            if (filtered.isNotEmpty()) {
                current = filtered
            }
        }

        return if (current.isNotEmpty()) current else text.trim()
    }

    private fun splitTokens(raw: String): List<String> {
        return raw.split(",", "\n")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
    }

    private fun extractTextField(
        source: String,
        mode: String,
        fixedOrSingle: String,
        startMarker: String,
        endMarker: String,
        fallback: String,
        fullSourceFallback: String = "",
        stripAmountsIfRange: Boolean = false
    ): String {
        val cleanMode = mode.trim().uppercase(Locale.KOREA)
        val rawExtracted = when (cleanMode) {
            "FIXED" -> fixedOrSingle.trim()
            "AFTER" -> {
                val anchor = startMarker.trim().ifEmpty { fixedOrSingle.trim() }
                if (anchor.isEmpty()) return fallback
                val extracted = sliceAfterRaw(source, anchor).ifEmpty {
                    if (fullSourceFallback.isNotEmpty()) sliceAfterRaw(fullSourceFallback, anchor) else ""
                }
                extracted.ifEmpty { fallback }
            }
            "BEFORE" -> {
                val anchor = endMarker.trim().ifEmpty { fixedOrSingle.trim() }
                if (anchor.isEmpty()) return fallback
                val extracted = sliceBeforeRaw(source, anchor).ifEmpty {
                    if (fullSourceFallback.isNotEmpty()) sliceBeforeRaw(fullSourceFallback, anchor) else ""
                }
                extracted.ifEmpty { fallback }
            }
            "BETWEEN" -> {
                val s = startMarker.trim()
                val e = endMarker.trim()
                val extracted = sliceBetweenRaw(source, s, e, includeStartMarker = false, includeEndMarker = false).ifEmpty {
                    if (fullSourceFallback.isNotEmpty()) sliceBetweenRaw(fullSourceFallback, s, e, includeStartMarker = false, includeEndMarker = false) else ""
                }
                extracted.ifEmpty { fallback }
            }
            "BETWEEN_INCLUDE_END", "BETWEEN_INCLUSIVE" -> {
                val s = startMarker.trim()
                val e = endMarker.trim()
                val extracted = sliceBetweenRaw(source, s, e, includeStartMarker = false, includeEndMarker = true).ifEmpty {
                    if (fullSourceFallback.isNotEmpty()) sliceBetweenRaw(fullSourceFallback, s, e, includeStartMarker = false, includeEndMarker = true) else ""
                }
                extracted.ifEmpty { fallback }
            }
            "BETWEEN_INCLUDE_START" -> {
                val s = startMarker.trim()
                val e = endMarker.trim()
                val extracted = sliceBetweenRaw(source, s, e, includeStartMarker = true, includeEndMarker = false).ifEmpty {
                    if (fullSourceFallback.isNotEmpty()) sliceBetweenRaw(fullSourceFallback, s, e, includeStartMarker = true, includeEndMarker = false) else ""
                }
                extracted.ifEmpty { fallback }
            }
            "BETWEEN_INCLUDE_BOTH" -> {
                val s = startMarker.trim()
                val e = endMarker.trim()
                val extracted = sliceBetweenRaw(source, s, e, includeStartMarker = true, includeEndMarker = true).ifEmpty {
                    if (fullSourceFallback.isNotEmpty()) sliceBetweenRaw(fullSourceFallback, s, e, includeStartMarker = true, includeEndMarker = true) else ""
                }
                extracted.ifEmpty { fallback }
            }
            else -> fallback
        }

        if (rawExtracted.isBlank()) return fallback
        return if (stripAmountsIfRange) {
            val stripped = stripAmountStrings(rawExtracted)
            stripped.ifEmpty { fallback }
        } else {
            rawExtracted
        }
    }

    private fun extractAmountField(
        source: String,
        mode: String,
        fixedOrMarker: String,
        startMarker: String,
        endMarker: String,
        fullSourceFallback: String
    ): Long {
        val cleanMode = mode.trim().uppercase(Locale.KOREA)
        return when (cleanMode) {
            "FIXED" -> parseDigitsToLong(fixedOrMarker)
            "LAST" -> extractLastNumber(source).let { if (it > 0L) it else extractLastNumber(fullSourceFallback) }
            "AFTER" -> {
                val anchor = startMarker.trim().ifEmpty { fixedOrMarker.trim() }
                val sliced = if (anchor.isNotEmpty()) {
                    sliceAfterRaw(source, anchor).ifEmpty { sliceAfterRaw(fullSourceFallback, anchor) }
                } else {
                    source
                }
                extractFirstNumber(sliced.ifEmpty { source })
            }
            "BEFORE" -> {
                val anchor = endMarker.trim().ifEmpty { fixedOrMarker.trim() }
                val sliced = if (anchor.isNotEmpty()) {
                    sliceBeforeRaw(source, anchor).ifEmpty { sliceBeforeRaw(fullSourceFallback, anchor) }
                } else {
                    source
                }
                extractLastNumber(sliced.ifEmpty { source })
            }
            "BETWEEN", "BETWEEN_INCLUDE_END", "BETWEEN_INCLUSIVE", "BETWEEN_INCLUDE_START", "BETWEEN_INCLUDE_BOTH" -> {
                val s = startMarker.trim()
                val e = endMarker.trim()
                val incStart = (cleanMode == "BETWEEN_INCLUDE_START" || cleanMode == "BETWEEN_INCLUDE_BOTH")
                val incEnd = (cleanMode == "BETWEEN_INCLUDE_END" || cleanMode == "BETWEEN_INCLUSIVE" || cleanMode == "BETWEEN_INCLUDE_BOTH")
                val sliced = sliceBetweenRaw(source, s, e, includeStartMarker = incStart, includeEndMarker = incEnd).ifEmpty {
                    if (fullSourceFallback.isNotEmpty()) sliceBetweenRaw(fullSourceFallback, s, e, includeStartMarker = incStart, includeEndMarker = incEnd) else ""
                }
                extractFirstNumber(sliced.ifEmpty { source })
            }
            else -> extractFirstNumber(source)
        }
    }

    private fun findMarkerIndex(source: String, marker: String, fromIndex: Int = 0): Int {
        if (marker.isEmpty() || fromIndex >= source.length) return -1
        val exact = source.indexOf(marker, fromIndex)
        if (exact >= 0) return exact
        return source.indexOf(marker, fromIndex, ignoreCase = true)
    }

    private fun sliceAfterRaw(source: String, start: String): String {
        val sIdx = findMarkerIndex(source, start, 0)
        if (sIdx < 0) return ""
        return source.substring(sIdx + start.length).trim()
    }

    private fun sliceBeforeRaw(source: String, end: String): String {
        val eIdx = findMarkerIndex(source, end, 0)
        if (eIdx < 0) return ""
        return source.substring(0, eIdx).trim()
    }

    private fun sliceBetweenRaw(
        source: String,
        start: String,
        end: String,
        includeStartMarker: Boolean = false,
        includeEndMarker: Boolean = false
    ): String {
        val sIdx = if (start.isNotEmpty()) findMarkerIndex(source, start, 0) else 0
        if (start.isNotEmpty() && sIdx < 0) return ""

        val contentStart = if (start.isNotEmpty()) {
            if (includeStartMarker) sIdx else sIdx + start.length
        } else {
            0
        }

        val searchFrom = if (start.isNotEmpty()) sIdx + start.length else 0
        val eIdx = if (end.isNotEmpty()) findMarkerIndex(source, end, searchFrom) else source.length
        if (end.isNotEmpty() && eIdx < 0) return ""

        val contentEnd = if (end.isNotEmpty()) {
            if (includeEndMarker) (eIdx + end.length).coerceAtMost(source.length) else eIdx
        } else {
            source.length
        }

        if (contentStart < 0 || contentEnd < contentStart || contentEnd > source.length) return ""
        return source.substring(contentStart, contentEnd).trim()
    }

    private fun parseDigitsToLong(raw: String): Long {
        val intPart = raw.substringBefore(".")
        val digits = intPart.replace(Regex("[^0-9]"), "")
        return digits.toLongOrNull() ?: 0L
    }

    private fun extractNumbersList(text: String): List<Long> {
        val out = mutableListOf<Long>()
        val matches = Regex("[0-9]{1,3}(?:,[0-9]{3})+|[0-9]+").findAll(text)
        for (m in matches) {
            val v = m.value.replace(",", "").toLongOrNull() ?: 0L
            if (v > 0L) out.add(v)
        }
        return out
    }

    private fun extractFirstNumber(text: String): Long {
        val currencyMatch = Regex("(?:₩|\\$|USD|JPY|EUR|GBP)?\\s*[0-9]{1,3}(?:,[0-9]{3})+(?:\\.[0-9]+)?\\s*(?:원|KRW|USD|JPY|EUR|GBP)?").find(text)
        if (currencyMatch != null) {
            val v = extractNumbersList(currencyMatch.value).firstOrNull()
            if (v != null && v > 0L) return v
        }
        return extractNumbersList(text).firstOrNull() ?: 0L
    }

    private fun extractLastNumber(text: String): Long {
        val currencyMatches = Regex("(?:₩|\\$|USD|JPY|EUR|GBP)?\\s*[0-9]{1,3}(?:,[0-9]{3})+(?:\\.[0-9]+)?\\s*(?:원|KRW|USD|JPY|EUR|GBP)?").findAll(text).toList()
        for (m in currencyMatches.asReversed()) {
            val v = extractNumbersList(m.value).lastOrNull()
            if (v != null && v > 0L) return v
        }
        return extractNumbersList(text).lastOrNull() ?: 0L
    }
}
