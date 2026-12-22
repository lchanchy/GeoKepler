package com.act.geomapper.data.gnss

class NmeaParser {

    // Estado acumulado — se actualiza con GST/GSA/RMC, se emite con GGA
    private var gstTs = -10000L
    private var gsaTs = -10000L
    private var errLat = 0.0
    private var errLon = 0.0
    private var errAlt = 0.0
    private var pdop   = 99f
    private var hdop   = 99f
    private var vdop   = 99f
    private var speed  = 0f
    private var course = 0f

    /**
     * Parsea una línea NMEA. Retorna GnssFix solo cuando procesa GGA con fix válido.
     * Las demás sentencias (GST, GSA, RMC) acumulan datos para el próximo GGA.
     * Soporta talker IDs GP (GPS) y GN (multi-constelación).
     */
    var esGga = false
        private set

    fun parsear(linea: String): GnssFix? {
        esGga = false
        val trim = linea.trim()
        if (!trim.startsWith('$')) return null
        if (!validarChecksum(trim)) return null
        val datos = trim.substringBefore('*').split(',')
        if (datos.isEmpty()) return null
        return when {
            datos[0].endsWith("GGA") -> { esGga = true; parseGGA(datos)?.copy(gga = trim) }
            datos[0].endsWith("GST") -> { parseGST(datos); null }
            datos[0].endsWith("GSA") -> { parseGSA(datos); null }
            datos[0].endsWith("RMC") -> { parseRMC(datos); null }
            else                     -> null
        }
    }

    private fun validarChecksum(linea: String): Boolean {
        val inicio = linea.indexOf('$').takeIf { it >= 0 } ?: return false
        val fin    = linea.indexOf('*', inicio).takeIf { it >= 0 } ?: return false
        if (fin + 2 >= linea.length) return false
        val esperado = linea.substring(fin + 1, fin + 3).toIntOrNull(16) ?: return false
        var xor = 0
        for (i in inicio + 1 until fin) xor = xor xor linea[i].code
        return xor == esperado
    }

    // $GP/GNGGA,hhmmss.ss,Lat,N,Lon,E,Calidad,NSat,HDOP,Alt,M,...
    private fun parseGGA(p: List<String>): GnssFix? {
        if (p.size < 10) return null
        val calidad = p.getOrNull(6)?.toIntOrNull() ?: return null
        if (calidad !in 1..5) return null
        val lat  = parseLat(p.getOrNull(2) ?: "", p.getOrNull(3) ?: "") ?: return null
        val lon  = parseLon(p.getOrNull(4) ?: "", p.getOrNull(5) ?: "") ?: return null
        val sats = p.getOrNull(7)?.toIntOrNull() ?: 0
        val h    = p.getOrNull(8)?.toFloatOrNull() ?: hdop
        val alt  = p.getOrNull(9)?.toDoubleOrNull() ?: 0.0
        if (!alt.isFinite() || !h.isFinite()) return null
        hdop = h
        val ahora = android.os.SystemClock.elapsedRealtime()
        val gst = ahora - gstTs <= 2000
        val gsa = ahora - gsaTs <= 3000
        return GnssFix(
            edadCorreccion = p.getOrNull(13)?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 },
            separacionGeoidal = p.getOrNull(11)?.toDoubleOrNull()?.takeIf { it.isFinite() && p.getOrNull(12) == "M" },
            tieneAltura = p[9].toDoubleOrNull() != null && p.getOrNull(10) == "M",
            latitud     = lat,
            longitud    = lon,
            altitud     = alt,
            hdop        = if (gsa || p[8].toFloatOrNull()!=null) h else 99f,
            vdop        = if (gsa) vdop else 99f,
            pdop        = if (gsa) pdop else 99f,
            satelites   = sats,
            calidad     = calidad,
            errorLatM   = if (gst) errLat else 0.0,
            errorLonM   = if (gst) errLon else 0.0,
            errorAltM   = if (gst) errAlt else 0.0,
            velocidadMs = speed,
            rumbo       = course
        )
    }

    // $GP/GNGST,UTC,RMS,SemiMaj,SemiMin,Orient,SigLat,SigLon,SigAlt
    private fun parseGST(p: List<String>) {
        gstTs = android.os.SystemClock.elapsedRealtime()
        errLat = p.getOrNull(6)?.toDoubleOrNull() ?.takeIf { it.isFinite() && it > 0 } ?: 0.0
        errLon = p.getOrNull(7)?.toDoubleOrNull() ?.takeIf { it.isFinite() && it > 0 } ?: 0.0
        errAlt = p.getOrNull(8)?.toDoubleOrNull() ?.takeIf { it.isFinite() && it > 0 } ?: 0.0
    }

    // $GP/GNGSA,A,FixType,PRN...,PDOP,HDOP,VDOP
    private fun parseGSA(p: List<String>) {
        gsaTs = android.os.SystemClock.elapsedRealtime()
        pdop = p.getOrNull(15)?.toFloatOrNull() ?: 99f
        hdop = p.getOrNull(16)?.toFloatOrNull() ?: hdop
        vdop = p.getOrNull(17)?.substringBefore('*')?.toFloatOrNull() ?: 99f
    }

    // $GP/GNRMC,UTC,A,Lat,N,Lon,E,SpeedKn,Course,Date,...
    private fun parseRMC(p: List<String>) {
        if (p.getOrNull(2) != "A") return  // V = void
        val kts = p.getOrNull(7)?.toFloatOrNull() ?: return
        speed  = kts * 0.514444f  // nudos → m/s
        course = p.getOrNull(8)?.toFloatOrNull() ?: course
    }

    // ddmm.mmmm → grados decimales
    private fun parseLat(value: String, ns: String): Double? {
        if (value.length < 4 || ns !in listOf("N","S")) return null
        val deg = value.substring(0, 2).toDoubleOrNull() ?: return null
        val min = value.substring(2).toDoubleOrNull() ?: return null
        if (!(min >= 0 && min < 60 && deg >= 0)) return null
        val dec = deg + min / 60.0
        if (dec > 90) return null
        return if (ns.equals("S", ignoreCase = true)) -dec else dec
    }

    // dddmm.mmmm → grados decimales
    private fun parseLon(value: String, ew: String): Double? {
        if (value.length < 5 || ew !in listOf("E","W")) return null
        val deg = value.substring(0, 3).toDoubleOrNull() ?: return null
        val min = value.substring(3).toDoubleOrNull() ?: return null
        if (!(min >= 0 && min < 60 && deg >= 0)) return null
        val dec = deg + min / 60.0
        if (dec > 180) return null
        return if (ew.equals("W", ignoreCase = true)) -dec else dec
    }
}
