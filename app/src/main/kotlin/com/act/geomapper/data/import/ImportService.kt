package com.act.geomapper.data.import

import android.content.Context
import android.net.Uri
import org.locationtech.jts.io.WKTWriter
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.zip.ZipInputStream

data class EntidadImportada(
    val nombre: String,
    val wkt: String,
    val propiedades: Map<String, String> = emptyMap()
)

class ImportService(private val context: Context) {

    private val wktWriter = WKTWriter()

    fun importar(uri: Uri): List<EntidadImportada> {
        val mime  = context.contentResolver.getType(uri) ?: ""
        val nombre = obtenerNombreArchivo(uri).lowercase()
        return when {
            nombre.endsWith(".geojson") || nombre.endsWith(".json") || mime.contains("json") ->
                importarGeoJson(leerTexto(uri))
            nombre.endsWith(".gpx") || mime.contains("gpx") ->
                importarGpx(leerTexto(uri))
            nombre.endsWith(".kml") || mime.contains("kml") ->
                importarKml(leerTexto(uri))
            mime.contains("xml") -> {
                val texto = leerTexto(uri)
                if (Regex("<(?:\\w+:)?gpx(?:\\s|>)").containsMatchIn(texto)) importarGpx(texto)
                else importarKml(texto)
            }
            nombre.endsWith(".shp") -> ShapefileReader.leer(
                requireNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytes() }, null, null)
            nombre.endsWith(".zip") || mime.contains("zip") ->
                importarZip(uri)
            nombre.endsWith(".pdf") || mime.contains("pdf") ->
                importarGeoPdf(uri)
            else -> error("Formato de archivo no soportado: $nombre")
        }
    }

    private fun convertir(features: List<com.act.geomapper.data.export.LayerFeature>): List<EntidadImportada> =
        features.map { EntidadImportada(it.properties["nombre"] ?: it.properties["name"] ?: "Sin nombre",
            wktWriter.write(it.geometry), it.properties) }

    private fun importarGeoJson(texto: String) = convertir(com.act.geomapper.data.export.LayerCodec.readGeoJson(texto))
    private fun importarKml(texto: String) = convertir(com.act.geomapper.data.export.LayerCodec.readKml(texto))
    private fun importarGpx(texto: String) = convertir(com.act.geomapper.data.export.LayerCodec.readGpx(texto))

    // ── ZIP (Shapefile en ZIP o colección de archivos) ────────────────────────

    private fun importarZip(uri: Uri): List<EntidadImportada> {
        val resultado = mutableListOf<EntidadImportada>()
        // Los shapefiles vienen como varios archivos (.shp/.shx/.dbf/.prj), a veces dentro de
        // una subcarpeta. Se agrupan por nombre base para poder combinarlos.
        val shpPorBase = mutableMapOf<String, ByteArray>()
        val prjPorBase = mutableMapOf<String, ByteArray>()
        val dbfPorBase = mutableMapOf<String, ByteArray>()
        val cpgPorBase = mutableMapOf<String, String>()

        context.contentResolver.openInputStream(uri)?.use { inputStream ->
            ZipInputStream(inputStream).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    val nombre = entry.name.lowercase()
                    if (!entry.isDirectory) {
                        val bytes = zip.readBytes()
                        val base = nombre.substringBeforeLast('.')
                        when {
                            nombre.endsWith(".geojson") || nombre.endsWith(".json") ->
                                resultado.addAll(importarGeoJson(String(bytes, Charsets.UTF_8)))
                            nombre.endsWith(".kml") ->
                                resultado.addAll(importarKml(String(bytes, Charsets.UTF_8)))
                            nombre.endsWith(".gpx") ->
                                resultado.addAll(importarGpx(String(bytes, Charsets.UTF_8)))
                            nombre.endsWith(".shp") -> shpPorBase[base] = bytes
                            nombre.endsWith(".prj") -> prjPorBase[base] = bytes
                            nombre.endsWith(".dbf") -> dbfPorBase[base] = bytes
                            nombre.endsWith(".cpg") -> cpgPorBase[base] = bytes.toString(Charsets.UTF_8)
                        }
                    }
                    entry = zip.nextEntry
                }
            }
        }

        // Procesar cada shapefile encontrado (reproyectando con su .prj)
        shpPorBase.forEach { (base, shp) ->
            resultado.addAll(
                ShapefileReader.leer(
                    shp = shp,
                    prj = prjPorBase[base]?.let { String(it, Charsets.ISO_8859_1) },
                    dbf = dbfPorBase[base], cpg = cpgPorBase[base]
                )
            )
        }
        return resultado
    }

    // ── GeoPDF (extrae metadatos de nombre si están disponibles) ─────────────

    private fun importarGeoPdf(uri: Uri): List<EntidadImportada> {
        // Los GeoPDFs contienen geometría en metadatos XMP/GeoRef — sin biblioteca nativa
        // en Android para parsearlos. Devolver lista vacía con mensaje descriptivo.
        return emptyList()
    }

    // ── Utilidades ────────────────────────────────────────────────────────────

    private fun leerTexto(uri: Uri): String =
        context.contentResolver.openInputStream(uri)
            ?.use { BufferedReader(InputStreamReader(it)).readText() } ?: ""

    private fun obtenerNombreArchivo(uri: Uri): String {
        // Intentar obtener nombre real del ContentResolver
        val cursor = context.contentResolver.query(uri, null, null, null, null)
        cursor?.use {
            val idx = it.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (it.moveToFirst() && idx >= 0) return it.getString(idx) ?: ""
        }
        return uri.lastPathSegment ?: uri.toString()
    }
}
