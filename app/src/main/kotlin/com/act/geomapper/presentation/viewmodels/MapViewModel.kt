package com.act.geomapper.presentation.viewmodels

import android.content.Context
import com.act.geomapper.data.gnss.ReceptorGnss
import com.act.geomapper.data.gnss.*
import com.act.geomapper.data.settings.Topografia
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CancellationException
import android.content.SharedPreferences
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.act.geomapper.data.geometry.GeometryService
import com.act.geomapper.data.gps.GpsService
import com.act.geomapper.domain.models.EstadoGps
import com.act.geomapper.domain.models.Predio
import com.act.geomapper.domain.models.PuntoGps
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

enum class ModoCaptura { NINGUNO, PUNTO, LINEA, POLIGONO }

/** Extensión geográfica para hacer zoom (p. ej. tras importar entidades). */
data class ZoomBounds(val norte: Double, val sur: Double, val este: Double, val oeste: Double)

data class MapUiState(
    val estadoGps           : EstadoGps      = EstadoGps(),
    val modoCaptura         : ModoCaptura    = ModoCaptura.NINGUNO,
    val puntosCapturados    : List<PuntoGps> = emptyList(),
    val entidadesWkt        : List<String>   = emptyList(),
    val registro: String = "",
    val progreso: String? = null,
    val wktResultado        : String?        = null,
    val areaHa              : Double         = 0.0,
    val azimut              : Float          = 0f,
    val centroSolicitado: PuntoGps? = null,
    val centrarEnGps        : Boolean        = false,
    val zoomBounds          : ZoomBounds?    = null,
    val capturaRecuperada   : Int            = 0,
    val editingPredio       : Predio?        = null,
    val replanteoId: Long? = null,
    val error               : String?        = null,
    // Última posición conocida del mapa — se restaura al recrear MapScreen
    val lastMapLat          : Double         = 4.6097,
    val lastMapLon          : Double         = -74.0817,
    val lastMapZoom         : Double         = 16.0
)

