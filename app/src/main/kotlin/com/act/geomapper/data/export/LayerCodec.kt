package com.act.geomapper.data.export

import com.act.geomapper.domain.models.Predio
import kotlinx.serialization.json.*
import org.locationtech.jts.geom.*
import org.w3c.dom.Element
import javax.xml.parsers.DocumentBuilderFactory

data class LayerFeature(val geometry: Geometry, val properties: Map<String, String>)

/** Intercambio sin dependencias Android; las mismas funciones se prueban en JVM. */
object LayerCodec {
    private val factory = GeometryFactory()
    fun projectEntities(projectId: Long, predios: List<Predio>): List<Predio> =
        predios.filter { it.proyectoId == projectId }.also {
            require(it.isNotEmpty()) { "Sin entidades de este proyecto para exportar." }
        }
    fun safeName(name: String): String = name.replace(Regex("[^\\p{L}\\p{N}._-]"), "_")
        .trim('.').take(100).ifBlank { "Proyecto" }
    fun xml(s: String): String = s.filter { it >= ' ' || it in "\n\r\t" }
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&apos;")
    private fun props(p: Predio) = mapOf("id" to p.id.toString(), "proyecto_id" to p.proyectoId.toString(),
        "nombre" to p.nombre, "propietario" to p.propietario, "area_ha" to p.area.toString(),
        "perimetro_m" to p.perimetro.toString(), "tipo" to p.tipo.name, "observaciones" to p.observaciones)
    private fun coord(c: Coordinate) = JsonArray(listOf(JsonPrimitive(c.x), JsonPrimitive(c.y)))
    private fun line(g: Geometry) = JsonArray(g.coordinates.map(::coord))
    private fun geometry(g: Geometry): JsonObject = buildJsonObject {
        require(!g.isEmpty && g.isValid) { "Geometría vacía o inválida" }
        put("type", g.geometryType)
        when (g) {
            is Point -> put("coordinates", coord(g.coordinate))
            is LineString -> put("coordinates", line(g))
            is Polygon -> put("coordinates", JsonArray(listOf(line(g.exteriorRing)) +
                (0 until g.numInteriorRing).map { line(g.getInteriorRingN(it)) }))
            is GeometryCollection -> {
                val children = (0 until g.numGeometries).map { geometry(g.getGeometryN(it)) }
                if (g.geometryType == "GeometryCollection") put("geometries", JsonArray(children))
                else put("coordinates", JsonArray(children.map { it.getValue("coordinates") }))
            }
            else -> error("Geometría no soportada: ${g.geometryType}")
        }
    }
    fun geoJson(predios: List<Predio>): String = buildJsonObject {
        put("type", "FeatureCollection")
        put("features", JsonArray(predios.map { p -> buildJsonObject {
            put("type", "Feature")
            put("properties", buildJsonObject {
                props(p).forEach { (key, value) -> put(key, value) }
                put("id", p.id)
                put("proyecto_id", p.proyectoId)
                put("area_ha", p.area)
                put("perimetro_m", p.perimetro)
            })
            put("geometry", geometry(p.geometry))
        } }))
    }.toString()
    private fun readGeometry(o: JsonObject): Geometry {
        val type = o.getValue("type").jsonPrimitive.content
        val a = o["coordinates"]?.jsonArray
        fun c(v: JsonElement): Coordinate {
            val values = v.jsonArray
            val x = values[0].jsonPrimitive.double; val y = values[1].jsonPrimitive.double
            require(x.isFinite() && y.isFinite()) { "Coordenada inválida" }
            return Coordinate(x, y)
        }
        fun cs(v: JsonElement) = v.jsonArray.map(::c).toTypedArray()
        fun child(t: String, v: JsonElement) = readGeometry(buildJsonObject { put("type", t); put("coordinates", v) })
        return when (type) {
            "Point" -> factory.createPoint(c(a!!))
            "LineString" -> factory.createLineString(cs(a!!))
            "Polygon" -> factory.createPolygon(factory.createLinearRing(cs(a!![0])),
                a.drop(1).map { factory.createLinearRing(cs(it)) }.toTypedArray())
            "MultiPoint" -> factory.createMultiPoint(a!!.map { child("Point", it) as Point }.toTypedArray())
            "MultiLineString" -> factory.createMultiLineString(a!!.map { child("LineString", it) as LineString }.toTypedArray())
            "MultiPolygon" -> factory.createMultiPolygon(a!!.map { child("Polygon", it) as Polygon }.toTypedArray())
            "GeometryCollection" -> factory.createGeometryCollection(o.getValue("geometries").jsonArray.map { readGeometry(it.jsonObject) }.toTypedArray())
            else -> error("Geometría no soportada: $type")
        }.also { require(!it.isEmpty && it.isValid) { "Geometría vacía o inválida" } }
    }
    fun readGeoJson(text: String): List<LayerFeature> {
        val root = Json.parseToJsonElement(text).jsonObject
        val features = when (root.getValue("type").jsonPrimitive.content) {
            "FeatureCollection" -> root.getValue("features").jsonArray
            "Feature" -> listOf(root)
            else -> return listOf(LayerFeature(readGeometry(root), emptyMap()))
        }
        return features.map { value ->
            val f = value.jsonObject
            val properties = (f["properties"] as? JsonObject)?.mapValues { (_, v) ->
                (v as? JsonPrimitive)?.contentOrNull ?: v.toString()
            } ?: emptyMap()
            LayerFeature(readGeometry(f.getValue("geometry").jsonObject), properties)
        }
    }
    private fun kmlGeometry(g: Geometry): String {
        fun coords(part: Geometry) = "<coordinates>" + part.coordinates.joinToString(" ") { "${it.x},${it.y},0" } + "</coordinates>"
        return when (g) {
            is Point -> "<Point>${coords(g)}</Point>"
            is LineString -> "<LineString>${coords(g)}</LineString>"
            is Polygon -> "<Polygon><outerBoundaryIs><LinearRing>${coords(g.exteriorRing)}</LinearRing></outerBoundaryIs>" +
                (0 until g.numInteriorRing).joinToString("") { "<innerBoundaryIs><LinearRing>${coords(g.getInteriorRingN(it))}</LinearRing></innerBoundaryIs>" } + "</Polygon>"
            is GeometryCollection -> "<MultiGeometry>" + (0 until g.numGeometries).joinToString("") { kmlGeometry(g.getGeometryN(it)) } + "</MultiGeometry>"
            else -> error("Geometría no soportada")
        }
    }
    fun kml(name: String, predios: List<Predio>): String =
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?><kml xmlns=\"http://www.opengis.net/kml/2.2\"><Document><name>${xml(name)}</name>" +
        predios.joinToString("") { p ->
            geometry(p.geometry)
            "<Placemark><name>${xml(p.nombre)}</name><ExtendedData>" + props(p).entries.joinToString("") {
                "<Data name=\"${it.key}\"><value>${xml(it.value)}</value></Data>"
            } + "</ExtendedData>${kmlGeometry(p.geometry)}</Placemark>"
        } + "</Document></kml>"
    private fun document(text: String): Element {
        require(!text.contains("<!DOCTYPE", true) && !text.contains("<!ENTITY", true)) { "XML con entidades externas no permitido" }
        return DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true; isExpandEntityReferences = false }
            .newDocumentBuilder().parse(text.byteInputStream(Charsets.UTF_8)).documentElement
    }
    private fun Element.children(): List<Element> = (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }
    private fun Element.tag() = localName ?: tagName.substringAfter(':')
    private fun Element.all(tag: String): List<Element> = children().flatMap { (if (it.tag() == tag) listOf(it) else emptyList()) + it.all(tag) }
    private fun Element.value(tag: String) = children().firstOrNull { it.tag() == tag }?.textContent ?: ""
    private val kmlTypes = setOf("Point", "LineString", "Polygon", "MultiGeometry")
    private fun readKmlGeometry(e: Element): Geometry {
        fun coords(n: Element) = n.all("coordinates").first().textContent.trim().split(Regex("\\s+")).map {
            val p = it.split(','); Coordinate(p[0].toDouble(), p[1].toDouble())
        }.toTypedArray()
        return when (e.tag()) {
            "Point" -> factory.createPoint(coords(e).single())
            "LineString" -> factory.createLineString(coords(e))
            "Polygon" -> factory.createPolygon(factory.createLinearRing(coords(e.children().first { it.tag() == "outerBoundaryIs" })),
                e.children().filter { it.tag() == "innerBoundaryIs" }.map { factory.createLinearRing(coords(it)) }.toTypedArray())
            "MultiGeometry" -> {
                val gs = e.children().filter { it.tag() in kmlTypes }.map(::readKmlGeometry)
                when {
                    gs.all { it is Polygon } -> factory.createMultiPolygon(gs.map { it as Polygon }.toTypedArray())
                    gs.all { it is LineString } -> factory.createMultiLineString(gs.map { it as LineString }.toTypedArray())
                    gs.all { it is Point } -> factory.createMultiPoint(gs.map { it as Point }.toTypedArray())
                    else -> factory.createGeometryCollection(gs.toTypedArray())
                }
            }
            else -> error("Geometría KML no soportada")
        }.also { require(!it.isEmpty && it.isValid) { "Geometría KML inválida" } }
    }
    fun readKml(text: String): List<LayerFeature> = document(text).all("Placemark").map { pm ->
        val data = pm.all("Data").associate { it.getAttribute("name") to it.value("value") }.toMutableMap()
        data["nombre"] = pm.value("name").ifBlank { data["nombre"] ?: "Sin nombre" }
        LayerFeature(readKmlGeometry(pm.children().first { it.tag() in kmlTypes }), data)
    }
    /** GPX no representa superficies: rechazar polígonos evita una conversión destructiva silenciosa. */
    fun gpx(predios: List<Predio>): String {
        predios.forEach { geometry(it.geometry) }
        require(predios.all { it.geometry is Point || it.geometry is LineString || it.geometry is MultiPoint || it.geometry is MultiLineString }) {
            "GPX solo admite puntos y recorridos. Para polígonos utiliza GeoJSON, KML o Proyecto ZIP."
        }
        fun parts(g: Geometry): List<Geometry> = if (g is GeometryCollection) (0 until g.numGeometries).map { g.getGeometryN(it) } else listOf(g)
        fun pt(c: Coordinate) = "lat=\"${c.y}\" lon=\"${c.x}\""
        val points = predios.joinToString("") { p -> parts(p.geometry).filterIsInstance<Point>().joinToString("") {
            "<wpt ${pt(it.coordinate)}><name>${xml(p.nombre)}</name><desc>${xml(p.propietario)}</desc></wpt>"
        } }
        val tracks = predios.joinToString("") { p ->
            val lines = parts(p.geometry).filterIsInstance<LineString>()
            if (lines.isEmpty()) "" else "<trk><name>${xml(p.nombre)}</name><desc>${xml(p.propietario)}</desc>" + lines.joinToString("") {
                "<trkseg>" + it.coordinates.joinToString("") { c -> "<trkpt ${pt(c)}/>" } + "</trkseg>"
            } + "</trk>"
        }
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?><gpx xmlns=\"http://www.topografix.com/GPX/1/1\" version=\"1.1\" creator=\"GeoKepler\">$points$tracks</gpx>"
    }
    fun readGpx(text: String): List<LayerFeature> {
        val root = document(text)
        fun c(e: Element) = Coordinate(e.getAttribute("lon").toDouble(), e.getAttribute("lat").toDouble())
        fun props(e: Element) = mapOf("nombre" to e.value("name").ifBlank { "Sin nombre" }, "propietario" to e.value("desc"))
        val points = root.children().filter { it.tag() == "wpt" }.map { LayerFeature(factory.createPoint(c(it)), props(it)) }
        val lines = root.children().filter { it.tag() == "trk" || it.tag() == "rte" }.map { e ->
            val segments = if (e.tag() == "trk") e.children().filter { it.tag() == "trkseg" }.map { it.children().filter { p -> p.tag() == "trkpt" } }
                else listOf(e.children().filter { it.tag() == "rtept" })
            require(segments.isNotEmpty() && segments.all { it.size >= 2 }) { "Recorrido GPX incompleto" }
            val gs = segments.map { factory.createLineString(it.map(::c).toTypedArray()) }
            LayerFeature(if (gs.size == 1) gs.first() else factory.createMultiLineString(gs.toTypedArray()), props(e))
        }
        return points + lines
    }
}
