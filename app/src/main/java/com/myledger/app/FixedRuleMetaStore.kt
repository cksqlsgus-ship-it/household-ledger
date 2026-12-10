package com.myledger.app

import android.content.Context
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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
    private const val PREF_NAME = "fixed_rule_meta_prefs"
    private const val KEY_MAP = "fixed_rule_meta_map_json"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    private fun loadRoot(context: Context): JSONObject {
        val raw = prefs(context).getString(KEY_MAP, "{}") ?: "{}"
        return try {
            JSONObject(raw)
        } catch (_: Exception) {
            JSONObject()
        }
    }

    private fun saveRoot(context: Context, root: JSONObject) {
        prefs(context).edit().putString(KEY_MAP, root.toString()).apply()
    }

    fun currentYearMonth(): String {
        return SimpleDateFormat("yyyy-MM", Locale.KOREA).format(Date())
    }

    fun getMeta(context: Context, id: String): FixedRuleMeta {
        val key = id.trim()
        if (key.isEmpty()) return FixedRuleMeta()
        val obj = loadRoot(context).optJSONObject(key) ?: return FixedRuleMeta()
        return FixedRuleMeta(
            enabled = obj.optBoolean("enabled", true),
            cycle = obj.optString("cycle", "MONTHLY").ifBlank { "MONTHLY" },
            payMonth = obj.optInt("payMonth", 1).coerceIn(1, 12),
            payHour = obj.optInt("payHour", 9).coerceIn(0, 23),
            payMinute = obj.optInt("payMinute", 0).coerceIn(0, 59),
            preBillKeyword = obj.optString("preBillKeyword", ""),
            expectedAmount = obj.optLong("expectedAmount", 0L).coerceAtLeast(0L),
            expectedYm = obj.optString("expectedYm", "")
        )
    }

    fun saveMeta(context: Context, id: String, meta: FixedRuleMeta) {
        val key = id.trim()
        if (key.isEmpty()) return
        val root = loadRoot(context)
        val obj = JSONObject().apply {
            put("enabled", meta.enabled)
            put("cycle", meta.cycle.ifBlank { "MONTHLY" })
            put("payMonth", meta.payMonth.coerceIn(1, 12))
            put("payHour", meta.payHour.coerceIn(0, 23))
            put("payMinute", meta.payMinute.coerceIn(0, 59))
            put("preBillKeyword", meta.preBillKeyword.trim())
            put("expectedAmount", meta.expectedAmount.coerceAtLeast(0L))
            put("expectedYm", meta.expectedYm.trim())
        }
        root.put(key, obj)
        saveRoot(context, root)
    }

    fun setEnabled(context: Context, id: String, enabled: Boolean) {
        val current = getMeta(context, id)
        saveMeta(context, id, current.copy(enabled = enabled))
    }

    fun removeMeta(context: Context, id: String) {
        val key = id.trim()
        if (key.isEmpty()) return
        val root = loadRoot(context)
        if (root.has(key)) {
            root.remove(key)
            saveRoot(context, root)
        }
    }
}
