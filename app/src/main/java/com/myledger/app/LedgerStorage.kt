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

data class ParserTemplate(
    val id: String,
    val name: String,
    val includeWords: String,
    val excludeWords: String,
    val itemExcludeWords: String = "",
    val itemNameIgnoreWords: String = "",
    val actionType: String,
    val category: String,
    val multiItemEnabled: Boolean = true,
    val multiItemBlockEnd: String = "",
    val excludeExtractedItems: Boolean = true,
    val extractionOrder: String = "ITEMS,ITEM_AMOUNT,ITEM_QUANTITY,AMOUNT,QUANTITY,TIME,MERCHANT,FROM_ACCOUNT,TO_ACCOUNT",
    val merchantMode: String = "AUTO",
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
    val itemMode: String = "AUTO",
    val itemValue: String = "",
    val itemStart: String = "",
    val itemEnd: String = "",
    val itemQuantityMode: String = "AUTO",
    val itemQuantityValue: String = "",
    val itemQuantityStart: String = "",
    val itemQuantityEnd: String = "",
    val itemAmountMode: String = "AUTO",
    val itemAmountValue: String = "",
    val itemAmountStart: String = "",
    val itemAmountEnd: String = "",
    val amountMode: String = "FIRST",
    val amountValue: String = "",
    val amountStart: String = "",
    val amountEnd: String = "",
    val quantityMode: String = "AUTO",
    val quantityValue: String = "",
    val quantityStart: String = "",
    val quantityEnd: String = "",
    val timeMode: String = "AUTO",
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
    val keyword: String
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
    private const val KEY_FIXED_EXPENSES = "fixed_expenses_json"
    private const val KEY_EMAIL_PROVIDER = "email_provider"
    private const val KEY_EMAIL_ADDRESS = "email_address"
    private const val KEY_EMAIL_PASSWORD = "email_password"
    private const val KEY_EMAIL_PERIOD_START = "email_period_start"
    private const val KEY_EMAIL_PERIOD_END = "email_period_end"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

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

    fun ensureDefaultRules(context: Context) {
        val raw = prefs(context).getString(KEY_AUTO_RULES, null)
        if (raw == null) {
            val defaults = listOf(
                AutoRule("default_ignore_ad", "", "광고", "ignore", "기타"),
                AutoRule("default_transfer_lee", "이정현", "", "transfer", "이체/계좌이동"),
                AutoRule("default_pass_pay", "결제", "", "pass", "기타")
            )
            saveAutoRules(context, defaults)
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
                val kw = obj.optString("keyword", "").trim()
                val ign = obj.optString("ignoreKeywords", "").trim()
                val action = obj.optString("action", "category")
                val cat = obj.optString("category", "기타")
                if (kw.isNotEmpty() || ign.isNotEmpty()) {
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
                keyword = keyword.trim(),
                ignoreKeywords = ignoreKeywords.trim(),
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
                    keyword = keyword.trim(),
                    ignoreKeywords = ignoreKeywords.trim(),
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
                        multiItemEnabled = obj.optBoolean("multiItemEnabled", true),
                        multiItemBlockEnd = obj.optString("multiItemBlockEnd", ""),
                        excludeExtractedItems = obj.optBoolean("excludeExtractedItems", true),
                        extractionOrder = obj.optString(
                            "extractionOrder",
                            "ITEMS,ITEM_AMOUNT,ITEM_QUANTITY,AMOUNT,QUANTITY,TIME,MERCHANT,FROM_ACCOUNT,TO_ACCOUNT"
                        ),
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
                        itemQuantityMode = obj.optString("itemQuantityMode", "AUTO"),
                        itemQuantityValue = obj.optString("itemQuantityValue", ""),
                        itemQuantityStart = obj.optString("itemQuantityStart", ""),
                        itemQuantityEnd = obj.optString("itemQuantityEnd", ""),
                        itemAmountMode = obj.optString("itemAmountMode", "AUTO"),
                        itemAmountValue = obj.optString("itemAmountValue", ""),
                        itemAmountStart = obj.optString("itemAmountStart", ""),
                        itemAmountEnd = obj.optString("itemAmountEnd", ""),
                        amountMode = obj.optString("amountMode", "FIRST"),
                        amountValue = obj.optString("amountValue", ""),
                        amountStart = obj.optString("amountStart", ""),
                        amountEnd = obj.optString("amountEnd", ""),
                        quantityMode = obj.optString("quantityMode", "AUTO"),
                        quantityValue = obj.optString("quantityValue", ""),
                        quantityStart = obj.optString("quantityStart", ""),
                        quantityEnd = obj.optString("quantityEnd", ""),
                        timeMode = obj.optString("timeMode", "AUTO"),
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
                    put("multiItemEnabled", t.multiItemEnabled)
                    put("multiItemBlockEnd", t.multiItemBlockEnd)
                    put("excludeExtractedItems", t.excludeExtractedItems)
                    put("extractionOrder", t.extractionOrder)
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
        val next = getUnmatchedAlerts(context).filterNot { it
