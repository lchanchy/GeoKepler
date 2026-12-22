package com.act.geomapper.data.gnss

import android.util.Base64
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.*
import java.net.InetSocketAddress
import java.net.Socket

sealed class NtripEstado {
    object Desconectado : NtripEstado()
    object Conectando   : NtripEstado()
    data class Conectado(val host: String, val mountpoint: String) : NtripEstado()
    data class Error(val mensaje: String) : NtripEstado()
}

data class NtripConfig(
    val host       : String,
    val puerto     : Int    = 2101,
    val mountpoint : String,
    val usuario    : String = "",
    val contrasena : String = ""
)

class NtripClient(private val gnssDevice: IGnssDevice) {

    private val RECONEXION_DELAY_MS = 5_000L
    private val MAX_REINTENTOS      = 3
    private val BUFFER_SIZE         = 4096
    private val USER_AGENT          = "NTRIP GeoKepler/1.0"

    private val scope          = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val _estado        = MutableStateFlow<NtripEstado>(NtripEstado.Desconectado)
    val estado: StateFlow<NtripEstado> = _estado.asStateFlow()

    private val _bytesRecibidos = MutableStateFlow(0L)
    val bytesRecibidos: StateFlow<Long> = _bytesRecibidos.asStateFlow()

    private val _velocidadKbs = MutableStateFlow(0f)
    val velocidadKbs: StateFlow<Float> = _velocidadKbs.asStateFlow()

    private var conexionJob: Job? = null
    private var sesion: Sesion? = null

    @Synchronized fun conectar(config: NtripConfig) {
        desconectar()
        val mount = config.mountpoint.trim().trimStart('/')
        if (!gnssDevice.conectado || config.puerto !in 1..65535 || mount.isEmpty() ||
            config.host.isBlank() || (config.host + mount).any { it <= ' ' }) {
            _estado.value = NtripEstado.Error("Conecta el receptor y revisa servidor, puerto y mountpoint.")
            return
        }
        val actual = Sesion()
        sesion = actual
        _estado.value = NtripEstado.Conectando
        conexionJob = scope.launch {
            var fallos = 0
            while (isActive) {
                try {
                    Socket().use { socket ->
                        actual.registrar(socket)
                        socket.connect(InetSocketAddress(config.host, config.puerto), 10000)
                        socket.soTimeout = 15000
                        val out = socket.getOutputStream()
                        val request = buildString {
                            append("GET /$mount HTTP/1.0\r\nHost: ${config.host}:${config.puerto}\r\n")
                            append("User-Agent: $USER_AGENT\r\n")
                            if (config.usuario.isNotBlank()) {
                                val auth = "${config.usuario.trim()}:${config.contrasena}".toByteArray()
                                append("Authorization: Basic ${Base64.encodeToString(auth, Base64.NO_WRAP)}\r\n")
                            }
                            append("Connection: close\r\n\r\n")
                        }
                        out.write(request.toByteArray(Charsets.US_ASCII))
                        out.flush()
                        val input = socket.getInputStream().buffered()
                        val chunks = cabecera(input)
                        socket.soTimeout = 30000
                        coroutineScope {
                            val gga = launch {
                                try {
                                    while (isActive) {
                                        val fix = gnssDevice.fixActual.value?.takeIf { it.vigente() }
                                        if (fix != null && gnssDevice.conectado) {
                                            out.write((fix.gga + "\r\n").toByteArray(Charsets.US_ASCII))
                                            out.flush()
                                            delay(10000)
                                        } else delay(250)
                                    }
                                } catch (e: IOException) {
                                    socket.close()
                                    throw e
                                }
                            }
                            try {
                                val buffer = ByteArray(BUFFER_SIZE)
                                var pendiente = 0L
                                var inicio = android.os.SystemClock.elapsedRealtime()
                                var bytes = 0L
                                var primero = true
                                while (isActive) {
                                    if (chunks && pendiente == 0L) {
                                        pendiente = linea(input).substringBefore(';').trim().toLongOrNull(16) ?: throw IOException("Bloque NTRIP inválido")
                                        if (pendiente <= 0) throw EOFException("Fin de datos NTRIP")
                                    }
                                    val n = input.read(buffer, 0, if (chunks) minOf(pendiente, buffer.size.toLong()).toInt() else buffer.size)
                                    if (n < 0) throw EOFException("El caster cerró la conexión")
                                    if (primero && buffer[0].toInt() != 0xD3.toByte().toInt()) throw IllegalArgumentException("Se esperaba RTCM 3. Revisa el mountpoint.")
                                    primero = false
                                    ensureActive()
                                    gnssDevice.enviarDatos(buffer.copyOf(n))
                                    synchronized(this@NtripClient) {
                                        if (sesion !== actual) throw CancellationException()
                                        _estado.value = NtripEstado.Conectado(config.host, mount)
                                        _bytesRecibidos.value += n
                                        bytes += n
                                        val ahora = android.os.SystemClock.elapsedRealtime()
                                        if (ahora - inicio >= 1000) {
                                            _velocidadKbs.value = bytes * 1000f / 1024 / (ahora - inicio)
                                            bytes = 0
                                            inicio = ahora
                                            fallos = 0
                                        }
                                    }
                                    if (chunks) {
                                        pendiente -= n
                                        if (pendiente == 0L && linea(input).isNotEmpty()) throw IOException("Bloque incompleto")
                                    }
                                }
                            } finally { gga.cancel() }
                        }
                    }
                } catch (e: Exception) {
                    synchronized(this@NtripClient) {
                        if (sesion !== actual) return@launch
                        _velocidadKbs.value = 0f
                        if (++fallos >= MAX_REINTENTOS || e is IllegalArgumentException) {
                            _estado.value = NtripEstado.Error(e.message ?: "Error NTRIP")
                            return@launch
                        }
                        _estado.value = NtripEstado.Conectando
                    }
                    delay(RECONEXION_DELAY_MS)
                }
            }
        }
    }

