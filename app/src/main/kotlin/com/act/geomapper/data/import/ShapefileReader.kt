package com.act.geomapper.data.import

import java.nio.ByteBuffer
import java.nio.ByteOrder.*
import java.nio.charset.Charset
import org.locationtech.jts.geom.*
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** Lanzada cuando el shapefile usa una variante no soportada (CRS/proyección desconocida). */
class ShapefileUnsupportedException(message: String) : Exception(message)

/**
 * Lector de ESRI Shapefile (.shp) con reproyección a WGS84 (lat/lon) a partir del .prj.
 * Soporta puntos, líneas y polígonos (con y sin Z/M). El .prj se parsea directamente para
 * obtener los parámetros de proyección, así que funciona con cualquier zona MAGNA-SIRGAS /
 * UTM / Transverse Mercator sin depender de una tabla de EPSG. Los nombres salen del .dbf.
 */
object ShapefileReader {

    private data class Proyeccion(
        val geografico: Boolean,   // ya está en grados lat/lon
        val tm: Boolean,           // Transverse Mercator
        val webMercator: Boolean,  // Mercator esférico (EPSG:3857)
        val a: Double, val f: Double,
        val lat0: Double, val lon0: Double,
        val k0: Double, val fe: Double, val fn: Double
    )

    private val factory = GeometryFactory()

    fun leer(shp: ByteArray, prj: String?, dbf: ByteArray?, cpg: String? = null): List<EntidadImportada> {
        val proj = parsearPrj(prj?.replace(Regex("""\s*([,\[\]])\s*"""), "$1"))
        val rows = dbf?.let { attributes(it, cpg) }
        val input = ByteBuffer.wrap(shp)
        require(shp.size >= 100 && input.int == 9994 && input.getInt(24) * 2L == shp.size.toLong()) { "SHP incompleto o inválido" }
        input.position(100)
        val result = mutableListOf<EntidadImportada>()
        var index = 0
        while (input.hasRemaining()) {
            input.int
            val words = input.int
            require(words in 2..input.remaining()/2) { "Registro SHP incompleto" }
            val record = input.slice().order(LITTLE_ENDIAN)
            record.limit(words * 2)
            input.position(input.position() + words * 2)
            val row = if (rows == null) emptyMap() else rows[index]
            index++
            if (row == null) continue
            val type = record.int
            if (type == 0) continue
            fun point(): Coordinate {
                val (x, y) = aLatLon(record.double, record.double, proj)
                require(x in -180.0..180.0 && y in -90.0..90.0) { "Coordenadas fuera de rango. Incluye el .prj correcto en el ZIP." }
                return Coordinate(x, y)
            }
            val g = when (type) {
                1, 11, 21 -> factory.createPoint(point())
                8, 18, 28 -> {
                    record.position(36)
                    val n = record.int
                    require(n in 1..record.remaining()/16)
                    factory.createMultiPointFromCoords(Array(n) { point() })
                }
                3,13,23,5,15,25 -> {
                    record.position(36)
                    val count = record.int
                    val n = record.int
                    require(count in 1..n && 4L*count + 16L*n <= record.remaining())
                    val offsets = List(count) { record.int } + n
                    require(offsets.first() == 0)
                    val parts = offsets.zipWithNext { a,b ->
                        require(a < b && b <= n)
                        Array(b-a) { point() }
                    }
                    if (type % 10 == 5) polygons(parts)
                    else factory.buildGeometry(parts.map { factory.createLineString(it) })
                }
                else -> throw ShapefileUnsupportedException("Tipo SHP no soportado: $type")
            }
            require(g.isValid && !g.isEmpty) { "Geometría inválida en registro SHP $index" }
            val name = row["nombre"] ?: row["name"] ?: row["nom"] ?: row["usos"] ?: row["descripci"] ?: row["descripcion"]
            result.add(EntidadImportada(name?.ifBlank { null } ?: "Entidad ${result.size + 1}", g.toText(), row + mapOf(
                "propietario" to (row["propiet"] ?: row["propietari"] ?: ""),
                "observaciones" to (row["observ"] ?: row["observacio"] ?: ""), "fuente" to "Shapefile")))
        }
        require(rows == null || index == rows.size) { "SHP y DBF tienen diferentes cantidades de registros" }
        return result
    }

