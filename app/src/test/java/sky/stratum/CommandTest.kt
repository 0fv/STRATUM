package sky.stratum

import java.io.*
import java.net.*
import kotlin.concurrent.thread
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class CommandTest {
    @Test fun waitForTerminalStateAndReleaseOnFailure() = runBlocking {
        val tmp=kotlin.io.path.createTempDirectory().toFile()
        ServerSocket(0,1,InetAddress.getByName("127.0.0.1")).use { server ->
            Indi(tmp,{}, { _,_,_ -> error("Unexpected image") }).use { c ->
                c.connect("127.0.0.1",server.localPort)
                server.accept().use { socket ->
                    val lines=socket.getInputStream().bufferedReader()
                    check("getProperties" in lines.readLine())
                    val reader=thread(isDaemon=true){runCatching { c.listen() }}
                    fun send(s:String)=socket.getOutputStream().write((s+"\n").toByteArray())
                    send("<defNumberVector device='A' name='pulse' perm='rw' state='Ok'><defNumber name='ms'>0</defNumber></defNumberVector>")
                    withTimeout(2000){while(c.props["A/pulse"]==null) delay(5)}
                    fun request()=async(start=CoroutineStart.UNDISPATCHED) {
                        runCatching { c.setAndAwait(c.props.getValue("A/pulse"),2000,"ms" to "50") }
                    }
                    fun reply(s:String)=send("<setNumberVector device='A' name='pulse' state='$s'><oneNumber name='ms'>50</oneNumber></setNumberVector>")
                    val a=request()
                    check("pulse" in lines.readLine())
                    reply("Busy")
                    send("<setNumberVector device='B' name='pulse' state='Ok'><oneNumber name='ms'>50</oneNumber></setNumberVector>")
                    withTimeout(2000){while(c.props["B/pulse"]==null) delay(5)}
                    assertTrue(a.isActive)
                    reply("Ok")
                    assertEquals("Ok",a.await().getOrThrow().state)
                    val b=request()
                    lines.readLine()
                    reply("Alert")
                    assertTrue(b.await().exceptionOrNull() is IllegalStateException)
                    val d=request()
                    lines.readLine()
                    d.cancelAndJoin()
                    val e=request()
                    lines.readLine()
                    c.close()
                    assertTrue(e.await().exceptionOrNull() is IOException)
                    reader.join(1000)
                }
            }
        }
        tmp.delete()
        Unit
    }
}
