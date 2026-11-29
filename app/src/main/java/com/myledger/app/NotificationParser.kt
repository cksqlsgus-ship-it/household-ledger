package com.myledger.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.NumberFormat
import java.util.Locale

enum class FilterDecision {
    PASS,
    IGNORE,
    UNMATCHED
}

data class ParsedEntry(
    val shouldSave: Boolean,
    val type: String,
    val category: String,
    val merchant: String,
    val fromAccount: String,
    val toAccount: String,
    val balanceInfo: String,
    val itemSummary: String,
    val totalQuantity: String,
    val amount: Long,
    val cleanRawText: String,
    val itemsJson: String = "[]"
)

data class TemplatePreviewResult(
    val cleanedText: String,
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
        "이체/계좌이동",
        "고정 지출",
        "기타"
    )

    fun evaluateFilterDecision(context: Context, text: String): FilterDecision {
        val lower = text.lowercase(Locale.KOREA)
        if (lower.isBlank()) return FilterDecision.IGNORE

        val rules = LedgerStorage.getAutoRules(context)

        for (rule in rules) {
            val ignoreTokens = splitTokens(rule.ignoreKeywords).map { it.lowercase(Locale.KOREA) }
            if (ignoreTokens.any { lower.contains(it) }) {
                return FilterDecision.IGNORE
            }

            if (rule.action == "ignore" || rule.action == "delete") {
                val delTokens = splitTokens(rule.keyword).map { it.lowercase(Locale.KOREA) }
                if (delTokens.any { lower.contains(it) }) {
                    return FilterDecision.IGNORE
                }
            }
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

        val hasPassOrClassifyMatch = rules.any { rule ->
            if (rule.action != "pass" && rule.action != "transfer" && rule.action != "category") {
                return@any false
            }
            val passTokens = splitTokens(rule.keyword).map { it.lowercase(Locale.KOREA) }
            passTokens.any { lower.contains(it) }
        }

        if (hasPassOrClassifyMatch) {
            return FilterDecision.PASS
        }

        return FilterDecision.UNMATCHED
    }

    fun parse(context: Context, title: String, text: String): ParsedEntry {
        val rawCombined = listOf(title.trim(), text.trim())
            .filter { it.isNotEmpty() }
            .joinToString("\n")
            .trim()

        val templates = LedgerStorage.getParserTemplates(context)
        val matchedTemplate = findMatchingTemplate(templates, rawCombined)

        val cleanedText = removeExcludedLines(rawCombined, matchedTemplate?.excludeWords.orEmpty())
        val fallbackMerchant = title.trim().ifEmpty {
            cleanedText.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: "기타 내역"
        }

        val rules = LedgerStorage.getAutoRules(context)
        val decision = evaluateFilterDecision(context, rawCombined)

        if (decision == FilterDecision.IGNORE) {
            return ParsedEntry(
                shouldSave = false,
                type = "exp",
                category = "기타",
                merchant = fallbackMerchant,
                fromAccount = "",
                toAccount = "",
                balanceInfo = "",
                itemSummary = "",
                totalQuantity = "",
                amount = 0L,
                cleanRawText = cleanedText
            )
        }

        val classifyRule = findMatchingClassifyRule(rules, rawCombined, cleanedText)

        if (matchedTemplate != null) {
            val exec = executeTemplatePipeline(
                context = context,
                template = matchedTemplate,
                rawCombined = rawCombined,
                cleanedText = cleanedText,
                fallbackMerchant = fallbackMerchant,
                classifyRule = classifyRule
            )
            return exec.parsed
        }

        val amount = extractFirstNumber(cleanedText)
        val (resolvedType, resolvedCategory) = applyRuleOverride("exp", "기타", classifyRule)

        return ParsedEntry(
            shouldSave = (decision == FilterDecision.PASS && amount > 0L),
            type = resolvedType,
            category = resolvedCategory,
            merchant = fallbackMerchant,
            fromAccount = "",
            toAccount = "",
            balanceInfo = "",
            itemSummary = "",
            totalQuantity = "",
            amount = amount,
            cleanRawText = cleanedText
        )
    }

    fun previewTemplate(context: Context, template: ParserTemplate, sampleText: String): TemplatePreviewResult {
        val rawCombined = sampleText.trim()
        if (rawCombined.isEmpty()) {
            return TemplatePreviewResult(
                cleanedText = "",
                remainingTextAfterItems = "",
                parsed = ParsedEntry(
                    shouldSave = false,
                    type = when (template.actionType) {
                        "inc" -> "inc"
                        "trn" -> "trn"
                        else -> "exp"
                    },
                    category = template.category.ifBlank { "기타" },
                    merchant = "",
                    fromAccount = "",
                    toAccount = "",
                    balanceInfo = "",
                    itemSummary = "",
                    totalQuantity = "",
                    amount = 0L,
                    cleanRawText = "",
                    itemsJson = "[]"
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
            fallbackMerchant = fallbackMerchant,
            classifyRule = classifyRule
        )
    }

    private fun executeTemplatePipeline(
        context: Context,
        template: ParserTemplate,
        rawCombined: String,
        cleanedText: String,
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
            "이체/계좌이동"
        } else {
            template.category.ifBlank { "기타" }
        }
        val (resolvedType, resolvedCategory) = applyRuleOverride(baseType, baseCategory, classifyRule)

        if (template.actionType == "delete") {
            return TemplatePreviewResult(
                cleanedText = cleanedText,
                remainingTextAfterItems = cleanedText,
                parsed = ParsedEntry(
                    shouldSave = false,
                    type = resolvedType,
                    category = resolvedCategory,
                    merchant = fallbackMerchant,
                    fromAccount = "",
                    toAccount = "",
                    balanceInfo = "",
                    itemSummary = "",
                    totalQuantity = "",
                    amount = 0L,
                    cleanRawText = cleanedText,
                    itemsJson = "[]"
                )
            )
        }

        var workingText = cleanedText
        var itemsArr = JSONArray()
        var itemSummary = ""
        var totalQuantity = ""
        var merchant = fallbackMerchant
        var fromAccount = ""
        var toAccount = ""
        var amount = 0L

        val defaultOrder = listOf("ITEMS", "AMOUNT", "FROM_ACCOUNT", "TO_ACCOUNT", "MERCHANT", "QUANTITY")
        val orderedSteps = template.extractionOrder
            .split(",", "\n", "|")
            .map { it.trim().uppercase(Locale.KOREA) }
            .filter { it.isNotEmpty() }
            .distinct()
            .let { custom ->
                val merged = custom.toMutableList()
                for (d in defaultOrder) {
                    if (!merged.contains(d)) merged.add(d)
                }
                merged
            }

        val nf = NumberFormat.getNumberInstance(Locale.KOREA)

        for (step in orderedSteps) {
            when (step) {
                "ITEMS" -> {
                    if (template.multiItemEnabled) {
                        val extracted = extractMultiItems(
                            source = workingText,
                            blockEndMarker = template.multiItemBlockEnd.trim(),
                            defaultCategory = resolvedCategory
                        )
                        itemsArr = extracted.itemsArray
                        if (itemsArr.length() > 0) {
                            val lines = mutableListOf<String>()
                            var qtySum = 0
                            for (idx in 0 until itemsArr.length()) {
                                val itObj = itemsArr.optJSONObject(idx) ?: continue
                                val iName = itObj.optString("name", "")
                                val iQty = itObj.optInt("qty", 1).coerceAtLeast(1)
                                val iAmt = itObj.optLong("amount", 0L)
                                val iCat = itObj.optString("category", resolvedCategory)
                                qtySum += iQty
                                lines.add("• [$iCat]$iName (${iQty}개) : ${nf.format(iAmt)}원")
                            }
                            itemSummary = lines.joinToString("\n")
                            if (totalQuantity.isBlank() && qtySum > 0) {
                                totalQuantity = "${qtySum}개"
                            }
                        }
                        if (template.excludeExtractedItems && extracted.consumedFragments.isNotEmpty()) {
                            workingText = removeFragments(workingText, extracted.consumedFragments)
                        }
                    } else {
                        val singleItem = extractTextField(
                            source = workingText,
                            mode = template.itemMode,
                            fixedOrSingle = template.itemValue,
                            startMarker = template.itemStart,
                            endMarker = template.itemEnd,
                            fallback = ""
                        )
                        if (singleItem.isNotBlank()) {
                            itemSummary = singleItem
                            val singleAmt = extractFirstNumber(singleItem)
                            itemsArr = JSONArray().apply {
                                put(
                                    JSONObject().apply {
                                        put("name", singleItem)
                                        put("qty", 1)
                                        put("amount", singleAmt)
                                        put("category", resolvedCategory)
                                    }
                                )
                            }
                            if (template.excludeExtractedItems) {
                                workingText = removeFragments(workingText, listOf(singleItem))
                            }
                        }
                    }
                }
                "AMOUNT" -> {
                    amount = extractAmountField(
                        source = workingText,
                        mode = template.amountMode,
                        fixedOrMarker = template.amountValue,
                        startMarker = template.amountStart,
                        endMarker = template.amountEnd
                    )
                }
                "FROM_ACCOUNT" -> {
                    fromAccount = extractTextField(
                        source = workingText,
                        mode = template.fromAccountMode,
                        fixedOrSingle = template.fromAccountValue,
                        startMarker = template.fromAccountStart,
                        endMarker = template.fromAccountEnd,
                        fallback = ""
                    )
                }
                "TO_ACCOUNT" -> {
                    toAccount = extractTextField(
                        source = workingText,
                        mode = template.toAccountMode,
                        fixedOrSingle = template.toAccountValue,
                        startMarker = template.toAccountStart,
                        endMarker = template.toAccountEnd,
                        fallback = ""
                    )
                }
                "MERCHANT" -> {
                    merchant = extractTextField(
                        source = workingText,
                        mode = template.merchantMode,
                        fixedOrSingle = template.merchantValue,
                        startMarker = template.merchantStart,
                        endMarker = template.merchantEnd,
                        fallback = fallbackMerchant
                    ).ifBlank { fallbackMerchant }
                }
                "QUANTITY" -> {
                    val q = extractTextField(
                        source = workingText,
                        mode = template.quantityMode,
                        fixedOrSingle = template.quantityValue,
                        startMarker = template.quantityStart,
                        endMarker = template.quantityEnd,
                        fallback = ""
                    )
                    if (q.isNotBlank()) {
                        totalQuantity = q
                    }
                }
            }
        }

        if (amount <= 0L && itemsArr.length() > 0) {
            var sum = 0L
            for (idx in 0 until itemsArr.length()) {
                sum += itemsArr.optJSONObject(idx)?.optLong("amount", 0L) ?: 0L
            }
            amount = sum
        }

        if (totalQuantity.isBlank() && itemsArr.length() > 0) {
            totalQuantity = "${itemsArr.length()}개"
        }

        val ignCheck = evaluateFilterDecision(context, rawCombined)
        val canSave = (ignCheck != FilterDecision.IGNORE) && amount > 0L

        return TemplatePreviewResult(
            cleanedText = cleanedText,
            remainingTextAfterItems = workingText,
            parsed = ParsedEntry(
                shouldSave = canSave,
                type = resolvedType,
                category = resolvedCategory,
                merchant = merchant,
                fromAccount = fromAccount,
                toAccount = toAccount,
                balanceInfo = "",
                itemSummary = itemSummary,
                totalQuantity = totalQuantity,
                amount = amount,
                cleanRawText = cleanedText,
                itemsJson = itemsArr.toString()
            )
        )
    }

    private data class MultiItemResult(
        val itemsArray: JSONArray,
        val consumedFragments: List<String>
    )

    private fun extractMultiItems(
        source: String,
        blockEndMarker: String,
        defaultCategory: String
    ): MultiItemResult {
        val itemsArr = JSONArray()
        val fragments = mutableListOf<String>()
        val lines = source.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.isEmpty()) return MultiItemResult(itemsArr, fragments)

        val blocks = mutableListOf<List<String>>()
        val currentBlock = mutableListOf<String>()

        for (line in lines) {
            if (line == "결제 정보" || line == "상품 가격" || line.startsWith("할인금액") || line.startsWith("배송비")) {
                if (currentBlock.isNotEmpty()) {
                    blocks.add(currentBlock.toList())
                    currentBlock.clear()
                }
                break
            }
            currentBlock.add(line)
            if (blockEndMarker.isNotBlank() && line.contains(blockEndMarker, ignoreCase = true)) {
                blocks.add(currentBlock.toList())
                currentBlock.clear()
            }
        }
        if (currentBlock.isNotEmpty()) {
            blocks.add(currentBlock.toList())
        }

        for (blk in blocks) {
            val moneyLines = blk.filter { extractFirstNumber(it) > 0L && (it.contains("원") || it.matches(Regex("^[0-9,]+$"))) }
            if (moneyLines.isEmpty()) continue

            val amt = extractFirstNumber(moneyLines.last())
            if (amt <= 0L) continue

            val qtyLine = blk.firstOrNull { it.matches(Regex("^[0-9]{1,3}$")) }
            val qty = qtyLine?.toIntOrNull()?.coerceAtLeast(1) ?: 1

            val nameCandidates = blk.filter { l ->
                l != qtyLine &&
                    !moneyLines.contains(l) &&
                    !l.endsWith("(주)") &&
                    !listOf("쿠팡가", "수량", "구매금액", "판매자").contains(l)
            }
            val itemName = nameCandidates.firstOrNull() ?: continue

            itemsArr.put(
                JSONObject().apply {
                    put("name", itemName)
                    put("qty", qty)
                    put("amount", amt)
                    put("category", defaultCategory)
                }
            )
            fragments.add(blk.joinToString("\n"))
            fragments.add(itemName)
        }

        return MultiItemResult(itemsArr, fragments)
    }

    private fun removeFragments(source: String, fragments: List<String>): String {
        var result = source
        for (frag in fragments) {
            if (frag.isNotBlank()) {
                result = result.replace(frag, " ")
            }
        }
        return result.replace(Regex("[ \\t]+"), " ")
            .replace(Regex("\\n\\s*\\n+"), "\n")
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
            val tokens = splitTokens(rule.keyword).map { it.lowercase(Locale.KOREA) }
            if (tokens.any { hay.contains(it) }) {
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
        rule ?: return baseType to baseCategory
        return when (rule.action) {
            "transfer" -> "trn" to "이체/계좌이동"
            "category" -> baseType to rule.category.ifBlank { baseCategory }
            else -> baseType to baseCategory
        }
    }

    private fun findMatchingTemplate(templates: List<ParserTemplate>, text: String): ParserTemplate? {
        if (text.isBlank()) return null
        val lowerText = text.lowercase(Locale.KOREA)

        for (tpl in templates) {
            val includes = splitTokens(tpl.includeWords)
            if (includes.isEmpty()) continue
            val allIncluded = includes.all { token -> lowerText.contains(token.lowercase(Locale.KOREA)) }
            if (!allIncluded) continue

            val excludes = splitTokens(tpl.excludeWords)
            val hasExcluded = excludes.any { token -> lowerText.contains(token.lowercase(Locale.KOREA)) }
            if (hasExcluded) continue

            return tpl
        }
        return null
    }

    private fun removeExcludedLines(text: String, excludeWordsRaw: String): String {
        val excludes = splitTokens(excludeWordsRaw).map { it.lowercase(Locale.KOREA) }
        if (excludes.isEmpty()) return text.trim()

        val filtered = text.lineSequence()
            .filter { line ->
                val lowerLine = line.lowercase(Locale.KOREA)
                excludes.none { token -> lowerLine.contains(token) }
            }
            .joinToString("\n")
            .trim()

        return if (filtered.isNotEmpty()) filtered else text.trim()
    }

    private fun splitTokens(raw: String): List<String> {
        return raw.split(",", "\n", "|")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
    }

    private fun extractTextField(
        source: String,
        mode: String,
        fixedOrSingle: String,
        startMarker: String,
        endMarker: String,
        fallback: String
    ): String {
        val cleanMode = mode.trim().uppercase(Locale.KOREA)
        return when (cleanMode) {
            "FIXED" -> fixedOrSingle.trim()
            "AFTER" -> {
                val anchor = startMarker.trim().ifEmpty { fixedOrSingle.trim() }
                if (anchor.isEmpty()) return fallback
                val extracted = sliceAfter(source, anchor)
                extracted.ifEmpty { fallback }
            }
            "BEFORE" -> {
                val anchor = endMarker.trim().ifEmpty { fixedOrSingle.trim() }
                if (anchor.isEmpty()) return fallback
                val extracted = sliceBefore(source, anchor)
                extracted.ifEmpty { fallback }
            }
            "BETWEEN" -> {
                val s = startMarker.trim()
                val e = endMarker.trim()
                val extracted = sliceBetween(source, s, e)
                extracted.ifEmpty { fallback }
            }
            else -> fallback
        }
    }

    private fun extractAmountField(
        source: String,
        mode: String,
        fixedOrMarker: String,
        startMarker: String,
        endMarker: String
    ): Long {
        val cleanMode = mode.trim().uppercase(Locale.KOREA)
        return when (cleanMode) {
            "FIXED" -> parseDigitsToLong(fixedOrMarker)
            "LAST" -> extractLastNumber(source)
            "AFTER" -> {
                val anchor = startMarker.trim().ifEmpty { fixedOrMarker.trim() }
                val sliced = if (anchor.isNotEmpty()) sliceAfter(source, anchor) else source
                extractFirstNumber(sliced.ifEmpty { source })
            }
            "BEFORE" -> {
                val anchor = endMarker.trim().ifEmpty { fixedOrMarker.trim() }
                val sliced = if (anchor.isNotEmpty()) sliceBefore(source, anchor) else source
                extractLastNumber(sliced.ifEmpty { source })
            }
            "BETWEEN" -> {
                val sliced = sliceBetween(source, startMarker.trim(), endMarker.trim())
                extractFirstNumber(sliced.ifEmpty { source })
            }
            else -> extractFirstNumber(source)
        }
    }

    private fun sliceAfter(source: String, start: String): String {
        val idx = source.indexOf(start)
        if (idx < 0) return ""
        return source.substring(idx + start.length)
            .substringBefore("\n")
            .trim()
    }

    private fun sliceBefore(source: String, end: String): String {
        val idx = source.indexOf(end)
        if (idx < 0) return ""
        return source.substring(0, idx)
            .substringAfterLast("\n")
            .trim()
    }

    private fun sliceBetween(source: String, start: String, end: String): String {
        val afterStart = if (start.isNotEmpty()) {
            val sIdx = source.indexOf(start)
            if (sIdx < 0) return ""
            source.substring(sIdx + start.length)
        } else {
            source
        }

        val beforeEnd = if (end.isNotEmpty()) {
            val eIdx = afterStart.indexOf(end)
            if (eIdx < 0) afterStart else afterStart.substring(0, eIdx)
        } else {
            afterStart
        }

        return beforeEnd.substringBefore("\n").trim()
    }

    private fun parseDigitsToLong(raw: String): Long {
        val intPart = raw.substringBefore(".")
        val digits = intPart.replace(Regex("[^0-9]"), "")
        return digits.toLongOrNull() ?: 0L
    }

    private fun extractFirstNumber(text: String): Long {
        val currencyMatches = Regex(
            "(?i)(?:₩|\\$\vert{}USD\vert{}JPY\vert{}EUR\vert{}GBP)?\\s*([0-9]{1,3}(?:,[0-9]{3})+\vert{}[0-9]+)(?:\\.[0-9]+)?\\s*(?:원\vert{}KRW\vert{}USD\vert{}JPY\vert{}EUR\vert{}GBP)\vert{}(?:₩\vert{}\\$|USD|JPY|EUR|GBP)\\s*([0-9]{1,3}(?:,[0-9]{3})+|[0-9]+)(?:\\.[0-9]+)?"
        ).findAll(text)

        for (m in currencyMatches) {
            val rawNum = (m.groups[1]?.value ?: m.groups[2]?.value ?: "").replace(",", "")
            val valLong = rawNum.toLongOrNull() ?: 0L
            if (valLong > 0L) return valLong
        }

        val commaMatches = Regex("([0-9]{1,3}(?:,[0-9]{3})+)(?:\\.[0-9]+)?").findAll(text)
        for (m in commaMatches) {
            val valLong = (m.groups[1]?.value ?: "").replace(",", "").toLongOrNull() ?: 0L
            if (valLong > 0L) return valLong
        }

        val plainMatches = Regex("([0-9]+)(?:\\.[0-9]+)?").findAll(text)
        for (m in plainMatches) {
            val valLong = (m.groups[1]?.value ?: "").toLongOrNull() ?: 0L
            if (valLong > 0L) return valLong
        }
        return 0L
    }

    private fun extractLastNumber(text: String): Long {
        val currencyMatches = Regex(
            "(?i)(?:₩|\\$\vert{}USD\vert{}JPY\vert{}EUR\vert{}GBP)?\\s*([0-9]{1,3}(?:,[0-9]{3})+\vert{}[0-9]+)(?:\\.[0-9]+)?\\s*(?:원\vert{}KRW\vert{}USD\vert{}JPY\vert{}EUR\vert{}GBP)\vert{}(?:₩\vert{}\\$|USD|JPY|EUR|GBP)\\s*([0-9]{1,3}(?:,[0-9]{3})+|[0-9]+)(?:\\.[0-9]+)?"
        ).findAll(text).toList()

        for (m in currencyMatches.asReversed()) {
            val rawNum = (m.groups[1]?.value ?: m.groups[2]?.value ?: "").replace(",", "")
            val valLong = rawNum.toLongOrNull() ?: 0L
            if (valLong > 0L) return valLong
        }

        val commaMatches = Regex("([0-9]{1,3}(?:,[0-9]{3})+)(?:\\.[0-9]+)?").findAll(text).toList()
        for (m in commaMatches.asReversed()) {
            val valLong = (m.groups[1]?.value ?: "").replace(",", "").toLongOrNull() ?: 0L
            if (valLong > 0L) return valLong
        }

        val plainMatches = Regex("([0-9]+)(?:\\.[0-9]+)?").findAll(text).toList()
        for (m in plainMatches.asReversed()) {
            val valLong = (m.groups[1]?.value ?: "").toLongOrNull() ?: 0L
            if (valLong > 0L) return valLong
        }
        return 0L
    }
}
