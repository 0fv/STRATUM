package sky.stratum

import android.net.Uri
import androidx.compose.runtime.*
import androidx.room.*
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.time.*
import org.json.JSONArray
import org.json.JSONObject

internal fun Photo.key31()=digest(listOf(uri,name,time,bytes).joinToString("|"))
internal fun observationNight(time:Long)=Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault())
    .toLocalDateTime().minusHours(12).toLocalDate().toString()
internal fun classifyFrame(type:String,name:String):Int {
    val h=type.ifBlank { name.substringBeforeLast('.').replace(Regex("(?i)offset[-_ ]?[0-9]+"),"") }.uppercase()
    return when {
        "DARK" in h && "FLAT" in h || "暗平场" in h ->4
        "BIAS" in h || "OFFSET" in h || "偏置" in h ->2
        "DARK" in h || "暗场" in h ->1
        "FLAT" in h || "平场" in h ->3
        "LIGHT" in h || "亮场" in h || h.startsWith("SER-")->0
        else -> -1
    }
}

@Entity
internal data class Entry31(
    @PrimaryKey val id:String, val name:String, val stamp:Long, val bytes:Long, val uri:String,
    val taken:Long, val night:String, val target:String, val kind:Int, val exposure:Double,
    val filter:String="", val camera:String="", val device:String="", val cooling:String="",
    val gain:String="", val offset:String="", val temp:Double?=null, val setpoint:String="",
    val shape:String="", val bin:String="", val roi:String="", val cfa:String="", val optical:String="",
    val angle:Double?=null, val mark:Int=0, val iso:Boolean=false, val review:Boolean=false,
    @ColumnInfo(defaultValue="''") val sensorFormat:String=""
){
    fun product()=name.startsWith("Deep-")||name.startsWith("Integrated-")||name.startsWith("LiveRGB-")
    fun photo()=Photo(name,stamp,bytes,uri.takeIf(String::isNotEmpty)?.let(Uri::parse))
    fun series()=listOf(kind,sensorFormat.trim().uppercase(),camera,device,cooling,gain,iso,offset,shape,bin,roi,cfa,
        if(kind==2)0.0 else exposure,if(kind==1||kind==4)listOf(setpoint.numberKey(),temp!=null) else null,
        if(kind==3||kind==0)listOf(filter,optical,angle,night) else if(cooling!="C"&&kind in listOf(1,4))night else "")
    fun json()=JSONObject().apply{
        put("taken",taken);put("night",night);put("device",device);put("cooling",cooling);put("optical",optical)
        put("angle",angle);put("iso",iso);put("setpoint",setpoint);put("temp",temp);put("gain",gain)
        put("offset",offset);put("filter",filter);put("camera",camera);put("sensorFormat",sensorFormat)
    }
}
@Entity
internal data class OpticLog(@PrimaryKey val id:String,val device:String,val at:Long,val reason:String)
@Dao
internal interface CatalogDao {
    @Query("SELECT * FROM Entry31") fun rows():List<Entry31>
    @Insert(onConflict=OnConflictStrategy.REPLACE) fun put(list:List<Entry31>)
    @Insert fun log(row:OpticLog)
    @Query("SELECT * FROM OpticLog ORDER BY at DESC LIMIT 30") fun history():List<OpticLog>
}
@Database(entities=[Entry31::class,OpticLog::class],version=2,exportSchema=false)
internal abstract class Catalog31:RoomDatabase(){ abstract fun catalog():CatalogDao }

