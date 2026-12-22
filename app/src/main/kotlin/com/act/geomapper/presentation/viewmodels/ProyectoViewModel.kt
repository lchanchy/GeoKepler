package com.act.geomapper.presentation.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.act.geomapper.domain.models.Proyecto
import com.act.geomapper.domain.usecase.CrearProyectoUseCase
import com.act.geomapper.domain.usecase.EliminarProyectoUseCase
import com.act.geomapper.domain.usecase.ObtenerProyectosUseCase
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

data class ProyectoUiState(
    val proyectos: List<Proyecto> = emptyList(),
    val cargando: Boolean = false,
    val error: String? = null,
    val proyectoSeleccionadoId: Long? = null
)

class ProyectoViewModel(
    private val obtenerProyectos: ObtenerProyectosUseCase,
    private val crearProyecto: CrearProyectoUseCase,
    private val eliminarProyecto: EliminarProyectoUseCase
) : ViewModel() {

    private val _uiState = MutableStateFlow(ProyectoUiState(cargando = true))
    val uiState: StateFlow<ProyectoUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            // Room inserta "Sin proyecto" antes de emitir la primera lista.
            obtenerProyectos()
                .catch { e -> _uiState.update { it.copy(error = e.message, cargando = false) } }
                .collect { lista ->
                    _uiState.update { s ->
                        val seleccionValida = s.proyectoSeleccionadoId
                            ?.takeIf { id -> lista.any { it.id == id } }
                        s.copy(
                            proyectos  = lista,
                            cargando   = false,
                            // Mantener la selección solo mientras el proyecto exista.
                            // Si se eliminó, priorizar otro proyecto del usuario y dejar
                            // "Sin proyecto" (id=1) únicamente como respaldo.
                            proyectoSeleccionadoId = seleccionValida
                                ?: lista.firstOrNull { it.id != 1L }?.id
                                ?: lista.firstOrNull()?.id
                        )
                    }
                }
        }
    }

    fun crear(nombre: String, descripcion: String = "") {
        viewModelScope.launch {
            runCatching {
                val nuevoId = crearProyecto(nombre, descripcion)
                uiState.first { s -> s.proyectos.any { it.id == nuevoId } }
                seleccionar(nuevoId)
            }
                .onFailure { e -> _uiState.update { it.copy(error = e.message) } }
        }
    }

    fun eliminar(id: Long) {
        viewModelScope.launch {
            runCatching { eliminarProyecto(id) }
                .onFailure { e -> _uiState.update { it.copy(error = e.message) } }
        }
    }

    fun seleccionar(id: Long) = _uiState.update { s ->
        if (s.cargando || s.proyectos.any { it.id == id }) s.copy(proyectoSeleccionadoId = id) else s
    }

    fun limpiarError() = _uiState.update { it.copy(error = null) }
}
