package com.act.geomapper

import android.Manifest
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.act.geomapper.data.database.AppDatabase
import com.act.geomapper.data.database.PredioRepositoryImpl
import com.act.geomapper.data.database.ProyectoRepositoryImpl
import com.act.geomapper.data.geometry.GeometryService
import com.act.geomapper.data.gps.GpsService
import com.act.geomapper.data.settings.SettingsRepository
import com.act.geomapper.service.GeoKeplerService
import com.act.geomapper.domain.usecase.*
import com.act.geomapper.domain.usecase.ObtenerTodosPrediosUseCase
import com.act.geomapper.presentation.components.*
import com.act.geomapper.presentation.screens.*
import com.act.geomapper.presentation.viewmodels.*
import com.act.geomapper.security.RootDetector
import com.act.geomapper.data.gnss.BtGnssEstado
import com.act.geomapper.data.gnss.GnssLoggerService
import com.act.geomapper.data.gnss.NtripClient
import com.act.geomapper.data.gnss.WifiGnssEstado
import com.act.geomapper.data.gnss.ReceptorGnss
import kotlinx.coroutines.launch
import com.act.geomapper.ui.theme.GeoMapperTheme

class MainActivity : ComponentActivity() {

    // ── Dependencias manuales (YAGNI — sin Hilt) ─────────────────────────────
    private val db                   by lazy { AppDatabase.getInstance(this) }
    private val gpsService           by lazy { GpsService(this) }
    private val receptor by lazy { ReceptorGnss(applicationContext) }
    private val ntripClient by lazy { NtripClient(receptor) }
    private val gnssLoggerService by lazy { GnssLoggerService(this, receptor.lineaRaw) }
    private val geometryService by lazy { GeometryService() }
    private val proyectoRepo    by lazy { ProyectoRepositoryImpl(db.proyectoDao()) }
    private val predioRepo      by lazy { PredioRepositoryImpl(db.predioDao()) }
    private val settingsRepo    by lazy { SettingsRepository.getInstance(this) }

    private val proyectoViewModel by lazy {
        ProyectoViewModel(
            ObtenerProyectosUseCase(proyectoRepo),
            CrearProyectoUseCase(proyectoRepo),
            EliminarProyectoUseCase(proyectoRepo)
        )
    }
    private val mapViewModel by lazy { MapViewModel(gpsService, geometryService, applicationContext, receptor,
        celular = { settingsViewModel.settings.value.celular }) { settingsViewModel.settings.value.topografia } }
    private val settingsViewModel by lazy { SettingsViewModel(settingsRepo) }
    private val parcelacionViewModel by lazy {
        ParcelacionViewModel(geometryService, GuardarPredioUseCase(predioRepo))
    }
    private val predioViewModel by lazy {
        PredioViewModel(
            ObtenerPrediosUseCase(predioRepo),
            ObtenerTodosPrediosUseCase(predioRepo),
            GuardarPredioUseCase(predioRepo),
            EliminarPredioUseCase(predioRepo),
            geometryService
        )
    }
    private val importViewModel by lazy {
        ImportViewModel(GuardarPredioUseCase(predioRepo), geometryService)
    }