internal class Archive(val rig:Rig){
    val db by lazy { Room.databaseBuilder(rig.app,Catalog31::class.java,"catalog31.db").addMigrations(
        object:androidx.room.migration.Migration(1,2){
            override fun migrate(db:androidx.sqlite.db.SupportSQLiteDatabase){
                db.execSQL("ALTER TABLE Entry31 ADD COLUMN sensorFormat TEXT NOT NULL DEFAULT ''")
            }
        }).build().catalog() }
    private val lock=Mutex()
    var entries by mutableStateOf<Map<String,Entry31>>(emptyMap())
    var history by mutableStateOf(emptyList<OpticLog>())
    var scanning by mutableStateOf(false)
    var warning by mutableStateOf("")
    var revision by mutableIntStateOf(0)
    val prefs=rig.app.getSharedPreferences("archive31",0)
    fun setting(key:String,default:String="")=prefs.getString(key,default).orEmpty()
    fun set(key:String,value:String){prefs.edit().putString(key,value).apply();revision++}
    fun device()=setting("id."+rig.cam)
    fun opticsChange(reason:String){
        val dev=device()
        val at=System.currentTimeMillis()
        val row=OpticLog("$at-"+digest(dev),dev,at,reason)
        set("optics."+dev,row.id)
        rig.scope.launch { lock.withLock { db.log(row);val rows=db.history();Snapshot.withMutableSnapshot { history=rows } } }
    }
    fun captureInfo(step:Step?):JSONObject {
        val dev=device()
        val recipe=step?.recipe()
        val cooler=rig.get(rig.cam,"CCD_COOLER")
        val cooled=when{
            cooler?.on("COOLER_OFF")==true -> "U"
            cooler?.on("COOLER_ON")==true -> "C"
            else ->setting("cool."+dev)
        }
        val sensor=recipe?.get("sensorFormat").orEmpty().ifBlank{
            val property=rig.get(rig.cam,"CCD_CAPTURE_FORMAT")
            property?.fields?.keys?.singleOrNull{property.on(it)}?.let{key->
                property.labels[key]?.takeIf{it.isNotBlank()}?:key.removePrefix("FORMAT_")
            }.orEmpty()
        }
        return JSONObject().put("device",dev).put("cooling",cooled).put("sensorFormat",sensor)
            .put("optical",setting("optics."+dev)).put("setpoint",recipe?.get("temp"))
            .put("angle",rig.get(rig.cfg["rotator"],"ABS_ROTATOR_ANGLE")?.fields?.get("ANGLE")?.toDoubleOrNull())
            .put("temp",rig.get(rig.cam,"CCD_TEMPERATURE")?.fields?.get("CCD_TEMPERATURE_VALUE")?.toDoubleOrNull())
            .put("gain",recipe?.get("gain").orEmpty().ifBlank {recipe?.get("iso").orEmpty()})
            .put("iso",!recipe?.get("iso").isNullOrBlank())
    }
    private fun read(p:Photo):Entry31 {
        val raw=File(p.name).isRaw()
        val h=if(raw)emptyMap() else runCatching {
            (if(p.uri==null) File(rig.dir,p.name).inputStream() else requireNotNull(rig.app.contentResolver.openInputStream(p.uri))).use(::fitsHeader)
        }.getOrDefault(emptyMap())
        val hint=rig.app.getSharedPreferences("deepFrames",0).getString(p.name,null)?.let {runCatching {JSONArray(it)}.getOrNull()}
        val snap=hint?.optJSONObject(7)
        val trusted=snap?.optString("key")==(p.uri?.toString()?:p.key31()) || snap==null&&p.uri==null
        val info=hint?.takeIf { trusted }
        val a=info?.optJSONObject(7)?:JSONObject()
        val date=h["DATE-OBS"].orEmpty()
        val time=runCatching{Instant.parse(if(date.endsWith("Z"))date else date+"Z").toEpochMilli()}.getOrDefault(p.time)
        val shape=if(h["NAXIS1"]!=null)listOf(h["NAXIS1"],h["NAXIS2"],h["NAXIS3"]?:"1").joinToString("×") else ""
        val kind=classifyFrame(info?.optString(1).orEmpty().ifBlank{h["IMAGETYP"]?:h["FRAME"].orEmpty()},p.name)
        return Entry31(p.key31(),p.name,p.time,p.bytes,p.uri?.toString().orEmpty(),time,observationNight(time),
            h["OBJECT"]?.takeIf{it.isNotBlank()}?:info?.optString(0)?:p.name.replaceFirst(Regex("^I-[0-9a-f]{8}_"),"").substringBefore('_').substringBefore('.'),
            kind,(info?.optString(2)?:h["EXPTIME"]?:h["EXPOSURE"])?.toDoubleOrNull()?:0.0,
            h["FILTER"]?:info?.optString(3).orEmpty(),h["INSTRUME"]?:h["CAMERA"]?:info?.optString(5).orEmpty(),
            a.optString("device").ifBlank{h["SERIALNO"]?:h["CAMSER"].orEmpty()},a.optString("cooling"),
            h["GAIN"]?:h["ISOSPEED"]?:a.optString("gain"),h["OFFSET"]?:h["CCD-OFFS"]?:info?.optString(6).orEmpty(),
            (h["CCD-TEMP"]?:a.optString("temp")).toDoubleOrNull()?.takeIf{it.isFinite()},h["SET-TEMP"]?:a.optString("setpoint"),shape,
            if(shape.isEmpty())"" else (h["XBINNING"]?:"1")+"x"+(h["YBINNING"]?:"1"),
            if(shape.isEmpty())"" else (h["XORGSUBF"]?:"0")+","+(h["YORGSUBF"]?:"0"),
            h["BAYERPAT"]?.uppercase()?.replace("R","0")?.replace("G","1")?.replace("B","2")?:if(shape.isEmpty())"" else "MONO",a.optString("optical"),a.optString("angle").toDoubleOrNull(),
            iso=h.containsKey("ISOSPEED")&&!h.containsKey("GAIN")||a.optBoolean("iso"),review=needsReview(info?.optString(4).orEmpty()),sensorFormat=a.optString("sensorFormat"))
    }
    private var stamp31:Triple<List<File>,Uri?,Int>?=null
    suspend fun scan(force:Boolean=true)=withContext(Dispatchers.IO){
        lock.withLock{
            val fingerprint=Triple(rig.files,rig.photos.tree,rig.photos.revision)
            if(!force&&stamp31==fingerprint)return@withLock
            Snapshot.withMutableSnapshot { scanning=true;warning="" }
            try{
                val own=rig.files.map{ Photo(it.name,it.lastModified(),it.length()) }
                val tree=rig.photos.tree
                var issue=""
                val external=try{tree?.let(rig.photos::list).orEmpty()}catch(e:Exception){
                    issue=rig.tr("外部目录不可读，请检查授权","External directory unavailable");emptyList()
                }
                val old=db.rows().associateBy{it.id}
                val sorted=(own+external).sortedByDescending {it.time}
                val rows=linkedMapOf<String,Entry31>()
                val pending=mutableListOf<Entry31>()
                for(p in sorted){
                    ensureActive()
                    val key=p.key31()
                    val cached=old[key]
                    val e=if(cached==null)read(p).also {pending.add(it)}
                        else if(cached.sensorFormat.isBlank())rig.deep.recordedFormat(cached)?.let{fmt->
                            cached.copy(sensorFormat=fmt).also{pending.add(it)}
                        }?:cached else cached
                    rows[key]=e
                    if(pending.size>=64){db.put(pending);pending.clear();Snapshot.withMutableSnapshot { entries=rows.toMap() }}
                }
                if(pending.isNotEmpty())db.put(pending)
                val logs=db.history()
                Snapshot.withMutableSnapshot { entries=rows;history=logs;warning=issue }
                stamp31=if(issue.isEmpty())fingerprint else null
                val cache=File(rig.app.cacheDir,"wall31")
                val thumbs=cache.listFiles().orEmpty()
                if(thumbs.size>3000)thumbs.sortedByDescending{it.lastModified()}.drop(2500).forEach{it.delete()}
            }finally{Snapshot.withMutableSnapshot { scanning=false }}
        }
    }
    fun reviewed(name:String,review:Boolean){
        val keys=entries.values.filter{it.name==name&&it.review!=review}.map{it.id}.toSet()
        if(keys.isNotEmpty())edit(keys){it.copy(review=review)}
    }
    fun edit(ids:Set<String>,change:(Entry31)->Entry31){
        rig.scope.launch {
            lock.withLock {
                val updates=ids.mapNotNull {entries[it]?.let(change)}
                db.put(updates)
                Snapshot.withMutableSnapshot { entries=entries+updates.associateBy{it.id} }
            }
        }
    }
}

