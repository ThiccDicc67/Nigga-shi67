package com.example.batterymonitor

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private val Bg = Color(0xFFF3F5FA)
private val Ink = Color(0xFF172033)
private val Muted = Color(0xFF788397)
private val Purple = Color(0xFF7657D5)
private val Blue = Color(0xFF2878D0)
private val Green = Color(0xFF218A68)

data class BatterySnapshot(
    val level: Int = 0,
    val temperatureC: Float? = null,
    val voltageV: Float? = null,
    val currentMa: Float? = null,
    val status: String = "Unknown",
    val health: String = "Unknown"
) {
    val powerW: Float?
        get() = if (currentMa != null && voltageV != null) abs(currentMa) * voltageV / 1000f else null
}

data class Sample(
    val time: Long,
    val level: Int,
    val temp: Float?,
    val power: Float?,
    val voltage: Float?,
    val current: Float?
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        if (Build.VERSION.SDK_INT >= 31) {
            window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            window.attributes = window.attributes.apply { blurBehindRadius = 48 }
        }
        setContent { BatteryMonitorApp(this) }
    }
}

@Composable
private fun BatteryMonitorApp(context: Context) {
    var battery by remember { mutableStateOf(readBatterySnapshot(context)) }
    var samples by remember { mutableStateOf(loadSamples(context)) }
    var page by remember { mutableStateOf("Dashboard") }
    var selectedMetric by remember { mutableStateOf("Temperature") }
    var range by remember { mutableStateOf("30m") }
    var showVoltage by remember { mutableStateOf(false) }
    var tileOne by remember { mutableStateOf("Temperature") }
    var tileTwo by remember { mutableStateOf("Power") }

    LaunchedEffect(showVoltage) {
        if (!showVoltage) {
            if (tileOne == "Voltage") tileOne = "Temperature"
            if (tileTwo == "Voltage") tileTwo = "Power"
        }
    }

    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                if (intent?.action == Intent.ACTION_BATTERY_CHANGED) battery = readBatterySnapshot(context, intent)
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

    LaunchedEffect(Unit) {
        var lastSaved = 0L
        while (true) {
            battery = readBatterySnapshot(context)
            val now = System.currentTimeMillis()
            if (now - lastSaved >= 30_000L) {
                val next = Sample(now, battery.level, battery.temperatureC, battery.powerW, battery.voltageV, battery.currentMa)
                samples = (samples + next).takeLast(2880)
                saveSamples(context, samples)
                lastSaved = now
            }
            delay(2_000L)
        }
    }

    MaterialTheme(colorScheme = lightColorScheme(primary = Purple, background = Bg, surface = Color.White)) {
        Column(
            Modifier.fillMaxSize().background(Bg)
                .statusBarsPadding().navigationBarsPadding()
        ) {
            // Frosted, translucent header stays below system status icons.
            Column(
                Modifier.fillMaxWidth().background(Color.White.copy(alpha = 0.82f))
                    .padding(horizontal = 20.dp, vertical = 14.dp)
            ) {
                Text("BATTERY MONITOR", color = Muted, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.6.sp)
                Spacer(Modifier.height(3.dp))
                Text(page, color = Ink, fontSize = 25.sp, fontWeight = FontWeight.Bold)
            }

            when (page) {
                "Dashboard" -> DashboardPage(
                    battery, samples, selectedMetric, { selectedMetric = it }, range, { range = it },
                    showVoltage, tileOne, { tileOne = it }, tileTwo, { tileTwo = it }
                )
                "History" -> HistoryPage(samples, range, { range = it })
                else -> SettingsPage(showVoltage, { showVoltage = it }, battery)
            }

            Row(
                Modifier.fillMaxWidth().background(Color.White)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceAround
            ) {
                NavItem("Dashboard", page == "Dashboard") { page = "Dashboard" }
                NavItem("History", page == "History") { page = "History" }
                NavItem("Settings", page == "Settings") { page = "Settings" }
            }
        }
    }
}

