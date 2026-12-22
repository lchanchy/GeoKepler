package com.act.geomapper.data.gnss

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.*
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.util.UUID

sealed class BtGnssEstado {
    object Desconectado : BtGnssEstado()
    object Conectando   : BtGnssEstado()
    data class Conectado(val nombre: String) : BtGnssEstado()
    data class Error(val mensaje: String)    : BtGnssEstado()
}

class GnssBluetoothService(context: Context) {
    private val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
    private val _dispositivos = MutableStateFlow<List<BluetoothDevice>>(emptyList())
    val dispositivosEmparejados = _dispositivos.asStateFlow()

    @SuppressLint("MissingPermission")
    fun cargarEmparejados(): String? {
        _dispositivos.value = emptyList()
        return try {
            if (adapter?.isEnabled != true) return "Activa Bluetooth para buscar receptores."
            _dispositivos.value = adapter.bondedDevices.toList()
            null
        } catch (_: SecurityException) {
            "Autoriza Dispositivos cercanos en los ajustes de GeoKepler."
        }
    }

    @SuppressLint("MissingPermission")
    fun crearSocket(device: BluetoothDevice): android.bluetooth.BluetoothSocket {
        if (adapter?.isEnabled != true) throw java.io.IOException("Activa Bluetooth")
        adapter.cancelDiscovery()
        return device.createRfcommSocketToServiceRecord(UUID.fromString("00001101-0000-1000-8000-00805F9B34FB"))
    }
}
