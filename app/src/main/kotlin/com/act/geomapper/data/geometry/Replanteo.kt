package com.act.geomapper.data.geometry

import com.act.geomapper.domain.models.PuntoGps
import net.sf.geographiclib.Geodesic
import org.locationtech.jts.geom.*
import kotlin.math.*

data class Guia(val distancia: Double, val azimut: Double, val norte: Double, val este: Double)

fun guia(desde: PuntoGps, hasta: PuntoGps): Guia {
    val d = Geodesic.WGS84.Inverse(desde.latitud, desde.longitud, hasta.latitud, hasta.longitud)
    val rad = Math.toRadians(d.azi1)
    return Guia(d.s12, (d.azi1 + 360) % 360, d.s12 * cos(rad), d.s12 * sin(rad))
}

private fun avanzar(p: PuntoGps, azimut: Double, metros: Double): PuntoGps {
    val d = Geodesic.WGS84.Direct(p.latitud,p.longitud,azimut,metros)
    return PuntoGps(d.lat2,d.lon2)
}

data class Estaca(val punto: PuntoGps, val progresiva: Double, val lateral: Double = 0.0)

class Eje(val nombre: String, val vertices: List<PuntoGps>, cerrado: Boolean) {
    private val puntos = if (cerrado) vertices + vertices.first() else vertices
    private val tramos = puntos.zipWithNext(::guia)
    val acumuladas = tramos.runningFold(0.0) { suma, tramo -> suma + tramo.distancia }
    val longitud = acumuladas.last()

    // En un vértice se toma la dirección saliente, excepto al final del eje.
    fun estaca(m: Double, lateral: Double = 0.0): Estaca {
        require(m.isFinite() && m >= 0 && m <= longitud + 0.0005 && lateral.isFinite())
        if (tramos.isEmpty()) {
            require(lateral == 0.0)
            return Estaca(vertices.first(),0.0)
        }
        val pk = m.coerceAtMost(longitud)
        val i = acumuladas.binarySearch(pk).let { if (it < 0) -it-2 else it }.coerceAtMost(tramos.lastIndex)
        val a = puntos[i]
        val d = Geodesic.WGS84.Direct(a.latitud,a.longitud,tramos[i].azimut,pk-acumuladas[i])
        val p = PuntoGps(d.lat2,d.lon2)
        return Estaca(if (lateral == 0.0) p else avanzar(p,d.azi2+90,lateral),pk,lateral)
    }

    // Pie de la perpendicular sobre cada segmento, limitado a los extremos.
    fun cercana(origen: PuntoGps): Estaca {
        if (tramos.isEmpty()) return estaca(0.0)
        var distancia = Double.POSITIVE_INFINITY
        var pk = 0.0
        tramos.forEachIndexed { i,t ->
            val g = guia(puntos[i],origen)
            val avance = (g.distancia*cos(Math.toRadians(g.azimut-t.azimut))).coerceIn(0.0,t.distancia)
            val d = guia(avanzar(puntos[i],t.azimut,avance),origen).distancia
            if (d < distancia) {
                distancia = d
                pk = acumuladas[i]+avance
            }
        }
        // Refinar en el elipsoide incluso para tramos largos.
        var objetivo = estaca(pk)
        repeat(3) {
            val i = acumuladas.binarySearch(objetivo.progresiva).let { if (it < 0) -it-2 else it }.coerceAtMost(tramos.lastIndex)
            val g = guia(objetivo.punto,origen)
            val rumbo = if (objetivo.progresiva == longitud) guia(objetivo.punto,puntos[i]).azimut+180
                else guia(objetivo.punto,puntos[i+1]).azimut
            objetivo = estaca((objetivo.progresiva + g.distancia*cos(Math.toRadians(g.azimut-rumbo)))
                .coerceIn(acumuladas[i],acumuladas[i+1]))
        }
        return objetivo
    }
}

fun ejesReplanteo(geom: Geometry): List<Eje> = buildList {
    fun parte(g: Geometry, nombre: String) {
        if (g.isEmpty) return
        when(g) {
            is Polygon -> {
                parte(g.exteriorRing, "$nombre · exterior")
                for (i in 0 until g.numInteriorRing) parte(g.getInteriorRingN(i), "$nombre · hueco ${i+1}")
            }
            is GeometryCollection -> for (i in 0 until g.numGeometries) parte(g.getGeometryN(i),"Parte ${i+1}")
            else -> {
                val v = mutableListOf<PuntoGps>()
                for (c in g.coordinates) {
                    if (v.lastOrNull()?.latitud != c.y || v.lastOrNull()?.longitud != c.x)
                        v.add(PuntoGps(c.y,c.x))
                }
                val cerrado = g is LineString && g.isClosed && v.size>1
                if (cerrado) v.removeAt(v.lastIndex)
                if (v.isNotEmpty()) add(Eje(nombre,v,cerrado && v.size>1))
            }
        }
    }
    parte(geom,"Parte 1")
}
