package com.example.batterymonitor

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import rikka.shizuku.Shizuku

object ShizukuBatteryBridge {
    private const val PERMISSION_REQUEST = 4110
    @Volatile private var reader: IShizukuBatteryReader? = null
    @Volatile private var binding = false
    private val argsTag = "battery-monitor-sysfs-reader-v1"

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            reader = IShizukuBatteryReader.Stub.asInterface(service)
            binding = false
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            reader = null
            binding = false
        }
    }

    fun isAvailable(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    fun hasPermission(): Boolean = runCatching {
        isAvailable() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    fun requestPermission() {
        if (!isAvailable()) return
        if (!hasPermission()) Shizuku.requestPermission(PERMISSION_REQUEST)
    }

    fun start(context: Context) {
        if (!hasPermission() || reader != null || binding) return
        synchronized(this) {
            if (reader != null || binding) return
            binding = true
        }
        runCatching {
            val args = Shizuku.UserServiceArgs(ComponentName(context, ShizukuBatteryService::class.java))
                .tag(argsTag)
                .version(1)
                .daemon(false)
            Shizuku.bindUserService(args, connection)
        }.onFailure { binding = false }
    }

    fun readAttribute(attribute: String): Long? {
        if (attribute !in setOf("current_now", "current_avg", "voltage_now", "voltage_avg")) return null
        val text = runCatching { reader?.readBatteryAttributes() }.getOrNull() ?: return null
        return text.lineSequence().mapNotNull { line ->
            val parts = line.split("|")
            if (parts.size == 3 && parts[1] == attribute) parts[2].toLongOrNull() else null
        }.firstOrNull()
    }
}
