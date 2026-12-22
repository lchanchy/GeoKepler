package com.act.geomapper.presentation.viewmodels

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.act.geomapper.data.geopdf.GeoPdfData
import com.act.geomapper.data.geopdf.GeoPdfImporter
import com.act.geomapper.data.import.EntidadImportada
import com.act.geomapper.data.import.ImportService
import com.act.geomapper.domain.usecase.GuardarPredioUseCase
import com.act.geomapper.domain.models.Predio
import com.act.geomapper.data.geometry.GeometryService
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

data class ImportState(
    val pdfOptions: List<com.act.geomapper.data.geopdf.PdfMap> = emptyList(),
    val pdfUri: Uri? = null,
    val preview        : List<EntidadImportada> = emptyList(),
    val procesando     : Boolean                = false,
    val guardadas      : Int                    = 0,
    val error          : String?               = null,
    val progresoRaster : Int?                   = null,  // null = sin carga en curso; 0-100 = %
    val bboxImportado  : ZoomBounds?            = null   // extensión de lo importado, para hacer zoom
)

class ImportViewModel(
    private val guardarPredio  : GuardarPredioUseCase,
    private val geometryService: GeometryService
) : ViewModel() {

    private val _state = MutableStateFlow(ImportState())
    val state: StateFlow<ImportState> = _state.asStateFlow()

    private val _rasters = MutableStateFlow<List<GeoPdfData>>(emptyList())
    val rasters = _rasters.asStateFlow()

    private fun addRaster(data: GeoPdfData) {
        val limit = Runtime.getRuntime().maxMemory() / 3
        _rasters.update { current ->
            require(current.sumOf { it.bitmap.allocationByteCount.toLong() } + data.bitmap.allocationByteCount <= limit) {
                "Memoria insuficiente. Cierra un mapa ráster antes de abrir otro."
            }
            current + data
        }
    }

    fun toggleRaster(data: GeoPdfData) = _rasters.update { list ->
        list.map { if (it.bitmap === data.bitmap) it.copy(visible = !it.visible) else it }
    }
    fun closeRaster(data: GeoPdfData) = _rasters.update { list -> list.filterNot { it.bitmap === data.bitmap } }

    fun parsearArchivo(context: Context, uri: Uri) {
        val mime   = context.contentResolver.getType(uri) ?: ""
        val nombre = runCatching {
            context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull()?.lowercase() ?: uri.lastPathSegment?.lowercase().orEmpty()
        if (nombre.endsWith(".pdf") || mime.contains("pdf")) {
            cargarGeoPdf(context, uri)
            return
        }
        if (nombre.endsWith(".tif") || nombre.endsWith(".tiff") || mime.contains("tiff")) {
            cargarGeoTiff(context, uri)
            return
        }
        _state.update { it.copy(procesando = true, preview = emptyList(), error = null) }
        viewModelScope.launch {
            runCatching {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ImportService(context).importar(uri) }
            }.onSuccess { lista ->
                _state.update { it.copy(preview = lista, procesando = false,
                    error = if (lista.isEmpty()) "El archivo no contiene entidades compatibles." else null) }
            }.onFailure { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e
                _state.update { it.copy(error = e.message, procesando = false) }
            }
        }
    }

    fun cargarGeoPdf(context: Context, uri: Uri, selected: com.act.geomapper.data.geopdf.PdfMap? = null) {
        _state.value = ImportState(procesando = true)
        viewModelScope.launch {
            try {
                val importer = GeoPdfImporter(context)
                val maps = selected?.let { listOf(it) } ?: importer.maps(uri)
                if (maps.size > 1) {
                    _state.value = ImportState(pdfOptions = maps, pdfUri = uri)
                } else {
                    addRaster(importer.render(uri, maps.single()))
                    _state.value = ImportState()
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _state.value = ImportState(error = e.message ?: "Error al leer el GeoPDF")
            }
        }
    }

    fun cargarGeoTiff(context: Context, uri: Uri) {
        _state.update { it.copy(procesando = true, error = null, progresoRaster = 0) }
        viewModelScope.launch {
            runCatching {
                addRaster(com.act.geomapper.data.geotiff.GeoTiffImporter(context).importar(uri) { pct ->
                    _state.update { it.copy(progresoRaster = pct) }
                })
            }
                .onSuccess {
                    _state.update { it.copy(procesando = false, progresoRaster = null) }
                }
                .onFailure { e -> _state.update { it.copy(procesando = false, progresoRaster = null, error = e.message ?: "Error al importar el GeoTIFF") } }
        }
    }


    suspend fun confirmarImportacion(proyectoId: Long) {
        val entidades = _state.value.preview
        require(entidades.isNotEmpty() && !_state.value.procesando)
        _state.update { it.copy(procesando = true, error = null) }
        try {
            val bbox = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                val bounds = org.locationtech.jts.geom.Envelope()
                val medidas = GeometryService()
                val rows = entidades.map { e ->
                    val geom = org.locationtech.jts.io.WKTReader().read(e.wkt)
                    bounds.expandToInclude(geom.envelopeInternal)
                    Predio(proyectoId = proyectoId, nombre = e.nombre, geometry = geom,
                        propietario = e.propiedades["propietario"].orEmpty(),
                        observaciones = e.propiedades["observaciones"].orEmpty(),
                        tipo = com.act.geomapper.domain.models.TipoPredio.entries.firstOrNull { it.name == e.propiedades["tipo"] }
                            ?: com.act.geomapper.domain.models.TipoPredio.RURAL,
                        area = medidas.calcularAreaM2(geom) / 10000.0,
                        perimetro = medidas.calcularPerimetroM(e.wkt))
                }
                guardarPredio.insertarLote(rows)
                ZoomBounds(norte = bounds.maxY, sur = bounds.minY, este = bounds.maxX, oeste = bounds.minX)
            }
            _state.value = ImportState(guardadas = entidades.size, bboxImportado = bbox)
        } finally {
            _state.update { it.copy(procesando = false) }
        }
    }

    fun limpiar() = _state.update { ImportState() }
    fun limpiarError() = _state.update { it.copy(error = null) }
}
