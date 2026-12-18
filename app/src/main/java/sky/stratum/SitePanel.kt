package sky.stratum

import android.Manifest.permission.ACCESS_COARSE_LOCATION
import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.location.Location
import android.location.LocationManager
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.core.location.LocationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.Locale
import kotlin.coroutines.resume
import kotlinx.coroutines.*

internal fun siteCoordinates(lat: Double, lon: Double, ageMs: Long): Pair<String, String>? {
    if (lat !in -90.0..90.0 || lon !in -180.0..180.0 || ageMs !in 0..30000L) return null
    return "%.6f".format(Locale.US, lat) to "%.6f".format(Locale.US, lon)
}

private suspend fun Rig.currentFix(): Location? {
    val manager = app.getSystemService(LocationManager::class.java)
    val precise = app.checkSelfPermission(ACCESS_FINE_LOCATION) == PERMISSION_GRANTED
    val provider = when {
        !manager.isLocationEnabled -> error(tr("请打开系统定位", "Turn on location in Android settings"))
        precise && manager.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
        manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
        !precise -> error(tr("请授权精确位置，或手动输入", "Allow precise location or enter coordinates"))
        else -> error(tr("没有可用的定位服务", "No location provider available"))
    }
    return suspendCancellableCoroutine { result ->
        val cancel = CancellationSignal()
        result.invokeOnCancellation { cancel.cancel() }
        LocationManagerCompat.getCurrentLocation(manager, provider, cancel, app.mainExecutor) {
            result.resume(it)
        }
    }
}

@Composable
fun Rig.SitePanel() {
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var job by remember { mutableStateOf<Job?>(null) }
    var fix by remember { mutableStateOf<Location?>(null) }
    var message by remember { mutableStateOf("") }
    val free = !busy && !guiding
    fun locate() {
        if (busy || guiding || job != null) return
        message = ""
        job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val point = withTimeoutOrNull(35000) { currentFix() }
                if (point == null || siteCoordinates(point.latitude, point.longitude,
                        (SystemClock.elapsedRealtimeNanos() - point.elapsedRealtimeNanos) / 1000000) == null)
                    message = tr("未取得新位置，请到开阔处重试或手动输入", "No fresh fix. Retry outdoors or enter coordinates.")
                else fix = point
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = if (e is IllegalStateException) e.message.orEmpty()
                    else tr("定位失败，可手动输入", "Location unavailable. Enter coordinates manually.")
            } finally {
                job = null
            }
        }
        job?.start()
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (it.values.any { granted -> granted }) locate()
        else message = tr("未授权定位，可手动输入或在系统设置中授权",
            "Location denied. Enter coordinates or grant permission in Android settings.")
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) job?.cancel()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(free) {
        if (!free) {
            job?.cancel()
            fix = null
        }
    }
    Section(tr("观测地点", "SITE"))
    Line {
        Field("lat", tr("纬度 °", "Latitude °"), Modifier.weight(1f), free && job == null)
        Field("lon", tr("东经 °", "Longitude E °"), Modifier.weight(1f), free && job == null)
    }
    Key(if (job == null) tr("用本机 GPS 定位", "Use device GPS") else tr("定位中 · 取消", "Locating · Cancel"),
        Modifier.fillMaxWidth(), enabled = free) {
        if (job != null) job?.cancel()
        else if (app.checkSelfPermission(ACCESS_FINE_LOCATION) == PERMISSION_GRANTED ||
            app.checkSelfPermission(ACCESS_COARSE_LOCATION) == PERMISSION_GRANTED) locate()
        else permission.launch(arrayOf(ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION))
    }
    Label(message.ifEmpty { tr("南纬、西经填负数。仅更新本机观测地点。", "South and west are negative. Updates this app only.") },
        if (message.isEmpty()) dim else console.warning, 12, lines = 4)
    fix?.let { point ->
        val (lat, lon) = requireNotNull(siteCoordinates(point.latitude, point.longitude, 0))
        val accuracy = if (point.hasAccuracy()) "  ±${point.accuracy.toDouble().f(1)} m" else ""
        AlertDialog(
            onDismissRequest = { fix = null },
            title = { Text(tr("使用此观测地点？", "Use this site?")) },
            text = { Text("${point.provider?.uppercase(Locale.US)}$accuracy\n" +
                tr("纬度 $lat°\n东经 $lon°\n请确认本机与设备在同一地点。",
                    "Latitude $lat°\nLongitude E $lon°\nVerify this device is at the observing site.")) },
            confirmButton = { TextButton(enabled = free, onClick = {
                if (!busy && !guiding) {
                    cfg.setSite(lat, lon)
                    message = ""
                }
                fix = null
            }) { Text(tr("使用坐标", "Use coordinates")) } },
            dismissButton = { TextButton({ fix = null }) { Text(tr("取消", "Cancel")) } },
        )
    }
    Field("minAlt", tr("最低高度角 °", "Altitude limit °"))
}
