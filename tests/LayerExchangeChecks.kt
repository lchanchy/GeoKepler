import com.act.geomapper.data.export.LayerCodec
import com.act.geomapper.domain.models.Predio
import com.act.geomapper.domain.models.TipoPredio
import org.locationtech.jts.io.WKTReader
import kotlinx.serialization.json.*
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import java.util.zip.ZipEntry
import java.io.ByteArrayOutputStream

fun main() {
    val reader = WKTReader()
    val wkts = listOf(
        "POINT (-74 4)",
        "LINESTRING (-74 4, -73.9 4.1, -73.8 4)",
        "POLYGON ((0 0,10 0,10 10,0 10,0 0),(2 2,2 3,3 3,3 2,2 2))",
        "MULTIPOINT ((1 2),(3 4))",
        "MULTILINESTRING ((0 0,1 1),(3 3,4 4))",
        "MULTIPOLYGON (((0 0,1 0,1 1,0 0)),((3 3,4 3,4 4,3 3)))",
        "GEOMETRYCOLLECTION (POINT (1 1),LINESTRING (0 0,1 1))"
    )
    val predios = wkts.mapIndexed { i, wkt -> Predio(id=i.toLong(), proyectoId=7,
        nombre="Saúl \"Feature\" {coordinates} & < > \\ \n " + i, propietario="Dueño & <S>",
        geometry=reader.read(wkt), tipo=TipoPredio.URBANO, observaciones="Nota\tcon ñ") }
    check(predios.take(6).map { it.tipoCapa } == listOf("Point", "LineString", "Polygon", "Point", "LineString", "Polygon"))
    for (p in predios.slice(3..4)) {
        val partes = p.partesMapa()
        check(partes.size == 2)
        partes.forEachIndexed { i, parte ->
            check(parte.geometryType == p.tipoCapa && parte.equalsExact(p.geometry.getGeometryN(i)))
        }
    }
    val json = LayerCodec.geoJson(predios)
    check(LayerCodec.projectEntities(7, predios + predios[0].copy(proyectoId=99)).size == predios.size)
    check(LayerCodec.projectEntities(99, predios + predios[0].copy(proyectoId=99)).size == 1)
    check(runCatching { LayerCodec.projectEntities(100, predios) }.isFailure)
    check(!Json.parseToJsonElement(json).jsonObject["features"]!!.jsonArray[0].jsonObject["properties"]!!.jsonObject["area_ha"]!!.jsonPrimitive.isString)
    val roundTrip = LayerCodec.readGeoJson(json)
    check(roundTrip.size == predios.size)
    roundTrip.zip(predios).forEach { (f,p) ->
        check(f.geometry.equalsExact(p.geometry)) { "GeoJSON: ${p.geometry.geometryType}" }
        check(f.properties["nombre"] == p.nombre)
        check(f.properties["observaciones"] == p.observaciones)
        check(f.properties["propietario"] == p.propietario)
        check(f.properties["tipo"] == "URBANO")
        check(f.properties["proyecto_id"] == "7")
    }
    val kml = LayerCodec.kml("Proyecto <&>", predios)
    val fromKml = LayerCodec.readKml(kml)
    check(fromKml.size == predios.size)
    fromKml.zip(predios).forEach { (f,p) ->
        check(f.geometry.equalsExact(p.geometry)) { "KML: ${p.geometry.geometryType} -> ${f.geometry}" }
        check(f.properties["nombre"] == p.nombre)
        check(f.properties["propietario"] == p.propietario)
        check(f.properties["observaciones"] == p.observaciones)
    }
    val gpxInput = listOf(predios[0],predios[1],predios[4])
    val gpx = LayerCodec.gpx(gpxInput)
    val fromGpx = LayerCodec.readGpx(gpx)
    check(fromGpx.size == 3)
    fromGpx.zip(gpxInput).forEach { (f,p) ->
        check(f.geometry.equalsExact(p.geometry))
        check(f.properties["nombre"] == p.nombre)
    }
    check(runCatching { LayerCodec.gpx(listOf(predios[2])) }.isFailure)
    check(LayerCodec.readGpx("""<gpx xmlns="http://www.topografix.com/GPX/1/1"><rte><name>Ruta</name><rtept lon="-74" lat="4"/><rtept lon="-73" lat="5"/></rte></gpx>""").single().geometry.numPoints == 2)
    val single = Json.parseToJsonElement(json).jsonObject["features"]!!.jsonArray[0].toString()
    check(LayerCodec.readGeoJson(single).size == 1)
    check(LayerCodec.readGeoJson("""{"type":"Point","coordinates":[-7.4e1,4e0]}""").single().geometry.equalsExact(predios[0].geometry))
    check(runCatching { LayerCodec.readGeoJson("{") }.isFailure)
    check(runCatching { LayerCodec.readKml("""<!DOCTYPE foo [<!ENTITY x SYSTEM "file:///secret">]><kml/>""") }.isFailure)
    val bytes = ByteArrayOutputStream()
    ZipOutputStream(bytes).use { zip -> zip.putNextEntry(ZipEntry("proyecto.geojson")); zip.write(json.toByteArray()); zip.closeEntry() }
    ZipInputStream(bytes.toByteArray().inputStream()).use { zip ->
        check(zip.nextEntry.name == "proyecto.geojson")
        check(LayerCodec.readGeoJson(zip.readBytes().toString(Charsets.UTF_8)).size == predios.size)
        check(zip.nextEntry == null)
    }
    check(!LayerCodec.safeName("../Saúl/proyecto\\nuevo").contains('/'))
    check(!LayerCodec.safeName("../Saúl/proyecto\\nuevo").contains('\\'))
    println("OK: 7 geometrías GeoJSON/KML, huecos, multipartes, atributos, acentos, escapes, GPX puntos/rutas/segmentos, rechazo de polígonos GPX, ZIP sin duplicados, XML inseguro y entradas inválidas.")
}
