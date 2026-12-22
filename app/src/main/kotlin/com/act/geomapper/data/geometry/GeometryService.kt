package com.act.geomapper.data.geometry

import com.act.geomapper.domain.models.PuntoGps
import org.locationtech.jts.geom.*
import org.locationtech.jts.geom.util.AffineTransformation
import org.locationtech.jts.io.WKTReader
import org.locationtech.jts.io.WKTWriter
import kotlin.math.*
import net.sf.geographiclib.Geodesic
import net.sf.geographiclib.Gnomonic
import net.sf.geographiclib.PolygonArea

data class SegmentoInfo(
    val latMedio         : Double,
    val lonMedio         : Double,
    val distanciaMetros  : Double,
    val indice           : Int
)

class GeometryService {

    private val factory = GeometryFactory(PrecisionModel(), 4326)
    private val wktReader = WKTReader(factory)
    private val wktWriter = WKTWriter()

    fun crearPunto(punto: PuntoGps): Point =
        factory.createPoint(Coordinate(punto.longitud, punto.latitud))

    fun crearLinea(puntos: List<PuntoGps>): LineString {
        require(puntos.size >= 2) { "Se necesitan al menos 2 puntos para una línea" }
        return factory.createLineString(puntos.toCoordinates())
    }

    fun crearPoligono(puntos: List<PuntoGps>): Polygon {
        require(puntos.size >= 3) { "Se necesitan al menos 3 puntos para un polígono" }
        val coords = puntos.toCoordinates().toMutableList()
        if (coords.first() != coords.last()) coords.add(coords.first())
        return factory.createPolygon(coords.toTypedArray())
    }

    fun calcularAreaM2(wkt: String): Double {
        val geom = wktReader.read(wkt)
        return calcularAreaM2(geom)
    }

    private fun medir(linea: LineString) = PolygonArea(Geodesic.WGS84, !linea.isClosed).apply {
        for (p in linea.coordinates) AddPoint(p.y, p.x)
    }.Compute(false, true)

    fun calcularAreaM2(geometry: Geometry): Double = when (geometry) {
        is Polygon -> abs(medir(geometry.exteriorRing).area) -
            (0 until geometry.numInteriorRing).sumOf { abs(medir(geometry.getInteriorRingN(it)).area) }
        is GeometryCollection -> (0 until geometry.numGeometries).sumOf { calcularAreaM2(geometry.getGeometryN(it)) }
        else -> 0.0
    }

    fun calcularAreaHa(wkt: String): Double = calcularAreaM2(wkt) / 10_000.0

    fun calcularPerimetroM(wkt: String): Double = longitud(wktReader.read(wkt))

    fun longitud(g: Geometry): Double = when (g) {
        is LineString -> medir(g).perimeter
        is Polygon -> longitud(g.boundary)
        is GeometryCollection -> (0 until g.numGeometries).sumOf { longitud(g.getGeometryN(it)) }
        else -> 0.0
    }

    fun subdividirConLinea(predioWkt: String, lineaWkt: String) = cortarConLinea(predioWkt, lineaWkt)

    fun geometriaAWkt(geometry: Geometry): String = wktWriter.write(geometry)

    fun wktAGeometria(wkt: String): Geometry = wktReader.read(wkt)

