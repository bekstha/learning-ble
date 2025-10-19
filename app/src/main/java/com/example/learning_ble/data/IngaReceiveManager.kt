package com.example.learning_ble.data

import com.example.learning_ble.util.Resource
import kotlinx.coroutines.flow.MutableSharedFlow

interface IngaReceiveManager {

    val data : MutableSharedFlow<Resource<IngaDataResult>>

    fun reconnect()

    fun disconnect()

    fun startReceiving()

    fun closeConnection()

    fun writeDeviceName(newName: String)

    fun readDeviceName()
}