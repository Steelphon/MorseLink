package com.morselink.app

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

class UltrasonicEngine {
    companion object {
        private const val SAMPLE_RATE = 44100
        private const val BLOCK_SAMPLES = 882 // 20 ms
        private const val FSK_SHIFT_HZ = 600.0
    }

    @Volatile
    private var isListening = false
    private var listenThread: Thread? = null

    private fun getOffFreq(freqHz: Double): Double {
        return if (freqHz > 1500.0) freqHz - FSK_SHIFT_HZ else freqHz + FSK_SHIFT_HZ
    }

    fun transmitMorse(
        morse: String,
        freqHz: Double,
        unitMs: Long,
        useFsk: Boolean,
        isCancelled: () -> Boolean,
        onStateChange: (Boolean) -> Unit
    ) {
        val minBuf = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minBuf, SAMPLE_RATE / 2))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        val freqOff = getOffFreq(freqHz)
        val dotBuf = generateTone(freqHz, unitMs)
        val dashBuf = generateTone(freqHz, unitMs * 3)

        val intraGap = if (useFsk) generateTone(freqOff, unitMs) else ShortArray((SAMPLE_RATE * unitMs / 1000).toInt())
        val letterGap = if (useFsk) generateTone(freqOff, unitMs * 2) else ShortArray((SAMPLE_RATE * unitMs * 2 / 1000).toInt())
        val wordGap = if (useFsk) generateTone(freqOff, unitMs * 4) else ShortArray((SAMPLE_RATE * unitMs * 4 / 1000).toInt())

        track.play()
        try {
            if (useFsk) {
                // Courte porteuse de repos (200 ms) pour caler le récepteur
                track.write(generateTone(freqOff, 200), 0, (SAMPLE_RATE * 200 / 1000))
            }
            for (ch in morse) {
                if (isCancelled()) break
                when (ch) {
                    '.' -> {
                        onStateChange(true)
                        track.write(dotBuf, 0, dotBuf.size)
                        onStateChange(false)
                        track.write(intraGap, 0, intraGap.size)
                    }
                    '-' -> {
                        onStateChange(true)
                        track.write(dashBuf, 0, dashBuf.size)
                        onStateChange(false)
                        track.write(intraGap, 0, intraGap.size)
                    }
                    ' ' -> {
                        onStateChange(false)
                        track.write(letterGap, 0, letterGap.size)
                    }
                    '/' -> {
                        onStateChange(false)
                        track.write(wordGap, 0, wordGap.size)
                    }
                }
            }
        } finally {
            onStateChange(false)
            try {
                track.stop()
            } catch (_: Exception) {}
            track.release()
        }
    }

    private fun generateTone(freqHz: Double, durationMs: Long): ShortArray {
        val count = (SAMPLE_RATE * durationMs / 1000).toInt()
        val samples = ShortArray(count)
        val rampSamples = minOf((SAMPLE_RATE * 0.005).toInt(), count / 4)

        for (i in 0 until count) {
            val angle = 2.0 * PI * i * freqHz / SAMPLE_RATE
            var env = 1.0
            if (i < rampSamples) {
                env = i.toDouble() / rampSamples
            } else if (i > count - rampSamples) {
                env = (count - i).toDouble() / rampSamples
            }
            samples[i] = (sin(angle) * env * Short.MAX_VALUE * 0.95).toInt().toShort()
        }
        return samples
    }

    @SuppressLint("MissingPermission")
    fun startListening(
        freqHz: Double,
        useFsk: Boolean,
        getSensitivity: () -> Int,
        onDetection: (isOn: Boolean, snr: Float) -> Unit
    ) {
        stopListening()
        isListening = true

        listenThread = Thread {
            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val bufferSize = maxOf(minBuf, BLOCK_SAMPLES * 4)

            var recorder = AudioRecord(
                MediaRecorder.AudioSource.UNPROCESSED,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize
            )
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                recorder.release()
                recorder = AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize
                )
            }

            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                recorder.release()
                return@Thread
            }

            val audioBuf = ShortArray(BLOCK_SAMPLES)
            val freqOff = getOffFreq(freqHz)
            recorder.startRecording()

            var smoothedRatio = 0f
            var isSignalOn = false
            var lowFramesCount = 0

            try {
                while (isListening) {
                    val read = recorder.read(audioBuf, 0, BLOCK_SAMPLES)
                    if (read == BLOCK_SAMPLES) {
                        val magOn = goertzelMagnitude(audioBuf, freqHz)
                        val sens = getSensitivity().coerceIn(0, 100)
                        val minAbsEnergy = 2000.0 - (sens / 100.0) * 1700.0

                        val rawRatio = if (useFsk) {
                            val magOff = goertzelMagnitude(audioBuf, freqOff).coerceAtLeast(1.0)
                            (magOn / magOff).toFloat()
                        } else {
                            val noiseLow = goertzelMagnitude(audioBuf, (freqHz - 800.0).coerceAtLeast(100.0))
                            val noiseHigh = goertzelMagnitude(audioBuf, (freqHz + 800.0).coerceAtMost(21500.0))
                            val noiseFloor = ((noiseLow + noiseHigh) / 2.0).coerceAtLeast(1.0)
                            (magOn / noiseFloor).toFloat()
                        }

                        smoothedRatio = if (smoothedRatio == 0f) rawRatio else (smoothedRatio * 0.5f + rawRatio * 0.5f)

                        val onThreshold = if (useFsk) {
                            3.0f - (sens / 100f) * 1.6f // entre 3.0x et 1.4x
                        } else {
                            8.5f - (sens / 100f) * 6.5f // entre 8.5x et 2.0x
                        }
                        val offThreshold = if (useFsk) 0.9f else onThreshold * 0.55f

                        if (!isSignalOn) {
                            if (smoothedRatio > onThreshold && magOn > minAbsEnergy) {
                                isSignalOn = true
                                lowFramesCount = 0
                            }
                        } else {
                            if (smoothedRatio < offThreshold || magOn < minAbsEnergy * 0.5) {
                                lowFramesCount++
                                if (lowFramesCount >= 3) {
                                    isSignalOn = false
                                    lowFramesCount = 0
                                }
                            } else {
                                lowFramesCount = 0
                            }
                        }

                        onDetection(isSignalOn, smoothedRatio)
                    }
                }
            } finally {
                try {
                    recorder.stop()
                } catch (_: Exception) {}
                recorder.release()
            }
        }.apply { start() }
    }

    fun stopListening() {
        isListening = false
        listenThread?.interrupt()
        listenThread = null
    }

    private fun goertzelMagnitude(samples: ShortArray, targetFreq: Double): Double {
        val n = samples.size
        val k = (0.5 + n * targetFreq / SAMPLE_RATE).roundToInt()
        val omega = (2.0 * PI * k) / n
        val coeff = 2.0 * cos(omega)

        var q0: Double
        var q1 = 0.0
        var q2 = 0.0

        for (s in samples) {
            q0 = coeff * q1 - q2 + s.toDouble()
            q2 = q1
            q1 = q0
        }
        val power = q1 * q1 + q2 * q2 - q1 * q2 * coeff
        return sqrt(power.coerceAtLeast(0.0))
    }
}
