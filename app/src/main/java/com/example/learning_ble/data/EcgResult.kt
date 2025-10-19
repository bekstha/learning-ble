package com.example.learning_ble.data

import android.util.Log
import kotlin.math.min

data class EcgResult(
    val deviceTimestampMs: Long,
    val numValues: Int,
    val validSamplesBitfield: Long,
    val samples: List<Int>,
    val validBits: List<Boolean>,
    val rawLength: Int,
    val raw: ByteArray
)

object EcgPacketParser {

    private const val HEADER_LEN = 9

    fun parse(data: ByteArray): EcgResult? {
        if (data.size < HEADER_LEN) return null

        var idx = 0
        val timestamp = readUInt32LE(data, idx); idx += 4
        val numValues = data[idx].toInt() and 0xFF; idx += 1
        val validField = readUInt32LE(data, idx); idx += 4
        val expectedSampleBytes = numValues * 4
        if (data.size < HEADER_LEN + expectedSampleBytes) return null

        val samples = ArrayList<Int>(numValues)
        repeat(numValues) {
            samples += readInt32LE(data, idx)
            idx += 4
        }

        val bitsToExtract = min(32, numValues)
        val validBits = List(bitsToExtract) { bit ->
            ((validField shr bit) and 0x1L) == 1L
        }

        Log.d("parsed ECG", "$samples")

        return EcgResult(
            deviceTimestampMs = timestamp,
            numValues = numValues,
            validSamplesBitfield = validField,
            samples = samples,
            validBits = validBits,
            rawLength = data.size,
            raw = data.copyOf()
        )
    }

    private fun readUInt32LE(src: ByteArray, offset: Int): Long {
        return (src[offset].toLong() and 0xFF) or
                ((src[offset + 1].toLong() and 0xFF) shl 8) or
                ((src[offset + 2].toLong() and 0xFF) shl 16) or
                ((src[offset + 3].toLong() and 0xFF) shl 24)
    }

    private fun readInt32LE(src: ByteArray, offset: Int): Int {
        return (src[offset].toInt() and 0xFF) or
                ((src[offset + 1].toInt() and 0xFF) shl 8) or
                ((src[offset + 2].toInt() and 0xFF) shl 16) or
                ((src[offset + 3].toInt() and 0xFF) shl 24)
    }
}