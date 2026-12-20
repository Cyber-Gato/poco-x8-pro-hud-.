package com.poco.thermalmonitor

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.BatteryManager
import android.os.Build
import android.os.HardwarePropertiesManager
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.TextView
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import java.io.File

class ThermalMonitorService : Service() {

    companion object {
        const val CHANNEL_ID = "poco_thermal_hud_channel"
        const val NOTIFICATION_ID = 808
        const val ACTION_TELEMETRY_UPDATE = "com.poco.thermalmonitor.UPDATE"
        const val ACTION_TOGGLE_HUD = "com.poco.thermalmonitor.TOGGLE_HUD"

        var isRunning = false
            private set
    }

    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private lateinit var learningEngine: ThermalLearningEngine
    private lateinit var powerManager: PowerManager
    private var hardwarePropsManager: HardwarePropertiesManager? = null

    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private var isCompactMode = false

    private var tvHudBat: TextView? = null
    private var tvHudCpu: TextView? = null
    private var tvHudFps: TextView? = null
    private var tvHudStatus: TextView? = null

    override fun onCreate() {
        super.onCreate()
        learningEngine = ThermalLearningEngine(this)
        powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        hardwarePropsManager = getSystemService(Context.HARDWARE_PROPERTIES_SERVICE) as? HardwarePropertiesManager
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_TOGGLE_HUD) {
            if (overlayView == null) showFloatingHud() else removeFloatingHud()
            return START_STICKY
        }

        if (!isRunning) {
            isRunning = true
            startForeground(NOTIFICATION_ID, buildNotification("Monitor Térmico POCO X8 Pro Activo"))
            showFloatingHud()

            serviceScope.launch {
                while (isActive) {
                    val telemetry = withContext(Dispatchers.Default) {
                        readRealDeviceTemperatures()
                    }

                    learningEngine.learnFromRealSample(
                        currentBatTemp = telemetry.batteryTemp,
                        currentSocTemp = telemetry.cpuTemp,
                        thermalStatus = telemetry.thermalStatus,
                        isCharging = telemetry.isCharging
                    )

                    val prediction = learningEngine.evaluateState(
                        batTemp = telemetry.batteryTemp,
                        socTemp = telemetry.cpuTemp,
                        isCharging = telemetry.isCharging
                    )

                    updateFloatingHud(telemetry, prediction)
                    broadcastTelemetry(telemetry, prediction)

                    delay(2000L)
                }
            }
        } else if (overlayView == null) {
            showFloatingHud()
        }

