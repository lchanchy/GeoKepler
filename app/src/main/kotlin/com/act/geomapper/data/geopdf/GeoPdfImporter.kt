package com.act.geomapper.data.geopdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.*
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext


class GeoPdfImporter(private val context: Context) {
    suspend fun maps(uri: Uri): List<PdfMap> = withContext(Dispatchers.IO) {
        PDFBoxResourceLoader.init(context.applicationContext)
        val memory = MemoryUsageSetting.setupMixed(16L*1024*1024).setTempDir(context.cacheDir)
        requireNotNull(context.contentResolver.openInputStream(uri)).use { input ->
            PDDocument.load(input, memory).use { doc ->
                buildList {
                    doc.pages.forEachIndexed { index, page ->
                        val viewports = page.cosObject.getDictionaryObject("VP") as? COSArray ?: return@forEachIndexed
                        val box = page.cropBox
                        for (i in 0 until viewports.size()) {
                            val vp = viewports.getObject(i) as? COSDictionary ?: continue
                            val measure = vp.getDictionaryObject("Measure") as? COSDictionary ?: continue
                            val gpts = measure.numbers("GPTS") ?: continue
                            val lpts = measure.numbers("LPTS") ?: continue
                            val rect = vp.numbers("BBox") ?: continue
                            if (page.rotation % 360 != 0) continue
                            val map = PdfRegistration.map(index, i, doubleArrayOf(box.lowerLeftX.toDouble(),box.lowerLeftY.toDouble(),
                                box.upperRightX.toDouble(),box.upperRightY.toDouble()),rect,lpts,gpts)
                            if (map != null) add(map)
                        }
                    }
                }.also { require(it.isNotEmpty()) { "Sin marcos GeoPDF compatibles. Se requieren VP, BBox y cuatro esquinas LPTS/GPTS en grados." } }
            }
        }
    }

    private fun COSDictionary.numbers(key: String): DoubleArray? {
        val array = getDictionaryObject(key) as? COSArray ?: return null
        return DoubleArray(array.size()) { (array.getObject(it) as COSNumber).doubleValue() }
    }

    suspend fun render(uri: Uri, map: PdfMap): GeoPdfData = withContext(Dispatchers.IO) {
        val name = resolverNombre(uri)
        val pfd = requireNotNull(context.contentResolver.openFileDescriptor(uri, "r"))
        PdfRenderer(pfd).use { renderer ->
            renderer.openPage(map.page).use { page ->
                val (x,y,w,h) = map.crop
                val scale = minOf(2048f/(w*page.width), 2048f/(h*page.height), 6f)
                val width = (w*page.width*scale).toInt().coerceAtLeast(1)
                val height = (h*page.height*scale).toInt().coerceAtLeast(1)
                val bitmap = Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.WHITE)
                val transform = Matrix().apply {
                    setScale(width/(page.width*w),height/(page.height*h))
                    postTranslate(-x*width/w,-y*height/h)
                }
                page.render(bitmap,null,transform,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                GeoPdfData("$name · ${map.label}", bitmap, map.corners)
            }
        }
    }

    private fun resolverNombre(uri: Uri): String {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (cursor.moveToFirst() && idx >= 0) cursor.getString(idx)?.let { return it }
        }
        return uri.lastPathSegment ?: "GeoPDF"
    }
}
