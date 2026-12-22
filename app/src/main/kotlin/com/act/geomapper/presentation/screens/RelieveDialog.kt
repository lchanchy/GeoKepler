package com.act.geomapper.presentation.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.act.geomapper.data.geometry.Relieve
import com.act.geomapper.data.geometry.Relieve.Companion.N
import com.act.geomapper.data.geometry.Zona
import java.io.File
import kotlinx.coroutines.*
import kotlin.math.*

@Composable
fun RelieveDialog(lat:Double, lon:Double, salir:()->Unit) {
    val ctx = LocalContext.current
    val dir = remember { File(ctx.filesDir,"relieves") }
    val scope = rememberCoroutineScope()
    var zona by remember { mutableStateOf<Zona?>(null) }
    var cargando by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var lista by remember { mutableStateOf(false) }
    var guardar by remember { mutableStateOf(false) }
    var borrado by remember { mutableStateOf<File?>(null) }
    var version by remember { mutableIntStateOf(0) }
    var escala by remember { mutableFloatStateOf(1f) }
    var giro by remember { mutableFloatStateOf(0f) }
    var inclinacion by remember { mutableFloatStateOf(48f) }
    var exageracion by remember { mutableFloatStateOf(1f) }
    fun reiniciar() { escala=1f; giro=0f; inclinacion=48f; exageracion=1f }
    fun cargar(archivo: File?=null, zoom:Int=12) {
        if (cargando) return
        cargando=true
        error=""
        scope.launch {
            try {
                zona=withContext(Dispatchers.IO) {
                    if (archivo!=null) Relieve.abrir(archivo)
                    else Zona("Centro del mapa",lat,lon,Relieve.cargar(ctx.cacheDir,lat,lon,zoom))
                }
                reiniciar()
                lista=false
            } catch(e:CancellationException) { throw e }
            catch(e:Exception) {
                error=if (archivo==null) "No se pudo cargar el relieve. Comprueba internet o abre una zona guardada." else "Archivo de relieve ilegible."
                lista=false
            } finally { cargando=false }
        }
    }
    val z=zona
    val color=Color(0xFFBFEAD3)
    Dialog(onDismissRequest=salir,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Column(Modifier.fillMaxSize().background(Color(0xFF102330)).systemBarsPadding().padding(12.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text(z?.nombre ?: "Relieve 3D",color=Color.White,modifier=Modifier.weight(1f),maxLines=1)
                TextButton(onClick={ lista=true },enabled=!cargando) { Text("Sin conexión",color=color) }
                TextButton(onClick=salir) { Text("Cerrar",color=Color.White) }
            }
            if (z!=null) Text("%.5f, %.5f  ·  %.2f km por lado  ·  paso %.0f m".format(
                z.lat,z.lon,z.relieve.paso*(N-1)/1000,z.relieve.paso),color=Color.White,fontSize=12.sp)
            Box(Modifier.fillMaxWidth().weight(1f).background(Color(0xFF203D4D)),contentAlignment=Alignment.Center) {
                if (z!=null) {
                    val malla=remember(z,exageracion) { Malla(z.relieve,exageracion) }
                    Canvas(Modifier.fillMaxSize().pointerInput(z) {
                        detectTransformGestures { _,pan,zoom,rot ->
                            giro=(giro+rot+pan.x*180/size.width)%360
                            inclinacion=(inclinacion+pan.y*100/size.height).coerceIn(0f,82f)
                            escala=(escala*zoom).coerceIn(0.45f,6f)
                        }
                    }) {
                        malla.dibujar(drawContext.canvas.nativeCanvas,size.width,size.height,giro,inclinacion,escala)
                    }
                    Text("Norte %.0f°  ·  Inclinación %.0f°  ·  Altura ×%.0f".format((giro+360)%360,inclinacion,exageracion),
                        modifier=Modifier.align(Alignment.TopStart).background(Color(0x99000000)).padding(5.dp),color=Color.White,fontSize=11.sp)
                    Text("Elevación %.0f–%.0f m   ·   Centro %.0f m".format(z.relieve.minimo,z.relieve.maximo,z.relieve.centro),
                        modifier=Modifier.align(Alignment.BottomCenter).background(Color(0x99000000)).padding(5.dp),color=Color.White,fontSize=12.sp)
                } else if(!cargando) {
                    Text("Elige la cobertura alrededor del centro del mapa. Se descargarán datos de elevación.\n\nPara trabajar sin internet, abre Sin conexión.",color=Color.White,modifier=Modifier.padding(20.dp))
                }
                if (cargando) CircularProgressIndicator(color=color)
            }
            if(error.isNotEmpty()) Text(error,color=Color(0xFFFFCB9D))
            if(z!=null) {
                Text("Arrastra para girar e inclinar. Pellizca para acercar.",color=Color.White,fontSize=12.sp)
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                    TextButton(onClick={ reiniciar() }) { Text("Restablecer",color=color) }
                    TextButton(onClick={ exageracion=when(exageracion){1f->2f;2f->4f;else->1f} }) { Text("Altura ×${exageracion.toInt()}",color=color) }
                    TextButton(onClick={ guardar=true },enabled=!cargando) { Text("Guardar zona",color=color) }
                }
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly) {
                for (nivel in listOf(13,12,11)) {
                    val ancho = 40075.016686*cos(Math.toRadians(lat))/(2 shl nivel)
                    OutlinedButton(onClick={ cargar(zoom=nivel) },enabled=!cargando) {
                        Text("%.1f km".format(ancho),color=Color.White)
                    }
                }
            }
            Text("Cobertura en el centro del mapa · Relieve orientativo",color=color,fontSize=11.sp)
            Text("Mapzen Terrain Tiles · AWS · USGS / SRTM / GMTED2010",color=Color.LightGray,fontSize=10.sp)
        }
    }
    if(guardar && z!=null) {
        var nombre by remember { mutableStateOf(if(z.nombre=="Centro del mapa") "" else z.nombre) }
        AlertDialog(onDismissRequest={guardar=false},title={Text("Guardar relieve sin conexión")},
            text={ OutlinedTextField(nombre,{ nombre=it.take(60) },singleLine=true,label={Text("Nombre de la zona")}) },
            confirmButton={TextButton(enabled=nombre.isNotBlank(),onClick={
                guardar=false
                cargando=true
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { z.relieve.guardar(dir,nombre.trim(),z.lat,z.lon) }
                        zona=z.copy(nombre=nombre.trim())
                        version++
                        lista=true
                    } catch(e:Exception) { error="No se pudo guardar la zona" }
                    finally { cargando=false }
                }
            }) { Text("Guardar") }},dismissButton={TextButton(onClick={guardar=false}) { Text("Cancelar") }})
    }
    if(lista) {
        val archivos=remember(version) { dir.listFiles()?.filter { it.extension=="dem" }?.sortedByDescending { it.lastModified() }.orEmpty() }
        AlertDialog(onDismissRequest={lista=false},title={ Text("Relieves sin conexión") },text={
            if(archivos.isEmpty()) Text("Carga el relieve con internet y pulsa Guardar zona.")
            else LazyColumn {
                items(archivos,key={it.name}) { f ->
                    val datos = remember(f) { runCatching { java.io.DataInputStream(f.inputStream().buffered()).use {
                        val nombre=it.readUTF()
                        "$nombre\n%.4f, %.4f · %.1f km".format(it.readDouble(),it.readDouble(),it.readFloat()*(N-1)/1000)
                    }}.getOrDefault("Datos dañados") }
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        TextButton(onClick={ cargar(f) },modifier=Modifier.weight(1f)) { Text(datos) }
                        TextButton(onClick={ borrado=f }) { Text("Borrar") }
                    }
                }
            }
        },confirmButton={TextButton(onClick={lista=false}) { Text("Volver") }})
    }
    borrado?.let { f ->
        AlertDialog(onDismissRequest={borrado=null},title={Text("¿Eliminar la copia sin conexión?")},
            confirmButton={TextButton(onClick={ if(f.delete()) version++; borrado=null }) {Text("Eliminar")}},
            dismissButton={TextButton(onClick={borrado=null}) {Text("Cancelar")}})
    }
}

