package com.example.core.terminal

import android.content.Context
import org.json.JSONArray

/**
 * Lightweight SharedPreferences store for terminal font size, theme, and command history.
 */
class TerminalPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("jermux_term_prefs", Context.MODE_PRIVATE)

    var themeId: String
        get() = prefs.getString("theme_id", "termux_black") ?: "termux_black"
        set(value) = prefs.edit().putString("theme_id", value).apply()

    var fontSizeSp: Float
        get() = prefs.getFloat("font_size_sp", 13.5f).coerceIn(10f, 22f)
        set(value) = prefs.edit().putFloat("font_size_sp", value.coerceIn(10f, 22f)).apply()

    fun loadHistory(): List<String> {
        val raw = prefs.getString("history_json", null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val item = arr.optString(i)
                    if (item.isNotBlank()) add(item)
                }
            }
        }.getOrDefault(emptyList())
    }

    fun saveHistory(items: List<String>) {
        val arr = JSONArray()
        items.take(200).forEach { arr.put(it) }
        prefs.edit().putString("history_json", arr.toString()).apply()
    }
}
