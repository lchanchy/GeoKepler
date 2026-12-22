package com.act.geomapper.presentation.screens

import androidx.compose.foundation.background

import android.content.Context
import android.graphics.Color as AColor
import android.graphics.Paint as APaint
import android.view.MotionEvent
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.act.geomapper.data.settings.AppSettings
import com.act.geomapper.data.settings.toDisplayArea
import com.act.geomapper.data.settings.toDisplayDistance
import com.act.geomapper.domain.models.PuntoGps
import com.act.geomapper.presentation.components.*
import com.act.geomapper.presentation.components.toTileSource
import com.act.geomapper.presentation.viewmodels.MapUiState
import com.act.geomapper.presentation.viewmodels.MapViewModel
import com.act.geomapper.presentation.viewmodels.ModoCaptura
import com.act.geomapper.ui.theme.GlassBox
import org.osmdroid.config.Configuration
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.events.MapListener
import org.osmdroid.events.ScrollEvent
import org.osmdroid.events.ZoomEvent
import org.osmdroid.views.overlay.gestures.RotationGestureOverlay
import org.locationtech.jts.io.WKTReader
import com.act.geomapper.data.settings.CoordFormat
import com.act.geomapper.data.settings.formatCoord
import com.act.geomapper.data.geopdf.GeoPdfData
import com.act.geomapper.data.gnss.GnssFix
import com.act.geomapper.presentation.overlay.DirectionOverlay
import com.act.geomapper.presentation.overlay.GeoPdfOverlay
import com.act.geomapper.presentation.overlay.VertexEditOverlay
import com.act.geomapper.presentation.overlay.crearPuntoDot
import com.act.geomapper.ui.theme.rememberWindowInfo
import android.media.AudioManager
import com.act.geomapper.data.geometry.*
import com.act.geomapper.data.gnss.avisoReplanteo
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import android.media.ToneGenerator
import androidx.compose.foundation.layout.navigationBarsPadding
import kotlinx.coroutines.launch