// Malla métrica con sombreado de laderas y proyección ortográfica.
private class Malla(val r:Relieve,val factor:Float) {
    private val coords=FloatArray(2*N*N)
    private val textura=android.graphics.Bitmap.createBitmap(N,N,android.graphics.Bitmap.Config.ARGB_8888)
    private val pintura=android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
    private val medio=(r.maximo+r.minimo)/2
    init {
        val paleta=intArrayOf(0xFF215F58.toInt(),0xFF649453.toInt(),0xFFBBB36E.toInt(),0xFF9B7654.toInt(),0xFFF0E9DA.toInt())
        val colores=IntArray(N*N) { i ->
            val x=i%N
            val y=i/N
            fun h(a:Int,b:Int)=r.alturas[b.coerceIn(0,N-1)*N+a.coerceIn(0,N-1)]
            val dx=(h(x+1,y)-h(x-1,y))*factor/(2*r.paso)
            val dy=(h(x,y+1)-h(x,y-1))*factor/(2*r.paso)
            val luz=0.38f+0.86f*max(0f,(0.54f*dx+0.54f*dy+0.65f)/sqrt(dx*dx+dy*dy+1))
            val valor=(4*(r.alturas[i]-r.minimo)/max(25f,r.maximo-r.minimo)).coerceIn(0f,4f)
            val k=min(3,valor.toInt())
            val t=valor-k
            fun canal(bit:Int)=(((paleta[k] shr bit and 255)*(1-t)+(paleta[k+1] shr bit and 255)*t)*luz).toInt().coerceIn(0,255)
            android.graphics.Color.rgb(canal(16),canal(8),canal(0))
        }
        textura.setPixels(colores,0,N,0,0,N,N)
    }

    fun dibujar(c:android.graphics.Canvas,w:Float,h:Float,giro:Float,inclinacion:Float,zoom:Float) {
        val a=Math.toRadians(giro.toDouble())
        val b=Math.toRadians(inclinacion.toDouble())
        val ca=cos(a).toFloat()
        val sa=sin(a).toFloat()
        val cb=cos(b).toFloat()
        val sb=sin(b).toFloat()
        val escala=zoom*min(w,h)*0.78f/(N-1)
        for(i in r.alturas.indices) {
            val x=i%N-N/2
            val y=i/N-N/2
            val z=(r.alturas[i]-medio)*factor/r.paso
            coords[2*i]=w/2+(ca*x-sa*y)*escala
            coords[2*i+1]=h/2+((sa*x+ca*y)*cb-z*sb)*escala
        }
        c.drawBitmapMesh(textura,N-1,N-1,coords,0,null,0,pintura)
        val centro=N*N/2*2
        pintura.color=android.graphics.Color.WHITE
        c.drawCircle(coords[centro],coords[centro+1],5f,pintura)
    }
}
