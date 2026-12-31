package com.filo.filemanager.search

import android.content.Context
import com.filo.filemanager.ui.expressive.SmartSearchFilter
import org.json.JSONArray
import org.json.JSONObject

object SearchHistoryStore {
    private const val PREFS_NAME = "filo_search_store"
    private const val KEY_HISTORY = "search_history_json"
    private const val KEY_PRESETS = "search_presets_json"
    private const val MAX_HISTORY = 15
    private const val MAX_PRESETS = 12
    private const val MIN_QUERY_LENGTH = 2

    fun getHistory(context: Context): List<String> {
        val raw = prefs(context).getString(KEY_HISTORY, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val q = arr.optString(i).trim()
                    if (q.length >= MIN_QUERY_LENGTH) add(q)
                }
            }.take(MAX_HISTORY)
        }.getOrDefault(emptyList())
    }

    fun addQuery(context: Context, query: String) {
        val cleaned = query.trim()
        if (cleaned.length < MIN_QUERY_LENGTH) return
        val existing = getHistory(context).filterNot { it.equals(cleaned, ignoreCase = true) }
        val updated = (listOf(cleaned) + existing).take(MAX_HISTORY)
        val arr = JSONArray()
        updated.forEach { arr.put(it) }
        prefs(context).edit().putString(KEY_HISTORY, arr.toString()).apply()
    }

    fun removeQuery(context: Context, query: String) {
        val target = query.trim()
        if (target.isEmpty()) return
        val updated = getHistory(context).filterNot { it.equals(target, ignoreCase = true) }
        val arr = JSONArray()
        updated.forEach { arr.put(it) }
        prefs(context).edit().putString(KEY_HISTORY, arr.toString()).apply()
    }

    fun clearHistory(context: Context) {
        prefs(context).edit().remove(KEY_HISTORY).apply()
    }

    fun getPresets(context: Context): List<SavedSearchPreset> {
        val raw = prefs(context).getString(KEY_PRESETS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id").trim()
                    val name = o.optString("name").trim()
                    if (id.isEmpty() || name.isEmpty()) continue
                    val fObj = o.optJSONObject("filter")
                    val filter = SmartSearchFilter(
                        minSizeBytes = fObj?.takeIf { it.has("minSizeBytes") && !it.isNull("minSizeBytes") }
                            ?.optLong("minSizeBytes")
                            ?.takeIf { it > 0L },
                        maxAgeDays = fObj?.takeIf { it.has("maxAgeDays") && !it.isNull("maxAgeDays") }
                            ?.optInt("maxAgeDays")
                            ?.takeIf { it > 0 },
                        extensionGroup = fObj?.optString("extensionGroup")?.takeIf { it.isNotBlank() },
                        searchInsideText = fObj?.optBoolean("searchInsideText", false) ?: false,
                        includePdf = fObj?.optBoolean("includePdf", false) ?: false
                    )
                    add(
                        SavedSearchPreset(
                            id = id,
                            name = name,
                            query = o.optString("query", ""),
                            filter = filter
                        )
                    )
                }
            }.take(MAX_PRESETS)
        }.getOrDefault(emptyList())
    }

    fun savePreset(context: Context, preset: SavedSearchPreset) {
        val cleanedId = preset.id.trim()
        val cleanedName = preset.name.trim()
        if (cleanedId.isEmpty() || cleanedName.isEmpty()) return
        val normalized = preset.copy(id = cleanedId, name = cleanedName, query = preset.query.trim())
        val existing = getPresets(context).filterNot { it.id == cleanedId }
        val updated = (listOf(normalized) + existing).take(MAX_PRESETS)
        persistPresets(context, updated)
    }

    fun deletePreset(context: Context, id: String) {
        val updated = getPresets(context).filterNot { it.id == id }
        persistPresets(context, updated)
    }

    private fun persistPresets(context: Context, presets: List<SavedSearchPreset>) {
        val arr = JSONArray()
        presets.forEach { preset ->
            val filterObj = JSONObject().apply {
                if (preset.filter.minSizeBytes != null) put("minSizeBytes", preset.filter.minSizeBytes)
                if (preset.filter.maxAgeDays != null) put("maxAgeDays", preset.filter.maxAgeDays)
                if (!preset.filter.extensionGroup.isNullOrBlank()) put("extensionGroup", preset.filter.extensionGroup)
                put("searchInsideText", preset.filter.searchInsideText)
                put("includePdf", preset.filter.includePdf)
            }
            arr.put(
                JSONObject().apply {
                    put("id", preset.id)
                    put("name", preset.name)
                    put("query", preset.query)
                    put("filter", filterObj)
                }
            )
        }
        prefs(context).edit().putString(KEY_PRESETS, arr.toString()).apply()
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
