package com.example.dwpconverter

import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var storage: AppStateStorage
    private lateinit var selectedAudioText: TextView
    private lateinit var processButton: Button
    private lateinit var progressBar: ProgressBar
    private lateinit var statusText: TextView
    private lateinit var historyText: TextView

    private lateinit var thresholdInput: EditText
    private lateinit var silenceMsInput: EditText
    private lateinit var minNoteMsInput: EditText
    private lateinit var baseMidiInput: EditText

    private var selectedUri: Uri? = null
    private var selectedLabel: String = "Ningún audio seleccionado"

    private val pickAudioLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            selectedUri = uri
            selectedLabel = resolveDisplayName(uri)
            storage.saveLastAudio(uri.toString(), selectedLabel)
            selectedAudioText.text = getString(R.string.selected_audio_fmt, selectedLabel)
            processButton.isEnabled = true
            statusText.text = getString(R.string.status_ready)
        } else {
            statusText.text = getString(R.string.status_cancelled)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        storage = AppStateStorage(this)

        selectedAudioText = findViewById(R.id.selectedAudioText)
        val selectButton: Button = findViewById(R.id.selectAudioButton)
        processButton = findViewById(R.id.processAudioButton)
        progressBar = findViewById(R.id.progressBar)
        statusText = findViewById(R.id.statusText)
        historyText = findViewById(R.id.historyText)

        thresholdInput = findViewById(R.id.thresholdInput)
        silenceMsInput = findViewById(R.id.silenceMsInput)
        minNoteMsInput = findViewById(R.id.minNoteMsInput)
        baseMidiInput = findViewById(R.id.baseMidiInput)

        restoreSavedState()

        selectButton.setOnClickListener {
            pickAudioLauncher.launch("audio/*")
        }

        processButton.setOnClickListener {
            val uri = selectedUri
            if (uri == null) {
                statusText.text = getString(R.string.status_idle)
                return@setOnClickListener
            }
            processAudioUri(uri)
        }
    }

    private fun restoreSavedState() {
        val state = storage.loadState()
        thresholdInput.setText(state.amplitudeThreshold.toString())
        silenceMsInput.setText(state.minSilenceMs.toString())
        minNoteMsInput.setText(state.minNoteMs.toString())
        baseMidiInput.setText(state.baseMidiNote.toString())

        if (!state.lastAudioUri.isNullOrBlank()) {
            selectedUri = Uri.parse(state.lastAudioUri)
            selectedLabel = state.lastAudioLabel ?: "Último audio"
            selectedAudioText.text = getString(R.string.selected_audio_fmt, selectedLabel)
            processButton.isEnabled = true
        }

        val baseStatus = if (!state.lastOutputPath.isNullOrBlank()) {
            getString(R.string.status_restored_with_export, state.lastOutputPath)
        } else {
            getString(R.string.status_idle)
        }
        statusText.text = baseStatus
        renderHistory(state.history)
    }

    private fun processAudioUri(uri: Uri) {
        val threshold = thresholdInput.text.toString().toIntOrNull()?.coerceIn(50, 32000) ?: 900
        val minSilenceMs = silenceMsInput.text.toString().toIntOrNull()?.coerceIn(30, 5000) ?: 180
        val minNoteMs = minNoteMsInput.text.toString().toIntOrNull()?.coerceIn(20, 5000) ?: 120
        val baseMidiNote = baseMidiInput.text.toString().toIntOrNull()?.coerceIn(0, 127) ?: 60

        storage.saveSettings(threshold, minSilenceMs, minNoteMs, baseMidiNote)

        progressBar.visibility = View.VISIBLE
        processButton.isEnabled = false
        statusText.text = getString(R.string.status_processing)

        lifecycleScope.launch {
            try {
                val summary = withContext(Dispatchers.IO) {
                    val decoded = AudioDecoder.decodeToPcm16(this@MainActivity, uri)
                    val slices = SilenceSlicer.detectSlices(
                        decoded = decoded,
                        amplitudeThreshold = threshold,
                        minSilenceMs = minSilenceMs,
                        minNoteMs = minNoteMs,
                        baseMidiNote = baseMidiNote
                    )

                    val runFolderName = "session_${System.currentTimeMillis()}"
                    val outDir = File(getExternalFilesDir("exports"), runFolderName)
                    outDir.mkdirs()

                    val pairs = slices.map { slice ->
                        val noteName = NoteMapper.midiToNoteName(slice.suggestedMidiNote)
                        val wavOut = File(outDir, "note_${slice.index + 1}_$noteName.wav")
                        SilenceSlicer.exportSliceToWav(decoded, slice, wavOut)
                        wavOut to slice.suggestedMidiNote
                    }

                    val zones = NoteMapper.buildZones(pairs)
                    val sfzFile = InstrumentExporter.exportSfz(outDir, "chromatic_instrument", zones)
                    val updatedHistory = storage.recordExport(
                        sourceLabel = selectedLabel,
                        slicesCount = slices.size,
                        outputPath = outDir.absolutePath
                    )

                    Pair(
                        "Listo: ${slices.size} notas cortadas en ${outDir.absolutePath}\nMapa SFZ: ${sfzFile.name}",
                        updatedHistory
                    )
                }

                statusText.text = summary.first
                renderHistory(summary.second)
            } catch (e: Exception) {
                statusText.text = "Error: ${e.message ?: "fallo al procesar audio"}"
            } finally {
                progressBar.visibility = View.GONE
                processButton.isEnabled = true
            }
        }
    }

    private fun renderHistory(items: List<ExportHistoryItem>) {
        if (items.isEmpty()) {
            historyText.text = getString(R.string.history_empty)
            return
        }
        val fmt = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault())
        val lines = items.joinToString("\n\n") { item ->
            val dateStr = fmt.format(Date(item.timestampMillis))
            "• [$dateStr] ${item.sourceLabel} (${item.slicesCount} notas)\n  ${item.outputPath}"
        }
        historyText.text = lines
    }

    private fun resolveDisplayName(uri: Uri): String {
        contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (nameIdx >= 0 && cursor.moveToFirst()) {
                return cursor.getString(nameIdx) ?: "Audio"
            }
        }
        return uri.lastPathSegment ?: "Audio"
    }
}
