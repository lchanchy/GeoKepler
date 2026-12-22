package com.act.geomapper

import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.act.geomapper.data.database.*
import com.act.geomapper.data.geometry.GeometryService
import com.act.geomapper.domain.models.Predio
import com.act.geomapper.domain.usecase.GuardarPredioUseCase
import com.act.geomapper.presentation.viewmodels.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Test
import kotlin.math.*

class SubdivisionTest {
    @Test fun reemplazo() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(ctx,AppDatabase::class.java).build()
        val repo = PredioRepositoryImpl(db.predioDao())
        val geo = GeometryService()
        val vm = ParcelacionViewModel(geo,GuardarPredioUseCase(repo))
        try {
            withTimeout(20000) {
                val pid = db.proyectoDao().insertar(ProyectoEntity(nombre="Finca"))
                val x = -73.99765871505011
                val y = 4.0018086525193795
                val wkt = "POLYGON((-74 4,$x 4,$x $y,-74 $y,-74 4))"
                val id = repo.guardar(Predio(proyectoId=pid,nombre="Original",propietario="Saúl",
                    geometry=geo.wktAGeometria(wkt),area=5.3))
                MedidasWgs84.migrate(db.openHelper.writableDatabase)
                suspend fun rows() = repo.observarPorProyecto(pid).first()
                val original = rows().single()
                check(abs(original.area-5.2)<1e-6 && original.perimetro > 919)
                suspend fun preview(tipo: TipoSubdivision, n: Double) {
                    vm.prepararSubdivision(tipo,n)
                    vm.agregarPuntoLinea(4.0,-73.999)
                    vm.agregarPuntoLinea(4.01,-73.999)
                    vm.finalizarSubdivision("Lote")
                    val state = vm.state.first { !it.procesando }
                    check(state.pendienteGuardar) { state.error.orEmpty() }
                }
                vm.seleccionarPoligono(original)
                preview(TipoSubdivision.FRENTE_OBJETIVO,10.0)
                check(vm.state.value.subparcelas.size==26)
                vm.deshacerResultado()
                preview(TipoSubdivision.POR_AREA,1.0)
                check(vm.state.value.subparcelasInfo.map { (it.areaHa*10000).roundToInt() } == List(5){10000}+2000)
                vm.deshacerResultado()
                preview(TipoSubdivision.PARTES_IGUALES,2.0)
                vm.seleccionarSubparcelaComoBase(0)
                vm.cancelar()
                check(rows().single().id==id)
                preview(TipoSubdivision.PARTES_IGUALES,2.0)
                db.openHelper.writableDatabase.execSQL("CREATE TRIGGER fail_second BEFORE INSERT ON predios WHEN NEW.nombre='Lote 2' BEGIN SELECT RAISE(ABORT,'test'); END")
                vm.confirmarGuardado()
                check(vm.state.first { !it.procesando }.error!=null)
                check(rows().single().id==id)
                db.openHelper.writableDatabase.execSQL("DROP TRIGGER fail_second")
                vm.confirmarGuardado()
                vm.confirmarGuardado()
                check(vm.state.first { !it.procesando }.predioBase==null)
                val final = rows()
                check(final.size==2 && final.all { it.id!=id && abs(it.area-2.6)<1e-6 && it.propietario=="Saúl" })
                check(runCatching { repo.reemplazarPoligono(original,final.map { it.copy(id=0) }) }.isFailure)
                check(rows().size==2)
            }
        } finally {
            vm.viewModelScope.cancel()
            db.close()
        }
        Unit
    }
}
