package com.example.learning_ble.presentation

import android.bluetooth.BluetoothAdapter
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.learning_ble.data.ConnectionState
import com.example.learning_ble.presentation.permissions.PermissionUtils
import com.example.learning_ble.presentation.permissions.SystemBroadcastReceiver
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.rememberMultiplePermissionsState

@OptIn(ExperimentalPermissionsApi::class)
@Composable
fun DeviceDetailScreen(
    onBluetoothStateChanged: () -> Unit,
    ingaDataViewModel: IngaDataViewModel = hiltViewModel()
) {
    SystemBroadcastReceiver(systemAction = BluetoothAdapter.ACTION_STATE_CHANGED) { bluetoothState ->
        val action = bluetoothState?.action ?: return@SystemBroadcastReceiver
        if (action == BluetoothAdapter.ACTION_STATE_CHANGED) {
            onBluetoothStateChanged()
        }
    }

    val permissionState =
        rememberMultiplePermissionsState(permissions = PermissionUtils.permissions)
    val lifecycleOwner = LocalLifecycleOwner.current
    val bleConnectionState = ingaDataViewModel.connectionState

    DisposableEffect(
        key1 = lifecycleOwner,
        effect = {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_START) {
                    permissionState.launchMultiplePermissionRequest()
                    if (permissionState.allPermissionsGranted && bleConnectionState == ConnectionState.Disconnected) {
                        ingaDataViewModel.reconnect()
                    }
                }
                if (event == Lifecycle.Event.ON_STOP) {
                    if (bleConnectionState == ConnectionState.Connected) {
                        ingaDataViewModel.disconnect()
                    }
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose {
                lifecycleOwner.lifecycle.removeObserver(observer)
            }
        }
    )

    LaunchedEffect(key1 = permissionState.allPermissionsGranted) {
        if (permissionState.allPermissionsGranted) {
            if (bleConnectionState == ConnectionState.Uninitialized) {
                ingaDataViewModel.initializeConnection()
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {

        Column {
            Button(
                onClick = {ingaDataViewModel.disconnect()}
            ) {
                Text("Disconnect")
            }
            Column(
                modifier = Modifier
                    .fillMaxSize(0.6f)
                    .border(
                        BorderStroke(
                            5.dp, Color.Blue
                        ),
                        RoundedCornerShape(10.dp)
                    ),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (bleConnectionState == ConnectionState.CurrentlyInitializing) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        CircularProgressIndicator()
                        if (ingaDataViewModel.initializingMessage != null) {
                            Text(
                                text = ingaDataViewModel.initializingMessage!!
                            )
                        }
                    }
                } else if (!permissionState.allPermissionsGranted) {
                    Text(
                        text = "Go to the app setting and allow the missing permissions.",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(10.dp),
                        textAlign = TextAlign.Center
                    )
                } else if (ingaDataViewModel.errorMessage != null) {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = ingaDataViewModel.errorMessage!!
                        )
                        Button(
                            onClick = {
                                if (permissionState.allPermissionsGranted) {
                                    ingaDataViewModel.initializeConnection()
                                }
                            }
                        ) {
                            Text(
                                "Try again"
                            )
                        }
                    }
                } else if (bleConnectionState == ConnectionState.Connected) {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        val name = ingaDataViewModel.deviceName ?: ""
                        val (editedName, setEditedName) = remember(name) { mutableStateOf(name) }
                        TextField(
                            value = editedName,
                            onValueChange = {
                                setEditedName(it)
                                ingaDataViewModel.updateDeviceName(it)
                            },
                            label = { Text("Device Name") }
                        )
                        // MAC address display
                        Text(
                            text = "MAC: ${ingaDataViewModel.deviceMacAddress ?: "Unknown"}",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        if (ingaDataViewModel.ecgData == null) {
                            Text("Connected, waiting for ECG data...")
                        } else {
                            Text(
                                text = "ecg: ${ingaDataViewModel.ecgData?.samples}",
                                style = MaterialTheme.typography.headlineLarge
                            )
                        }
                        if (ingaDataViewModel.pressureData == null) {
                            Text("Connected, waiting for pressure data...")
                        } else {
                            Text(
                                text = "pressure: ${ingaDataViewModel.pressureData?.pressureValues}",
                                style = MaterialTheme.typography.headlineLarge
                            )
                        }
                    }
                } else if (bleConnectionState == ConnectionState.Disconnected) {
                    Button(onClick = {
                        ingaDataViewModel.initializeConnection()
                    }) {
                        Text("Initialize again")
                    }
                }
            }
        }
    }

}