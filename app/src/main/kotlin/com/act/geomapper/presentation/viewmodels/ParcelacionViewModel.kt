package com.act.geomapper.presentation.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.act.geomapper.data.geometry.GeometryService
import com.act.geomapper.data.geometry.SegmentoInfo
import com.act.geomapper.domain.models.Predio
import com.act.geomapper.domain.usecase.GuardarPredioUseCase
import org.locationtech.jts.geom.Coordinate
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

enum class ModoParcelacion { IDLE, CORTE, VIA, VIA_LINEA, SUBDIVISION, SUBDIVISION_LINEA }

enum class TipoSubdivision { FRENTE_OBJETIVO, POR_AREA, PARTES_IGUALES }

/** Metadatos editables de cada parcela resultado antes de confirmar el guardado */
data class SubparcelaEditable(
    val nombre      : String = "",
    val propietario : String = "",
    val areaHa      : Double = 0.0
)

data class ParcelacionState(
    val predioBase            : Predio?                    = null,
    val segmentos             : List<SegmentoInfo>          = emptyList(),
    val areaHa                : Double                     = 0.0,
    val subparcelas           : List<String>               = emptyList(),   // WKTs para preview en mapa
    val subparcelasInfo       : List<SubparcelaEditable>   = emptyList(),   // nombres/atributos editables
    val pendienteGuardar      : Boolean                    = false,
    val esVia                 : Boolean                    = false,         // resultado de trazado de vía (sin etiquetas)
    val puntosLinea           : List<Pair<Double, Double>> = emptyList(),
    val anchoViaMetros        : Double                     = 10.0,
    val modo                  : ModoParcelacion            = ModoParcelacion.IDLE,
    val procesando            : Boolean                    = false,
    val error                 : String?                    = null,
)

