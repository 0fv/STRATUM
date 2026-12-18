package sky.stratum

import android.app.*
import android.content.Intent
import android.os.*
import android.net.wifi.WifiManager
import androidx.compose.runtime.*
import androidx.room.*
import java.io.*
import java.util.Locale
import kotlinx.coroutines.*

@Entity
data class Step(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val ra: Double,
    val dec: Double,
    val seconds: Double,
    val total: Int,
    val filter: Int,
    val done: Int = 0,
    val pending: Boolean = false,
    @ColumnInfo(defaultValue = "''") val settings: String = "",
    @ColumnInfo(defaultValue = "0") val priority: Int = 0,
) {
    fun target() = Target(name, ra, dec)
}

@Dao
interface Steps {
    @Query("SELECT * FROM Step ORDER BY priority DESC, id") fun all(): List<Step>

    @Insert fun add(s: Step)

    @Insert fun addAll(rows: List<Step>)
    @Insert fun insertRows(rows:List<Step>):List<Long>

    @Update fun edit(s: Step)
    @Update fun editAll(rows:List<Step>)

    @Delete fun remove(s: Step)
}

@Database(entities = [Step::class], version = 2, exportSchema = false)
abstract class Store : RoomDatabase() {
    abstract fun steps(): Steps
}

val upgradeQueue = object : androidx.room.migration.Migration(1, 2) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE Step ADD COLUMN settings TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE Step ADD COLUMN priority INTEGER NOT NULL DEFAULT 0")
    }
}

class Sky : Application() {
    lateinit var rig: Rig

    override fun onCreate() {
        super.onCreate()
        rig = Rig(this)
    }
}

class Session : Service() {
    private var lock: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    @Suppress("DEPRECATION")
    private fun keepLegacyWifi(){
        // API 34 replaces HIGH_PERF with a screen-on-only lock. This is a
        // best-effort measure for older devices, never a Doze exemption.
        if(Build.VERSION.SDK_INT>=34)return
        wifi=runCatching {
            applicationContext.getSystemService(WifiManager::class.java)
                ?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF,"stratum:indi")
                ?.also { it.acquire() }
        }.getOrNull()
    }

    override fun onBind(i: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        val n = getSystemService(NotificationManager::class.java)
        n.createNotificationChannel(
            NotificationChannel("indi", "INDI", NotificationManager.IMPORTANCE_LOW)
        )
        val rig = (application as Sky).rig
        val open =
            PendingIntent.getActivity(
                this,
                1,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE,
            )
        startForeground(
            4,
            Notification.Builder(this, "indi")
                .setSmallIcon(R.drawable.mark)
                .setContentTitle("STRATUM  /  INDI")
                .setContentText(rig.tr("观测会话运行中", "Observing session active"))
                .setContentIntent(open)
                .setOngoing(true)
                .build(),
        )
        lock =
            getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "stratum:indi")
                .also { it.acquire() }
        keepLegacyWifi()
    }

    override fun onStartCommand(i: Intent?, flags: Int, id: Int) = START_NOT_STICKY

    override fun onDestroy() {
        wifi?.let { if(it.isHeld)it.release() }
        lock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }
}

class Settings(val app: Sky):CaptureFields {
    val prefs = app.getSharedPreferences("sky", 0)
    private val values = mutableStateMapOf<String, String>()

    init {
        prefs.all.forEach { (k, v) -> if (v is String) values[k] = v }
    }

    override operator fun get(k: String) =
        values[k]
            ?: when (k) {
                "lang" -> if (Locale.getDefault().language == "zh") "zh" else "en"
                "port" -> "7624"
                "webPort" -> "8624"
                "host" -> "192.168.1.100"
                "alignExp",
                "afExp",
                "polarExp",
                "exp" -> "2"
                "count" -> "5"
                "sound","vibrate","quick","stretchAuto","fastFits" -> "1"
                "captureFormat" -> if(values["fuji"]=="1") "RAW" else "AUTO"
                "colorMode" -> "AUTO"
                "engine" -> "INTERNAL"
                "phdPort" -> "4400"
                "upload" -> "BOTH"
                "scale" -> "2.0"
                "step" -> "100"
                "pulse" -> "800"
                "guideExp" -> "1"
                "minAlt" -> "20"
                "maxAlt" -> "90"
                "flipOffset" -> "0.25"
                "ditherEvery" -> "1"
                "ditherPx" -> DEFAULT_DITHER_PX
                "alignTol" -> "60"
                "driftLimit" -> "1.5"
                "gridX", "gridY" -> "1"
                "overlap" -> "20"
                "gridPA" -> "0"
                "paTravel" -> "30"
                "paTolerance" -> "0.5"
                "frameType" -> "LIGHT"
                "rank" -> "0"
                "paStep" -> "20"
                "paGoal" -> "2"
                "paPeriod" -> "2"
                "lat",
                "lon" -> ""
                "profile" -> "01"
                "width" -> "4656"
                "height" -> "3520"
                else -> ""
            }

