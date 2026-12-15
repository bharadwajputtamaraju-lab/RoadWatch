package com.roadwatch.app.service

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import androidx.core.content.ContextCompat

data class WifiConnectionInfo(
    val isConnectedToWifi: Boolean = false,
    val ssid: String? = null,
    val bssid: String? = null
)

/**
 * Safely reads current Wi-Fi SSID + router BSSID (for Home/Office Trusted Wi-Fi suppression)
 * and paired Bluetooth device names (for Car/Bike auto-start), working completely offline.
 */
object ConnectivityHelper {

    @SuppressLint("MissingPermission")
    fun getCurrentWifiInfo(context: Context): WifiConnectionInfo {
        return runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = cm.activeNetwork ?: return WifiConnectionInfo()
            val caps = cm.getNetworkCapabilities(network) ?: return WifiConnectionInfo()
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                return WifiConnectionInfo(isConnectedToWifi = false)
            }

            val hasFineLoc = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED

            if (!hasFineLoc) {
                return WifiConnectionInfo(isConnectedToWifi = true)
            }

            val wifiInfo: WifiInfo? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                caps.transportInfo as? WifiInfo
            } else {
                null
            } ?: run {
                val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                @Suppress("DEPRECATION")
                wm.connectionInfo
            }

            val cleanSsid = wifiInfo?.ssid
                ?.trim()
                ?.removeSurrounding("\"")
                ?.takeIf { it.isNotBlank() && !it.equals("<unknown ssid>", ignoreCase = true) }

            val cleanBssid = wifiInfo?.bssid
                ?.trim()
                ?.takeIf { it.isNotBlank() && it != "02:00:00:00:00:00" }

            WifiConnectionInfo(
                isConnectedToWifi = true,
                ssid = cleanSsid,
                bssid = cleanBssid
            )
        }.getOrDefault(WifiConnectionInfo())
    }

    fun getCurrentWifiSsid(context: Context): String? = getCurrentWifiInfo(context).ssid

    @SuppressLint("MissingPermission")
    fun getPairedBluetoothDeviceNames(context: Context): List<String> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return emptyList()
        }
        return runCatching {
            val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
            bm.adapter?.bondedDevices
                ?.mapNotNull { it.name?.trim() }
                ?.filter { it.isNotBlank() }
                ?.distinct()
                ?.sorted()
                .orEmpty()
        }.getOrDefault(emptyList())
    }
}
