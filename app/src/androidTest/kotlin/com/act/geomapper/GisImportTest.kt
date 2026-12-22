package com.act.geomapper

import androidx.test.platform.app.InstrumentationRegistry
import androidx.core.content.FileProvider
import com.act.geomapper.data.geopdf.GeoPdfImporter
import com.act.geomapper.data.geotiff.GeoTiffImporter
import com.act.geomapper.data.import.ImportService
import com.act.geomapper.data.export.ExportFormat
import com.act.geomapper.data.export.ExportService
import com.act.geomapper.domain.models.*
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.Assume.assumeTrue
import org.locationtech.jts.io.WKTReader
import java.io.File
import kotlin.math.abs

class GisImportTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private fun fixture(name: String): android.net.Uri {
        assumeTrue("Generar muestras con tests/gis_fixtures.py", inst.context.assets.list("")!!.contains(name))
        val file = File(ctx.cacheDir,"export/$name")
        file.parentFile!!.mkdirs()
        inst.context.assets.open(name).use { input -> file.outputStream().use { input.copyTo(it) } }
        return FileProvider.getUriForFile(ctx,ctx.packageName+".provider",file)
    }

    @Test fun geoPdf() = runBlocking {
        val importer = GeoPdfImporter(ctx)
        val uri = fixture("map.pdf")
        val map = importer.maps(uri).single()
        check(abs(map.crop[0]-12.0/56)<1e-6)
        val data = importer.render(uri,map)
        check(data.bitmap.width > 0 && abs(data.oeste+74)<1e-7 && abs(data.sur-3.968)<1e-7)
        check(data.bitmap.getPixel(2,2) != data.bitmap.getPixel(data.bitmap.width-3,2))
    }

    @Test fun geoTiff() = runBlocking {
        val cases = mapOf(4326 to (-74.0 to 4.0), 32618 to (-75.0 to 0.0),
            9377 to (-73.0 to 4.0), 3857 to (0.0 to 0.0)) +
            (3114..3118).associateWith { (-80.0775079166667+(it-3114)*3) to 4.59620041666667 }
        for ((id,expected) in cases) {
            val data = GeoTiffImporter(ctx).importar(fixture("$id.tif"))
            val (x,y) = data.corners.first()
            check(abs(x-expected.first)<1e-6 && abs(y-expected.second)<1e-6) { "$id: $x $y" }
            check((data.bitmap.getPixel(0,0) and 255)==0 && (data.bitmap.getPixel(31,7) and 255)==255)
        }
    }

    @Test fun shpZip() {
        val project = Proyecto(7,"Prueba")
        val rows = listOf("MULTIPOINT((1 2),(3 4))","MULTILINESTRING((1 2,3 4),(5 6,7 8))",
            "POLYGON((0 0,10 0,10 10,0 10,0 0),(2 2,2 3,3 3,3 2,2 2))","POINT(1 1)")
            .mapIndexed { i,s -> Predio(i+1L,7,"Cañón $i","Saúl",WKTReader().read(s)) }
        val uri = ExportService(ctx).exportar(project,rows + rows[0].copy(proyectoId=8),ExportFormat.SHP)
        val result = ImportService(ctx).importar(uri)
        check(result.size==4)
        for (row in rows) {
            val item = result.single { it.nombre==row.nombre }
            check(item.propiedades["propietario"]=="Saúl")
            check(WKTReader().read(item.wkt).equalsTopo(row.geometry))
        }
    }
}