    private fun linea(input: InputStream): String {
        val texto = StringBuilder()
        while (texto.length < 4096) {
            val b = input.read()
            if (b < 0) throw EOFException("Respuesta NTRIP incompleta")
            if (b == 10) return texto.toString().trimEnd('\r')
            texto.append(b.toChar())
        }
        throw IOException("Cabecera demasiado larga")
    }

    private fun cabecera(input: BufferedInputStream): Boolean {
        val estado = linea(input).split(' ')
        val tipo = estado.first()
        when (estado.getOrNull(1)) {
            "401", "403" -> throw IllegalArgumentException("Acceso NTRIP denegado. Revisa usuario y contraseña.")
            "404" -> throw IllegalArgumentException("Mountpoint no encontrado")
            "200" -> require(tipo in listOf("ICY","HTTP/1.0","HTTP/1.1")) { "El caster no entregó correcciones. Revisa el mountpoint." }
            else -> throw IOException("Respuesta NTRIP inválida")
        }
        if (tipo == "ICY") return false
        var chunks = false
        repeat(64) {
            val campo = linea(input).lowercase()
            if (campo.isEmpty()) return chunks
            require(!campo.contains("sourcetable") && !campo.contains("text/")) { "Revisa el mountpoint NTRIP" }
            if (campo.startsWith("transfer-encoding:") && campo.contains("chunked")) chunks = true
        }
        throw IOException("Demasiadas cabeceras")
    }

    @Synchronized fun desconectar() {
        sesion?.cancelar()
        sesion = null
        conexionJob?.cancel()
        _estado.value = NtripEstado.Desconectado
        _bytesRecibidos.value = 0L
        _velocidadKbs.value = 0f
    }

    fun release() {
        desconectar()
        scope.cancel()
    }
}
