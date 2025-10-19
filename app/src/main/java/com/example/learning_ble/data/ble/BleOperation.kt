package com.example.learning_ble.data.ble

import android.Manifest
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import androidx.annotation.RequiresPermission

sealed class BleOperation {
    abstract fun execute(gatt: BluetoothGatt): Boolean

    data class CharacteristicRead(val characteristic: BluetoothGattCharacteristic) : BleOperation() {
        @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
        override fun execute(gatt: BluetoothGatt) = gatt.readCharacteristic(characteristic)
    }

    data class CharacteristicWrite(val characteristic: BluetoothGattCharacteristic, val value: ByteArray, val writeType: Int) : BleOperation() {
        @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
        override fun execute(gatt: BluetoothGatt): Boolean {
            characteristic.value = value
            characteristic.writeType = writeType
            return gatt.writeCharacteristic(characteristic)
        }
    }

    data class DescriptorWrite(val descriptor: BluetoothGattDescriptor, val value: ByteArray) : BleOperation() {
        @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
        override fun execute(gatt: BluetoothGatt): Boolean {
            descriptor.value = value
            return gatt.writeDescriptor(descriptor)
        }
    }

    data class RequestMtu(val mtu: Int) : BleOperation() {
        @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
        override fun execute(gatt: BluetoothGatt) = gatt.requestMtu(mtu)
    }
}
