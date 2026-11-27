package com.nothing.glyphmapper

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

enum class GlyphStrip(val label: String) {
    STRIP_A("A"),
    STRIP_B("B"),
    STRIP_C("C")
}

enum class GlyphMode(val label: String) {
    SOLID("SOLID"),
    PULSE("PULSE")
}

data class AppGlyphRule(
    val strips: Set<GlyphStrip> = emptySet(),
    val mode: GlyphMode = GlyphMode.SOLID
)

data class GlyphSettings(
    val masterEnabled: Boolean = true,
    val mappings: Map<String, AppGlyphRule> = emptyMap()
)

private val Context.glyphDataStore by preferencesDataStore(name = "glyph_mapper_prefs")

class GlyphPreferences(private val context: Context) {

    private object Keys {
        val MASTER_ENABLED = booleanPreferencesKey("master_enabled")
        val APP_MAPPINGS_JSON = stringPreferencesKey("app_mappings_json")
    }

    val settingsFlow: Flow<GlyphSettings> = context.glyphDataStore.data.map { prefs ->
        val masterEnabled = prefs[Keys.MASTER_ENABLED] ?: true
        val mappingsJson = prefs[Keys.APP_MAPPINGS_JSON] ?: "{}"
        GlyphSettings(
            masterEnabled = masterEnabled,
            mappings = parseMappings(mappingsJson)
        )
    }

    suspend fun getSettingsSnapshot(): GlyphSettings = settingsFlow.first()

    suspend fun setMasterEnabled(enabled: Boolean) {
        context.glyphDataStore.edit { prefs ->
            prefs[Keys.MASTER_ENABLED] = enabled
        }
    }

    suspend fun toggleStripForApp(packageName: String, strip: GlyphStrip) {
        context.glyphDataStore.edit { prefs ->
            val current = parseMappings(prefs[Keys.APP_MAPPINGS_JSON] ?: "{}").toMutableMap()
            val existingRule = current[packageName] ?: AppGlyphRule()
            val updatedStrips = existingRule.strips.toMutableSet()
            if (updatedStrips.contains(strip)) {
                updatedStrips.remove(strip)
            } else {
                updatedStrips.add(strip)
            }
            if (updatedStrips.isEmpty()) {
                current.remove(packageName)
            } else {
                current[packageName] = existingRule.copy(strips = updatedStrips)
            }
            prefs[Keys.APP_MAPPINGS_JSON] = serializeMappings(current)
        }
    }

    suspend fun setModeForApp(packageName: String, mode: GlyphMode) {
        context.glyphDataStore.edit { prefs ->
            val current = parseMappings(prefs[Keys.APP_MAPPINGS_JSON] ?: "{}").toMutableMap()
            val existingRule = current[packageName] ?: return@edit
            if (existingRule.strips.isEmpty()) return@edit
            current[packageName] = existingRule.copy(mode = mode)
            prefs[Keys.APP_MAPPINGS_JSON] = serializeMappings(current)
        }
    }

    private fun parseMappings(json: String): Map<String, AppGlyphRule> {
        val result = mutableMapOf<String, AppGlyphRule>()
        try {
            val obj = JSONObject(json)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val pkg = keys.next()
                // Support both new object format {"strips": [...], "mode": "SOLID"}
                // and legacy array format ["STRIP_A", ...]
                val legacyArr = obj.optJSONArray(pkg)
                if (legacyArr != null) {
                    val strips = parseStripArray(legacyArr)
                    if (strips.isNotEmpty()) {
                        result[pkg] = AppGlyphRule(strips = strips, mode = GlyphMode.SOLID)
                    }
                    continue
                }

                val ruleObj = obj.optJSONObject(pkg) ?: continue
                val stripsArr = ruleObj.optJSONArray("strips") ?: continue
                val strips = parseStripArray(stripsArr)
                if (strips.isNotEmpty()) {
                    val modeName = ruleObj.optString("mode", GlyphMode.SOLID.name)
                    val mode = runCatching { GlyphMode.valueOf(modeName) }
                        .getOrDefault(GlyphMode.SOLID)
                    result[pkg] = AppGlyphRule(strips = strips, mode = mode)
                }
            }
        } catch (_: Exception) {
            // Return empty map if malformed
        }
        return result
    }

    private fun parseStripArray(arr: JSONArray): Set<GlyphStrip> {
        val strips = mutableSetOf<GlyphStrip>()
        for (i in 0 until arr.length()) {
            val name = arr.optString(i)
            runCatching { GlyphStrip.valueOf(name) }.getOrNull()?.let { strips.add(it) }
        }
        return strips
    }

    private fun serializeMappings(mappings: Map<String, AppGlyphRule>): String {
        val obj = JSONObject()
        for ((pkg, rule) in mappings) {
            if (rule.strips.isNotEmpty()) {
                val arr = JSONArray()
                rule.strips.forEach { arr.put(it.name) }
                val ruleObj = JSONObject().apply {
                    put("strips", arr)
                    put("mode", rule.mode.name)
                }
                obj.put(pkg, ruleObj)
            }
        }
        return obj.toString()
    }
}
