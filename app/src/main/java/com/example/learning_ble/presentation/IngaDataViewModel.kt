package com.example.learning_ble.presentation

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.learning_ble.data.ConnectionState
import com.example.learning_ble.data.DeviceStatus
import com.example.learning_ble.data.EcgResult
import com.example.learning_ble.data.IngaReceiveManager
import com.example.learning_ble.data.PressureResult
import com.example.learning_ble.util.Resource
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class IngaDataViewModel @Inject constructor(
    private val ingaReceiverManager: IngaReceiveManager
) : ViewModel() {

    var initializingMessage by mutableStateOf<String?>(null)
    var errorMessage by mutableStateOf<String?>(null)
    var ecgData by mutableStateOf<EcgResult?>(null)
        private set
    var pressureData by mutableStateOf<PressureResult?>(null)
        private set
    var connectionState by mutableStateOf<ConnectionState>(ConnectionState.Uninitialized)
    var deviceName by mutableStateOf<String?>(null)
        private set
    var deviceMacAddress by mutableStateOf<String?>(null)
        private set
    var deviceStatus by mutableStateOf<DeviceStatus?>(null)
        private set
    var batteryPercent by mutableStateOf<Int?>(null)
        private set

    private var collectJob: Job? = null

    private fun subscribeToChanges() {
        if (collectJob != null) return
        collectJob = viewModelScope.launch {
            ingaReceiverManager.data.collect { result ->
                when (result) {
                    is Resource.Loading -> {
                        initializingMessage = result.message
                        connectionState = ConnectionState.CurrentlyInitializing
                    }
                    is Resource.Success -> {
                        connectionState = result.data.connectionState
                        ecgData = result.data.ecg
                        pressureData = result.data.pressureResult
                        deviceName = result.data.device?.name ?: deviceName
                        deviceMacAddress = result.data.device?.macAddress ?: deviceMacAddress
                        deviceStatus = result.data.deviceStatus
                        batteryPercent = result.data.batteryPercent
                    }
                    is Resource.Error -> {
                        errorMessage = result.errorMessage
                        connectionState = ConnectionState.Uninitialized
                    }
                }
            }
        }
    }

    fun updateDeviceName(newName: String) {
        deviceName = newName
        ingaReceiverManager.writeDeviceName(newName)
    }

    fun disconnect() = ingaReceiverManager.disconnect()

    fun closeConnection() = ingaReceiverManager.closeConnection()

    fun reconnect() = ingaReceiverManager.reconnect()

    fun initializeConnection() {
        errorMessage = null
        subscribeToChanges()
        ingaReceiverManager.startReceiving()
    }

    override fun onCleared() {
        super.onCleared()
        ingaReceiverManager.closeConnection()
    }
}
