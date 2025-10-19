// Kotlin
package com.example.learning_ble.data.ble

import android.Manifest
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import androidx.annotation.RequiresPermission
import java.util.UUID

sealed class GattOperation {
    abstract fun execute(gatt: BluetoothGatt): Boolean

    data class MtuRequest(val mtu: Int) : GattOperation() {
        @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
        override fun execute(gatt: BluetoothGatt): Boolean {
            gatt.requestMtu(mtu)
            return true
        }
    }

    data class EnableNotifications(
        val serviceUuid: UUID,
        val characteristicUuid: UUID,
        val cccdUuid: UUID
    ) : GattOperation() {
        @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
        override fun execute(gatt: BluetoothGatt): Boolean {
            val ch = gatt.getService(serviceUuid)?.getCharacteristic(characteristicUuid) ?: return false
            val props = ch.properties
            val enableValue = when {
                (props and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0 ->
                    BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                (props and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0 ->
                    BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                else -> return false
            }
            if (!gatt.setCharacteristicNotification(ch, true)) return false
            val cccd = ch.getDescriptor(cccdUuid) ?: return false
            cccd.value = enableValue
            return gatt.writeDescriptor(cccd) // async
        }
    }

    data class DisableNotifications(
        val serviceUuid: UUID,
        val characteristicUuid: UUID,
        val cccdUuid: UUID
    ) : GattOperation() {
        @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
        override fun execute(gatt: BluetoothGatt): Boolean {
            val ch = gatt.getService(serviceUuid)?.getCharacteristic(characteristicUuid) ?: return false
            if (!gatt.setCharacteristicNotification(ch, false)) return false
            val cccd = ch.getDescriptor(cccdUuid) ?: return false
            cccd.value = BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
            return gatt.writeDescriptor(cccd) // async
        }
    }

    data class ReadCharacteristic(
        val serviceUuid: UUID,
        val characteristicUuid: UUID
    ) : GattOperation() {
        @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
        override fun execute(gatt: BluetoothGatt): Boolean {
            val ch = gatt.getService(serviceUuid)?.getCharacteristic(characteristicUuid) ?: return false
            return gatt.readCharacteristic(ch)
        }
    }

    data class WriteCharacteristic(
        val serviceUuid: UUID,
        val characteristicUuid: UUID,
        val payload: ByteArray,
        val preferNoResponse: Boolean = true
    ) : GattOperation() {
        @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
        override fun execute(gatt: BluetoothGatt): Boolean {
            val ch = gatt.getService(serviceUuid)?.getCharacteristic(characteristicUuid) ?: return false
            val canNoResp = (ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
            ch.writeType =
                if (preferNoResponse && canNoResp) BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            ch.value = payload
            val enqueued = gatt.writeCharacteristic(ch)
            return if (ch.writeType == BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) false else enqueued
        }
    }
}
