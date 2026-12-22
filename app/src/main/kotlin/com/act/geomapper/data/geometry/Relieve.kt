package com.act.geomapper.data.geometry

import android.graphics.BitmapFactory
import java.io.File
import java.net.URL
import kotlin.math.*
import kotlinx.coroutines.*

class Relieve(val alturas: FloatArray, val paso: Float) {
    val minimo = alturas.min()
    val maximo = alturas.max()
    val centro = alturas[alturas.size/2]

    fun guardar(dir: File, nombre: String, lat: Double, lon: Double): File {
        dir.mkdirs()
        val temporal = File.createTempFile("zona", ".tmp", dir)
        try {
            java.io.DataOutputStream(temporal.outputStream().buffered()).use { out ->
                out.writeUTF(nombre)
                out.writeDouble(lat)
                out.writeDouble(lon)
                out.writeFloat(paso)
                alturas.forEach(out::writeFloat)
            }
            val destino = File(dir, temporal.nameWithoutExtension+".dem")
            check(temporal.renameTo(destino))
            return destino
        } finally { temporal.delete() }
    }

    companion object {
        fun abrir(f: File) = java.io.DataInputStream(f.inputStream().buffered()).use {
            val nombre = it.readUTF()
            val lat = it.readDouble()
            val lon = it.readDouble()
            val paso = it.readFloat()
            Zona(nombre,lat,lon,Relieve(FloatArray(N*N) { _ -> it.readFloat() },paso))
        }

        const val N = 129
        fun altura(rgb: Int) = ((rgb shr 16 and 255)*256 + (rgb shr 8 and 255) - 32768) +
            (rgb and 255)/256f

        suspend fun cargar(cache: File, lat: Double, lon: Double, zoom: Int): Relieve = coroutineScope {
            require(abs(lat)<85) { "Fuera de cobertura del modelo" }
            val mundo = 256 shl zoom
            val rad = Math.toRadians(lat)
            val paso = (40075016.686*cos(rad)/mundo).toFloat()
            val x0 = floor((lon+180)/360*mundo).toInt()-N/2
            val y0 = floor((1-asinh(tan(rad))/PI)*mundo/2).toInt()-N/2
            val datos = FloatArray(N*N)
            val tareas = mutableListOf<Deferred<Unit>>()
            for (tx in Math.floorDiv(x0,256)..Math.floorDiv(x0+N-1,256))
                for (ty in y0/256..(y0+N-1)/256) tareas += async(Dispatchers.IO) {
                    val x = Math.floorMod(tx,1 shl zoom)
                    val archivo = File(cache,"dem-$zoom-$x-$ty.png")
                    val bmp = (if (archivo.exists()) BitmapFactory.decodeFile(archivo.path) else null) ?: run {
                        val url = URL("https://s3.amazonaws.com/elevation-tiles-prod/terrarium/$zoom/$x/$ty.png")
                        val bytes = url.openConnection().apply {
                            connectTimeout=10000
                            readTimeout=15000
                        }.getInputStream().use { it.readBytes() }
                        val imagen = requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size))
                        require(imagen.width==256 && imagen.height==256)
                        runCatching { archivo.writeBytes(bytes) }
                        imagen
                    }
                    try {
                        for (j in 0 until N) for (i in 0 until N) {
                            val u = x0+i-tx*256
                            val v = y0+j-ty*256
                            if (u in 0..255 && v in 0..255) datos[j*N+i]=altura(bmp.getPixel(u,v))
                        }
                    } finally { bmp.recycle() }
                }
            tareas.awaitAll()
            Relieve(datos,paso)
        }
    }
}

data class Zona(val nombre:String,val lat:Double,val lon:Double,val relieve:Relieve)
