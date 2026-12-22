package com.act.geomapper.data.geopdf

data class PdfMap(val page: Int, val label: String, val crop: FloatArray, val corners: List<Pair<Double,Double>>)

object PdfRegistration {
    fun map(page: Int, frame: Int, box: DoubleArray, rect: DoubleArray, local: DoubleArray, geo: DoubleArray): PdfMap? {
        if (rect.size != 4 || local.size != 8 || geo.size != 8) return null
        val w = box[2]-box[0]
        val h = box[3]-box[1]
        if (w <= 0 || h <= 0 || rect[0] >= rect[2] || rect[1] >= rect[3]) return null
        val xs = local.filterIndexed { i,_ -> i%2 == 0 }
        val ys = local.filterIndexed { i,_ -> i%2 == 1 }
        if (xs.min() >= xs.max() || ys.min() >= ys.max()) return null
        val corners = listOf(xs.min() to ys.max(),xs.max() to ys.max(),xs.max() to ys.min(),xs.min() to ys.min()).map { (x,y) ->
            val i = (0..3).singleOrNull { kotlin.math.abs(xs[it]-x)<1e-5 && kotlin.math.abs(ys[it]-y)<1e-5 } ?: return null
            val lat = geo[2*i]
            val lon = geo[2*i+1]
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
            lon to lat
        }
        if (corners.distinct().size != 4) return null
        fun x(u: Double) = (rect[0]+u*(rect[2]-rect[0])-box[0])/w
        fun y(v: Double) = (box[3]-rect[1]-v*(rect[3]-rect[1]))/h
        val crop = floatArrayOf(x(xs.min()).toFloat(),y(ys.max()).toFloat(),
            (x(xs.max())-x(xs.min())).toFloat(),(y(ys.min())-y(ys.max())).toFloat())
        if (crop.any { !it.isFinite() || it < -0.001 } || crop[0]+crop[2]>1.001 || crop[1]+crop[3]>1.001) return null
        return PdfMap(page, "Página ${page+1} · mapa ${frame+1}", crop, corners)
    }
}
