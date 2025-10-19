package com.example.learning_ble.data

data class DeviceStatus(
    val flags: Int,
    val isMeasuring: Boolean,
    val chargerState: ChargerState,
    val temperatureC: Int,
    val batteryMv: Int,
)
object DeviceStatusParser {
    fun parseStatusFrame(b: ByteArray): DeviceStatus {
        fun u16le(off: Int) = (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)
        val flags = u16le(2)
        val isMeasuring = (flags and 0x0001) != 0
        val chargerCode = b[4].toInt() and 0xFF
        val tempC = b[5].toInt()
        val battMv = u16le(6)
        return DeviceStatus(
            flags = flags,
            isMeasuring = isMeasuring,
            chargerState = ChargerState.from(chargerCode),
            temperatureC = tempC,
            batteryMv = battMv
        )
    }
}

enum class ChargerState(val code: Int) {
    NOT_CHARGING(0),
    CHARGING(1),
    PLUGGED(2),
    UNKNOWN(-1);

    companion object {
        fun from(code: Int): ChargerState =
            ChargerState.entries.firstOrNull { it.code == code } ?: UNKNOWN
    }
}
