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
    val itemsJson: String = "[]",
    val parsedTimestamp: Long? = null,
    val parsedDateLabel: String = ""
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

    val DEFAULT_EXTRACTION_ORDER = listOf(
        "ITEMS",
        "ITEM_QUANTITY",
        "ITEM_AMOUNT",
        "AMOUNT",
        "QUANTITY",
        "TIME",
        "MERCHANT",
        "FROM_ACCOUNT",
        "TO_ACCOUNT"
    )

    private data class ItemCandidate(
        val name: String,
        val startIndex: Int,
        val endIndex: Int,
        val rawFragment: String,
        var qty: Int,
        var amount: Long,
        val category: String
    )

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

    fun evaluateFilterDecision(context: Context, text: String): FilterDecision {
        val lower = text.lowercase(Locale.KOREA)
        if (lower.isBlank()) return FilterDecision.IGNORE

        val rules = LedgerStorage.getAutoRules(context)

        for (rule in rules) {
            val includeTokens = splitTokens(rule.keyword).map { it.lowercase(Locale.KOREA) }
            val ignoreTokens = splitTokens(rule.ignoreKeywords).map { it.lowercase(Locale.KOREA) }

            val includeMatched = includeTokens.isNotEmpty() && includeTokens.all { lower.contains(it) }
            val ignoreMatched = ignoreTokens.isNotEmpty() && ignoreTokens.all { lower.contains(it) }

            val isIgnoreAction = (rule.action == "ignore" || rule.action == "delete")

            if (isIgnoreAction) {
                if (ignoreMatched) {
                    return FilterDecision.IGNORE
                }
                if (includeMatched && ignoreTokens.isEmpty()) {
                    return FilterDecision.IGNORE
                }
            } else {
                if (includeMatched) {
                    return FilterDecision.PASS
                }
                if (ignoreMatched) {
                    return FilterDecision.IGNORE
                }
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
            if (y != null && m in 1..12 && d in 1..31) {
                year = y
                month = m!! - 1
                day = d!!
                hasDate = true
            }
        } else {
            val mdMatch = Regex("([0-9]{1,2})\\s*[/월.-]\\s*([0-9]{1,2})\\s*일?").find(snippet)
            if (mdMatch != null) {
                val m = mdMatch.groups[1]?.value?.toIntOrNull()
                val d = mdMatch.groups[2]?.value?.toIntOrNull()
                if (m in 1..12 && d in 1..31) {
                    month = m!! - 1
                    day = d!!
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

    private fun resolveItemQuantityInWindow(
        template: ParserTemplate,
        itemText: String,
        windowSource: String,
        fullSourceFallback: String,
        fallbackQty: Int
    ): Int {
        val mode = template.itemQuantityMode.trim().uppercase(Locale.KOREA)
        if (mode == "AUTO" || mode.isBlank()) {
            return fallbackQty.coerceAtLeast(1)
        }
        val extracted = extractTextField(
            source = windowSource,
            mode = mode,
            fixedOrSingle = template.itemQuantityValue,
            startMarker = template.itemQuantityStart,
            endMarker = template.itemQuantityEnd,
            fallback = "",
            fullSourceFallback = fullSourceFallback,
            stripAmountsIfRange = false
        ).trim()

        val parsed = if (extracted.isNotEmpty()) {
            extractIntegerValue(extracted)
        } else {
            extractQuantityFromText(itemText)
        }
        return if (parsed in 1..999) parsed else fallbackQty.coerceAtLeast(1)
    }

    private fun resolveItemPriceInWindow(
        template: ParserTemplate,
        windowSource: String,
        fullSourceFallback: String,
        fallbackAmount: Long
    ): Long {
        val mode = template.itemAmountMode.trim().uppercase(Locale.KOREA)
        if (mode == "AUTO" || mode.isBlank()) {
            return fallbackAmount
        }
        val extracted = extractAmountField(
            source = windowSource,
            mode = mode,
            fixedOrMarker = template.itemAmountValue,
            startMarker = template.itemAmountStart,
            endMarker = template.itemAmountEnd,
            fullSourceFallback = fullSourceFallback
        )
        return if (extracted > 0L) extracted else fallbackAmount
    }

    private fun extractRepeatedCustomItems(
        source: String,
        template: ParserTemplate,
        defaultCategory: String
    ): List<ItemCandidate> {
        val mode = template.itemMode.trim().uppercase(Locale.KOREA)
        val blockEnd = template.multiItemBlockEnd.trim()
        val effectiveSource = if (blockEnd.isNotEmpty()) {
            val endIdx = findMarkerIndex(source, blockEnd, 0)
            if (endIdx > 0) source.substring(0, endIdx) else source
        } else {
            source
        }

        val results = mutableListOf<ItemCandidate>()
        if (effectiveSource.isBlank()) return results

        if (mode == "FIXED") {
            val fixedName = template.itemValue.trim()
            if (fixedName.isNotEmpty()) {
                val qty = extractQuantityFromText(fixedName).coerceAtLeast(1)
                val amt = extractFirstNumber(effectiveSource)
                results.add(ItemCandidate(fixedName, 0, effectiveSource.length, fixedName, qty, amt, defaultCategory))
            }
            return results
        }

        if (mode == "BETWEEN" || mode == "BETWEEN_INCLUDE_START" || mode == "BETWEEN_INCLUDE_END" || mode == "BETWEEN_INCLUSIVE") {
            val s = template.itemStart.trim()
            val e = template.itemEnd.trim()
            if (s.isEmpty() && e.isEmpty()) return results

            val incStart = (mode == "BETWEEN_INCLUDE_START")
            val incEnd = (mode == "BETWEEN_INCLUDE_END" || mode == "BETWEEN_INCLUSIVE")

            var cursor = 0
            var guard = 0
            while (cursor < effectiveSource.length && guard < 200) {
                guard++
                val sIdx = if (s.isNotEmpty()) findMarkerIndex(effectiveSource, s, cursor) else cursor
                if (sIdx < 0) break

                val searchEndFrom = if (s.isNotEmpty()) sIdx + s.length else cursor
                val eIdx = if (e.isNotEmpty()) findMarkerIndex(effectiveSource, e, searchEndFrom) else effectiveSource.length
                if (eIdx < 0) break

                val contentStart = if (s.isNotEmpty()) {
                    if (incStart) sIdx else sIdx + s.length
                } else {
                    cursor
                }
                val contentEnd = if (e.isNotEmpty()) {
                    if (incEnd) (eIdx + e.length).coerceAtMost(effectiveSource.length) else eIdx
                } else {
                    effectiveSource.length
                }

                if (contentEnd > contentStart) {
                    val rawChunk = effectiveSource.substring(contentStart, contentEnd).trim()
                    if (rawChunk.isNotEmpty()) {
                        val qty = extractQuantityFromText(rawChunk).coerceAtLeast(1)
                        val amt = extractFirstNumber(rawChunk)
                        results.add(
                            ItemCandidate(
                                name = rawChunk,
                                startIndex = contentStart,
                                endIndex = contentEnd,
                                rawFragment = rawChunk,
                                qty = qty,
                                amount = amt,
                                category = defaultCategory
                            )
                        )
                    }
                }

                val nextCursor = if (e.isNotEmpty()) {
                    (eIdx + e.length).coerceAtLeast(contentStart + 1)
                } else {
                    contentEnd.coerceAtLeast(contentStart + 1)
                }
                if (nextCursor <= cursor) break
                cursor = nextCursor
            }
            return results
        }

        if (mode == "AFTER") {
            val anchor = template.itemStart.trim().ifEmpty { template.itemValue.trim() }
            if (anchor.isEmpty()) return results

            val positions = mutableListOf<Int>()
            var pos = 0
            while (pos < effectiveSource.length) {
                val found = findMarkerIndex(effectiveSource, anchor, pos)
                if (found < 0) break
                positions.add(found)
                pos = (found + anchor.length).coerceAtLeast(pos + 1)
            }

            for (i in positions.indices) {
                val startPos = positions[i] + anchor.length
                val endPos = if (i + 1 < positions.size) positions[i + 1] else effectiveSource.length
                if (endPos > startPos) {
                    val segment = effectiveSource.substring(startPos, endPos).trim()
                    val firstLine = segment.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
                    if (firstLine.isNotEmpty()) {
                        val qty = extractQuantityFromText(segment).coerceAtLeast(1)
                        val amt = extractFirstNumber(segment)
                        results.add(
                            ItemCandidate(
                                name = firstLine,
                                startIndex = startPos,
                                endIndex = endPos,
                                rawFragment = firstLine,
                                qty = qty,
                                amount = amt,
                                category = defaultCategory
                            )
                        )
                    }
                }
            }
            return results
        }

        if (mode == "BEFORE") {
            val anchor = template.itemEnd.trim().ifEmpty { template.itemValue.trim() }
            if (anchor.isEmpty()) return results

            var prevEnd = 0
            var pos = 0
            while (pos < effectiveSource.length) {
                val found = findMarkerIndex(effectiveSource, anchor, pos)
                if (found < 0) break
                if (found > prevEnd) {
                    val segment = effectiveSource.substring(prevEnd, found).trim()
                    val lastLine = segment.lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() }.orEmpty()
                    if (lastLine.isNotEmpty()) {
                        val qty = extractQuantityFromText(segment).coerceAtLeast(1)
                        val amt = extractLastNumber(segment)
                        results.add(
                            ItemCandidate(
                                name = lastLine,
                                startIndex = prevEnd,
                                endIndex = found,
                                rawFragment = lastLine,
                                qty = qty,
                                amount = amt,
                                category = defaultCategory
                            )
                        )
                    }
                }
                prevEnd = (found + anchor.length).coerceAtLeast(prevEnd + 1)
                pos = prevEnd
            }
            return results
        }

        return results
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

        var workingText = if (template.itemExcludeWords.isNotBlank()) {
            removeExcludedLines(cleanedText, template.itemExcludeWords)
        } else {
            cleanedText
        }
        val classificationSource = workingText

        val itemCandidates = mutableListOf<ItemCandidate>()
        val consumedItemFragments = mutableListOf<String>()
        var itemsExtracted = false
        var itemQtyApplied = false
        var itemAmtApplied = false

        var merchant = ""
        var fromAccount = ""
        var toAccount = ""
        var amount = 0L
        var totalQuantity = ""
        var customTs: Long? = null
        var customDateLabel = ""
        var timeStepExecuted = false

        val orderedSteps = template.extractionOrder
            .split(",", "\n", "|")
            .map { it.trim().uppercase(Locale.KOREA) }
            .filter { it.isNotEmpty() }
            .distinct()
            .let { custom ->
                val merged = custom.toMutableList()
                for (d in DEFAULT_EXTRACTION_ORDER) {
                    if (!merged.contains(d)) merged.add(d)
                }
                merged
            }

        fun ensureItemsExtracted() {
            if (itemsExtracted) return
            itemsExtracted = true
            val mUpper = template.itemMode.trim().uppercase(Locale.KOREA)
            if (mUpper != "AUTO" && mUpper.isNotBlank()) {
                val repeated = extractRepeatedCustomItems(workingText, template, resolvedCategory)
                itemCandidates.addAll(repeated)
                for (c in repeated) {
                    if (c.rawFragment.isNotBlank()) consumedItemFragments.add(c.rawFragment)
                }
            } else {
                val extracted = extractMultiItemsWithPositions(
                    source = workingText,
                    blockEndMarker = template.multiItemBlockEnd.trim(),
                    defaultCategory = resolvedCategory
                )
                itemCandidates.addAll(extracted.candidates)
                consumedItemFragments.addAll(extracted.consumedFragments)
            }
        }

        fun applyItemQuantities() {
            if (itemQtyApplied) return
            ensureItemsExtracted()
            itemQtyApplied = true
            if (itemCandidates.isEmpty()) return

            val qMode = template.itemQuantityMode.trim().uppercase(Locale.KOREA)
            if (qMode == "AUTO" || qMode.isBlank()) return

            for (i in itemCandidates.indices) {
                val cand = itemCandidates[i]
                val winStart = if (i == 0) 0 else cand.startIndex
                val winEnd = if (i + 1 < itemCandidates.size) itemCandidates[i + 1].startIndex else workingText.length
                val windowText = if (winEnd > winStart && winStart >= 0 && winEnd <= workingText.length) {
                    workingText.substring(winStart, winEnd)
                } else {
                    workingText
                }
                cand.qty = resolveItemQuantityInWindow(
                    template = template,
                    itemText = cand.name,
                    windowSource = windowText,
                    fullSourceFallback = classificationSource,
                    fallbackQty = cand.qty
                )
            }
        }

        fun applyItemAmounts() {
            if (itemAmtApplied) return
            ensureItemsExtracted()
            itemAmtApplied = true
            if (itemCandidates.isEmpty()) return

            val aMode = template.itemAmountMode.trim().uppercase(Locale.KOREA)
            if (aMode == "AUTO" || aMode.isBlank()) return

            for (i in itemCandidates.indices) {
                val cand = itemCandidates[i]
                val winStart = cand.startIndex.coerceAtLeast(0)
                val winEnd = if (i + 1 < itemCandidates.size) itemCandidates[i + 1].startIndex else workingText.length
                val windowText = if (winEnd > winStart && winEnd <= workingText.length) {
                    workingText.substring(winStart, winEnd)
                } else {
                    workingText
                }
                cand.amount = resolveItemPriceInWindow(
                    template = template,
                    windowSource = windowText,
                    fullSourceFallback = classificationSource,
                    fallbackAmount = cand.amount
                )
            }
        }

        for (step in orderedSteps) {
            when (step) {
                "ITEMS" -> {
                    ensureItemsExtracted()
                }
                "ITEM_QUANTITY" -> {
                    applyItemQuantities()
                }
                "ITEM_AMOUNT" -> {
                    applyItemAmounts()
                }
                "AMOUNT" -> {
                    if (template.excludeExtractedItems && itemsExtracted && consumedItemFragments.isNotEmpty()) {
                        val amts = if (itemAmtApplied) itemCandidates.map { it.amount } else emptyList()
                        workingText = removeFragments(workingText, consumedItemFragments, amts)
                        consumedItemFragments.clear()
                    }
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
                "MERCHANT" -> {
                    val mMode = template.merchantMode.trim().uppercase(Locale.KOREA)
                    val isRangeMode = (
                        mMode == "AFTER" ||
                            mMode == "BEFORE" ||
                            mMode == "BETWEEN" ||
                            mMode == "BETWEEN_INCLUDE_END" ||
                            mMode == "BETWEEN_INCLUSIVE" ||
                            mMode == "BETWEEN_INCLUDE_START"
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
                    fromAccount = extractTextField(
                        source = workingText,
                        mode = template.fromAccountMode,
                        fixedOrSingle = template.fromAccountValue,
                        startMarker = template.fromAccountStart,
                        endMarker = template.fromAccountEnd,
                        fallback = "",
                        fullSourceFallback = classificationSource,
                        stripAmountsIfRange = false
                    )
                }
                "TO_ACCOUNT" -> {
                    toAccount = extractTextField(
                        source = workingText,
                        mode = template.toAccountMode,
                        fixedOrSingle = template.toAccountValue,
                        startMarker = template.toAccountStart,
                        endMarker = template.toAccountEnd,
                        fallback = "",
                        fullSourceFallback = classificationSource,
                        stripAmountsIfRange = false
                    )
                }
            }
        }

        ensureItemsExtracted()
        applyItemQuantities()
        applyItemAmounts()

        if (template.excludeExtractedItems && consumedItemFragments.isNotEmpty()) {
            workingText = removeFragments(
                source = workingText,
                fragments = consumedItemFragments,
                extractedAmounts = itemCandidates.map { it.amount }
            )
            consumedItemFragments.clear()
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

        val nf = NumberFormat.getNumberInstance(Locale.KOREA)
        val itemsArr = JSONArray()
        val summaryLines = mutableListOf<String>()
        var itemQtySum = 0
        var itemAmtSum = 0L

        for (c in itemCandidates) {
            val cleanName = c.name.trim()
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
                itemsJson = itemsArr.toString(),
                parsedTimestamp = customTs,
                parsedDateLabel = customDateLabel
            )
        )
    }

    private data class MultiItemPositionedResult(
        val candidates: List<ItemCandidate>,
        val consumedFragments: List<String>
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
        val fragments = mutableListOf<String>()
        if (source.isBlank()) return MultiItemPositionedResult(candidates, fragments)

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
        var candidateStart = 0
        var candidateQty = 1

        var offset = 0
        val rawLines = source.split("\n")
        for (rawLine in rawLines) {
            val lineStart = offset
            val lineEnd = offset + rawLine.length
            offset = lineEnd + 1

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
                candidateQty = 1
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
                    candidates.add(
                        ItemCandidate(
                            name = candidateName,
                            startIndex = candidateStart,
                            endIndex = lineEnd,
                            rawFragment = candidateName,
                            qty = candidateQty.coerceAtLeast(1),
                            amount = amt,
                            category = defaultCategory
                        )
                    )
                    fragments.add(candidateName)
                    fragments.add(line)
                    candidateName = ""
                    candidateQty = 1
                }
            } else if (isQtyOnlyLine) {
                val q = extractQuantityFromText(line)
                if (q in 1..999) candidateQty = q
                fragments.add(line)
            } else if (isPureIntegerLine) {
                val q = line.replace("+", "").toIntOrNull() ?: 0
                if (q in 1..999) {
                    candidateQty = q
                    fragments.add(line)
                }
            } else if (!isPureNumber) {
                candidateName = line
                candidateStart = lineStart
                candidateQty = extractQuantityFromText(line)
            }
        }

        return MultiItemPositionedResult(candidates, fragments)
    }

    private fun removeFragments(
        source: String,
        fragments: List<String>,
        extractedAmounts: List<Long> = emptyList()
    ): String {
        val fragList = fragments.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val nf = NumberFormat.getNumberInstance(Locale.KOREA)
        val amtTokens = extractedAmounts
            .filter { it > 0L }
            .flatMap { amt ->
                val formatted = nf.format(amt)
                listOf("${formatted}원", formatted, "${amt}원", amt.toString())
            }
            .distinct()

        if (fragList.isEmpty() && amtTokens.isEmpty()) return source.trim()

        var updated = source
        for (frag in fragList) {
            updated = updated.replace(frag, "", ignoreCase = true)
        }
        for (tok in amtTokens) {
            updated = updated.replace(tok, "", ignoreCase = true)
        }

        val cleanedLines = updated.lineSequence()
            .map { it.replace(Regex("[ \\t]+"), " ").trim() }
            .filter { it.isNotEmpty() }
            .filterNot { it == ":" || it == "：" || it == "-" || it == "•" }
            .toList()

        return if (cleanedLines.isNotEmpty()) {
            cleanedLines.joinToString("\n")
        } else {
            ""
        }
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

    private fun removeRangeFromText(source: String, startToken: String, endToken: String): String {
        val s = startToken.trim()
        val e = endToken.trim()
        if (s.isEmpty() && e.isEmpty()) return source

        if (s.isNotEmpty() && e.isNotEmpty()) {
            val sIdx = findMarkerIndex(source, s, 0)
            if (sIdx < 0) return source
            val eIdx = findMarkerIndex(source, e, sIdx + s.length)
            if (eIdx < 0) return source
            val cutEnd = (eIdx + e.length).coerceAtMost(source.length)
            return (source.substring(0, sIdx) + "\n" + source.substring(cutEnd))
                .replace(Regex("\\n\\s*\\n+"), "\n")
                .trim()
        }

        if (s.isNotEmpty()) {
            val sIdx = findMarkerIndex(source, s, 0)
            if (sIdx < 0) return source
            return source.substring(0, sIdx).trim()
        }

        val eIdx = findMarkerIndex(source, e, 0)
        if (eIdx < 0) return source
        return source.substring((eIdx + e.length).coerceAtMost(source.length)).trim()
    }

    private fun removeExcludedLines(text: String, excludeWordsRaw: String): String {
        val tokens = splitTokens(excludeWordsRaw)
        if (tokens.isEmpty()) return text.trim()

        var current = text.trim()
        val lineWords = mutableListOf<String>()

        for (tok in tokens) {
            val tildeIdx = tok.indexOf('~')
            if (tildeIdx >= 0) {
                val startPart = tok.substring(0, tildeIdx).trim()
                val endPart = tok.substring(tildeIdx + 1).trim()
                current = removeRangeFromText(current, startPart, endPart)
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
            "BETWEEN", "BETWEEN_INCLUDE_END", "BETWEEN_INCLUSIVE", "BETWEEN_INCLUDE_START" -> {
                val s = startMarker.trim()
                val e = endMarker.trim()
                val incStart = (cleanMode == "BETWEEN_INCLUDE_START")
                val incEnd = (cleanMode == "BETWEEN_INCLUDE_END" || cleanMode == "BETWEEN_INCLUSIVE")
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