    var stretch by mutableFloatStateOf(get("stretch").toFloatOrNull() ?: 1f)
        private set
    var dragging by mutableStateOf(false)
        private set

    fun previewStretch(value: Float) {
        dragging = true
        stretch = value
    }

    fun finishStretch(value: Float = stretch) {
        stretch = value
        dragging = false
        prefs.edit().putString("stretch", value.toString()).apply()
    }

    var deviceChange:(()->Unit)?=null
    override operator fun set(k: String, v: String) {
        if(k in listOf("host","port","profile","mount","cam","weather","lamp","cover","dome") && v!=get(k))deviceChange?.invoke()
        values[k] = v
        prefs.edit().putString(k, v).apply()
    }

    fun setSite(lat: String, lon: String) {
        values.putAll(mapOf("lat" to lat, "lon" to lon))
        prefs.edit().putString("lat", lat).putString("lon", lon).apply()
    }

    fun yes(k: String) = get(k) == "1"


    val profileKeys = listOf(
                "host",
                "port",
                "cam",
                "guide",
                "wheel",
                "mount",
                "focus",
                "lat",
                "lon",
                "scale",
                "mainFocal", "mainAperture", "guideFocal", "guideAperture", "guidePixelSize",
                "width",
                "height",
                "step",
                "pulse",
                "guideExp",
                "upload",
                "fuji","captureFormat","quick","stretchAuto","colorMode","pixelSize","fastFits",
                "engine","phdHost","phdPort","minAlt","maxAlt","haLimit","flipOffset",
                "paReversed","wormPeriod","raTrend","focusBase","filterOffsets","solveLimit","webPort","watchMount","waitMinutes","focusFlip","rejectDrift","rotator","weather","dome","cover","lamp","afExp","slack","ditherEvery","ditherPx",
                "setupSeconds","flipSeconds","retrySolve","optimizeNight","focusSlope","driftLimit","focusMinutes","focusTemp","focusHfr","guideHead","horizon",
            )
    fun names() = values.keys.filter { it.startsWith("p.") && it.endsWith(".cam") }
        .map { it.removePrefix("p.").removeSuffix(".cam") }.sortedByDescending { get("used.$it").toLongOrNull() ?: 0L }
    fun snapshot(name:String) = profileKeys.mapNotNull { k -> values["p.$name.$k"]?.let { k to it } }.toMap()
    override fun batch(changes:Map<String,String>, remove:Set<String>) {
        val editor=prefs.edit()
        remove.forEach { editor.remove(it) }
        changes.forEach { (k,v)-> editor.putString(k,v) }
        editor.apply()
        androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot {
            remove.forEach { values.remove(it) }
            values.putAll(changes)
        }
        if(changes.keys.any {it in profileKeys || it=="profile"})deviceChange?.invoke()
    }
    fun saveAs(name:String,data:Map<String,String>,old:String?=null) {
        require(validName(name) && "cam" in data && data.keys.all { it in profileKeys })
        val keys=(profileKeys.map { "p.$name.$it" } + if(old!=null)profileKeys.map { "p.$old.$it" }+"used.$old" else emptyList()).toSet()
        val map=data.mapKeys { "p.$name."+it.key }+("used.$name" to System.currentTimeMillis().toString())
        batch(if(old==get("profile"))map+("profile" to name) else map,keys)
    }
    fun profile(save:Boolean):Boolean {
        val name=get("profile")
        if(save){
            if(!validName(name))return false
            saveAs(name,profileKeys.associateWith {get(it)})
        } else {
            val source=snapshot(name)
            if("cam" !in source)return false
            val changes=profileKeys.associateWith { key -> source[key] ?: when(key){
                "captureFormat"->if(source["fuji"]=="1")"RAW" else "AUTO"
                "engine"->"INTERNAL"
                "ditherPx"->DEFAULT_DITHER_PX
                "host","port","scale","width","height","minAlt","maxAlt","step","pulse","guideExp","upload","flipOffset","driftLimit","ditherEvery","afExp","paStep","webPort","phdPort" -> get(key)
                else -> ""
            }}
            batch(changes+mapOf("skyRotate" to "0","used.$name" to System.currentTimeMillis().toString()))
        }
        return true
    }
}