class ParcelacionViewModel(
    private val geometryService : GeometryService,
    private val guardarPredio   : GuardarPredioUseCase,
) : ViewModel() {

    private val _state = MutableStateFlow(ParcelacionState())
    val state: StateFlow<ParcelacionState> = _state.asStateFlow()

    private var original: Predio? = null
    private val pendientes = mutableListOf<Predio>()
    private var pendingNombreBase = ""
    // Parámetros de subdivisión guardados mientras el usuario traza la línea guía
    private var pendingTipoSubdiv     : TipoSubdivision  = TipoSubdivision.PARTES_IGUALES
    private var pendingValorSubdiv    : Double           = 2.0

    fun seleccionarPoligono(predio: Predio) {
        if (_state.value.procesando) return
        pendientes.clear()
        original = predio
        mostrarBase(predio)
    }

    fun reiniciar() {
        if (_state.value.procesando) return
        original = null
        pendientes.clear()
        _state.value = ParcelacionState()
    }

    private fun mostrarBase(predio: Predio) {
        val wkt      = geometryService.geometriaAWkt(predio.geometry)
        val segmentos = geometryService.calcularDistanciasPorLado(wkt)
        val areaHa   = geometryService.calcularAreaHa(wkt)
        _state.update { it.copy(
            predioBase             = predio,
            esVia                  = false,
            error                  = null,
            segmentos              = segmentos,
            areaHa                 = areaHa,
            subparcelas            = emptyList(),
            subparcelasInfo        = emptyList(),
            pendienteGuardar       = false,
            puntosLinea            = emptyList(),
            modo                   = ModoParcelacion.IDLE,
        ) }
    }

    // ── Corte manual ─────────────────────────────────────────────────────────
    fun iniciarCorte() = _state.update { it.copy(modo = ModoParcelacion.CORTE, puntosLinea = emptyList()) }

    fun agregarPuntoLinea(lat: Double, lon: Double) {
        _state.update { it.copy(puntosLinea = it.puntosLinea + Pair(lat, lon)) }
    }

    fun quitarUltimoPunto() {
        _state.update { s -> if (s.puntosLinea.isEmpty()) s else s.copy(puntosLinea = s.puntosLinea.dropLast(1)) }
    }

    fun finalizarCorte(nombreOriginal: String) {
        val base   = _state.value.predioBase ?: return
        if (_state.value.procesando) return
        val puntos = _state.value.puntosLinea
        if (puntos.size < 2) { _state.update { it.copy(error = "Dibuja al menos 2 puntos") }; return }
        _state.update { it.copy(procesando = true) }
        viewModelScope.launch {
            runCatching {
                val predioWkt = geometryService.geometriaAWkt(base.geometry)
                val lineaWkt  = puntosALineaWkt(puntos)
                geometryService.cortarConLinea(predioWkt, lineaWkt)
            }.onSuccess { partes ->
                val sufijos = listOf("_A", "_B")
                pendingNombreBase = nombreOriginal
                val infos = buildInfos(partes, nombreOriginal, sufijos)
                _state.update { it.copy(
                    subparcelas            = partes,
                    subparcelasInfo        = infos,
                    procesando             = false,
                    modo                   = ModoParcelacion.IDLE,
                    pendienteGuardar       = true,
                ) }
            }.onFailure { e -> _state.update { it.copy(error = e.message, procesando = false) } }
        }
    }

    // ── Trazar vía ───────────────────────────────────────────────────────────
    fun setAnchoVia(metros: Double) = _state.update { it.copy(anchoViaMetros = metros) }

    fun iniciarVia() = _state.update { it.copy(modo = ModoParcelacion.VIA, puntosLinea = emptyList()) }

    /** El usuario confirmó el ancho y va a trazar el eje — colapsa la card de config */
    fun prepararVia() = _state.update { it.copy(modo = ModoParcelacion.VIA_LINEA) }

    fun finalizarVia(nombreBase: String) {
        val base   = _state.value.predioBase
        if (_state.value.procesando) return
        val puntos = _state.value.puntosLinea
        if (puntos.size < 2) { _state.update { it.copy(error = "Dibuja al menos 2 puntos") }; return }
        _state.update { it.copy(procesando = true) }
        viewModelScope.launch {
            runCatching {
                val lineaWkt    = puntosALineaWkt(puntos)
                geometryService.cortarVia(requireNotNull(base).geometry, lineaWkt, _state.value.anchoViaMetros)
            }.onSuccess { todasPartes ->
                val restoSize = todasPartes.size - 1
                val sufijos   = listOf("_via") + ('A'..'Z').take(restoSize).map { "_$it" }
                pendingNombreBase = nombreBase
                val infos = buildInfos(todasPartes, nombreBase, sufijos)
                _state.update { it.copy(
                    subparcelas      = todasPartes,
                    subparcelasInfo  = infos,
                    procesando       = false,
                    modo             = ModoParcelacion.IDLE,
                    pendienteGuardar = true,
                    esVia            = true
                ) }
            }.onFailure { e -> _state.update { it.copy(error = e.message, procesando = false) } }
        }
    }

    // ── Subdivisión ───────────────────────────────────────────────────────────

    /** Paso 1: el usuario configuró tipo/valor — ahora debe trazar la línea de dirección */
    fun iniciarSubdivision() = _state.update { it.copy(modo = ModoParcelacion.SUBDIVISION) }

    /** Paso 2: guarda los parámetros y entra al modo de trazado de línea guía */
    fun prepararSubdivision(tipo: TipoSubdivision, valor: Double) {
        if (!valor.isFinite() || valor <= 0 ||
            (tipo == TipoSubdivision.PARTES_IGUALES && (valor < 2 || valor > 1000 || valor % 1.0 != 0.0))) {
            _state.update { it.copy(error = "Indica un valor positivo; para partes iguales, un entero entre 2 y 1000.") }
            return
        }
        pendingTipoSubdiv  = tipo
        pendingValorSubdiv = valor
        _state.update { it.copy(modo = ModoParcelacion.SUBDIVISION_LINEA, puntosLinea = emptyList()) }
    }

    /** Paso 3: el usuario finalizó la línea guía → calcular y previsualizar */
    fun finalizarSubdivision(nombreBase: String) {
        val base   = _state.value.predioBase ?: return
        if (_state.value.procesando) return
        val puntos = _state.value.puntosLinea
        if (puntos.size < 2) { _state.update { it.copy(error = "Dibuja al menos 2 puntos para la dirección") }; return }
        val wkt  = geometryService.geometriaAWkt(base.geometry)
        _state.update { it.copy(procesando = true) }

        // Ángulo de la línea guía: bearing desde el primer al último punto
        val (lat1, lon1) = puntos.first()
        val (lat2, lon2) = puntos.last()
        if (GeometryService.distanciaMetros(lat1, lon1, lat2, lon2) < 0.01) {
            _state.update { it.copy(error = "Traza un eje con dos puntos distintos", procesando = false) }
            return
        }
        val inicio = Coordinate(lon1, lat1)
        val fin = Coordinate(lon2, lat2)

        val tipo = pendingTipoSubdiv
        val valor = pendingValorSubdiv
        viewModelScope.launch {
            runCatching {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                val servicio = GeometryService()
                val anguloRad = servicio.anguloEje(base.geometry, inicio, fin)
                when (tipo) {
                    TipoSubdivision.POR_AREA -> {
                        // Piezas de área exacta + residual
                        servicio.dividirPorAreaObjetivo(wkt, valor, anguloRad)
                    }
                    TipoSubdivision.PARTES_IGUALES ->
                        servicio.dividirEnFranjasAngulado(wkt, valor.toInt(), anguloRad)
                    TipoSubdivision.FRENTE_OBJETIVO ->
                        servicio.dividirPorFrenteObjetivo(wkt, valor, inicio, fin)
                }.also { require(it.size >= 2) { "El objetivo debe ser menor que el área o el frente disponible." } }
                }
            }.onSuccess { partes ->
                val sufijos = partes.indices.map { " ${it + 1}" }.toMutableList()
                if (tipo == TipoSubdivision.POR_AREA && geometryService.calcularAreaHa(partes.last()) < valor - 1e-8)
                    sufijos[sufijos.lastIndex] = " · Residual"
                pendingNombreBase = nombreBase
                val infos = buildInfos(partes, nombreBase, sufijos)
                _state.update { it.copy(
                    subparcelas      = partes,
                    subparcelasInfo  = infos,
                    procesando       = false,
                    modo             = ModoParcelacion.IDLE,
                    puntosLinea      = emptyList(),
                    pendienteGuardar = true
                ) }
            }.onFailure { e -> _state.update { it.copy(error = e.message, procesando = false) } }
        }
    }

    // ── Edición de atributos de parcelas pendientes ───────────────────────────
    fun editarSubparcela(index: Int, nombre: String, propietario: String) {
        _state.update { s ->
            val lista = s.subparcelasInfo.toMutableList()
            if (index in lista.indices) lista[index] = lista[index].copy(nombre = nombre, propietario = propietario)
            s.copy(subparcelasInfo = lista)
        }
    }

    // ── Seleccionar subparcela de un corte para cortarla de nuevo ────────────
    private fun resultados(s: ParcelacionState): List<Predio> {
        val base = requireNotNull(s.predioBase)
        return s.subparcelas.mapIndexed { i, wkt ->
            val info = s.subparcelasInfo[i]
            base.copy(id = 0L, nombre = info.nombre.ifBlank { "$pendingNombreBase ${i+1}" },
                propietario = info.propietario, geometry = geometryService.wktAGeometria(wkt),
                area = geometryService.calcularAreaHa(wkt), perimetro = geometryService.calcularPerimetroM(wkt))
        }
    }

    fun seleccionarSubparcelaComoBase(index: Int) {
        val s = _state.value
        if (s.procesando || !s.pendienteGuardar || index !in s.subparcelas.indices) return
        val piezas = resultados(s)
        pendientes.addAll(piezas.filterIndexed { i, _ -> i != index })
        mostrarBase(piezas[index])
    }

    fun confirmarGuardado() {
        val s = _state.value
        val base = original ?: return
        if (s.procesando || !s.pendienteGuardar || s.subparcelas.size < 2) return
        _state.update { it.copy(procesando = true, error = null) }
        viewModelScope.launch {
            try {
                val piezas = pendientes + resultados(s)
                geometryService.validarParticion(base.geometry, piezas.map { it.geometry })
                guardarPredio.reemplazarPoligono(base, piezas)
                original = null
                pendientes.clear()
                _state.value = ParcelacionState()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _state.update { it.copy(procesando = false, error = e.message ?: "No se pudo guardar la división") }
            }
        }
    }

    fun deshacerResultado() {
        if (_state.value.procesando) return
        _state.update { it.copy(
            subparcelas      = emptyList(),
            subparcelasInfo  = emptyList(),
            pendienteGuardar = false,
            esVia            = false

        ) }
    }

    fun cancelar() {
        if (_state.value.procesando) return
        pendientes.clear()
        original?.let { mostrarBase(it) }
        pendingTipoSubdiv  = TipoSubdivision.PARTES_IGUALES
        pendingValorSubdiv = 2.0
        _state.update { it.copy(
            modo                   = ModoParcelacion.IDLE,
            puntosLinea            = emptyList(),
            subparcelas            = emptyList(),
            subparcelasInfo        = emptyList(),
            pendienteGuardar       = false,
        ) }
    }

    fun limpiarError() = _state.update { it.copy(error = null) }

    // ── Helpers ───────────────────────────────────────────────────────────────
    private fun puntosALineaWkt(puntos: List<Pair<Double, Double>>): String {
        val coords = puntos.joinToString(", ") { (lat, lon) -> "$lon $lat" }
        return "LINESTRING($coords)"
    }

    /** Genera los metadatos iniciales editables para cada parcela resultado */
    private fun buildInfos(wkts: List<String>, nombreBase: String, sufijos: List<String>): List<SubparcelaEditable> =
        wkts.mapIndexed { i, wkt ->
            val nombre = "$nombreBase${sufijos.getOrElse(i) { " ${i + 1}" }}"
            val area   = runCatching { geometryService.calcularAreaHa(wkt) }.getOrDefault(0.0)
            SubparcelaEditable(nombre = nombre, areaHa = area, propietario = _state.value.predioBase?.propietario.orEmpty())
        }

}
