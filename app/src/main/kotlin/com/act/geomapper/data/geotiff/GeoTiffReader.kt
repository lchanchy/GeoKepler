package com.act.geomapper.data.geotiff

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Inflater
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** Lanzada cuando el TIFF no es un GeoTIFF válido o usa una variante no soportada (compresión, CRS, tamaño, etc). */
class GeoTiffUnsupportedException(message: String) : Exception(message)

data class GeoTiffResult(
    val pixels: IntArray, val width: Int, val height: Int,
    val corners: List<Pair<Double, Double>>
)

/**
 * Lector mínimo de GeoTIFF (baseline): TIFF 8/16 bits/canal, gris/RGB/RGBA, chunky,
 * sin comprimir / PackBits / Deflate / LZW, en tiras o en mosaicos (tiles).
 * Georreferenciación: ModelPixelScale+ModelTiepoint o ModelTransformation,
 * con CRS geográfico (grados), UTM WGS84 o MAGNA-SIRGAS (Colombia, IGAC).
 */
object GeoTiffReader {

    private data class Tag(val type: Int, val count: Long, val dataOffset: Long)
    private data class TmParams(
        val a: Double, val f: Double,
        val lat0Deg: Double, val lon0Deg: Double,
        val k0: Double, val fe: Double, val fn: Double
    )

    private const val WGS84_A = 6378137.0
    private const val WGS84_F = 1.0 / 298.257223563
    private const val GRS80_A = 6378137.0
    private const val GRS80_F = 1.0 / 298.257222101
    private const val MAGNA_LAT0 = 4.596200417

    // EPSG (Colombia, IGAC) — zonas MAGNA-SIRGAS y el Origen-Nacional (9377)
    private val MAGNA_ZONES = mapOf(
        3114 to TmParams(GRS80_A, GRS80_F, MAGNA_LAT0, -80.0775079166667, 1.0, 1_000_000.0, 1_000_000.0),
        3115 to TmParams(GRS80_A, GRS80_F, MAGNA_LAT0, -77.0775079166667, 1.0, 1_000_000.0, 1_000_000.0),
        3116 to TmParams(GRS80_A, GRS80_F, MAGNA_LAT0, -74.0775079166667, 1.0, 1_000_000.0, 1_000_000.0),
        3117 to TmParams(GRS80_A, GRS80_F, MAGNA_LAT0, -71.0775079166667, 1.0, 1_000_000.0, 1_000_000.0),
        3118 to TmParams(GRS80_A, GRS80_F, MAGNA_LAT0, -68.0775079166667, 1.0, 1_000_000.0, 1_000_000.0),
        9377 to TmParams(GRS80_A, GRS80_F, 4.0, -73.0, 0.9992, 5_000_000.0, 2_000_000.0)
    )

    private const val DIM_MAXIMA = 300_000 // límite de cordura, no de memoria (ver decodificación muestreada)

