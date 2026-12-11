package com.myledger.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class AutoRule(
    val id: String,
    val keyword: String,
    val ignoreKeywords: String,
    val action: String,
    val category: String
)

data class ExcludeRangeRule(
    val mode: String,
    val start: String,
    val end: String
)

data class ExcludeRuleSet(
    val words: List<String>,
    val ranges: List<ExcludeRangeRule>
)

data class ParserTemplate(
    val id: String,
    val name: String,
    val includeWords: String,
    val excludeWords: String,
    val itemExcludeWords: String = "",
    val itemNameIgnoreWords: String = "",
    val actionType: String,
    val category: String,
    val isPendingPayment: Boolean = false,
    val multiItemEnabled: Boolean = true,
    val multiItemBlockEnd: String = "",
    val excludeExtractedItems: Boolean = true,
    val extractionOrder: String = "ITEMS,ITEM_AMOUNT,ITEM_QUANTITY,AMOUNT,QUANTITY,TIME,TITLE,MERCHANT,FROM_ACCOUNT,PAYMENT_METHOD,TO_ACCOUNT",
    val titleMode: String = "NONE",
    val titleValue: String = "",
    val titleStart: String = "",
    val titleEnd: String = "",
    val merchantMode: String = "NONE",
    val merchantValue: String = "",
    val merchantStart: String = "",
    val merchantEnd: String = "",
    val fromAccountMode: String = "NONE",
    val fromAccountValue: String = "",
    val fromAccountStart: String = "",
    val fromAccountEnd: String = "",
    val paymentMethodMode: String = "NONE",
    val paymentMethodValue: String = "",
    val paymentMethodStart: String = "",
    val paymentMethodEnd: String = "",
    val toAccountMode: String = "NONE",
    val toAccountValue: String = "",
    val toAccountStart: String = "",
    val toAccountEnd: String = "",
    val itemMode: String = "NONE",
    val itemValue: String = "",
    val itemStart: String = "",
    val itemEnd: String = "",
    val itemQuantityMode: String = "NONE",
    val itemQuantityValue: String = "",
    val itemQuantityStart: String = "",
    val itemQuantityEnd: String = "",
    val itemAmountMode: String = "FIRST",
    val itemAmountValue: String = "",
    val itemAmountStart: String = "",
    val itemAmountEnd: String = "",
    val amountMode: String = "FIRST",
    val amountValue: String = "",
    val amountStart: String = "",
    val amountEnd: String = "",
    val quantityMode: String = "NONE",
    val quantityValue: String = "",
    val quantityStart: String = "",
    val quantityEnd: String = "",
    val timeMode: String = "RECEIPT_TIME",
    val timeValue: String = "",
    val timeStart: String = "",
    val timeEnd: String = ""
)

data class UnmatchedAlertItem(
    val id: String,
    val packageName: String,
    val title: String,
    val body: String,
    val timestamp: Long
)

data class IgnoredAlertItem(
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
    val autoTransferNote: String
)

data class CardItem(
    val id: String,
    val name: String,
    val issuer: String,
    val cardType: String = "credit",
    val paymentDay: Int = 14,
    val linkedAccountId: String = "",
    val keywords: String = ""
)

data class AccountFlowSummary(
    val balance: Long,
    val inflow: Long,
    val outflow: Long,
    val matchedRecords: List<JSONObject>
)

data class FixedExpenseItem(
    val id: String,
    val title: String,
    val startDay: Int,
    val endDay: Int,
    val amount: Long,
    val keyword: String,
    val actionType: String = "exp",
    val category: String = "고정 지출",
    val merchant: String = "",
    val fromAccount: String = "",
    val toAccount: String = "",
    val excludeWords: String = "",
    val amountMode: String = "FIXED"
)

object LedgerStorage {
    private const val PREF_NAME = "my_ledger_prefs"
    private const val KEY_RECORDS = "records_json"
    private const val KEY_DARK_MODE = "dark_mode"
    private const val KEY_FONT_SCALE = "font_scale"
    private const val KEY_SEARCH_HISTORY = "search_history_json"
    private const val KEY_AUTO_RULES = "auto_rules_json"
    private const val KEY_PARSER_TEMPLATES = "parser_templates_json"
    private const val KEY_UNMATCHED_ALERTS = "unmatched_alerts_json"
    private const val KEY_IGNORED_ALERTS = "ignored_alerts_json"
    private const val KEY_ACCOUNTS = "accounts_json"
    private const val KEY_CARDS = "cards_json"
    private const val KEY_FIXED_EXPENSES = "fixed_expenses_json"
    private const val KEY_CATEGORY_ORDER = "category_order_json"
    private const val KEY_EMAIL_PROVIDER = "email_provider"
    private const val KEY_EMAIL_ADDRESS = "email_address"
    private const val KEY_EMAIL_PASSWORD = "email_password"
    private const val KEY_EMAIL_PERIOD_START = "email_period_start"
    private const val KEY_EMAIL_PERIOD_END = "email_period_end"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    private fun <T> moveByDelta(list: MutableList<T>, idx: Int, delta: Int): Boolean {
        if (idx !in list.indices) return false
        val target = idx + delta
        if (target !in list.indices || target == idx) return false
        val item = list.removeAt(idx)
        list.add(target, item)
        return true
    }

    private fun <T> moveToEdge(list: MutableList<T>, idx: Int, toTop: Boolean): Boolean {
        if (idx !in list.indices) return false
        val target = if (toTop) 0 else list.lastIndex
        if (target == idx) return false
        val item = list.removeAt(idx)
        list.add(target, item)
        return true
    }

    // ===== 구조화 키워드(OR 그룹 × AND 단어) 및 제외 단어·범위(띄어쓰기·쉼표 보존) 유틸 =====

    fun parseKeywordGroups(raw: String): List<List<String>> {
        if (raw.isEmpty()) return emptyList()
        val trimmedStart = raw.trimStart()
        if (trimmedStart.startsWith("[[")) {
            try {
                val outer = JSONArray(trimmedStart)
                val result = mutableListOf<List<String>>()
                for (i in 0 until outer.length()) {
                    val inner = outer.optJSONArray(i) ?: continue
                    val tokens = mutableListOf<String>()
                    for (j in 0 until inner.length()) {
                        val tok = inner.optString(j, "")
                        if (tok.isNotEmpty()) tokens.add(tok)
                    }
                    if (tokens.isNotEmpty()) result.add(tokens)
                }
                return result
            } catch (_: Exception) {
            }
        }
        return raw.split("|", "\n")
            .map { grp ->
                grp.split(",")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
            }
            .filter { it.isNotEmpty() }
    }

    fun encodeKeywordGroups(groups: List<List<String>>): String {
        val cleaned = groups
            .map { grp -> grp.filter { it.isNotEmpty() } }
            .filter { it.isNotEmpty() }
        if (cleaned.isEmpty()) return ""
        val outer = JSONArray()
        for (grp in cleaned) {
            val inner = JSONArray()
            for (tok in grp) inner.put(tok)
            outer.put(inner)
        }
        return outer.toString()
    }

    fun formatKeywordGroupsForDisplay(raw: String): String {
        val groups = parseKeywordGroups(raw)
        if (groups.isEmpty()) return ""
        return groups.joinToString(" | ") { grp ->
            grp.joinToString(" + ") { tok ->
                if (tok == " ") "[띄어쓰기]" else tok
            }
        }
    }

    fun hasAnyKeyword(raw: String): Boolean = parseKeywordGroups(raw).isNotEmpty()

    fun matchesKeywordGroups(haystackLower: String, rawExpression: String): Boolean {
        val groups = parseKeywordGroups(rawExpression)
        if (groups.isEmpty()) return false
        return groups.any { groupTokens ->
            groupTokens.all { tok -> matchesWildcardTokenRaw(haystackLower, tok) }
        }
    }

