package com.poco.thermalmonitor

import android.content.Context
import android.content.SharedPreferences
import kotlin.math.max
import kotlin.math.min

class ThermalLearningEngine(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("poco_x8_pro_thermal_memory", Context.MODE_PRIVATE)

    var totalSamplesLearned: Int
        get() = prefs.getInt("samples_count", 0)
        private set(value) = prefs.edit().putInt("samples_count", value).apply()

    var learnedHeatSlope: Float
        get() = prefs.getFloat("heat_slope", 1.0f)
        private set(value) = prefs.edit().putFloat("heat_slope", value).apply()

    var learnedLightThrottleTemp: Float
        get() = prefs.getFloat("light_throttle_temp", 38.8f)
        private set(value) = prefs.edit().putFloat("light_throttle_temp", value).apply()

    var learnedMaxWildBoostLimit: Float
        get() = prefs.getFloat("max_wb_limit", 43.8f)
        private set(value) = prefs.edit().putFloat("max_wb_limit", value).apply()

    private var lastBatTemp: Float? = null
    private var lastTimestampMs: Long? = null

    data class ThermalPrediction(
        val predictedBatIn5Min: Float,
        val estimatedMaxFpsLight: Int,
        val estimatedMaxFpsWildBoostMax: Int,
        val statusAdvice: String
    )

    fun learnFromRealSample(
        currentBatTemp: Float,
        currentSocTemp: Float,
        thermalStatus: Int,
        isCharging: Boolean
    ) {
        val now = System.currentTimeMillis()
        val prevTemp = lastBatTemp
        val prevTime = lastTimestampMs

        if (prevTemp != null && prevTime != null && now > prevTime) {
            val dtMinutes = (now - prevTime) / 60000.0f
            if (dtMinutes in 0.02f..2.0f) {
                val actualRatePerMin = (currentBatTemp - prevTemp) / dtMinutes
                if (actualRatePerMin > 0.05f) {
                    val expectedBaseRate = if (isCharging) 0.65f else 0.38f
                    val observedRatio = actualRatePerMin / expectedBaseRate
                    val updatedSlope = (learnedHeatSlope * 0.92f) + (observedRatio * 0.08f)
                    learnedHeatSlope = min(1.65f, max(0.65f, updatedSlope))
                }
            }
        }

        if (thermalStatus >= 2 && currentBatTemp in 37.5f..42.5f) {
            learnedLightThrottleTemp = (learnedLightThrottleTemp * 0.85f) + (currentBatTemp * 0.15f)
        }
        if (thermalStatus >= 3 && currentBatTemp in 42.0f..46.5f) {
            learnedMaxWildBoostLimit = (learnedMaxWildBoostLimit * 0.85f) + (currentBatTemp * 0.15f)
        }

        lastBatTemp = currentBatTemp
        lastTimestampMs = now
        totalSamplesLearned += 1
    }

    fun evaluateState(batTemp: Float, socTemp: Float, isCharging: Boolean): ThermalPrediction {
        val ratePerMin = (if (isCharging) 0.55f else 0.32f) * learnedHeatSlope
        val predicted5m = min(52.0f, batTemp + ratePerMin * 5.0f)

        val fpsLight = when {
            batTemp >= learnedLightThrottleTemp + 4.2f -> 50
            batTemp >= learnedLightThrottleTemp + 2.0f -> 60
            batTemp >= learnedLightThrottleTemp -> 90
            else -> 120
        }

        val fpsMaxWb = when {
            batTemp >= learnedMaxWildBoostLimit + 2.2f || socTemp >= 95f -> 60
            batTemp >= learnedMaxWildBoostLimit || socTemp >= 91f -> 90
            else -> 120
        }

        val advice = when {
            fpsMaxWb < 120 -> "Saturación crítica: WildBoost Máx cae a $fpsMaxWb FPS"
            fpsLight < 120 -> "Bat ${"%.1f".format(batTemp)}°C: Ligero=$fpsLight FPS | WB Máx=120"
            predicted5m >= learnedLightThrottleTemp -> "Subiendo -> ${"%.1f".format(predicted5m)}°C en 5m"
            else -> "IceLoop estable • 120 FPS"
        }

        return ThermalPrediction(predicted5m, fpsLight, fpsMaxWb, advice)
    }

    fun resetMemory() {
        prefs.edit().clear().apply()
        lastBatTemp = null
        lastTimestampMs = null
    }
}
