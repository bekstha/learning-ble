package com.example.learning_ble.data.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.util.Log
import com.example.learning_ble.data.ConnectionState
import com.example.learning_ble.data.EcgPacketParser
import com.example.learning_ble.data.EcgResult
import com.example.learning_ble.data.IngaDataResult
import com.example.learning_ble.data.IngaDevice
import com.example.learning_ble.data.IngaReceiveManager
import com.example.learning_ble.data.PressurePacketParser
import com.example.learning_ble.data.PressureResult
import com.example.learning_ble.util.Resource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import java.util.LinkedList
import java.util.UUID
import javax.inject.Inject

@SuppressLint("MissingPermission")
class IngaBleReceiveManger @Inject constructor(
    private val bluetoothAdapter: BluetoothAdapter,
    private val context: Context
) : IngaReceiveManager {

    private val TAG = "IngaBleRx"

    private val DATA_SERVICE_UUID = "95291ddc-435e-40f0-9c63-1075cd7da982"
    private val ECG_CHARACTERISTIC_UUID = "95291de0-435e-40f0-9c63-1075cd7da982"
    private val PRESSURE_CHARACTERISTIC_UUID = "95291ddf-435e-40f0-9c63-1075cd7da982"
    private val DEVICE_NAME_CHARACTERISTIC_UUID = "95291de2-435e-40f0-9c63-1075cd7da982"

    private val CONTROL_CHARACTERISTIC_UUID = "95291ddd-435e-40f0-9c63-1075cd7da982"
    private val CCCD_DESCRIPTOR_UUID = "00002902-0000-1000-8000-00805f9b34fb"

    private val CONTROL_START_CMD = byteArrayOf(0x01, 0x03)
    private val CONTROL_STOP_ALL_CMD = byteArrayOf(0x01, 0x00)

    private val notificationQueue = LinkedList<BluetoothGattCharacteristic>()

    private var latestDeviceName: String? = null
    private var latestDeviceMac: String? = null
    private var latestEcg: EcgResult? = null
    private var latestPressure: PressureResult? = null


    override val data: MutableSharedFlow<Resource<IngaDataResult>> = MutableSharedFlow()

    private val bleScanner by lazy { bluetoothAdapter.bluetoothLeScanner }
    private val scanSettings = ScanSettings.Builder()
        .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
        .build()

    private var gatt: BluetoothGatt? = null
    private var isScanning = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var ecgStartRetryJob: Job? = null
    private var disconnectTimeoutJob: Job? = null

    private val opQueue = ArrayDeque<BleOperation>()
    @Volatile private var isProcessingOps = false

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            if (result.device.address == "D2:92:CD:58:67:65") {
                scope.launch { data.emit(Resource.Loading(message="Connecting to device...")) }
                if (isScanning) {
                    isScanning = false
                    bleScanner.stopScan(this)
                    Log.d(TAG, "Connecting GATT to ${result.device.address}")
                    result.device.connectGatt(context, false, gattCallback)
                }
            }
        }
    }

    private var currentConnectionAttempt = 1
    private val MAXIMUM_CONNECTION_ATTEMPTS = 5

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            Log.d(TAG, "onConnectionStateChange status=$status newState=$newState")
            if (status == BluetoothGatt.GATT_SUCCESS) {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    scope.launch { data.emit(Resource.Loading(message = "Discovering services...")) }
                    this@IngaBleReceiveManger.gatt = gatt
                    gatt.discoverServices()
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    disconnectTimeoutJob?.cancel()
                    scope.launch {
                        data.emit(Resource.Success(IngaDataResult(null, null, null, ConnectionState.Disconnected)))
                    }
                    cleanup()
                }
            } else {
                Log.w(TAG, "Connection failed status=$status")
                gatt.close()
                currentConnectionAttempt += 1
                scope.launch {
                    data.emit(Resource.Loading(message = "Attempting to connect $currentConnectionAttempt/$MAXIMUM_CONNECTION_ATTEMPTS"))
                }
                if (currentConnectionAttempt <= MAXIMUM_CONNECTION_ATTEMPTS) {
                    startReceiving()
                } else {
                    scope.launch { data.emit(Resource.Error("Could not connect to BLE device")) }
                }
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            Log.d(TAG, "onServicesDiscovered status=$status")
            if (status != BluetoothGatt.GATT_SUCCESS) {
                scope.launch { data.emit(Resource.Error("Service discovery failed: $status")) }
                return
            }
            gatt.services.forEach { svc ->
                Log.d(TAG, "Service ${svc.uuid}")
                svc.characteristics.forEach { ch ->
                    ch.descriptors.forEach { d -> Log.d(TAG, "    Desc ${d.uuid}") }
                }
            }
            scope.launch { data.emit(Resource.Loading(message="Adjusting MTU space...")) }
            gatt.requestMtu(517)
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            Log.d(TAG, "onMtuChanged status=$status mtu=$mtu")
            if (status != BluetoothGatt.GATT_SUCCESS) {
                scope.launch { data.emit(Resource.Error("MTU request failed: $status")) }
                return
            }
            notificationQueue.clear()
            findCharacteristic(DATA_SERVICE_UUID, ECG_CHARACTERISTIC_UUID)?.let { notificationQueue.add(it) }
            findCharacteristic(DATA_SERVICE_UUID, PRESSURE_CHARACTERISTIC_UUID)?.let { notificationQueue.add(it) }
            enableNextNotification()
        }

        // Helper to enable notification for next characteristic
        private fun enableNextNotification() {
            if (notificationQueue.isNotEmpty()) {
                enableNotifications(notificationQueue.peek())
            }
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            Log.d(TAG, "onDescriptorWrite uuid=${descriptor.uuid} status=$status")
            if (descriptor.uuid == UUID.fromString(CCCD_DESCRIPTOR_UUID)) {
                notificationQueue.poll()
                enableNextNotification()
                if (notificationQueue.isEmpty() && status == BluetoothGatt.GATT_SUCCESS) {
                    scope.launch { data.emit(Resource.Success(IngaDataResult(null, null, null, ConnectionState.Connected))) }
                    // After fully enabling notifications, read device name
                    readDeviceName()
                    scope.launch {
                        delay(150L)
                        sendEcgAndPressureStartCommand()
                        scheduleEcgStartRetry()
                    }
                } else if (status != BluetoothGatt.GATT_SUCCESS) {
                    scope.launch { data.emit(Resource.Error("Enable notification failed: $status")) }
                }
            }
        }

        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            if (characteristic.uuid.toString() == DEVICE_NAME_CHARACTERISTIC_UUID && status == BluetoothGatt.GATT_SUCCESS) {
                val name = characteristic.value?.toString(Charsets.UTF_8) ?: ""
                val deviceId = gatt.device.address
                scope.launch {
                    data.emit(
                        Resource.Success(
                            IngaDataResult(
                                device = IngaDevice(name, deviceId),
                                ecg = latestEcg,
                                pressureResult = latestPressure,
                                connectionState = ConnectionState.Connected
                            )
                        )
                    )
                }
            }
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            Log.d(TAG, "onCharacteristicWrite uuid=${characteristic.uuid} status=$status")
            when (characteristic.uuid.toString()) {
                CONTROL_CHARACTERISTIC_UUID -> {
                    if (status == BluetoothGatt.GATT_SUCCESS) {
                        Log.d(TAG, "Control command acknowledged")
                    } else {
                        Log.w(TAG, "Control command failed status=$status")
                    }
                }
                DEVICE_NAME_CHARACTERISTIC_UUID -> {
                    if (status == BluetoothGatt.GATT_SUCCESS) {
                        Log.d(TAG, "Device name write success, confirming with read")
                        readDeviceName()
                    } else {
                        Log.w(TAG, "Device name write failed status=$status")
                    }
                }
            }
        }

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            when (characteristic.uuid.toString()) {
                ECG_CHARACTERISTIC_UUID -> {
                    ecgStartRetryJob?.cancel()
                    latestEcg = EcgPacketParser.parse(characteristic.value)
                }
                PRESSURE_CHARACTERISTIC_UUID -> {
                    latestPressure = PressurePacketParser.parsePressureMeasurementResult(characteristic.value)
                }
            }
            scope.launch {
                data.emit(
                    Resource.Success(
                        IngaDataResult(
                            device = if (latestDeviceName != null && latestDeviceMac != null)
                                IngaDevice(latestDeviceName!!, latestDeviceMac!!)
                            else null,
                            ecg = latestEcg,
                            pressureResult = latestPressure,
                            connectionState = ConnectionState.Connected
                        )
                    )
                )
            }
        }

    }

    private fun scheduleEcgStartRetry() {
        ecgStartRetryJob?.cancel()
        ecgStartRetryJob = scope.launch {
            delay(3000L)
            Log.d(TAG, "No ECG yet, resending start command")
            sendEcgAndPressureStartCommand()
        }
    }

    private fun enableNotifications(characteristic: BluetoothGattCharacteristic) {
        val props = characteristic.properties
        val cccdUuid = UUID.fromString(CCCD_DESCRIPTOR_UUID)
        if (gatt?.setCharacteristicNotification(characteristic, true) != true) {
            Log.w(TAG, "setCharacteristicNotification failed")
            return
        }
        val cccd = characteristic.getDescriptor(cccdUuid)
        if (cccd == null) {
            Log.w(TAG, "CCCD missing on characteristic")
            return
        }
        val enableValue = when {
            (props and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0 ->
                BluetoothGattDescriptor.ENABLE_INDICATION_VALUE.also { Log.d(TAG, "Using INDICATE") }
            (props and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0 ->
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE.also { Log.d(TAG, "Using NOTIFY") }
            else -> {
                Log.w(TAG, "Characteristic lacks NOTIFY/INDICATE")
                return
            }
        }
        cccd.value = enableValue
        val ok = gatt?.writeDescriptor(cccd) ?: false
        Log.d(TAG, "CCCD write enqueued=$ok value=${enableValue.joinToString { String.format("%02X", it) }}")
    }

    private fun findCharacteristic(serviceUUID: String, characteristicUUID: String): BluetoothGattCharacteristic? {
        return gatt
            ?.getService(UUID.fromString(serviceUUID))
            ?.getCharacteristic(UUID.fromString(characteristicUUID))
    }

    override fun startReceiving() {
        scope.launch { data.emit(Resource.Loading(message="Scanning BLE devices...")) }
        if (!isScanning) {
            isScanning = true
            bleScanner.startScan(null, scanSettings, scanCallback)
            Log.d(TAG, "Started scan")
        }
    }

    override fun reconnect() {
        gatt?.connect()
    }

    override fun disconnect() {
        scope.launch { safeDisconnect(forceCloseTimeoutMs = 2000L) }
    }

    override fun closeConnection() {
        ecgStartRetryJob?.cancel()
        bleScanner.stopScan(scanCallback)
        scope.launch { safeDisconnect(closeGatt = true, forceCloseTimeoutMs = 750L, alwaysForceCloseDelayMs = 500L) }
    }

    private suspend fun safeDisconnect(
        closeGatt: Boolean = false,
        forceCloseTimeoutMs: Long = 0L,
        alwaysForceCloseDelayMs: Long = 0L
    ) {
        ecgStartRetryJob?.cancel()
        val g = gatt ?: return
        scope.launch { data.emit(Resource.Loading(message = "Disconnecting...")) }
        try {
            // Stop measurements (write with response for reliability)
            sendControlCommand(CONTROL_STOP_ALL_CMD, preferNoResponse = false)

            // Disable notifications
            try {
                val cccdUuid = UUID.fromString(CCCD_DESCRIPTOR_UUID)
                g.services?.forEach { svc ->
                    svc.characteristics.forEach { ch ->
                        val hasNotify = (ch.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0
                        val hasIndicate = (ch.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
                        if (hasNotify || hasIndicate) {
                            g.setCharacteristicNotification(ch, false)
                            ch.getDescriptor(cccdUuid)?.let { d ->
                                d.value = BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
                                g.writeDescriptor(d)
                            }
                        }
                    }
                }
            } catch (_: Exception) {}
            delay(200)
            g.disconnect()

            // Disconnect timeout (if requested)
            if (forceCloseTimeoutMs > 0) {
                disconnectTimeoutJob?.cancel()
                disconnectTimeoutJob = scope.launch {
                    delay(forceCloseTimeoutMs)
                    if (gatt != null) {
                        Log.w(TAG, "Disconnect timeout; forcing close")
                        cleanup()
                        data.emit(Resource.Success(IngaDataResult(null, null, null, ConnectionState.Disconnected)))
                    }
                }
            }

            // Always force close after a short grace if specified
            if (alwaysForceCloseDelayMs > 0) {
                scope.launch {
                    delay(alwaysForceCloseDelayMs)
                    if (gatt != null) {
                        Log.w(TAG, "Force closing GATT (grace elapsed)")
                        cleanup()
                        data.emit(Resource.Success(IngaDataResult(null, null, null, ConnectionState.Disconnected)))
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "safeDisconnect error: ${e.message}")
            cleanup()
            scope.launch {
                data.emit(Resource.Success(IngaDataResult(null, null, null, ConnectionState.Disconnected)))
            }
        } finally {
            if (closeGatt) {
                cleanup()
            }
        }
    }

    private fun sendControlCommand(payload: ByteArray, preferNoResponse: Boolean = true) {
        val ctrl = findCharacteristic(DATA_SERVICE_UUID, CONTROL_CHARACTERISTIC_UUID)
        if (ctrl == null) {
            Log.w(TAG, "Control characteristic not found for payload ${payload.joinToString { String.format("%02X", it) }}")
            return
        }
        ctrl.value = payload
        ctrl.writeType = if (preferNoResponse &&
            (ctrl.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
        ) BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT

        val enqueued = gatt?.writeCharacteristic(ctrl) ?: false
        Log.d(TAG, "Control write enqueued=$enqueued value=${payload.joinToString { String.format("%02X", it) }} writeType=${ctrl.writeType}")
        if (!enqueued && ctrl.writeType == BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) {
            ctrl.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            val retry = gatt?.writeCharacteristic(ctrl) ?: false
            Log.d(TAG, "Control fallback write enqueued=$retry")
        }
    }

    private fun sendEcgAndPressureStartCommand() {
        sendControlCommand(CONTROL_START_CMD, preferNoResponse = true)
    }


    private fun enqueue(op: BleOperation) {
        opQueue.addLast(op)
        if (!isProcessingOps) processNext()
    }

    private fun processNext() {
        if (isProcessingOps) return
        if (gatt == null) {
            opQueue.clear()
            return
        }
        val next = opQueue.removeFirstOrNull() ?: return
        isProcessingOps = true
        val ok = next.execute(gatt!!)
        if (!ok) {
            // Fail fast: mark processing false and continue to next
            isProcessingOps = false
            processNext()
        }
    }

    // Call this from completion callbacks:
    private fun onGattOpComplete() {
        isProcessingOps = false
        processNext()
    }

    override fun readDeviceName() {
        val char = findCharacteristic(DATA_SERVICE_UUID, DEVICE_NAME_CHARACTERISTIC_UUID)
        if (char != null) {
            gatt?.readCharacteristic(char)
        } else {
            Log.w(TAG, "Device name characteristic not found")
        }
    }

    override fun writeDeviceName(newName: String) {
        val char = findCharacteristic(DATA_SERVICE_UUID, DEVICE_NAME_CHARACTERISTIC_UUID)
        if (char != null) {
            char.value = newName.toByteArray()
            char.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            gatt?.writeCharacteristic(char)
        } else {
            Log.w(TAG, "Device name characteristic not found")
        }
    }

    private fun cleanup() {
        gatt?.close()
        gatt = null
    }
}