    fun matchesWildcardTokenRaw(haystackLower: String, rawToken: String): Boolean {
        if (rawToken.isEmpty()) return false
        val token = rawToken.lowercase(Locale.KOREA)
        if (!token.contains("*")) {
            return haystackLower.contains(token)
        }
        val parts = token.split("*").filter { it.isNotEmpty() }
        if (parts.isEmpty()) return true
        var pos = 0
        for (part in parts) {
            val found = haystackLower.indexOf(part, pos)
            if (found < 0) return false
            pos = found + part.length
        }
        return true
    }

    fun matchesWildcardToken(haystack: String, rawToken: String): Boolean {
        val token = rawToken.trim().lowercase(Locale.KOREA)
        if (token.isEmpty()) return false
        return matchesWildcardTokenRaw(haystack, token)
    }

    fun parseExcludeRuleSet(raw: String): ExcludeRuleSet {
        if (raw.isEmpty()) return ExcludeRuleSet(emptyList(), emptyList())
        val trimmedStart = raw.trimStart()
        if (trimmedStart.startsWith("{\"v\":2")) {
            try {
                val obj = JSONObject(trimmedStart)
                val words = mutableListOf<String>()
                val wArr = obj.optJSONArray("words")
                if (wArr != null) {
                    for (i in 0 until wArr.length()) {
                        val w = wArr.optString(i, "")
                        if (w.isNotEmpty()) words.add(w)
                    }
                }
                val ranges = mutableListOf<ExcludeRangeRule>()
                val rArr = obj.optJSONArray("ranges")
                if (rArr != null) {
                    for (i in 0 until rArr.length()) {
                        val ro = rArr.optJSONObject(i) ?: continue
                        val mode = ro.optString("m", "INC_B").ifBlank { "INC_B" }
                        val s = ro.optString("s", "")
                        val e = ro.optString("e", "")
                        if (s.isNotEmpty() || e.isNotEmpty()) {
                            ranges.add(ExcludeRangeRule(mode, s, e))
                        }
                    }
                }
                return ExcludeRuleSet(words, ranges)
            } catch (_: Exception) {
            }
        }

        // 기존 레거시 CSV / ~ 형식 호환
        val words = mutableListOf<String>()
        val ranges = mutableListOf<ExcludeRangeRule>()
        for (tok in raw.split(",", "\n", "|").map { it.trim() }.filter { it.isNotEmpty() }) {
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
            val tildeIdx = body.indexOf('~')
            if (tildeIdx >= 0) {
                val s = body.substring(0, tildeIdx).trim()
                val e = body.substring(tildeIdx + 1).trim()
                if (s.isNotEmpty() || e.isNotEmpty()) {
                    ranges.add(ExcludeRangeRule(mode, s, e))
                }
            } else {
                words.add(tok)
            }
        }
        return ExcludeRuleSet(words, ranges)
    }

    fun encodeExcludeRuleSet(words: List<String>, ranges: List<ExcludeRangeRule>): String {
        val cleanWords = words.filter { it.isNotEmpty() }
        val cleanRanges = ranges.filter { it.start.isNotEmpty() && it.end.isNotEmpty() }
        if (cleanWords.isEmpty() && cleanRanges.isEmpty()) return ""
        val wArr = JSONArray()
        for (w in cleanWords) wArr.put(w)
        val rArr = JSONArray()
        for (r in cleanRanges) {
            rArr.put(
                JSONObject().apply {
                    put("m", r.mode.ifBlank { "INC_B" })
                    put("s", r.start)
                    put("e", r.end)
                }
            )
        }
        return JSONObject().apply {
            put("v", 2)
            put("words", wArr)
            put("ranges", rArr)
        }.toString()
    }

    fun formatExcludeRulesForDisplay(raw: String): String {
        val set = parseExcludeRuleSet(raw)
        val parts = mutableListOf<String>()
        for (w in set.words) {
            parts.add(if (w == " ") "[띄어쓰기]" else w)
        }
        for (r in set.ranges) {
            val sDisp = if (r.start == " ") "[띄어쓰기]" else r.start
            val eDisp = if (r.end == " ") "[띄어쓰기]" else r.end
            parts.add("$sDisp~$eDisp")
        }
        return parts.joinToString(", ")
    }

    fun ensureSubItemsJson(
        itemsJson: String,
        fallbackName: String,
        fallbackAmount: Long,
        fallbackCategory: String
    ): Pair<String, String> {
        val normFallbackCat = NotificationParser.normalizeCategory(fallbackCategory)
        val validArr = JSONArray()
        val cats = mutableListOf<String>()

        if (itemsJson.isNotBlank() && itemsJson != "[]") {
            try {
                val arr = JSONArray(itemsJson)
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val name = obj.optString("name", "").trim()
                    val qty = obj.optInt("qty", 1).coerceAtLeast(1)
                    val amt = obj.optLong("amount", 0L).coerceAtLeast(0L)
                    val cat = NotificationParser.normalizeCategory(obj.optString("category", normFallbackCat))
                    if (name.isNotEmpty() || amt > 0L) {
                        validArr.put(
                            JSONObject().apply {
                                put("name", name.ifEmpty { "품목 ${validArr.length() + 1}" })
                                put("qty", qty)
                                put("amount", amt)
                                put("category", cat)
                            }
                        )
                        if (!cats.contains(cat)) cats.add(cat)
                    }
                }
            } catch (_: Exception) {
            }
        }

        if (validArr.length() == 0) {
            val singleName = fallbackName.trim().ifEmpty { "결제 내역" }
            validArr.put(
                JSONObject().apply {
                    put("name", singleName)
                    put("qty", 1)
                    put("amount", fallbackAmount.coerceAtLeast(0L))
                    put("category", normFallbackCat)
                }
            )
            cats.add(normFallbackCat)
        }