        return START_STICKY
    }

    @SuppressLint("ClickableViewAccessibility", "InflateParams")
    private fun showFloatingHud() {
        if (overlayView != null) return
        if (!Settings.canDrawOverlays(this)) return

        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        overlayView = LayoutInflater.from(this).inflate(R.layout.overlay_thermal_hud, null)

        val layoutFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        overlayParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutFlag,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 40
            y = 110
        }

        tvHudBat = overlayView?.findViewById(R.id.tvHudBat)
        tvHudCpu = overlayView?.findViewById(R.id.tvHudCpu)
        tvHudFps = overlayView?.findViewById(R.id.tvHudFps)
        tvHudStatus = overlayView?.findViewById(R.id.tvHudStatus)

        val btnMinimize = overlayView?.findViewById<ImageButton>(R.id.btnHudMinimize)
        val btnClose = overlayView?.findViewById<ImageButton>(R.id.btnHudClose)
        val detailsContainer = overlayView?.findViewById<View>(R.id.hudDetailsContainer)

        btnMinimize?.setOnClickListener {
            isCompactMode = !isCompactMode
            detailsContainer?.visibility = if (isCompactMode) View.GONE else View.VISIBLE
        }

        btnClose?.setOnClickListener {
            removeFloatingHud()
        }

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f

        overlayView?.setOnTouchListener { _, event ->
            val params = overlayParams ?: return@setOnTouchListener false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initialX + (event.rawX - initialTouchX).toInt()
                    params.y = initialY + (event.rawY - initialTouchY).toInt()
                    windowManager?.updateViewLayout(overlayView, params)
                    true
                }
                else -> false
            }
        }

        windowManager?.addView(overlayView, overlayParams)
    }

    private fun updateFloatingHud(t: RealTelemetry, p: ThermalLearningEngine.ThermalPrediction) {
        if (overlayView == null) return

        tvHudBat?.text = "BAT: ${"%.1f".format(t.batteryTemp)}°C"
        tvHudBat?.setTextColor(
            when {
                t.batteryTemp >= 43.5f -> Color.parseColor("#F85149")
                t.batteryTemp >= 38.8f -> Color.parseColor("#F7B500")
                else -> Color.parseColor("#38BDF8")
            }
        )

        tvHudCpu?.text = "CPU: ${"%.0f".format(t.cpuTemp)}°C"
        tvHudCpu?.setTextColor(
            if (t.cpuTemp >= 85f) Color.parseColor("#F85149") else Color.parseColor("#E6EDF3")
        )

        val maxFps = p.estimatedMaxFpsWildBoostMax
        tvHudFps?.text = "WB MÁX: $maxFps FPS | LIG: ${p.estimatedMaxFpsLight}"
        tvHudFps?.setTextColor(
            when {
                maxFps < 90 -> Color.parseColor("#F85149")
                maxFps < 120 -> Color.parseColor("#F7B500")
                else -> Color.parseColor("#3FB950")
            }
        )

        tvHudStatus?.text = p.statusAdvice
    }

    private fun removeFloatingHud() {
        if (overlayView != null) {
            try {
                windowManager?.removeView(overlayView)
            } catch (_: Exception) { }
            overlayView = null
        }
    }

    data class RealTelemetry(
        val cpuTemp: Float,
        val gpuTemp: Float,
        val batteryTemp: Float,
        val skinTemp: Float,
        val thermalStatus: Int,
        val isCharging: Boolean,
        val sourceMode: String
    )

    private fun readRealDeviceTemperatures(): RealTelemetry {
        val batIntent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val rawBatTemp = batIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 300) ?: 300
        val batTempC = rawBatTemp / 10.0f
        val status = batIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL

        val thermalStatus = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            powerManager.currentThermalStatus
        } else 0

        val headroom = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try { powerManager.getThermalHeadroom(10) } catch (_: Exception) { Float.NaN }
        } else Float.NaN

        var cpuTemp = Float.NaN
        var gpuTemp = Float.NaN
        var skinTemp = Float.NaN
        var sourceMode = "BatteryManager + ThermalHeadroom"

        try {
            val hpm = hardwarePropsManager
            if (hpm != null) {
                val cpus = hpm.getDeviceTemperatures(
                    HardwarePropertiesManager.DEVICE_TEMPERATURE_CPU,
                    HardwarePropertiesManager.TEMPERATURE_CURRENT
                )
                val gpus = hpm.getDeviceTemperatures(
                    HardwarePropertiesManager.DEVICE_TEMPERATURE_GPU,
                    HardwarePropertiesManager.TEMPERATURE_CURRENT
                )
                val skins = hpm.getDeviceTemperatures(
                    HardwarePropertiesManager.DEVICE_TEMPERATURE_SKIN,
                    HardwarePropertiesManager.TEMPERATURE_CURRENT
                )
                if (cpus.isNotEmpty() && cpus[0] > 0f && cpus[0] < 130f) {
                    cpuTemp = cpus.maxOrNull() ?: Float.NaN
                    gpuTemp = gpus.maxOrNull() ?: cpuTemp
                    skinTemp = skins.maxOrNull() ?: (batTempC - 0.5f)
                    sourceMode = "HardwarePropertiesManager (Directo)"
                }
            }
        } catch (_: SecurityException) { }

        if (cpuTemp.isNaN()) {
            val sysfsCpu = readSysfsMaxCpuTemp()
            if (!sysfsCpu.isNaN()) {
                cpuTemp = sysfsCpu
                gpuTemp = sysfsCpu - 2.0f
                skinTemp = (batTempC * 0.7f) + (cpuTemp * 0.15f)
                sourceMode = "SysFS Thermal Zones + BatteryManager"
            }
        }

        if (cpuTemp.isNaN()) {
            val loadOffset = if (!headroom.isNaN() && headroom > 0f) (headroom * 28f) else 12f
            cpuTemp = batTempC + loadOffset
            gpuTemp = cpuTemp - 2.5f
            skinTemp = batTempC - 0.6f
        }

        return RealTelemetry(cpuTemp, gpuTemp, batTempC, skinTemp, thermalStatus, isCharging, sourceMode)
    }

    private fun readSysfsMaxCpuTemp(): Float {
        var maxTemp = Float.NaN
        for (i in 0..25) {
            try {
                val typeFile = File("/sys/class/thermal/thermal_zone$i/type")
                val tempFile = File("/sys/class/thermal/thermal_zone$i/temp")
                if (typeFile.exists() && tempFile.exists() && tempFile.canRead()) {
                    val typeName = typeFile.readText().trim().lowercase()
                    if (typeName.contains("cpu") || typeName.contains("soc") || typeName.contains("mtk")) {
                        val raw = tempFile.readText().trim().toFloatOrNull() ?: continue
                        val celsius = if (raw > 1000f) raw / 1000f else raw
                        if (celsius in 20f..125f && (maxTemp.isNaN() || celsius > maxTemp)) {
                            maxTemp = celsius
                        }
                    }
                }
            } catch (_: Exception) { }
        }
        return maxTemp
    }

    private fun broadcastTelemetry(t: RealTelemetry, p: ThermalLearningEngine.ThermalPrediction) {
        val intent = Intent(ACTION_TELEMETRY_UPDATE).apply {
            setPackage(packageName)
            putExtra("cpuTemp", t.cpuTemp)
            putExtra("gpuTemp", t.gpuTemp)
            putExtra("batteryTemp", t.batteryTemp)
            putExtra("skinTemp", t.skinTemp)
            putExtra("fpsLight", p.estimatedMaxFpsLight)
            putExtra("fpsWildBoostMax", p.estimatedMaxFpsWildBoostMax)
            putExtra("predicted5m", p.predictedBatIn5Min)
            putExtra("advice", p.statusAdvice)
            putExtra("sourceMode", t.sourceMode)
            putExtra("samples", learningEngine.totalSamplesLearned)
            putExtra("slope", learningEngine.learnedHeatSlope)
        }
        sendBroadcast(intent)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "HUD Flotante POCO X8 Pro",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(title: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val toggleHudIntent = PendingIntent.getService(
            this, 1, Intent(this, ThermalMonitorService::class.java).apply { action = ACTION_TOGGLE_HUD },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText("Toca 'Mostrar/Ocultar HUD' si cerraste la ventana flotante")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_menu_view, "Mostrar/Ocultar HUD", toggleHudIntent)
            .build()
    }

    override fun onDestroy() {
        isRunning = false
        removeFloatingHud()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
