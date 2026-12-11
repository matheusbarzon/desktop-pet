package com.desktoppet

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.BatteryManager
import android.util.Log
import android.view.Surface
import kotlin.math.sqrt

/**
 * Sensores de baixo consumo. Usa os sensores de fusão do Android (gravity e linear_acceleration,
 * que no Moto G5 combinam acelerômetro e giroscópio); sem eles, separa gravidade e sacudida
 * do acelerômetro com um filtro passa-baixa. A luz é opcional.
 * Callbacks chegam na main thread e o loop de render lê os campos.
 */
class SensorHub(context: Context) : SensorEventListener {

    private val appContext = context.applicationContext
    private val sensorManager = appContext.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val accelerometer: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val gravitySensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY)
    private val linearSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
    private val lightSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_LIGHT)
    private val proximitySensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_PROXIMITY)
    private val gyroscope: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

    /** Sem os sensores de fusão, gravidade e sacudida saem do acelerômetro filtrado. */
    private val useFusion = gravitySensor != null && linearSensor != null

    val hasGravity get() = useFusion || accelerometer != null
    val hasLightSensor get() = lightSensor != null
    val hasProximity get() = proximitySensor != null
    val hasGyroscope get() = gyroscope != null
    val source get() = if (useFusion) "gravity + linear_acceleration" else "acelerômetro filtrado"

    // Gravidade nos eixos do aparelho (retrato natural: x direita, y cima), como o acelerômetro
    // a mede em repouso: +9,8 no eixo que aponta para cima.
    @Volatile var gravityX = 0f; private set
    @Volatile var gravityY = 9.81f; private set
    @Volatile var gravityZ = 0f; private set
    @Volatile var lux = Float.NaN; private set
    /** Algo perto do sensor de proximidade (mão sobre o topo do aparelho). */
    @Volatile var near = false; private set
    @Volatile var battery = 1f; private set
    @Volatile var charging = false; private set
    /** Rotação da tela (Surface.ROTATION_*), atualizada pela View quando a superfície muda. */
    @Volatile var displayRotation = Surface.ROTATION_0

    private val shakeLock = Any()
    private var shakePeak = 0f
    private val rotationLock = Any()
    private var rotationSum = 0f
    private var lastGyroNanos = 0L

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = readBattery(intent)
    }

    fun start() {
        if (useFusion) {
            sensorManager.registerListener(this, gravitySensor, SensorManager.SENSOR_DELAY_GAME)
            sensorManager.registerListener(this, linearSensor, SensorManager.SENSOR_DELAY_GAME)
        } else {
            accelerometer?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        }
        lightSensor?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
        proximitySensor?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
        gyroscope?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        lastGyroNanos = 0L
        appContext.registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let(::readBattery)
    }

    fun stop() {
        sensorManager.unregisterListener(this)
        runCatching { appContext.unregisterReceiver(batteryReceiver) }
    }

    /** Maior aceleração sem a gravidade desde a última leitura (m/s²). */
    fun takeShakePeak(): Float = synchronized(shakeLock) { shakePeak.also { shakePeak = 0f } }

    /** Quanto o aparelho girou (rad, qualquer eixo) desde a última leitura. */
    fun takeRotation(): Float = synchronized(rotationLock) { rotationSum.also { rotationSum = 0f } }

    /**
     * Gravidade em coordenadas de tela (x direita, y baixo), já considerando a rotação.
     * Escreve em [out] = (x, y).
     */
    fun screenGravity(out: FloatArray) {
        // A leitura é a reação à gravidade; o vetor "para baixo" é o oposto.
        val downX = -gravityX
        val downY = -gravityY
        when (displayRotation) {
            // 90°: topo do aparelho à esquerda, lateral direita para cima.
            Surface.ROTATION_90 -> { out[0] = -downY; out[1] = -downX }
            Surface.ROTATION_180 -> { out[0] = -downX; out[1] = downY }
            Surface.ROTATION_270 -> { out[0] = downY; out[1] = downX }
            else -> { out[0] = downX; out[1] = -downY }
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_GRAVITY -> {
                gravityX = event.values[0]; gravityY = event.values[1]; gravityZ = event.values[2]
            }
            Sensor.TYPE_LINEAR_ACCELERATION -> {
                recordShake(event.values[0], event.values[1], event.values[2])
            }
            Sensor.TYPE_ACCELEROMETER -> {
                val x = event.values[0]; val y = event.values[1]; val z = event.values[2]
                val follow = 0.12f
                gravityX += (x - gravityX) * follow
                gravityY += (y - gravityY) * follow
                gravityZ += (z - gravityZ) * follow
                recordShake(x - gravityX, y - gravityY, z - gravityZ)
            }
            Sensor.TYPE_LIGHT -> lux = event.values[0]
            Sensor.TYPE_PROXIMITY -> near = event.values[0] < event.sensor.maximumRange
            Sensor.TYPE_GYROSCOPE -> {
                val previous = lastGyroNanos
                lastGyroNanos = event.timestamp
                if (previous == 0L) return
                val dt = ((event.timestamp - previous) / 1e9f).coerceIn(0f, 0.1f)
                val x = event.values[0]; val y = event.values[1]; val z = event.values[2]
                val speed = sqrt(x * x + y * y + z * z)
                // Ignora o ruído de repouso: só conta giro de verdade.
                if (speed > 0.6f) synchronized(rotationLock) { rotationSum += speed * dt }
            }
        }
    }

    private fun recordShake(x: Float, y: Float, z: Float) {
        val magnitude = sqrt(x * x + y * y + z * z)
        synchronized(shakeLock) { if (magnitude > shakePeak) shakePeak = magnitude }
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit

    private fun readBattery(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        if (level >= 0 && scale > 0) battery = level / scale.toFloat()
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
    }

    /** Todos os sensores do aparelho, uma linha por sensor (decisão 2 do doc). */
    fun describeAllSensors(): List<String> =
        sensorManager.getSensorList(Sensor.TYPE_ALL).map { "${it.stringType.substringAfterLast('.')}: ${it.name}" }

    fun logAllSensors() {
        Log.i(TAG, "Sensores disponíveis:")
        describeAllSensors().forEach { Log.i(TAG, "  $it") }
        Log.i(TAG, "Movimento: $source · luz=$hasLightSensor " +
            "giroscópio=$hasGyroscope proximidade=$hasProximity")
    }

    companion object { const val TAG = "DesktopPet" }
}