@Composable
fun MapScreen(
    viewModel       : MapViewModel,
    settings        : AppSettings                 = AppSettings(),
    basemapActual   : Basemap                     = Basemap.OSM,
    predios         : List<com.act.geomapper.domain.models.Predio> = emptyList(),
    ocultos         : Set<Long>                   = emptySet(),
    redrawVersion   : Int                         = 0,
    rasters: List<GeoPdfData> = emptyList(),
    gnssFixMerged   : GnssFix?                    = null,
    externoSeleccionado: Boolean = false,
    onGuardarEdicion        : (Long, org.locationtech.jts.geom.Geometry) -> Unit = { _, _ -> },
    descargasOffline        : List<com.act.geomapper.data.offline.DescargaOffline> = emptyList(),
    dibujandoAreaDescarga   : Boolean                                            = false,
    onCancelarAreaDescarga  : () -> Unit                                         = {},
    onDescargaCompletada    : (com.act.geomapper.data.offline.DescargaOffline) -> Unit = {},
    modifier                : Modifier                                           = Modifier
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val epsg = settings.topografia.epsg
    val proyeccion = remember(epsg) { com.act.geomapper.data.settings.Proyeccion(epsg) }
    val origenNavegacion = if (externoSeleccionado) gnssFixMerged?.let {
        PuntoGps(it.latitud, it.longitud, it.altitud, timestamp = it.timestamp)
    } else uiState.estadoGps.puntoActual
    val azimut  = rememberAzimut()
    val win     = rememberWindowInfo()
    val s       = com.act.geomapper.ui.theme.LocalStrings.current

    var progresoDescarga      by remember { mutableStateOf(-1) }
    var descargaBbox          by remember { mutableStateOf<org.osmdroid.util.BoundingBox?>(null) }
    var mostrarDialogoDescarga by remember { mutableStateOf(false) }
    val mainHandler = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    val scope       = rememberCoroutineScope()

    // Rastrea los TilesOverlay de descargas offline para poder eliminarlos al actualizar
    val offlineTileData = remember {
        mutableListOf<Pair<org.osmdroid.tileprovider.MapTileProviderBase,
                          org.osmdroid.views.overlay.TilesOverlay>>()
    }

    // Vértices del polígono que el usuario dibuja para definir el área de descarga
    val verticesDescarga = remember { androidx.compose.runtime.snapshots.SnapshotStateList<GeoPoint>() }
    // Ref mutable para leer el estado desde dentro del overlay (que se crea una sola vez)
    val dibujandoRef = androidx.compose.runtime.rememberUpdatedState(dibujandoAreaDescarga)

    LaunchedEffect(Unit) {
        Configuration.getInstance().apply {
            userAgentValue = context.packageName
            load(context, context.getSharedPreferences("osmdroid", Context.MODE_PRIVATE))
        }
        viewModel.iniciarGps()
    }

    LaunchedEffect(azimut) { viewModel.actualizarAzimut(azimut) }

    // Coordenadas del centro del mapa (la diana) — se actualizan en tiempo real al mover
    var centroDiana by remember { mutableStateOf(GeoPoint(4.6097, -74.0817)) }

    // Centrar en ubicación actual la primera vez que llega un fix GPS
    var centradoInicial by remember { mutableStateOf(false) }
    LaunchedEffect(origenNavegacion) {
        if (!centradoInicial && origenNavegacion != null) {
            centradoInicial = true
            viewModel.centrarEnUbicacion()
        }
    }

    val mapView = remember {
        val initState = viewModel.uiState.value
        MapView(context).apply {
            setTileSource(org.osmdroid.tileprovider.tilesource.TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            zoomController.setVisibility(org.osmdroid.views.CustomZoomButtonsController.Visibility.NEVER)
            controller.setZoom(initState.lastMapZoom)
            controller.setCenter(GeoPoint(initState.lastMapLat, initState.lastMapLon))
            overlays.add(RotationGestureOverlay(this).also { it.isEnabled = true })
            overlays.add(object : org.osmdroid.views.overlay.Overlay() {
                override fun onSingleTapConfirmed(e: MotionEvent, mv: MapView): Boolean {
                    val centro = mv.mapCenter as GeoPoint
                    if (dibujandoRef.value) {
                        // Modo dibujo: agregar vértice al polígono de descarga
                        verticesDescarga.add(centro)
                    } else {
                        // Modo normal: capturar entidad
                        viewModel.capturarPuntoManual(PuntoGps(centro.latitude, centro.longitude))
                    }
                    return true
                }
            })
        }
    }

    // Limpiar vértices y estado al salir del modo dibujo
    LaunchedEffect(dibujandoAreaDescarga) {
        if (!dibujandoAreaDescarga) {
            verticesDescarga.clear()
            mostrarDialogoDescarga = false
            progresoDescarga       = -1
            mapView.overlays.removeAll { it is Polyline && it.title == TAG_DESCARGA_BORRADOR }
            mapView.overlays.removeAll { it is Marker  && it.id   == TAG_DESCARGA_BORRADOR }
            mapView.invalidate()
        }
    }

    // Dibujar polígono de área en progreso — igual que dibujarBorrador en modo POLIGONO
    LaunchedEffect(verticesDescarga.size) {
        mapView.overlays.removeAll { it is Polyline && it.title == TAG_DESCARGA_BORRADOR }
        mapView.overlays.removeAll { it is Marker  && it.id   == TAG_DESCARGA_BORRADOR }
        val pts = verticesDescarga.toList()
        if (pts.size >= 2) {
            Polyline(mapView).apply {
                title                    = TAG_DESCARGA_BORRADOR
                infoWindow               = null
                setPoints(if (pts.size >= 3) pts + pts.first() else pts)
                outlinePaint.color       = AColor.WHITE
                outlinePaint.strokeWidth = 3f
                outlinePaint.pathEffect  = android.graphics.DashPathEffect(floatArrayOf(12f, 6f), 0f)
                mapView.overlays.add(this)
            }
        }
        pts.forEach { gp ->
            Marker(mapView).apply {
                id         = TAG_DESCARGA_BORRADOR
                position   = gp
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                icon       = crearPuntoDot(mapView.context)
                infoWindow = null
                mapView.overlays.add(this)
            }
        }
        mapView.invalidate()
    }

    LaunchedEffect(basemapActual) {
        mapView.setTileSource(basemapActual.toTileSource())
        mapView.invalidate()
    }

    LaunchedEffect(rasters) {
        mapView.overlays.removeAll { it is GeoPdfOverlay }
        rasters.asReversed().filter { it.visible }.forEach { mapView.overlays.add(0, GeoPdfOverlay(it)) }
        mapView.invalidate()
    }

    // Al importar un ráster (GeoPDF / GeoTIFF), centrar y ajustar el zoom a su extensión
    // para que sea visible aunque esté lejos de la vista actual. Clave: geoPdfData (no la
    // visibilidad) — solo se dispara cuando llega un ráster nuevo, no al mostrar/ocultar.
    LaunchedEffect(rasters.lastOrNull()?.bitmap) {
        rasters.lastOrNull()?.let { d ->
            runCatching {
                val bbox = org.osmdroid.util.BoundingBox(d.norte, d.este, d.sur, d.oeste)
                mapView.zoomToBoundingBox(bbox, true, 48)
            }.onFailure {
                mapView.controller.animateTo(GeoPoint((d.norte + d.sur) / 2, (d.este + d.oeste) / 2))
            }
        }
    }

    LaunchedEffect(descargasOffline) {
        // Eliminar overlays de teselas anteriores
        offlineTileData.forEach { (provider, overlay) ->
            mapView.overlays.remove(overlay)
            provider.detach()
        }
        offlineTileData.clear()
        mapView.overlays.removeAll { it is Polyline && it.title?.startsWith("offline_bbox_") == true }

        descargasOffline.filter { it.visible }.forEach { d ->
            runCatching {
                val tileSource = basemapDesdeEtiqueta(d.basemapEtiqueta).toTileSource()
                val provider   = org.osmdroid.tileprovider.MapTileProviderBasic(context, tileSource)
                val dBbox      = org.osmdroid.util.BoundingBox(d.norte, d.este, d.sur, d.oeste)
                val tilesOverlay = BboxTilesOverlay(provider, context, dBbox)
                mapView.overlays.add(0, tilesOverlay)
                offlineTileData.add(provider to tilesOverlay)
            }
            runCatching {
                Polyline(mapView).apply {
                    title = "offline_bbox_${d.id}"
                    infoWindow = null
                    setPoints(listOf(
                        GeoPoint(d.norte, d.oeste),
                        GeoPoint(d.norte, d.este),
                        GeoPoint(d.sur,   d.este),
                        GeoPoint(d.sur,   d.oeste),
                        GeoPoint(d.norte, d.oeste)
                    ))
                    outlinePaint.color       = AColor.argb(230, 255, 255, 255)
                    outlinePaint.strokeWidth = 3f
                    outlinePaint.pathEffect  = android.graphics.DashPathEffect(floatArrayOf(14f, 7f), 0f)
                    mapView.overlays.add(this)
                }
            }
        }
        mapView.invalidate()
    }

    // Listener del mapa: actualiza coordenadas de la diana en tiempo real
    // Colocado DESPUÉS de mapView y centroDiana para evitar "Unresolved reference"
    DisposableEffect(mapView) {
        val listener = object : MapListener {
            override fun onScroll(event: ScrollEvent): Boolean {
                centroDiana = mapView.mapCenter as GeoPoint
                return false
            }
            override fun onZoom(event: ZoomEvent): Boolean {
                centroDiana = mapView.mapCenter as GeoPoint
                return false
            }
        }
        mapView.addMapListener(listener)
        onDispose {
            mapView.removeMapListener(listener)
            // Guardar posición para restaurarla si MapScreen se recrea (ej. al volver de Parcelación)
            val c = mapView.mapCenter as GeoPoint
            viewModel.guardarPosicion(c.latitude, c.longitude, mapView.zoomLevelDouble)
        }
    }

    // Centrar en GPS al pedirlo
    LaunchedEffect(uiState.centrarEnGps) {
        if (uiState.centrarEnGps) {
            (uiState.centroSolicitado ?: origenNavegacion)?.let {
                mapView.controller.animateTo(GeoPoint(it.latitud, it.longitud))
            }
            viewModel.centradoConsumido()
        }
    }

    // P4 FIX: overlays de borrador (captura en curso) — no toca entidadesWkt
    LaunchedEffect(uiState.puntosCapturados, uiState.modoCaptura) {
        dibujarBorrador(mapView, uiState)
    }


    // redrawVersion es un Int (primitivo, siempre estable para Compose). Cada vez que
    // predios cambia en MapaApp se incrementa, garantizando que este LaunchedEffect se
    // reinicia sin depender de si Compose decide recomponer MapScreen o no.
    LaunchedEffect(redrawVersion, predios.firstOrNull()?.proyectoId, ocultos,
                   settings.rellenoPoligonos, settings.areaUnit, settings.distanceUnit) {
        val pares = predios.filter { it.id !in ocultos }.flatMap { p ->
            p.partesMapa().mapIndexed { index, parte -> p.takeIf { index == 0 } to parte }
        }
        dibujarEntidadesGuardadas(mapView, pares, settings.rellenoPoligonos, settings.areaUnit, settings.distanceUnit)
        // Las entidades usan add(0,...) y empujan el TilesOverlay a índices altos (encima).
        // Lo reposicionamos al fondo (índice 0) para que quede debajo de las entidades.
        mapView.overlays.filterIsInstance<org.osmdroid.views.overlay.TilesOverlay>().forEach { to ->
            mapView.overlays.remove(to)
            mapView.overlays.add(0, to)
        }
    }

    // ── Overlay de edición de vértices ───────────────────────────────────────
    val vertexOverlay = remember { VertexEditOverlay() }
    val factory = remember { org.locationtech.jts.geom.GeometryFactory(org.locationtech.jts.geom.PrecisionModel(), 4326) }

    LaunchedEffect(uiState.editingPredio) {
        val predio = uiState.editingPredio
        if (predio == null) {
            limpiarPreviewEdicion(mapView)
            vertexOverlay.limpiar(mapView)
        } else {
            val coords = predio.geometry.coordinates
                .map { org.osmdroid.util.GeoPoint(it.y, it.x) }
            // Activar con callback de preview en tiempo real
            vertexOverlay.activar(mapView, coords) {
                dibujarPreviewEdicion(mapView, vertexOverlay.obtenerVertices(),
                    predio.geometry.geometryType)
            }
            val centroid = predio.geometry.centroid.coordinate
            mapView.controller.animateTo(org.osmdroid.util.GeoPoint(centroid.y, centroid.x))
        }
    }

    // Posición de alta precisión: GNSS externo RTK si conectado, GPS interno si no


    // Overlay de navegación: línea recta posición→destino, usa RTK si disponible


    // DirectionOverlay: punto azul con flecha de heading
    var verRelieve by remember { mutableStateOf(false) }
    if (verRelieve) RelieveDialog(mapView.mapCenter.latitude, mapView.mapCenter.longitude) { verRelieve=false }
    val limiteGps = settings.celular.limite
    val estabilidad = remember(externoSeleccionado, limiteGps) { com.act.geomapper.data.gps.EstabilidadGps() }
    val circulo = remember(mapView) {
        Polygon(mapView).apply {
            infoWindow = null
            outlinePaint.strokeWidth = 2f
            outlinePaint.color = AColor.rgb(45,155,255)
            fillPaint.color = AColor.argb(45,45,155,255)
        }
    }
    var estadoCelular by remember { mutableStateOf("") }
    var verRadio by remember { mutableStateOf(true) }
    val lectura = uiState.estadoGps.puntoActual.takeUnless { externoSeleccionado }
    LaunchedEffect(lectura,limiteGps,externoSeleccionado) {
        estadoCelular = ""
        if (lectura != null) {
            val vigencia = 3000L - (System.currentTimeMillis()-lectura.timestamp)
            if (vigencia in 1..3000 && lectura.precision.isFinite() && lectura.precision > 0) {
                estadoCelular = estabilidad.evaluar(lectura,limiteGps)
                kotlinx.coroutines.delay(vigencia)
                estadoCelular = ""
            }
        }
    }
    DisposableEffect(lectura,estadoCelular,verRadio) {
        if (lectura != null && estadoCelular.isNotEmpty() && verRadio) {
            circulo.points = Polygon.pointsAsCircle(GeoPoint(lectura.latitud,lectura.longitud),lectura.precision.toDouble())
            mapView.overlays.add(circulo)
            mapView.invalidate()
        }
        onDispose { mapView.overlays.remove(circulo); mapView.invalidate() }
    }
    val dirOverlay = remember { DirectionOverlay() }
    LaunchedEffect(Unit) {
        if (!mapView.overlays.contains(dirOverlay))
            mapView.overlays.add(dirOverlay)
    }
    // Actualizar posición y azimut — usa posición RTK cuando está disponible
    LaunchedEffect(origenNavegacion, azimut) {
        if (origenNavegacion == null) { dirOverlay.geoPoint = null; mapView.invalidate() }
        origenNavegacion?.let {
            dirOverlay.geoPoint  = org.osmdroid.util.GeoPoint(it.latitud, it.longitud)
            dirOverlay.azimutDeg = azimut
            mapView.invalidate()
        }
    }


    // Zoom a la extensión de entidades recién importadas (shapefile, GeoJSON, KML…)
    LaunchedEffect(uiState.zoomBounds) {
        uiState.zoomBounds?.let { b ->
            runCatching {
                mapView.zoomToBoundingBox(
                    org.osmdroid.util.BoundingBox(b.norte, b.este, b.sur, b.oeste), true, 64
                )
            }
            viewModel.zoomBoundsConsumido()
        }
    }

    Box(modifier = modifier.fillMaxSize()) {

        AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())

        // ── Crosshair full-screen (siempre visible) ───────────────────────
        Crosshair(modifier = Modifier.fillMaxSize())

        // ── Brújula — debajo del header, superior derecha ────────────────
        // statusBarsPadding + offset fijo relativo al header → funciona en todos los tamaños
        NorthArrow(
            azimut   = azimut,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .statusBarsPadding()
                .padding(top = win.northArrowPad, end = 10.dp)
        )

        if (!dibujandoAreaDescarga && uiState.editingPredio == null) {
            Column(Modifier.align(Alignment.TopStart).statusBarsPadding()
                .padding(start=10.dp,top=win.northArrowPad),verticalArrangement=Arrangement.spacedBy(5.dp)) {
                Surface(onClick={ verRelieve=true },color=Color(0xEB162B40),shape=RoundedCornerShape(12.dp)) {
                    Text("Relieve 3D",color=Color.White,fontWeight=FontWeight.Bold,
                        modifier=Modifier.padding(horizontal=14.dp,vertical=10.dp),fontSize=13.sp)
                }
                if (!externoSeleccionado && lectura!=null && estadoCelular.isNotEmpty()) {
                    Surface(onClick={ verRadio=!verRadio },color=Color(0xEA102234),shape=RoundedCornerShape(10.dp)) {
                        Column(Modifier.padding(horizontal=10.dp,vertical=6.dp)) {
                            Text(estadoCelular,color=if (estadoCelular.startsWith("Estable")) Color(0xFF8CE6B1)
                                else Color(0xFFFFDA95),fontSize=11.sp)
                            Text(if (verRadio) "Radio %.1f m · Ocultar".format(lectura.precision)
                                else "Mostrar radio GPS",color=Color(0xFFAAD9FF),fontSize=11.sp)
                        }
                    }
                }
            }
        }

        // ── Botón "ir a mi ubicación" ─────────────────────────────────────
        FloatingActionButton(
            onClick        = { viewModel.centrarEnUbicacion() },
            modifier       = Modifier
                .align(Alignment.BottomStart)
                .navigationBarsPadding()
                .padding(start = 16.dp, bottom = win.fabBottomPad)
                .size(win.fabSize),
            containerColor = Color(0xCC0D47A1),
            elevation      = FloatingActionButtonDefaults.elevation(2.dp, 2.dp)
        ) {
            Icon(Icons.Default.MyLocation, s.miUbicacion, tint = Color.White, modifier = Modifier.size(win.iconSize))
        }

        // ── Barra de captura ─────────────────────────────────────────────
        AnimatedVisibility(
            visible  = uiState.modoCaptura != ModoCaptura.NINGUNO,
            enter    = slideInVertically { it } + fadeIn(),
            exit     = slideOutVertically { it } + fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = win.captureBarBot, start = 12.dp, end = 80.dp)
        ) {
            BarraCaptura(
                modo              = uiState.modoCaptura,
                numPuntos         = uiState.puntosCapturados.size,
                onAgregarPuntoGps = viewModel::capturarPuntoGps,
                onUndo            = viewModel::undoUltimoPunto,
                onFinalizar       = viewModel::finalizarCaptura,
                onCancelar        = viewModel::cancelarCaptura
            )
        }

        // ── Coordenadas de la diana ───────────────────────────────────────
        val coordenadasVisibles = uiState.modoCaptura == ModoCaptura.NINGUNO
                               && uiState.editingPredio == null
        if (coordenadasVisibles) {
            GlassBox(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = win.coordBarBot),
                shape = RoundedCornerShape(20.dp)
            ) {
                Row(
                    modifier              = Modifier.padding(horizontal = 14.dp, vertical = 5.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment     = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.GpsFixed, null, tint = Color(0xFF81C784), modifier = Modifier.size(12.dp))
                    if (epsg != 4326) {
                        val xy = runCatching { proyeccion.proyectar(centroDiana.latitude,centroDiana.longitude) }.getOrNull()
                        Text(if(xy == null) "Fuera de zona EPSG $epsg" else
                            "$epsg · E %.3f  N %.3f".format(xy.x,xy.y),color=Color.White,fontSize=12.sp)
                    } else {
                    Text(
                        formatCoord(centroDiana.latitude, settings.coordFormat, isLat = true),
                        color = Color.White, fontSize = win.textMd.sp, fontWeight = FontWeight.Medium
                    )
                    Text("·", color = Color.White.copy(0.4f), fontSize = win.textMd.sp)
                    Text(
                        formatCoord(centroDiana.longitude, settings.coordFormat, isLat = false),
                        color = Color(0xFF90CAF9), fontSize = win.textMd.sp, fontWeight = FontWeight.Medium
                    )
                    }
                }
            }
        }

        // ── Navegación / Replanteo ────────────────────────────────────────────
        predios.firstOrNull { it.id == uiState.replanteoId }?.let { p ->
            val bot = if (uiState.modoCaptura != ModoCaptura.NINGUNO)
                win.captureBarBot + 60.dp else win.coordBarBot + 40.dp
            key(p.id) {
                PanelReplanteo(p,origenNavegacion,mapView,externoSeleccionado,gnssFixMerged,
                    settings,viewModel::detenerNavegacion,Modifier.align(Alignment.BottomCenter)
                        .navigationBarsPadding().padding(bottom=bot))
            }
        }

        // ── Chip de área resultado ────────────────────────────────────────
        AnimatedVisibility(
            visible  = uiState.wktResultado != null && uiState.areaHa > 0,
            enter    = fadeIn() + slideInVertically { it },
            exit     = fadeOut() + slideOutVertically { it },
            modifier = Modifier
                .align(Alignment.BottomStart)
                .navigationBarsPadding()
                .padding(bottom = 56.dp, start = 8.dp)
        ) {
            AreaChip(uiState.areaHa.toDisplayArea(settings.areaUnit), viewModel::limpiarResultado)
        }

        // ── Barra de edición de geometría ─────────────────────────────────
        uiState.editingPredio?.let { predio ->
            BarraEdicion(
                nombreEntidad = predio.nombre.ifBlank { s.sinNombre },
                onGuardar     = {
                    val vertices = vertexOverlay.obtenerVertices()
                    if (vertices.isNotEmpty()) {
                        val geom = reconstruirGeometria(factory, predio.geometry.geometryType, vertices)
                        if (geom != null) onGuardarEdicion(predio.id, geom)
                    }
                    limpiarPreviewEdicion(mapView)
                    viewModel.finalizarEdicion()
                },
                onCancelar    = { limpiarPreviewEdicion(mapView); viewModel.finalizarEdicion() },
                modifier      = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = win.captureBarBot, start = 12.dp, end = 12.dp)
            )
        }

        // ── Snackbar de recuperación de captura ────────────────────────────
        if (uiState.capturaRecuperada > 0) {
            Snackbar(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 100.dp, start = 12.dp, end = 12.dp),
                action = {
                    Row {
                        TextButton(onClick = viewModel::descartarRecuperacion) {
                            Text(s.descartar, color = Color(0xFFEF9A9A))
                        }
                        TextButton(onClick = viewModel::confirmarRecuperacion) {
                            Text(s.continuarBtn, color = Color(0xFF81C784))
                        }
                    }
                },
                containerColor = Color(0xFF1A3A5C)
            ) {
                Text(
                    "📍 ${uiState.capturaRecuperada} puntos de ${uiState.modoCaptura.name.lowercase()} recuperados",
                    fontSize = 12.sp, color = Color.White
                )
            }
        }

        // ── Error ─────────────────────────────────────────────────────────
        uiState.progreso?.let { mensaje ->
            Surface(Modifier.align(Alignment.Center),color=Color(0xEE12202B),shape=RoundedCornerShape(14.dp)) {
                Column(Modifier.padding(14.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                    Text(mensaje,color=Color.White)
                    Text("Mantén el equipo quieto",color=Color.LightGray,fontSize=12.sp)
                    TextButton(onClick=viewModel::cancelarMedicion) { Text("Cancelar medición",color=Color.White) }
                }
            }
        }
        uiState.error?.let { err ->
            Snackbar(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 100.dp, start = 16.dp, end = 80.dp),
                action = { TextButton(onClick = viewModel::limpiarError) { Text(s.ok) } }
            ) { Text(err, fontSize = 13.sp) }
        }

        // ── Panel de dibujo del área de descarga ─────────────────────────
        if (dibujandoAreaDescarga && !mostrarDialogoDescarga) {
            AreaDescargaPanel(
                numVertices = verticesDescarga.size,
                onDeshacer  = { if (verticesDescarga.isNotEmpty()) verticesDescarga.removeAt(verticesDescarga.lastIndex) },
                onCancelar  = {
                    verticesDescarga.clear()
                    onCancelarAreaDescarga()
                },
                onConfirmar = {
                    val pts = verticesDescarga.toList()
                    descargaBbox = org.osmdroid.util.BoundingBox(
                        pts.maxOf { it.latitude },  pts.maxOf { it.longitude },
                        pts.minOf { it.latitude },  pts.minOf { it.longitude }
                    )
                    mostrarDialogoDescarga = true
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = win.coordBarBot + 48.dp, start = 16.dp, end = 16.dp)
            )
        }

        // ── Diálogo de descarga de mapa offline ──────────────────────────
        val bbox = descargaBbox
        if (mostrarDialogoDescarga && bbox != null) {
            com.act.geomapper.presentation.components.DescargaMapaDialog(
                bbox             = bbox,
                basemapEtiqueta  = basemapActual.etiquetaLocalizada(s),
                progresoDescarga = progresoDescarga,
                onDismiss = {
                    if (progresoDescarga !in 0..100) {
                        progresoDescarga = -1
                        mostrarDialogoDescarga = false
                        onCancelarAreaDescarga()
                    }
                },
                onIniciarDescarga = { zoomMaxArg ->
                    progresoDescarga = 0
                    val polygonPts = verticesDescarga.toList()
                    scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                        downloadTilesForPolygon(
                            context    = context,
                            tileSource = basemapActual.toTileSource(),
                            polygonPts = polygonPts,
                            bbox       = bbox,
                            zoomMin    = 14,
                            zoomMax    = zoomMaxArg,
                            onProgress = { pct -> mainHandler.post { progresoDescarga = pct } },
                            onComplete = { total ->
                                mainHandler.post {
                                    progresoDescarga = 101
                                    onDescargaCompletada(
                                        com.act.geomapper.data.offline.DescargaOffline(
                                            id              = System.currentTimeMillis(),
                                            nombre          = "${basemapActual.etiquetaLocalizada(s)} z14–z$zoomMaxArg",
                                            norte           = bbox.latNorth,
                                            sur             = bbox.latSouth,
                                            este            = bbox.lonEast,
                                            oeste           = bbox.lonWest,
                                            zoomMax         = zoomMaxArg,
                                            tiles           = total,
                                            basemapEtiqueta = basemapActual.etiqueta
                                        )
                                    )
                                }
                            },
                            onError = { mainHandler.post { progresoDescarga = -2 } }
                        )
                    }
                }
            )
        }
    }
}

