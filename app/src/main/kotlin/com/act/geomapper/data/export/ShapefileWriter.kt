package com.act.geomapper.data.export

import com.act.geomapper.domain.models.Predio
import org.locationtech.jts.geom.*
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder.*
import java.time.LocalDate
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object ShapefileWriter {
    private const val WGS84 = """GEOGCS["GCS_WGS_1984",DATUM["D_WGS_1984",SPHEROID["WGS_1984",6378137,298.257223563]],PRIMEM["Greenwich",0],UNIT["Degree",0.0174532925199433]]"""
    private val names = mapOf(1 to "puntos", 8 to "multipuntos", 3 to "lineas", 5 to "poligonos")

    fun write(rows: List<Predio>, output: OutputStream) = ZipOutputStream(output).use { zip ->
        require(rows.isNotEmpty()) { "No hay entidades para exportar" }
        val groups = rows.groupBy { p ->
            val g = p.geometry
            require(!g.isEmpty && g.isValid && g.coordinates.all { it.x in -180.0..180.0 && it.y in -90.0..90.0 }) {
                "Geometría inválida en ${p.nombre}"
            }
            when (g) {
                is Point -> 1
                is MultiPoint -> 8
                is LineString, is MultiLineString -> 3
                is Polygon, is MultiPolygon -> 5
                else -> error("Para colecciones mixtas utiliza GeoJSON")
            }
        }
        for ((type, features) in groups) {
            fun entry(ext: String, data: ByteArray) {
                zip.putNextEntry(ZipEntry("${names.getValue(type)}.$ext"))
                zip.write(data)
                zip.closeEntry()
            }
            val bounds = Envelope()
            features.forEach { bounds.expandToInclude(it.geometry.envelopeInternal) }
            fun header(bytes: Int) = ByteBuffer.allocate(bytes).apply {
                putInt(9994)
                position(24)
                putInt(bytes / 2).order(LITTLE_ENDIAN).putInt(1000).putInt(type)
                box(bounds)
                position(100)
                order(BIG_ENDIAN)
            }
            val index = header(100 + features.size * 8)
            var size = 100
            features.forEach { p ->
                val g = p.geometry
                val length = when (type) {
                    1 -> 20
                    8 -> 40 + 16 * g.numPoints
                    else -> 44 + 4 * parts(g).size + 16 * g.numPoints
                }
                index.putInt(size / 2).putInt(length / 2)
                size = Math.addExact(size, length + 8)
            }
            zip.putNextEntry(ZipEntry("${names.getValue(type)}.shp"))
            val main = header(100)
            main.putInt(24, size / 2)
            zip.write(main.array())
            features.forEachIndexed { i, p ->
                val g = p.geometry
                val words = index.getInt(104 + i * 8)
                val record = ByteBuffer.allocate(8 + words * 2)
                record.putInt(i + 1).putInt(words).order(LITTLE_ENDIAN).putInt(type)
                if (type != 1) record.box(g.envelopeInternal)
                val sections = if (type == 5) parts(g.norm()) else parts(g)
                if (type == 3 || type == 5) record.putInt(sections.size)
                if (type != 1) record.putInt(g.numPoints)
                if (type == 3 || type == 5) {
                    var start = 0
                    sections.forEach { record.putInt(start); start += it.numPoints }
                }
                sections.forEach { part -> part.coordinates.forEach { record.putDouble(it.x).putDouble(it.y) } }
                zip.write(record.array())
            }
            zip.closeEntry()
            entry("shx", index.array())
            entry("prj", WGS84.toByteArray())
            entry("cpg", "UTF-8".toByteArray())
            zip.putNextEntry(ZipEntry("${names.getValue(type)}.dbf"))
            dbf(features, zip)
            zip.closeEntry()
        }
    }

    private fun ByteBuffer.box(e: Envelope) {
        putDouble(e.minX).putDouble(e.minY).putDouble(e.maxX).putDouble(e.maxY)
    }

    // JTS norm() orienta los exteriores en sentido horario y los huecos al contrario.
    private fun parts(g: Geometry): List<Geometry> = (0 until g.numGeometries).flatMap { i ->
        when (val part = g.getGeometryN(i)) {
            is Polygon -> listOf(part.exteriorRing) + List(part.numInteriorRing) { part.getInteriorRingN(it) }
            else -> listOf(part)
        }
    }

    private fun dbf(rows: List<Predio>, out: OutputStream) {
        val fields = listOf("ID", "PROYECTO", "NOMBRE", "PROPIET", "TIPO", "OBSERV", "AREA_HA", "PERIM_M")
        val widths = listOf(20, 20, 254, 254, 12, 254, 19, 19)
        val date = LocalDate.now()
        val header = ByteBuffer.allocate(33 + fields.size * 32).order(LITTLE_ENDIAN)
        header.put(3).put((date.year - 1900).toByte()).put(date.monthValue.toByte()).put(date.dayOfMonth.toByte())
        header.putInt(rows.size).putShort(header.capacity().toShort()).putShort((1 + widths.sum()).toShort())
        fields.forEachIndexed { i, field ->
            val offset = 32 + i * 32
            header.position(offset)
            header.put(field.toByteArray())
            header.put(offset + 11, (if (i >= 6) 'N' else 'C').code.toByte())
            header.put(offset + 16, widths[i].toByte()).put(offset + 17, if (i >= 6) 8 else 0)
        }
        header.put(header.capacity() - 1, 13)
        out.write(header.array())
        for (p in rows) {
            out.write(32)
            val values = listOf(p.id.toString(), p.proyectoId.toString(), p.nombre, p.propietario, p.tipo.name,
                p.observaciones, "%.8f".format(java.util.Locale.US, p.area), "%.8f".format(java.util.Locale.US, p.perimetro))
            values.forEachIndexed { i, s ->
                val bytes = s.toByteArray()
                require(bytes.size <= widths[i]) { "Campo ${fields[i]} demasiado largo para SHP. Utiliza GeoJSON." }
                val spaces = ByteArray(widths[i] - bytes.size) { 32 }
                if (i >= 6) out.write(spaces)
                out.write(bytes)
                if (i < 6) out.write(spaces)
            }
        }
        out.write(26)
    }
}
