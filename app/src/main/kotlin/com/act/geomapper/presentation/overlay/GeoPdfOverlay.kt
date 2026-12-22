package com.act.geomapper.presentation.overlay

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Point
import android.graphics.Matrix
import com.act.geomapper.data.geopdf.GeoPdfData
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Overlay

class GeoPdfOverlay(private val data: GeoPdfData) : Overlay() {

    private val paint = Paint().apply { alpha = 210; isFilterBitmap = true }
    private val matrix = Matrix()
    private val point = Point()
    private val dst = FloatArray(8)
    private val src = with(data.bitmap) {
        floatArrayOf(0f,0f,width.toFloat(),0f,width.toFloat(),height.toFloat(),0f,height.toFloat())
    }
    override fun draw(canvas: Canvas, mapView: MapView, shadow: Boolean) {
        if (shadow) return
        data.corners.forEachIndexed { i, (lon,lat) ->
            mapView.projection.toPixels(GeoPoint(lat,lon), point)
            dst[i*2] = point.x.toFloat()
            dst[i*2+1] = point.y.toFloat()
        }
        if (matrix.setPolyToPoly(src,0,dst,0,4)) canvas.drawBitmap(data.bitmap,matrix,paint)
    }
}