    /**
     * Lee un GeoTIFF desde un [ByteBuffer] (idealmente un `MappedByteBuffer` sobre el archivo,
     * para no tener que cargar el archivo completo en RAM). La decodificación de píxeles es
     * "muestreada": nunca construye un buffer del tamaño completo de la imagen — salta directo
     * a una resolución reducida saltándose tiras/tiles que no aportan ningún píxel muestreado.
     * Así el costo en memoria es independiente del tamaño real del archivo.
     */
    fun leer(buf: ByteBuffer, onProgress: (Int) -> Unit = {}): GeoTiffResult {
        if (buf.capacity() < 8) throw GeoTiffUnsupportedException("Archivo TIFF inválido o vacío")
        buf.order(
            when {
                buf.get(0) == 0x49.toByte() && buf.get(1) == 0x49.toByte() -> ByteOrder.LITTLE_ENDIAN
                buf.get(0) == 0x4D.toByte() && buf.get(1) == 0x4D.toByte() -> ByteOrder.BIG_ENDIAN
                else -> throw GeoTiffUnsupportedException("No es un archivo TIFF válido")
            }
        )
        val magic = buf.getShort(2).toInt() and 0xFFFF
        if (magic != 42) throw GeoTiffUnsupportedException("No es un archivo TIFF válido (o es BigTIFF, no soportado)")

        val ifdOffset = buf.getInt(4).toLong() and 0xFFFFFFFFL
        val ifd = parseIfd(buf, ifdOffset)

        val width  = readLongArray(buf, ifd[256] ?: throw GeoTiffUnsupportedException("TIFF sin ancho definido"))[0].toInt()
        val height = readLongArray(buf, ifd[257] ?: throw GeoTiffUnsupportedException("TIFF sin alto definido"))[0].toInt()

        if (width <= 0 || height <= 0 || width > DIM_MAXIMA || height > DIM_MAXIMA) {
            throw GeoTiffUnsupportedException("Dimensiones de TIFF inválidas o no soportadas (${width}x${height})")
        }

        onProgress(0)
        val bbox = extraerGeoreferencia(ifd, buf, width, height)
        // Decodificación 0–90 %; contraste + bitmap 90–100 %.
        val (pixeles, outW, outH) = decodificarPixelesMuestreado(buf, ifd, width, height) { p ->
            onProgress((p * 90) / 100)
        }
        estirarContraste(pixeles)
        onProgress(95)

        onProgress(100)

        return GeoTiffResult(pixeles, outW, outH, bbox)
    }

