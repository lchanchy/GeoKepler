import com.act.geomapper.data.export.ShapefileWriter
import com.act.geomapper.data.import.ShapefileReader
import com.act.geomapper.domain.models.Predio
import org.locationtech.jts.io.WKTReader
import java.io.File
import java.util.zip.ZipFile

fun main(args: Array<String>) {
    val dir = File(args[0]).resolve("shp-checks").also { it.mkdirs() }
    val rows = listOf("POINT(-74 4)", "MULTIPOINT((-74 4),(-73 5))",
        "LINESTRING(-74 4,-73 5)", "MULTILINESTRING((-74 4,-73 5),(-72 5,-72 6))",
        "POLYGON((-74 4,-73 4,-73 5,-74 5,-74 4),(-73.8 4.2,-73.8 4.4,-73.6 4.4,-73.6 4.2,-73.8 4.2))",
        "MULTIPOLYGON(((-74 4,-73 4,-73 5,-74 4)),((-72 4,-71 4,-71 5,-72 4)))"
    ).mapIndexed { i,w -> Predio(i+1L,7,"Cañón $i","Saúl",WKTReader().read(w),1.25,34.5,observaciones="Árbol") }
    val file = dir.resolve("capas.zip")
    ShapefileWriter.write(rows,file.outputStream())
    ZipFile(file).use { zip ->
        check(zip.size()==20)
        zip.entries().asSequence().forEach { e ->
            require(e.name.matches(Regex("[a-z]+[.][a-z]+")))
            dir.resolve(e.name).writeBytes(zip.getInputStream(e).use { it.readBytes() })
        }
    }
    val imported = listOf("puntos","multipuntos","lineas","poligonos").flatMap { name ->
        ShapefileReader.leer(dir.resolve("$name.shp").readBytes(), dir.resolve("$name.prj").readText(),
            dir.resolve("$name.dbf").readBytes(),dir.resolve("$name.cpg").readText())
    }
    check(imported.size == rows.size)
    imported.zip(rows).forEach { (item,p) ->
        check(item.nombre == p.nombre && item.propiedades["propietario"] == p.propietario && item.propiedades["observaciones"] == p.observaciones)
        val g = WKTReader().read(item.wkt)
        check(g.geometryType == p.geometry.geometryType && g.equalsTopo(p.geometry))
    }
    println("OK SHP: 6 entidades, 4 capas, multipartes, huecos, UTF-8")
}