    private val permisosLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permisos ->
        if (permisos[Manifest.permission.ACCESS_FINE_LOCATION] == true) {
            GeoKeplerService.iniciar(this)
            mapViewModel.iniciarGps()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Desactiva el system splash de Android 12+ antes de que dibuje nada
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()   // la app dibuja bajo status bar y nav bar

        val permisos = buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_CONNECT)
                add(Manifest.permission.BLUETOOTH_SCAN)
            }
        }
        permisosLauncher.launch(permisos.toTypedArray())

        // SAF file picker para importar
        val safLauncher = registerForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri ->
            uri?.let { importViewModel.parsearArchivo(this, it) }
        }

        // Archivo abierto directamente (app estaba cerrada) desde WhatsApp / Files / etc.
        if (intent?.action == android.content.Intent.ACTION_VIEW) {
            intent.data?.let { importViewModel.parsearArchivo(this, it) }
        }

        // Observar cambios de idioma fuera del Compose para aplicar locale
        settingsViewModel.settings
            .map { it.language }
            .distinctUntilChanged()
            .onEach { lang ->
                val tag = if (lang == com.act.geomapper.data.settings.AppLanguage.ENGLISH) "en" else "es"
                AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tag))
            }
            .launchIn(lifecycleScope)

        setContent {
            val settings by settingsViewModel.settings.collectAsStateWithLifecycle()
            var mostrarAvisoRoot by remember { mutableStateOf(RootDetector.isRooted()) }

            GeoMapperTheme(oscuro = settings.darkMode, idioma = settings.language) {
                if (mostrarAvisoRoot) {
                    val s = com.act.geomapper.ui.theme.LocalStrings.current
                    AlertDialog(
                        onDismissRequest = { mostrarAvisoRoot = false },
                        title   = { Text(s.dispositivoRootTitulo) },
                        text    = { Text(s.dispositivoRootDesc) },
                        confirmButton = {
                            TextButton(onClick = { mostrarAvisoRoot = false }) { Text(s.entendido) }
                        }
                    )
                }
                AppRoot(
                    proyectoVM       = proyectoViewModel,
                    mapVM            = mapViewModel,
                    settingsVM       = settingsViewModel,
                    predioVM         = predioViewModel,
                    parcelacionVM    = parcelacionViewModel,
                    importVM         = importViewModel,
                    receptor = receptor,
                    ntrip            = ntripClient,
                    logger           = gnssLoggerService,
                    onAbrirPicker    = {
                        safLauncher.launch(arrayOf(
                            "application/json", "*/*",
                            "application/vnd.google-earth.kml+xml",
                            "application/gpx+xml", "application/zip", "image/tiff"
                        ))
                    }
                )
            }
        }
    }

    // Recibe archivo abierto desde WhatsApp / Archivos cuando la app ya está corriendo
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        if (intent.action == android.content.Intent.ACTION_VIEW) {
            intent.data?.let { importViewModel.parsearArchivo(this, it) }
        }
    }

    override fun onPause() {
        super.onPause()
        // Persistir proyecto activo para restaurar si Android mata el proceso
        val proyId = proyectoViewModel.uiState.value.proyectoSeleccionadoId
        getSharedPreferences("app_state", MODE_PRIVATE).edit()
            .putLong("proyecto_activo_id", proyId ?: -1L)
            .apply()
        // Actualizar nombre del proyecto en la notificación del servicio
        val nombre = proyectoViewModel.uiState.value.proyectos
            .firstOrNull { it.id == proyId }?.nombre ?: ""
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED)
            GeoKeplerService.iniciar(this, nombre)
    }

    override fun onResume() {
        super.onResume()
        // Restaurar proyecto activo si fue guardado en onPause
        val proyId = getSharedPreferences("app_state", MODE_PRIVATE)
            .getLong("proyecto_activo_id", -1L)
        if (proyId != -1L) {
            proyectoViewModel.seleccionar(proyId)

        }
    }

    override fun onSaveInstanceState(outState: android.os.Bundle) {
        super.onSaveInstanceState(outState)
        val mapState = mapViewModel.uiState.value
        outState.putString("captura_modo",   mapState.modoCaptura.name)
        outState.putBoolean("captura_activa", mapState.modoCaptura != com.act.geomapper.presentation.viewmodels.ModoCaptura.NINGUNO)
        outState.putLong("proyecto_id",
            proyectoViewModel.uiState.value.proyectoSeleccionadoId ?: -1L)
    }

    override fun onDestroy() {
        super.onDestroy()
        gnssLoggerService.release()
        ntripClient.release()
        receptor.release()
    }
}

