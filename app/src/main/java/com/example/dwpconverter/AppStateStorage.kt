package com.example.dwpconverter

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class ExportHistoryItem(
    val timestampMillis: Long,
    val sourceLabel: String,
    val slicesCount: Int,
    val outputPath: String
)

data class SavedAppState(
    val amplitudeThreshold: Int = 900,
    val minSilenceMs: Int = 180,
    val minNoteMs: Int = 120,
    val baseMidiNote: Int = 60,
    val lastAudioUri: String? = null,
    val lastAudioLabel: String? = null,
    val lastOutputPath: String? = null,
    val history: List<ExportHistoryItem> = emptyList()
)

class AppStateStorage(context: Context) {

    private val prefs = context.getSharedPreferences("dwp_converter_state", Context.MODE_PRIVATE)

    fun loadState(): SavedAppState {
        val historyJson = prefs.getString("history_json", "[]") ?: "[]"
        val parsedHistory = ArrayList<ExportHistoryItem>()

        try {
            val arr = JSONArray(historyJson)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                parsedHistory.add(
                    ExportHistoryItem(
                        timestampMillis = obj.optLong("ts", 0L),
                        sourceLabel = obj.optString("src", "Audio"),
                        slicesCount = obj.optInt("slices", 0),
                        outputPath = obj.optString("out", "")
                    )
                )
            }
        } catch (_: Exception) {
            // Si el JSON previo está corrupto, arranca limpio sin bloquear la app
        }

        return SavedAppState(
            amplitudeThreshold = prefs.getInt("amp_threshold", 900),
            minSilenceMs = prefs.getInt("min_silence_ms", 180),
            minNoteMs = prefs.getInt("min_note_ms", 120),
            baseMidiNote = prefs.getInt("base_midi_note", 60),
            lastAudioUri = prefs.getString("last_audio_uri", null),
            lastAudioLabel = prefs.getString("last_audio_label", null),
            lastOutputPath = prefs.getString("last_output_path", null),
            history = parsedHistory
        )
    }

    fun saveSettings(
        amplitudeThreshold: Int,
        minSilenceMs: Int,
        minNoteMs: Int,
        baseMidiNote: Int
    ) {
        prefs.edit()
            .putInt("amp_threshold", amplitudeThreshold)
            .putInt("min_silence_ms", minSilenceMs)
            .putInt("min_note_ms", minNoteMs)
            .putInt("base_midi_note", baseMidiNote)
            .apply()
    }

    fun saveLastAudio(uriString: String?, label: String?) {
        prefs.edit()
            .putString("last_audio_uri", uriString)
            .putString("last_audio_label", label)
            .apply()
    }

    fun recordExport(sourceLabel: String, slicesCount: Int, outputPath: String): List<ExportHistoryItem> {
        val current = loadState().history.toMutableList()
        current.add(
            0,
            ExportHistoryItem(
                timestampMillis = System.currentTimeMillis(),
                sourceLabel = sourceLabel,
                slicesCount = slicesCount,
                outputPath = outputPath
            )
        )
        val trimmed = current.take(15)

        val arr = JSONArray()
        for (item in trimmed) {
            val obj = JSONObject().apply {
                put("ts", item.timestampMillis)
                put("src", item.sourceLabel)
                put("slices", item.slicesCount)
                put("out", item.outputPath)
            }
            arr.put(obj)
        }

        prefs.edit()
            .putString("last_output_path", outputPath)
            .putString("history_json", arr.toString())
            .apply()

        return trimmed
    }
}
