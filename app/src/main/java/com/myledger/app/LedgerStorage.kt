package com.myledger.app

import android.content.Context
import android.graphics.Bitmap
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class FixedExpenseItem(
    val id: String,
    val title: String,
    val startDay: Int,
    val endDay: Int,
    val amount: Long,
    val keyword: String
)

data class AutoRule(
    val id: String,
    val keyword: String,
    val ignoreKeywords: String = "",
    val action: String, // "pass", "ignore", "delete", "transfer", "category"
    val category: String
)

data class UnmatchedAlertItem(
    val id: String,
    val packageName: String,
    val title: String,
    val body: String,
    val timestamp: Long
)

data class AccountItem(
    val id: String,
    val name: String,
    val institution: String,
    val initialBalance: Long,
    val keywords: String,
    val autoTransferNote: String = ""
)

data class AccountFlowSummary(
    val balance: Long,
    val inflow: Long,
    val outflow: Long,
    val matchedRecords: List<JSONObject>
)

data class SubItemEntry(
    val name: String,
    val qty: Int,
    val amount: Long,
    val category: String
)

data class ParserTemplate(
    val id: String,
    val name: String,
    val includeWords: String = "",
    val excludeWords: String = "",
    val actionType: String = "exp", // "exp", "inc", "trn", "delete"
    val category: String = "기타",
    val extractionOrder: String = "ITEMS,AMOUNT,MERCHANT,FROM_ACC,TO_ACC,QUANTITY",
    val excludeExtractedItemsFromBody: Boolean = true,
    val subItemDelimiter: String = "판매자",
    val merchantMode: String = "AUTO", // "AUTO", "FIXED", "AFTER", "BEFORE", "BETWEEN"
    val merchantValue: String = "",
    val merchantStart: String = "",
    val merchantEnd: String = "",
    val fromAccountMode: String = "AUTO",
    val fromAccountValue: String = "",
    val fromAccountStart: String = "",
    val fromAccountEnd: String = "",
    val toAccountMode: String = "AUTO",
    val toAccountValue: String = "",
    val toAccountStart: String = "",
    val toAccountEnd: String = "",
    val itemMode: String = "AUTO", // "AUTO", "FIXED", "AFTER", "BEFORE", "BETWEEN", "BLOCK_REPEAT"
    val itemValue: String = "",
    val itemStart: String = "",
    val itemEnd: String = "",
    val amountMode: String = "FIRST", // "FIRST", "LAST", "SUM_ITEMS", "FIXED", "AFTER", "BEFORE", "BETWEEN"
    val amountValue: String = "",
    val amountStart: String = "",
    val amountEnd: String = "",
    val quantityMode: String = "AUTO",
    val quantityValue: String = "",
    val quantityStart: String = "",
    val quantityEnd: String = ""
)

object LedgerStorage {

    private const val PREFS_NAME = "my_ledger_prefs"
    private const val KEY_RECORDS = "records_json"
    private const val KEY_DARK_MODE = "dark_mode"
    private const val KEY_FONT_SCALE = "font_scale"
    private const val KEY_SEARCH_HISTORY = "search_history_json"
    private const val KEY_AUTO_RULES = "auto_rules_json"
    private const val KEY_UNMATCHED_ALERTS = "unmatched_alerts_json"
    private const val KEY_FIXED_EXPENSES = "fixed_expenses_json"
    private const val KEY_ACCOUNTS = "accounts_json"
    private const val KEY_PARSER_TEMPLATES = "parser_templates_json"
    private const val KEY_EMAIL_PROVIDER = "email_provider"
    private const val KEY_EMAIL_ADDR = "email_addr"
    private const val KEY_EMAIL_PASS = "email_pass"
    private const val KEY_EMAIL_PERIOD_START = "email_period_start"
    private const val KEY_EMAIL_PERIOD_END = "email_period_end"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isDarkMode(context: Context): Boolean =
        prefs(context).getBoolean(KEY_DARK_MODE, true)

