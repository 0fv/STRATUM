package sky.stratum

import kotlinx.coroutines.*
import java.net.*

suspend fun offlineChecks(report:(String)->Unit)=coroutineScope {
    val t=Target("R",1.0,2.0)
    val step=Step(name=t.name,ra=t.ra,dec=t.dec,seconds=1.0,total=1,filter=0,settings="frameType=LIGHT;bin=1;gap=0.0")
    check(readSequence(sequenceXml(listOf(step),emptyMap()).byteInputStream(),t,emptyMap()).single()==step)
    report("ESQ Android parser OK")
    withContext(Dispatchers.IO) {
        val local=InetAddress.getByName("127.0.0.1")
        ServerSocket(0,5,local).use { server ->
            server.soTimeout=5000
            val mock=launch {
                var on=false
                repeat(8) {
                    server.accept().use { socket ->
                        socket.soTimeout=2000
                        val stream=socket.getInputStream().bufferedReader()
                        val request=stream.readLine().substringBefore(" HTTP/")
                        while(stream.readLine().isNotEmpty()) {}
                        val body=when(request) {
                            "GET /api/profiles" -> """[{"name":"Test A"}]"""
                            "GET /api/server/status" -> if(on)"""[{"status":"True","active_profile":"Test A"}]""" else """[{"status":"False","active_profile":""}]"""
                            "POST /api/server/start/Test%20A" -> { on=true; "OK" }
                            "POST /api/server/stop" -> { on=false; "OK" }
                            else -> error(request)
                        }
                        socket.getOutputStream().write("HTTP/1.0 200 OK\r\n\r\n$body".toByteArray())
                    }
                }
                check(!on)
            }
            val m=Manager(local,server.localPort)
            check(m.profiles().single()=="Test A")
            m.change(null,"Test A")
            m.change("Test A",null)
            mock.join()
            report("Web Manager loopback · profiles, start, stop, status OK")
        }
    }
}