// ── Rutas de navegación simple (sin Nav Component para evitar overhead) ───────
enum class Pantalla { SPLASH, MAPA, CONFIGURACION, PARCELACION }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppRoot(
    proyectoVM      : ProyectoViewModel,
    mapVM           : MapViewModel,
    settingsVM      : SettingsViewModel,
    predioVM        : PredioViewModel,
    parcelacionVM   : ParcelacionViewModel,
    importVM        : ImportViewModel,
    receptor : ReceptorGnss,
    ntrip           : NtripClient,
    logger          : GnssLoggerService,
    onAbrirPicker   : () -> Unit
) {
    var pantalla            by remember { mutableStateOf(Pantalla.SPLASH) }
    var basemapActual       by remember { mutableStateOf<com.act.geomapper.presentation.components.Basemap>(com.act.geomapper.presentation.components.Basemap.OSM) }
    var predioParaParcelar  by remember { mutableStateOf<com.act.geomapper.domain.models.Predio?>(null) }

    AnimatedContent(
        targetState    = pantalla,
        transitionSpec = { fadeIn(tween(400)) togetherWith fadeOut(tween(300)) },
        label          = "nav"
    ) { dest ->
        when (dest) {
            Pantalla.SPLASH        -> SplashScreen { pantalla = Pantalla.MAPA }
            Pantalla.CONFIGURACION -> SettingsScreen(settingsVM) { pantalla = Pantalla.MAPA }
            Pantalla.PARCELACION   -> {
                val predioState  by predioVM.uiState.collectAsStateWithLifecycle()
                val proyState    by proyectoVM.uiState.collectAsStateWithLifecycle()
                val settings     by settingsVM.settings.collectAsStateWithLifecycle()
                val mapStateParc by mapVM.uiState.collectAsStateWithLifecycle()
                val rastersParc by importVM.rasters.collectAsStateWithLifecycle()
                ParcelacionScreen(
                    vm            = parcelacionVM,
                    poligonos     = predioState.predios.filter { it.proyectoId == proyState.proyectoSeleccionadoId },
                    basemapActual = basemapActual,
                    predioInicial = predioParaParcelar,
                    estadoGps     = mapStateParc.estadoGps,
                    areaUnit      = settings.areaUnit,
                    distanceUnit  = settings.distanceUnit,
                    rasters = rastersParc,
                    onBack        = { pantalla = Pantalla.MAPA; predioParaParcelar = null }
                )
            }
            Pantalla.MAPA          -> MapaApp(
                proyectoVM, mapVM, settingsVM, predioVM, importVM, onAbrirPicker,
                receptor = receptor,
                ntrip           = ntrip,
                logger          = logger,
                basemapActual   = basemapActual,
                onBasemapChange = { basemapActual = it },
                onParcelar      = { predio -> predioParaParcelar = predio; pantalla = Pantalla.PARCELACION }
            ) { pantalla = it }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MapaApp(
    proyectoVM      : ProyectoViewModel,
    mapVM           : MapViewModel,
    settingsVM      : SettingsViewModel,
    predioVM        : PredioViewModel,
    importVM        : ImportViewModel,
    onAbrirPicker   : () -> Unit,
    receptor : ReceptorGnss,
    ntrip           : NtripClient,
    logger          : GnssLoggerService,
    basemapActual   : com.act.geomapper.presentation.components.Basemap,
    onBasemapChange : (com.act.geomapper.presentation.components.Basemap) -> Unit,
    onParcelar      : (com.act.geomapper.domain.models.Predio) -> Unit,
    navegar         : (Pantalla) -> Unit
) {
    val proyState     by proyectoVM.uiState.collectAsStateWithLifecycle()
    val mapState      by mapVM.uiState.collectAsStateWithLifecycle()
    val settings      by settingsVM.settings.collectAsStateWithLifecycle()
    val datosCapas by predioVM.uiState.collectAsStateWithLifecycle()
    val predioState = datosCapas.copy(predios = datosCapas.predios.filter { it.proyectoId == proyState.proyectoSeleccionadoId })
    val strings       = com.act.geomapper.ui.theme.LocalStrings.current
    val importState   by importVM.state.collectAsStateWithLifecycle()
    val mapViewContext = androidx.compose.ui.platform.LocalContext.current
    val estadoBt          by receptor.bt.collectAsStateWithLifecycle()
    val dispositivosBt    by receptor.bluetooth.dispositivosEmparejados.collectAsStateWithLifecycle()
    val estadoWifiGnss    by receptor.wifi.collectAsStateWithLifecycle()
    val gnssFixActual: com.act.geomapper.data.gnss.GnssFix? by receptor.fixActual.collectAsStateWithLifecycle()
    val estadoNtrip       by ntrip.estado.collectAsStateWithLifecycle()
    val bytesNtrip        by ntrip.bytesRecibidos.collectAsStateWithLifecycle()
    val velocidadNtrip    by ntrip.velocidadKbs.collectAsStateWithLifecycle()
    val estadoLogger      by logger.estado.collectAsStateWithLifecycle()
    val ultimoArchLogger  by logger.ultimoArchivo.collectAsStateWithLifecycle()
    val rasters by importVM.rasters.collectAsStateWithLifecycle()
    val context = androidx.compose.ui.platform.LocalContext.current

    val proyectoActivo = proyState.proyectos.firstOrNull { it.id == proyState.proyectoSeleccionadoId }

    var fabExpandido        by remember { mutableStateOf(false) }
    var mostrarNuevoProy    by remember { mutableStateOf(false) }
    var mostrarListaProy    by remember { mutableStateOf(false) }

    var mostrarCapas             by remember { mutableStateOf(false) }
    var entidadParaExportar      by remember { mutableStateOf<com.act.geomapper.domain.models.Predio?>(null) }
    var proyectoParaExportar     by remember { mutableStateOf<com.act.geomapper.domain.models.Proyecto?>(null) }
    var prediosParaExportar      by remember { mutableStateOf<List<com.act.geomapper.domain.models.Predio>?>(null) }
    var mostrarImport    by remember { mutableStateOf(false) }
    var mostrarBasemap   by remember { mutableStateOf(false) }
    var dibujandoAreaDescarga by remember { mutableStateOf(false) }

    val appPrefs = remember { context.getSharedPreferences("app_state", android.content.Context.MODE_PRIVATE) }
    var descargasOffline by remember { mutableStateOf(com.act.geomapper.data.offline.cargarDescargasOffline(appPrefs)) }

    // Cargar entidades del proyecto activo
    LaunchedEffect(proyState.proyectoSeleccionadoId) {
        proyState.proyectoSeleccionadoId?.let(predioVM::cargarPredios)
    }

    // Int primitivo como clave estable: Compose GARANTIZA recomposición cuando cambia.
    // Esto fuerza que MapScreen redibuje el mapa al eliminar/añadir entidades.
    var mapRedrawVersion by remember { mutableIntStateOf(0) }
    LaunchedEffect(predioState.predios, mapState.replanteoId) {
        if (mapState.replanteoId != null && predioState.predios.none { it.id == mapState.replanteoId })
            mapVM.detenerNavegacion()
    }
    LaunchedEffect(predioState.predios) { mapRedrawVersion++ }

    var mover by remember { mutableStateOf<com.act.geomapper.domain.models.Predio?>(null) }
    var ocupado by remember { mutableStateOf(false) }
    var descartar by remember { mutableStateOf(false) }
    val acciones = rememberCoroutineScope()
    val captura = mapState.wktResultado
    val origen = mover
    val importando = origen == null && captura == null && importState.preview.isNotEmpty()
    val etiqueta = when {
        captura == null -> ""
        captura.startsWith("POINT") || captura.startsWith("MULTIPOINT") -> strings.punto
        captura.startsWith("LINESTRING") || captura.startsWith("MULTILINESTRING") -> strings.linea
        else -> strings.poligono
    }
    if (!proyState.cargando && (origen != null || captura != null || importando)) {
        key(origen?.id, captura, importando) {
            DestinoProyectoDialog(
                titulo = when {
                    origen != null -> "Mover ${origen.nombre}"
                    importando -> "Importar ${importState.preview.size} entidades"
                    else -> "Guardar · $etiqueta"
                },
                proyectos = proyState.proyectos.filter { it.id != origen?.proyectoId },
                activo = proyectoActivo?.id,
                ocupado = ocupado || importState.procesando,
                onCancelar = {
                    when {
                        origen != null -> mover = null
                        importando -> importVM.limpiar()
                        else -> descartar = true
                    }
                },
                onConfirmar = { destino ->
                    if (!ocupado) {
                        ocupado = true
                        acciones.launch {
                            try {
                                when {
                                    origen != null -> {
                                        predioVM.mover(origen, destino.id)
                                        mover = null
                                    }
                                    captura != null -> {
                                        predioVM.guardarCaptura(destino.id, etiqueta, captura, mapState.registro)
                                        mapVM.limpiarResultado()
                                    }
                                    else -> importVM.confirmarImportacion(destino.id)
                                }
                                if (origen == null) proyectoVM.seleccionar(destino.id)
                                android.widget.Toast.makeText(context, "Guardado en ${destino.nombre} · #${destino.id}", android.widget.Toast.LENGTH_SHORT).show()
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                android.widget.Toast.makeText(context, "No se pudo guardar: ${e.message}", android.widget.Toast.LENGTH_LONG).show()
                            } finally {
                                ocupado = false
                            }
                        }
                    }
                }
            )
        }
    }
    if (descartar) AlertDialog(
        onDismissRequest = { descartar = false },
        title = { Text("¿Descartar la captura sin guardarla?") },
        confirmButton = { TextButton(onClick = { mapVM.limpiarResultado(); descartar = false }) { Text("Descartar") } },
        dismissButton = { TextButton(onClick = { descartar = false }) { Text("Volver") } }
    )
    LaunchedEffect(proyState.error, predioState.error) {
        (proyState.error ?: predioState.error)?.let {
            android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_LONG).show()
            proyectoVM.limpiarError()
            predioVM.limpiarError()
        }
    }

    var mostrarCoordInput by remember { mutableStateOf(false) }

    // Layout sin Scaffold — mapa ocupa toda la pantalla, header y panel se superponen
    Box(modifier = Modifier.fillMaxSize()) {

        // Mapa de fondo (toda la pantalla)
        MapScreen(
            viewModel        = mapVM,
            settings         = settings,
            basemapActual    = basemapActual,
            predios          = predioState.predios,
            ocultos          = predioState.ocultos,
            redrawVersion    = mapRedrawVersion,
            rasters = rasters,
            gnssFixMerged    = gnssFixActual,
            externoSeleccionado = estadoBt !is BtGnssEstado.Desconectado || estadoWifiGnss !is WifiGnssEstado.Desconectado,
            onGuardarEdicion         = { id, geom -> predioVM.actualizarGeometria(id, geom) },
            descargasOffline         = descargasOffline,
            dibujandoAreaDescarga    = dibujandoAreaDescarga,
            onCancelarAreaDescarga   = { dibujandoAreaDescarga = false },
            onDescargaCompletada     = { d ->
                val nuevas = descargasOffline + d
                descargasOffline = nuevas
                com.act.geomapper.data.offline.guardarDescargasOffline(appPrefs, nuevas)
            },
            modifier         = Modifier.fillMaxSize()
        )

        // Header card superior
        HeaderCard(
            estadoGps            = mapState.estadoGps,
            calidadGnss          = gnssFixActual?.calidad,
            estadoBt             = estadoBt,
            estadoWifi           = estadoWifiGnss,
            estadoNtrip          = estadoNtrip,
            estadoLogger         = estadoLogger,
            ultimoArchivoLogger  = ultimoArchLogger,
            bytesRecibidosNtrip  = bytesNtrip,
            velocidadNtrip       = velocidadNtrip,
            dispositivosBt       = dispositivosBt,
            onBuscarDispositivos = {
                receptor.bluetooth.cargarEmparejados()?.let {
                    android.widget.Toast.makeText(mapViewContext, it, android.widget.Toast.LENGTH_LONG).show()
                }
            },
            onConectarBt         = { device -> ntrip.desconectar(); receptor.conectar(device) },
            onDesconectarBt      = { ntrip.desconectar(); receptor.desconectar() },
            onConectarWifi       = { ip, puerto -> ntrip.desconectar(); receptor.conectar(ip, puerto) },
            onDesconectarWifi    = { ntrip.desconectar(); receptor.desconectar() },
            onConectarNtrip      = { cfg -> ntrip.conectar(cfg) },
            onDesconectarNtrip   = { ntrip.desconectar() },
            onIniciarGrabacion   = { logger.iniciarGrabacion() },
            onDetenerGrabacion   = { logger.detenerGrabacion() },
            onCompartirGrabacion = {
                ultimoArchLogger?.takeIf { it.exists() }?.let { file ->
                    val uri = androidx.core.content.FileProvider.getUriForFile(
                        context, "${context.packageName}.provider", file
                    )
                    val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(android.content.Intent.EXTRA_STREAM, uri)
                        putExtra(android.content.Intent.EXTRA_SUBJECT, "Grabación GNSS NMEA")
                        addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(
                        android.content.Intent.createChooser(intent, "Compartir ${file.name}")
                    )
                }
            },
            proyectoNombre       = proyectoActivo?.let { "${it.nombre} · #${it.id}" },
            onProyectos          = { mostrarListaProy = true },
            onCapas              = { mostrarCapas = true },
            onBase               = { mostrarBasemap = !mostrarBasemap },
            onImportar           = { mostrarImport = true },
            onConfig             = { navegar(Pantalla.CONFIGURACION) },
            modifier             = Modifier.align(Alignment.TopCenter)
        )

        // Panel de basemap — se abre con el botón BaseMap del header, sin botón propio
        if (mostrarBasemap) {
            com.act.geomapper.presentation.components.BasemapPanel(
                seleccionado   = basemapActual,
                onSeleccionar  = { onBasemapChange(it) },
                onDismiss      = { mostrarBasemap = false },
                onDescargarArea = { mostrarBasemap = false; dibujandoAreaDescarga = true },
                modifier       = Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(top = 128.dp, end = 8.dp)
            )
        }

        // ── FAB inferior derecho: abre opciones de captura ───────────────
        val win = com.act.geomapper.ui.theme.rememberWindowInfo()
        if (mapState.modoCaptura == ModoCaptura.NINGUNO && !dibujandoAreaDescarga) {
            val s = com.act.geomapper.ui.theme.LocalStrings.current
            Column(
                modifier              = Modifier
                    .align(Alignment.BottomEnd)
                    .navigationBarsPadding()
                    .padding(end = 16.dp, bottom = win.fabBottomPad),
                horizontalAlignment   = Alignment.End,
                verticalArrangement   = Arrangement.spacedBy(10.dp)
            ) {
                // Opciones expandidas: Punto | Línea | Polígono
                AnimatedVisibility(
                    visible = fabExpandido,
                    enter   = fadeIn() + slideInVertically { it },
                    exit    = fadeOut() + slideOutVertically { it }
                ) {
                    Column(
                        horizontalAlignment = Alignment.End,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OpcionCaptura("⬡  ${s.poligono}", Color(0xFF1B5E20)) {
                            mapVM.iniciarCaptura(ModoCaptura.POLIGONO); fabExpandido = false
                        }
                        OpcionCaptura("〰  ${s.linea}", Color(0xFF0D47A1)) {
                            mapVM.iniciarCaptura(ModoCaptura.LINEA); fabExpandido = false
                        }
                        OpcionCaptura("📍  ${s.punto}", Color(0xFF00838F)) {
                            mapVM.iniciarCaptura(ModoCaptura.PUNTO); fabExpandido = false
                        }
                    }
                }

                // FAB principal
                FloatingActionButton(
                    onClick        = { fabExpandido = !fabExpandido },
                    containerColor = Color(0xFF00838F),
                    shape          = androidx.compose.foundation.shape.CircleShape
                ) {
                    Icon(
                        if (fabExpandido) Icons.Default.Close else Icons.Default.AddLocation,
                        s.capturar, tint = Color.White
                    )
                }
            }
        }

        // ── Error de importación (GeoTIFF / GeoPDF / vectores) ───────────
        importState.error?.let { err ->
            Snackbar(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 100.dp, start = 16.dp, end = 16.dp),
                action = { TextButton(onClick = importVM::limpiarError) { Text(strings.ok) } }
            ) { Text(err, fontSize = 13.sp) }
        }

        // ── Progreso de carga de ráster (GeoTIFF) ────────────────────────
        importState.progresoRaster?.let { pct ->
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xE6111111))
                    .padding(horizontal = 28.dp, vertical = 24.dp)
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CircularProgressIndicator(
                        progress = { pct / 100f },
                        color    = Color(0xFF4CAF50),
                        trackColor = Color.White.copy(0.15f),
                        modifier = Modifier.size(56.dp)
                    )
                    Text("${strings.importarMapa}… $pct%", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }

    // ── Sheets ────────────────────────────────────────────────────────────────
    if (mostrarNuevoProy) {
        NuevoProyectoSheet(
            onDismiss = { mostrarNuevoProy = false },
            onCrear   = { nombre, desc -> proyectoVM.crear(nombre, desc) }
        )
    }

    var eliminarProyecto by remember { mutableStateOf<Long?>(null) }
    proyState.proyectos.firstOrNull { it.id == eliminarProyecto }?.let { p ->
        AlertDialog(onDismissRequest = { eliminarProyecto = null },
            title = { Text("¿Eliminar ${p.nombre} · #${p.id}?") },
            text = { Text("Se eliminarán también todos sus puntos, líneas y polígonos. Esta acción no se puede deshacer.") },
            confirmButton = { TextButton(onClick = { proyectoVM.eliminar(p.id); eliminarProyecto = null }) { Text("Eliminar") } },
            dismissButton = { TextButton(onClick = { eliminarProyecto = null }) { Text("Cancelar") } })
    }
    if (mostrarListaProy) {
        ListaProyectosSheet(
            proyectos        = proyState.proyectos,
            proyectoActivoId = proyState.proyectoSeleccionadoId,
            onSeleccionar    = proyectoVM::seleccionar,
            onEliminar       = { eliminarProyecto = it },
            onExportar       = { proy -> proyectoParaExportar = proy },
            onNuevo          = { mostrarListaProy = false; mostrarNuevoProy = true },
            onDismiss        = { mostrarListaProy = false }
        )
    }

    if (mostrarCapas) {
        LayersBottomSheet(
            proyectoNombre      = proyectoActivo?.let { "${it.nombre} · #${it.id}" },
            predios             = predioState.predios,
            ocultos             = predioState.ocultos,
            areaUnit            = settings.areaUnit,
            distanceUnit        = settings.distanceUnit,
            onToggleVisibilidad = predioVM::toggleVisibilidad,
            onEliminar          = { id ->
                if (mapState.replanteoId == id) mapVM.detenerNavegacion()
                        predioVM.eliminar(id)
            },
            onRenombrar         = predioVM::renombrar,
            onCentrarEn         = { wkt ->
                runCatching {
                    val geom = com.act.geomapper.data.geometry.GeometryService().wktAGeometria(wkt)
                    val c    = geom.centroid.coordinate
                    mapVM.centrarEnCoordenada(c.y, c.x)
                }
            },
            onEditarGeometria   = { predio ->
                mostrarCapas = false
                mapVM.iniciarEdicionGeometria(predio)
            },
            onMover = { mover = it },
            onExportarEntidad   = { predio ->
                entidadParaExportar = predio
                mostrarCapas = false
            },
            onParcelar          = { predio ->
                mostrarCapas = false
                onParcelar(predio)
            },
            onEliminarTodos       = { predioState.predios.forEach { predioVM.eliminar(it.id) } },
            onToggleTodosVisibles = predioVM::toggleTodosVisibles,
            onEditarAtributos     = predioVM::actualizarAtributos,
            onNavegar             = mapVM::iniciarReplanteo,
            rasters = rasters,
            onToggleGeoPdfVisible = importVM::toggleRaster,
            onZoomGeoPdf = { pdf ->
                mapVM.zoomAExtension(pdf.norte, pdf.sur, pdf.este, pdf.oeste)
                mostrarCapas = false
            },
            onEliminarGeoPdf = importVM::closeRaster,
            descargasOffline           = descargasOffline,
            onEliminarDescarga         = { id ->
                val nuevas = descargasOffline.filter { it.id != id }
                descargasOffline = nuevas
                com.act.geomapper.data.offline.guardarDescargasOffline(appPrefs, nuevas)
            },
            onToggleDescargaVisible    = { id ->
                val nuevas = descargasOffline.map { if (it.id == id) it.copy(visible = !it.visible) else it }
                descargasOffline = nuevas
                com.act.geomapper.data.offline.guardarDescargasOffline(appPrefs, nuevas)
            },
            onZoomDescarga             = { id ->
                descargasOffline.firstOrNull { it.id == id }?.let { d ->
                    mapVM.centrarEnCoordenada((d.norte + d.sur) / 2, (d.este + d.oeste) / 2)
                }
                mostrarCapas = false
            },
            onDismiss             = { mostrarCapas = false }
        )
    }

    // Exportar entidad individual (desde Capas)
    entidadParaExportar?.let { predio ->
        ExportBottomSheet(
            proyecto  = proyState.proyectos.firstOrNull { it.id == predio.proyectoId }?.copy(nombre = predio.nombre),
            predios   = listOf(predio),
            onDismiss = { entidadParaExportar = null }
        )
    }

    // Consultar las entidades del proyecto solicitado aunque no sea el activo.
    LaunchedEffect(proyectoParaExportar?.id) {
        prediosParaExportar = null
        proyectoParaExportar?.let { proy ->
            try {
                predioVM.observarParaExportar(proy.id).collect { lista ->
                    prediosParaExportar = lista
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.widget.Toast.makeText(context, "No se pudo cargar el proyecto: ${e.message}", android.widget.Toast.LENGTH_LONG).show()
                proyectoParaExportar = null
            }
        }
    }

    // Exportar proyecto completo (desde Lista de Proyectos).
    val proyectoExportacion = proyectoParaExportar
    val entidadesExportacion = prediosParaExportar
    if (proyectoExportacion != null && entidadesExportacion != null) {
        ExportBottomSheet(
            proyecto  = proyectoExportacion,
            predios   = entidadesExportacion,
            onDismiss = {
                proyectoParaExportar = null
                prediosParaExportar = null
            }
        )
    }

    if (mostrarImport) {
        val ctx = androidx.compose.ui.platform.LocalContext.current
        ImportBottomSheet(
            rellenoPoligonos     = settings.rellenoPoligonos,
            onRellenoChange      = settingsVM::setRellenoPoligonos,
            onArchivoSeleccionado = { uri ->
                importVM.parsearArchivo(ctx, uri)
                mostrarImport = false
            },
            onIngresarCoordenada = { mostrarCoordInput = true },
            onDismiss            = { mostrarImport = false }
        )
    }

    if (mostrarCoordInput) {
        CoordInputDialog(
            epsg = settings.topografia.epsg,
            coordFormat = settings.coordFormat,
            onDismiss   = { mostrarCoordInput = false },
            onConfirm   = { punto ->
                mapVM.iniciarCaptura(ModoCaptura.PUNTO)
                mapVM.capturarPuntoManual(punto)
            }
        )
    }

    importState.pdfUri?.let { uri ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { importVM.limpiar() },
            title = { Text("Selecciona el mapa GeoPDF") },
            text = {
                androidx.compose.foundation.lazy.LazyColumn {
                    items(importState.pdfOptions.size) { i ->
                        val option = importState.pdfOptions[i]
                        TextButton(onClick = { importVM.cargarGeoPdf(context, uri, option) }) { Text(option.label) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { importVM.limpiar() }) { Text("Cancelar") } }
        )
    }

    // Toast de importación completada
    if (importState.guardadas > 0 && importState.error == null && importState.preview.isEmpty()) {
        LaunchedEffect(importState.guardadas) {
            // Llevar el mapa a las entidades recién importadas para que sean visibles
            importState.bboxImportado?.let { b ->
                mapVM.zoomAExtension(b.norte, b.sur, b.este, b.oeste)
            }
            importVM.limpiar() // La consulta activa de Room emite automáticamente.
        }
    }
}

@Composable
private fun FabOpcion(icon: ImageVector, label: String, onClick: () -> Unit) {
    ExtendedFloatingActionButton(
        onClick          = onClick,
        icon             = { Icon(icon, label, modifier = Modifier.size(18.dp)) },
        text             = { Text(label, fontSize = 13.sp) },
        containerColor   = Color(0xCC1A1A1A),
        contentColor     = Color.White,
        elevation        = FloatingActionButtonDefaults.elevation(0.dp, 0.dp)
    )
}

// ponytail: opción de captura expandida — etiqueta con emoji + color propio
@Composable
private fun OpcionCaptura(label: String, color: Color, onClick: () -> Unit) {
    ExtendedFloatingActionButton(
        onClick          = onClick,
        text             = { Text(label, fontSize = 14.sp, fontWeight = FontWeight.Bold) },
        icon             = {},
        containerColor   = color,
        contentColor     = Color.White,
        elevation        = FloatingActionButtonDefaults.elevation(4.dp, 4.dp)
    )
}