    fun setDarkMode(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_DARK_MODE, enabled).apply()
    }

    fun getFontScale(context: Context): Float =
        prefs(context).getFloat(KEY_FONT_SCALE, 1.0f)

    fun setFontScale(context: Context, scale: Float) {
        prefs(context).edit().putFloat(KEY_FONT_SCALE, scale).apply()
    }

    // --- 세부 품목 헬퍼 ---

    fun parseSubItems(itemsJsonStr: String?, fallbackCategory: String = "기타"): List<SubItemEntry> {
        if (itemsJsonStr.isNullOrBlank() || itemsJsonStr == "[]") return emptyList()
        return try {
            val arr = JSONArray(itemsJsonStr)
            val result = mutableListOf<SubItemEntry>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val name = obj.optString("name", "").trim()
                if (name.isEmpty()) continue
                val qty = obj.optInt("qty", 1).coerceAtLeast(1)
                val amt = obj.optLong("amount", 0L)
                val cat = obj.optString("category", fallbackCategory).ifBlank { fallbackCategory }
                result.add(SubItemEntry(name = name, qty = qty, amount = amt, category = cat))
            }
            result
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun encodeSubItems(items: List<SubItemEntry>): String {
        val arr = JSONArray()
        for (it in items) {
            arr.put(
                JSONObject().apply {
                    put("name", it.name.trim())
                    put("qty", it.qty.coerceAtLeast(1))
                    put("amount", it.amount)
                    put("category", it.category.ifBlank { "기타" })
                }
            )
        }
        return arr.toString()
    }

    fun formatSubItemsSummary(items: List<SubItemEntry>): String {
        if (items.isEmpty()) return ""
        val nf = NumberFormat.getNumberInstance(Locale.KOREA)
        return items.joinToString("\n") {
            "• [${it.category}]${it.name} (${it.qty}개) : ${nf.format(it.amount)}원"
        }
    }

    fun summarizeCategories(items: List<SubItemEntry>, recordCategory: String): String {
        if (items.isEmpty()) return recordCategory.ifBlank { "기타" }
        val distinctCats = items.map { it.category.ifBlank { recordCategory.ifBlank { "기타" } } }.distinct()
        return when {
            distinctCats.size == 1 -> distinctCats.first()
            distinctCats.size == 2 -> "${distinctCats[0]}/${distinctCats[1]}"
            else -> "${distinctCats.first()} 외 ${distinctCats.size - 1}"
        }
    }

    fun saveSubItemsToRecord(
        context: Context,
        recordId: String,
        subItems: List<SubItemEntry>,
        syncTotalAmount: Boolean = true,
        syncCategorySummary: Boolean = true
    ) {
        val current = getRecords(context)
        val encoded = encodeSubItems(subItems)
        val summaryText = formatSubItemsSummary(subItems)
        val totalQtyStr = if (subItems.isNotEmpty()) "세부 ${subItems.size}종 (${subItems.sumOf { it.qty }}개)" else ""
        val sumAmt = subItems.sumOf { it.amount }

        for (i in 0 until current.length()) {
            val obj = current.getJSONObject(i)
            if (obj.optString("id", "") == recordId) {
                val baseCat = obj.optString("category", "기타")
                obj.put("itemsJson", encoded)
                if (summaryText.isNotEmpty()) {
                    obj.put("item", summaryText)
                    obj.put("quantity", totalQtyStr)
                }
                if (syncTotalAmount && subItems.isNotEmpty() && sumAmt > 0L) {
                    obj.put("amount", sumAmt)
                }
                if (syncCategorySummary && subItems.isNotEmpty()) {
                    obj.put("category", summarizeCategories(subItems, baseCat))
                }
                break
            }
        }
        saveRecords(context, current)
    }

    // --- 미분류 / 보류 알림 저장소 ---

    fun getUnmatchedAlerts(context: Context): List<UnmatchedAlertItem> {
        val raw = prefs(context).getString(KEY_UNMATCHED_ALERTS, "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<UnmatchedAlertItem>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                list.add(
                    UnmatchedAlertItem(
                        id = obj.optString("id", ""),
                        packageName = obj.optString("packageName", ""),
                        title = obj.optString("title", ""),
                        body = obj.optString("body", ""),
                        timestamp = obj.optLong("timestamp", 0L)
                    )
                )
            }
            list.sortedByDescending { it.timestamp }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveUnmatchedAlerts(context: Context, items: List<UnmatchedAlertItem>) {
        val arr = JSONArray()
        for (item in items.take(150)) {
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("packageName", item.packageName)
                    put("title", item.title)
                    put("body", item.body)
                    put("timestamp", item.timestamp)
                }
            )
        }
        prefs(context).edit().putString(KEY_UNMATCHED_ALERTS, arr.toString()).apply()
    }

    fun addUnmatchedAlert(
        context: Context,
        packageName: String,
        title: String,
        body: String,
        timestamp: Long
    ) {
        val current = getUnmatchedAlerts(context).toMutableList()
        val isDup = current.any {
            it.title == title && it.body == body && kotlin.math.abs(it.timestamp - timestamp) < 5000L
        }
        if (isDup) return

        current.add(
            0,
            UnmatchedAlertItem(
                id = "${timestamp}_${(100..999).random()}",
                packageName = packageName,
                title = title,
                body = body,
                timestamp = timestamp
            )
        )
        saveUnmatchedAlerts(context, current)
    }

    fun removeUnmatchedAlert(context: Context, id: String) {
        val updated = getUnmatchedAlerts(context).filterNot { it.id == id }
        saveUnmatchedAlerts(context, updated)
    }

    fun clearUnmatchedAlerts(context: Context) {
        saveUnmatchedAlerts(context, emptyList())
    }

    fun reprocessUnmatchedAlerts(context: Context): Pair<Int, Int> {
        val current = getUnmatchedAlerts(context)
        if (current.isEmpty()) return 0 to 0

        val remaining = mutableListOf<UnmatchedAlertItem>()
        var promotedCount = 0
        var ignoredCount = 0

        for (item in current) {
            val combined = listOf(item.title, item.body).filter { it.isNotBlank() }.joinToString("\n")
            val decision = NotificationParser.evaluateFilterDecision(context, combined)
            when (decision) {
                FilterDecision.IGNORE -> {
                    ignoredCount++
                }
                FilterDecision.PASS -> {
                    val parsed = NotificationParser.parse(context, item.title, item.body)
                    if (parsed.shouldSave && parsed.amount > 0L) {
                        addOrMergeRecord(
                            context = context,
                            type = parsed.type,
                            category = parsed.category,
                            merchant = parsed.merchant,
                            fromAccount = parsed.fromAccount,
                            toAccount = parsed.toAccount,
                            balanceInfo = parsed.balanceInfo,
                            item = parsed.itemSummary,
                            quantity = parsed.totalQuantity,
                            amount = parsed.amount,
                            raw = parsed.cleanRawText,
                            itemsJson = parsed.itemsJson,
                            imagePath = "",
                            auto = true,
                            customTimestamp = if (item.timestamp > 0L) item.timestamp else System.currentTimeMillis()
                        )
                        promotedCount++
                    } else {
                        remaining.add(item)
                    }
                }
                FilterDecision.UNMATCHED -> {
                    remaining.add(item)
                }
            }
        }

        saveUnmatchedAlerts(context, remaining)
        return promotedCount to ignoredCount
    }

    // --- 양식 규칙 (ParserTemplate) ---

    fun getParserTemplates(context: Context): List<ParserTemplate> {
        val raw = prefs(context).getString(KEY_PARSER_TEMPLATES, "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<ParserTemplate>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                list.add(
                    ParserTemplate(
                        id = obj.optString("id", ""),
                        name = obj.optString("name", ""),
                        includeWords = obj.optString("includeWords", ""),
                        excludeWords = obj.optString("excludeWords", ""),
                        actionType = obj.optString("actionType", "exp"),
                        category = obj.optString("category", "기타"),
                        extractionOrder = obj.optString(
                            "extractionOrder",
                            "ITEMS,AMOUNT,MERCHANT,FROM_ACC,TO_ACC,QUANTITY"
                        ),
                        excludeExtractedItemsFromBody = obj.optBoolean("excludeExtractedItemsFromBody", true),
                        subItemDelimiter = obj.optString("subItemDelimiter", "판매자"),
                        merchantMode = obj.optString("merchantMode", "AUTO"),
                        merchantValue = obj.optString("merchantValue", ""),
                        merchantStart = obj.optString("merchantStart", ""),
                        merchantEnd = obj.optString("merchantEnd", ""),
                        fromAccountMode = obj.optString("fromAccountMode", "AUTO"),
                        fromAccountValue = obj.optString("fromAccountValue", ""),
                        fromAccountStart = obj.optString("fromAccountStart", ""),
                        fromAccountEnd = obj.optString("fromAccountEnd", ""),
                        toAccountMode = obj.optString("toAccountMode", "AUTO"),
                        toAccountValue = obj.optString("toAccountValue", ""),
                        toAccountStart = obj.optString("toAccountStart", ""),
                        toAccountEnd = obj.optString("toAccountEnd", ""),
                        itemMode = obj.optString("itemMode", "AUTO"),
                        itemValue = obj.optString("itemValue", ""),
                        itemStart = obj.optString("itemStart", ""),
                        itemEnd = obj.optString("itemEnd", ""),
                        amountMode = obj.optString("amountMode", "FIRST"),
                        amountValue = obj.optString("amountValue", ""),
                        amountStart = obj.optString("amountStart", ""),
                        amountEnd = obj.optString("amountEnd", ""),
                        quantityMode = obj.optString("quantityMode", "AUTO"),
                        quantityValue = obj.optString("quantityValue", ""),
                        quantityStart = obj.optString("quantityStart", ""),
                        quantityEnd = obj.optString("quantityEnd", "")
                    )
                )
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveParserTemplates(context: Context, templates: List<ParserTemplate>) {
        val arr = JSONArray()
        for (t in templates) {
            arr.put(
                JSONObject().apply {
                    put("id", t.id)
                    put("name", t.name)
                    put("includeWords", t.includeWords)
                    put("excludeWords", t.excludeWords)
                    put("actionType", t.actionType)
                    put("category", t.category)
                    put("extractionOrder", t.extractionOrder)
                    put("excludeExtractedItemsFromBody", t.excludeExtractedItemsFromBody)
                    put("subItemDelimiter", t.subItemDelimiter)
                    put("merchantMode", t.merchantMode)
                    put("merchantValue", t.merchantValue)
                    put("merchantStart", t.merchantStart)
                    put("merchantEnd", t.merchantEnd)
                    put("fromAccountMode", t.fromAccountMode)
                    put("fromAccountValue", t.fromAccountValue)
                    put("fromAccountStart", t.fromAccountStart)
                    put("fromAccountEnd", t.fromAccountEnd)
                    put("toAccountMode", t.toAccountMode)
                    put("toAccountValue", t.toAccountValue)
                    put("toAccountStart", t.toAccountStart)
                    put("toAccountEnd", t.toAccountEnd)
                    put("itemMode", t.itemMode)
                    put("itemValue", t.itemValue)
                    put("itemStart", t.itemStart)
                    put("itemEnd", t.itemEnd)
                    put("amountMode", t.amountMode)
                    put("amountValue", t.amountValue)
                    put("amountStart", t.amountStart)
                    put("amountEnd", t.amountEnd)
                    put("quantityMode", t.quantityMode)
                    put("quantityValue", t.quantityValue)
                    put("quantityStart", t.quantityStart)
                    put("quantityEnd", t.quantityEnd)
                }
            )
        }
        prefs(context).edit().putString(KEY_PARSER_TEMPLATES, arr.toString()).apply()
    }

    fun addParserTemplate(context: Context, template: ParserTemplate) {
        val cleanName = template.name.trim()
        if (cleanName.isEmpty()) return
        val current = getParserTemplates(context).toMutableList()
        val id = if (template.id.isNotBlank()) template.id else "${System.currentTimeMillis()}_${(100..999).random()}"
        current.add(template.copy(id = id, name = cleanName))
        saveParserTemplates(context, current)
    }

    fun updateParserTemplate(context: Context, template: ParserTemplate) {
        val cleanName = template.name.trim()
        if (cleanName.isEmpty()) return
        val updated = getParserTemplates(context).map { item ->
            if (item.id == template.id) template.copy(name = cleanName) else item
        }
        saveParserTemplates(context, updated)
    }

    fun removeParserTemplate(context: Context, id: String) {
        val updated = getParserTemplates(context).filterNot { it.id == id }
        saveParserTemplates(context, updated)
    }

    // --- 계좌 관리 ---

    fun getAccounts(context: Context): List<AccountItem> {
        val raw = prefs(context).getString(KEY_ACCOUNTS, "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<AccountItem>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                list.add(
                    AccountItem(
                        id = obj.optString("id", ""),
                        name = obj.optString("name", ""),
                        institution = obj.optString("institution", ""),
                        initialBalance = obj.optLong("initialBalance", 0L),
                        keywords = obj.optString("keywords", ""),
                        autoTransferNote = obj.optString("autoTransferNote", "")
                    )
                )
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveAccounts(context: Context, items: List<AccountItem>) {
        val arr = JSONArray()
        for (item in items) {
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("name", item.name)
                    put("institution", item.institution)
                    put("initialBalance", item.initialBalance)
                    put("keywords", item.keywords)
                    put("autoTransferNote", item.autoTransferNote)
                }
            )
        }
        prefs(context).edit().putString(KEY_ACCOUNTS, arr.toString()).apply()
    }

    fun addAccount(
        context: Context,
        name: String,
        institution: String,
        initialBalance: Long,
        keywords: String,
        autoTransferNote: String = ""
    ) {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return
        val current = getAccounts(context).toMutableList()
        val id = "${System.currentTimeMillis()}_${(100..999).random()}"
        val kw = keywords.trim().ifEmpty { cleanName }
        current.add(
            AccountItem(
                id = id,
                name = cleanName,
                institution = institution.trim(),
                initialBalance = initialBalance,
                keywords = kw,
                autoTransferNote = autoTransferNote.trim()
            )
        )
        saveAccounts(context, current)
    }

    fun updateAccount(
        context: Context,
        id: String,
        name: String,
        institution: String,
        initialBalance: Long,
        keywords: String,
        autoTransferNote: String = ""
    ) {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return
        val current = getAccounts(context).map { acc ->
            if (acc.id == id) {
                acc.copy(
                    name = cleanName,
                    institution = institution.trim(),
                    initialBalance = initialBalance,
                    keywords = keywords.trim().ifEmpty { cleanName },
                    autoTransferNote = autoTransferNote.trim()
                )
            } else {
                acc
            }
        }
        saveAccounts(context, current)
    }

    fun removeAccount(context: Context, id: String) {
        val updated = getAccounts(context).filterNot { it.id == id }
        saveAccounts(context, updated)
    }

    private fun matchesAccount(account: AccountItem, text: String): Boolean {
        if (text.isBlank()) return false
        val lowerText = text.lowercase(Locale.KOREA)
        val tokens = mutableListOf<String>()
        if (account.name.isNotBlank()) tokens.add(account.name.trim().lowercase(Locale.KOREA))
        if (account.institution.isNotBlank()) tokens.add(account.institution.trim().lowercase(Locale.KOREA))
        account.keywords.split(",", "/", "|", " ")
            .map { it.trim().lowercase(Locale.KOREA) }
            .filter { it.length >= 2 }
            .forEach { tokens.add(it) }
        return tokens.distinct().any { lowerText.contains(it) }
    }

    fun calculateAccountSummary(context: Context, account: AccountItem): AccountFlowSummary {
        val records = getRecords(context)
        var balance = account.initialBalance
        var inflow = 0L
        var outflow = 0L
        val matched = mutableListOf<JSONObject>()

        for (i in 0 until records.length()) {
            val obj = records.optJSONObject(i) ?: continue
            val type = obj.optString("type", "exp")
            val amount = obj.optLong("amount", 0L)
            if (amount <= 0L) continue

            val fromAcc = obj.optString("fromAccount", "")
            val toAcc = obj.optString("toAccount", "")
            val merchant = obj.optString("merchant", obj.optString("desc", ""))
            val raw = obj.optString("raw", "")

            val isFromMatch = matchesAccount(account, "$fromAcc$raw") ||
                (type == "trn" && merchant.substringBefore("→", "").let { matchesAccount(account, it) })
            val isToMatch = matchesAccount(account, "$toAcc$raw") ||
                (type == "trn" && merchant.substringAfter("→", "").let { matchesAccount(account, it) })

            when (type) {
                "inc" -> {
                    if (isToMatch || matchesAccount(account, "$merchant$fromAcc $toAcc$raw")) {
                        balance += amount
                        inflow += amount
                        matched.add(obj)
                    }
                }
                "trn" -> {
                    if (isToMatch && !isFromMatch) {
                        balance += amount
                        inflow += amount
                        matched.add(obj)
                    } else if (isFromMatch && !isToMatch) {
                        balance -= amount
                        outflow += amount
                        matched.add(obj)
                    } else if (isFromMatch && isToMatch) {
                        matched.add(obj)
                    }
                }
                else -> {
                    if (isFromMatch || matchesAccount(account, "$merchant$fromAcc $toAcc$raw")) {
                        balance -= amount
                        outflow += amount
                        matched.add(obj)
                    }
                }
            }
        }

        return AccountFlowSummary(
            balance = balance,
            inflow = inflow,
            outflow = outflow,
            matchedRecords = matched
        )
    }

    // --- 내역 저장/조회 ---

    fun getRecords(context: Context): JSONArray {
        val raw = prefs(context).getString(KEY_RECORDS, "[]") ?: "[]"
        return try {
            JSONArray(raw)
        } catch (_: Exception) {
            JSONArray()
        }
    }

    private fun saveRecords(context: Context, arr: JSONArray) {
        prefs(context).edit().putString(KEY_RECORDS, arr.toString()).apply()
    }

    fun addManualRecordWithDate(
        context: Context,
        type: String,
        category: String,
        merchant: String,
        fromAccount: String,
        toAccount: String,
        item: String,
        quantity: String,
        amount: Long,
        dateStr: String,
        timestamp: Long
    ) {
        val current = getRecords(context)
        val obj = JSONObject().apply {
            put("id", "${timestamp}_${(100..999).random()}")
            put("type", type)
            put("category", category)
            put("merchant", merchant)
            put("desc", merchant)
            put("fromAccount", fromAccount)
            put("toAccount", toAccount)
            put("balanceInfo", "")
            put("item", item)
            put("quantity", quantity)
            put("amount", amount)
            put("date", dateStr)
            put("timestamp", timestamp)
            put("raw", "")
            put("itemsJson", "[]")
            put("imagePath", "")
            put("auto", false)
        }
        val updated = JSONArray().apply {
            put(obj)
            for (i in 0 until current.length()) {
                put(current.getJSONObject(i))
            }
        }
        saveRecords(context, updated)
    }

    fun addOrMergeRecord(
        context: Context,
        type: String,
        category: String,
        merchant: String,
        fromAccount: String,
        toAccount: String,
        balanceInfo: String,
        item: String,
        quantity: String,
        amount: Long,
        raw: String,
        itemsJson: String = "[]",
        imagePath: String = "",
        auto: Boolean = true,
        customTimestamp: Long? = null
    ) {
        val ts = customTimestamp ?: System.currentTimeMillis()
        val dateStr = SimpleDateFormat("MM/dd HH:mm", Locale.KOREA).format(Date(ts))
        val current = getRecords(context)

        for (i in 0 until current.length()) {
            val existing = current.getJSONObject(i)
            val exAmt = existing.optLong("amount", 0L)
            val exTs = existing.optLong("timestamp", 0L)
            val exMerchant = existing.optString("merchant", existing.optString("desc", ""))
            if (exAmt == amount && kotlin.math.abs(ts - exTs) <= 12 * 3600 * 1000L) {
                val m1 = exMerchant.replace(Regex("[^가-힣a-zA-Z0-9]"), "").lowercase(Locale.KOREA)
                val m2 = merchant.replace(Regex("[^가-힣a-zA-Z0-9]"), "").lowercase(Locale.KOREA)
                if (m1.isNotEmpty() && m2.isNotEmpty() && (m1.contains(m2) || m2.contains(m1))) {
                    existing.put("type", type)
                    existing.put("category", category)
                    existing.put("merchant", merchant.ifEmpty { exMerchant })
                    existing.put("desc", merchant.ifEmpty { exMerchant })
                    if (fromAccount.isNotEmpty()) existing.put("fromAccount", fromAccount)
                    if (toAccount.isNotEmpty()) existing.put("toAccount", toAccount)
                    if (balanceInfo.isNotEmpty()) existing.put("balanceInfo", balanceInfo)
                    if (item.isNotEmpty()) existing.put("item", item)
                    if (quantity.isNotEmpty()) existing.put("quantity", quantity)
                    if (raw.length > existing.optString("raw", "").length) existing.put("raw", raw)
                    if (itemsJson.length > 2) existing.put("itemsJson", itemsJson)
                    if (imagePath.isNotEmpty()) existing.put("imagePath", imagePath)
                    saveRecords(context, current)
                    return
                }
            }
        }

        val obj = JSONObject().apply {
            put("id", "${ts}_${(100..999).random()}")
            put("type", type)
            put("category", category)
            put("merchant", merchant)
            put("desc", merchant)
            put("fromAccount", fromAccount)
            put("toAccount", toAccount)
            put("balanceInfo", balanceInfo)
            put("item", item)
            put("quantity", quantity)
            put("amount", amount)
            put("date", dateStr)
            put("timestamp", ts)
            put("raw
