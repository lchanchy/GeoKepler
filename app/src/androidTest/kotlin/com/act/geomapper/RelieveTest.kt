package com.act.geomapper

import androidx.test.platform.app.InstrumentationRegistry
import com.act.geomapper.data.geometry.Relieve
import com.act.geomapper.data.gps.EstabilidadGps
import com.act.geomapper.domain.models.PuntoGps
import java.io.File
import org.junit.Test
import kotlinx.coroutines.runBlocking

class RelieveTest {
    @Test fun estabilidad() {
        val filtro=EstabilidadGps()
        fun punto(i:Int,d:Double=0.0,precision:Float=3f)=filtro.evaluar(PuntoGps(4.0+d,-74.0,precision=precision,timestamp=i*1000L),10)
        repeat(5) { check(punto(it).startsWith("Evaluando")) }
        check(punto(5).startsWith("Estable"))
        check(punto(6,0.0001).startsWith("Variable"))
        check(punto(7,precision=20f).startsWith("Precisión"))
        check(punto(8).startsWith("Evaluando"))
        check(punto(20).startsWith("Evaluando"))
    }
    @Test fun copiaLocal() {
        check(Relieve.altura(0xFF800080.toInt())==0.5f)
        check(Relieve.altura(0xFF7FFF00.toInt()) == -1f)
        val r=Relieve(FloatArray(Relieve.N*Relieve.N) { it*0.1f },38f)
        val archivo=r.guardar(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,"Cañón",4.0,-74.0)
        try {
            val z=Relieve.abrir(archivo)
            check(z.nombre=="Cañón" && z.lat==4.0 && z.lon == -74.0)
            check(z.relieve.alturas.contentEquals(r.alturas) && z.relieve.paso==r.paso)
        } finally { archivo.delete() }
    }

    @Test fun zonaReal() = runBlocking<Unit> {
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val temporal=File(ctx.cacheDir,"dem-test-${System.nanoTime()}").apply { mkdirs() }
        val r = try {
            Relieve.cargar(temporal,4.61,-74.07,12)
        } finally {
            temporal.listFiles()?.forEach { it.delete() }
            temporal.delete()
        }
        check(!temporal.exists())
        check(r.centro in 2200f..3500f && r.maximo-r.minimo > 100)
        val f=r.guardar(ctx.filesDir,"Bogotá",4.61,-74.07)
        try {
            val zona=Relieve.abrir(f)
            check(zona.relieve.alturas.contentEquals(r.alturas))
        } finally { f.delete() }
    }
}
