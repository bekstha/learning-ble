package com.example.learning_ble.data

import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min

data class PressureResult(
    val pressureTimestampMs: Long,
    val numVaues: Int,
    val pressureValues: List<Float>,
    val rawLength: Int,
    val raw: ByteArray
)

object PressurePacketParser {
    fun parsePressureMeasurementResult(data: ByteArray): PressureResult? {
        if (data.size < 5) return null // Minimum size check

        return try {
            val buffer = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            val timestamp = buffer.int.toLong() // 4 bytes
            val numOfValues = buffer.get().toInt() // 1 byte

            val expectedDataBytes = numOfValues * 4
            if (data.size < 5 + expectedDataBytes) return null

            val pressureValues = mutableListOf<Float>()
            for (i in 0 until numOfValues) {
                val value = buffer.float
                pressureValues.add(value)
            }
            Log.d("parsed pressure", "$pressureValues")

            PressureResult(
                pressureTimestampMs = timestamp,
                numVaues = numOfValues,
                pressureValues = pressureValues,
                rawLength = data.size,
                raw = data
            )
        } catch (e: Exception) {
            Log.e("PressurePacketParser", "Error parsing PRESSURE data: ${e.message}")
            null
        }
    }
}