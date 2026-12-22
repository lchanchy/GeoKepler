$ErrorActionPreference = 'Stop'
$cache = "$HOME/.gradle/caches/modules-2/files-2.1"
function Jar($path) {
    (Get-ChildItem "$cache/$path" -Recurse -Filter '*.jar' |
        Where-Object { $_.Name -notmatch 'sources|javadoc' } | Select-Object -First 1).FullName
}
$compiler = @(
    (Jar 'org.jetbrains.kotlin/kotlin-compiler-embeddable/2.0.21'),
    (Jar 'org.jetbrains.kotlin/kotlin-stdlib/2.0.21'),
    (Jar 'org.jetbrains.kotlin/kotlin-script-runtime/2.0.21'),
    (Jar 'org.jetbrains.kotlin/kotlin-reflect/1.6.10'),
    (Jar 'org.jetbrains.intellij.deps/trove4j'),
    (Jar 'org.jetbrains.kotlinx/kotlinx-coroutines-core-jvm/1.6.4'),
    (Jar 'org.jetbrains/annotations/13.0')
)
$classpath = @(
    (Jar 'org.jetbrains.kotlin/kotlin-stdlib/2.0.21'),
    (Jar 'org.locationtech.jts/jts-core/1.19.0'),
    (Jar 'org.jetbrains.kotlinx/kotlinx-serialization-json-jvm/1.7.3'),
    (Jar 'org.jetbrains.kotlinx/kotlinx-serialization-core-jvm/1.7.3')
) -join ';'
$java = if ($env:JAVA_HOME) { "$env:JAVA_HOME/bin/java.exe" } else { 'java.exe' }
$outputPath = Join-Path $PSScriptRoot '../build/layer-exchange-checks'
& $java '-cp' ($compiler -join ';') org.jetbrains.kotlin.cli.jvm.K2JVMCompiler '-no-stdlib' '-no-reflect' '-jvm-target' '17' '-classpath' $classpath '-d' $outputPath 'app/src/main/kotlin/com/act/geomapper/domain/models/Models.kt' 'app/src/main/kotlin/com/act/geomapper/data/export/LayerCodec.kt' 'tests/LayerExchangeChecks.kt'
if ($LASTEXITCODE -ne 0) { throw 'Falló la compilación de intercambio' }
& $java '-cp' "$outputPath;$classpath" LayerExchangeChecksKt
if ($LASTEXITCODE -ne 0) { throw 'Fallaron las pruebas de intercambio' }

# Comprobación de los adaptadores reales contra las APIs Android, sin arrancar Gradle.
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA/Android/Sdk" }
$androidJar = "$sdk/platforms/android-35/android.jar"
$coreAar = (Get-ChildItem "$cache/androidx.core/core/1.13.1" -Recurse -Filter '*.aar' | Select-Object -First 1).FullName
$coreJar = Join-Path $outputPath 'androidx-core.jar'
Add-Type -AssemblyName System.IO.Compression.FileSystem
$archive = [System.IO.Compression.ZipFile]::OpenRead($coreAar)
try { [System.IO.Compression.ZipFileExtensions]::ExtractToFile($archive.GetEntry('classes.jar'), $coreJar, $true) }
finally { $archive.Dispose() }
& $java '-cp' ($compiler -join ';') org.jetbrains.kotlin.cli.jvm.K2JVMCompiler '-no-stdlib' '-no-reflect' '-jvm-target' '17' '-classpath' "$outputPath;$classpath;$androidJar;$coreJar" '-d' "$outputPath/android-services" 'app/src/main/kotlin/com/act/geomapper/data/export/ShapefileWriter.kt' 'app/src/main/kotlin/com/act/geomapper/data/export/ExportService.kt' 'tests/ShpChecks.kt' 'app/src/main/kotlin/com/act/geomapper/data/import/ImportService.kt' 'app/src/main/kotlin/com/act/geomapper/data/import/ShapefileReader.kt'
if ($LASTEXITCODE -ne 0) { throw 'Falló la compilación de los servicios Android de intercambio' }
Write-Output 'OK: adaptadores de exportación e importación compilados contra Android 35.'
& $java '-cp' "$outputPath/android-services;$outputPath;$classpath;$androidJar" ShpChecksKt $outputPath
if ($LASTEXITCODE -ne 0) { throw 'Falló el intercambio SHP' }