    // Contención en lugar del orden de los anillos: también admite islas dentro de huecos.
    private fun polygons(parts: List<Array<Coordinate>>): Geometry {
        val rings = parts.map { factory.createPolygon(it) }.sortedByDescending { it.area }
        val parents = IntArray(rings.size) { -1 }
        val depths = IntArray(rings.size)
        rings.forEachIndexed { i, ring ->
            val parent = (i-1 downTo 0).firstOrNull { rings[it].covers(ring) }
            if (parent != null) {
                parents[i] = parent
                depths[i] = depths[parent] + 1
            }
        }
        return factory.buildGeometry(rings.indices.filter { depths[it] % 2 == 0 }.map { i ->
            val holes = rings.indices.filter { parents[it] == i }.map { rings[it].exteriorRing }
            factory.createPolygon(rings[i].exteriorRing, holes.toTypedArray())
        })
    }

    // ── .prj ──────────────────────────────────────────────────────────────────

    private fun parsearPrj(prj: String?): Proyeccion {
        if (prj.isNullOrBlank() || !prj.contains("PROJCS", true) && !prj.contains("PROJCRS", true)) {
            // Sin proyección → se asume geográfico (lat/lon en grados)
            return Proyeccion(true, false, false, 6378137.0, 1.0 / 298.257223563, 0.0, 0.0, 1.0, 0.0, 0.0)
        }
        fun param(nombre: String): Double? =
            Regex("""PARAMETER\["$nombre",([-\d.eE]+)\]""", RegexOption.IGNORE_CASE).find(prj)?.groupValues?.get(1)?.toDoubleOrNull()
        val sph = Regex("""SPHEROID\["[^"]*",([-\d.eE]+),([-\d.eE]+)\]""").find(prj)
        val a   = sph?.groupValues?.get(1)?.toDoubleOrNull() ?: 6378137.0
        val inv = sph?.groupValues?.get(2)?.toDoubleOrNull() ?: 298.257222101
        val f   = if (inv != 0.0) 1.0 / inv else 0.0

        require(!prj.contains("PROJCRS", true)) { "Utiliza un .prj ESRI WKT1 o reproyecta a WGS84" }
        val esTm  = prj.contains("Transverse_Mercator", ignoreCase = true)
        val esWeb = prj.contains("Mercator_Auxiliary_Sphere", ignoreCase = true) ||
                    prj.contains("Popular_Visualisation_Pseudo_Mercator", ignoreCase = true)

        if (!esTm && !esWeb) {
            throw ShapefileUnsupportedException("Proyección del shapefile no soportada. Reproyéctalo a WGS84 (EPSG:4326) o MAGNA/UTM antes de importar.")
        }

        return Proyeccion(
            geografico = false, tm = esTm, webMercator = esWeb,
            a = a, f = f,
            lat0 = param("Latitude_Of_Origin") ?: 0.0,
            lon0 = param("Central_Meridian") ?: if (esTm) error("Meridiano central ausente en .prj") else 0.0,
            k0   = param("Scale_Factor") ?: 1.0,
            fe   = param("False_Easting") ?: 0.0,
            fn   = param("False_Northing") ?: 0.0
        )
    }

    private fun aLatLon(x: Double, y: Double, p: Proyeccion): Pair<Double, Double> = when {
        p.geografico  -> x to y
        p.webMercator -> {
            val r = 6378137.0
            Math.toDegrees(x / r) to Math.toDegrees(2 * atan(exp(y / r)) - Math.PI / 2)
        }
        else -> inversaTransversaMercator(x, y, p)
    }