        val derivedCat = if (cats.isEmpty()) normFallbackCat else cats.joinToString("·")
        return validArr.toString() to derivedCat
    }

    fun isDarkMode(context: Context): Boolean =
        prefs(context).getBoolean(KEY_DARK_MODE, true)

    fun setDarkMode(context: Context, dark: Boolean) {
        prefs(context).edit().putBoolean(KEY_DARK_MODE, dark).apply()
    }

    fun getFontScale(context: Context): Float =
        prefs(context).getFloat(KEY_FONT_SCALE, 1.0f)

    fun setFontScale(context: Context, scale: Float) {
        prefs(context).edit().putFloat(KEY_FONT_SCALE, scale).apply()
    }

    fun getCategories(context: Context): List<String> {
        val defaults = NotificationParser.DEFAULT_CATEGORIES
        val raw = prefs(context).getString(KEY_CATEGORY_ORDER, null)
        val ordered = mutableListOf<String>()
        if (!raw.isNullOrBlank()) {
            try {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val c = arr.optString(i, "").trim()
                    if (c.isNotEmpty() && defaults.contains(c) && !ordered.contains(c)) {
                        ordered.add(c)
                    }
                }
            } catch (_: Exception) {
            }
        }
        for (d in defaults) {
            if (!ordered.contains(d)) ordered.add(d)
        }
        NotificationParser.CATEGORIES = ordered
        return ordered
    }

    fun saveCategoryOrder(context: Context, ordered: List<String>) {
        val defaults = NotificationParser.DEFAULT_CATEGORIES
        val cleaned = mutableListOf<String>()
        for (c in ordered) {
            val clean = c.trim()
            if (clean.isNotEmpty() && defaults.contains(clean) && !cleaned.contains(clean)) {
                cleaned.add(clean)
            }
        }
        for (d in defaults) {
            if (!cleaned.contains(d)) cleaned.add(d)
        }
        val arr = JSONArray()
        for (c in cleaned) arr.put(c)
        prefs(context).edit().putString(KEY_CATEGORY_ORDER, arr.toString()).apply()
        NotificationParser.CATEGORIES = cleaned
    }

    fun moveCategory(context: Context, category: String, delta: Int): Boolean {
        val list = getCategories(context).toMutableList()
        val idx = list.indexOf(category)
        if (!moveByDelta(list, idx, delta)) return false
        saveCategoryOrder(context, list)
        return true
    }

    fun moveCategoryToEdge(context: Context, category: String, toTop: Boolean): Boolean {
        val list = getCategories(context).toMutableList()
        val idx = list.indexOf(category)
        if (!moveToEdge(list, idx, toTop)) return false
        saveCategoryOrder(context, list)
        return true
    }

    // 앱 초기화 시 샘플 규칙 자동 생성 제거
    fun ensureDefaultRules(context: Context) {
        val raw = prefs(context).getString(KEY_AUTO_RULES, null)
        if (raw == null) {
            saveAutoRules(context, emptyList())
        }
    }

    fun getAutoRules(context: Context): List<AutoRule> {
        val raw = prefs(context).getString(KEY_AUTO_RULES, "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<AutoRule>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id", "").ifEmpty { "rule_$i" }
                val kw = obj.optString("keyword", "")
                val ign = obj.optString("ignoreKeywords", "")
                val action = obj.optString("action", "category")
                val cat = obj.optString("category", "기타")
                if (hasAnyKeyword(kw) || hasAnyKeyword(ign)) {
                    list.add(AutoRule(id, kw, ign, action, cat))
                }
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveAutoRules(context: Context, rules: List<AutoRule>) {
        val arr = JSONArray()
        for (r in rules) {
            arr.put(
                JSONObject().apply {
                    put("id", r.id)
                    put("keyword", r.keyword)
                    put("ignoreKeywords", r.ignoreKeywords)
                    put("action", r.action)
                    put("category", r.category)
                }
            )
        }
        prefs(context).edit().putString(KEY_AUTO_RULES, arr.toString()).apply()
    }

    fun addAutoRule(
        context: Context,
        keyword: String,
        ignoreKeywords: String,
        action: String,
        category: String
    ) {
        val list = getAutoRules(context).toMutableList()
        list.add(
            0,
            AutoRule(
                id = "rule_${System.currentTimeMillis()}",
                keyword = keyword,
                ignoreKeywords = ignoreKeywords,
                action = action,
                category = category
            )
        )
        saveAutoRules(context, list)
    }

    fun updateAutoRule(
        context: Context,
        id: String,
        keyword: String,
        ignoreKeywords: String,
        action: String,
        category: String
    ) {
        val list = getAutoRules(context).map {
            if (it.id == id) {
                it.copy(
                    keyword = keyword,
                    ignoreKeywords = ignoreKeywords,
                    action = action,
                    category = category
                )
            } else {
                it
            }
        }
        saveAutoRules(context, list)
    }

    fun removeAutoRule(context: Context, id: String) {
        val list = getAutoRules(context).filterNot { it.id == id }
        saveAutoRules(context, list)
    }

    fun moveAutoRule(context: Context, id: String, delta: Int): Boolean {
        val list = getAutoRules(context).toMutableList()
        val idx = list.indexOfFirst { it.id == id }
        if (!moveByDelta(list, idx, delta)) return false
        saveAutoRules(context, list)
        return true
    }

    fun moveAutoRuleToEdge(context: Context, id: String, toTop: Boolean): Boolean {
        val list = getAutoRules(context).toMutableList()
        val idx = list.indexOfFirst { it.id == id }
        if (!moveToEdge(list, idx, toTop)) return false
        saveAutoRules(context, list)
        return true
    }

    private fun migrateLegacyTextMode(raw: String): String {
        val m = raw.trim().uppercase(Locale.KOREA)
        return if (m.isEmpty() || m == "AUTO") "NONE" else m
    }

    private fun migrateLegacyAmountMode(raw: String): String {
        val m = raw.trim().uppercase(Locale.KOREA)
        return if (m.isEmpty() || m == "AUTO") "FIRST" else m
    }

    private fun migrateLegacyTimeMode(raw: String): String {
        val m = raw.trim().uppercase(Locale.KOREA)
        return if (m.isEmpty() || m == "AUTO") "RECEIPT_TIME" else m
    }

    // ===== [LedgerStorage.kt 1/3 끝 · 바로 아래 새 줄에 2/3를 이어서 붙여넣으세요] =====
    // ===== [LedgerStorage.kt 2/3 시작] =====

    fun getParserTemplates(context: Context): List<ParserTemplate> {
        val raw = prefs(context).getString(KEY_PARSER_TEMPLATES, "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<ParserTemplate>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                list.add(
                    ParserTemplate(
                        id = obj.optString("id", "tpl_$i"),
                        name = obj.optString("name", "규칙 ${i + 1}"),
                        includeWords = obj.optString("includeWords", ""),
                        excludeWords = obj.optString("excludeWords", ""),
                        itemExcludeWords = obj.optString("itemExcludeWords", ""),
                        itemNameIgnoreWords = obj.optString("itemNameIgnoreWords", ""),
                        actionType = obj.optString("actionType", "exp"),
                        category = obj.optString("category", "기타"),
                        isPendingPayment = obj.optBoolean("isPendingPayment", false),
                        multiItemEnabled = obj.optBoolean("multiItemEnabled", true),
                        multiItemBlockEnd = obj.optString("multiItemBlockEnd", ""),
                        excludeExtractedItems = obj.optBoolean("excludeExtractedItems", true),
                        extractionOrder = obj.optString(
                            "extractionOrder",
                            "ITEMS,ITEM_AMOUNT,ITEM_QUANTITY,AMOUNT,QUANTITY,TIME,TITLE,MERCHANT,FROM_ACCOUNT,PAYMENT_METHOD,TO_ACCOUNT"
                        ),
                        titleMode = migrateLegacyTextMode(obj.optString("titleMode", "NONE")),
                        titleValue = obj.optString("titleValue", ""),
                        titleStart = obj.optString("titleStart", ""),
                        titleEnd = obj.optString("titleEnd", ""),
                        merchantMode = migrateLegacyTextMode(obj.optString("merchantMode", "NONE")),
                        merchantValue = obj.optString("merchantValue", ""),
                        merchantStart = obj.optString("merchantStart", ""),
                        merchantEnd = obj.optString("merchantEnd", ""),
                        fromAccountMode = migrateLegacyTextMode(obj.optString("fromAccountMode", "NONE")),
                        fromAccountValue = obj.optString("fromAccountValue", ""),
                        fromAccountStart = obj.optString("fromAccountStart", ""),
                        fromAccountEnd = obj.optString("fromAccountEnd", ""),
                        paymentMethodMode = migrateLegacyTextMode(obj.optString("paymentMethodMode", "NONE")),
                        paymentMethodValue = obj.optString("paymentMethodValue", ""),
                        paymentMethodStart = obj.optString("paymentMethodStart", ""),
                        paymentMethodEnd = obj.optString("paymentMethodEnd", ""),
                        toAccountMode = migrateLegacyTextMode(obj.optString("toAccountMode", "NONE")),
                        toAccountValue = obj.optString("toAccountValue", ""),
                        toAccountStart = obj.optString("toAccountStart", ""),
                        toAccountEnd = obj.optString("toAccountEnd", ""),
                        itemMode = migrateLegacyTextMode(obj.optString("itemMode", "NONE")),
                        itemValue = obj.optString("itemValue", ""),
                        itemStart = obj.optString("itemStart", ""),
                        itemEnd = obj.optString("itemEnd", ""),
                        itemQuantityMode = migrateLegacyTextMode(obj.optString("itemQuantityMode", "NONE")),
                        itemQuantityValue = obj.optString("itemQuantityValue", ""),
                        itemQuantityStart = obj.optString("itemQuantityStart", ""),
                        itemQuantityEnd = obj.optString("itemQuantityEnd", ""),
                        itemAmountMode = migrateLegacyAmountMode(obj.optString("itemAmountMode", "FIRST")),
                        itemAmountValue = obj.optString("itemAmountValue", ""),
                        itemAmountStart = obj.optString("itemAmountStart", ""),
                        itemAmountEnd = obj.optString("itemAmountEnd", ""),
                        amountMode = migrateLegacyAmountMode(obj.optString("amountMode", "FIRST")),
                        amountValue = obj.optString("amountValue", ""),
                        amountStart = obj.optString("amountStart", ""),
                        amountEnd = obj.optString("amountEnd", ""),
                        quantityMode = migrateLegacyTextMode(obj.optString("quantityMode", "NONE")),
                        quantityValue = obj.optString("quantityValue", ""),
                        quantityStart = obj.optString("quantityStart", ""),
                        quantityEnd = obj.optString("quantityEnd", ""),
                        timeMode = migrateLegacyTimeMode(obj.optString("timeMode", "RECEIPT_TIME")),
                        timeValue = obj.optString("timeValue", ""),
                        timeStart = obj.optString("timeStart", ""),
                        timeEnd = obj.optString("timeEnd", "")
                    )
                )
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveParserTemplates(context: Context, list: List<ParserTemplate>) {
        val arr = JSONArray()
        for (t in list) {
            arr.put(
                JSONObject().apply {
                    put("id", t.id)
                    put("name", t.name)
                    put("includeWords", t.includeWords)
                    put("excludeWords", t.excludeWords)
                    put("itemExcludeWords", t.itemExcludeWords)
                    put("itemNameIgnoreWords", t.itemNameIgnoreWords)
                    put("actionType", t.actionType)
                    put("category", t.category)
                    put("isPendingPayment", t.isPendingPayment)
                    put("multiItemEnabled", t.multiItemEnabled)
                    put("multiItemBlockEnd", t.multiItemBlockEnd)
                    put("excludeExtractedItems", t.excludeExtractedItems)
                    put("extractionOrder", t.extractionOrder)
                    put("titleMode", t.titleMode)
                    put("titleValue", t.titleValue)
                    put("titleStart", t.titleStart)
                    put("titleEnd", t.titleEnd)
                    put("merchantMode", t.merchantMode)
                    put("merchantValue", t.merchantValue)
                    put("merchantStart", t.merchantStart)
                    put("merchantEnd", t.merchantEnd)
                    put("fromAccountMode", t.fromAccountMode)
                    put("fromAccountValue", t.fromAccountValue)
                    put("fromAccountStart", t.fromAccountStart)
                    put("fromAccountEnd", t.fromAccountEnd)
                    put("paymentMethodMode", t.paymentMethodMode)
                    put("paymentMethodValue", t.paymentMethodValue)
                    put("paymentMethodStart", t.paymentMethodStart)
                    put("paymentMethodEnd", t.paymentMethodEnd)
                    put("toAccountMode", t.toAccountMode)
                    put("toAccountValue", t.toAccountValue)
                    put("toAccountStart", t.toAccountStart)
                    put("toAccountEnd", t.toAccountEnd)
                    put("itemMode", t.itemMode)
                    put("itemValue", t.itemValue)
                    put("itemStart", t.itemStart)
                    put("itemEnd", t.itemEnd)
                    put("itemQuantityMode", t.itemQuantityMode)
                    put("itemQuantityValue", t.itemQuantityValue)
                    put("itemQuantityStart", t.itemQuantityStart)
                    put("itemQuantityEnd", t.itemQuantityEnd)
                    put("itemAmountMode", t.itemAmountMode)
                    put("itemAmountValue", t.itemAmountValue)
                    put("itemAmountStart", t.itemAmountStart)
                    put("itemAmountEnd", t.itemAmountEnd)
                    put("amountMode", t.amountMode)
                    put("amountValue", t.amountValue)
                    put("amountStart", t.amountStart)
                    put("amountEnd", t.amountEnd)
                    put("quantityMode", t.quantityMode)
                    put("quantityValue", t.quantityValue)
                    put("quantityStart", t.quantityStart)
                    put("quantityEnd", t.quantityEnd)
                    put("timeMode", t.timeMode)
                    put("timeValue", t.timeValue)
                    put("timeStart", t.timeStart)
                    put("timeEnd", t.timeEnd)
                }
            )
        }
        prefs(context).edit().putString(KEY_PARSER_TEMPLATES, arr.toString()).apply()
    }

    fun addParserTemplate(context: Context, tpl: ParserTemplate) {
        val list = getParserTemplates(context).toMutableList()
        val newId = if (tpl.id.isBlank()) "tpl_${System.currentTimeMillis()}" else tpl.id
        list.add(0, tpl.copy(id = newId))
        saveParserTemplates(context, list)
    }

    fun updateParserTemplate(context: Context, tpl: ParserTemplate) {
        val list = getParserTemplates(context).map {
            if (it.id == tpl.id) tpl else it
        }
        saveParserTemplates(context, list)
    }

    fun removeParserTemplate(context: Context, id: String) {
        val list = getParserTemplates(context).filterNot { it.id == id }
        saveParserTemplates(context, list)
    }

    fun moveParserTemplate(context: Context, id: String, delta: Int): Boolean {
        val list = getParserTemplates(context).toMutableList()
        val idx = list.indexOfFirst { it.id == id }
        if (!moveByDelta(list, idx, delta)) return false
        saveParserTemplates(context, list)
        return true
    }

    fun moveParserTemplateToEdge(context: Context, id: String, toTop: Boolean): Boolean {
        val list = getParserTemplates(context).toMutableList()
        val idx = list.indexOfFirst { it.id == id }
        if (!moveToEdge(list, idx, toTop)) return false
        saveParserTemplates(context, list)
        return true
    }

    fun getUnmatchedAlerts(context: Context): List<UnmatchedAlertItem> {
        val raw = prefs(context).getString(KEY_UNMATCHED_ALERTS, "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<UnmatchedAlertItem>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                list.add(
                    UnmatchedAlertItem(
                        id = obj.optString("id", "unm_$i"),
                        packageName = obj.optString("packageName", ""),
                        title = obj.optString("title", ""),
                        body = obj.optString("body", ""),
                        timestamp = obj.optLong("timestamp", 0L)
                    )
                )
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveUnmatchedAlerts(context: Context, list: List<UnmatchedAlertItem>) {
        val arr = JSONArray()
        for (item in list.take(100)) {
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

    fun addUnmatchedAlert(context: Context, packageName: String, title: String, body: String, timestamp: Long) {
        val cleanTitle = title.trim()
        val cleanBody = body.trim()
        if (cleanTitle.isEmpty() && cleanBody.isEmpty()) return
        val current = getUnmatchedAlerts(context).toMutableList()
        if (current.any { it.title == cleanTitle && it.body == cleanBody && kotlin.math.abs(it.timestamp - timestamp) < 5000L }) {
            return
        }
        current.add(
            0,
            UnmatchedAlertItem(
                id = "unm_${System.currentTimeMillis()}_${current.size}",
                packageName = packageName,
                title = cleanTitle,
                body = cleanBody,
                timestamp = timestamp
            )
        )
        saveUnmatchedAlerts(context, current)
    }

    fun removeUnmatchedAlert(context: Context, id: String) {
        val next = getUnmatchedAlerts(context).filterNot { it.id == id }
        saveUnmatchedAlerts(context, next)
    }

    fun clearUnmatchedAlerts(context: Context) {
        saveUnmatchedAlerts(context, emptyList())
    }

    fun getIgnoredAlerts(context: Context): List<IgnoredAlertItem> {
        val raw = prefs(context).getString(KEY_IGNORED_ALERTS, "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<IgnoredAlertItem>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                list.add(
                    IgnoredAlertItem(
                        id = obj.optString("id", "ign_$i"),
                        packageName = obj.optString("packageName", ""),
                        title = obj.optString("title", ""),
                        body = obj.optString("body", ""),
                        timestamp = obj.optLong("timestamp", 0L)
                    )
                )
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveIgnoredAlerts(context: Context, list: List<IgnoredAlertItem>) {
        val arr = JSONArray()
        for (item in list.take(200)) {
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
        prefs(context).edit().putString(KEY_IGNORED_ALERTS, arr.toString()).apply()
    }

    fun addIgnoredAlert(context: Context, packageName: String, title: String, body: String, timestamp: Long) {
        val cleanTitle = title.trim()
        val cleanBody = body.trim()
        if (cleanTitle.isEmpty() && cleanBody.isEmpty()) return
        val current = getIgnoredAlerts(context).toMutableList()
        if (current.any { it.title == cleanTitle && it.body == cleanBody && kotlin.math.abs(it.timestamp - timestamp) < 5000L }) {
            return
        }
        current.add(
            0,
            IgnoredAlertItem(
                id = "ign_${System.currentTimeMillis()}_${current.size}",
                packageName = packageName,
                title = cleanTitle,
                body = cleanBody,
                timestamp = timestamp
            )
        )
        saveIgnoredAlerts(context, current)
    }

    fun removeIgnoredAlert(context: Context, id: String) {
        val next = getIgnoredAlerts(context).filterNot { it.id == id }
        saveIgnoredAlerts(context, next)
    }

    fun clearIgnoredAlerts(context: Context) {
        saveIgnoredAlerts(context, emptyList())
    }

    fun reprocessUnmatchedAlerts(context: Context): Pair<Int, Int> {
        val current = getUnmatchedAlerts(context)
        if (current.isEmpty()) return 0 to 0

        var promoted = 0
        var ignored = 0
        val remaining = mutableListOf<UnmatchedAlertItem>()

        for (item in current) {
            val combined = listOf(item.title, item.body).filter { it.isNotBlank() }.joinToString("\n")
            val decision = NotificationParser.evaluateFilterDecision(context, combined)
            when (decision) {
                FilterDecision.IGNORE -> {
                    addIgnoredAlert(context, item.packageName, item.title, item.body, item.timestamp)
                    ignored += 1
                }
                FilterDecision.PASS -> {
                    val parsed = NotificationParser.parse(context, item.title, item.body)
                    if (parsed.shouldSave && parsed.amount > 0L) {
                        val effectiveTs = parsed.parsedTimestamp
                            ?: if (item.timestamp > 0L) item.timestamp else System.currentTimeMillis()
                        addOrMergeRecord(
                            context = context,
                            type = parsed.type,
                            category = parsed.category,
                            title = parsed.title,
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
                            customTimestamp = effectiveTs,
                            paymentMethod = parsed.paymentMethod,
                            isPending = parsed.isPending,
                            matchedTemplateId = parsed.matchedTemplateId,
                            matchedTemplateName = parsed.matchedTemplateName
                        )
                        promoted += 1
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
        return promoted to ignored
    }

    fun getAccounts(context: Context): List<AccountItem> {
        val raw = prefs(context).getString(KEY_ACCOUNTS, "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<AccountItem>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                list.add(
                    AccountItem(
                        id = obj.optString("id", "acc_$i"),
                        name = obj.optString("name", "통장"),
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

    private fun saveAccounts(context: Context, list: List<AccountItem>) {
        val arr = JSONArray()
        for (a in list) {
            arr.put(
                JSONObject().apply {
                    put("id", a.id)
                    put("name", a.name)
                    put("institution", a.institution)
                    put("initialBalance", a.initialBalance)
                    put("keywords", a.keywords)
                    put("autoTransferNote", a.autoTransferNote)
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
        autoTransferNote: String
    ) {
        val list = getAccounts(context).toMutableList()
        list.add(
            AccountItem(
                id = "acc_${System.currentTimeMillis()}",
                name = name.trim(),
                institution = institution.trim(),
                initialBalance = initialBalance,
                keywords = keywords.trim(),
                autoTransferNote = autoTransferNote.trim()
            )
        )
        saveAccounts(context, list)
    }

    fun updateAccount(
        context: Context,
        id: String,
        name: String,
        institution: String,
        initialBalance: Long,
        keywords: String,
        autoTransferNote: String
    ) {
        val list = getAccounts(context).map {
            if (it.id == id) {
                it.copy(
                    name = name.trim(),
                    institution = institution.trim(),
                    initialBalance = initialBalance,
                    keywords = keywords.trim(),
                    autoTransferNote = autoTransferNote.trim()
                )
            } else {
                it
            }
        }
        saveAccounts(context, list)
    }

    fun removeAccount(context: Context, id: String) {
        val list = getAccounts(context).filterNot { it.id == id }
        saveAccounts(context, list)
    }

    fun moveAccount(context: Context, id: String, delta: Int): Boolean {
        val list = getAccounts(context).toMutableList()
        val idx = list.indexOfFirst { it.id == id }
        if (!moveByDelta(list, idx, delta)) return false
        saveAccounts(context, list)
        return true
    }

    fun moveAccountToEdge(context: Context, id: String, toTop: Boolean): Boolean {
        val list = getAccounts(context).toMutableList()
        val idx = list.indexOfFirst { it.id == id }
        if (!moveToEdge(list, idx, toTop)) return false
        saveAccounts(context, list)
        return true
    }

    fun getCards(context: Context): List<CardItem> {
        val raw = prefs(context).getString(KEY_CARDS, "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<CardItem>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                list.add(
                    CardItem(
                        id = obj.optString("id", "card_$i"),
                        name = obj.optString("name", "카드"),
                        issuer = obj.optString("issuer", ""),
                        cardType = obj.optString("cardType", "credit"),
                        paymentDay = obj.optInt("paymentDay", 14),
                        linkedAccountId = obj.optString("linkedAccountId", ""),
                        keywords = obj.optString("keywords", "")
                    )
                )
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveCards(context: Context, list: List<CardItem>) {
        val arr = JSONArray()
        for (c in list) {
            arr.put(
                JSONObject().apply {
                    put("id", c.id)
                    put("name", c.name)
                    put("issuer", c.issuer)
                    put("cardType", c.cardType)
                    put("paymentDay", c.paymentDay)
                    put("linkedAccountId", c.linkedAccountId)
                    put("keywords", c.keywords)
                }
            )
        }
        prefs(context).edit().putString(KEY_CARDS, arr.toString()).apply()
    }

    fun addCard(
        context: Context,
        name: String,
        issuer: String,
        cardType: String,
        paymentDay: Int,
        linkedAccountId: String,
        keywords: String
    ) {
        val list = getCards(context).toMutableList()
        list.add(
            CardItem(
                id = "card_${System.currentTimeMillis()}",
                name = name.trim(),
                issuer = issuer.trim(),
                cardType = cardType.ifBlank { "credit" },
                paymentDay = paymentDay,
                linkedAccountId = linkedAccountId.trim(),
                keywords = keywords.trim().ifEmpty { name.trim() }
            )
        )
        saveCards(context, list)
    }

    fun updateCard(
        context: Context,
        id: String,
        name: String,
        issuer: String,
        cardType: String,
        paymentDay: Int,
        linkedAccountId: String,
        keywords: String
    ) {
        val list = getCards(context).map {
            if (it.id == id) {
                it.copy(
                    name = name.trim(),
                    issuer = issuer.trim(),
                    cardType = cardType.ifBlank { "credit" },
                    paymentDay = paymentDay,
                    linkedAccountId = linkedAccountId.trim(),
                    keywords = keywords.trim().ifEmpty { name.trim() }
                )
            } else {
                it
            }
        }
        saveCards(context, list)
    }

    fun removeCard(context: Context, id: String) {
        val list = getCards(context).filterNot { it.id == id }
        saveCards(context, list)
    }

    fun moveCard(context: Context, id: String, delta: Int): Boolean {
        val list = getCards(context).toMutableList()
        val idx = list.indexOfFirst { it.id == id }
        if (!moveByDelta(list, idx, delta)) return false
        saveCards(context, list)
        return true
    }

    fun moveCardToEdge(context: Context, id: String, toTop: Boolean): Boolean {
        val list = getCards(context).toMutableList()
        val idx = list.indexOfFirst { it.id == id }
        if (!moveToEdge(list, idx, toTop)) return false
        saveCards(context, list)
        return true
    }

    fun calculateAccountSummary(context: Context, account: AccountItem): AccountFlowSummary {
        val kwList = (account.keywords + "," + account.name + "," + account.institution)
            .split(",", "\n", "|")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

        val linkedCards = getCards(context).filter { it.linkedAccountId == account.id }
        val records = getRecords(context)
        var inflow = 0L
        var outflow = 0L
        val matched = mutableListOf<JSONObject>()

        for (i in 0 until records.length()) {
            val obj = records.optJSONObject(i) ?: continue
            val type = obj.optString("type", "exp")
            val amount = obj.optLong("amount", 0L)
            val merchant = obj.optString("merchant", obj.optString("desc", ""))
            val fromAcc = obj.optString("fromAccount", "")
            val toAcc = obj.optString("toAccount", "")
            val payMethod = obj.optString("paymentMethod", "")
            val raw = obj.optString("raw", "")

            val fromHay = "$fromAcc $raw".lowercase(Locale.KOREA)
            val toHay = "$toAcc $merchant $raw".lowercase(Locale.KOREA)
            val anyHay = "$merchant $fromAcc $toAcc $raw".lowercase(Locale.KOREA)

            val isFromMatch = kwList.any { matchesWildcardToken(fromHay, it) }
            val isToMatch = kwList.any { matchesWildcardToken(toHay, it) }
            val isAnyMatch = kwList.any { matchesWildcardToken(anyHay, it) }
            val isCardLinkedMatch = linkedCards.any { card ->
                CardScreen.isRecordMatchedToCard(obj, card)
            }

            if (!isFromMatch && !isToMatch && !isAnyMatch && !isCardLinkedMatch) continue

            matched.add(obj)

            val isPending = obj.optBoolean("isPending", false)
            val isCardSettled = obj.optBoolean("cardSettled", false)
            if (isPending || isCardSettled) continue

            when (type) {
                "inc" -> inflow += amount
                "exp" -> outflow += amount
                "trn" -> {
                    if (isFromMatch && !isToMatch) {
                        outflow += amount
                    } else if (isToMatch && !isFromMatch) {
                        inflow += amount
                    } else if (isFromMatch && isToMatch) {
                        val lowerFrom = fromAcc.lowercase(Locale.KOREA)
                        val lowerTo = toAcc.lowercase(Locale.KOREA)
                        val directFrom = kwList.any { matchesWildcardToken(lowerFrom, it) }
                        val directTo = kwList.any { matchesWildcardToken(lowerTo, it) }
                        if (directFrom && !directTo) {
                            outflow += amount
                        } else if (directTo && !directFrom) {
                            inflow += amount
                        }
                    } else if (payMethod.isNotEmpty() && isCardLinkedMatch) {
                        outflow += amount
                    }
                }
            }
        }

        val balance = account.initialBalance + inflow - outflow
        return AccountFlowSummary(
            balance = balance,
            inflow = inflow,
            outflow = outflow,
            matchedRecords = matched
        )
    }

    // ===== [LedgerStorage.kt 2/3 끝 · 바로 아래 새 줄에 3/3을 이어서 붙여넣으세요] =====
    // ===== [LedgerStorage.kt 3/3 시작 · 마지막 조각] =====

    // 앱 초기화 시 기본 고정비 자동 생성 제거
    fun getFixedExpenses(context: Context): List<FixedExpenseItem> {
        val raw = prefs(context).getString(KEY_FIXED_EXPENSES, null)
        if (raw == null) {
            saveFixedExpenses(context, emptyList())
            return emptyList()
        }
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<FixedExpenseItem>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val legacyDay = obj.optInt("payDay", 1)
                val sDay = if (obj.has("startDay")) obj.optInt("startDay", legacyDay) else legacyDay
                val eDay = if (obj.has("endDay")) obj.optInt("endDay", sDay) else sDay
                val actionType = obj.optString("actionType", "exp")
                val defaultCat = when (actionType) {
                    "inc" -> "수입"
                    else -> "고정 지출"
                }
                list.add(
                    FixedExpenseItem(
                        id = obj.optString("id", "fe_$i"),
                        title = obj.optString("title", "고정비"),
                        startDay = sDay,
                        endDay = eDay,
                        amount = obj.optLong("amount", 0L),
                        keyword = obj.optString("keyword", ""),
                        actionType = actionType,
                        category = obj.optString("category", defaultCat).ifBlank { defaultCat },
                        merchant = obj.optString("merchant", ""),
                        fromAccount = obj.optString("fromAccount", ""),
                        toAccount = obj.optString("toAccount", ""),
                        excludeWords = obj.optString("excludeWords", ""),
                        amountMode = obj.optString("amountMode", "FIXED")
                    )
                )
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveFixedExpenses(context: Context, list: List<FixedExpenseItem>) {
        val arr = JSONArray()
        for (item in list) {
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("title", item.title)
                    put("startDay", item.startDay)
                    put("endDay", item.endDay)
                    put("payDay", item.startDay)
                    put("amount", item.amount)
                    put("keyword", item.keyword)
                    put("actionType", item.actionType)
                    put("category", item.category)
                    put("merchant", item.merchant)
                    put("fromAccount", item.fromAccount)
                    put("toAccount", item.toAccount)
                    put("excludeWords", item.excludeWords)
                    put("amountMode", item.amountMode)
                }
            )
        }
        prefs(context).edit().putString(KEY_FIXED_EXPENSES, arr.toString()).apply()
    }

    fun addFixedExpense(context: Context, item: FixedExpenseItem) {
        val list = getFixedExpenses(context).toMutableList()
        val newId = if (item.id.isBlank()) "fe_${System.currentTimeMillis()}" else item.id
        val cleanTitle = item.title.trim()
        val defaultCat = if (item.actionType == "inc") "수입" else "고정 지출"
        list.add(
            item.copy(
                id = newId,
                title = cleanTitle,
                keyword = if (hasAnyKeyword(item.keyword)) item.keyword else encodeKeywordGroups(listOf(listOf(cleanTitle))),
                category = item.category.trim().ifEmpty { defaultCat },
                merchant = item.merchant.trim(),
                fromAccount = item.fromAccount.trim(),
                toAccount = item.toAccount.trim(),
                excludeWords = item.excludeWords
            )
        )
        saveFixedExpenses(context, list)
    }

    fun addFixedExpense(
        context: Context,
        title: String,
        startDay: Int,
        endDay: Int,
        amount: Long,
        keyword: String
    ) {
        addFixedExpense(
            context = context,
            item = FixedExpenseItem(
                id = "fe_${System.currentTimeMillis()}",
                title = title.trim(),
                startDay = startDay,
                endDay = endDay,
                amount = amount,
                keyword = keyword.ifBlank { title.trim() }
            )
        )
    }

    fun updateFixedExpense(context: Context, item: FixedExpenseItem) {
        val cleanTitle = item.title.trim()
        val defaultCat = if (item.actionType == "inc") "수입" else "고정 지출"
        val list = getFixedExpenses(context).map {
            if (it.id == item.id) {
                item.copy(
                    title = cleanTitle,
                    keyword = if (hasAnyKeyword(item.keyword)) item.keyword else encodeKeywordGroups(listOf(listOf(cleanTitle))),
                    category = item.category.trim().ifEmpty { defaultCat },
                    merchant = item.merchant.trim(),
                    fromAccount = item.fromAccount.trim(),
                    toAccount = item.toAccount.trim(),
                    excludeWords = item.excludeWords
                )
            } else {
                it
            }
        }
        saveFixedExpenses(context, list)
    }

    fun updateFixedExpense(
        context: Context,
        id: String,
        title: String,
        startDay: Int,
        endDay: Int,
        amount: Long,
        keyword: String
    ) {
        val list = getFixedExpenses(context).map {
            if (it.id == id) {
                it.copy(
                    title = title.trim(),
                    startDay = startDay,
                    endDay = endDay,
                    amount = amount,
                    keyword = keyword.ifBlank { title.trim() }
                )
            } else {
                it
            }
        }
        saveFixedExpenses(context, list)
    }

    fun removeFixedExpense(context: Context, id: String) {
        val list = getFixedExpenses(context).filterNot { it.id == id }
        saveFixedExpenses(context, list)
    }

    fun moveFixedExpense(context: Context, id: String, delta: Int): Boolean {
        val list = getFixedExpenses(context).toMutableList()
        val idx = list.indexOfFirst { it.id == id }
        if (!moveByDelta(list, idx, delta)) return false
        saveFixedExpenses(context, list)
        return true
    }

    fun moveFixedExpenseToEdge(context: Context, id: String, toTop: Boolean): Boolean {
        val list = getFixedExpenses(context).toMutableList()
        val idx = list.indexOfFirst { it.id == id }
        if (!moveToEdge(list, idx, toTop)) return false
        saveFixedExpenses(context, list)
        return true
    }

    fun swapFixedExpenses(context: Context, idA: String, idB: String): Boolean {
        if (idA == idB) return false
        val list = getFixedExpenses(context).toMutableList()
        val idxA = list.indexOfFirst { it.id == idA }
        val idxB = list.indexOfFirst { it.id == idB }
        if (idxA !in list.indices || idxB !in list.indices) return false
        val tmp = list[idxA]
        list[idxA] = list[idxB]
        list[idxB] = tmp
        saveFixedExpenses(context, list)
        return true
    }

    fun saveEmailConfig(context: Context, provider: String, address: String, password: String) {
        prefs(context).edit()
            .putString(KEY_EMAIL_PROVIDER, provider)
            .putString(KEY_EMAIL_ADDRESS, address.trim())
            .putString(KEY_EMAIL_PASSWORD, password.trim())
            .apply()
    }

    fun getEmailProvider(context: Context): String =
        prefs(context).getString(KEY_EMAIL_PROVIDER, "gmail") ?: "gmail"

    fun getEmailAddress(context: Context): String =
        prefs(context).getString(KEY_EMAIL_ADDRESS, "") ?: ""

    fun getEmailPassword(context: Context): String =
        prefs(context).getString(KEY_EMAIL_PASSWORD, "") ?: ""

    fun ensureDefaultEmailPeriod(context: Context) {
        val p = prefs(context)
        if (!p.contains(KEY_EMAIL_PERIOD_START) || !p.contains(KEY_EMAIL_PERIOD_END)) {
            val nowCal = Calendar.getInstance()
            val y = nowCal.get(Calendar.YEAR)
            val m = nowCal.get(Calendar.MONTH)
            val d = nowCal.get(Calendar.DAY_OF_MONTH)
            val start = Calendar.getInstance().apply {
                set(y, m, d, 0, 0, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            val end = Calendar.getInstance().apply {
                set(y, m, d, 23, 59, 59)
                set(Calendar.MILLISECOND, 999)
            }.timeInMillis
            p.edit()
                .putLong(KEY_EMAIL_PERIOD_START, start)
                .putLong(KEY_EMAIL_PERIOD_END, end)
                .apply()
        }
    }

    fun saveEmailPeriod(context: Context, startMillis: Long, endMillis: Long) {
        prefs(context).edit()
            .putLong(KEY_EMAIL_PERIOD_START, startMillis)
            .putLong(KEY_EMAIL_PERIOD_END, endMillis)
            .apply()
    }

    fun getEmailPeriodStart(context: Context): Long {
        ensureDefaultEmailPeriod(context)
        return prefs(context).getLong(KEY_EMAIL_PERIOD_START, System.currentTimeMillis())
    }

    fun getEmailPeriodEnd(context: Context): Long {
        ensureDefaultEmailPeriod(context)
        return prefs(context).getLong(KEY_EMAIL_PERIOD_END, System.currentTimeMillis())
    }

    fun getEmailPeriodLabel(context: Context): String {
        val fmt = SimpleDateFormat("yyyy.MM.dd", Locale.KOREA)
        return "${fmt.format(Date(getEmailPeriodStart(context)))} ~ ${fmt.format(Date(getEmailPeriodEnd(context)))}"
    }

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

    fun addOrMergeRecord(
        context: Context,
        type: String,
        category: String,
        merchant: String,
        fromAccount: String = "",
        toAccount: String = "",
        balanceInfo: String = "",
        item: String,
        quantity: String,
        amount: Long,
        raw: String,
        itemsJson: String = "[]",
        imagePath: String = "",
        auto: Boolean,
        customTimestamp: Long? = null,
        title: String = "",
        paymentMethod: String = "",
        isPending: Boolean = false,
        cardSettled: Boolean = false,
        matchedTemplateId: String = "",
        matchedTemplateName: String = ""
    ) {
        var resolvedPayMethod = paymentMethod.trim()
        var resolvedPending = isPending
        var resolvedTplId = matchedTemplateId.trim()
        var resolvedTplName = matchedTemplateName.trim()

        if (auto && raw.isNotBlank()) {
            val cached = NotificationParser.peekParsedMeta(raw)
            if (cached != null) {
                if (resolvedPayMethod.isEmpty()) resolvedPayMethod = cached.paymentMethod
                if (!resolvedPending) resolvedPending = cached.isPending
                if (resolvedTplId.isEmpty()) resolvedTplId = cached.matchedTemplateId
                if (resolvedTplName.isEmpty()) resolvedTplName = cached.matchedTemplateName
            }
            if (resolvedTplName.isEmpty()) {
                val matchedTpl = NotificationParser.findMatchingTemplate(getParserTemplates(context), raw)
                if (matchedTpl != null) {
                    resolvedTplId = matchedTpl.id
                    resolvedTplName = matchedTpl.name
                }
            }
        }

        val ts = customTimestamp ?: System.currentTimeMillis()
        val dateStr = SimpleDateFormat("MM/dd HH:mm", Locale.KOREA).format(Date(ts))
        val records = getRecords(context)

        // 이체(trn)는 중복 차단 제거 · 일반 지출·수입만 60초 중복 방지 유지
        if (type != "trn") {
            for (i in 0 until records.length()) {
                val existing = records.optJSONObject(i) ?: continue
                val exTs = existing.optLong("timestamp", 0L)
                val exAmt = existing.optLong("amount", 0L)
                val exType = existing.optString("type", "exp")
                val exMerchant = existing.optString("merchant", existing.optString("desc", "")).trim()

                if (exAmt == amount &&
                    exType == type &&
                    exMerchant == merchant.trim() &&
                    exTs > 0L &&
                    kotlin.math.abs(ts - exTs) <= 60_000L
                ) {
                    return
                }
            }
        }

        val fallbackItemName = title.trim().ifEmpty { merchant.trim().ifEmpty { resolvedTplName.ifEmpty { "결제 내역" } } }
        val (normalizedItemsJson, derivedCat) = ensureSubItemsJson(
            itemsJson = itemsJson,
            fallbackName = fallbackItemName,
            fallbackAmount = amount,
            fallbackCategory = category
        )

        val uniqueId = "${ts}_${records.length()}_${(Math.random() * 1000).toInt()}"
        val newObj = JSONObject().apply {
            put("id", uniqueId)
            put("type", type)
            put("category", derivedCat)
            put("title", title)
            put("merchant", merchant)
            put("desc", merchant)
            put("fromAccount", fromAccount)
            put("paymentMethod", resolvedPayMethod)
            put("toAccount", toAccount)
            put("balanceInfo", balanceInfo)
            put("item", item)
            put("quantity", quantity)
            put("amount", amount)
            put("raw", raw)
            put("itemsJson", normalizedItemsJson)
            put("imagePath", imagePath)
            put("date", dateStr)
            put("timestamp", ts)
            put("auto", auto)
            put("isPending", resolvedPending)
            put("cardSettled", cardSettled)
            put("matchedTemplateId", resolvedTplId)
            put("matchedTemplateName", resolvedTplName)
        }

        val updated = JSONArray()
        updated.put(newObj)
        for (i in 0 until records.length()) {
            updated.put(records.getJSONObject(i))
        }
        saveRecords(context, updated)
    }

    fun addManualRecordWithDate(
        context: Context,
        type: String,
        category: String,
        merchant: String,
        fromAccount: String = "",
        toAccount: String = "",
        item: String,
        quantity: String,
        amount: Long,
        dateStr: String,
        timestamp: Long,
        title: String = "",
        paymentMethod: String = "",
        isPending: Boolean = false,
        cardSettled: Boolean = false,
        itemsJson: String = "[]"
    ) {
        val records = getRecords(context)
        val fallbackItemName = title.trim().ifEmpty { merchant.trim().ifEmpty { "결제 내역" } }
        val (normalizedItemsJson, derivedCat) = ensureSubItemsJson(
            itemsJson = itemsJson,
            fallbackName = fallbackItemName,
            fallbackAmount = amount,
            fallbackCategory = category
        )
        val newObj = JSONObject().apply {
            put("id", "${timestamp}_${records.length()}_${(Math.random() * 1000).toInt()}")
            put("type", type)
            put("category", derivedCat)
            put("title", title)
            put("merchant", merchant)
            put("desc", merchant)
            put("fromAccount", fromAccount)
            put("paymentMethod", paymentMethod.trim())
            put("toAccount", toAccount)
            put("balanceInfo", "")
            put("item", item)
            put("quantity", quantity)
            put("amount", amount)
            put("raw", "")
            put("itemsJson", normalizedItemsJson)
            put("imagePath", "")
            put("date", dateStr)
            put("timestamp", timestamp)
            put("auto", false)
            put("isPending", isPending)
            put("cardSettled", cardSettled)
            put("matchedTemplateId", "")
            put("matchedTemplateName", "")
        }
        val updated = JSONArray()
        updated.put(newObj)
        for (i in 0 until records.length()) {
            updated.put(records.getJSONObject(i))
        }
        saveRecords(context, updated)
    }

    fun updateRecord(
        context: Context,
        id: String,
        type: String,
        category: String,
        merchant: String,
        fromAccount: String = "",
        toAccount: String = "",
        item: String,
        quantity: String,
        amount: Long,
        raw: String,
        imagePath: String,
        dateStr: String? = null,
        timestamp: Long? = null,
        itemsJson: String? = null,
        title: String? = null,
        paymentMethod: String? = null,
        isPending: Boolean? = null,
        cardSettled: Boolean? = null,
        matchedTemplateId: String? = null,
        matchedTemplateName: String? = null
    ) {
        val records = getRecords(context)
        for (i in 0 until records.length()) {
            val obj = records.getJSONObject(i)
            if (obj.optString("id") == id) {
                val effectiveTitle = title ?: obj.optString("title", "")
                val rawItemsJson = itemsJson ?: obj.optString("itemsJson", "[]")
                val fallbackName = effectiveTitle.trim().ifEmpty { merchant.trim().ifEmpty { "결제 내역" } }
                val (normalizedItemsJson, derivedCat) = ensureSubItemsJson(
                    itemsJson = rawItemsJson,
                    fallbackName = fallbackName,
                    fallbackAmount = amount,
                    fallbackCategory = category
                )

                obj.put("type", type)
                obj.put("category", derivedCat)
                if (title != null) obj.put("title", title)
                obj.put("merchant", merchant)
                obj.put("desc", merchant)
                obj.put("fromAccount", fromAccount)
                if (paymentMethod != null) obj.put("paymentMethod", paymentMethod.trim())
                obj.put("toAccount", toAccount)
                obj.put("item", item)
                obj.put("quantity", quantity)
                obj.put("amount", amount)
                obj.put("raw", raw)
                obj.put("imagePath", imagePath)
                if (dateStr != null) obj.put("date", dateStr)
                if (timestamp != null) obj.put("timestamp", timestamp)
                obj.put("itemsJson", normalizedItemsJson)
                if (isPending != null) obj.put("isPending", isPending)
                if (cardSettled != null) obj.put("cardSettled", cardSettled)
                if (matchedTemplateId != null) obj.put("matchedTemplateId", matchedTemplateId.trim())
                if (matchedTemplateName != null) obj.put("matchedTemplateName", matchedTemplateName.trim())
                break
            }
        }
        saveRecords(context, records)
    }

    fun setRecordsPendingState(
        context: Context,
        recordIds: Set<String>,
        isPending: Boolean,
        cardSettled: Boolean
    ): Int {
        if (recordIds.isEmpty()) return 0
        val records = getRecords(context)
        var changed = 0
        for (i in 0 until records.length()) {
            val obj = records.optJSONObject(i) ?: continue
            val id = obj.optString("id", "").trim()
            if (recordIds.contains(id)) {
                obj.put("isPending", isPending)
                obj.put("cardSettled", cardSettled)
                changed += 1
            }
        }
        if (changed > 0) {
            saveRecords(context, records)
        }
        return changed
    }

    fun deleteRecordById(context: Context, id: String) {
        val records = getRecords(context)
        val updated = JSONArray()
        var removedOnce = false
        for (i in 0 until records.length()) {
            val obj = records.getJSONObject(i)
            if (!removedOnce && obj.optString("id") == id) {
                removedOnce = true
                continue
            }
            updated.put(obj)
        }
        saveRecords(context, updated)
    }

    fun getSearchHistory(context: Context): List<String> {
        val raw = prefs(context).getString(KEY_SEARCH_HISTORY, "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val s = arr.optString(i, "").trim()
                if (s.isNotEmpty()) list.add(s)
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun addSearchHistory(context: Context, word: String) {
        val clean = word.trim()
        if (clean.isEmpty()) return
        val current = getSearchHistory(context).toMutableList()
        current.remove(clean)
        current.add(0, clean)
        val arr = JSONArray()
        for (item in current.take(8)) {
            arr.put(item)
        }
        prefs(context).edit().putString(KEY_SEARCH_HISTORY, arr.toString()).apply()
    }

    fun clearSearchHistory(context: Context) {
        prefs(context).edit().putString(KEY_SEARCH_HISTORY, "[]").apply()
    }

    fun saveBitmapToFile(context: Context, bitmap: android.graphics.Bitmap): String {
        return try {
            val dir = java.io.File(context.filesDir, "receipts")
            if (!dir.exists()) dir.mkdirs()
            val file = java.io.File(dir, "img_${System.currentTimeMillis()}.jpg")
            java.io.FileOutputStream(file).use { out ->
                bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, out)
            }
            file.absolutePath
        } catch (_: Exception) {
            ""
        }
    }
}
