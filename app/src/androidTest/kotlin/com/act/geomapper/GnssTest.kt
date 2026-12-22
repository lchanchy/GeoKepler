package com.act.geomapper

import androidx.test.platform.app.InstrumentationRegistry
import com.act.geomapper.data.geometry.GeometryService
import com.act.geomapper.data.gnss.*
import com.act.geomapper.data.gps.GpsService
import com.act.geomapper.presentation.viewmodels.*
import java.io.DataInputStream
import com.act.geomapper.data.settings.*
import java.net.*
import java.util.Locale
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Test

class GnssTest {
    @Test fun proyecciones() {
        // Referencias PROJ de QGIS, lon -74 y lat +/-4.
        val muestras = mapOf(
            4326 to (-74.0 to 4.0),
            3115 to (1341921.603084 to 934712.871285),
            3116 to (1008607.266903 to 934072.252441),
            3117 to (675316.482652 to 934649.851365),
            3118 to (341135.736770 to 936453.669966),
            9377 to (4889033.092617 to 2000067.555212),
            32618 to (611011.329683 to 442194.972508),
            32718 to (611011.329683 to 9557805.027492))
        for ((codigo,ref) in muestras) {
            val p = Proyeccion(codigo)
            val lat = if (codigo == 32718) -4.0 else 4.0
            val xy = p.proyectar(lat,-74.0)
            check(kotlin.math.hypot(xy.x-ref.first,xy.y-ref.second) < 0.001) { "$codigo $xy" }
            val punto = p.punto(ref.first,ref.second)
            check(kotlin.math.abs(punto.latitud-lat)<1e-8 && kotlin.math.abs(punto.longitud+74)<1e-8)
        }
        val origen = Proyeccion(3114).proyectar(4.59620041666667,-80.0775079166667)
        check(kotlin.math.hypot(origen.x-1e6,origen.y-1e6)<0.001)
    }
    @Test fun tolerancias() {
        val t = Topografia(9377,2,2.0,0.1,true,0.03,0.05)
        check(Topografia.leer(t.serializar())==t)
        val f = GnssFix(4.0,-74.0,100.0,calidad=4,tieneAltura=true,errorLatM=0.01,errorLonM=0.01,errorAltM=0.02,separacionGeoidal=15.0)
        f.validar(t)
        for (m in listOf(f.copy(calidad=5),f.copy(errorLonM=0.1),f.copy(errorAltM=0.1),f.copy(errorLatM=0.0),f.copy(tieneAltura=false))) {
            check(runCatching { m.validar(t) }.isFailure)
        }
        val p = listOf(f,f.copy(altitud=100.2,latitud=4.000002)).promediar(t)
        check(kotlin.math.abs(p.altitud-98)<1e-8 && kotlin.math.abs(p.latitud-4.000001)<1e-9)
        check("EPSG 9377" in p.registro && "15.000" in p.registro)
    }