// ── P3: Diana/crosshair ───────────────────────────────────────────────────────

@Composable
private fun Crosshair(modifier: Modifier = Modifier) {
    // Diana negra: círculo externo + 4 brazos + punto central — tamaño 48dp fijo centrado
    Canvas(modifier = modifier) {
        val cx   = size.width  / 2f
        val cy   = size.height / 2f
        val r    = 18.dp.toPx()   // radio del círculo externo
        val arm  = 10.dp.toPx()   // largo de cada brazo
        val s    = 2.dp.toPx()
        val col  = Color(0xDD000000)
        val stroke = Stroke(s)

        // Círculo externo (sin relleno)
        drawCircle(col, r, Offset(cx, cy), style = stroke)

        // 4 brazos saliendo del círculo
        drawLine(col, Offset(cx, cy - r),       Offset(cx, cy - r - arm), s)
        drawLine(col, Offset(cx, cy + r),       Offset(cx, cy + r + arm), s)
        drawLine(col, Offset(cx - r, cy),       Offset(cx - r - arm, cy), s)
        drawLine(col, Offset(cx + r, cy),       Offset(cx + r + arm, cy), s)

        // Punto central
        drawCircle(col, 3.dp.toPx(), Offset(cx, cy))
    }
}

// ── Overlays osmdroid ─────────────────────────────────────────────────────────

