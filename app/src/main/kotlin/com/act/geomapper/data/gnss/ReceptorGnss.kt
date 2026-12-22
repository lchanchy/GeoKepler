package com.act.geomapper.data.gnss

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.*
import java.io.*
import java.net.InetSocketAddress

class ReceptorGnss(private val context: Context) : IGnssDevice {
    val bluetooth = GnssBluetoothService(context)
    val bt = MutableStateFlow<BtGnssEstado>(BtGnssEstado.Desconectado)
    val wifi = MutableStateFlow<WifiGnssEstado>(WifiGnssEstado.Desconectado)
    private val fix = MutableStateFlow<GnssFix?>(null)
    override val fixActual = fix.asStateFlow()
    override val lineaRaw = MutableSharedFlow<String>(extraBufferCapacity = 4096,
        onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    internal val sesionActual get() = sesion
    @Volatile private var sesion: Sesion? = null
    private var job: Job? = null
    @Volatile private var salida: OutputStream? = null
    override val conectado get() = salida != null
    val seleccionado get() = sesion != null

    @Synchronized fun desconectar() {
        sesion?.cancelar()
        sesion = null
        job?.cancel()
        salida = null
        fix.value = null
        bt.value = BtGnssEstado.Desconectado
        wifi.value = WifiGnssEstado.Desconectado
    }

    @SuppressLint("MissingPermission")
    fun conectar(device: BluetoothDevice) = iniciar(true) { actual ->
        bluetooth.crearSocket(device).use { socket ->
            actual.registrar(socket)
            socket.connect()
            leer(actual, socket.inputStream, socket.outputStream) {
                bt.value = BtGnssEstado.Conectado(device.name ?: device.address)
            }
        }
    }

    fun conectar(ip: String, puerto: Int) = iniciar(false) { actual ->
        socketWifi(context, ip).use { socket ->
            actual.registrar(socket)
            socket.connect(InetSocketAddress(ip, puerto), 8000)
            socket.soTimeout = 15000
            leer(actual, socket.getInputStream(), socket.getOutputStream()) {
                wifi.value = WifiGnssEstado.Conectado(ip, puerto)
            }
        }
    }

    @Synchronized private fun iniciar(esBt: Boolean, abrir: (Sesion) -> Unit) {
        desconectar()
        val actual = Sesion()
        sesion = actual
        fun estado(error: String?) {
            if (esBt) bt.value = error?.let { BtGnssEstado.Error(it) } ?: BtGnssEstado.Conectando
            else wifi.value = error?.let { WifiGnssEstado.Error(it) } ?: WifiGnssEstado.Conectando
        }
        estado(null)
        job = scope.launch {
            var fallos = 0
            while (isActive) {
                try {
                    abrir(actual)
                } catch (e: Exception) {
                    synchronized(this@ReceptorGnss) {
                        if (actual !== sesion) return@launch
                        if (fix.value != null) fallos = 0
                        salida = null
                        fix.value = null
                        if (++fallos >= 5 || e is SecurityException || e is IllegalArgumentException) {
                            estado(if (e is SecurityException) "Revisa los permisos de Bluetooth y red" else e.message ?: "Error GNSS")
                            return@launch
                        }
                        estado(null)
                    }
                    delay(3000)
                }
            }
        }
    }

    private fun leer(actual: Sesion, entrada: InputStream, out: OutputStream, listo: () -> Unit) {
        synchronized(this) {
            if (actual !== sesion) return
            listo()
            salida = out
        }
        val parser = NmeaParser()
        val reader = entrada.bufferedReader(Charsets.US_ASCII)
        while (true) {
            val linea = reader.readLine() ?: throw EOFException("El receptor cerró la conexión")
            val punto = parser.parsear(linea)
            synchronized(this) {
                if (actual !== sesion) return
                lineaRaw.tryEmit(linea)
                if (parser.esGga) fix.value = punto
            }
        }
    }

    init {
        scope.launch {
            while (isActive) {
                delay(250)
                fix.update { it?.takeIf(GnssFix::vigente) }
            }
        }
    }

    // NTRIP escribe secuencialmente en IO y recibe los errores de escritura.
    override fun enviarDatos(data: ByteArray) {
        val out = salida ?: throw IOException("Receptor GNSS desconectado")
        out.write(data)
        out.flush()
    }

    fun release() {
        desconectar()
        scope.cancel()
    }
}
