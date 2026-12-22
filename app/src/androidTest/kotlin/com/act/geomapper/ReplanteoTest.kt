package com.act.geomapper

import com.act.geomapper.data.geometry.*
import com.act.geomapper.domain.models.PuntoGps
import org.junit.Test
import org.locationtech.jts.io.WKTReader
import kotlin.math.abs

class ReplanteoTest {
    private fun ejes(wkt:String) = ejesReplanteo(WKTReader().read(wkt))
    private fun cerca(a:Double,b:Double) = check(abs(a-b)<0.001) { "$a vs $b" }

    @Test fun alarmaMilimetrica() {
        val t = com.act.geomapper.data.settings.Topografia()
        val fijo = com.act.geomapper.data.gnss.GnssFix(4.0,-74.0,calidad=4,errorLatM=0.0005,errorLonM=0.0005)
        fun apto(f: com.act.geomapper.data.gnss.GnssFix?) =
            com.act.geomapper.data.gnss.avisoReplanteo(f,0.001,t)==null
        check(apto(fijo))
        check(!apto(null) && !apto(fijo.copy(calidad=5)) && !apto(fijo.copy(errorLonM=0.0)))
        check(!apto(fijo.copy(errorLatM=0.001)) && !apto(fijo.copy(recibido=fijo.recibido-4000)))
    }

    @Test fun puntos() {
        val p = ejes("MULTIPOINT ((0 0),(0.001 0))")
        check(p.size==2)
        val g = guia(p[0].estaca(0.0).punto,p[1].estaca(0.0).punto)
        cerca(g.este,111.31949)
        cerca(g.norte,0.0)
        cerca(g.azimut,90.0)
    }

    @Test fun linea() {
        val eje = ejes("LINESTRING (0 0,0 0,0.001 0,0.001 0.001)").single()
        cerca(eje.longitud,221.89377)
        val p = eje.estaca(50.0,10.0).punto
        val g = guia(eje.vertices.first(),p)
        cerca(g.norte,-10.0)
        cerca(g.este,50.0)
        cerca(eje.cercana(p).progresiva,50.0)
        cerca(eje.cercana(PuntoGps(0.0,-0.001)).progresiva,0.0)
        cerca(eje.cercana(PuntoGps(0.002,0.001)).progresiva,eje.longitud)
        cerca(guia(eje.vertices[1],eje.estaca(eje.acumuladas[1],-5.0).punto).este,-5.0)
        check(runCatching { eje.estaca(eje.longitud+1) }.isFailure)
        check(ejes("MULTILINESTRING ((0 0,1 0),(2 0,3 0))").size==2)
    }

    @Test fun linderos() {
        val partes = ejes("POLYGON ((0 0,0.01 0,0.01 0.01,0 0.01,0 0),(0.002 0.002,0.002 0.003,0.003 0.003,0.002 0.002))")
        check(partes.map { it.vertices.size }==listOf(4,3))
        val e = partes.first()
        cerca(guia(e.estaca(e.longitud).punto,e.vertices.first()).distancia,0.0)
        val p = e.cercana(PuntoGps(0.005,-0.0001))
        check(p.progresiva > e.acumuladas[3])
        cerca(p.punto.latitud*100000,500.0)
    }
}
