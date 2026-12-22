package com.act.geomapper

import androidx.room.Room
import androidx.lifecycle.viewModelScope
import androidx.test.platform.app.InstrumentationRegistry
import com.act.geomapper.data.database.*
import com.act.geomapper.data.export.*
import com.act.geomapper.data.import.ImportService
import com.act.geomapper.data.geometry.GeometryService
import com.act.geomapper.domain.usecase.*
import com.act.geomapper.presentation.viewmodels.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Test
import org.locationtech.jts.io.WKTReader

class ProjectAuditTest {
    @Test fun projects() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(ctx,AppDatabase::class.java).build()
        val projects = ProyectoRepositoryImpl(db.proyectoDao())
        val repo = PredioRepositoryImpl(db.predioDao())
        db.proyectoDao().insertar(ProyectoEntity(id=1,nombre="Sin proyecto"))
        val vm = ProyectoViewModel(ObtenerProyectosUseCase(projects),CrearProyectoUseCase(projects),EliminarProyectoUseCase(projects))
        val pv = PredioViewModel(ObtenerPrediosUseCase(repo),ObtenerTodosPrediosUseCase(repo),GuardarPredioUseCase(repo),EliminarPredioUseCase(repo),GeometryService())
        val imports = ImportViewModel(GuardarPredioUseCase(repo),GeometryService())
        try {
            withTimeout(30000) {
                vm.uiState.first { !it.cargando }
                suspend fun create(name: String): Long {
                    vm.crear(name)
                    val state = vm.uiState.first { s -> s.proyectos.any { it.nombre==name && it.id==s.proyectoSeleccionadoId } }
                    return state.proyectos.single { it.nombre==name }.also { check(it.fechaCreacion>0) }.id
                }
                val a = create("Saúl Gutiérrez")
                val b = create("Proyecto B")
                check(a != b && vm.uiState.value.proyectoSeleccionadoId == b)
                val service=ExportService(ctx)
                val reader=ImportService(ctx)
                suspend fun rows(id:Long) = pv.observarParaExportar(id).first()
                suspend fun verify(id:Long, expectedIds:Set<Long>) {
                    val project = projects.obtenerPorId(id)!!
                    val expected = rows(id)
                    check(expected.size == expectedIds.size && expected.map { it.id }.toSet()==expectedIds)
                    check(expected.all { it.proyectoId == id })
                    if (expected.isEmpty()) {
                        check(runCatching { service.exportarZip(project,expected) }.isFailure)
                        return
                    }
                    for(fmt in listOf(ExportFormat.GEOJSON,ExportFormat.KML,ExportFormat.SHP,null)) {
                        val uri=if(fmt==null) service.exportarZip(project,expected) else service.exportar(project,expected,fmt)
                        val loaded=reader.importar(uri)
                        check(loaded.size==expected.size) { "$fmt ${loaded.size}" }
                        for (p in expected) check(loaded.count { it.nombre==p.nombre && WKTReader().read(it.wkt).equalsTopo(p.geometry) }==1)
                    }
                    check(runCatching { service.exportar(project,expected,ExportFormat.GPX) }.isFailure)
                }
                for ((id,x) in listOf(a to 1,b to 5)) {
                    pv.guardarCaptura(id,"Punto","POINT($x 4)")
                    pv.guardarCaptura(id,"Línea","LINESTRING($x 4,$x 5)")
                    pv.guardarCaptura(id,"Polígono","POLYGON(($x 4,$x 5,${x+1} 4,$x 4))")
                }
                val original = rows(a)
                val idsA = original.map { it.id }.toSet()
                val idsB = rows(b).map { it.id }.toSet()
                check(idsA.size==3 && idsB.size==3)
                pv.cargarPredios(a)
                pv.uiState.first { it.predios.size==3 }
                pv.toggleVisibilidad(original.first().id)
                verify(a,idsA)
                verify(b,idsB)
                withContext(Dispatchers.Main) {
                    pv.cargarPredios(b)
                    check(pv.uiState.value.predios.none { it.proyectoId!=b })
                }
                pv.uiState.first { it.predios.size==3 && it.predios.all { p -> p.proyectoId==b } }
                val uri=service.exportarZip(projects.obtenerPorId(a)!!,original)
                original.forEach { pv.mover(it,b) }
                check(runCatching { pv.mover(original.first(),1) }.isFailure)
                verify(a,emptySet())
                verify(b,idsA + idsB)
                imports.parsearArchivo(ctx,uri)
                imports.state.first { !it.procesando && it.preview.isNotEmpty() }
                vm.seleccionar(b)
                imports.confirmarImportacion(a)
                check(imports.state.value.guardadas==3)
                val imported=rows(a)
                check(imported.size==3 && imported.none { it.id in idsA + idsB })
                verify(a,imported.map { it.id }.toSet())
                verify(b,idsA+idsB)
                check(rows(1).isEmpty())
                vm.eliminar(a)
                vm.uiState.first { s -> s.proyectos.none { it.id==a } }
                verify(b,idsA+idsB)
            }
        } finally {
            vm.viewModelScope.cancel()
            pv.viewModelScope.cancel()
            imports.viewModelScope.cancel()
            db.close()
        }
        Unit
    }
}
