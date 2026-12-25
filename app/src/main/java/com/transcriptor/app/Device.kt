package com.transcriptor.app

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.os.PowerManager
import java.io.File

/** Datos del teléfono que influyen en cómo transcribir. */
object Device {

    /** ARMv8.2 con producto punto y fp16 (casi todos los teléfonos desde ~2019). */
    fun hasFastArm(): Boolean = try {
        val lines = File("/proc/cpuinfo").readLines().filter { it.startsWith("Features") }
        lines.isNotEmpty() && lines.all { line ->
            val features = line.substringAfter(':').split(' ', '\t')
            "asimddp" in features && "asimdhp" in features
        }
    } catch (e: Exception) {
        false
    }

    /** Hilos de inferencia: los núcleos "grandes" (los pequeños suelen frenar más de lo que ayudan). */
    fun threads(): Int {
        val cores = Runtime.getRuntime().availableProcessors()
        val freqs = (0 until cores).mapNotNull { i ->
            try {
                File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq").readText().trim().toLong()
            } catch (e: Exception) {
                null
            }
        }
        var big = 0
        if (freqs.size == cores) {
            val min = freqs.minOrNull() ?: 0L
            big = freqs.count { it > min }
        }
        return (if (big >= 2) big else minOf(cores, 4)).coerceIn(2, 6)
    }

    fun totalRam(ctx: Context): Long {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        return info.totalMem
    }

    fun isMetered(ctx: Context): Boolean = try {
        (ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).isActiveNetworkMetered
    } catch (e: Exception) {
        false
    }

    fun batteryExempt(ctx: Context): Boolean =
        (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(ctx.packageName)
}
