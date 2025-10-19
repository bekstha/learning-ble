package com.example.learning_ble.presentation

import androidx.compose.runtime.Composable
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController

@Composable
fun Navigation(
    onBluetoothStateChanged:()->Unit
) {
    val navController = rememberNavController()

    NavHost(navController= navController, startDestination = Screen.StartScreen.route){
        composable(route = Screen.StartScreen.route){
            StartScreen(navController = navController)
        }

        composable(route = Screen.DeviceDetailScreen.route) {
            DeviceDetailScreen(onBluetoothStateChanged)
        }
    }
}

sealed class Screen(val route: String) {
    object StartScreen : Screen("start_screen")
    object DeviceDetailScreen : Screen("device_detail_screen")
}