private const val TAG_CAPTURA          = "captura"
private const val TAG_BORRADOR         = "borrador"
private const val TAG_GUARDADA         = "guardada"
private const val TAG_AREA_LBL         = "guardada_a"
private const val TAG_NAVEGACION       = "navegacion"
private const val TAG_DESCARGA_BORRADOR = "descarga_borrador"

// P4: solo borra los overlays de BORRADOR, nunca las entidades guardadas
private fun dibujarBorrador(mapView: MapView, state: MapUiState) {
    mapView.overlays.removeAll { it is Marker && (it as Marker).id == TAG_CAPTURA }
    mapView.overlays.removeAll { it is Polyline && it.title == TAG_BORRADOR }
    mapView.overlays.removeAll { it is Polygon  && it.title == TAG_BORRADOR }

    val puntos = state.puntosCapturados
    if (puntos.isEmpty()) { mapView.invalidate(); return }

    // Marcadores profesionales para puntos en curso
    puntos.forEachIndexed { i, p ->
        Marker(mapView).apply {
            id          = TAG_CAPTURA
            position    = GeoPoint(p.latitud, p.longitud)
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            icon        = crearPuntoDot(mapView.context)
            infoWindow  = null
            mapView.overlays.add(this)
        }
    }

    val geos = puntos.map { GeoPoint(it.latitud, it.longitud) }

    when (state.modoCaptura) {
        ModoCaptura.LINEA, ModoCaptura.POLIGONO -> {
            val cerrado = state.modoCaptura == ModoCaptura.POLIGONO && geos.size >= 2
            Polyline(mapView).apply {
                title            = TAG_BORRADOR
                infoWindow       = null
                setPoints(if (cerrado) geos + geos.first() else geos)
                outlinePaint.color       = if (state.modoCaptura == ModoCaptura.POLIGONO)
                    AColor.parseColor("#2E7D32") else AColor.parseColor("#1565C0")
                outlinePaint.strokeWidth = 3f
                outlinePaint.pathEffect  = android.graphics.DashPathEffect(floatArrayOf(12f, 6f), 0f)
                mapView.overlays.add(this)
            }
            if (state.modoCaptura == ModoCaptura.POLIGONO && geos.size >= 3) {
                Polygon(mapView).apply {
                    title                  = TAG_BORRADOR
                    infoWindow             = null
                    points                 = geos + geos.first()
                    fillPaint.color        = AColor.argb(50, 255, 193, 7)
                    outlinePaint.color     = AColor.TRANSPARENT
                    mapView.overlays.add(this)
                }
            }
        }
        else -> Unit
    }
    mapView.invalidate()
}

