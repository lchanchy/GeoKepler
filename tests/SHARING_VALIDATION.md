# Validación de intercambio de capas

## Pruebas automatizadas

Ejecutar `tests/run-layer-exchange-checks.ps1` desde la raíz del proyecto.
Se compila y ejecuta el mismo LayerCodec utilizado por los servicios Android.
Se comprueban GeoJSON y KML con punto, línea, polígono con hueco,
MultiPoint, MultiLineString, MultiPolygon y GeometryCollection; atributos,
caracteres especiales, números científicos, Feature individual, separación por
proyecto, errores de entrada y rechazo de XML con entidades externas.
También se comprueban GPX con puntos, rutas y tracks de varios segmentos,
rechazo explícito de polígonos GPX y un ZIP con una única colección GeoJSON.
Los adaptadores reales ExportService e ImportService se compilan contra Android 35.

Estas pruebas no ejecutan el selector Android, FileProvider, la persistencia Room,
ni aplicaciones receptoras. No sustituyen la prueba en un dispositivo.

## Prueba pendiente en Android

1. Compilar el proyecto completo en Android Studio.
2. Crear dos proyectos distintos y añadir a cada uno puntos, líneas y polígonos.
3. Compartir una entidad desde Capas en GeoJSON y KML; abrirla en otro equipo
   y verificar tipo, nombre y coordenadas.
4. Compartir el proyecto no activo en GeoJSON, KML y Proyecto ZIP.
   Importar en un proyecto vacío: deben aparecer únicamente sus entidades,
   con igual cantidad y sin duplicados.
5. Importar un polígono con hueco y una geometría multipartes; exportar e importar
   de nuevo y comprobar que se conserva su estructura.
6. Compartir una línea como GPX y comprobar todos sus vértices. Intentar un
   polígono: debe mostrarse la explicación para utilizar otro formato.
7. Comprobar propietario, observaciones y tipo después de confirmar la importación.
8. Probar errores de lectura, un archivo malformado y un proyecto vacío:
   deben mostrarse mensajes, no éxito silencioso.
9. Guardar dos exportaciones y comprobar que no se sobrescriben. Guardar utiliza
   la carpeta privada de la app; Compartir permite enviarlas a otra aplicación.

La compilación completa desde el entorno del agente está bloqueada por
`Unable to establish loopback connection` al iniciar Gradle. No se ha generado
un APK nuevo ni modificado la firma, applicationId o versión en esta corrección.