class MapViewModel(
    private val gpsService     : GpsService,
    private val geometryService: GeometryService,
    context: Context,
    private val receptor: ReceptorGnss,
    private val celular: () -> com.act.geomapper.data.gps.OpcionesGps = { com.act.geomapper.data.gps.OpcionesGps() },
    private val opciones: () -> Topografia = { Topografia() }
) : ViewModel() {

    private val _uiState = MutableStateFlow(MapUiState())
    val uiState: StateFlow<MapUiState> = _uiState.asStateFlow()

    // ponytail: SharedPreferences es más simple que DataStore para datos pequeños de captura
    private val prefs: SharedPreferences =
        context.getSharedPreferences("capture_state", Context.MODE_PRIVATE)

    private var medicion: Job? = null
    private var gpsJob: Job? = null

    init {
        restaurarCapturaGuardada()
    }

    // ── GPS ──────────────────────────────────────────────────────────────────

    fun iniciarGps() {
        if (gpsJob?.isActive == true) return
        gpsJob = viewModelScope.launch {
            gpsService.iniciar()
                .catch { e -> _uiState.update { it.copy(error = e.message) } }
                .collect { _ ->
                    _uiState.update { it.copy(estadoGps = gpsService.estado.value) }
                }
        }
    }

    fun detenerGps() { gpsJob?.cancel(); gpsJob = null }

    fun centrarEnUbicacion() = _uiState.update { it.copy(centrarEnGps = true) }
    fun centradoConsumido()  = _uiState.update { it.copy(centrarEnGps = false, centroSolicitado = null) }

    fun guardarPosicion(lat: Double, lon: Double, zoom: Double) =
        _uiState.update { it.copy(lastMapLat = lat, lastMapLon = lon, lastMapZoom = zoom) }

    fun zoomAExtension(norte: Double, sur: Double, este: Double, oeste: Double) =
        _uiState.update { it.copy(zoomBounds = ZoomBounds(norte, sur, este, oeste)) }
    fun zoomBoundsConsumido() = _uiState.update { it.copy(zoomBounds = null) }

    fun centrarEnCoordenada(lat: Double, lon: Double) {
        _uiState.update { it.copy(
            centroSolicitado = PuntoGps(lat, lon),
            centrarEnGps = true
        ) }
    }

    fun actualizarAzimut(azimut: Float) = _uiState.update { it.copy(azimut = azimut) }

    // ── Captura ──────────────────────────────────────────────────────────────

    fun iniciarCaptura(modo: ModoCaptura) {
        medicion?.cancel()
        _uiState.update { it.copy(
            modoCaptura      = modo,
            puntosCapturados = emptyList(),
            wktResultado     = null,
            areaHa           = 0.0
        ) }
        guardarCapturaEnCurso()
    }

    fun cancelarMedicion() { medicion?.cancel() }

    private fun medirCelular() {
        val config = celular()
        val inicio = System.currentTimeMillis()
        val actual = gpsService.estado.value.puntoActual
        if (config.segundos == 0) {
            if (actual == null || !config.acepta(actual,inicio)) {
                _uiState.update { it.copy(error="Espera una lectura GPS reciente de hasta ${config.limite} m.") }
            } else capturarPuntoManual(config.resultado(listOf(actual),inicio,inicio))
            return
        }
        medicion = viewModelScope.launch {
            val puntos = mutableListOf<PuntoGps>()
            val reloj = android.os.SystemClock.elapsedRealtime()
            try {
                _uiState.update { it.copy(error=null) }
                while (true) {
                    require(!receptor.seleccionado) { "Cambió el receptor. Repite la captura." }
                    val transcurrido = android.os.SystemClock.elapsedRealtime() - reloj
                    val p = gpsService.estado.value.puntoActual
                    if (p != null && p.timestamp >= inicio && p.timestamp > (puntos.lastOrNull()?.timestamp ?: 0L)
                        && config.acepta(p,System.currentTimeMillis())) puntos.add(p)
                    val quedan = config.segundos*1000L - transcurrido
                    if (quedan <= 0) break
                    _uiState.update { it.copy(progreso="GPS · ${(quedan+999)/1000} s · ${puntos.size} lecturas") }
                    kotlinx.coroutines.delay(minOf(250L,quedan))
                }
                val resultado = config.resultado(puntos,inicio,System.currentTimeMillis())
                medicion = null
                agregar(resultado)
            } catch (e: IllegalArgumentException) {
                _uiState.update { it.copy(error=e.message) }
            } finally { _uiState.update { it.copy(progreso=null) } }
        }
    }

    fun capturarPuntoGps() {
        if (medicion?.isActive == true) return
        val t = opciones()
        if (!receptor.seleccionado) {
            if (t.soloFijo || t.maxH > 0 || t.maxV > 0 || t.muestras > 1 || t.baston + t.antena > 0)
                _uiState.update { it.copy(error = "Conecta un receptor GNSS para esta configuración") }
            else medirCelular()
            return
        }
        val sesion = receptor.sesionActual
        fun validar(f: GnssFix?): GnssFix {
            require(f != null && receptor.conectado && receptor.sesionActual === sesion) {
                "Sin posición GNSS externa válida. Espera señal o desconecta el receptor."
            }
            f.validar(t)
            return f
        }
        val inicio = try { validar(receptor.fixActual.value) } catch (e: IllegalArgumentException) {
            _uiState.update { it.copy(error = e.message) }
            return
        }
        if (t.muestras == 1) {
            runCatching { listOf(inicio).promediar(t) }.onSuccess(::capturarPuntoManual)
                .onFailure { _uiState.update { estado -> estado.copy(error = "Revisa la zona EPSG seleccionada") } }
            return
        }
        medicion = viewModelScope.launch {
            try {
                val lista = mutableListOf<GnssFix>()
                val punto = withTimeoutOrNull(3500L * t.muestras) {
                    receptor.fixActual.map { validar(it) }.distinctUntilChangedBy { it.gga.split(',')[1] }
                        .take(t.muestras).collect { lectura ->
                            lista.add(lectura)
                            _uiState.update { it.copy(progreso = "GNSS ${lista.size}/${t.muestras}", error=null) }
                        }
                    lista.promediar(t)
                }
                requireNotNull(punto) { "No llegaron suficientes épocas GNSS distintas" }
                validar(receptor.fixActual.value)
                medicion = null
                agregar(punto)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(error = e.message ?: "No se pudo medir") }
            } finally { _uiState.update { it.copy(progreso=null) } }
        }
    }

    fun capturarPuntoManual(punto: PuntoGps) {
        if (medicion?.isActive == true) return
        agregar(punto)
    }

    private fun agregar(punto: PuntoGps) {
        if (_uiState.value.modoCaptura == ModoCaptura.NINGUNO) return
        _uiState.update { s -> s.copy(puntosCapturados = s.puntosCapturados + punto, error=null) }
        guardarCapturaEnCurso()   // persistir inmediatamente
        if (_uiState.value.modoCaptura == ModoCaptura.PUNTO) finalizarCaptura()
    }

    fun finalizarCaptura() {
        if (medicion?.isActive == true) return
        val state  = _uiState.value
        val puntos = state.puntosCapturados
        runCatching {
            when (state.modoCaptura) {
                ModoCaptura.PUNTO -> {
                    val geom = geometryService.crearPunto(puntos.last())
                    geometryService.geometriaAWkt(geom) to 0.0
                }
                ModoCaptura.LINEA -> {
                    require(puntos.size >= 2) { "Se necesitan al menos 2 puntos para una línea" }
                    geometryService.geometriaAWkt(geometryService.crearLinea(puntos)) to 0.0
                }
                ModoCaptura.POLIGONO -> {
                    require(puntos.size >= 3) { "Se necesitan al menos 3 puntos para un polígono" }
                    val geom = geometryService.crearPoligono(puntos)
                    val wkt  = geometryService.geometriaAWkt(geom)
                    wkt to geometryService.calcularAreaHa(wkt)
                }
                ModoCaptura.NINGUNO -> return
            }
        }.onSuccess { (wkt, area) ->
            _uiState.update { s ->
                s.copy(
                    registro = puntos.mapIndexedNotNull { i,p ->
                        p.registro.takeIf { it.isNotBlank() }?.let { "V${i+1} $it" }
                    }.joinToString("\n"),
                    wktResultado     = wkt,
                    areaHa           = area,
                    modoCaptura      = ModoCaptura.NINGUNO,
                    puntosCapturados = emptyList(),
                    entidadesWkt     = s.entidadesWkt + wkt
                )
            }
            limpiarCapturaGuardada()
        }.onFailure { e ->
            _uiState.update { it.copy(error = e.message) }
        }
    }

    fun cancelarCaptura() {
        medicion?.cancel()
        _uiState.update { it.copy(modoCaptura = ModoCaptura.NINGUNO, puntosCapturados = emptyList()) }
        limpiarCapturaGuardada()
    }

    // ponytail: borra el último punto en curso sin cancelar la captura completa
    fun undoUltimoPunto() {
        if (medicion?.isActive == true) { cancelarMedicion(); return }
        val puntos = _uiState.value.puntosCapturados
        if (puntos.isEmpty()) return
        _uiState.update { it.copy(puntosCapturados = puntos.dropLast(1)) }
        guardarCapturaEnCurso()
    }

    fun descartarRecuperacion() {
        _uiState.update { it.copy(capturaRecuperada = 0) }
        limpiarCapturaGuardada()
    }

    fun confirmarRecuperacion() {
        // Los puntos ya están restaurados en el estado — solo limpiar el aviso
        _uiState.update { it.copy(capturaRecuperada = 0) }
    }

    fun limpiarResultado() = _uiState.update { it.copy(wktResultado = null, areaHa = 0.0) }
    fun limpiarError()     = _uiState.update { it.copy(error = null) }

    // ── Edición de geometría ──────────────────────────────────────────────────
    fun iniciarEdicionGeometria(predio: Predio) {
        _uiState.update { it.copy(editingPredio = predio, modoCaptura = ModoCaptura.NINGUNO) }
    }

    fun finalizarEdicion() {
        _uiState.update { it.copy(editingPredio = null) }
    }

    // ── Navegación a punto ────────────────────────────────────────────────────
    fun iniciarReplanteo(predio: Predio) = _uiState.update { it.copy(replanteoId = predio.id) }
    fun detenerNavegacion() = _uiState.update { it.copy(replanteoId = null) }

    // ── Persistencia de captura en curso ──────────────────────────────────────

    private fun guardarCapturaEnCurso() {
        val state  = _uiState.value
        val puntos = state.puntosCapturados
            .joinToString(";") { "${it.latitud},${it.longitud},${android.util.Base64.encodeToString(it.registro.toByteArray(),android.util.Base64.NO_WRAP)}" }
        // ponytail: commit() síncrono intencional — necesitamos que persista ANTES
        // de que el proceso pueda morir por una llamada entrante
        prefs.edit()
            .putString("modo", state.modoCaptura.name)
            .putString("puntos", puntos)
            .putBoolean("activa", true)
            .commit()
    }

    private fun limpiarCapturaGuardada() {
        prefs.edit()
            .putBoolean("activa", false)
            .putString("puntos", "")
            .putString("modo", "NINGUNO")
            .apply()
    }

    private fun restaurarCapturaGuardada() {
        if (!prefs.getBoolean("activa", false)) return

        val modoStr = prefs.getString("modo", "NINGUNO") ?: "NINGUNO"
        val modo    = runCatching { ModoCaptura.valueOf(modoStr) }.getOrDefault(ModoCaptura.NINGUNO)
        if (modo == ModoCaptura.NINGUNO) return

        val puntosStr = prefs.getString("puntos", "") ?: ""
        if (puntosStr.isBlank()) return

        val puntos = puntosStr.split(";").mapNotNull { par ->
            val coords = par.split(",")
            if (coords.size in 2..3) {
                val lat = coords[0].toDoubleOrNull()
                val lon = coords[1].toDoubleOrNull()
                if (lat != null && lon != null) PuntoGps(lat, lon, registro = String(android.util.Base64.decode(coords.getOrNull(2).orEmpty(),android.util.Base64.NO_WRAP))) else null
            } else null
        }

        if (puntos.isEmpty()) return

        // Restaurar estado y señalizar que hay recuperación pendiente
        _uiState.update { it.copy(
            modoCaptura      = modo,
            puntosCapturados = puntos,
            capturaRecuperada = puntos.size
        ) }
    }

    override fun onCleared() { detenerGps(); super.onCleared() }
}
