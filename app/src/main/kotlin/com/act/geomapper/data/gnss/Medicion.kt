package com.act.geomapper.data.gnss

import com.act.geomapper.data.settings.Topografia
import com.act.geomapper.data.settings.Proyeccion
import com.act.geomapper.domain.models.PuntoGps
import kotlin.math.hypot
import java.util.Locale

private fun GnssFix.horizontal() = if (errorLatM > 0 && errorLonM > 0) hypot(errorLatM,errorLonM) else null

fun GnssFix.validar(t: Topografia) {
    require(vigente()) { "La posición GNSS venció" }
    require(!t.soloFijo || calidad == 4) { "Se requiere RTK fijo" }
    require(t.maxH == 0.0 || (horizontal() ?: Double.POSITIVE_INFINITY) <= t.maxH) {
        "Falta precisión horizontal GST o supera la tolerancia"
    }
    require(t.maxV == 0.0 || (tieneAltura && errorAltM > 0 && errorAltM <= t.maxV)) {
        "Falta cota o precisión vertical GST, o supera la tolerancia"
    }
    require(tieneAltura || t.baston + t.antena == 0.0) { "El receptor no envía altura GGA en metros" }
}

fun List<GnssFix>.promediar(t: Topografia): PuntoGps {
    require(size == t.muestras)
    val lat = map { it.latitud }.average()
    val lon = map { it.longitud }.average()
    val h = if (all { it.tieneAltura }) map { it.altitud }.average() - t.baston - t.antena else null
    val n = if (all { it.separacionGeoidal != null }) map { it.separacionGeoidal!! }.average() else null
    val sigmaH = if (all { it.horizontal()!=null }) maxOf { it.horizontal()!! } else null
    val sigmaV = if (all { it.errorAltM>0 }) maxOf { it.errorAltM } else null
    val xy = if (t.epsg == 4326) null else Proyeccion(t.epsg).proyectar(lat,lon)
    fun Double?.metros() = this?.let { "%.3f".format(Locale.US,it) } ?: "ND"
    fun dop(valor: Float) = if (valor in 0.01f..98.99f) valor.toString() else "ND"
    val lecturas = this
    val registro = buildString {
        append("GNSS ${java.time.Instant.ofEpochMilli(lecturas.last().timestamp)} · EPSG ${t.epsg}")
        append("\nLat $lat Lon $lon")
        if (xy != null) append("\nE ${xy.x.metros()} N ${xy.y.metros()} m")
        append("\nGGA ${lecturas.map { it.calidad }.distinct().joinToString("/")} · $size lecturas · SV mín ${lecturas.minOf { it.satelites }}")
        append("\nPDOP ${dop(lecturas.last().pdop)} HDOP ${dop(lecturas.last().hdop)} · Edad diferencial ${lecturas.last().edadCorreccion ?: "ND"} s")
        append("\nGST máx H ${sigmaH.metros()} V ${sigmaV.metros()} m")
        append("\nCota GGA corregida ${h.metros()} m · Separación geoidal ${n.metros()} m")
        append("\nBastón ${t.baston} m · Antena ${t.antena} m")
    }
    return PuntoGps(lat,lon,h ?: Double.NaN,sigmaH?.toFloat() ?: Float.NaN,lecturas.last().timestamp,registro)
}

fun avisoReplanteo(fix: GnssFix?, tolerancia: Double, t: Topografia): String? {
    if (fix == null || !fix.vigente()) return "Esperando posición GNSS externa"
    runCatching { fix.validar(t) }.exceptionOrNull()?.let { return it.message }
    if (tolerancia < 0.1 && fix.calidad != 4) return "Se requiere RTK fijo"
    val sigma = fix.horizontal()
    if (sigma == null && tolerancia < 0.1) return "Falta precisión GST del receptor"
    if (sigma != null && sigma > tolerancia) return "Error horizontal %.1f mm superior a tolerancia".format(sigma*1000)
    return null
}