    /** Fórmula de Snyder para Mercator Transversa inversa (verificada contra pyproj/casos conocidos). */
    private fun inversaTransversaMercator(x: Double, y: Double, p: Proyeccion): Pair<Double, Double> {
        val a = p.a; val f = p.f
        val e2 = f * (2 - f)
        val e1 = (1 - sqrt(1 - e2)) / (1 + sqrt(1 - e2))
        val ePrime2 = e2 / (1 - e2)
        val lat0 = Math.toRadians(p.lat0); val lon0 = Math.toRadians(p.lon0)

        fun arco(lat: Double) = a * (
            (1 - e2 / 4 - 3 * e2 * e2 / 64 - 5 * e2 * e2 * e2 / 256) * lat -
            (3 * e2 / 8 + 3 * e2 * e2 / 32 + 45 * e2 * e2 * e2 / 1024) * sin(2 * lat) +
            (15 * e2 * e2 / 256 + 45 * e2 * e2 * e2 / 1024) * sin(4 * lat) -
            (35 * e2 * e2 * e2 / 3072) * sin(6 * lat)
        )

        val m0 = arco(lat0)
        val m  = (y - p.fn) / p.k0 + m0
        val mu = m / (a * (1 - e2 / 4 - 3 * e2 * e2 / 64 - 5 * e2 * e2 * e2 / 256))

        val lat1 = mu +
            (3 * e1 / 2 - 27 * e1.pow(3) / 32) * sin(2 * mu) +
            (21 * e1 * e1 / 16 - 55 * e1.pow(4) / 32) * sin(4 * mu) +
            (151 * e1.pow(3) / 96) * sin(6 * mu) +
            (1097 * e1.pow(4) / 512) * sin(8 * mu)

        val c1 = ePrime2 * cos(lat1).pow(2)
        val t1 = tan(lat1).pow(2)
        val n1 = a / sqrt(1 - e2 * sin(lat1).pow(2))
        val r1 = a * (1 - e2) / (1 - e2 * sin(lat1).pow(2)).pow(1.5)
        val d  = (x - p.fe) / (n1 * p.k0)

        val lat = lat1 - (n1 * tan(lat1) / r1) * (
            d.pow(2) / 2 -
            (5 + 3 * t1 + 10 * c1 - 4 * c1 * c1 - 9 * ePrime2) * d.pow(4) / 24 +
            (61 + 90 * t1 + 298 * c1 + 45 * t1 * t1 - 252 * ePrime2 - 3 * c1 * c1) * d.pow(6) / 720
        )
        val lon = lon0 + (
            d -
            (1 + 2 * t1 + c1) * d.pow(3) / 6 +
            (5 - 2 * c1 + 28 * t1 - 3 * c1 * c1 + 8 * ePrime2 + 24 * t1 * t1) * d.pow(5) / 120
        ) / cos(lat1)

        return Math.toDegrees(lon) to Math.toDegrees(lat)
    }

    private fun attributes(data: ByteArray, cpg: String?): List<Map<String,String>?> {
        val code = cpg?.trim()?.removePrefix("\uFEFF")
        val charset = when (code) {
            null, "" -> Charset.forName("windows-1252")
            "65001" -> Charsets.UTF_8
            else -> Charset.forName(if (code.all { it.isDigit() }) "CP$code" else code)
        }
        val buf = ByteBuffer.wrap(data).order(LITTLE_ENDIAN)
        val count = buf.getInt(4)
        val start = buf.getShort(8).toInt() and 65535
        val width = buf.getShort(10).toInt() and 65535
        require(width > 0 && count >= 0 && start + count.toLong()*width <= data.size) { "DBF incompleto" }
        val fields = mutableListOf<Pair<String,Int>>()
        for (i in 32 until start-1 step 32) {
            if (data[i].toInt() == 13) break
            val key = String(data,i,11,charset).substringBefore('\u0000').trim().lowercase()
            fields.add(key to (data[i+16].toInt() and 255))
        }
        require(fields.sumOf { it.second } < width)
        return List(count) { n ->
            var offset = start + n*width
            if (data[offset++].toInt() == 42) null else fields.associate { (key,length) ->
                val value = String(data,offset,length,charset).trim()
                offset += length
                key to value
            }
        }
    }
}
