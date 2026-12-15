package com.touchloop.macro.data

import android.content.Context
import android.content.SharedPreferences
import com.touchloop.macro.model.GestureStroke
import com.touchloop.macro.model.MacroRecording
import com.touchloop.macro.model.RecordedGesture
import com.touchloop.macro.model.ReplayConfig
import com.touchloop.macro.model.TouchPoint
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

class MacroRepository(context: Context) {

    private val appContext = context.applicationContext
    private val macroDir = File(appContext.filesDir, "macros").apply {
        if (!exists()) mkdirs()
    }
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun saveMacro(macro: MacroRecording): MacroRecording {
        val now = System.currentTimeMillis()
        val normalized = macro.copy(
            id = macro.id.ifBlank { UUID.randomUUID().toString() },
            name = macro.name.trim().ifBlank { "Macro ${now % 10000}" },
            updatedAtMs = now
        )
        val target = File(macroDir, "${normalized.id}.json")
        val tmp = File(macroDir, "${normalized.id}.json.tmp")
        tmp.writeText(toJson(normalized).toString(), Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(toJson(normalized).toString(), Charsets.UTF_8)
            tmp.delete()
        }
        setLastMacroId(normalized.id)
        return normalized
    }

    fun loadMacro(id: String): MacroRecording? {
        val file = File(macroDir, "$id.json")
        if (!file.exists()) return null
        return runCatching {
            fromJson(JSONObject(file.readText(Charsets.UTF_8)))
        }.getOrNull()
    }

    fun loadLastMacro(): MacroRecording? {
        val lastId = getLastMacroId()
        if (!lastId.isNullOrBlank()) {
            loadMacro(lastId)?.let { return it }
        }
        return listMacros().firstOrNull()
    }

    fun listMacros(): List<MacroRecording> {
        val files = macroDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
            ?: return emptyList()
        return files.mapNotNull { file ->
            runCatching { fromJson(JSONObject(file.readText(Charsets.UTF_8))) }.getOrNull()
        }.sortedByDescending { it.updatedAtMs }
    }

    fun renameMacro(id: String, newName: String): MacroRecording? {
        val existing = loadMacro(id) ?: return null
        val cleaned = newName.trim()
        if (cleaned.isEmpty()) return existing
        return saveMacro(existing.copy(name = cleaned, updatedAtMs = System.currentTimeMillis()))
    }

    fun deleteMacro(id: String): Boolean {
        val file = File(macroDir, "$id.json")
        val deleted = file.delete()
        if (getLastMacroId() == id) {
            val next = listMacros().firstOrNull()?.id
            setLastMacroId(next)
        }
        return deleted
    }

    fun getLastMacroId(): String? = prefs.getString(KEY_LAST_MACRO_ID, null)

    fun setLastMacroId(id: String?) {
        prefs.edit().putString(KEY_LAST_MACRO_ID, id).apply()
    }

    fun loadReplayConfig(): ReplayConfig {
        return ReplayConfig(
            infiniteLoop = prefs.getBoolean(KEY_INFINITE_LOOP, true),
            speedMultiplier = prefs.getFloat(KEY_SPEED_MULTIPLIER, 1.0f),
            startDelaySec = prefs.getInt(KEY_START_DELAY_SEC, 0)
        )
    }

    fun saveReplayConfig(config: ReplayConfig) {
        prefs.edit()
            .putBoolean(KEY_INFINITE_LOOP, config.infiniteLoop)
            .putFloat(KEY_SPEED_MULTIPLIER, config.speedMultiplier)
            .putInt(KEY_START_DELAY_SEC, config.startDelaySec)
            .apply()
    }

    fun getPanelPosition(defaultX: Int, defaultY: Int): Pair<Int, Int> {
        val x = prefs.getInt(KEY_PANEL_X, defaultX)
        val y = prefs.getInt(KEY_PANEL_Y, defaultY)
        return x to y
    }

    fun savePanelPosition(x: Int, y: Int) {
        prefs.edit().putInt(KEY_PANEL_X, x).putInt(KEY_PANEL_Y, y).apply()
    }

    fun exportMacroJson(macro: MacroRecording): String = toJson(macro).toString(2)

    fun importMacroJson(rawJson: String): MacroRecording? {
        return runCatching {
            val parsed = fromJson(JSONObject(rawJson))
            saveMacro(parsed.copy(id = UUID.randomUUID().toString()))
        }.getOrNull()
    }

