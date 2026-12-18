package sky.stratum

import android.net.nsd.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.net.*
import org.json.JSONArray

// Web Manager uses plain HTTP. Pin the resolved LAN address through the
// confirmation and readback. No redirects or automatic POST retries.
internal class Manager(val address:InetAddress,val port:Int) {
    init {
        require((address.isSiteLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress)
            && port in 1..65535) { "LAN" }
    }
    val host=if(address is Inet6Address)"["+address.hostAddress+"]" else address.hostAddress!!
    private fun request(path:String,post:Boolean=false):String=Socket().use { s ->
        s.soTimeout=5000
        s.connect(InetSocketAddress(address,port),3500)
        val method=if(post)"POST" else "GET"
        val request="$method /api/$path HTTP/1.0\r\nHost: $host:$port\r\nConnection: close\r\nContent-Length: 0\r\n\r\n"
        s.getOutputStream().write(request.toByteArray())
        val bytes=s.getInputStream().readNBytesCompat(262145)
        val response=bytes.toString(Charsets.UTF_8)
        require(bytes.size<=262144 && "\r\n\r\n" in response)
        val status=response.substringBefore("\r\n").split(" ").getOrNull(1)?.toIntOrNull()
        check(status in 200..299) { "HTTP $status" }
        response.substringAfter("\r\n\r\n")
    }
    fun profiles():List<String> {
        val a=JSONArray(request("profiles"))
        require(a.length()<=200)
        return List(a.length()){ a.getJSONObject(it).getString("name") }.distinct()
            .filter { name -> name.length in 1..120 && name !in listOf(".","..") && name.none { it.isISOControl() || it in "/\\" } }
    }
    fun active():String? {
        val state=JSONArray(request("server/status")).getJSONObject(0)
        return when(state.getString("status").lowercase()) {
            "true" -> state.getString("active_profile").also { require(it.isNotBlank()) }
            "false" -> null
            else -> error("INDI ?")
        }
    }
    suspend fun change(old:String?,new:String?) {
        check((old==null)!=(new==null) && active()==old) { "Status changed" }
        if(new!=null)require(new in profiles())
        currentCoroutineContext().ensureActive()
        request(if(new==null)"server/stop" else "server/start/"+URLEncoder.encode(new,"UTF-8").replace("+","%20"),true)
        repeat(5) { delay(600); if(active()==new)return }
        error("Status ?")
    }
}

@Suppress("DEPRECATION")
@Composable
private fun Rig.Discover(onPick:(String,Int)->Unit) {
    val nsd=remember { app.getSystemService(NsdManager::class.java) }
    val list=remember { mutableStateMapOf<String,NsdServiceInfo>() }
    var error by remember { mutableStateOf("") }
    val scope=rememberCoroutineScope()
    DisposableEffect(nsd) {
        val callback=object:NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(t:String) {}
            override fun onDiscoveryStopped(t:String) {}
            override fun onStartDiscoveryFailed(t:String,code:Int) { error="NSD $code" }
            override fun onStopDiscoveryFailed(t:String,code:Int) {}
            override fun onServiceFound(s:NsdServiceInfo) { list[s.serviceName]=s }
            override fun onServiceLost(s:NsdServiceInfo) { list.remove(s.serviceName) }
        }
        runCatching { nsd.discoverServices("_indi._tcp.",NsdManager.PROTOCOL_DNS_SD,callback) }
            .onFailure { error="NSD ?" }
        onDispose { runCatching { nsd.stopServiceDiscovery(callback) } }
    }
    Label(error.ifEmpty { tr("查找局域网广播 · 点选填入地址","Discovering LAN services · tap to fill host") },dim)
    for(s in list.values.toList()) Key(s.serviceName,Modifier.fillMaxWidth()) {
        runCatching {
            nsd.resolveService(s,object:NsdManager.ResolveListener {
                override fun onResolveFailed(info:NsdServiceInfo,code:Int) { error="NSD $code" }
                override fun onServiceResolved(info:NsdServiceInfo) {
                    scope.launch { info.host?.hostAddress?.let { onPick(it,info.port) } }
                }
            })
        }.onFailure { error="NSD ?" }
    }
}

@Composable
fun Rig.NetworkKey() {
    var show by remember { mutableStateOf(false) }
    Key(tr("局域网发现与主机方案","Discover & Web Manager")+"  ›",Modifier.fillMaxWidth(),enabled=!trying && !busy) { show=true }
    if(!show || trying)return
    val scope=rememberCoroutineScope()
    var working by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf("") }
    var manager by remember { mutableStateOf<Manager?>(null) }
    var names by remember { mutableStateOf(emptyList<String>()) }
    var current by remember { mutableStateOf<String?>(null) }
    var ask by remember { mutableStateOf<String?>(null) }
    fun refresh(op:(suspend ()->Manager)) {
        working=true
        manager=null
        result="…"
        scope.launch {
            runCatching { withContext(Dispatchers.IO) {
                val server=op()
                Triple(server,server.profiles(),server.active())
            } }.onSuccess { (m,n,a) ->
                manager=m;names=n;current=a
                result=m.host+"   /   "+(a?:tr("已停止","Stopped"))
            }.onFailure { result="! "+it.message }
            working=false
        }
    }
    Sheet("INDI  /  Web Manager",{ if(!working)show=false }) {
        Columns({
            Section(tr("局域网","LOCAL NETWORK"))
            Label(cfg["host"]+"  /  "+cfg["port"],accent)
            if(!working)Discover { host,port ->
                cfg["host"]=host;cfg["port"]=port.toString();show=false
            }
        },{
            Section(tr("远程驱动方案","REMOTE PROFILES"))
            Field("webPort",tr("管理端口","Manager port"),enabled=!working)
            Label(tr("仅在可信局域网使用明文 HTTP。启停会影响其他客户端。","Plain HTTP on trusted LANs only. Changes affect all clients."),console.warning,13,lines=4)
            Key(tr("读取方案","Read profiles"),Modifier.fillMaxWidth(),enabled=!working) {
                val host=cfg["host"].trim()
                val port=cfg["webPort"]
                refresh { require(host.isNotEmpty());Manager(InetAddress.getByName(host),port.toInt()) }
            }
            Label(result,white,lines=3)
            manager?.takeIf { it.port==cfg["webPort"].toIntOrNull() }?.let { m ->
                if(current!=null) Key(tr("停止","Stop")+" · "+current,Modifier.fillMaxWidth(),danger=true) { ask="" }
                else for(name in names) Key(tr("启动","Start")+" · "+name,Modifier.fillMaxWidth()) { ask=name }
                ask?.let { name ->
                    val old=current
                    AlertDialog(onDismissRequest={ask=null},title={Text(m.host+"  /  "+(if(name.isEmpty())"STOP $old" else "START $name"))},
                        text={Text(tr("确认主机空闲且其他用户已停止观测。","Verify that the host is idle and no one else is observing."))},
                        confirmButton={TextButton({ask=null;refresh { check(!trying);m.change(old,name.ifEmpty { null });m }}) { Text(tr("确认","Confirm")) }},
                        dismissButton={TextButton({ask=null}) { Text(tr("取消","Cancel")) }})
                }
            }
        })
    }
}