    companion object {
        fun distanciaMetros(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double =
            Geodesic.WGS84.Inverse(lat1, lon1, lat2, lon2).s12
    }

    fun calcularDistanciasPorLado(wkt: String): List<SegmentoInfo> {
        val resultado = mutableListOf<SegmentoInfo>()
        wktReader.read(wkt).apply(GeometryComponentFilter { g ->
            if (g is LineString) g.coordinates.toList().zipWithNext().forEach { (a,b) ->
                val tramo = Geodesic.WGS84.Inverse(a.y, a.x, b.y, b.x)
                val medio = Geodesic.WGS84.Direct(a.y, a.x, tramo.azi1, tramo.s12 / 2)
                resultado.add(SegmentoInfo(medio.lat2, medio.lon2, tramo.s12, resultado.size))
            }
        })
        return resultado
    }

    // Plano local en metros. La gnomónica elipsoidal mantiene prácticamente
    // rectas las geodésicas a escala predial. Las medidas se verifican en WGS84.
    private class Plano(original: Geometry) {
        private val centro = original.envelopeInternal.centre()
        private val proy = Gnomonic(Geodesic.WGS84)
        fun proyectar(p: Coordinate): Coordinate {
            val r = proy.Forward(centro.y, centro.x, p.y, p.x)
            require(r.x.isFinite() && r.y.isFinite()) { "Coordenadas fuera del plano local" }
            return Coordinate(r.x,r.y)
        }
        private fun transformar(g: Geometry, f: (Coordinate) -> Coordinate) = g.copy().also {
            it.apply(CoordinateFilter { p -> val q = f(p); p.x = q.x; p.y = q.y })
            it.geometryChanged()
        }
        fun local(g: Geometry) = transformar(g, ::proyectar)
        fun global(g: Geometry) = transformar(g) { p ->
            val r = proy.Reverse(centro.y, centro.x, p.x, p.y)
            Coordinate(r.lon,r.lat)
        }
    }

    fun anguloEje(original: Geometry, inicio: Coordinate, fin: Coordinate): Double {
        val plano = Plano(original)
        val a = plano.proyectar(inicio)
        val b = plano.proyectar(fin)
        return atan2(b.y - a.y, b.x - a.x)
    }

    fun cortarConLinea(poligonoWkt: String, lineaWkt: String): List<String> {
        val original = wktReader.read(poligonoWkt)
        val plano = Plano(original)
        val poligono = plano.local(original)
        val linea = plano.local(wktReader.read(lineaWkt))
        val divisor = org.locationtech.jts.operation.polygonize.Polygonizer()
        divisor.add(poligono.boundary.union(linea))
        val partes = divisor.polygons.filterIsInstance<Polygon>().filter { poligono.covers(it.interiorPoint) }
        require(partes.size >= 2) { "Traza el corte de borde a borde atravesando el polígono." }
        return verificar(original, partes.map(plano::global))
    }

    fun cortarVia(original: Geometry, lineaWkt: String, anchoM: Double): List<String> {
        val plano = Plano(original)
        val terreno = plano.local(original)
        val corredor = plano.local(wktReader.read(lineaWkt)).buffer(anchoM / 2)
        val via = terreno.intersection(corredor)
        require(via.area > 0 && via.area < terreno.area) { "La vía debe cruzar una parte del terreno" }
        val resto = terreno.difference(corredor)
        return verificar(original, (listOf(via) + (0 until resto.numGeometries).map(resto::getGeometryN)).map(plano::global))
    }

    private fun verificar(original: Geometry, partes: List<Geometry>): List<String> {
        validarParticion(original, partes)
        return partes.map { wktWriter.write(it) }
    }

    fun validarParticion(original: Geometry, partes: List<Geometry>) {
        require(partes.isNotEmpty() && partes.all { it.isValid && it.dimension == 2 && it.area > 0 })
        val plano = Plano(original)
        val locales = partes.map(plano::local)
        val union = org.locationtech.jts.operation.union.UnaryUnionOp.union(locales)
        require(plano.local(original).symDifference(union).area <= 0.01 &&
            abs(locales.sumOf { it.area } - union.area) <= 0.01 &&
            abs(partes.sumOf { calcularAreaM2(it) } - calcularAreaM2(original)) <= 0.01) {
            "La división deja huecos o solapes mayores de 0,01 m². Cambia el eje."
        }
    }

    /** Cortes norte-sur por defecto. El ángulo explícito se mide desde el este. */
    fun dividirEnFranjas(wkt: String, n: Int): List<String> =
        dividirEnFranjasAngulado(wkt, n, PI / 2)

    fun dividirEnFranjasAngulado(wkt: String, n: Int, anguloRad: Double): List<String> {
        require(n in 2..1000) { "Indica entre 2 y 1000 parcelas" }
        val total = calcularAreaHa(wkt)
        return dividirAreas(wkt, List(n) { total / n }, anguloRad)
    }

    fun dividirPorAreaObjetivo(wkt: String, areaObjetivoHa: Double, anguloRad: Double): List<String> {
        require(areaObjetivoHa.isFinite() && areaObjetivoHa > 0) { "El área debe ser positiva" }
        val total = calcularAreaHa(wkt)
        require(total > 0 && total.isFinite()) { "El polígono no tiene área válida" }
        require(total / areaObjetivoHa <= 1000 + 1e-9) { "Máximo 1000 parcelas por operación" }
        val completas = floor(total / areaObjetivoHa).toInt()
        val areas = MutableList(completas) { areaObjetivoHa }
        val resto = total - completas * areaObjetivoHa
        // Solo absorbemos ruido numérico (< 0,0001 m²); nunca descartamos terreno.
        if (resto > 1e-8 || areas.isEmpty()) areas.add(resto)
        else areas[areas.lastIndex] += resto
        return dividirAreas(wkt, areas, anguloRad)
    }

    private fun dividirAreas(wkt: String, areas: List<Double>, angulo: Double): List<String> {
        val marco = MarcoSubdivision(wkt, angulo)
        val env = marco.local.envelopeInternal
        val cortes = mutableListOf(env.minY)
        var acumulada = 0.0
        for (area in areas.dropLast(1)) {
            acumulada += area
            var bajo = cortes.last()
            var alto = env.maxY
            val objetivo = acumulada * 10000.0
            repeat(43) {
                val medio = (bajo + alto) / 2
                val medida = calcularAreaM2(marco.global(marco.local.intersection(banda(env, env.minY, medio))))
                if (medida < objetivo) bajo = medio else alto = medio
            }
            cortes.add((bajo + alto) / 2)
        }
        cortes.add(env.maxY)
        val resultado = marco.cortar(cortes)
        resultado.zip(areas).forEach { (pieza, objetivo) ->
            require(abs(calcularAreaHa(pieza) - objetivo) <= 1e-6) {
                "No se alcanzó la tolerancia de área (0,01 m²). Prueba otro eje."
            }
        }
        return resultado
    }

    /**
     * El primer punto selecciona el lado exterior más próximo (máximo 10 m).
     * Los cortes son paralelos al eje; las longitudes se miden sobre ese lado
     * con la misma distancia geodésica que muestran las etiquetas de la app.
     */
    fun dividirPorFrenteObjetivo(
        wkt: String, frenteMetros: Double, inicio: Coordinate, fin: Coordinate
    ): List<String> {
        require(frenteMetros.isFinite() && frenteMetros > 0) { "El frente debe ser positivo" }
        require(inicio.distance(fin) > 1e-10) { "Traza un eje con dos puntos distintos" }
        val angulo = anguloEje(wktReader.read(wkt), inicio, fin)
        val marco = MarcoSubdivision(wkt, angulo)
        val anillo = marco.original.exteriorRing.coordinates
        val candidatos = (0 until anillo.lastIndex).map { i ->
            val lado = LineSegment(anillo[i], anillo[i + 1])
            i to LineSegment(marco.aLocal(lado.p0), marco.aLocal(lado.p1)).distance(marco.aLocal(inicio))
        }.sortedBy { it.second }
        require(candidatos.first().second <= 10.0) {
            "Comienza el eje sobre el lado que será el frente (a menos de 10 m)."
        }
        require(candidatos.size < 2 || candidatos[1].second - candidatos[0].second > 0.01) {
            "El inicio coincide con una esquina. Comienza dentro del lado que será el frente."
        }
        val indice = candidatos.first().first
        var a = anillo[indice]
        var b = anillo[indice + 1]
        if (marco.aLocal(a).y > marco.aLocal(b).y) { val aux = a; a = b; b = aux }
        val ay = marco.aLocal(a).y
        val by = marco.aLocal(b).y
        val env = marco.local.envelopeInternal
        require(by - ay > 0.01) { "El eje es prácticamente paralelo al lado elegido como frente." }
        val tramo = Geodesic.WGS84.Inverse(a.y,a.x,b.y,b.x)
        require(tramo.s12 / frenteMetros <= 1000 + 1e-8) { "Máximo 1000 parcelas por operación" }
        val cortes = mutableListOf(env.minY)
        while (cortes.size * frenteMetros < tramo.s12 - 1e-5) {
            val p = Geodesic.WGS84.Direct(a.y,a.x,tramo.azi1,cortes.size * frenteMetros)
            cortes.add(marco.aLocal(Coordinate(p.lon2,p.lat2)).y)
            require(cortes.size <= 1000) { "Máximo 1000 parcelas por operación" }
        }
        cortes.add(env.maxY)
        val resultado = marco.cortar(cortes)
        val frente = LineSegment(marco.aLocal(a),marco.aLocal(b))
        resultado.forEachIndexed { i, pieza ->
            val puntos = wktReader.read(pieza).coordinates.filter { frente.distance(marco.aLocal(it)) < 1e-5 }
            require(puntos.size >= 2) { "No se pudo verificar el frente. Cambia el eje." }
            val primero = puntos.minBy { marco.aLocal(it).y }
            val ultimo = puntos.maxBy { marco.aLocal(it).y }
            val largo = distanciaMetros(primero.y,primero.x,ultimo.y,ultimo.x)
            require(largo > 0 && (abs(largo - frenteMetros) <= 0.001 ||
                (i == resultado.lastIndex && largo < frenteMetros))) { "El frente no cumple la tolerancia de 1 mm." }
        }
        return resultado
    }

    private fun banda(env: Envelope, desde: Double, hasta: Double): Geometry =
        factory.toGeometry(Envelope(env.minX - 1.0, env.maxX + 1.0, desde, hasta))

    private inner class MarcoSubdivision(wkt: String, angulo: Double) {
        val original = wktReader.read(wkt) as? Polygon
            ?: throw IllegalArgumentException("Selecciona un polígono simple para subdividir")
        val plano = Plano(original)
        val directa: AffineTransformation
        val inversa: AffineTransformation
        val local: Geometry
        init {
            require(angulo.isFinite() && original.isValid && !original.isEmpty && original.area > 0) {
                "El polígono o el eje no es válido"
            }
            directa = AffineTransformation.rotationInstance(-angulo)
            inversa = directa.inverse
            local = directa.transform(plano.local(original))
        }
        fun aLocal(p: Coordinate): Coordinate = directa.transform(plano.proyectar(p), Coordinate())
        fun global(g: Geometry) = plano.global(inversa.transform(g))
        fun cortar(cortes: List<Double>): List<String> {
            val partes = cortes.zipWithNext().map { (desde, hasta) ->
                val inter = local.intersection(banda(local.envelopeInternal, desde, hasta))
                val poligonos = mutableListOf<Polygon>()
                fun recoger(g: Geometry) {
                    if (g is Polygon && !g.isEmpty && g.area > 0) poligonos.add(g)
                    else if (g is GeometryCollection) for (i in 0 until g.numGeometries) recoger(g.getGeometryN(i))
                }
                recoger(inter)
                require(poligonos.size == 1) {
                    "Este eje genera parcelas desconectadas. Traza otro eje; no se guardó ningún resultado."
                }
                global(poligonos.single())
            }
            return verificar(original, partes)
        }
    }

    private fun List<PuntoGps>.toCoordinates() =
        map { Coordinate(it.longitud, it.latitud) }.toTypedArray()
}
