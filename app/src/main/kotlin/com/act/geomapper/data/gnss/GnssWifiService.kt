package com.act.geomapper.data.gnss

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.Socket

sealed class WifiGnssEstado {
    object Desconectado : WifiGnssEstado()
    object Conectando   : WifiGnssEstado()
    data class Conectado(val host: String, val puerto: Int) : WifiGnssEstado()
    data class Error(val mensaje: String)                   : WifiGnssEstado()
}

// El punto de acceso del receptor puede no tener Internet. Solo el socket
// del receptor usa esa red. El caster conserva la ruta de datos de Android.
internal fun socketWifi(context: Context, ip: String): Socket {
    if (ip == "127.0.0.1" || ip == "localhost") return Socket()
    val cm = context.getSystemService(ConnectivityManager::class.java)
    val red = cm.allNetworks.firstOrNull {
        cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    } ?: return Socket()
    return red.socketFactory.createSocket()
}