    @Test fun receptorYCaster() = runBlocking<Unit> {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val receptor = ReceptorGnss(ctx)
        val client = NtripClient(receptor)
        var opciones = Topografia()
        val vm = MapViewModel(GpsService(ctx), GeometryService(), ctx, receptor) { opciones }
        fun server() = ServerSocket(0,1,InetAddress.getByName("127.0.0.1")).apply { soTimeout = 6000 }
        val receiver = server()
        val caster = server()
        val prev = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("es-CO"))
            receptor.conectar("127.0.0.1",receiver.localPort)
            receiver.accept().use { rover ->
                rover.soTimeout = 4000
                val body = "GNGGA,120000,0430.0000,N,07400.0000,W,4,15,0.8,2600.0,M,0.0,M,,"
                fun send(s:String): String {
                    val cs = s.fold(0){ a,c -> a xor c.code }
                    val gga = "\$"+s+"*%02X".format(cs)
                    rover.getOutputStream().write((gga+"\r\n").toByteArray())
                    return gga
                }
                val gga = send(body)
                val fix = withTimeout(3000){receptor.fixActual.filterNotNull().first()}
                check(fix.latitud == 4.5 && fix.longitud == -74.0 && fix.calidad == 4)
                vm.centrarEnCoordenada(2.0,-70.0)
                vm.iniciarCaptura(ModoCaptura.PUNTO)
                vm.capturarPuntoGps()
                check(vm.uiState.value.wktResultado == "POINT (-74 4.5)")
                vm.iniciarCaptura(ModoCaptura.LINEA)
                vm.capturarPuntoGps()
                check(vm.uiState.value.puntosCapturados.single().altitud == 2600.0)
                val payload = byteArrayOf(0xd3.toByte(),0,2,1,2,3,4,5)
                val config = NtripConfig("127.0.0.1",caster.localPort,"/test")
                for (header in listOf("HTTP/1.0 200 OK\r\n\r\n","ICY 200 OK\r\n","HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n","SOURCETABLE 200 OK\r\n\r\n","HTTP/1.0 401 Unauthorized\r\nX: 200\r\n\r\n")) {
                    send(body)
                    client.conectar(config)
                    caster.accept().use { server ->
                        server.soTimeout = 4000
                        val reader = server.getInputStream().bufferedReader()
                        check(reader.readLine()=="GET /test HTTP/1.0")
                        while(!reader.readLine().isNullOrEmpty()) {}
                        val data = if (header.contains("chunked")) "8\r\n".toByteArray()+payload+"\r\n".toByteArray() else payload
                        server.getOutputStream().write(header.toByteArray()+data)
                        if (header.startsWith("SOURCETABLE") || header.contains("401")) {
                            withTimeout(2000) { client.estado.first { it is NtripEstado.Error } }
                            check(client.bytesRecibidos.value == 0L && rover.getInputStream().available() == 0)
                        } else {
                            check(reader.readLine()==gga)
                            val recibido = ByteArray(8)
                            DataInputStream(rover.getInputStream()).readFully(recibido)
                            check(payload.contentEquals(recibido))
                            withTimeout(2000) { client.bytesRecibidos.first { it == 8L } }
                        }
                        client.desconectar()
                    }
                }
                send(body.replace(",4,15,",",0,15,"))
                withTimeout(2000){ receptor.fixActual.first { it == null } }
                vm.capturarPuntoGps()
                check(vm.uiState.value.puntosCapturados.size == 1 && vm.uiState.value.error?.contains("GNSS")==true)
                send(body)
                withTimeout(2000){receptor.fixActual.filterNotNull().first()}
                withTimeout(4500){receptor.fixActual.first { it == null }}
                vm.capturarPuntoGps()
                check(vm.uiState.value.puntosCapturados.size == 1)
                opciones = Topografia(9377,2,2.0,0.1,true,0.03,0.05)
                send("GNGST,120001,0.01,0.01,0.01,0,0.01,0.01,0.02")
                send(body.replace("120000","120001"))
                withTimeout(2000){ receptor.fixActual.filterNotNull().first() }
                vm.iniciarCaptura(ModoCaptura.PUNTO)
                vm.capturarPuntoGps()
                withTimeout(2000){ vm.uiState.first { it.progreso == "GNSS 1/2" } }
                send(body.replace("120000","120002").replace("0430.0000","0430.00012"))
                val resultado = withTimeout(2000){ vm.uiState.first { it.wktResultado != null } }
                val latitud = GeometryService().wktAGeometria(resultado.wktResultado!!).coordinate.y
                check(kotlin.math.abs(latitud-4.500001)<1e-9)
                check("2597.900" in resultado.registro && "2 lecturas" in resultado.registro)
            }
            withTimeout(2000) { receptor.wifi.first { it is WifiGnssEstado.Conectando } }
            check(receptor.seleccionado && !receptor.conectado)
            receiver.accept().use {
                withTimeout(2000) { receptor.wifi.first { it is WifiGnssEstado.Conectado } }
                check(receptor.fixActual.value == null)
                receptor.desconectar()
                check(!receptor.seleccionado && !receptor.conectado)
            }
        } finally {
            Locale.setDefault(prev)
            vm.cancelarCaptura()
            client.release()
            receptor.release()
            receiver.close()
            caster.close()
        }
    }
}
