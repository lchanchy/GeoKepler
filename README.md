# GeoKepler

GeoKepler para Android permite levantar puntos, líneas y polígonos, organizar proyectos SIG y trabajar en campo con GPS, GNSS externo, RTK, replanteo y relieve 3D sin conexión.

**[Descargar GeoKepler para Android (.apk)](https://github.com/lchanchy/GeoKepler/releases/latest/download/GeoKepler.apk)**

[Ver la última versión y sus notas](https://github.com/lchanchy/GeoKepler/releases/latest) · Android 8.0 o superior

## Instalación y actualización

1. Abre el enlace de descarga desde Android y guarda `GeoKepler.apk`.
2. Abre el archivo. Si Android lo solicita, permite temporalmente instalar aplicaciones desde el navegador o el gestor de archivos que utilizaste.
3. Elige **Instalar** o **Actualizar**. Puedes retirar el permiso después.

Antes de actualizar, exporta tus proyectos como respaldo. Si Android indica un conflicto de paquete, conserva la instalación actual hasta tener una copia de tus datos. Las actualizaciones requieren la misma firma. Las compilaciones de desarrollo pueden usar una firma distinta.

Para compartir GeoKepler, envía el enlace de descarga oficial. El enlace apuntará a la versión más reciente que se publique con el mismo nombre de archivo.

## Qué puedes hacer

| Herramienta | Uso en campo |
| --- | --- |
| Proyectos y capas | Crea proyectos, asigna o mueve entidades y exporta únicamente las del proyecto seleccionado. |
| GPS del celular | Captura al instante o promedia observaciones durante 15, 30, 60 o 120 segundos. Configura el filtro, observa la estabilidad y consulta el radio de precisión estimado. |
| GNSS externo | Conecta receptores compatibles por Bluetooth clásico SPP o Wi-Fi TCP. Lee NMEA, recibe correcciones RTCM 3 por NTRIP y configura tolerancias, bastón y antena. |
| Coordenadas y mediciones | Consulta coordenadas WGS84, MAGNA-SIRGAS Origen Nacional, zonas Gauss-Krüger de Colombia y UTM. Calcula áreas y distancias geodésicas en WGS84. |
| Subdivisión | Divide polígonos por partes iguales, superficie objetivo o frente. Traza el eje y revisa las parcelas y el residual antes de guardar. |
| Replanteo | Localiza puntos, vértices y linderos. Selecciona una progresiva, un desplazamiento lateral o el punto más cercano y configura la alerta de llegada. |
| Relieve 3D | Gira e inclina el terreno. Para usarlo sin internet, centra la zona, abre **Relieve 3D**, elige la cobertura y pulsa **Guardar zona**. |
| Intercambio SIG | Importa capas y mapas compatibles, incluidos SHP, KML, GeoPDF y GeoTIFF. Exporta entidades en GeoJSON, KML, GPX y SHP. |

## Alcance de las mediciones

La estabilidad describe la dispersión de las lecturas. La precisión real depende del receptor, las correcciones, el entorno y el sistema de referencia. Una tolerancia configurada en milímetros no garantiza esa precisión en campo. Verifica el equipo sobre puntos de control antes de un levantamiento.

El relieve es orientativo y utiliza [Mapzen Terrain Tiles en AWS](https://registry.opendata.aws/terrain-tiles/). Consulta los [créditos de los modelos de elevación](https://github.com/tilezen/joerd/blob/master/docs/attribution.md). La descarga inicial del relieve requiere internet.

## Desarrollo

Abre el proyecto en Android Studio con JDK 17 y Android SDK 35. En Windows puedes compilar una versión de desarrollo con `.\gradlew.bat :app:assembleDebug`. Las claves de distribución se mantienen fuera del repositorio.

Para las pruebas de importación, genera los archivos de ejemplo desde la raíz con `python tests/gis_fixtures.py` en un entorno con GDAL. Con un emulador o dispositivo de pruebas conectado, ejecuta `.\gradlew.bat :app:connectedDebugAndroidTest`. La prueba de descarga de relieve necesita internet.

## Licencia

© 2026 Libardo Diaz / ACT. Uso limitado a evaluación y prueba personal según la [licencia de GeoKepler](app/src/main/assets/LICENCIA.txt).
