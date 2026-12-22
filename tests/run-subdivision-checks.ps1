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
$classpath = @((Jar 'net.sf.geographiclib/GeographicLib-Java/2.0'), (Jar 'org.jetbrains.kotlin/kotlin-stdlib/2.0.21'), (Jar 'org.locationtech.jts/jts-core/1.19.0')) -join ';'
$java = if ($env:JAVA_HOME) { "$env:JAVA_HOME/bin/java.exe" } else { 'java.exe' }
$outputPath = Join-Path $PSScriptRoot '../build/subdivision-checks'
& $java '-cp' ($compiler -join ';') org.jetbrains.kotlin.cli.jvm.K2JVMCompiler '-no-stdlib' '-no-reflect' '-jvm-target' '17' '-classpath' $classpath '-d' $outputPath 'app/src/main/kotlin/com/act/geomapper/domain/models/Models.kt' 'app/src/main/kotlin/com/act/geomapper/data/geometry/GeometryService.kt' 'tests/SubdivisionChecks.kt'
if ($LASTEXITCODE -ne 0) { throw 'Falló la compilación Kotlin' }
& $java '-cp' "$outputPath;$classpath" SubdivisionChecksKt
if ($LASTEXITCODE -ne 0) { throw 'Fallaron las pruebas de subdivisión' }
