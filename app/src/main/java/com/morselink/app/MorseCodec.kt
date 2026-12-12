package com.morselink.app

import java.text.Normalizer

object MorseCodec {
    private val charToMorse = mapOf(
        'A' to ".-", 'B' to "-...", 'C' to "-.-.", 'D' to "-..", 'E' to ".",
        'F' to "..-.", 'G' to "--.", 'H' to "....", 'I' to "..", 'J' to ".---",
        'K' to "-.-", 'L' to ".-..", 'M' to "--", 'N' to "-.", 'O' to "---",
        'P' to ".--.", 'Q' to "--.-", 'R' to ".-.", 'S' to "...", 'T' to "-",
        'U' to "..-", 'V' to "...-", 'W' to ".--", 'X' to "-..-", 'Y' to "-.--",
        'Z' to "--..",
        '0' to "-----", '1' to ".----", '2' to "..---", '3' to "...--", '4' to "....-",
        '5' to ".....", '6' to "-....", '7' to "--...", '8' to "---..", '9' to "----.",
        '.' to ".-.-.-", ',' to "--..--", '?' to "..--..", '!' to "-.-.--",
        '-' to "-....-", '/' to "-..-.", '@' to ".--.-."
    )

    private val morseToChar = charToMorse.entries.associate { (k, v) -> v to k }

    fun textToMorse(input: String): String {
        val normalized = Normalizer.normalize(input, Normalizer.Form.NFD)
            .replace("\\p{InCombiningDiacriticalMarks}+".toRegex(), "")
            .uppercase()

        return normalized.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" / ") { word ->
            word.mapNotNull { charToMorse[it] }.joinToString(" ")
        }
    }

    fun morseToText(morse: String): String {
        val cleaned = morse.trim()
        if (cleaned.isEmpty()) return ""
        return cleaned.split("/").joinToString(" ") { word ->
            word.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.map { code ->
                morseToChar[code] ?: '?'
            }.joinToString("")
        }
    }
}

class MorsePulseDecoder(
    private var unitMs: Long,
    private val onSymbol: (String) -> Unit
) {
    private var isCurrentlyOn = false
    private var lastChangeMs = 0L
    private var letterFlushed = true
    private var wordFlushed = true

    fun reset(newUnitMs: Long) {
        unitMs = newUnitMs
        isCurrentlyOn = false
        lastChangeMs = 0L
        letterFlushed = true
        wordFlushed = true
    }

    @Synchronized
    fun onSignalState(isOn: Boolean, nowMs: Long) {
        if (lastChangeMs == 0L) {
            isCurrentlyOn = isOn
            lastChangeMs = nowMs
            return
        }

        val duration = nowMs - lastChangeMs
        // Anti-rebond minimal
        if (isOn == isCurrentlyOn || duration < (unitMs * 0.35).toLong()) {
            return
        }

        if (isCurrentlyOn && !isOn) {
            // Fin d'une impulsion ON -> point ou trait
            if (duration < unitMs * 2.0) {
                onSymbol(".")
            } else {
                onSymbol("-")
            }
            letterFlushed = false
            wordFlushed = false
        } else if (!isCurrentlyOn && isOn) {
            // Fin d'un silence OFF -> espace lettre ou mot
            if (!wordFlushed && duration >= unitMs * 5.0) {
                onSymbol(" / ")
                letterFlushed = true
                wordFlushed = true
            } else if (!letterFlushed && duration >= unitMs * 2.2) {
                onSymbol(" ")
                letterFlushed = true
            }
        }

        isCurrentlyOn = isOn
        lastChangeMs = nowMs
    }

    @Synchronized
    fun tick(nowMs: Long) {
        if (lastChangeMs == 0L || isCurrentlyOn) return
        val silence = nowMs - lastChangeMs
        if (!letterFlushed && silence >= unitMs * 2.5) {
            onSymbol(" ")
            letterFlushed = true
        } else if (!wordFlushed && silence >= unitMs * 6.5) {
            onSymbol("/ ")
            wordFlushed = true
        }
    }
}