    /**
     * Estiramiento de contraste automático (percentil 2–98 por canal), como el que aplican
     * QGIS/ArcGIS al abrir un ráster. Las ortofotos y las imágenes multiespectrales crudas
     * suelen tener valores concentrados en un rango estrecho y se ven oscuras/planas sin esto.
     * Opera sobre la imagen ya reducida (~2048px), así que es barato.
     */
    private fun estirarContraste(pixeles: IntArray) {
        if (pixeles.isEmpty()) return
        val histR = IntArray(256); val histG = IntArray(256); val histB = IntArray(256)
        var validos = 0
        for (p in pixeles) {
            if ((p ushr 24) and 0xFF == 0) continue // ignorar transparentes
            histR[(p ushr 16) and 0xFF]++
            histG[(p ushr 8) and 0xFF]++
            histB[p and 0xFF]++
            validos++
        }
        if (validos == 0) return

        fun percentil(hist: IntArray, frac: Double): Int {
            val objetivo = (validos * frac).toInt()
            var acum = 0
            for (v in 0..255) { acum += hist[v]; if (acum >= objetivo) return v }
            return 255
        }

        val loR = percentil(histR, 0.02); val hiR = percentil(histR, 0.98)
        val loG = percentil(histG, 0.02); val hiG = percentil(histG, 0.98)
        val loB = percentil(histB, 0.02); val hiB = percentil(histB, 0.98)

        // Tabla de mapeo [lo,hi] -> [0,255] por canal; si el canal es plano se deja igual.
        fun tabla(lo: Int, hi: Int): IntArray {
            val t = IntArray(256)
            if (hi <= lo) { for (v in 0..255) t[v] = v; return t }
            val rango = (hi - lo).toDouble()
            for (v in 0..255) t[v] = (((v - lo) / rango) * 255.0).toInt().coerceIn(0, 255)
            return t
        }
        val tR = tabla(loR, hiR); val tG = tabla(loG, hiG); val tB = tabla(loB, hiB)

        for (i in pixeles.indices) {
            val p = pixeles[i]
            val a = (p ushr 24) and 0xFF
            if (a == 0) continue
            val r = tR[(p ushr 16) and 0xFF]
            val g = tG[(p ushr 8) and 0xFF]
            val b = tB[p and 0xFF]
            pixeles[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }
    }

    // ── IFD / tags ────────────────────────────────────────────────────────────

    private fun typeSize(type: Int): Int = when (type) {
        1, 2, 6, 7 -> 1
        3, 8       -> 2
        4, 9, 11   -> 4
        5, 10, 12  -> 8
        else       -> 1
    }

    private fun parseIfd(buf: ByteBuffer, offset: Long): Map<Int, Tag> {
        val map = mutableMapOf<Int, Tag>()
        var pos = offset.toInt()
        val numEntries = buf.getShort(pos).toInt() and 0xFFFF
        pos += 2
        repeat(numEntries) {
            val tag   = buf.getShort(pos).toInt() and 0xFFFF
            val type  = buf.getShort(pos + 2).toInt() and 0xFFFF
            val count = buf.getInt(pos + 4).toLong() and 0xFFFFFFFFL
            val sz    = typeSize(type).toLong() * count
            val dataOffset = if (sz <= 4L) (pos + 8).toLong() else (buf.getInt(pos + 8).toLong() and 0xFFFFFFFFL)
            require(dataOffset + sz <= buf.limit() && count <= 16_777_216) { "Etiqueta TIFF inválida" }
            map[tag] = Tag(type, count, dataOffset)
            pos += 12
        }
        return map
    }

    private fun readLongArray(buf: ByteBuffer, tag: Tag): LongArray {
        val arr = LongArray(tag.count.toInt())
        var off = tag.dataOffset.toInt()
        for (i in arr.indices) {
            arr[i] = when (tag.type) {
                1, 6, 7 -> (buf.get(off).toLong() and 0xFF)
                3       -> (buf.getShort(off).toLong() and 0xFFFF)
                4       -> (buf.getInt(off).toLong() and 0xFFFFFFFFL)
                else    -> 0L
            }
            off += typeSize(tag.type)
        }
        return arr
    }

    private fun readDoubleArray(buf: ByteBuffer, tag: Tag): DoubleArray {
        val arr = DoubleArray(tag.count.toInt())
        var off = tag.dataOffset.toInt()
        for (i in arr.indices) { arr[i] = buf.getDouble(off); off += 8 }
        return arr
    }

    // ── Georreferenciación ───────────────────────────────────────────────────

    private fun parseGeoKeys(ifd: Map<Int, Tag>, buf: ByteBuffer): Map<Int, Int> {
        val dirTag = ifd[34735] ?: return emptyMap()
        val raw = readLongArray(buf, dirTag)
        if (raw.size < 4) return emptyMap()
        val numKeys = raw[3].toInt()
        val result = mutableMapOf<Int, Int>()
        for (i in 0 until numKeys) {
            val base = 4 + i * 4
            if (base + 3 >= raw.size) break
            val keyId       = raw[base].toInt()
            val tiffTagLoc  = raw[base + 1].toInt()
            val valueOffset = raw[base + 3].toInt()
            if (tiffTagLoc == 0) result[keyId] = valueOffset
        }
        return result
    }

    private fun extraerGeoreferencia(ifd: Map<Int, Tag>, buf: ByteBuffer, width: Int, height: Int): List<Pair<Double,Double>> {
        val keys = parseGeoKeys(ifd, buf)
        val proj = keys[3072]
        val shift = if (keys[1025] == 2) -0.5 else 0.0
        val m = ifd[34264]?.let { readDoubleArray(buf, it) }
        val scale = ifd[33550]?.let { readDoubleArray(buf,it) }
        val tie = ifd[33922]?.let { readDoubleArray(buf,it) }
        fun corner(col: Double, row: Double): Pair<Double,Double> {
            val i = col + shift
            val j = row + shift
            val (x,y) = when {
                m != null -> (m[0]*i + m[1]*j + m[3]) to (m[4]*i + m[5]*j + m[7])
                scale != null && tie != null -> (tie[3] + (i-tie[0])*scale[0]) to (tie[4] - (j-tie[1])*scale[1])
                else -> error("El TIFF no tiene georreferenciación incrustada.")
            }
            val ll = when {
                proj == 3857 -> webMercatorInverso(x,y)
                proj != null && esUtmWgs84(proj) -> inversaTransversaMercator(x,y,utmParams(proj))
                proj != null && proj in MAGNA_ZONES -> inversaTransversaMercator(x,y,MAGNA_ZONES.getValue(proj))
                proj == null && keys[1024] != 1 && (keys[1024] == 2 || keys[2048] in listOf(4326,4686)) -> x to y
                else -> error("Sistema de coordenadas no soportado (EPSG:$proj)")
            }
            require(ll.first in -180.0..180.0 && ll.second in -90.0..90.0) { "GeoTIFF fuera de rango" }
            return ll
        }
        val w = width.toDouble()
        val h = height.toDouble()
        return listOf(corner(0.0,0.0), corner(w,0.0), corner(w,h), corner(0.0,h))
    }

    private fun esUtmWgs84(epsg: Int) = epsg in 32601..32660 || epsg in 32701..32760

    private fun utmParams(epsg: Int): TmParams {
        val sur  = epsg in 32701..32760
        val zone = if (sur) epsg - 32700 else epsg - 32600
        val lon0 = -183.0 + 6.0 * zone
        return TmParams(WGS84_A, WGS84_F, 0.0, lon0, 0.9996, 500_000.0, if (sur) 10_000_000.0 else 0.0)
    }

    private fun webMercatorInverso(x: Double, y: Double): Pair<Double, Double> {
        val r = 6378137.0
        val lon = Math.toDegrees(x / r)
        val lat = Math.toDegrees(2 * atan(exp(y / r)) - Math.PI / 2)
        return lon to lat
    }

    /** Fórmula estándar de Snyder para Mercator Transversa inversa (UTM y MAGNA-SIRGAS). */
    private fun inversaTransversaMercator(x: Double, y: Double, p: TmParams): Pair<Double, Double> {
        val a = p.a
        val f = p.f
        val e2 = f * (2 - f)
        val e1 = (1 - sqrt(1 - e2)) / (1 + sqrt(1 - e2))
        val ePrime2 = e2 / (1 - e2)
        val lat0 = Math.toRadians(p.lat0Deg)
        val lon0 = Math.toRadians(p.lon0Deg)

        fun arcoMeridiano(lat: Double) = a * (
            (1 - e2 / 4 - 3 * e2 * e2 / 64 - 5 * e2 * e2 * e2 / 256) * lat -
            (3 * e2 / 8 + 3 * e2 * e2 / 32 + 45 * e2 * e2 * e2 / 1024) * sin(2 * lat) +
            (15 * e2 * e2 / 256 + 45 * e2 * e2 * e2 / 1024) * sin(4 * lat) -
            (35 * e2 * e2 * e2 / 3072) * sin(6 * lat)
        )

        val m0 = arcoMeridiano(lat0)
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

    // ── Decodificación de píxeles ────────────────────────────────────────────

    /**
     * Decodifica el TIFF directamente a una resolución reducida (máximo ~2048px de lado),
     * SIN pasar nunca por un buffer del tamaño completo de la imagen: las tiras/tiles que no
     * contienen ningún píxel de la rejilla de muestreo se saltan por completo (no se leen ni
     * se descomprimen). Esto es lo que permite importar rásteres de cientos de MB sin OOM.
     */
    private fun decodificarPixelesMuestreado(
        buf: ByteBuffer, ifd: Map<Int, Tag>, width: Int, height: Int,
        onProgress: (Int) -> Unit = {}
    ): Triple<IntArray, Int, Int> {
        val bitsPerSample = readLongArray(buf, ifd[258] ?: throw GeoTiffUnsupportedException("TIFF sin BitsPerSample"))
        val bits = bitsPerSample.first()
        require(bits in listOf(8L,16L) && bitsPerSample.all { it == bits } &&
            ifd[339]?.let { readLongArray(buf,it).all { n -> n == 1L } } != false) { "Se requieren canales de 8 o 16 bits sin signo" }
        val bytes = bits.toInt()/8
        val predictor = ifd[317]?.let { readLongArray(buf,it)[0] } ?: 1L
        require(predictor in 1L..2L) { "Predictor TIFF no soportado" }
        val samplesPerPixel = ifd[277]?.let { readLongArray(buf, it)[0] } ?: 1L
        if (samplesPerPixel !in 1L..64L) {
            throw GeoTiffUnsupportedException("Formato de color TIFF no soportado ($samplesPerPixel canales)")
        }
        val planarConfig = ifd[284]?.let { readLongArray(buf, it)[0] } ?: 1L
        if (planarConfig != 1L) {
            throw GeoTiffUnsupportedException("Configuración planar de TIFF no soportada")
        }
        val compression = ifd[259]?.let { readLongArray(buf, it)[0] } ?: 1L
        val photometric = ifd[262]?.let { readLongArray(buf, it)[0] } ?: 1L
        val channels = samplesPerPixel.toInt()
        val spp = channels * bytes
        val alpha = ifd[338]?.let { readLongArray(buf,it).first() in 1L..2L } == true
        require(photometric in 0L..2L) { "Modelo de color TIFF no soportado" }

        val maxDim = 2048
        val factor = maxOf(1, (maxOf(width, height) + maxDim - 1) / maxDim)
        val outW = (width + factor - 1) / factor
        val outH = (height + factor - 1) / factor
        val salida = IntArray(outW * outH)

        fun descomprimir(raw: ByteArray, stride: Int, rows: Int): ByteArray {
            require(stride.toLong()*rows in 1..67108864L) { "Bloque TIFF demasiado grande. Utiliza mosaicos." }
            val expected = stride*rows
            val data = when (compression) {
                1L -> raw
                32773L -> packBitsDecode(raw,expected)
                5L -> lzwDecode(raw,expected)
                8L,32946L -> deflateDecode(raw,expected)
                else -> error("Compresión TIFF no soportada ($compression)")
            }
            require(data.size >= expected) { "Bloque TIFF incompleto" }
            if (predictor == 2L) {
                val b = ByteBuffer.wrap(data).order(buf.order())
                repeat(rows) { row ->
                    for (k in row*stride+spp until (row+1)*stride step bytes) {
                        if (bytes == 1) data[k] = (data[k]+data[k-spp]).toByte()
                        else b.putShort(k,(b.getShort(k)+b.getShort(k-spp)).toShort())
                    }
                }
            }
            return data
        }

        val high = if (bytes == 2 && buf.order() == ByteOrder.LITTLE_ENDIAN) 1 else 0
        fun colorDe(datos: ByteArray, off: Int): Int {
            fun value(channel: Int) = datos[off+channel*bytes+high].toInt() and 255
            val gray = channels < 3
            val r = if (photometric == 0L) 255-value(0) else value(0)
            val g = if (gray) r else value(1)
            val b = if (gray) r else value(2)
            val a = if (alpha && (channels == 2 || channels == 4)) value(channels-1) else 255
            return (a shl 24) or (r shl 16) or (g shl 8) or b
        }

        /** Primera coordenada >= inicio que cae en la rejilla de muestreo (múltiplo de [factor]). */
        fun primeraMuestraDesde(inicio: Int) = ((inicio + factor - 1) / factor) * factor

        val tileWidthTag = ifd[322]
        if (tileWidthTag != null) {
            val tileWidth  = readLongArray(buf, tileWidthTag)[0].toInt()
            val tileLength = readLongArray(buf, ifd[323]!!)[0].toInt()
            val tileOffsets = readLongArray(buf, ifd[324]!!)
            val tileByteCounts = readLongArray(buf, ifd[325]!!)
            val tilesAcross = (width + tileWidth - 1) / tileWidth
            val tilesDown   = (height + tileLength - 1) / tileLength
            val stride = tileWidth * spp
            require(tileWidth in 1..DIM_MAXIMA && tileLength in 1..DIM_MAXIMA)

            var progAnt = -1
            for (ty in 0 until tilesDown) {
                val prog = (ty * 100) / tilesDown
                if (prog != progAnt) { onProgress(prog); progAnt = prog }
                val y0 = ty * tileLength
                val filas = min(tileLength, height - y0)
                val primeraFila = primeraMuestraDesde(y0)
                if (primeraFila >= y0 + filas) continue // ninguna fila de este tile-row se muestrea

                for (tx in 0 until tilesAcross) {
                    val x0 = tx * tileWidth
                    val cols = min(tileWidth, width - x0)
                    val primeraCol = primeraMuestraDesde(x0)
                    if (primeraCol >= x0 + cols) continue // se salta el tile completo

                    val idx = ty * tilesAcross + tx
                    require(idx < tileOffsets.size && idx < tileByteCounts.size) { "Mosaico TIFF incompleto" }
                    val off = tileOffsets[idx].toInt()
                    val len = tileByteCounts[idx].toInt()
                    require(len in 1..67108864 && off in 0..buf.limit()-len) { "Bloque TIFF inválido" }
                    val raw = ByteArray(len)
                    buf.position(off); buf.get(raw)
                    val decodificado = descomprimir(raw, stride, tileLength)

                    var yAbs = primeraFila
                    while (yAbs < y0 + filas) {
                        val oy = yAbs / factor
                        if (oy < outH) {
                            val filaOff = (yAbs - y0) * stride
                            var xAbs = primeraCol
                            while (xAbs < x0 + cols) {
                                val srcOff = filaOff + (xAbs - x0) * spp
                                val ox = xAbs / factor
                                if (ox < outW && srcOff + spp <= decodificado.size) {
                                    salida[oy * outW + ox] = colorDe(decodificado, srcOff)
                                }
                                xAbs += factor
                            }
                        }
                        yAbs += factor
                    }
                }
            }
        } else {
            val rowsPerStrip = ifd[278]?.let { readLongArray(buf, it)[0].coerceAtMost(height.toLong()).toInt() } ?: height
            val stripOffsets = readLongArray(buf, ifd[273] ?: throw GeoTiffUnsupportedException("TIFF sin StripOffsets"))
            val stripByteCounts = readLongArray(buf, ifd[279] ?: throw GeoTiffUnsupportedException("TIFF sin StripByteCounts"))
            val stride = width * spp

            var progAnt = -1
            for (s in stripOffsets.indices) {
                val prog = (s * 100) / stripOffsets.size
                if (prog != progAnt) { onProgress(prog); progAnt = prog }
                val y0 = s * rowsPerStrip
                if (y0 >= height) break
                val filas = min(rowsPerStrip, height - y0)
                val primeraFila = primeraMuestraDesde(y0)
                if (primeraFila >= y0 + filas) continue // se salta la tira completa

                val off = stripOffsets[s].toInt()
                val len = stripByteCounts[s].toInt()
                require(len in 1..67108864 && off in 0..buf.limit()-len) { "Bloque TIFF inválido" }
                val raw = ByteArray(len)
                buf.position(off); buf.get(raw)
                val decodificado = descomprimir(raw, stride, filas)

                var yAbs = primeraFila
                while (yAbs < y0 + filas) {
                    val oy = yAbs / factor
                    if (oy < outH) {
                        val filaOff = (yAbs - y0) * stride
                        var xAbs = 0
                        while (xAbs < width) {
                            val srcOff = filaOff + xAbs * spp
                            val ox = xAbs / factor
                            if (ox < outW && srcOff + spp <= decodificado.size) {
                                salida[oy * outW + ox] = colorDe(decodificado, srcOff)
                            }
                            xAbs += factor
                        }
                    }
                    yAbs += factor
                }
            }
        }

        return Triple(salida, outW, outH)
    }

    // ── Descompresores ───────────────────────────────────────────────────────

    private fun packBitsDecode(data: ByteArray, esperado: Int): ByteArray {
        val out = ByteArrayOutputStream(esperado)
        var i = 0
        while (i < data.size) {
            require(out.size() <= esperado)
            val n = data[i].toInt(); i++
            when {
                n in 0..127 -> {
                    val count = (n + 1).coerceAtMost(data.size - i)
                    out.write(data, i, count)
                    i += count
                }
                n in -127..-1 -> {
                    if (i < data.size) {
                        val b = data[i]; i++
                        repeat(-n + 1) { out.write(b.toInt()) }
                    }
                }
                else -> Unit // n == -128: sin operación
            }
        }
        return out.toByteArray()
    }

    private fun deflateDecode(data: ByteArray, esperado: Int): ByteArray {
        val inflater = Inflater()
        inflater.setInput(data)
        val out = ByteArrayOutputStream(esperado)
        val buffer = ByteArray(8192)
        while (!inflater.finished()) {
            val n = inflater.inflate(buffer)
            if (n == 0) {
                if (inflater.needsInput() || inflater.needsDictionary()) break
            } else {
                require(out.size()+n <= esperado)
                out.write(buffer, 0, n)
            }
        }
        inflater.end()
        return out.toByteArray()
    }

    private const val LZW_CLEAR = 256
    private const val LZW_EOI   = 257

    private fun lzwDecode(data: ByteArray, esperado: Int): ByteArray {
        val out = ByteArrayOutputStream(esperado)
        var bitPos = 0

        fun leerBits(n: Int): Int {
            var result = 0
            for (i in 0 until n) {
                val bytePos = bitPos / 8
                if (bytePos >= data.size) return LZW_EOI
                val bit = (data[bytePos].toInt() shr (7 - (bitPos % 8))) and 1
                result = (result shl 1) or bit
                bitPos++
            }
            return result
        }

        var codeSize = 9
        var dictionary = ArrayList<ByteArray>(4096)
        fun reiniciarDiccionario() {
            dictionary = ArrayList(4096)
            for (i in 0..255) dictionary.add(byteArrayOf(i.toByte()))
            dictionary.add(ByteArray(0)) // 256 CLEAR
            dictionary.add(ByteArray(0)) // 257 EOI
            codeSize = 9
        }
        reiniciarDiccionario()

        var previo: ByteArray? = null
        while (true) {
            val code = leerBits(codeSize)
            if (code == LZW_EOI) break
            if (code == LZW_CLEAR) { reiniciarDiccionario(); previo = null; continue }

            val entrada: ByteArray = when {
                code < dictionary.size -> dictionary[code]
                code == dictionary.size && previo != null -> previo + previo[0]
                else -> throw GeoTiffUnsupportedException("Secuencia LZW inválida")
            }
            require(out.size()+entrada.size <= esperado)
            out.write(entrada)
            if (previo != null && dictionary.size < 4096) dictionary.add(previo + entrada[0])
            previo = entrada

            // TIFF LZW usa "early change": el ancho sube un código antes que en LZW/GIF
            // estándar, es decir cuando el diccionario llega a 2^n-1 (511, 1023, 2047) y no
            // a 2^n. Umbrales verificados contra streams reales de libtiff (round-trip
            // completo cruzando todos los saltos de ancho y reinicios de diccionario).
            codeSize = when {
                dictionary.size >= 2047 -> 12
                dictionary.size >= 1023 -> 11
                dictionary.size >= 511  -> 10
                else -> 9
            }
        }
        return out.toByteArray()
    }
}
