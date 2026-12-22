package com.act.geomapper.data.gnss

import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

interface IGnssDevice {
    val lineaRaw : SharedFlow<String>
    val fixActual: StateFlow<GnssFix?>
    val conectado: Boolean
    fun enviarDatos(data: ByteArray)
}

// Cancelar una coroutine no interrumpe readLine ni connect. Cerrar el socket
// también cubre la carrera entre cancelar y abrir una conexión nueva.
internal class Sesion {
    private var socket: java.io.Closeable? = null
    private var cerrada = false

    @Synchronized fun registrar(recurso: java.io.Closeable) {
        if (cerrada) {
            recurso.close()
            throw kotlinx.coroutines.CancellationException()
        }
        socket = recurso
    }

    @Synchronized fun cancelar() {
        cerrada = true
        val actual = socket ?: return
        kotlinx.coroutines.Dispatchers.IO.dispatch(kotlin.coroutines.EmptyCoroutineContext) {
            runCatching { actual.close() }
        }
    }
}