// Pares (Predio?, wkt) — Predio puede ser null para entidades de sesión sin área
private fun dibujarEntidadesGuardadas(
    mapView      : MapView,
    entidades    : List<Pair<com.act.geomapper.domain.models.Predio?, org.locationtech.jts.geom.Geometry>>,
    conRelleno   : Boolean,
    areaUnit     : com.act.geomapper.data.settings.AreaUnit,
    distanceUnit : com.act.geomapper.data.settings.DistanceUnit = com.act.geomapper.data.settings.DistanceUnit.METERS
) {
    // Snapshot primero para evitar ConcurrentModificationException con osmdroid
    mapView.overlays.toList().forEach { overlay ->
        when {
            overlay is Polyline && overlay.title == TAG_GUARDADA -> mapView.overlays.remove(overlay)
            overlay is Polygon  && overlay.title == TAG_GUARDADA -> mapView.overlays.remove(overlay)
            overlay is Marker   && overlay.id == TAG_GUARDADA    -> mapView.overlays.remove(overlay)
            overlay is Marker   && overlay.id == TAG_AREA_LBL    -> mapView.overlays.remove(overlay)
        }
    }

    // Z-order: polígonos (base) → líneas → puntos (encima).
    // add(0,x) inserta en el fondo; la última pasada queda arriba.
    // Pasada 1: Polígonos (capa inferior)
    entidades.forEach { (predio, geom) ->
        runCatching {
            if (geom !is org.locationtech.jts.geom.Polygon && geom !is org.locationtech.jts.geom.MultiPolygon) return@runCatching
            val centroid = geom.centroid.coordinate
            repeat(geom.numGeometries) { i ->
                val part = geom.getGeometryN(i) as org.locationtech.jts.geom.Polygon
                Polygon(mapView).apply {
                    title                    = TAG_GUARDADA
                    infoWindow               = null
                    points = part.exteriorRing.coordinates.map { GeoPoint(it.y, it.x) }
                    setHoles(List(part.numInteriorRing) { j ->
                        part.getInteriorRingN(j).coordinates.map { GeoPoint(it.y, it.x) }
                    })
                    fillPaint.color          = if (conRelleno) AColor.argb(70, 255, 193, 7) else AColor.TRANSPARENT
                    outlinePaint.color       = AColor.parseColor("#E65100")
                    outlinePaint.strokeWidth = 3f
                    mapView.overlays.add(0, this)
                }
            }
            val areaHa = predio?.area ?: 0.0
            if (areaHa > 0) {
                val textoArea = "%.2f".format(
                    when (areaUnit) {
                        com.act.geomapper.data.settings.AreaUnit.SQUARE_METERS     -> areaHa * 10_000
                        com.act.geomapper.data.settings.AreaUnit.SQUARE_KILOMETERS -> areaHa / 100
                        com.act.geomapper.data.settings.AreaUnit.HECTARES          -> areaHa
                    }
                ) + when (areaUnit) {
                    com.act.geomapper.data.settings.AreaUnit.SQUARE_METERS     -> " m²"
                    com.act.geomapper.data.settings.AreaUnit.SQUARE_KILOMETERS -> " km²"
                    com.act.geomapper.data.settings.AreaUnit.HECTARES          -> " ha"
                }
                MinZoomMarker(mapView, 13.0).apply {
                    id       = TAG_AREA_LBL
                    position = GeoPoint(centroid.y, centroid.x)
                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                    icon     = crearEtiquetaTexto(mapView.context, textoArea)
                    mapView.overlays.add(0, this)
                }
            }
        }
    }

    // Pasada 2: Líneas (capa intermedia)
    entidades.forEach { (predio, geom) ->
        runCatching {
            if (geom.geometryType != "LineString") return@runCatching
            Polyline(mapView).apply {
                title                    = TAG_GUARDADA
                infoWindow               = null
                setPoints(geom.coordinates.map { GeoPoint(it.y, it.x) })
                outlinePaint.color       = AColor.parseColor("#1565C0")
                outlinePaint.strokeWidth = 3f
                mapView.overlays.add(0, this)
            }
            val longM = predio?.perimetro ?: 0.0
            if (longM > 0) {
                val textoLong = "%.2f".format(
                    when (distanceUnit) {
                        com.act.geomapper.data.settings.DistanceUnit.KILOMETERS -> longM / 1000.0
                        else -> longM
                    }
                ) + when (distanceUnit) {
                    com.act.geomapper.data.settings.DistanceUnit.KILOMETERS -> " km"
                    else -> " m"
                }
                val coords = geom.coordinates
                val mid    = coords[coords.size / 2]
                Marker(mapView).apply {
                    id         = TAG_GUARDADA
                    position   = GeoPoint(mid.y, mid.x)
                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                    icon       = crearEtiquetaTexto(mapView.context, textoLong)
                    infoWindow = null
                    mapView.overlays.add(0, this)
                }
            }
        }
    }

    // Pasada 3: Puntos (capa superior)
    entidades.forEach { (_, geom) ->
        runCatching {
            if (geom.geometryType != "Point") return@runCatching
            Marker(mapView).apply {
                id         = TAG_GUARDADA
                position   = GeoPoint(geom.coordinate.y, geom.coordinate.x)
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                icon       = crearPuntoDot(mapView.context, AColor.parseColor("#1A1A1A"), 16)
                infoWindow = null
                mapView.overlays.add(0, this)
            }
        }
    }
    mapView.invalidate()
    mapView.postInvalidate()   // fuerza redibujado aunque el hilo de render esté ocupado
}

/** Etiqueta de área centrada en el polígono — texto blanco sobre fondo oscuro semitransparente */
private fun crearEtiquetaTexto(context: android.content.Context, texto: String): android.graphics.drawable.BitmapDrawable {
    val density = context.resources.displayMetrics.density
    val textPx  = 13f * density          // 13sp en píxeles — legible sin ser intrusivo
    val padH    = 10f * density
    val padV    = 5f  * density

    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        textSize  = textPx
        color     = android.graphics.Color.WHITE
        typeface  = android.graphics.Typeface.DEFAULT_BOLD
        textAlign = android.graphics.Paint.Align.CENTER
    }
    val tw = paint.measureText(texto)
    val w  = (tw + padH * 2).toInt().coerceAtLeast(1)
    val h  = (textPx + padV * 2).toInt().coerceAtLeast(1)

    val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
    val c   = android.graphics.Canvas(bmp)

    // Fondo redondeado oscuro semitransparente
    val bgP = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.argb(160, 20, 20, 20)
    }
    c.drawRoundRect(0f, 0f, w.toFloat(), h.toFloat(), h / 2f, h / 2f, bgP)

    // Texto centrado verticalmente
    val baseline = padV + textPx * 0.85f   // 0.85 = compensar descenders
    c.drawText(texto, w / 2f, baseline, paint)

    return android.graphics.drawable.BitmapDrawable(context.resources, bmp)
}

