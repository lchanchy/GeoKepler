package com.act.geomapper.data.settings

import com.act.geomapper.domain.models.PuntoGps
import org.locationtech.proj4j.*

data class Topografia(
    val epsg: Int = 4326,
    val muestras: Int = 1,
    val baston: Double = 0.0,
    val antena: Double = 0.0,
    val soloFijo: Boolean = false,
    val maxH: Double = 0.0,
    val maxV: Double = 0.0
) {
    init {
        require(epsg == 4326 || epsg == 9377 || epsg in 3114..3118 ||
            epsg in 32601..32660 || epsg in 32701..32760)
        require(muestras in 1..120 && baston in 0.0..20.0 && antena in 0.0..5.0)
        require(maxH in 0.0..100.0 && maxV in 0.0..100.0)
    }
    fun serializar() = listOf(epsg,muestras,baston,antena,soloFijo,maxH,maxV).joinToString("|")
    companion object {
        fun leer(texto: String): Topografia {
            val v = texto.split('|')
            return Topografia(v[0].toInt(), v[1].toInt(), v[2].toDouble(), v[3].toDouble(),
                v[4].toBooleanStrict(), v[5].toDouble(), v[6].toDouble())
        }
    }
}

class Proyeccion(val epsg: Int) {
    val nombre = when (epsg) {
        4326 -> "WGS84"
        9377 -> "MAGNA-SIRGAS 2018 · Origen Nacional"
        in 3114..3118 -> "MAGNA-SIRGAS · " + listOf("Oeste extremo","Oeste","Bogotá","Este central","Este")[epsg-3114]
        else -> "UTM ${epsg%100}" + if (epsg >= 32701) "S" else "N"
    }
    private val centro = when (epsg) {
        4326 -> 0.0
        9377 -> -73.0
        in 3114..3118 -> -74.0775079166667 + (epsg-3116)*3
        else -> (epsg%100)*6.0-183
    }
    private val factory = CRSFactory()
    private val geo = factory.createFromParameters("4326", "+proj=longlat +datum=WGS84")
    private val plano = if (epsg == 4326) geo else {
        val params = when(epsg) {
            9377 -> "+lat_0=4 +k=0.9992 +x_0=5000000 +y_0=2000000 +ellps=GRS80"
            in 3114..3118 -> "+lat_0=4.59620041666667 +k=1 +x_0=1000000 +y_0=1000000 +ellps=GRS80"
            in 32601..32660, in 32701..32760 -> "+lat_0=0 +k=0.9996 +x_0=500000 +y_0=" +
                (if (epsg >= 32701) "10000000" else "0") + " +datum=WGS84"
            else -> error("EPSG no admitido")
        }
        factory.createFromParameters(epsg.toString(), "+proj=etmerc +lon_0=$centro $params +units=m")
    }
    private val ida = CoordinateTransformFactory().createTransform(geo,plano)
    private val vuelta = CoordinateTransformFactory().createTransform(plano,geo)
    private fun validar(lat: Double, lon: Double) {
        require(lat in -90.0..90.0 && lon in -180.0..180.0)
        if (epsg != 4326) require(kotlin.math.abs(lon-centro) <= if (epsg == 9377) 15.0 else 6.0)
        if (epsg in 32601..32660) require(lat in -1e-8..84.0)
        if (epsg in 32701..32760) require(lat in -80.0..1e-8)
    }
    fun proyectar(lat: Double, lon: Double): ProjCoordinate {
        validar(lat,lon)
        return ida.transform(ProjCoordinate(lon,lat),ProjCoordinate())
    }
    fun punto(este: Double, norte: Double): PuntoGps {
        require(este.isFinite() && norte.isFinite())
        val p = vuelta.transform(ProjCoordinate(este,norte),ProjCoordinate())
        validar(p.y,p.x)
        return PuntoGps(p.y,p.x)
    }
}
