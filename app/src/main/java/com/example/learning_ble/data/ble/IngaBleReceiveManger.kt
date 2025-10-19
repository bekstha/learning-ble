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
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import com.example.learning_ble.data.ConnectionState
import com.example.learning_ble.data.DeviceStatus
import com.example.learning_ble.data.DeviceStatusParser
import com.example.learning_ble.data.EcgPacketParser
import com.example.learning_ble.data.EcgResult
import com.example.learning_ble.data.IngaDataResult
import com.example.learning_ble.data.IngaDevice
import com.example.learning_ble.data.IngaReceiveManager
import com.example.learning_ble.data.PressurePacketParser
import com.example.learning_ble.data.PressureResult
import com.example.learning_ble.util.Resource
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import java.util.UUID
import javax.inject.Inject
import kotlin.text.clear
import kotlin.text.toInt

@SuppressLint("MissingPermission")
class IngaBleReceiveManger @Inject constructor(
    private val bluetoothAdapter: BluetoothAdapter,
    private val context: Context
) : IngaReceiveManager {

    private val TAG = "IngaBleRx"

    private val DATA_SERVICE_UUID = UUID.fromString("95291ddc-435e-40f0-9c63-1075cd7da982")
    private val DEVICE_STATUS_CHARACTERISTIC_UUID = UUID.fromString("95291dde-435e-40f0-9c63-1075cd7da982")
    private val ECG_CHARACTERISTIC_UUID = UUID.fromString("95291de0-435e-40f0-9c63-1075cd7da982")
    private val PRESSURE_CHARACTERISTIC_UUID = UUID.fromString("95291ddf-435e-40f0-9c63-1075cd7da982")
    private val DEVICE_NAME_CHARACTERISTIC_UUID = UUID.fromString("95291de2-435e-40f0-9c63-1075cd7da982")
    private val CONTROL_CHARACTERISTIC_UUID = UUID.fromString("95291ddd-435e-40f0-9c63-1075cd7da982")
    private val CCCD_DESCRIPTOR_UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    private val BATTERY_SERVICE_UUID = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")
    private val BATTERY_LEVEL_CHARACTERISTIC_UUID =
        UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb")

    private val CONTROL_START_CMD = byteArrayOf(0x01, 0x03)
    private val CONTROL_STOP_ALL_CMD = byteArrayOf(0x01, 0x00)

    private var latestDeviceName: String? = null
    private var latestDeviceMac: String? = null
    private var latestEcg: EcgResult? = null
    private var latestPressure: PressureResult? = null
    private var latestDeviceStatus: DeviceStatus? = null
    private var latestBatteryPercent: Int? = null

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

    // Operation queue (single peripheral)
    private val opQueue: ArrayDeque<GattOperation> = ArrayDeque()
    @Volatile private var pendingOp: GattOperation? = null


    private fun forceCloseGatt() {
        try { gatt?.disconnect() } catch (_: Exception) {}
        try { gatt?.close() } catch (_: Exception) {}
        gatt = null
    }

    @Synchronized
    private fun resetState() {
        ecgStartRetryJob?.cancel()
        disconnectTimeoutJob?.cancel()
        isScanning = false
        try { bleScanner.stopScan(scanCallback) } catch (_: Exception) {}
        opQueue.clear()
        pendingOp = null
        try { gatt?.disconnect() } catch (_: Exception) {}
        try { gatt?.close() } catch (_: Exception) {}
        gatt = null
        currentConnectionAttempt = 1
        latestDeviceName = null
        latestDeviceMac = null
        latestEcg = null
        latestPressure = null
        latestDeviceStatus = null
        latestBatteryPercent = null
        //Add this to ensure no stale GATT reference
    }


    private fun stopScanIfRunning() {
        if (isScanning) {
            try { bleScanner.stopScan(scanCallback) } catch (_: Exception) {}
            isScanning = false
            Log.d(TAG, "Scan stopped")
        }
    }

    private val btStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            if (intent.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
            when (state) {
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                    Log.d(TAG, "Bluetooth off -> releasing BLE resources")
                    stopScanIfRunning()
                    forceCloseGatt()
                    resetState()
                    scope.launch {
                        data.emit(
                            Resource.Success(
                                IngaDataResult(
                                    device = null,
                                    ecg = null,
                                    pressureResult = null,
                                    deviceStatus = null,
                                    batteryPercent = null,
                                    connectionState = ConnectionState.Disconnected
                                )
                            )
                        )
                    }
                }
                BluetoothAdapter.STATE_ON -> {
                    Log.d(TAG, "Bluetooth on -> ready")
                    // Fresh scan only if we have no active GATT
                    if (gatt == null) {
                        startReceiving()
                    }
                }
            }
        }
    }

    init {
        context.registerReceiver(
            btStateReceiver,
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
        )
    }

    private fun unregisterBtReceiver() {
        try { context.unregisterReceiver(btStateReceiver) } catch (_: Exception) {}
    }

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
            if (!bluetoothAdapter.isEnabled) {
                Log.d(TAG, "Adapter disabled during state change -> ignoring and cleaning")
                cleanup()
                scope.launch {
                    data.emit(Resource.Success(IngaDataResult(null, null, null, null, null, ConnectionState.Disconnected)))
                }
                return
            }
            if (status == BluetoothGatt.GATT_SUCCESS) {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    scope.launch { data.emit(Resource.Loading(message = "Discovering services...")) }
                    this@IngaBleReceiveManger.gatt = gatt
                    gatt.discoverServices()
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    disconnectTimeoutJob?.cancel()
                    scope.launch {
                        data.emit(Resource.Success(IngaDataResult(null, null, null, null, null, ConnectionState.Disconnected)))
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
            if (!bluetoothAdapter.isEnabled) return
            Log.d(TAG, "onServicesDiscovered status=$status")
            if (status != BluetoothGatt.GATT_SUCCESS) {
                scope.launch { data.emit(Resource.Error("Service discovery failed: $status")) }
                return
            }
            gatt.services.forEach { svc ->
                Log.d(TAG, "Service ${svc.uuid}")
            }
            scope.launch { data.emit(Resource.Loading(message="Adjusting MTU space...")) }
            enqueue(GattOperation.MtuRequest(517))
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            Log.d(TAG, "onMtuChanged status=$status mtu=$mtu")
            if (pendingOp is GattOperation.MtuRequest) completePending()
            if (status != BluetoothGatt.GATT_SUCCESS) {
                scope.launch { data.emit(Resource.Error("MTU request failed: $status")) }
                return
            }
            // Queue notification enabling + device name read + start command
            enqueue(
                GattOperation.ReadCharacteristic(
                    BATTERY_SERVICE_UUID,
                    BATTERY_LEVEL_CHARACTERISTIC_UUID,
                )
            )
            enqueue(
                GattOperation.EnableNotifications(
                    DATA_SERVICE_UUID,
                    ECG_CHARACTERISTIC_UUID,
                    CCCD_DESCRIPTOR_UUID
                )
            )
            enqueue(
                GattOperation.EnableNotifications(
                    DATA_SERVICE_UUID,
                    PRESSURE_CHARACTERISTIC_UUID,
                    CCCD_DESCRIPTOR_UUID
                )
            )
            enqueue(
                GattOperation.EnableNotifications(
                    DATA_SERVICE_UUID,
                    DEVICE_STATUS_CHARACTERISTIC_UUID,
                    CCCD_DESCRIPTOR_UUID
                )
            )
            enqueue(
                GattOperation.EnableNotifications(
                    BATTERY_SERVICE_UUID,
                    BATTERY_LEVEL_CHARACTERISTIC_UUID,
                    CCCD_DESCRIPTOR_UUID
                )
            )
            enqueue(
                GattOperation.ReadCharacteristic(
                    DATA_SERVICE_UUID,
                    DEVICE_NAME_CHARACTERISTIC_UUID
                )
            )
            enqueue(
                GattOperation.WriteCharacteristic(
                    DATA_SERVICE_UUID,
                    CONTROL_CHARACTERISTIC_UUID,
                    CONTROL_START_CMD,
                    preferNoResponse = true
                )
            )
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            Log.d(TAG, "onDescriptorWrite uuid=${descriptor.uuid} status=$status")
            val op = pendingOp
            if (op is GattOperation.EnableNotifications &&
                descriptor.uuid == CCCD_DESCRIPTOR_UUID &&
                descriptor.characteristic.uuid == op.characteristicUuid
            ) {
                completePending()
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    scope.launch { data.emit(Resource.Error("Enable notification failed: $status")) }
                } else {
                    scope.launch {
                        // Emit connected after notifications ready (first completion)
                        data.emit(
                            Resource.Success(
                                IngaDataResult(
                                    device = currentDevice(),
                                    ecg = latestEcg,
                                    pressureResult = latestPressure,
                                    deviceStatus = latestDeviceStatus,
                                    batteryPercent = latestBatteryPercent,
                                    connectionState = ConnectionState.Connected
                                )
                            )
                        )
                    }
                }
            }
        }

        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            val op = pendingOp
            if (op is GattOperation.ReadCharacteristic &&
                characteristic.uuid == op.characteristicUuid
            ) {
                completePending()
            }
            if (status == BluetoothGatt.GATT_SUCCESS) {
                when (characteristic.uuid) {
                    DEVICE_NAME_CHARACTERISTIC_UUID -> {
                        latestDeviceName = characteristic.value?.toString(Charsets.UTF_8) ?: ""
                        latestDeviceMac = gatt.device.address
                    }
                    BATTERY_LEVEL_CHARACTERISTIC_UUID -> {
                        latestBatteryPercent = characteristic.value
                            ?.firstOrNull()
                            ?.toInt()
                            ?.and(0xFF)   // unsigned
                    }
                }
                scope.launch {
                    data.emit(
                        Resource.Success(
                            IngaDataResult(
                                device = currentDevice(),
                                ecg = latestEcg,
                                pressureResult = latestPressure,
                                deviceStatus = latestDeviceStatus,
                                batteryPercent = latestBatteryPercent,
                                connectionState = ConnectionState.Connected
                            )
                        )
                    )
                }
            }
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            val op = pendingOp
            if (op is GattOperation.WriteCharacteristic &&
                characteristic.uuid == op.characteristicUuid &&
                characteristic.writeType == BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            ) {
                completePending()
            }
            if (characteristic.uuid == CONTROL_CHARACTERISTIC_UUID && status == BluetoothGatt.GATT_SUCCESS &&
                op is GattOperation.WriteCharacteristic && op.payload.contentEquals(CONTROL_START_CMD)
            ) {
                scheduleEcgStartRetry()
            }
        }

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            when (characteristic.uuid) {
                ECG_CHARACTERISTIC_UUID -> {
                    ecgStartRetryJob?.cancel()
                    latestEcg = EcgPacketParser.parse(characteristic.value)
                }
                PRESSURE_CHARACTERISTIC_UUID -> {
                    latestPressure = PressurePacketParser.parsePressureMeasurementResult(characteristic.value)
                }
                DEVICE_STATUS_CHARACTERISTIC_UUID -> {
                    latestDeviceStatus = DeviceStatusParser.parseStatusFrame(characteristic.value)
                }
                BATTERY_LEVEL_CHARACTERISTIC_UUID -> {
                    latestBatteryPercent = characteristic.value?.getOrNull(0)?.toInt()
                }
            }
            scope.launch {
                data.emit(
                    Resource.Success(
                        IngaDataResult(
                            device = currentDevice(),
                            ecg = latestEcg,
                            pressureResult = latestPressure,
                            deviceStatus = latestDeviceStatus,
                            batteryPercent = latestBatteryPercent,
                            connectionState = ConnectionState.Connected
                        )
                    )
                )
            }
        }
    }

    private fun currentDevice(): IngaDevice? =
        if (latestDeviceName != null && latestDeviceMac != null)
            IngaDevice(latestDeviceName!!, latestDeviceMac!!)
        else null

    private fun scheduleEcgStartRetry() {
        ecgStartRetryJob?.cancel()
        ecgStartRetryJob = scope.launch {
            delay(3000L)
            Log.d(TAG, "No ECG yet, resending start command")
            enqueue(
                GattOperation.WriteCharacteristic(
                    DATA_SERVICE_UUID,
                    CONTROL_CHARACTERISTIC_UUID,
                    CONTROL_START_CMD,
                    preferNoResponse = true
                )
            )
        }
    }

    // Queue helpers
    @Synchronized
    private fun enqueue(op: GattOperation) {
        opQueue.addLast(op)
        if (pendingOp == null) processNext()
    }

    @Synchronized
    private fun processNext() {
        if (pendingOp != null) return
        val g = gatt ?: run {
            opQueue.clear()
            return
        }
        val next = opQueue.removeFirstOrNull() ?: return
        pendingOp = next
        val async = next.execute(g)
        if (!async) {
            // Completed synchronously
            completePending()
        }
    }

    @Synchronized
    private fun completePending() {
        pendingOp = null
        processNext()
    }

    private fun findCharacteristic(serviceUUID: UUID, characteristicUUID: UUID): BluetoothGattCharacteristic? {
        return gatt?.getService(serviceUUID)?.getCharacteristic(characteristicUUID)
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
        // Prevent using stale GATT after adapter restart
        if (gatt == null) {
            Log.d(TAG, "No GATT to reconnect; starting fresh scan")
            startReceiving()
        } else {
            gatt?.connect()
        }
    }

    override fun disconnect() {
        scope.launch { safeDisconnect(forceCloseTimeoutMs = 2000L) }
    }

    override fun readDeviceName() {
        enqueue(GattOperation.ReadCharacteristic(DATA_SERVICE_UUID, DEVICE_NAME_CHARACTERISTIC_UUID))
    }

    override fun writeDeviceName(newName: String) {
        enqueue(
            GattOperation.WriteCharacteristic(
                DATA_SERVICE_UUID,
                DEVICE_NAME_CHARACTERISTIC_UUID,
                newName.toByteArray(),
                preferNoResponse = false
            )
        )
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
            enqueue(
                GattOperation.WriteCharacteristic(
                    DATA_SERVICE_UUID,
                    CONTROL_CHARACTERISTIC_UUID,
                    CONTROL_STOP_ALL_CMD,
                    preferNoResponse = false
                )
            )
            delay(200)
            g.disconnect()
            if (forceCloseTimeoutMs > 0) {
                disconnectTimeoutJob?.cancel()
                disconnectTimeoutJob = scope.launch {
                    delay(forceCloseTimeoutMs)
                    if (gatt != null) {
                        Log.w(TAG, "Disconnect timeout; forcing close")
                        cleanup()
                        data.emit(Resource.Success(IngaDataResult(null, null, null, null, null, ConnectionState.Disconnected)))
                    }
                }
            }
            if (alwaysForceCloseDelayMs > 0) {
                scope.launch {
                    delay(alwaysForceCloseDelayMs)
                    if (gatt != null) {
                        Log.w(TAG, "Force closing GATT (grace elapsed)")
                        cleanup()
                        data.emit(Resource.Success(IngaDataResult(null, null, null, null, null, ConnectionState.Disconnected)))
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "safeDisconnect error: ${e.message}")
            cleanup()
            scope.launch {
                data.emit(Resource.Success(IngaDataResult(null, null, null, null, null, ConnectionState.Disconnected)))
            }
        } finally {
            if (closeGatt) {
                cleanup()
            }
        }
    }

    // kotlin
    private fun cleanup() {
        ecgStartRetryJob?.cancel()
        disconnectTimeoutJob?.cancel()
        if (isScanning) {
            try { bleScanner.stopScan(scanCallback) } catch (e: Exception) {
                Log.w(TAG, "stopScan error: ${e.message}")
            }
            isScanning = false
        }
        opQueue.clear()
        pendingOp = null
        gatt?.close()
        gatt = null
    }

    override fun closeConnection() {
        ecgStartRetryJob?.cancel()
        disconnectTimeoutJob?.cancel()
        if (isScanning) {
            try { bleScanner.stopScan(scanCallback) } catch (_: Exception) {}
            isScanning = false
        }
        scope.launch { safeDisconnect(closeGatt = true, forceCloseTimeoutMs = 500L) }
        unregisterBtReceiver()
    }

}
