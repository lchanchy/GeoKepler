package com.act.geomapper.data.geopdf

import android.graphics.Bitmap

data class GeoPdfData(
    val nombre : String,
    val bitmap : Bitmap,
    // Longitud y latitud en orden de imagen: superior izquierda, derecha, inferior derecha, izquierda.
    val corners: List<Pair<Double,Double>>,
    val visible: Boolean = true
) {
    val norte = corners.maxOf { it.second }
    val sur = corners.minOf { it.second }
    val este = corners.maxOf { it.first }
    val oeste = corners.minOf { it.first }
}
