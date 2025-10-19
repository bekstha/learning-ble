package com.example.learning_ble.data

data class IngaDataResult(
    val device: IngaDevice?,
    val ecg: EcgResult?,
    val pressureResult: PressureResult?,
    val deviceStatus: DeviceStatus?,
    val batteryPercent : Int?,
    val connectionState: ConnectionState,
)