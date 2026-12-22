package com.act.geomapper.data.export

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.act.geomapper.domain.models.Predio
import com.act.geomapper.domain.models.Proyecto
import java.io.File
import java.text.SimpleDateFormat
import java.util.*
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

enum class ExportFormat { GEOJSON, KML, GPX, SHP }

class ExportService(private val context: Context) {

    private val sdf = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault())

    fun exportar(
        proyecto: Proyecto,
        predios: List<Predio>,
        formato: ExportFormat
    ): Uri {
        val entidadesProyecto = LayerCodec.projectEntities(proyecto.id, predios)
        val fechaStr = sdf.format(Date())
        val nombreBase = "${LayerCodec.safeName(proyecto.nombre)}_${fechaStr}_${UUID.randomUUID()}"
        val outDir = File(context.cacheDir, "export").also { it.mkdirs() }

        val file = when (formato) {
            ExportFormat.SHP -> File(outDir, "${nombreBase}_SHP.zip").also { file ->
                file.outputStream().buffered().use { ShapefileWriter.write(entidadesProyecto, it) }
            }
            ExportFormat.GEOJSON -> exportarGeoJson(entidadesProyecto, outDir, "$nombreBase.geojson")
            ExportFormat.KML     -> exportarKml(proyecto, entidadesProyecto, outDir, "$nombreBase.kml")
            ExportFormat.GPX     -> exportarGpx(entidadesProyecto, outDir, "$nombreBase.gpx")
        }

        return FileProvider.getUriForFile(context, "${context.packageName}.provider", file)
    }

    fun exportarZip(proyecto: Proyecto, predios: List<Predio>): Uri {
        val entidadesProyecto = LayerCodec.projectEntities(proyecto.id, predios)
        val fechaStr = sdf.format(Date())
        val nombreBase = "${LayerCodec.safeName(proyecto.nombre)}_${fechaStr}_${UUID.randomUUID()}"
        val outDir = File(context.cacheDir, "export").also { it.mkdirs() }

        // Una única fuente de geometrías evita duplicados al volver a importar
        // el ZIP, ya que el importador admite tanto GeoJSON como KML.
        val geoJson = exportarGeoJson(entidadesProyecto, outDir, "$nombreBase.geojson")

        val zipFile = File(outDir, "$nombreBase.zip")
        ZipOutputStream(zipFile.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry(geoJson.name))
            geoJson.inputStream().use { it.copyTo(zip) }
            zip.closeEntry()
        }
        return FileProvider.getUriForFile(context, "${context.packageName}.provider", zipFile)
    }

    fun compartir(uri: Uri, nombreArchivo: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = when (nombreArchivo.substringAfterLast('.').lowercase()) {
                "geojson", "json" -> "application/geo+json"
                "kml" -> "application/vnd.google-earth.kml+xml"
                "gpx" -> "application/gpx+xml"
                else -> "application/zip"
            }
            clipData = android.content.ClipData.newRawUri(nombreArchivo, uri)
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "GeoKepler — $nombreArchivo")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Compartir vía").also {
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    }

    private fun exportarGeoJson(predios: List<Predio>, dir: File, nombre: String): File =
        File(dir, nombre).also { it.writeText(LayerCodec.geoJson(predios)) }

    private fun exportarKml(proyecto: Proyecto, predios: List<Predio>, dir: File, nombre: String): File =
        File(dir, nombre).also { it.writeText(LayerCodec.kml(proyecto.nombre, predios)) }

    private fun exportarGpx(predios: List<Predio>, dir: File, nombre: String): File =
        File(dir, nombre).also { it.writeText(LayerCodec.gpx(predios)) }
}
