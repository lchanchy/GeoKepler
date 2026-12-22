package com.act.geomapper.presentation.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.act.geomapper.data.geometry.GeometryService
import com.act.geomapper.domain.models.Predio
import com.act.geomapper.domain.usecase.EliminarPredioUseCase
import com.act.geomapper.domain.usecase.GuardarPredioUseCase
import com.act.geomapper.domain.usecase.ObtenerPrediosUseCase
import com.act.geomapper.domain.usecase.ObtenerTodosPrediosUseCase
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

// ponytail: visibilidad en memoria, no persiste — suficiente para sesión
data class PredioUiState(
    val predios    : List<Predio>     = emptyList(),
    val ocultos    : Set<Long>        = emptySet(),   // ids con visibilidad OFF
    val cargando   : Boolean          = false,
    val error      : String?          = null
)

class PredioViewModel(
    private val obtenerPredios    : ObtenerPrediosUseCase,
    private val obtenerTodosPredios: ObtenerTodosPrediosUseCase,
    private val guardarPredio     : GuardarPredioUseCase,
    private val eliminarPredio    : EliminarPredioUseCase,
    private val geometryService   : GeometryService
) : ViewModel() {

    private val _uiState = MutableStateFlow(PredioUiState())
    val uiState: StateFlow<PredioUiState> = _uiState.asStateFlow()

    private var cargarJob: kotlinx.coroutines.Job? = null
    private var proyectoIdActual: Long = -1L

    /** Compatibilidad para vistas globales que necesiten entidades de todos los proyectos. */
    fun cargarTodos() {
        if (proyectoIdActual == 0L && cargarJob?.isActive == true) return
        proyectoIdActual = 0L
        cargarJob?.cancel()
        cargarJob = viewModelScope.launch {
            obtenerTodosPredios()
                .catch { e -> _uiState.update { it.copy(error = e.message, cargando = false) } }
                .collect { lista -> _uiState.update { it.copy(predios = lista, cargando = false) } }
        }
    }

    fun cargarPredios(proyectoId: Long) {
        if (proyectoId == proyectoIdActual && cargarJob?.isActive == true) return
        proyectoIdActual = proyectoId
        cargarJob?.cancel()
        _uiState.update { it.copy(predios = emptyList(), cargando = true) }
        cargarJob = viewModelScope.launch {
            obtenerPredios(proyectoId)
                .catch { e -> _uiState.update { it.copy(error = e.message, cargando = false) } }
                .collect { lista -> _uiState.update { it.copy(predios = lista, cargando = false) } }
        }
    }

    fun observarParaExportar(proyectoId: Long) = obtenerPredios(proyectoId)

    suspend fun guardarCaptura(proyectoId: Long, etiqueta: String, wkt: String, registro: String = "") {
        val nuevo = Predio(proyectoId = proyectoId, nombre = "", observaciones = registro,
            geometry = geometryService.wktAGeometria(wkt),
            area = geometryService.calcularAreaHa(wkt), perimetro = geometryService.calcularPerimetroM(wkt))
        val nombres = obtenerPredios(proyectoId).first().map { it.nombre }.toSet()
        var n = 1
        while ("$etiqueta $n" in nombres) n++
        guardarPredio(nuevo.copy(nombre = "$etiqueta $n"))
    }

    suspend fun mover(entidad: Predio, destino: Long) {
        guardarPredio.mover(entidad.id, entidad.proyectoId, destino)
        _uiState.update { s -> s.copy(predios = s.predios.filterNot {
            it.id == entidad.id && it.proyectoId == entidad.proyectoId
        }, ocultos = s.ocultos - entidad.id) }
    }

    fun eliminar(id: Long) {
        viewModelScope.launch {
            runCatching { eliminarPredio(id) }
                .onFailure { e -> _uiState.update { it.copy(error = e.message) } }
        }
    }

    fun renombrar(id: Long, nuevoNombre: String) {
        viewModelScope.launch {
            val predio = _uiState.value.predios.firstOrNull { it.id == id } ?: return@launch
            runCatching { guardarPredio(predio.copy(nombre = nuevoNombre)) }
                .onFailure { e -> _uiState.update { it.copy(error = e.message) } }
        }
    }

    fun actualizarAtributos(id: Long, nombre: String, propietario: String) {
        viewModelScope.launch {
            val predio = _uiState.value.predios.firstOrNull { it.id == id } ?: return@launch
            runCatching { guardarPredio(predio.copy(nombre = nombre, propietario = propietario)) }
                .onFailure { e -> _uiState.update { it.copy(error = e.message) } }
        }
    }

    /** Reemplaza la geometría de una entidad existente y recalcula área/perímetro. */
    fun actualizarGeometria(id: Long, nuevaGeom: org.locationtech.jts.geom.Geometry) {
        viewModelScope.launch {
            val predio = _uiState.value.predios.firstOrNull { it.id == id } ?: return@launch
            val wkt    = org.locationtech.jts.io.WKTWriter().write(nuevaGeom)
            runCatching {
                guardarPredio(predio.copy(
                    geometry  = nuevaGeom,
                    area      = geometryService.calcularAreaHa(wkt),
                    perimetro = geometryService.calcularPerimetroM(wkt)
                ))
            }.onFailure { e -> _uiState.update { it.copy(error = e.message) } }
        }
    }

    fun toggleVisibilidad(id: Long) {
        _uiState.update { s ->
            val ocultos = if (id in s.ocultos) s.ocultos - id else s.ocultos + id
            s.copy(ocultos = ocultos)
        }
    }

    fun toggleTodosVisibles() {
        _uiState.update { s ->
            val todosOcultos = s.predios.all { it.id in s.ocultos }
            val nuevos = if (todosOcultos) emptySet() else s.predios.map { it.id }.toSet()
            s.copy(ocultos = nuevos)
        }
    }

    fun limpiarError() = _uiState.update { it.copy(error = null) }
}