@Composable
private fun NavItem(label: String, selected: Boolean, onClick: () -> Unit) {
    Column(
        Modifier.clickable { onClick() }.padding(horizontal = 18.dp, vertical = 7.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(label, color = if (selected) Purple else Muted, fontSize = 13.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
        if (selected) Spacer(Modifier.padding(top = 4.dp).width(18.dp).height(3.dp).background(Purple, CircleShape))
    }
}


@Composable
private fun ColumnScope.DashboardPage(
    b: BatterySnapshot, samples: List<Sample>, metric: String, onMetric: (String) -> Unit,
    range: String, onRange: (String) -> Unit, showVoltage: Boolean,
    tileOne: String, onTileOne: (String) -> Unit, tileTwo: String, onTileTwo: (String) -> Unit
) {
    LazyColumn(
        Modifier.weight(1f).fillMaxWidth(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            CardBox {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("BATTERY LEVEL", color = Muted, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                        Text("${b.level}%", color = Ink, fontSize = 43.sp, fontWeight = FontWeight.Bold)
                        Text(b.status, color = if (b.status == "Charging") Green else Purple, fontSize = 13.sp)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text("Remaining time", color = Muted, fontSize = 12.sp)
                        Text(remainingTime(samples, b), color = Ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                        Text("Battery health: ${b.health}", color = Muted, fontSize = 11.sp)
                    }
                }
                Spacer(Modifier.height(12.dp))
                Box(Modifier.fillMaxWidth().height(8.dp).background(Color(0xFFE9EAF2), CircleShape)) {
                    Box(Modifier.fillMaxWidth(b.level.coerceIn(0, 100) / 100f).height(8.dp).background(Purple, CircleShape))
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                MetricTileSelector(tileOne, onTileOne, b, samples, showVoltage, Purple, Modifier.weight(1f))
                MetricTileSelector(tileTwo, onTileTwo, b, samples, showVoltage, Blue, Modifier.weight(1f))
            }
        }
        item {
            CardBox {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Live trend", color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.weight(1f))
                    Text("Select reading", color = Muted, fontSize = 11.sp)
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChoiceChip("Temperature", metric == "Temperature") { onMetric("Temperature") }
                    ChoiceChip("Watts", metric == "Power") { onMetric("Power") }
                    ChoiceChip("Current", metric == "Current") { onMetric("Current") }
                    ChoiceChip("Voltage", metric == "Voltage") { onMetric("Voltage") }
                }
                Spacer(Modifier.height(12.dp))
                RangePicker(range, onRange)
                Spacer(Modifier.height(12.dp))
                val values = filtered(samples, range).mapNotNull { s -> when (metric) { "Temperature" -> s.temp; "Power" -> s.power; "Current" -> s.current; "Voltage" -> s.voltage; else -> null } }
                TrendGraph(values, if (metric == "Temperature") Purple else Blue)
                Spacer(Modifier.height(8.dp))
                StatsLine(values, when (metric) { "Temperature" -> "°C"; "Current" -> "mA"; "Voltage" -> "V"; else -> "W" })
            }
        }
        item {
            Text("History is recorded on this device every 30 seconds. It starts building from the moment this version is installed.", color = Muted, fontSize = 11.sp, lineHeight = 16.sp)
        }
    }
}

@Composable
private fun ColumnScope.HistoryPage(samples: List<Sample>, range: String, onRange: (String) -> Unit) {
    LazyColumn(
        Modifier.weight(1f).fillMaxWidth(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item { CardBox { Text("Recorded readings", color = Ink, fontSize = 17.sp, fontWeight = FontWeight.Bold); Text("${samples.size} samples stored on this phone", color = Muted, fontSize = 12.sp); Spacer(Modifier.height(10.dp)); RangePicker(range, onRange) } }
        item { HistoryChartCard("Temperature", "°C", filtered(samples, range).mapNotNull { it.temp }, Purple) }
        item { HistoryChartCard("Power", "W", filtered(samples, range).mapNotNull { it.power }, Blue) }
        item { HistoryChartCard("Battery level", "%", filtered(samples, range).map { it.level.toFloat() }, Green) }
    }
}

@Composable
private fun ColumnScope.SettingsPage(showVoltage: Boolean, onVoltage: (Boolean) -> Unit, b: BatterySnapshot) {
    Column(Modifier.weight(1f).fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        CardBox {
            Text("Display", color = Ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Show voltage", color = Ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Text("Adds battery voltage to the dashboard.", color = Muted, fontSize = 12.sp)
                }
                Switch(checked = showVoltage, onCheckedChange = onVoltage)
            }
        }
        CardBox {
            Text("Reading information", color = Ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Text("Current: ${b.currentMa?.let { String.format(Locale.US, "%.0f mA", it) } ?: "Not reported by this device"}", color = Muted, fontSize = 13.sp)
            Text("Power is calculated from current × voltage. If the device does not expose a reliable current value, power and remaining-time estimates stay unavailable rather than showing fake numbers.", color = Muted, fontSize = 12.sp, lineHeight = 18.sp)
        }
        CardBox {
            Text("Local history", color = Ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Text("Samples are stored locally on this phone. No internet permission or account is used.", color = Muted, fontSize = 12.sp, lineHeight = 18.sp)
        }
    }
}

@Composable
private fun HistoryChartCard(title: String, unit: String, values: List<Float>, color: Color) {
    CardBox {
        Text(title, color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(10.dp))
        TrendGraph(values, color)
        Spacer(Modifier.height(8.dp))
        StatsLine(values, unit)
    }
}

@Composable
private fun CardBox(content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) { Column(Modifier.padding(18.dp), content = content) }
}

@Composable
private fun MetricTileSelector(
    selected: String, onSelected: (String) -> Unit, b: BatterySnapshot,
    samples: List<Sample>, showVoltage: Boolean, accent: Color, modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    val options = listOf("Temperature", "Power", "Current", "Remaining time", "Battery level") +
        if (showVoltage) listOf("Voltage") else emptyList()
    val value = when (selected) {
        "Temperature" -> b.temperatureC?.let { String.format(Locale.US, "%.1f °C", it) } ?: "Unavailable"
        "Power" -> b.powerW?.let { String.format(Locale.US, "%.2f W", it) } ?: "Unavailable"
        "Current" -> b.currentMa?.let { String.format(Locale.US, "%.0f mA", it) } ?: "Not reported"
        "Voltage" -> b.voltageV?.let { String.format(Locale.US, "%.2f V", it) } ?: "Unavailable"
        "Remaining time" -> remainingTime(samples, b)
        "Battery level" -> "${b.level}%"
        else -> "Unavailable"
    }
    Card(modifier, shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = Color.White)) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(selected, color = Muted, fontSize = 12.sp, modifier = Modifier.weight(1f), maxLines = 1)
                Box {
                    Text("⌄", color = accent, fontSize = 19.sp, modifier = Modifier.clickable { expanded = true }.padding(horizontal = 4.dp))
                    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                        options.forEach { option ->
                            DropdownMenuItem(text = { Text(option) }, onClick = { onSelected(option); expanded = false })
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(value, color = Ink, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Spacer(Modifier.height(9.dp))
            Box(Modifier.fillMaxWidth().height(3.dp).background(accent, CircleShape))
        }
    }
}

@Composable
private fun MetricTile(title: String, value: String, accent: Color, modifier: Modifier = Modifier) {
    Card(modifier, shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = Color.White)) {
        Column(Modifier.padding(15.dp)) {
            Text(title, color = Muted, fontSize = 12.sp)
            Spacer(Modifier.height(7.dp))
            Text(value, color = Ink, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Spacer(Modifier.height(9.dp))
            Box(Modifier.fillMaxWidth().height(3.dp).background(accent, CircleShape))
        }
    }
}

@Composable
private fun ChoiceChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = if (selected) Purple.copy(alpha = 0.12f) else Bg,
        contentColor = if (selected) Purple else Muted
    ) { Text(label, Modifier.padding(horizontal = 14.dp, vertical = 8.dp), fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
}

@Composable
private fun RangePicker(range: String, onRange: (String) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        listOf("30m", "2h", "8h", "24h").forEach { label -> ChoiceChip(label, range == label) { onRange(label) } }
    }
}

@Composable
private fun TrendGraph(values: List<Float>, color: Color) {
    if (values.size < 2) {
        Box(Modifier.fillMaxWidth().height(116.dp), contentAlignment = Alignment.Center) {
            Text("Collecting readings…", color = Muted, fontSize = 12.sp)
        }
        return
    }
    Canvas(Modifier.fillMaxWidth().height(116.dp)) {
        val left = 4f
        val right = size.width - 4f
        val top = 8f
        val bottom = size.height - 8f
        repeat(4) { i ->
            val y = top + (bottom - top) * i / 3f
            drawLine(Color(0xFFE9ECF3), androidx.compose.ui.geometry.Offset(left, y), androidx.compose.ui.geometry.Offset(right, y), strokeWidth = 1.dp.toPx())
        }
        val low = values.minOrNull() ?: 0f
        val high = values.maxOrNull() ?: (low + 1f)
        val span = max(high - low, 0.05f)
        val path = Path()
        values.forEachIndexed { index, value ->
            val x = left + (right - left) * index / (values.size - 1).toFloat()
            val y = bottom - ((value - low) / span) * (bottom - top)
            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, color, style = Stroke(width = 3.dp.toPx()))
    }
}

@Composable
private fun StatsLine(values: List<Float>, unit: String) {
    if (values.isEmpty()) {
        Text("No readings in this time range yet.", color = Muted, fontSize = 11.sp)
    } else {
        val avg = values.average()
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("MIN  ${fmt(values.minOrNull()!!)} $unit", color = Muted, fontSize = 10.sp)
            Text("AVG  ${fmt(avg.toFloat())} $unit", color = Ink, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            Text("MAX  ${fmt(values.maxOrNull()!!)} $unit", color = Muted, fontSize = 10.sp)
        }
    }
}

private fun fmt(v: Float) = String.format(Locale.US, "%.1f", v)

private fun filtered(samples: List<Sample>, range: String): List<Sample> {
    val cutoff = System.currentTimeMillis() - when (range) {
        "2h" -> 2 * 60 * 60 * 1000L
        "8h" -> 8 * 60 * 60 * 1000L
        "24h" -> 24 * 60 * 60 * 1000L
        else -> 30 * 60 * 1000L
    }
    return samples.filter { it.time >= cutoff }
}

private fun remainingTime(samples: List<Sample>, b: BatterySnapshot): String {
    if (samples.size < 2) return "Learning…"
    val now = System.currentTimeMillis()
    val recent = samples.filter { now - it.time <= 20 * 60 * 1000L }
    if (recent.size < 2) return "Learning…"
    val first = recent.first()
    val last = recent.last()
    val minutes = (last.time - first.time) / 60000f
    if (minutes < 1f) return "Learning…"
    val rate = (last.level - first.level) / minutes
    return when {
        b.status == "Charging" && rate > 0.03f -> durationText(((100 - b.level) / rate).toInt())
        b.status == "Discharging" && rate < -0.03f -> durationText((b.level / -rate).toInt())
        else -> "Unavailable"
    }
}

private fun durationText(minutes: Int): String {
    if (minutes <= 0 || minutes > 7 * 24 * 60) return "Unavailable"
    val h = minutes / 60
    val m = minutes % 60
    return if (h > 0) "${h}h ${m}m" else "${m}m"
}

private fun loadSamples(context: Context): List<Sample> {
    val raw = context.getSharedPreferences("battery_history", Context.MODE_PRIVATE).getString("samples", "") ?: ""
    if (raw.isBlank()) return emptyList()
    return raw.split(";").mapNotNull { row ->
        val p = row.split(",")
        if (p.size != 6) null else runCatching {
            Sample(p[0].toLong(), p[1].toInt(), p[2].toFloatOrNull(), p[3].toFloatOrNull(), p[4].toFloatOrNull(), p[5].toFloatOrNull())
        }.getOrNull()
    }
}

private fun saveSamples(context: Context, samples: List<Sample>) {
    val raw = samples.joinToString(";") { s ->
        listOf(s.time.toString(), s.level.toString(), s.temp?.toString() ?: "", s.power?.toString() ?: "", s.voltage?.toString() ?: "", s.current?.toString() ?: "").joinToString(",")
    }
    context.getSharedPreferences("battery_history", Context.MODE_PRIVATE).edit().putString("samples", raw).apply()
}

private fun readBatterySnapshot(context: Context, intent: Intent? = null): BatterySnapshot {
    val i = intent ?: context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    val level = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) ?: 0
    val scale = i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
    val percent = if (scale > 0) (level * 100) / scale else 0
    val temp = i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1)?.takeIf { it >= 0 }?.div(10f)
    val voltage = i?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)?.takeIf { it > 0 }?.div(1000f)
    val statusCode = i?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
    val status = when (statusCode) {
        BatteryManager.BATTERY_STATUS_CHARGING -> "Charging"
        BatteryManager.BATTERY_STATUS_FULL -> "Full"
        BatteryManager.BATTERY_STATUS_DISCHARGING -> "Discharging"
        BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "Not charging"
        else -> "Unknown"
    }
    val healthCode = i?.getIntExtra(BatteryManager.EXTRA_HEALTH, -1) ?: -1
    val health = when (healthCode) {
        BatteryManager.BATTERY_HEALTH_GOOD -> "Good"
        BatteryManager.BATTERY_HEALTH_OVERHEAT -> "Overheat"
        BatteryManager.BATTERY_HEALTH_DEAD -> "Dead"
        BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "Over voltage"
        BatteryManager.BATTERY_HEALTH_COLD -> "Cold"
        else -> "Unknown"
    }
    val manager = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
    val now = manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
    val average = manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE)
    val raw = listOf(now, average)
        .filter { it != Int.MIN_VALUE && abs(it) >= 500 }
        .maxByOrNull { abs(it) } ?: Int.MIN_VALUE
    val current = if (raw == Int.MIN_VALUE) null else raw / 1000f
    return BatterySnapshot(percent, temp, voltage, current, status, health)
}
