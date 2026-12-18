package sky.stratum

import android.app.*
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

internal class AlertCenter(private val rig:Rig){
    private val manager=rig.app.getSystemService(NotificationManager::class.java)
    private val previous=mutableMapOf<String,Long>()
    var show by mutableStateOf(false)
    var latest by mutableStateOf(rig.cfg["lastAlert"])
    var history by mutableStateOf(rig.cfg["alarmLog"].lines().filter {it.isNotBlank()})
    @Synchronized fun raise(category:String,text:String){
        val now=System.currentTimeMillis()
        if(category!="TEST" && now-(previous[category]?:0L)<60000)return
        previous[category]=now
        latest=localStamp(now)+"  "+category+" · "+text.take(240)
        history=(listOf(latest)+history).take(40)
        rig.cfg["lastAlert"]=latest
        rig.cfg["alarmLog"]=history.joinToString("\n")
        rig.journal.record("ALERT  $latest")
        if(!rig.cfg.yes("alerts")||!manager.areNotificationsEnabled())return
        runCatching {
            val sound=rig.cfg.yes("sound")
            val buzz=rig.cfg.yes("vibrate")
            val id="session-$sound-$buzz"
            val channel=NotificationChannel(id,rig.tr("观测异常","Session alerts")+" · $id",NotificationManager.IMPORTANCE_HIGH)
            if(!sound)channel.setSound(null,null)
            channel.enableVibration(buzz)
            manager.createNotificationChannel(channel)
            val action=PendingIntent.getActivity(rig.app,44,Intent(rig.app,MainActivity::class.java)
                .setAction("sky.stratum.ALERT").addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_IMMUTABLE)
            manager.notify(44,Notification.Builder(rig.app,id).setSmallIcon(R.drawable.mark).setContentTitle("STRATUM · "+category)
                .setContentText(text).setStyle(Notification.BigTextStyle().bigText(text)).setContentIntent(action).setAutoCancel(true).build())
        }.onFailure {rig.journal.record("Notification · "+it.message)}
    }
    fun acknowledge(){latest="";rig.cfg["lastAlert"]="";manager.cancel(44)}
}
@Composable private fun Rig.systemNotificationsEnabled(): Boolean {
    val manager = app.getSystemService(NotificationManager::class.java)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var enabled by remember { mutableStateOf(manager.areNotificationsEnabled()) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) enabled = manager.areNotificationsEnabled()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    return enabled
}

@Composable private fun Rig.enableAlerts(): () -> Unit {
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        cfg["alerts"] = if (it) "1" else "0"
    }
    return {
        cfg["alertIntroSeen"] = "1"
        if (Build.VERSION.SDK_INT >= 33 && !app.getSystemService(NotificationManager::class.java).areNotificationsEnabled())
            permission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        else cfg["alerts"] = "1"
    }
}

@Composable internal fun Rig.ConnectionAlerts() {
    val enable = enableAlerts()
    if (!trying || cfg.yes("alertIntroSeen") || cfg["alerts"].isNotBlank()) return
    fun skip() { cfg["alertIntroSeen"] = "1" }
    AlertDialog(
        onDismissRequest = { skip() },
        title = { Text(tr("开启观测提醒？","Enable observing alerts?")) },
        text = { Text(tr("连接已开始。开启后，断线、丢星或拍摄异常时可收到系统通知。跳过不影响拍摄，稍后可在「开拍检查」中开启。",
            "Connection started. Get notifications for disconnects, lost guide stars and capture errors. Skip to continue without alerts or enable them later in Preflight.")) },
        confirmButton = { TextButton(onClick = enable) { Text(tr("开启提醒","Enable alerts")) } },
        dismissButton = { TextButton(onClick = { skip() }) { Text(tr("暂时跳过","Skip for now")) } }
    )
}

@Composable internal fun Rig.AlertPreflight() {
    val allowed = systemNotificationsEnabled()
    val on = cfg.yes("alerts")
    val status = when {
        !allowed -> tr("系统未允许通知","Blocked by Android")
        !on -> tr("应用内未开启","Off in app")
        else -> tr("已允许并开启","Allowed and on")
    }
    var expanded by remember { mutableStateOf(false) }
    Key((if (allowed && on) "✓ " else "· ") + tr("观测提醒","Alerts") + "    /    " + status + if(expanded) "  ▾" else "  ›",
        Modifier.fillMaxWidth()) { expanded = !expanded }
    if (expanded) AlertOptions()
}

@Composable internal fun Rig.AlertOptions(){
    val allowed = systemNotificationsEnabled()
    val enable = enableAlerts()
    Section(tr("异常提醒","SESSION ALERTS"))
    val active = cfg.yes("alerts") && allowed
    Key(if(active)tr("关闭系统提醒","Disable notifications") else tr("启用系统提醒","Enable notifications"),Modifier.fillMaxWidth()){
        if(active) cfg["alerts"]="0" else enable()
    }
    if (!allowed) {
        Label(tr("系统通知未开启。若未出现授权窗口，请在系统设置中允许通知，再启用提醒。","Notifications are blocked. If no prompt appears, allow notifications in Android settings and enable alerts here."), console.warning, lines=5)
        Key(tr("打开系统通知设置","Android notification settings"),Modifier.fillMaxWidth()) {
            val intent = Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, app.packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { app.startActivity(intent) }.onFailure { log(tr("请从系统设置打开应用通知","Open app notifications from Android settings")) }
        }
    }
    Toggle("sound",tr("提示音","Sound"));Toggle("vibrate",tr("振动","Vibrate"))
    Label(tr("同类告警每分钟最多一次。声音、振动受系统设置控制。","One alert per type per minute. Sound and vibration depend on Android."),dim,lines=4)
    Key(tr("测试提醒","Test alert"), enabled=active){alarms.raise("TEST",tr("观测提醒测试","Alert test"))}
}
@Composable internal fun Rig.Alerts(nav:(Int)->Unit){
    Sheet(tr("异常与恢复","Alerts & recovery"),{alarms.show=false}){
        Label(if(online)"INDI · ON" else if(trying)tr("断开 · 正在重连","Disconnected · retrying") else "INDI · OFF",accent)
        Label(tr("核对相机、指向、导星及文件。重连后计划保持暂停。确认未知曝光后，回到计划手动继续。","Check camera, position, guider and files. Reconnection does not resume a plan. Reconcile unknown exposures first."),lines=5)
        if(external)Label(phdStatus(),console.warning,lines=3)
        steps.filter {it.pending}.forEach {s->QueueCard(s,!busy&&!guiding)}
        Line {
            listOf(0,5,7,6).forEach {i->Key(tr(mapOf(0 to "设备",5 to "导星",7 to "图库",6 to "计划").getValue(i),mapOf(0 to "Rig",5 to "Guide",7 to "Files",6 to "Plan").getValue(i)),Modifier.weight(1f)){
                alarms.show=false;nav(i)
            }}
        }
        Key(tr("已读 · 不改变设备状态","Acknowledge only"),Modifier.fillMaxWidth()){alarms.acknowledge()}
        alarms.history.forEach {Label(it,lines=4)}
        AlertOptions()
    }
}