/** Marker que solo se dibuja cuando el zoom del mapa es ≥ minZoom */
private class MinZoomMarker(mapView: MapView, private val minZoom: Double) : Marker(mapView) {
    init { infoWindow = null }
    override fun draw(c: android.graphics.Canvas, osmv: MapView, shadow: Boolean) {
        if (osmv.zoomLevelDouble >= minZoom) super.draw(c, osmv, shadow)
    }
}

// ── Sub-componentes de UI ─────────────────────────────────────────────────────

@Composable
private fun BarraCaptura(
    modo             : ModoCaptura,
    numPuntos        : Int,
    onAgregarPuntoGps: () -> Unit,
    onUndo           : () -> Unit,
    onFinalizar      : () -> Unit,
    onCancelar       : () -> Unit
) {
    val s      = com.act.geomapper.ui.theme.LocalStrings.current
    val label  = when (modo) {
        ModoCaptura.PUNTO    -> s.puntoGps
        ModoCaptura.LINEA    -> "${s.linea}  ·  $numPuntos pts"
        ModoCaptura.POLIGONO -> "${s.poligono}  ·  $numPuntos pts"
        ModoCaptura.NINGUNO  -> ""
    }
    val ptsMin = if (modo == ModoCaptura.LINEA) 2 else 3

    GlassBox(shape = RoundedCornerShape(20.dp)) {
        Row(
            modifier              = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment     = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            IconButton(onClick = onCancelar, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Default.Close, s.cancelar, tint = Color(0xFFEF5350), modifier = Modifier.size(18.dp))
            }

            Text(label, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))

            if (numPuntos > 0) {
                IconButton(onClick = onUndo, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.Undo, s.deshacer, tint = Color(0xFFFFC107), modifier = Modifier.size(18.dp))
                }
            }

            Button(
                onClick        = onAgregarPuntoGps,
                colors         = ButtonDefaults.buttonColors(containerColor = Color(0xFF0D47A1)),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                modifier       = Modifier.height(34.dp)
            ) {
                Icon(Icons.Default.GpsFixed, null, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text(s.gps, fontSize = 12.sp)
            }

            if (modo != ModoCaptura.PUNTO && numPuntos >= ptsMin) {
                Button(
                    onClick        = onFinalizar,
                    colors         = ButtonDefaults.buttonColors(containerColor = Color(0xFF1B5E20)),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                    modifier       = Modifier.height(34.dp)
                ) {
                    Icon(Icons.Default.Check, null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(s.finalizar, fontSize = 12.sp)
                }
            }
        }
    }
}

// ── Barra de edición de geometría ────────────────────────────────────────────

@Composable
private fun BarraEdicion(
    nombreEntidad: String,
    onGuardar    : () -> Unit,
    onCancelar   : () -> Unit,
    modifier     : Modifier = Modifier
) {
    val s = com.act.geomapper.ui.theme.LocalStrings.current
    GlassBox(shape = RoundedCornerShape(20.dp), modifier = modifier) {
        Row(
            modifier              = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment     = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(Icons.Default.EditLocation, null, tint = Color(0xFFFF9800), modifier = Modifier.size(16.dp))
            Text(
                s.editando.format(nombreEntidad),
                color    = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f)
            )
            // Cancelar
            IconButton(onClick = onCancelar, modifier = Modifier.size(34.dp)) {
                Icon(Icons.Default.Close, s.cancelarEdicion, tint = Color(0xFFEF5350), modifier = Modifier.size(16.dp))
            }
            // Guardar
            Button(
                onClick        = onGuardar,
                colors         = ButtonDefaults.buttonColors(containerColor = Color(0xFF1B5E20)),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                modifier       = Modifier.height(34.dp)
            ) {
                Icon(Icons.Default.Check, null, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text(s.guardar, fontSize = 12.sp)
            }
        }
    }
}

// Reconstruye la geometría JTS a partir de los vértices editados
// ── Preview de edición en tiempo real ────────────────────────────────────────

private const val TAG_EDIT_PREVIEW = "edit_preview"

/** Dibuja la forma actualizada mientras el usuario arrastra vértices. */
private fun dibujarPreviewEdicion(
    mapView : MapView,
    vertices: List<org.osmdroid.util.GeoPoint>,
    tipo    : String
) {
    // Eliminar preview anterior
    mapView.overlays.removeAll { it is org.osmdroid.views.overlay.Polyline && it.title == TAG_EDIT_PREVIEW }
    mapView.overlays.removeAll { it is org.osmdroid.views.overlay.Polygon  && it.title == TAG_EDIT_PREVIEW }

    if (vertices.size < 2) { mapView.invalidate(); return }

    when (tipo) {
        "LineString" -> {
            org.osmdroid.views.overlay.Polyline(mapView).apply {
                title            = TAG_EDIT_PREVIEW
                infoWindow       = null
                setPoints(vertices)
                outlinePaint.color       = android.graphics.Color.parseColor("#FF9800")
                outlinePaint.strokeWidth = 4f
                outlinePaint.pathEffect  = android.graphics.DashPathEffect(floatArrayOf(14f, 7f), 0f)
                mapView.overlays.add(this)
            }
        }
        else -> {   // Polygon
            if (vertices.size >= 3) {
                org.osmdroid.views.overlay.Polygon(mapView).apply {
                    title                    = TAG_EDIT_PREVIEW
                    infoWindow               = null
                    points                   = vertices + vertices.first()
                    fillPaint.color          = android.graphics.Color.argb(45, 255, 152, 0)
                    outlinePaint.color       = android.graphics.Color.parseColor("#FF9800")
                    outlinePaint.strokeWidth = 4f
                    outlinePaint.pathEffect  = android.graphics.DashPathEffect(floatArrayOf(14f, 7f), 0f)
                    mapView.overlays.add(this)
                }
            }
        }
    }
    mapView.invalidate()
}

/** Limpia el preview al cancelar o guardar la edición. */
private fun limpiarPreviewEdicion(mapView: MapView) {
    mapView.overlays.removeAll { it is org.osmdroid.views.overlay.Polyline && it.title == TAG_EDIT_PREVIEW }
    mapView.overlays.removeAll { it is org.osmdroid.views.overlay.Polygon  && it.title == TAG_EDIT_PREVIEW }
    mapView.invalidate()
}

private fun reconstruirGeometria(
    factory : org.locationtech.jts.geom.GeometryFactory,
    tipo    : String,
    vertices: List<org.osmdroid.util.GeoPoint>
): org.locationtech.jts.geom.Geometry? {
    if (vertices.isEmpty()) return null
    return runCatching {
        val coords = vertices.map { org.locationtech.jts.geom.Coordinate(it.longitude, it.latitude) }.toTypedArray()
        when (tipo) {
            "Point"      -> factory.createPoint(coords[0])
            "LineString" -> factory.createLineString(coords)
            else         -> {
                // Polígono: cerrar el anillo si no está cerrado
                val ring = if (coords.first() != coords.last()) coords + coords.first() else coords
                factory.createPolygon(ring)
            }
        }
    }.getOrNull()
}

private fun dibujarNavegacion(mapView: MapView, origen: com.act.geomapper.domain.models.PuntoGps?, destino: com.act.geomapper.domain.models.PuntoGps?) {
    mapView.overlays.removeAll { it is Polyline && it.title == TAG_NAVEGACION }
    mapView.overlays.removeAll { it is Marker && it.id == TAG_NAVEGACION }
    if (destino != null) Marker(mapView).apply {
        id = TAG_NAVEGACION
        position = GeoPoint(destino.latitud,destino.longitud)
        setAnchor(Marker.ANCHOR_CENTER,Marker.ANCHOR_BOTTOM)
        title = "Objetivo"
        mapView.overlays.add(this)
    }
    if (origen == null || destino == null) { mapView.invalidate(); return }

    Polyline(mapView).apply {
        title            = TAG_NAVEGACION
        infoWindow       = null
        setPoints(listOf(
            GeoPoint(origen.latitud,  origen.longitud),
            GeoPoint(destino.latitud, destino.longitud)
        ))
        outlinePaint.color       = AColor.parseColor("#2196F3")
        outlinePaint.strokeWidth = 5f
        outlinePaint.pathEffect  = android.graphics.DashPathEffect(floatArrayOf(24f, 12f), 0f)
        mapView.overlays.add(this)
    }
    mapView.invalidate()
}

