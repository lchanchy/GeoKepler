package com.act.geomapper.data.gps

import com.act.geomapper.domain.models.PuntoGps
import com.act.geomapper.data.geometry.GeometryService

data class OpcionesGps(val segundos: Int = 0, val limite: Int = 10) {
    init {
        require(segundos in listOf(0,15,30,60,120) && limite in listOf(3,5,10,20,50))
    }

    fun acepta(p: PuntoGps, ahora: Long): Boolean =
        p.latitud in -90.0..90.0 && p.longitud in -180.0..180.0 &&
            p.precision > 0 && p.precision <= limite && ahora-p.timestamp in 0L..3000L

    fun resultado(lecturas: List<PuntoGps>, inicio: Long, ahora: Long): PuntoGps {
        val puntos = lecturas.distinctBy { it.timestamp }.sortedBy { it.timestamp }
        require(puntos.isNotEmpty()) { "Sin lecturas GPS válidas. Revisa el límite de precisión." }
        // Centro robusto para que un salto aislado no arrastre el promedio.
        fun mediana(valores: List<Double>) = valores.sorted()[valores.size/2]
        val lat = mediana(puntos.map { it.latitud })
        val lon = mediana(puntos.map { it.longitud })
        val usados = puntos.filter {
            GeometryService.distanciaMetros(lat,lon,it.latitud,it.longitud) <= limite
        }
        require(usados.isNotEmpty() && acepta(usados.last(),ahora)) { "Se perdió la señal GPS o la posición cambió. Repite la captura." }
        if (segundos > 0) {
            require(usados.size >= segundos/2 && usados.size*2 > puntos.size &&
                usados.first().timestamp-inicio <= 4000 &&
                usados.zipWithNext().all { (a,b) -> b.timestamp-a.timestamp <= 5000 }) {
                "Lecturas insuficientes o dispersas. Permanece quieto y repite la captura."
            }
        }
        val radio = usados.map { it.precision }.average()
        val registro = "GPS celular · ${java.time.Instant.ofEpochMilli(usados.last().timestamp)}\n" +
            "${segundos} s · ${usados.size} lecturas usadas · límite ${limite} m\n" +
            "Precisión media informada por el teléfono %.1f m".format(radio)
        return usados.last().copy(latitud=usados.map { it.latitud }.average(),
            longitud=usados.map { it.longitud }.average(),altitud=usados.map { it.altitud }.average(),
            precision=radio.toFloat(), registro=registro)
    }
}

// Una posición estable puede conservar un error sistemático.
class EstabilidadGps {
    private val recientes = mutableListOf<PuntoGps>()

    fun evaluar(p: PuntoGps, limite: Int): String {
        val anterior = recientes.lastOrNull()
        if (anterior != null && p.timestamp-anterior.timestamp !in 0..3000) recientes.clear()
        if (!p.precision.isFinite() || p.precision <= 0 || p.precision > limite) {
            recientes.clear()
            return "Precisión insuficiente"
        }
        if (recientes.lastOrNull()?.timestamp != p.timestamp) recientes.add(p)
        recientes.removeAll { p.timestamp-it.timestamp > 8000 }
        if (recientes.size < 6 || p.timestamp-recientes.first().timestamp < 5000) return "Evaluando GPS…"
        val lat = recientes.map { it.latitud }.average()
        val lon = recientes.map { it.longitud }.average()
        val radio = recientes.maxOf { GeometryService.distanciaMetros(lat,lon,it.latitud,it.longitud) }
        val estado = if (radio <= 2.0) "Estable" else "Variable"
        return "$estado · dispersión %.1f m".format(radio)
    }
}
