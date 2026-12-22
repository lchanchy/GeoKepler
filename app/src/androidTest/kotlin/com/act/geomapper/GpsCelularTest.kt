package com.act.geomapper

import com.act.geomapper.data.gps.OpcionesGps
import com.act.geomapper.domain.models.PuntoGps
import org.junit.Test
import kotlin.math.abs

class GpsCelularTest {
    private val p = PuntoGps(4.0,-74.0,300.0,3f,1000)
    @Test fun filtrado() {
        val gps = OpcionesGps(0,5)
        check(gps.acepta(p,1500))
        check(!gps.acepta(p,4001))
        check(!gps.acepta(p.copy(precision=5.1f),1500))
        check(!gps.acepta(p.copy(precision=0f),1500))
        check(!gps.acepta(p.copy(latitud=Double.NaN),1500))
        check(gps.resultado(listOf(p),1000,1500).latitud == p.latitud)
    }

    @Test fun promedio() {
        for (s in listOf(15,30,60,120)) {
            val gps = OpcionesGps(s,10)
            val puntos = List(s) { p.copy(timestamp=1000L*(it+1)) }.toMutableList()
            puntos[2] = puntos[2].copy(latitud=4.01)
            puntos[4] = puntos[4].copy(latitud=4.00001)
            val fin = 1000L*s
            val r = gps.resultado(puntos+puntos[4],0,fin)
            check(abs(r.latitud-(4.0+0.00001/(s-1)))<1e-10)
            check("${s-1} lecturas" in r.registro)
            check(runCatching { gps.resultado(puntos.dropLast(6),0,fin) }.isFailure)
            check(runCatching { gps.resultado(List(s){p},0,fin) }.isFailure)
            check(runCatching { gps.resultado(puntos.filterIndexed { i,_ -> i !in 4..10 },0,fin) }.isFailure)
        }
    }
}