@Composable
private fun PanelReplanteo(
    predio: com.act.geomapper.domain.models.Predio, origen: PuntoGps?, mapa: MapView,
    externo: Boolean, fix: GnssFix?, settings: AppSettings, detener: () -> Unit,
    modifier: Modifier
) {
    val partes = remember(predio.geometry) { ejesReplanteo(predio.geometry) }
    if (partes.isEmpty()) return
    var parte by remember(partes) { mutableIntStateOf(0) }
    val eje = partes[parte]
    var vertice by remember(partes) { mutableIntStateOf(0) }
    var manual by remember(partes) { mutableStateOf<Estaca?>(null) }
    var cercano by remember(partes) { mutableStateOf(false) }
    var configurar by remember { mutableStateOf(false) }
    var limite by remember { mutableStateOf<Double?>(null) }
    val tolerancia = limite ?: if (externo) 0.03 else 3.0
    val objetivo = if (cercano) origen?.let { eje.cercana(it) }
        else manual ?: eje.estaca(eje.acumuladas[vertice])
    val g = if (origen != null && objetivo != null) guia(origen,objetivo.punto) else null
    val t = settings.topografia
    val aviso = when {
        origen == null -> if (externo) "Esperando posición externa" else "Sin posición GPS"
        externo -> avisoReplanteo(fix,tolerancia,t)
        t.soloFijo || t.maxH>0 || t.maxV>0 -> "Se requiere GNSS externo"
        tolerancia < 0.1 -> "Se requiere GNSS externo con RTK fijo"
        !origen.precision.isFinite() || origen.precision <= 0f || origen.precision > tolerancia -> "Precisión del teléfono insuficiente"
        else -> null
    }
    val dentro = aviso == null && g != null && g.distancia <= tolerancia
    LaunchedEffect(origen,objetivo) { dibujarNavegacion(mapa,origen,objetivo?.punto) }
    DisposableEffect(mapa) { onDispose { dibujarNavegacion(mapa,null,null) } }
    LaunchedEffect(dentro,eje,vertice,manual,cercano) {
        if (dentro) {
            val tono = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC,100) }.getOrNull()
            try {
                repeat(3) {
                    tono?.startTone(ToneGenerator.TONE_PROP_BEEP,300)
                    kotlinx.coroutines.delay(410)
                }
            } finally { tono?.release() }
        }
    }
    fun mover(paso: Int) {
        manual = null
        cercano = false
        vertice = (vertice + paso + eje.vertices.size) % eje.vertices.size
    }
    val etiqueta = when {
        cercano -> "Pie más próximo"
        manual != null -> "Progresiva"
        eje.vertices.size==1 -> "Punto"
        else -> "V${vertice+1}/${eje.vertices.size}"
    }
    val acento = if (dentro) Color(0xFF86EFAC) else Color(0xFF93C5FD)
    Surface(modifier=modifier.padding(horizontal=12.dp).widthIn(max=370.dp),
        shape=RoundedCornerShape(16.dp),color=Color(0xF212202B),contentColor=Color.White) {
        Column(Modifier.padding(horizontal=12.dp,vertical=6.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text(predio.nombre,modifier=Modifier.weight(1f),maxLines=1,
                    overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis,fontSize=13.sp)
                TextButton(onClick={ configurar=true }) { Text("Objetivo",color=acento) }
                IconButton(onClick=detener) { Icon(Icons.Default.Close,"Terminar replanteo") }
            }
            Text(listOfNotNull(if(partes.size>1) eje.nombre else null,etiqueta,
                if(eje.longitud>0 && objetivo!=null) "PK %.3f m".format(objetivo.progresiva) else null,
                objetivo?.lateral?.takeIf { it!=0.0 }?.let { "%+.3f m".format(it) }).joinToString(" · "),fontSize=12.sp)
            if(g!=null) {
                Text(if (g.distancia < 0.1) "%.1f mm   ·   Az %.2f°".format(g.distancia*1000,g.azimut) else "%.3f m   ·   Az %.2f°".format(g.distancia,g.azimut),color=acento,
                    fontWeight=FontWeight.Bold,fontSize=19.sp)
                Text("N %+.3f m     E %+.3f m".format(g.norte,g.este),fontSize=14.sp)
            }
            Text(aviso ?: ((if(dentro) "¡Objetivo alcanzado!" else "Tolerancia") +
                " %.3f m · ".format(tolerancia) + if(externo) "GNSS" else "GPS teléfono"),
                color=if(aviso!=null) Color(0xFFFFCC80) else acento,fontSize=12.sp)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                if (eje.vertices.size>1) TextButton(onClick={ mover(-1) }) { Text("Anterior",color=Color.White) }
                TextButton(enabled=objetivo!=null,onClick={
                    objetivo?.punto?.let { mapa.controller.animateTo(GeoPoint(it.latitud,it.longitud)) }
                }) { Text("Centrar",color=acento) }
                if (eje.vertices.size>1) TextButton(onClick={ mover(1) }) { Text("Siguiente",color=Color.White) }
            }
        }
    }
    if (configurar) {
        var indice by remember { mutableIntStateOf(parte) }
        val elegido = partes[indice]
        var v by remember(indice) { mutableStateOf(if (indice==parte) (vertice+1).toString() else "1") }
        var pk by remember(indice) { mutableStateOf(if (indice==parte) manual?.progresiva?.toString().orEmpty() else "") }
        var offset by remember(indice) { mutableStateOf(if (indice==parte) manual?.lateral?.toString() ?: "0" else "0") }
        var tol by remember { mutableStateOf(tolerancia.toString()) }
        var seguir by remember(indice) { mutableStateOf(indice==parte && cercano) }
        fun String.numero() = trim().replace(',','.').toDoubleOrNull() ?: Double.NaN
        val num = (v.toIntOrNull() ?: 0)-1
        val valido = tol.numero() in 0.001..1000.0 && (seguir ||
            ((if (pk.isBlank()) num in elegido.vertices.indices else pk.numero() in 0.0..(elegido.longitud+0.0005))
                && offset.numero() in -10000.0..10000.0))
        AlertDialog(onDismissRequest={ configurar=false },title={ Text("Objetivo de replanteo") },
            text={ Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                if (partes.size>1) Row(verticalAlignment=Alignment.CenterVertically) {
                    IconButton(onClick={ indice=(indice+partes.size-1)%partes.size }) { Text("‹") }
                    Text(elegido.nombre,Modifier.weight(1f))
                    IconButton(onClick={ indice=(indice+1)%partes.size }) { Text("›") }
                }
                if (elegido.longitud>0) {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Checkbox(seguir,{ seguir=it })
                        Text("Seguir el punto más cercano")
                    }
                    if (!seguir) {
                        OutlinedTextField(v,{ v=it; pk="" },label={ Text("Vértice (1–${elegido.vertices.size})") },singleLine=true)
                        OutlinedTextField(pk,{ pk=it },label={ Text("Progresiva 0–%.3f m".format(elegido.longitud)) },singleLine=true)
                        Text("La progresiva sustituye al vértice. Se mide desde el inicio de la parte.",fontSize=12.sp)
                        OutlinedTextField(offset,{ offset=it },label={ Text("Desplazamiento lateral (m)") },singleLine=true)
                        Text("Derecha +, izquierda − según el orden de los vértices. En esquinas se usa el tramo saliente.",fontSize=12.sp)
                    }
                }
                OutlinedTextField(tol,{ tol=it },label={ Text("Tolerancia en metros (mín. 0,001)") },singleLine=true)
                Text("Tres pitidos al llegar. Para menos de 10 cm se exige RTK fijo y error horizontal GST dentro de tolerancia.",fontSize=12.sp)
                if(!valido) Text("Revisa los valores y la longitud disponible.")
            } },
            confirmButton={ TextButton(enabled=valido,onClick={
                parte=indice
                vertice=if(num in elegido.vertices.indices) num else 0
                cercano=seguir
                limite=tol.numero()
                manual=if (seguir || (pk.isBlank() && offset.numero()==0.0)) null
                    else elegido.estaca(if(pk.isBlank()) elegido.acumuladas[vertice] else pk.numero(),offset.numero())
                configurar=false
            }) { Text("Aplicar") } },
            dismissButton={ TextButton(onClick={ configurar=false }) { Text("Cancelar") } })
    }
}

