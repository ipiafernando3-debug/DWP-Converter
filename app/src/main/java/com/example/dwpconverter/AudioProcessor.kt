package com.example.dwpconverter

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class DecodedAudio(
    val samples: ShortArray,
    val sampleRate: Int,
    val channelCount: Int
)

data class AudioSlice(
    val index: Int,
    val startSample: Int,
    val endSample: Int,
    val suggestedMidiNote: Int
)

object AudioDecoder {

    fun decodeToPcm16(context: Context, uri: Uri): DecodedAudio {
        val extractor = MediaExtractor()
        extractor.setDataSource(context, uri, null)

        var audioTrackIndex = -1
        var format: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val trackFormat = extractor.getTrackFormat(i)
            val mime = trackFormat.getString(MediaFormat.KEY_MIME) ?: ""
            if (mime.startsWith("audio/")) {
                audioTrackIndex = i
                format = trackFormat
                break
            }
        }

        require(audioTrackIndex >= 0 && format != null) {
            "No se encontró pista de audio en el archivo seleccionado."
        }

        extractor.selectTrack(audioTrackIndex)
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val channelCount = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)

        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()

        val pcmShorts = ArrayList<Short>()
        val bufferInfo = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false

        while (!outputDone) {
            if (!inputDone) {
                val inputIndex = codec.dequeueInputBuffer(10_000L)
                if (inputIndex >= 0) {
                    val inputBuffer: ByteBuffer? = codec.getInputBuffer(inputIndex)
                    val sampleSize = if (inputBuffer != null) {
                        extractor.readSampleData(inputBuffer, 0)
                    } else -1

                    if (sampleSize < 0) {
                        codec.queueInputBuffer(inputIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        val presentationTimeUs = extractor.sampleTime
                        codec.queueInputBuffer(inputIndex, 0, sampleSize, presentationTimeUs, 0)
                        extractor.advance()
                    }
                }
            }

            val outputIndex = codec.dequeueOutputBuffer(bufferInfo, 10_000L)
            when {
                outputIndex >= 0 -> {
                    val outputBuffer: ByteBuffer? = codec.getOutputBuffer(outputIndex)
                    if (outputBuffer != null && bufferInfo.size > 0) {
                        outputBuffer.position(bufferInfo.offset)
                        outputBuffer.limit(bufferInfo.offset + bufferInfo.size)
                        val shortBuffer = outputBuffer.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                        val chunk = ShortArray(shortBuffer.remaining())
                        shortBuffer.get(chunk)
                        for (s in chunk) {
                            pcmShorts.add(s)
                        }
                    }
                    codec.releaseOutputBuffer(outputIndex, false)
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true
                    }
                }
                outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
            }
        }

        codec.stop()
        codec.release()
        extractor.release()

        return DecodedAudio(
            samples = pcmShorts.toShortArray(),
            sampleRate = sampleRate,
            channelCount = channelCount
        )
    }
}

object SilenceSlicer {

    fun detectSlices(
        decoded: DecodedAudio,
        amplitudeThreshold: Int = 900,
        minSilenceMs: Int = 180,
        minNoteMs: Int = 120,
        baseMidiNote: Int = 60
    ): List<AudioSlice> {
        val channels = max(1, decoded.channelCount)
        val totalFrames = decoded.samples.size / channels
        if (totalFrames == 0) return emptyList()

        val minSilenceFrames = (decoded.sampleRate * minSilenceMs) / 1000
        val minNoteFrames = (decoded.sampleRate * minNoteMs) / 1000

        val slices = ArrayList<AudioSlice>()
        var inSound = false
        var soundStartFrame = 0
        var silenceCounter = 0

        for (frame in 0 until totalFrames) {
            var peak = 0
            val baseIdx = frame * channels
            for (c in 0 until channels) {
                val v = abs(decoded.samples[baseIdx + c].toInt())
                if (v > peak) peak = v
            }

            val isAboveThreshold = peak >= amplitudeThreshold

            if (isAboveThreshold) {
                if (!inSound) {
                    inSound = true
                    soundStartFrame = max(0, frame - ((decoded.sampleRate * 5) / 1000))
                }
                silenceCounter = 0
            } else if (inSound) {
                silenceCounter++
                if (silenceCounter >= minSilenceFrames) {
                    val endFrame = max(soundStartFrame, frame - silenceCounter + ((decoded.sampleRate * 10) / 1000))
                    if (endFrame - soundStartFrame >= minNoteFrames) {
                        val noteIdx = slices.size
                        slices.add(
                            AudioSlice(
                                index = noteIdx,
                                startSample = soundStartFrame * channels,
                                endSample = min(decoded.samples.size, endFrame * channels),
                                suggestedMidiNote = min(127, baseMidiNote + noteIdx)
                            )
                        )
                    }
                    inSound = false
                    silenceCounter = 0
                }
            }
        }

        if (inSound) {
            val endFrame = totalFrames
            if (endFrame - soundStartFrame >= minNoteFrames) {
                val noteIdx = slices.size
                slices.add(
                    AudioSlice(
                        index = noteIdx,
                        startSample = soundStartFrame * channels,
                        endSample = min(decoded.samples.size, endFrame * channels),
                        suggestedMidiNote = min(127, baseMidiNote + noteIdx)
                    )
                )
            }
        }

        return slices
    }

    fun exportSliceToWav(
        decoded: DecodedAudio,
        slice: AudioSlice,
        outFile: File,
        fadeMs: Int = 6
    ) {
        val rawLength = max(0, slice.endSample - slice.startSample)
        val segment = ShortArray(rawLength)
        for (i in 0 until rawLength) {
            segment[i] = decoded.samples[slice.startSample + i]
        }

        val channels = max(1, decoded.channelCount)
        val fadeSamples = min(segment.size / 2, ((decoded.sampleRate * fadeMs) / 1000) * channels)
        if (fadeSamples > 0) {
            for (i in 0 until fadeSamples) {
                val factor = i.toFloat() / fadeSamples.toFloat()
                segment[i] = (segment[i] * factor).toInt().toShort()
                val tailIdx = segment.size - 1 - i
                segment[tailIdx] = (segment[tailIdx] * factor).toInt().toShort()
            }
        }

        writeWavPcm16(
            file = outFile,
            samples = segment,
            sampleRate = decoded.sampleRate,
            channelCount = channels
        )
    }

    private fun writeWavPcm16(
        file: File,
        samples: ShortArray,
        sampleRate: Int,
        channelCount: Int
    ) {
        file.parentFile?.mkdirs()
        val bitsPerSample = 16
        val byteRate = sampleRate * channelCount * (bitsPerSample / 8)
        val blockAlign = channelCount * (bitsPerSample / 8)
        val dataSize = samples.size * 2
        val chunkSize = 36 + dataSize

        val pcmBytes = ByteBuffer.allocate(dataSize).order(ByteOrder.LITTLE_ENDIAN)
        for (s in samples) {
            pcmBytes.putShort(s)
        }

        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(chunkSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1)
            putShort(channelCount.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
        }

        FileOutputStream(file).use { fos ->
            fos.write(header.array())
            fos.write(pcmBytes.array())
        }
    }
}
