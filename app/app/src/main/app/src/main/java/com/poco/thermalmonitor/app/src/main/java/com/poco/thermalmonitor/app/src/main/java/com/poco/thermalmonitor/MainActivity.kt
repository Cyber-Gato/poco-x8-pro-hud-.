package com.poco.thermalmonitor

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.poco.thermalmonitor.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var learningEngine: ThermalLearningEngine

    private val overlayPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (Settings.canDrawOverlays(this)) {
            startThermalHudService()
        } else {
            Toast.makeText(this, "Permiso de ventana flotante denegado. Solo funcionará en notificación.", Toast.LENGTH_LONG).show()
            startThermalHudService()
        }
    }

    private val telemetryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != ThermalMonitorService.ACTION_TELEMETRY_UPDATE) return

            val cpu = intent.getFloatExtra("cpuTemp", 0f)
            val gpu = intent.getFloatExtra("gpuTemp", 0f)
            val bat = intent.getFloatExtra("batteryTemp", 0f)
            val skin = intent.getFloatExtra("skinTemp", 0f)
            val fpsLight = intent.getIntExtra("fpsLight", 120)
            val fpsMax = intent.getIntExtra("fpsWildBoostMax", 120)
            val pred5m = intent.getFloatExtra("predicted5m", bat)
            val advice = intent.getStringExtra("advice") ?: ""
            val source = intent.getStringExtra("sourceMode") ?: ""
            val samples = intent.getIntExtra("samples", 0)
            val slope = intent.getFloatExtra("slope", 1.0f)

            binding.tvBatTemp.text = "${"%.1f".format(bat)} °C"
            binding.tvCpuTemp.text = "${"%.1f".format(cpu)} °C (GPU: ${"%.1f".format(gpu)}°C)"
            binding.tvSkinTemp.text = "${"%.1f".format(skin)} °C"
            binding.tvFpsStatus.text = "Ligero: $fpsLight FPS  |  WildBoost Máx: $fpsMax FPS"
            binding.tvPrediction.text = "Predicción Bat. (5 min): ${"%.1f".format(pred5m)} °C"
            binding.tvAdvice.text = advice
            binding.tvAiStats.text = "Muestras aprendidas: $samples | Factor térmico: ${"%.2f".format(slope)}x
Fuente: $source"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        learningEngine = ThermalLearningEngine(this)
        requestNotificationPermissionIfNeeded()

        binding.btnToggleService.setOnClickListener {
            if (!ThermalMonitorService.isRunning) {
                checkOverlayPermissionAndStart()
            } else {
                stopService(Intent(this, ThermalMonitorService::class.java))
                binding.btnToggleService.text = "Activar Ventana Flotante (HUD)"
            }
        }

        binding.btnResetAi.setOnClickListener {
            learningEngine.resetMemory()
            binding.tvAiStats.text = "Memoria de aprendizaje reiniciada."
        }
    }

    private fun checkOverlayPermissionAndStart() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Activa 'Mostrar sobre otras apps' para ver el HUD encima del juego", Toast.LENGTH_LONG).show()
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            overlayPermissionLauncher.launch(intent)
        } else {
            startThermalHudService()
        }
    }

    private fun startThermalHudService() {
        val serviceIntent = Intent(this, ThermalMonitorService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent)
        } else {
            startService(serviceIntent)
        }
        binding.btnToggleService.text = "Detener Ventana Flotante (HUD)"
    }

    override fun onResume() {
        super.onResume()
        val filter = IntentFilter(ThermalMonitorService.ACTION_TELEMETRY_UPDATE)
        ContextCompat.registerReceiver(this, telemetryReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        binding.btnToggleService.text = if (ThermalMonitorService.isRunning) {
            "Detener Ventana Flotante (HUD)"
        } else {
            "Activar Ventana Flotante (HUD)"
        }
    }

    override fun onPause() {
        super.onPause()
        unregisterReceiver(telemetryReceiver)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
            }
        }
    }
}
