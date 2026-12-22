import com.act.geomapper.data.geometry.GeometryService
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.Geometry
import org.locationtech.jts.geom.GeometryFactory
import kotlin.math.*

// Ejecutable JVM sin Android: prueba los mismos métodos que llama la aplicación.
fun main() {
    val s = GeometryService()
    val f = GeometryFactory()
    fun wkt(points: List<Pair<Double, Double>>, lat: Double = 4.0): String {
        val coords = points.map { Coordinate(-74 + it.first / 111320.0, lat + it.second / 111320.0) }
        return f.createPolygon((coords + coords.first()).toTypedArray()).toText()
    }
    fun checkPartition(base: String, result: List<String>, expected: List<Double>? = null) {
        val original = s.wktAGeometria(base)
        val parts = result.map { s.wktAGeometria(it) }
        check(parts.all { it.isValid && it.geometryType == "Polygon" })
        s.validarParticion(original,parts)
        check(abs(parts.sumOf { s.calcularAreaM2(it) } - s.calcularAreaM2(original)) < 0.01)
        for (i in parts.indices) for (j in 0 until i)
            check(s.calcularAreaM2(parts[i].intersection(parts[j])) < 0.01)
        expected?.let {
            check(result.size == it.size) { "Parcelas: ${result.size}, esperadas: ${it.size}" }
            result.zip(it).forEach { (p, a) -> check(abs(s.calcularAreaHa(p) - a) < 1e-6) }
        }
    }
    // Referencias generadas con PROJ sobre WGS84.
    fun rect(x: Double,y: Double) = "POLYGON((-74 4,$x 4,$x $y,-74 $y,-74 4))"
    val lote = rect(-73.99765871505011,4.0018086525193795)
    for (angle in listOf(0.0, PI/2, -PI/2, PI/3)) {
        checkPartition(lote,s.dividirPorAreaObjetivo(lote,1.0,angle),List(5){1.0}+0.2)
        checkPartition(lote,s.dividirEnFranjasAngulado(lote,2,angle),listOf(2.6,2.6))
    }
    val diez = s.dividirPorFrenteObjetivo(lote,10.0,Coordinate(-73.999,4.0),Coordinate(-73.999,4.01))
    checkPartition(lote,diez)
    check(diez.size==26)
    diez.forEachIndexed { i, pieza ->
        val pts = s.wktAGeometria(pieza).coordinates.filter { abs(it.y-4.0)<1e-8 }
        val largo = GeometryService.distanciaMetros(4.0,pts.minOf { it.x },4.0,pts.maxOf { it.x })
        check(abs(largo-10)<0.001)
    }
    checkPartition(lote,s.cortarConLinea(lote,"LINESTRING(-73.999 3.99,-73.999 4.01)"))
    check(runCatching { s.cortarConLinea(lote,"LINESTRING(-73 3,-73 5)") }.isFailure)
    println("OK: 5 x 1 ha + 0,2 ha, mitades de 2,6 ha, frentes de 10 m y corte sin pérdida")
    val rectangle = rect(-73.99684827025976,4.002712980236561)
    for (angle in listOf(0.0, PI / 2, PI / 5, PI)) {
        checkPartition(rectangle, s.dividirPorAreaObjetivo(rectangle, 2.0, angle),
            listOf(2.0, 2.0, 2.0, 2.0, 2.0, 0.5))
        checkPartition(rectangle, s.dividirEnFranjasAngulado(rectangle, 5, angle), List(5) { 2.1 })
    }
    val trapezoid = wkt(listOf(0.0 to 0.0, 600.0 to 0.0, 350.0 to 400.0, 80.0 to 400.0), 25.0)
    val total = s.calcularAreaHa(trapezoid)
    for (angle in listOf(0.0, PI / 2, PI / 3)) {
        checkPartition(trapezoid, s.dividirEnFranjasAngulado(trapezoid, 7, angle), List(7) { total / 7 })
    }
    checkPartition(rectangle, s.dividirPorAreaObjetivo(rectangle, 20.0, 0.0), listOf(10.5))
    checkPartition(rectangle, s.dividirPorAreaObjetivo(rectangle, 3.5, 0.0), List(3) { 3.5 })
    checkPartition(rectangle, s.dividirPorAreaObjetivo(rectangle, 10.4995, 0.0), listOf(10.4995, 0.0005))
    // Frente sur, eje norte-sur: medir cada segmento de frente generado, no el ancho del bbox.
    val inicio = Coordinate(-73.99842413512988, 4.0)
    val fin = Coordinate(inicio.x, 4.003)
    val frontParts = s.dividirPorFrenteObjetivo(rectangle, 70.0, inicio, fin)
    checkPartition(rectangle, frontParts)
    val fronts = frontParts.map { p ->
        val side = s.wktAGeometria(p).coordinates.filter { abs(it.y - 4.0) < 1e-8 }
        val a = side.minBy { it.x }; val b = side.maxBy { it.x }
        GeometryService.distanciaMetros(a.y, a.x, b.y, b.x)
    }
    check(fronts.dropLast(1).all { abs(it - 70) < 0.001 }) { fronts.toString() }
    check(fronts.last() > 0 && fronts.last() <= 70.001)
    // Todos los nuevos bordes interiores son paralelos al eje norte-sur.
    frontParts.forEach { p ->
        val c = s.wktAGeometria(p).coordinates
        c.toList().zipWithNext().forEach { (a, b) ->
            if (abs(a.y-b.y) > 1e-6) check(abs(a.x-b.x) < 1e-8)
        }
    }
    for (bad in listOf(0.0, -2.0, Double.NaN, Double.POSITIVE_INFINITY)) {
        check(runCatching { s.dividirPorAreaObjetivo(rectangle, bad, 0.0) }.isFailure)
        check(runCatching { s.dividirPorFrenteObjetivo(rectangle, bad, inicio, fin) }.isFailure)
    }
    check(runCatching { s.dividirPorFrenteObjetivo(rectangle, 70.0, Coordinate(-74.0, 4.0), fin) }.isFailure)
    check(runCatching { s.dividirPorFrenteObjetivo(rectangle, 70.0, inicio, Coordinate(-73.99, 4.0)) }.isFailure)
    println("OK: 10,5 ha, divisiones exactas, residual de 5 m², trapecio, orientaciones, frentes de 70 m, conservación y entradas inválidas.")
    val hueco = "POLYGON((-74 4,-73.99 4,-73.99 4.01,-74 4.01,-74 4),(-73.998 4.002,-73.998 4.004,-73.996 4.004,-73.996 4.002,-73.998 4.002))"
    val linea = "MULTILINESTRING((-74 4,-73.998 4.002),(-73 60,-72.99 60))"
    check(s.calcularDistanciasPorLado(linea).size == 2)
    check(s.calcularDistanciasPorLado(hueco).size == 8)
    checkPartition(hueco,s.dividirEnFranjas(hueco,2))
    checkPartition(lote,s.cortarVia(s.wktAGeometria(lote),"LINESTRING(-73.999 3.99,-73.999 4.01)",8.0))
    val tabla = listOf(lote, rectangle, trapezoid, hueco, linea) + diez + frontParts +
        s.dividirPorAreaObjetivo(lote,1.0,PI/3) + s.dividirEnFranjasAngulado(trapezoid,7,PI/5)
    java.io.File("build/subdivision-checks/medidas.tsv").printWriter().use { out ->
        for (p in tabla) out.println("$p\t${s.calcularAreaM2(p)}\t${s.calcularPerimetroM(p)}")
    }
}