    private fun toJson(macro: MacroRecording): JSONObject {
        val gesturesArray = JSONArray()
        for (gesture in macro.gestures) {
            val strokesArray = JSONArray()
            for (stroke in gesture.strokes) {
                val pointsArray = JSONArray()
                for (pt in stroke.points) {
                    pointsArray.put(
                        JSONObject()
                            .put("x", pt.x.toDouble())
                            .put("y", pt.y.toDouble())
                            .put("offsetMs", pt.offsetMs)
                    )
                }
                strokesArray.put(
                    JSONObject()
                        .put("pointerId", stroke.pointerId)
                        .put("startOffsetMs", stroke.startOffsetMs)
                        .put("durationMs", stroke.durationMs)
                        .put("points", pointsArray)
                )
            }
            gesturesArray.put(
                JSONObject()
                    .put("index", gesture.index)
                    .put("delayBeforeMs", gesture.delayBeforeMs)
                    .put("totalDurationMs", gesture.totalDurationMs)
                    .put("actionLabel", gesture.actionLabel)
                    .put("strokes", strokesArray)
            )
        }
        return JSONObject()
            .put("version", 1)
            .put("id", macro.id)
            .put("name", macro.name)
            .put("createdAtMs", macro.createdAtMs)
            .put("updatedAtMs", macro.updatedAtMs)
            .put("screenWidthPx", macro.screenWidthPx)
            .put("screenHeightPx", macro.screenHeightPx)
            .put("totalDurationMs", macro.totalDurationMs)
            .put("gestures", gesturesArray)
    }

    private fun fromJson(obj: JSONObject): MacroRecording {
        val gesturesArray = obj.optJSONArray("gestures") ?: JSONArray()
        val gestures = ArrayList<RecordedGesture>(gesturesArray.length())
        for (i in 0 until gesturesArray.length()) {
            val gObj = gesturesArray.getJSONObject(i)
            val strokesArray = gObj.optJSONArray("strokes") ?: JSONArray()
            val strokes = ArrayList<GestureStroke>(strokesArray.length())
            for (s in 0 until strokesArray.length()) {
                val sObj = strokesArray.getJSONObject(s)
                val pointsArray = sObj.optJSONArray("points") ?: JSONArray()
                val points = ArrayList<TouchPoint>(pointsArray.length())
                for (p in 0 until pointsArray.length()) {
                    val pObj = pointsArray.getJSONObject(p)
                    points.add(
                        TouchPoint(
                            x = pObj.getDouble("x").toFloat(),
                            y = pObj.getDouble("y").toFloat(),
                            offsetMs = pObj.getLong("offsetMs")
                        )
                    )
                }
                strokes.add(
                    GestureStroke(
                        pointerId = sObj.getInt("pointerId"),
                        startOffsetMs = sObj.getLong("startOffsetMs"),
                        durationMs = sObj.getLong("durationMs").coerceAtLeast(1L),
                        points = points
                    )
                )
            }
            gestures.add(
                RecordedGesture(
                    index = gObj.optInt("index", i),
                    delayBeforeMs = gObj.optLong("delayBeforeMs", 0L).coerceAtLeast(0L),
                    totalDurationMs = gObj.optLong("totalDurationMs", 1L).coerceAtLeast(1L),
                    strokes = strokes,
                    actionLabel = gObj.optString("actionLabel", "Touch")
                )
            )
        }
        return MacroRecording(
            id = obj.getString("id"),
            name = obj.getString("name"),
            createdAtMs = obj.optLong("createdAtMs", System.currentTimeMillis()),
            updatedAtMs = obj.optLong("updatedAtMs", System.currentTimeMillis()),
            screenWidthPx = obj.optInt("screenWidthPx", 1080),
            screenHeightPx = obj.optInt("screenHeightPx", 2400),
            totalDurationMs = obj.optLong("totalDurationMs", 0L),
            gestures = gestures
        )
    }

    companion object {
        private const val PREFS_NAME = "touchloop_prefs"
        private const val KEY_LAST_MACRO_ID = "last_macro_id"
        private const val KEY_INFINITE_LOOP = "infinite_loop"
        private const val KEY_SPEED_MULTIPLIER = "speed_multiplier"
        private const val KEY_START_DELAY_SEC = "start_delay_sec"
        private const val KEY_PANEL_X = "panel_x"
        private const val KEY_PANEL_Y = "panel_y"
    }
}
