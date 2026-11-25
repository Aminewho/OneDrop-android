package tn.onedropmusic.app.bench

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import java.io.File

/** What the benchmark reports about the phone and its state. */
object DeviceInfo {
    fun describe(context: Context): String {
        val am = context.getSystemService(ActivityManager::class.java)
        val mem = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val soc = if (Build.VERSION.SDK_INT >= 31) "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}" else Build.HARDWARE
        val clusters = cpuClusters().entries.joinToString(" + ") { (mhz, n) -> "${n}x ${mhz} MHz" }
        return "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), " +
            "$soc, CPU $clusters, RAM ${mem.totalMem / (1 shl 20)} MB"
    }

    /** Max frequency (MHz) -> number of cores, fastest first. */
    fun cpuClusters(): Map<Int, Int> {
        val freqs = (0 until Runtime.getRuntime().availableProcessors()).mapNotNull { cpu ->
            runCatching {
                File("/sys/devices/system/cpu/cpu$cpu/cpufreq/cpuinfo_max_freq").readText().trim().toInt() / 1000
            }.getOrNull()
        }
        return freqs.groupingBy { it }.eachCount().toSortedMap(compareByDescending { it })
    }

    /** Cores outside the slowest cluster (the "big" ones); all cores if there's one cluster. */
    fun bigCores(): Int {
        val clusters = cpuClusters()
        if (clusters.size <= 1) return Runtime.getRuntime().availableProcessors()
        return clusters.values.toList().dropLast(1).sum()
    }

    fun state(context: Context): String {
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val temp = (battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10.0
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val thermal = when (context.getSystemService(PowerManager::class.java).currentThermalStatus) {
            PowerManager.THERMAL_STATUS_NONE -> "none"
            PowerManager.THERMAL_STATUS_LIGHT -> "light"
            PowerManager.THERMAL_STATUS_MODERATE -> "MODERATE"
            PowerManager.THERMAL_STATUS_SEVERE -> "SEVERE"
            PowerManager.THERMAL_STATUS_CRITICAL -> "CRITICAL"
            else -> "shutdown"
        }
        return "battery $level %, $temp °C, throttling $thermal, peak RAM ${peakMemoryMb()} MB"
    }

    /** The process's peak resident memory (VmHWM), in MB. */
    fun peakMemoryMb(): Long =
        File("/proc/self/status").readLines().firstOrNull { it.startsWith("VmHWM:") }
            ?.split(Regex("\\s+"))?.getOrNull(1)?.toLongOrNull()?.div(1024) ?: -1
}
