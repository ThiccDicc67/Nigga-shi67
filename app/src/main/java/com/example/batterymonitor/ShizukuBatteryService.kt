package com.example.batterymonitor

import android.os.RemoteException
import java.io.File

class ShizukuBatteryService : IShizukuBatteryReader.Stub() {
    override fun readBatteryAttributes(): String {
        val root = File("/sys/class/power_supply")
        val dirs = runCatching { root.listFiles()?.toList() ?: emptyList() }.getOrDefault(emptyList())
        val batteryDirs = dirs.filter { dir ->
            runCatching { File(dir, "type").readText().trim().equals("Battery", ignoreCase = true) }.getOrDefault(false)
        }.ifEmpty {
            dirs.filter { it.name.equals("battery", true) || it.name.equals("bms", true) || it.name.equals("main", true) }
        }
        val attrs = listOf("current_now", "current_avg", "voltage_now", "voltage_avg")
        return batteryDirs.flatMap { dir ->
            attrs.mapNotNull { attr ->
                val value = runCatching { File(dir, attr).readText().trim() }.getOrNull()
                    ?.toLongOrNull() ?: return@mapNotNull null
                "${dir.name}|$attr|$value"
            }
        }.joinToString("\n")
    }

    override fun destroy() {
        System.exit(0)
    }
}
