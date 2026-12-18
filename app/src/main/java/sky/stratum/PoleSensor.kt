package sky.stratum

import android.hardware.*
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import kotlin.math.*

internal enum class Compass { WAITING, ABSENT, DISTURBED, VERTICAL, ACTIVE }
internal data class PoleReading(
    val aim: PoleAim? = null,
    val compass: Compass = Compass.WAITING,
    val measuredUt: Double? = null,
    val expectedUt: Double? = null,
)

private class PoleListener(
    private val manager: SensorManager, private val lat: Double?, lon: Double?,
    private val edge: Int, private val rotation: () -> Int, private val publish: (PoleReading) -> Unit
) : SensorEventListener {
    private val field = if (lat != null && lon != null)
        GeomagneticField(lat.toFloat(), lon.toFloat(), 0f, System.currentTimeMillis()) else null
    private val expected = field?.let { expectedMicrotesla(it.fieldStrength) }
    private var measured: Double? = null
    private var aim: PoleAim? = null
    private var compass = Compass.WAITING

    private fun emit() = publish(PoleReading(aim, compass, measured, expected))

    private fun hideHeading() {
        aim = aim?.copy(azimuth = null, clockwise = null)
        if (aim != null) compass = Compass.DISTURBED
    }

    private val matrix = FloatArray(9)
    private val magnetic = FloatArray(3)
    private var magneticAt = 0L
    private var last = 0L
    private var fieldOk = false
    private var hasMagnet = false

    fun start() {
        fun listen(type: Int) = manager.getDefaultSensor(type)?.let {
            manager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        } == true
        hasMagnet = listen(Sensor.TYPE_MAGNETIC_FIELD)
        if (field == null) {
            if (!hasMagnet) compass = Compass.ABSENT
        } else if (!(hasMagnet && listen(Sensor.TYPE_ROTATION_VECTOR)) &&
            !listen(Sensor.TYPE_GRAVITY) && !listen(Sensor.TYPE_ACCELEROMETER)) {
            compass = Compass.ABSENT
        }
        emit()
    }

    fun stop() {
        manager.unregisterListener(this)
        magneticAt = 0
        last = 0
        measured = null
        fieldOk = false
        aim = null
        compass = Compass.WAITING
        emit()
    }

    fun expire() {
        val now = SystemClock.elapsedRealtimeNanos()
        if (magneticAt != 0L && now - magneticAt >= 1_000_000_000L) {
            magneticAt = 0
            measured = null
            fieldOk = false
            hideHeading()
        }
        if (last != 0L && now - last > 2_000_000_000L) {
            last = 0
            aim = null
            compass = Compass.WAITING
        }
        emit()
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit

    override fun onSensorChanged(event: SensorEvent) {
        val v = event.values
        if (event.sensor.type == Sensor.TYPE_MAGNETIC_FIELD) {
            v.copyInto(magnetic, endIndex = 3)
            magneticAt = event.timestamp
            val strength = vectorMagnitude(magnetic)
            measured = strength.takeIf { it.isFinite() }
            fieldOk = expected != null && usableField(strength, expected, event.accuracy)
            if (!fieldOk) hideHeading()
            emit()
            return
        }
        if (lat == null || field == null) return
        last = event.timestamp
        val (column, sign) = screenAxis(rotation(), edge)
        val up: Double
        val valid: Boolean
        if (event.sensor.type == Sensor.TYPE_ROTATION_VECTOR) {
            SensorManager.getRotationMatrixFromVector(matrix, v)
            up = matrix[6 + column].toDouble() * sign
            val uncertainty = v.getOrNull(4)
            valid = event.accuracy >= SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM &&
                (uncertainty == null || uncertainty < 0 || uncertainty <= Math.toRadians(10.0))
        } else {
            val magnitude = vectorMagnitude(v)
            if (magnitude !in 8.8..10.8) {
                aim = null
                compass = Compass.WAITING
                emit()
                return
            }
            up = v[column] * sign / magnitude
            valid = SensorManager.getRotationMatrix(matrix, null, v, magnetic)
        }
        val trusted = hasMagnet && fieldOk && valid && magneticAt != 0L && abs(last - magneticAt) < 1_000_000_000L
        aim = poleAim(lat, field.declination.toDouble(), up,
            if (trusted) matrix[column].toDouble() * sign else null,
            if (trusted) matrix[3 + column].toDouble() * sign else null)
        compass = when {
            !hasMagnet -> Compass.ABSENT
            !trusted -> Compass.DISTURBED
            aim?.azimuth == null -> Compass.VERTICAL
            else -> Compass.ACTIVE
        }
        emit()
    }
}

@Composable
internal fun Rig.poleReading(lat: Double?, lon: Double?, edge: Int): PoleReading {
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var reading by remember(lat, lon, edge) { mutableStateOf(PoleReading()) }
    val listener = remember(lat, lon, edge, view) {
        PoleListener(app.getSystemService(SensorManager::class.java), lat, lon, edge,
            { view.display?.rotation ?: 0 }) { reading = it }
    }
    DisposableEffect(listener, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> listener.start()
                Lifecycle.Event.ON_PAUSE -> listener.stop()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            listener.stop()
        }
    }
    LaunchedEffect(listener) {
        while (true) {
            delay(500)
            listener.expire()
        }
    }
    return reading
}
