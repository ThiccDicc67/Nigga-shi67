package com.example.batterymonitor

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

data class BatterySnapshot(
    val level: Int = 0,
    val temperatureC: Float? = null,
    val voltageV: Float? = null,
    val currentMa: Float? = null,
    val status: String = "Unknown",
    val health: String = "Unknown"
) {
    val powerW: Float?
        get() = if (currentMa != null && voltageV != null) {
            kotlin.math.abs(currentMa) / 1000f * voltageV
        } else null
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { BatteryMonitorScreen(this) }
    }
}

@androidx.compose.runtime.Composable
private fun BatteryMonitorScreen(context: Context) {
    var battery by remember { mutableStateOf(readBatterySnapshot(context)) }

    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action == Intent.ACTION_BATTERY_CHANGED) {
                    battery = readBatterySnapshot(context ?: return, intent)
                }
            }
        }
        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            context.registerReceiver(receiver, filter)
        }
        onDispose { context.unregisterReceiver(receiver) }
    }

    val ink = Color(0xFF172033)
    val muted = Color(0xFF788397)
    val purple = Color(0xFF7657D5)
    val blue = Color(0xFF2878D0)

    MaterialTheme {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = Color(0xFFF5F7FB)
        ) {
            Column(
                modifier = Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text("Battery Monitor", color = ink, fontSize = 25.sp)
                Text("Live device readings", color = muted, fontSize = 14.sp)

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(containerColor = Color.White)
                ) {
                    Column(Modifier.padding(20.dp)) {
                        Text("BATTERY LEVEL", color = muted, fontSize = 11.sp)
                        Spacer(Modifier.height(6.dp))
                        Row {
                            Text("${battery.level}%", color = ink, fontSize = 42.sp)
                            Spacer(Modifier.weight(1f))
                            Text(battery.status, color = purple, fontSize = 14.sp)
                        }
                        Text("Battery health: ${battery.health}", color = muted, fontSize = 13.sp)
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    MetricCard("Temperature", battery.temperatureC?.let { String.format("%.1f °C", it) } ?: "—", purple, Modifier.weight(1f))
                    MetricCard("Power", battery.powerW?.let { String.format("%.2f W", it) } ?: "—", blue, Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    MetricCard("Current", battery.currentMa?.let { String.format("%.0f mA", it) } ?: "—", blue, Modifier.weight(1f))
                    MetricCard("Voltage", battery.voltageV?.let { String.format("%.2f V", it) } ?: "—", purple, Modifier.weight(1f))
                }

                HistoryCard("Temperature history", "°C", purple, ink, muted)
                HistoryCard("Power history", "W", blue, ink, muted)

                Spacer(Modifier.weight(1f))
                Text(
                    "Live readings use Android battery data. Historical charts will appear once on-device logging is added.",
                    color = muted,
                    fontSize = 11.sp,
                    lineHeight = 16.sp
                )
            }
        }
    }
}

@androidx.compose.runtime.Composable
private fun MetricCard(title: String, value: String, accent: Color, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White)
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(title, color = Color(0xFF788397), fontSize = 12.sp)
            Spacer(Modifier.height(8.dp))
            Text(value, color = Color(0xFF172033), fontSize = 20.sp)
            Spacer(Modifier.height(8.dp))
            Spacer(Modifier.fillMaxWidth().height(3.dp).background(accent, RoundedCornerShape(8.dp)))
        }
    }
}

@androidx.compose.runtime.Composable
private fun HistoryCard(title: String, unit: String, accent: Color, ink: Color, muted: Color) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White)
    ) {
        Column(Modifier.padding(16.dp)) {
            Row {
                Text(title, color = ink, fontSize = 15.sp)
                Spacer(Modifier.weight(1f))
                Text("30m   2h   ⌄", color = muted, fontSize = 12.sp)
            }
            Spacer(Modifier.height(16.dp))
            Text("No recorded data yet", color = muted, fontSize = 13.sp)
            Text("Readings are live only in this starter build. ($unit)", color = accent, fontSize = 11.sp)
        }
    }
}

private fun readBatterySnapshot(context: Context, intent: Intent? = null): BatterySnapshot {
    val batteryIntent = intent ?: context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) ?: 0
    val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
    val percent = if (scale > 0) (level * 100) / scale else 0
    val temp = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1)?.takeIf { it >= 0 }?.div(10f)
    val voltage = batteryIntent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)?.takeIf { it > 0 }?.div(1000f)

    val statusCode = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
    val status = when (statusCode) {
        BatteryManager.BATTERY_STATUS_CHARGING -> "Charging"
        BatteryManager.BATTERY_STATUS_FULL -> "Full"
        BatteryManager.BATTERY_STATUS_DISCHARGING -> "Discharging"
        BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "Not charging"
        else -> "Unknown"
    }

    val healthCode = batteryIntent?.getIntExtra(BatteryManager.EXTRA_HEALTH, -1) ?: -1
    val health = when (healthCode) {
        BatteryManager.BATTERY_HEALTH_GOOD -> "Good"
        BatteryManager.BATTERY_HEALTH_OVERHEAT -> "Overheat"
        BatteryManager.BATTERY_HEALTH_DEAD -> "Dead"
        BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "Over voltage"
        BatteryManager.BATTERY_HEALTH_COLD -> "Cold"
        else -> "Unknown"
    }

    val manager = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
    val currentMicroA = manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
    val currentMa = if (currentMicroA != Int.MIN_VALUE && currentMicroA != 0) currentMicroA / 1000f else null

    return BatterySnapshot(percent, temp, voltage, currentMa, status, health)
}