@Composable
private fun AreaChip(texto: String, onDismiss: () -> Unit) {
    GlassBox(shape = RoundedCornerShape(12.dp)) {
        Row(
            modifier              = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment     = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(Icons.Default.SquareFoot, null, tint = Color(0xFF81C784), modifier = Modifier.size(14.dp))
            Text(texto, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            IconButton(onClick = onDismiss, modifier = Modifier.size(18.dp)) {
                Icon(Icons.Default.Close, null, tint = Color.White.copy(0.4f), modifier = Modifier.size(10.dp))
            }
        }
    }
}

@Composable
private fun AreaDescargaPanel(
    numVertices : Int,
    onDeshacer  : () -> Unit,
    onCancelar  : () -> Unit,
    onConfirmar : () -> Unit,
    modifier    : Modifier = Modifier
) {
    val s = com.act.geomapper.ui.theme.LocalStrings.current
    GlassBox(shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp), modifier = modifier) {
        Column(
            modifier            = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.CloudDownload, null,
                    tint = Color(0xFF81C784), modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(s.definirAreaDescarga.removeSuffix("…"),
                    color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp,
                    modifier = Modifier.weight(1f))
            }
            Text(
                if (numVertices < 3) s.tocaMapaVertices.format(numVertices)
                else s.poligonoListo.format(numVertices),
                color = Color.White.copy(0.65f), fontSize = 11.sp
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // Deshacer último vértice
                OutlinedButton(
                    onClick = onDeshacer,
                    enabled = numVertices > 0,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(vertical = 6.dp),
                    border = androidx.compose.foundation.BorderStroke(
                        1.dp, if (numVertices > 0) Color.White.copy(0.4f) else Color.White.copy(0.15f))
                ) {
                    Icon(Icons.Default.Undo, null,
                        tint = if (numVertices > 0) Color.White else Color.White.copy(0.3f),
                        modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(s.deshacer, color = if (numVertices > 0) Color.White else Color.White.copy(0.3f),
                        fontSize = 11.sp)
                }
                // Cancelar
                OutlinedButton(
                    onClick = onCancelar,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(vertical = 6.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFEF5350).copy(0.6f))
                ) {
                    Text(s.cancelar, color = Color(0xFFEF5350), fontSize = 11.sp)
                }
                // Confirmar
                Button(
                    onClick  = onConfirmar,
                    enabled  = numVertices >= 3,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(vertical = 6.dp),
                    colors   = ButtonDefaults.buttonColors(
                        containerColor         = Color(0xFF1565C0),
                        disabledContainerColor = Color(0xFF1565C0).copy(0.3f)
                    )
                ) {
                    Icon(Icons.Default.Check, null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(s.confirmar, fontSize = 11.sp)
                }
            }
        }
    }
}

// ── Descarga de teselas filtrada por polígono ─────────────────────────────────

private fun downloadTilesForPolygon(
    context    : android.content.Context,
    tileSource : org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase,
    polygonPts : List<GeoPoint>,
    bbox       : org.osmdroid.util.BoundingBox,
    zoomMin    : Int,
    zoomMax    : Int,
    onProgress : (Int) -> Unit,
    onComplete : (totalDownloaded: Int) -> Unit,
    onError    : () -> Unit
) {
    if (polygonPts.size < 3) { onError(); return }
    val tileCache = org.osmdroid.tileprovider.modules.SqlTileWriter()

    val factory  = org.locationtech.jts.geom.GeometryFactory()
    val ring     = (polygonPts + polygonPts.first())
        .map { org.locationtech.jts.geom.Coordinate(it.longitude, it.latitude) }
        .toTypedArray()
    val prepared = org.locationtech.jts.geom.prep.PreparedGeometryFactory
        .prepare(factory.createPolygon(ring))

    val tiles = mutableListOf<Triple<Int, Int, Int>>()
    for (z in zoomMin..zoomMax) {
        val n    = 1 shl z
        val xMin = lonToTileX(bbox.lonWest,  n)
        val xMax = lonToTileX(bbox.lonEast,  n)
        val yMin = latToTileY(bbox.latNorth, n)
        val yMax = latToTileY(bbox.latSouth, n)
        for (x in xMin..xMax) for (y in yMin..yMax) {
            if (prepared.intersects(factory.toGeometry(tileToEnvelope(z, x, y))))
                tiles.add(Triple(z, x, y))
        }
    }

    val total = tiles.size
    if (total == 0) { onComplete(0); return }

    var done       = 0
    var downloaded = 0
    for ((z, x, y) in tiles) {
        runCatching {
            val idx  = org.osmdroid.util.MapTileIndex.getTileIndex(z, x, y)
            val url  = tileSource.getTileURLString(idx)
            val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
            conn.setRequestProperty("User-Agent", context.packageName)
            conn.connectTimeout = 15_000
            conn.readTimeout    = 15_000
            val bytes = conn.inputStream.use { it.readBytes() }
            conn.disconnect()
            tileCache.saveFile(
                tileSource,
                org.osmdroid.util.MapTileIndex.getTileIndex(z, x, y),
                java.io.ByteArrayInputStream(bytes),
                System.currentTimeMillis() + 30L * 24 * 3_600_000
            )
            downloaded++
        }
        done++
        onProgress((done * 100) / total)
    }
    if (downloaded > 0) onComplete(downloaded) else onError()
}

private fun lonToTileX(lon: Double, n: Int) =
    ((lon + 180.0) / 360.0 * n).toInt().coerceIn(0, n - 1)

private fun latToTileY(lat: Double, n: Int): Int {
    val r = Math.toRadians(lat.coerceIn(-85.0, 85.0))
    return ((1.0 - Math.log(Math.tan(r) + 1.0 / Math.cos(r)) / Math.PI) / 2.0 * n)
        .toInt().coerceIn(0, n - 1)
}

private fun tileToEnvelope(z: Int, x: Int, y: Int): org.locationtech.jts.geom.Envelope {
    val n    = 1 shl z
    val lonW = x.toDouble() / n * 360.0 - 180.0
    val lonE = (x + 1).toDouble() / n * 360.0 - 180.0
    val latN = Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2.0 * y / n))))
    val latS = Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2.0 * (y + 1) / n))))
    return org.locationtech.jts.geom.Envelope(lonW, lonE, latS, latN)
}

// Overlay de teselas recortado al bbox de la descarga — evita mostrar teselas fuera del área
private class BboxTilesOverlay(
    provider : org.osmdroid.tileprovider.MapTileProviderBase,
    context  : android.content.Context,
    private val bbox: org.osmdroid.util.BoundingBox
) : org.osmdroid.views.overlay.TilesOverlay(provider, context) {
    override fun draw(canvas: android.graphics.Canvas, osmv: MapView, shadow: Boolean) {
        if (shadow) return
        val proj = osmv.projection
        val pNW  = proj.toPixels(GeoPoint(bbox.latNorth, bbox.lonWest), null)
        val pSE  = proj.toPixels(GeoPoint(bbox.latSouth, bbox.lonEast), null)
        canvas.save()
        canvas.clipRect(
            minOf(pNW.x, pSE.x).toFloat(),
            minOf(pNW.y, pSE.y).toFloat(),
            maxOf(pNW.x, pSE.x).toFloat(),
            maxOf(pNW.y, pSE.y).toFloat()
        )
        super.draw(canvas, osmv, shadow)
        canvas.restore()
    }
}
