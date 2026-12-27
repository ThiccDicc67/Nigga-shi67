package com.example.batterymonitor

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.app.PendingIntent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.drawable.Drawable
import java.io.File
import android.app.AppOpsManager
import android.app.usage.UsageStatsManager
import android.app.usage.UsageEvents
import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.net.ConnectivityManager
import android.provider.Settings
import android.os.Process
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.os.PowerManager
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.Image
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private val Bg = Color(0xFFF5F6FC)
private val Ink = Color(0xFF172033)
private val Muted = Color(0xFF788397)
private val Purple = Color(0xFF7657D5)
private val Blue = Color(0xFF2878D0)
private val Green = Color(0xFF218A68)
private val Teal = Color(0xFF0F9D9A)
private val Coral = Color(0xFFE47B63)
private val Amber = Color(0xFFE5A33B)

data class BatterySnapshot(
    val level: Int = 0,
    val temperatureC: Float? = null,
    val voltageV: Float? = null,
    val currentMa: Float? = null,
    val status: String = "Unknown",
    val health: String = "Unknown",
    val plugged: Boolean = false,
    val energyNwh: Long? = null,
    val chargeCounterUah: Long? = null,
    val energyDerivedPowerW: Float? = null,
    val currentNowRaw: Int? = null,
    val currentAverageRaw: Int? = null,
    val sysfsCurrentRaw: Long? = null,
    val sysfsCurrentPath: String? = null,
    val voltageExtraRaw: Int? = null,
    val voltageSysfsRaw: Long? = null,
    val voltageSysfsPath: String? = null
) {
    val powerW: Float?
        get() = if (currentMa != null && voltageV != null) abs(currentMa) * voltageV / 1000f else energyDerivedPowerW
}

data class Sample(
    val time: Long,
    val level: Int,
    val temp: Float?,
    val power: Float?,
    val voltage: Float?,
    val current: Float?,
    val screenOn: Boolean = true,
    val elapsed: Long = time,
    val uptime: Long = time,
    val plugged: Boolean? = null,
    val energyNwh: Long? = null,
    val chargeCounterUah: Long? = null
)


class BatteryEventReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_POWER_CONNECTED && action != Intent.ACTION_POWER_DISCONNECTED) return
        val pluggedNow = action == Intent.ACTION_POWER_CONNECTED
        val now = System.currentTimeMillis()
        val history = loadSamples(context)
        val previous = history.lastOrNull()
        val snapshot = enrichBatterySnapshot(readBatterySnapshot(context).copy(plugged = pluggedNow), previous, now)
        if (previous != null && previous.plugged == pluggedNow && now - previous.time < 5_000L) return
        val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val sample = Sample(now, snapshot.level, snapshot.temperatureC, snapshot.powerW, snapshot.voltageV,
            snapshot.currentMa, power.isInteractive, SystemClock.elapsedRealtime(), SystemClock.uptimeMillis(), pluggedNow, snapshot.energyNwh, snapshot.chargeCounterUah)
        saveSamples(context, (history + sample).takeLast(2880))
    }
}

class BatteryTrackingService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var screenOn = true
    private val ticker = object : Runnable {
        override fun run() {
            screenOn = (getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
            recordSample()
            handler.postDelayed(this, 30_000L)
        }
    }
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> screenOn = false
                Intent.ACTION_SCREEN_ON -> screenOn = true
                else -> return
            }
            recordSample(force = true)
        }
    }

    override fun onCreate() {
        super.onCreate()
        val channelId = "battery_monitor_tracking"
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(channelId, "Battery monitoring", NotificationManager.IMPORTANCE_LOW))
        }
        val openApp = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, channelId)
                .setSmallIcon(android.R.drawable.ic_lock_idle_charging)
                .setContentTitle("Battery Monitor is tracking")
                .setContentText("Recording battery and screen-off drain")
                .setContentIntent(openApp)
                .setOngoing(true)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setSmallIcon(android.R.drawable.ic_lock_idle_charging)
                .setContentTitle("Battery Monitor is tracking")
                .setContentText("Recording battery and screen-off drain")
                .setContentIntent(openApp)
                .setOngoing(true)
                .build()
        }
        startForeground(4107, notification)
        screenOn = (getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenReceiver, filter, Context.RECEIVER_EXPORTED)
        else {
            @Suppress("DEPRECATION")
            registerReceiver(screenReceiver, filter)
        }
        recordSample(force = true)
        handler.postDelayed(ticker, 30_000L)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    private fun recordSample(force: Boolean = false) {
        val now = System.currentTimeMillis()
        val history = loadSamples(this)
        val previous = history.lastOrNull()
        if (!force && previous != null && now - previous.time < 25_000L) return
        val snapshot = enrichBatterySnapshot(readBatterySnapshot(this), previous, now)
        val sample = Sample(now, snapshot.level, snapshot.temperatureC, snapshot.powerW, snapshot.voltageV,
            snapshot.currentMa, screenOn, SystemClock.elapsedRealtime(), SystemClock.uptimeMillis(), snapshot.plugged, snapshot.energyNwh, snapshot.chargeCounterUah)
        saveSamples(this, (history + sample).takeLast(2880))
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        runCatching { unregisterReceiver(screenReceiver) }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}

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
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 4108)
        }
        val tracking = Intent(this, BatteryTrackingService::class.java)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(tracking) else startService(tracking)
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
    var drainMode by remember { mutableStateOf(false) }
    var historyTab by remember { mutableStateOf("Charge") }
    var tileTwo by remember { mutableStateOf("Power") }
    var selectedApp by remember { mutableStateOf<AppUsageRow?>(null) }

    BackHandler(enabled = page == "App details") {
        selectedApp = null
        page = "Dashboard"
    }

    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                if (intent?.action == Intent.ACTION_BATTERY_CHANGED) battery = enrichBatterySnapshot(readBatterySnapshot(context, intent), samples.lastOrNull(), System.currentTimeMillis())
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
        while (true) {
            samples = loadSamples(context)
            battery = enrichBatterySnapshot(readBatterySnapshot(context), samples.lastOrNull(), System.currentTimeMillis())
            delay(2_000L)
        }
    }

    MaterialTheme(colorScheme = lightColorScheme(primary = Purple, background = Bg, surface = Color.White)) {
        Column(
            Modifier.fillMaxSize()
                .background(Brush.verticalGradient(listOf(Color(0xFFF8F9FF), Bg, Color(0xFFF0F3FA))))
                .statusBarsPadding().navigationBarsPadding()
        ) {
            when (page) {
                "Dashboard" -> DashboardPage(battery, samples, selectedMetric, { selectedMetric = it }, range, { range = it }, drainMode, { drainMode = it }, tileTwo, { tileTwo = it }) { app -> selectedApp = app; page = "App details" }
                "History" -> HistoryPage(samples, historyTab, { historyTab = it })
                "App details" -> selectedApp?.let { AppDetailsPage(it, samples) { selectedApp = null; page = "Dashboard" } } ?: DashboardPage(battery, samples, selectedMetric, { selectedMetric = it }, range, { range = it }, drainMode, { drainMode = it }, tileTwo, { tileTwo = it }) { app -> selectedApp = app; page = "App details" }
                else -> SettingsPage(battery)
            }

            Row(
                Modifier.fillMaxWidth().background(Color.White.copy(alpha = 0.96f))
                    .padding(horizontal = 12.dp, vertical = 7.dp),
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
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(15.dp),
        color = if (selected) Purple.copy(alpha = 0.11f) else Color.Transparent
    ) {
        Text(label, Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
            color = if (selected) Purple else Muted, fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.Medium)
    }
}


@Composable
private fun ColumnScope.DashboardPage(
    b: BatterySnapshot, samples: List<Sample>, metric: String, onMetric: (String) -> Unit,
    range: String, onRange: (String) -> Unit, drainMode: Boolean, onDrainMode: (Boolean) -> Unit,
    tileTwo: String, onTileTwo: (String) -> Unit, onAppClick: (AppUsageRow) -> Unit
 ) {
    val context = LocalContext.current
    val listState = rememberLazyListState()
    LazyColumn(
        state = listState,
        modifier = Modifier.weight(1f).fillMaxWidth(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 18.dp),
        verticalArrangement = Arrangement.spacedBy(13.dp)
    ) {
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                CardBox(Modifier.weight(1.15f), accent = Purple) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("BATTERY LEVEL", color = Muted, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp, modifier = Modifier.weight(1f))
                        Surface(shape = CircleShape, color = (if (b.status == "Charging") Green else Blue).copy(alpha = 0.10f)) {
                            Text(b.status, Modifier.padding(horizontal = 8.dp, vertical = 3.dp), color = if (b.status == "Charging") Green else Blue, fontSize = 9.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                        }
                    }
                    Text("${b.level}%", color = Purple, fontSize = 36.sp, fontWeight = FontWeight.Bold)
                    val animatedLevel by androidx.compose.animation.core.animateFloatAsState(targetValue = b.level.coerceIn(0, 100) / 100f, animationSpec = androidx.compose.animation.core.tween(durationMillis = 650), label = "battery-level")
                    Box(Modifier.fillMaxWidth().height(12.dp).background(Color(0xFFE9EAF2), CircleShape)) {
                        Box(Modifier.fillMaxWidth(animatedLevel).height(12.dp).background(Brush.horizontalGradient(listOf(Color(0xFF8B72E8), Color(0xFFB49AFB), Color(0xFF6C9CF4))), CircleShape))
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(7.dp).background(if (b.status == "Charging") Green else Coral, CircleShape))
                        Text("  ${b.health}", color = Muted, fontSize = 11.sp, maxLines = 1)
                    }
                }
                CardBox(Modifier.weight(0.85f), accent = Teal) {
                    Text("TIME REMAINING", color = Muted, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.4.sp)
                    Spacer(Modifier.height(7.dp))
                    Text(remainingTime(samples, b), color = Ink, fontSize = 21.sp, fontWeight = FontWeight.Bold, maxLines = 2)
                    Text(if (b.status == "Charging") "Until full" else "Estimated", color = Muted, fontSize = 11.sp)
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                MetricTile("Temperature", b.temperatureC?.let { String.format(Locale.US, "%.1f °C", it) } ?: "Unavailable", Coral, Modifier.weight(1f))
                MetricTileSelector(tileTwo, onTileTwo, b, Teal, Modifier.weight(1f))
            }
        }
        item { AppUsageSection(context, samples, b.plugged, onAppClick) }
        item { DrainSection(samples) }
        item {
            CardBox(roomy = true) {
                Text("LIVE TREND", color = Ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(9.dp))
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("Temperature" to "Temperature", "Watts" to "Power", "Current" to "Current", "Voltage" to "Voltage").forEach { (label, value) ->
                        ChoiceChip(label, metric == value) { onMetric(value) }
                    }
                }
                Spacer(Modifier.height(9.dp))
                RangePicker(range, onRange)
                Spacer(Modifier.height(7.dp))
                val values = filtered(samples, range).mapNotNull { sample -> when (metric) { "Temperature" -> sample.temp; "Power" -> sample.power; "Current" -> sample.current; "Voltage" -> sample.voltage; else -> null } }
                TrendGraph(values, when (metric) { "Temperature" -> Coral; "Current" -> Teal; "Voltage" -> Amber; else -> Blue })
                Spacer(Modifier.height(5.dp))
                StatsLine(values, when (metric) { "Temperature" -> "°C"; "Current" -> "mA"; "Voltage" -> "V"; else -> "W" })
            }
        }
        item {
            Text("History is recorded on this device every 30 seconds. It starts building from the moment this version is installed.", color = Muted, fontSize = 11.sp, lineHeight = 16.sp)
        }
    }
}

@Composable
private fun ColumnScope.HistoryPage(samples: List<Sample>, tab: String, onTab: (String) -> Unit) {
    val sessions = remember(samples) { buildSessions(samples) }
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                HistoryTabCard("Charge", tab == "Charge", Modifier.weight(1f)) { onTab("Charge") }
                HistoryTabCard("Last sessions", tab == "Last sessions", Modifier.weight(1f)) { onTab("Last sessions") }
            }
        }
        val shown = if (tab == "Charge") sessions.filter { it.charging } else sessions.filter { !it.charging }
        if (shown.isEmpty()) item { EmptyHistory("No sessions recorded yet. History builds while monitoring is active.") }
        items(shown.takeLast(20).reversed().size) { index -> SessionCard(shown.takeLast(20).reversed()[index]) }
    }
}

@Composable
private fun ColumnScope.SettingsPage(b: BatterySnapshot) {
    val context = LocalContext.current
    val usageAllowed = hasUsageAccess(context)
    val notificationsAllowed = Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        CardBox {
            Text("App usage and network access", color = Ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Text(if (usageAllowed) "Usage access is enabled. App activity and per-app network counters can be queried." else "Usage access is needed for app names, screen time, launches and per-app Wi-Fi/mobile data.", color = Muted, fontSize = 12.sp, lineHeight = 18.sp)
            Button(onClick = { context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }) {
                Text(if (usageAllowed) "Manage Usage access" else "Grant Usage access")
            }
            Text("This is a special Android setting, not a normal runtime permission. It lets this app read app-usage and network-usage statistics.", color = Muted, fontSize = 10.sp, lineHeight = 15.sp)
        }
        CardBox {
            Text("Reading information", color = Ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Text("Current: ${b.currentMa?.let { String.format(Locale.US, "%.0f mA", it) } ?: "Not reported by this device"}", color = Muted, fontSize = 13.sp)
            Text("Voltage: ${b.voltageV?.let { String.format(Locale.US, "%.3f V", it) } ?: "Not reported by this device"}", color = Muted, fontSize = 13.sp)
            Text("Raw currentNow: " + (b.currentNowRaw?.let { if (it == Int.MIN_VALUE) "unsupported (INT_MIN)" else it.toString() } ?: "unavailable") + " µA", color = Muted, fontSize = 11.sp)
            Text("Raw currentAverage: " + (b.currentAverageRaw?.let { if (it == Int.MIN_VALUE) "unsupported (INT_MIN)" else it.toString() } ?: "unavailable") + " µA", color = Muted, fontSize = 11.sp)
            Text("Sysfs current: " + (b.sysfsCurrentRaw?.toString() ?: "unreadable") + (b.sysfsCurrentPath?.let { " at " + it } ?: ""), color = Muted, fontSize = 10.sp, lineHeight = 14.sp)
            Text("Raw voltage extra: " + (b.voltageExtraRaw?.toString() ?: "unavailable") + " mV", color = Muted, fontSize = 11.sp)
            Text("Sysfs voltage: " + (b.voltageSysfsRaw?.toString() ?: "unreadable") + (b.voltageSysfsPath?.let { " at " + it } ?: ""), color = Muted, fontSize = 10.sp, lineHeight = 14.sp)
            Text("These diagnostics distinguish a zero reading, an unsupported sentinel, and a readable sysfs value. Power uses battery current × pack voltage or measured counter deltas. USB-input current is never mislabeled as battery current.", color = Muted, fontSize = 11.sp, lineHeight = 16.sp)
        }
        CardBox {
            Text("Background tracking", color = Ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Text(if (notificationsAllowed) "Notifications are allowed. The ongoing notification indicates that battery and screen-state tracking is active." else "Notifications are blocked. Android can still show the app in its active-app controls, but allow notifications to see the tracking status.", color = Muted, fontSize = 12.sp, lineHeight = 18.sp)
            if (!notificationsAllowed) Button(onClick = { (context as? MainActivity)?.requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 4108) }) { Text("Allow notifications") }
        }
        CardBox {
            Text("Privacy and local history", color = Ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Text("Battery samples and app-usage/network totals are processed on this device and saved locally. This app does not request internet, location, phone-state, contacts or storage permissions.", color = Muted, fontSize = 12.sp, lineHeight = 18.sp)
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
private fun CardBox(modifier: Modifier = Modifier, roomy: Boolean = false, accent: Color? = null, content: @Composable ColumnScope.() -> Unit) {
    val surface = accent?.copy(alpha = 0.045f) ?: Color.White
    val outline = accent?.copy(alpha = 0.18f) ?: Color(0xFFE9ECF5)
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = surface),
        border = androidx.compose.foundation.BorderStroke(1.dp, outline),
        elevation = CardDefaults.cardElevation(defaultElevation = if (accent != null) 2.dp else 3.dp)
    ) { Column(Modifier.padding(if (roomy) 18.dp else 15.dp), verticalArrangement = Arrangement.spacedBy(3.dp), content = content) }
}

@Composable
private fun MetricTileSelector(selected: String, onSelected: (String) -> Unit, b: BatterySnapshot, accent: Color, modifier: Modifier = Modifier) {
    var expanded by remember { mutableStateOf(false) }
    val options = listOf("Power", "Voltage", "Current")
    val value = when (selected) {
        "Power" -> b.powerW?.let { String.format(Locale.US, "%.2f W", it) } ?: "Unavailable"
        "Current" -> b.currentMa?.let { String.format(Locale.US, "%.0f mA", it) } ?: "Unavailable"
        "Voltage" -> b.voltageV?.let { String.format(Locale.US, "%.3f V", it) } ?: "Unavailable"
        else -> "Unavailable"
    }
    Card(modifier, shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = accent.copy(alpha = 0.055f)), border = androidx.compose.foundation.BorderStroke(1.dp, accent.copy(alpha = 0.16f)), elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(selected, color = Muted, fontSize = 12.sp, modifier = Modifier.weight(1f), maxLines = 1)
                Box {
                    Text("⌄", color = accent, fontSize = 19.sp, modifier = Modifier.clickable { expanded = true }.padding(horizontal = 4.dp))
                    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                        options.forEach { option -> DropdownMenuItem(text = { Text(option) }, onClick = { onSelected(option); expanded = false }) }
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
    Card(modifier, shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = accent.copy(alpha = 0.055f)), border = androidx.compose.foundation.BorderStroke(1.dp, accent.copy(alpha = 0.16f)), elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)) {
        Column(Modifier.padding(12.dp)) {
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
        color = if (selected) Purple.copy(alpha = 0.14f) else Bg,
        contentColor = if (selected) Purple else Muted,
        border = if (selected) androidx.compose.foundation.BorderStroke(1.dp, Purple.copy(alpha = 0.25f)) else null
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
        val points = values.mapIndexed { index, value ->
            val x = left + (right - left) * index / (values.size - 1).toFloat()
            val y = bottom - ((value - low) / span) * (bottom - top)
            androidx.compose.ui.geometry.Offset(x, y)
        }
        val line = Path().apply {
            points.forEachIndexed { index, point -> if (index == 0) moveTo(point.x, point.y) else lineTo(point.x, point.y) }
        }
        val fill = Path().apply {
            moveTo(points.first().x, bottom)
            points.forEach { lineTo(it.x, it.y) }
            lineTo(points.last().x, bottom)
            close()
        }
        drawPath(fill, Brush.verticalGradient(listOf(color.copy(alpha = 0.20f), color.copy(alpha = 0.015f)), startY = top, endY = bottom))
        drawPath(line, color, style = Stroke(width = 3.dp.toPx()))
        val latest = points.last()
        drawCircle(color.copy(alpha = 0.18f), radius = 8.dp.toPx(), center = latest)
        drawCircle(color, radius = 3.5.dp.toPx(), center = latest)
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
        if (p.size < 6) null else runCatching {
            val t = p[0].toLong()
            Sample(t, p[1].toInt(), p[2].toFloatOrNull(), p[3].toFloatOrNull(), p[4].toFloatOrNull(), p[5].toFloatOrNull(),
                p.getOrNull(6)?.toBooleanStrictOrNull() ?: true, p.getOrNull(7)?.toLongOrNull() ?: t, p.getOrNull(8)?.toLongOrNull() ?: t,
                p.getOrNull(9)?.toBooleanStrictOrNull(), p.getOrNull(10)?.toLongOrNull(), p.getOrNull(11)?.toLongOrNull())
        }.getOrNull()
    }
}

private fun saveSamples(context: Context, samples: List<Sample>) {
    val raw = samples.joinToString(";") { s ->
        listOf(s.time.toString(), s.level.toString(), s.temp?.toString() ?: "", s.power?.toString() ?: "", s.voltage?.toString() ?: "", s.current?.toString() ?: "", s.screenOn.toString(), s.elapsed.toString(), s.uptime.toString(), s.plugged.toString(), s.energyNwh?.toString() ?: "", s.chargeCounterUah?.toString() ?: "").joinToString(",")
    }
    context.getSharedPreferences("battery_history", Context.MODE_PRIVATE).edit().putString("samples", raw).apply()
}

private fun energyDerivedCurrent(previous: Sample?, current: BatterySnapshot, now: Long): Float? {
    val before = previous?.energyNwh ?: return null
    val after = current.energyNwh ?: return null
    val voltage = current.voltageV ?: return null
    val elapsedMs = now - previous.time
    if (elapsedMs !in 5_000L..600_000L) return null
    val hours = elapsedMs / 3_600_000f
    val powerW = (after - before) / 1_000_000_000f / hours
    val ma = powerW * 1000f / voltage
    return ma.takeIf { abs(it) in 5f..10_000f }
}

private fun chargeDerivedCurrent(previous: Sample?, current: BatterySnapshot, now: Long): Float? {
    val before = previous?.chargeCounterUah ?: return null
    val after = current.chargeCounterUah ?: return null
    val elapsedMs = now - previous.time
    if (elapsedMs !in 5_000L..600_000L) return null
    val hours = elapsedMs / 3_600_000f
    // Charge counter is in µAh; µAh per hour gives µA, so convert to mA.
    val ma = (after - before) / hours / 1000f
    return ma.takeIf { abs(it) in 1f..10_000f }
}

private fun energyDerivedPower(previous: Sample?, current: BatterySnapshot, now: Long): Float? {
    val before = previous?.energyNwh ?: return null
    val after = current.energyNwh ?: return null
    val elapsedMs = now - previous.time
    if (elapsedMs !in 5_000L..600_000L) return null
    val hours = elapsedMs / 3_600_000f
    // Battery energy counter is nWh. Its absolute rate gives average battery power in watts.
    val watts = abs(after - before) / 1_000_000_000f / hours
    return watts.takeIf { it in 0.005f..50f }
}

private fun enrichBatterySnapshot(snapshot: BatterySnapshot, previous: Sample?, now: Long): BatterySnapshot {
    val power = energyDerivedPower(previous, snapshot, now)
    val current = snapshot.currentMa
        ?: energyDerivedCurrent(previous, snapshot, now)
        ?: chargeDerivedCurrent(previous, snapshot, now)
        ?: if (power != null && snapshot.voltageV != null) power * 1000f / snapshot.voltageV else null
    return snapshot.copy(currentMa = current, energyDerivedPowerW = power)
}
private fun readSysfsLong(paths: List<String>): Pair<Long, String>? {
    for (path in paths) {
        val value = runCatching { File(path).readText().trim().toLongOrNull() }.getOrNull()
        if (value != null && value != 0L) return value to path
    }
    return null
}

private fun readBatterySnapshot(context: Context, intent: Intent? = null): BatterySnapshot {
    val i = intent ?: context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    val level = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) ?: 0
    val scale = i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
    val percent = if (scale > 0) (level * 100) / scale else 0
    val temp = i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1)?.takeIf { it >= 0 }?.div(10f)
    val statusCode = i?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
    val status = when (statusCode) {
        BatteryManager.BATTERY_STATUS_CHARGING -> "Charging"
        BatteryManager.BATTERY_STATUS_FULL -> "Full"
        BatteryManager.BATTERY_STATUS_DISCHARGING -> "Discharging"
        BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "Not charging"
        else -> "Unknown"
    }
    val plugged = (i?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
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
    val voltageExtra = i?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)?.takeIf { it > 0 }?.div(1000f)
    val chargeCounter = manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
    val energyCounter = manager.getLongProperty(BatteryManager.BATTERY_PROPERTY_ENERGY_COUNTER)
    val energyNwh = energyCounter.takeIf { it > 0L }
    val voltageFromEnergy = if (chargeCounter > 0 && energyCounter > 0L) {
        (energyCounter.toDouble() / chargeCounter.toDouble() / 1000.0).toFloat().takeIf { it in 2.0f..10.0f }
    } else null
    val voltageSysfsReading = readSysfsLong(listOf(
        "/sys/class/power_supply/battery/voltage_now",
        "/sys/class/power_supply/bms/voltage_now",
        "/sys/class/power_supply/main/voltage_now",
        "/sys/class/power_supply/parallel/voltage_now",
        "/sys/class/power_supply/battery/voltage_avg",
        "/sys/class/power_supply/bms/voltage_avg"
    ))
    val voltageSysfs = voltageSysfsReading?.first?.let { raw ->
        when {
            abs(raw) >= 100_000L -> raw / 1_000_000f
            abs(raw) >= 1_000L -> raw / 1_000f
            else -> raw.toFloat()
        }
    }?.takeIf { it in 2.0f..10.0f }
    val voltage = voltageExtra ?: voltageFromEnergy ?: voltageSysfs

    val now = manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
    val average = manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE)
    // Discover battery-type power supplies instead of assuming one OEM path.
    // Never use USB current here: IBUS is charger input current, not battery current.
    val powerSupplyRoot = File("/sys/class/power_supply")
    val batterySupplyDirs = runCatching { powerSupplyRoot.listFiles()?.filter { dir ->
        runCatching { File(dir, "type").readText().trim().equals("Battery", ignoreCase = true) }.getOrDefault(false)
    } ?: emptyList() }.getOrDefault(emptyList())
    val batteryCurrentPaths = batterySupplyDirs.flatMap { dir ->
        listOf(File(dir, "current_now").path, File(dir, "current_avg").path)
    } + listOf(
        "/sys/class/power_supply/battery/current_now",
        "/sys/class/power_supply/bms/current_now",
        "/sys/class/power_supply/main/current_now",
        "/sys/class/power_supply/parallel/current_now",
        "/sys/class/power_supply/battery/current_avg",
        "/sys/class/power_supply/bms/current_avg",
        "/sys/class/power_supply/main/current_avg",
        "/sys/class/power_supply/parallel/current_avg"
    )
    val sysfsCurrentReading = readSysfsLong(batteryCurrentPaths.distinct())
    val sysfsCurrent = sysfsCurrentReading?.first

    fun toMilliAmps(raw: Long): Float? {
        if (raw == Long.MIN_VALUE || raw == 0L) return null
        // Linux power_supply current attributes and Android BatteryManager current
        // properties are reported in microamps.
        val ma = raw / 1000f
        return ma.takeIf { abs(it) >= 1f && abs(it) <= 10_000f }
    }
    val current = listOf(now, average).firstNotNullOfOrNull { raw ->
        if (raw == Int.MIN_VALUE) null else toMilliAmps(raw.toLong())
    } ?: sysfsCurrent?.let(::toMilliAmps)
    return BatterySnapshot(
        level = percent, temperatureC = temp, voltageV = voltage, currentMa = current,
        status = status, health = health, plugged = plugged, energyNwh = energyNwh,
        chargeCounterUah = chargeCounter.toLong().takeIf { it > 0L },
        currentNowRaw = now, currentAverageRaw = average,
        sysfsCurrentRaw = sysfsCurrentReading?.first, sysfsCurrentPath = sysfsCurrentReading?.second,
        voltageExtraRaw = i?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1),
        voltageSysfsRaw = voltageSysfsReading?.first, voltageSysfsPath = voltageSysfsReading?.second
    )
}

private data class BatterySession(val charging: Boolean, val start: Sample, val end: Sample) {
    val durationMs: Long get() = (end.time - start.time).coerceAtLeast(0L)
    val percentChange: Int get() = end.level - start.level
}
private fun buildSessions(samples: List<Sample>): List<BatterySession> {
    if (samples.size < 2) return emptyList()
    val ordered = samples.filter { it.plugged != null }.sortedBy { it.time }
    if (ordered.size < 2) return emptyList()
    val result = mutableListOf<BatterySession>()
    var start = ordered.first()
    var previous = start
    var charging = start.plugged == true
    for (sample in ordered.drop(1)) {
        // Only Android's physical plugged state starts or ends a charge session.
        if ((sample.plugged == true) != charging && sample.time > start.time) {
            result += BatterySession(charging, start, previous)
            start = sample
            charging = sample.plugged == true
        }
        previous = sample
    }
    if (previous.time > start.time) result += BatterySession(charging, start, previous)
    return result
}
private data class UsageSlice(val start: Long, val end: Long) {
    val duration: Long get() = (end - start).coerceAtLeast(0L)
}
private data class AppUsageRow(
    val packageName: String,
    val label: String,
    val foregroundMs: Long,
    val launches: Int,
    val estimatedDrainPct: Float?,
    val drainPerHour: Float?,
    val estimatedMah: Float?,
    val estimatedMa: Float?,
    val slices: List<UsageSlice>,
    val visibleMs: Long = foregroundMs,
    val foregroundServiceMs: Long = 0L,
    val standbyBucket: String = "Unavailable",
    val lastUsed: Long = 0L,
    val category: String = "Unknown",
    val installedAt: Long = 0L,
    val updatedAt: Long = 0L,
    val wifiBytes: Long? = null,
    val mobileBytes: Long? = null
)

private fun hasUsageAccess(context: Context): Boolean {
    val ops = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
    val mode = if (Build.VERSION.SDK_INT >= 29) {
        ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
    } else {
        @Suppress("DEPRECATION")
        ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
    }
    return mode == AppOpsManager.MODE_ALLOWED
}

private fun currentUsageSessionStart(samples: List<Sample>, plugged: Boolean): Long {
    val ordered = samples.sortedBy { it.time }
    val transition = ordered.indices.lastOrNull { index ->
        index > 0 && ordered[index].plugged != null && ordered[index - 1].plugged != null &&
            ordered[index].plugged == plugged && ordered[index - 1].plugged != plugged
    }
    return transition?.let { ordered[it].time }
        ?: max(System.currentTimeMillis() - 24L * 60 * 60 * 1000, ordered.firstOrNull()?.time ?: 0L)
}

private data class AppNetworkBytes(val wifi: Long?, val mobile: Long?)
private data class AppNetworkUsage(val byUid: Map<Int, AppNetworkBytes>, val wifiAvailable: Boolean, val mobileAvailable: Boolean)

private fun readPerAppNetworkBytes(context: Context, startTime: Long, endTime: Long): AppNetworkUsage {
    val manager = context.getSystemService(Context.NETWORK_STATS_SERVICE) as NetworkStatsManager
    val wifi = mutableMapOf<Int, Long>()
    val mobile = mutableMapOf<Int, Long>()
    fun collect(type: Int, target: MutableMap<Int, Long>): Boolean = try {
        val stats = manager.querySummary(type, null, startTime, endTime) ?: return false
        try {
            val bucket = NetworkStats.Bucket()
            while (stats.hasNextBucket()) {
                if (!stats.getNextBucket(bucket)) break
                if (bucket.uid >= 0) {
                    val bytes = (bucket.rxBytes + bucket.txBytes).coerceAtLeast(0L)
                    target[bucket.uid] = (target[bucket.uid] ?: 0L) + bytes
                }
            }
        } finally { stats.close() }
        true
    } catch (_: SecurityException) { false } catch (_: RuntimeException) { false }
    val wifiOk = collect(ConnectivityManager.TYPE_WIFI, wifi)
    // Null subscriberId queries all mobile networks without accessing SIM identity.
    val mobileOk = collect(ConnectivityManager.TYPE_MOBILE, mobile)
    val byUid = (wifi.keys + mobile.keys).associateWith { uid ->
        AppNetworkBytes(if (wifiOk) wifi[uid] ?: 0L else null, if (mobileOk) mobile[uid] ?: 0L else null)
    }
    return AppNetworkUsage(byUid, wifiOk, mobileOk)
}
private fun measuredDischargeMah(before: Sample, after: Sample): Float? {
    val elapsedMs = after.time - before.time
    if (elapsedMs !in 5_000L..180_000L || before.plugged != false || after.plugged != false) return null
    if (!before.screenOn || !after.screenOn) return null

    // Prefer the battery fuel-gauge charge counter (µAh).
    val chargeDeltaUah = if (before.chargeCounterUah != null && after.chargeCounterUah != null) {
        before.chargeCounterUah - after.chargeCounterUah
    } else 0L
    if (chargeDeltaUah in 10L..250_000L) return chargeDeltaUah / 1000f

    // Energy counter is in nWh. Convert the measured energy change to mAh.
    val energyDeltaNwh = if (before.energyNwh != null && after.energyNwh != null) {
        before.energyNwh - after.energyNwh
    } else 0L
    val voltage = listOfNotNull(before.voltage, after.voltage).average().toFloat()
    if (energyDeltaNwh > 0L && voltage in 2f..10f) {
        val mah = energyDeltaNwh / (1_000_000f * voltage)
        if (mah in 0.01f..250f) return mah
    }

    // Last fallback: integrate two valid live-current samples over the interval.
    val currentA = before.current?.let { abs(it) }
    val currentB = after.current?.let { abs(it) }
    if (currentA != null && currentB != null && currentA in 1f..10_000f && currentB in 1f..10_000f) {
        val averageMa = (currentA + currentB) / 2f
        val mah = averageMa * elapsedMs / 3_600_000f
        if (mah in 0.01f..250f) return mah
    }
    return null
}

private fun readAppUsage(context: Context, startTime: Long, samples: List<Sample>): List<AppUsageRow> {
    if (!hasUsageAccess(context)) return emptyList()
    val endTime = System.currentTimeMillis()
    val manager = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
    val events = manager.queryEvents(startTime, endTime)
    val slices = linkedMapOf<String, MutableList<UsageSlice>>()
    val launches = mutableMapOf<String, Int>()
    var activePackage: String? = null
    var activeStart = 0L
    fun closeActive(at: Long) {
        val pkg = activePackage ?: return
        if (at > activeStart) slices.getOrPut(pkg) { mutableListOf() }.add(UsageSlice(activeStart, at))
        activePackage = null
        activeStart = 0L
    }
    val event = UsageEvents.Event()
    while (events.hasNextEvent()) {
        events.getNextEvent(event)
        val pkg = event.packageName ?: continue
        val time = event.timeStamp
        val foreground = event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND ||
            (Build.VERSION.SDK_INT >= 29 && event.eventType == UsageEvents.Event.ACTIVITY_RESUMED)
        val background = event.eventType == UsageEvents.Event.MOVE_TO_BACKGROUND ||
            (Build.VERSION.SDK_INT >= 29 && (event.eventType == UsageEvents.Event.ACTIVITY_PAUSED || event.eventType == UsageEvents.Event.ACTIVITY_STOPPED))
        if (foreground) {
            if (activePackage != null) closeActive(time)
            activePackage = pkg
            activeStart = time
            launches[pkg] = (launches[pkg] ?: 0) + 1
        } else if (background && activePackage == pkg) {
            closeActive(time)
        }
    }
    closeActive(endTime)

    // Attribute measured battery-controller changes to whichever app was foreground
    // during each sample interval. This preserves changes in real consumption over time.
    val orderedSamples = samples.filter { it.time >= startTime }.sortedBy { it.time }
    val attributedMah = mutableMapOf<String, Float>()
    for ((before, after) in orderedSamples.zipWithNext()) {
        val intervalMah = measuredDischargeMah(before, after) ?: continue
        val activeByApp = slices.mapValues { (_, appSlices) ->
            appSlices.sumOf { slice ->
                (min(after.time, slice.end) - max(before.time, slice.start)).coerceAtLeast(0L)
            }.toLong()
        }.filterValues { it > 0L }
        // Only credit an interval when exactly one app owned the foreground time.
        // If the app changed during the 30s sampling window, discard that ambiguous interval
        // instead of dividing one battery reading between unrelated apps.
        if (activeByApp.size != 1) continue
        val (pkg, activeMs) = activeByApp.entries.first()
        if (activeMs < (after.time - before.time) * 0.75f) continue
        attributedMah[pkg] = (attributedMah[pkg] ?: 0f) + intervalMah
    }
    val battery = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
    val chargeCounter = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
    val level = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).coerceIn(1, 100)
    val capacityMah = if (chargeCounter > 0) (chargeCounter / 1000f) * 100f / level else null
    val usageStats = runCatching { manager.queryAndAggregateUsageStats(startTime, endTime) }.getOrNull() ?: emptyMap()
    val networkUsage = readPerAppNetworkBytes(context, startTime, endTime)

    return slices.mapNotNull { (pkg, intervals) ->
        val total = intervals.sumOf { it.duration }
        if (total <= 0L || pkg == context.packageName) null else {
            val mah = attributedMah[pkg]?.takeIf { it > 0f }
            val hours = total / 3_600_000f
            val equivalentMa = mah?.div(hours)?.takeIf { hours > 0f }
            val drain = if (mah != null && capacityMah != null) mah / capacityMah * 100f else null
            val rate = drain?.div(hours)?.takeIf { hours > 0f }
            val label = runCatching {
                context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(pkg, 0)).toString()
            }.getOrDefault(pkg.substringAfterLast('.'))
            val stats = usageStats[pkg]
            val info = runCatching { context.packageManager.getApplicationInfo(pkg, 0) }.getOrNull()
            val pkgInfo = runCatching { context.packageManager.getPackageInfo(pkg, 0) }.getOrNull()
            val bucket = "Unavailable"
            val category = when (info?.category) {
                android.content.pm.ApplicationInfo.CATEGORY_GAME -> "Game"
                android.content.pm.ApplicationInfo.CATEGORY_AUDIO -> "Audio"
                android.content.pm.ApplicationInfo.CATEGORY_VIDEO -> "Video"
                android.content.pm.ApplicationInfo.CATEGORY_IMAGE -> "Image"
                android.content.pm.ApplicationInfo.CATEGORY_SOCIAL -> "Social"
                android.content.pm.ApplicationInfo.CATEGORY_NEWS -> "News"
                android.content.pm.ApplicationInfo.CATEGORY_MAPS -> "Maps"
                android.content.pm.ApplicationInfo.CATEGORY_PRODUCTIVITY -> "Productivity"
                else -> "Uncategorized"
            }
            AppUsageRow(pkg, label, total, launches[pkg] ?: 0, drain, rate, mah, equivalentMa,
                intervals.sortedByDescending { it.end },
                if (Build.VERSION.SDK_INT >= 29) stats?.totalTimeVisible ?: total else total,
                if (Build.VERSION.SDK_INT >= 29) stats?.totalTimeForegroundServiceUsed ?: 0L else 0L, bucket,
                stats?.lastTimeUsed ?: intervals.maxOfOrNull { it.end } ?: 0L,
                category, pkgInfo?.firstInstallTime ?: 0L, pkgInfo?.lastUpdateTime ?: 0L,
                networkUsage.let { if (it.wifiAvailable) it.byUid[info?.uid ?: -1]?.wifi ?: 0L else null },
                networkUsage.let { if (it.mobileAvailable) it.byUid[info?.uid ?: -1]?.mobile ?: 0L else null })
        }
    }.sortedWith(compareByDescending<AppUsageRow> { it.estimatedDrainPct ?: -1f }.thenByDescending { it.foregroundMs }).take(20)
}

private fun appIconBitmap(context: Context, packageName: String): androidx.compose.ui.graphics.ImageBitmap? = runCatching {
    val drawable = context.packageManager.getApplicationIcon(packageName)
    val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
    val canvas = AndroidCanvas(bitmap)
    drawable.setBounds(0, 0, 96, 96)
    drawable.draw(canvas)
    bitmap.asImageBitmap()
}.getOrNull()

@Composable
private fun AppIcon(context: Context, packageName: String, modifier: Modifier = Modifier) {
    val bitmap = remember(packageName) { appIconBitmap(context, packageName) }
    if (bitmap != null) {
        Image(bitmap, contentDescription = null, modifier = modifier.clip(RoundedCornerShape(13.dp)))
    } else {
        Box(modifier.background(Bg, RoundedCornerShape(13.dp)), contentAlignment = Alignment.Center) {
            Text("APP", color = Muted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
        }
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
    return String.format(Locale.US, "%.2f GB", mb / 1024.0)
}
private fun timeLabel(ms: Long): String {
    val mins = ms.coerceAtLeast(0L) / 60_000L
    return if (mins >= 60) "${mins / 60}h ${mins % 60}m" else "${mins}m"
}
private fun timeOfDay(ms: Long): String =
    java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(ms))

@Composable
private fun AppUsageSection(context: Context, samples: List<Sample>, plugged: Boolean, onAppClick: (AppUsageRow) -> Unit) {
    val sessionStart = currentUsageSessionStart(samples, plugged)
    var refresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(sessionStart) {
        while (true) {
            delay(15_000L)
            refresh++
        }
    }
    var allowed by remember { mutableStateOf(hasUsageAccess(context)) }
    var usage by remember { mutableStateOf<List<AppUsageRow>>(emptyList()) }
    LaunchedEffect(refresh, sessionStart) {
        allowed = hasUsageAccess(context)
        usage = if (allowed) withContext(Dispatchers.IO) { readAppUsage(context, sessionStart, samples) } else emptyList()
    }
    val totalTime = usage.sumOf { it.foregroundMs }
    CardBox(roomy = true) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("APP USAGE", color = Ink, fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Text(if (plugged) "SINCE PLUG-IN" else "SINCE UNPLUG", color = Muted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
        }
        if (!allowed) {
            Text("Usage access enables app activity and per-app Wi-Fi/mobile data totals.", color = Muted, fontSize = 12.sp, lineHeight = 17.sp)
            Button(onClick = { context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }) {
                Text("Grant Usage access")
            }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Total foreground time", color = Muted, fontSize = 11.sp, modifier = Modifier.weight(1f))
                Text(timeLabel(totalTime), color = Ink, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
            if (usage.isEmpty()) {
                Text("No app activity recorded in this battery session yet.", color = Muted, fontSize = 12.sp)
            } else {
                usage.forEachIndexed { index, app ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onAppClick(app) }.padding(vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(11.dp)
                    ) {
                        AppIcon(context, app.packageName, Modifier.size(39.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(app.label, color = Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            Text("${timeLabel(app.foregroundMs)} used  ·  ${app.launches} launches", color = Ink, fontSize = 12.sp, fontWeight = FontWeight.Bold)

                        }
                        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(app.estimatedDrainPct?.let { String.format(Locale.US, "%.1f%% used", it) } ?: "—", color = Purple, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold)
                            Text(app.drainPerHour?.let { String.format(Locale.US, "%.1f%%/h", it) } ?: "Drain/h —", color = Ink, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                        Text("›", color = Muted, fontSize = 20.sp)
                    }
                    if (index != usage.lastIndex) Divider(color = Bg, thickness = 1.dp)
                }
            }
            Text("Estimated only from battery-counter changes during clear, single-app screen-on intervals. Ambiguous intervals are excluded.", color = Muted, fontSize = 10.sp, lineHeight = 14.sp)
        }
    }
}

@Composable
private fun ColumnScope.AppDetailsPage(app: AppUsageRow, samples: List<Sample>, onBack: () -> Unit) {
    val context = LocalContext.current
    val dateFormat = remember { java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM) }
    val dateTimeFormat = remember { java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT) }
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.End) {
            Text("‹ Back", color = Purple, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clickable { onBack() }.padding(6.dp))
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            AppIcon(context, app.packageName, Modifier.size(56.dp))
            Column(Modifier.weight(1f)) {
                Text(app.label, color = Ink, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text(app.packageName, color = Muted, fontSize = 10.sp, maxLines = 1)
            }
        }
        CardBox(roomy = true) {
            Text("ESTIMATED BATTERY USE", color = Muted, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.6.sp)
            Text(app.estimatedDrainPct?.let { String.format(Locale.US, "%.2f%%", it) } ?: "Not enough samples", color = Ink, fontSize = 30.sp, fontWeight = FontWeight.Bold)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column { Text("Drain / hour", color = Muted, fontSize = 10.sp); Text(app.drainPerHour?.let { String.format(Locale.US, "%.2f%%/h", it) } ?: "Unavailable", color = Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
                Column(horizontalAlignment = Alignment.End) { Text("Estimated mAh", color = Muted, fontSize = 10.sp); Text(app.estimatedMah?.let { String.format(Locale.US, "%.1f mAh", it) } ?: "Unavailable", color = Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
            }
            Divider(color = Bg)
            Text("Estimated average draw: " + (app.estimatedMa?.let { String.format(Locale.US, "%.0f mA", it) } ?: "Unavailable"), color = Muted, fontSize = 12.sp)
            Text("Based on battery-counter changes during clear screen-on intervals where this app was the only foreground app. This is an estimate, not a direct per-app sensor reading.", color = Muted, fontSize = 10.sp, lineHeight = 15.sp)
        }
        CardBox(roomy = true) {
            Text("USAGE", color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f)) { Text("Screen time", color = Muted, fontSize = 10.sp); Text(timeLabel(app.foregroundMs), color = Ink, fontSize = 18.sp, fontWeight = FontWeight.Bold); Spacer(Modifier.height(8.dp)); Text("Visible time", color = Muted, fontSize = 10.sp); Text(timeLabel(app.visibleMs), color = Ink, fontSize = 17.sp, fontWeight = FontWeight.Bold) }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) { Text("Launches", color = Muted, fontSize = 10.sp); Text("${app.launches}", color = Ink, fontSize = 18.sp, fontWeight = FontWeight.Bold); Spacer(Modifier.height(8.dp)); Text("Foreground service", color = Muted, fontSize = 10.sp); Text(timeLabel(app.foregroundServiceMs), color = Ink, fontSize = 17.sp, fontWeight = FontWeight.Bold) }
            }
            Divider(color = Bg)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column { Text("Standby bucket", color = Muted, fontSize = 10.sp); Text(app.standbyBucket, color = Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
                Column(horizontalAlignment = Alignment.End) { Text("Last used", color = Muted, fontSize = 10.sp); Text(if (app.lastUsed > 0L) dateTimeFormat.format(java.util.Date(app.lastUsed)) else "Unavailable", color = Ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
            }
        }
        CardBox(roomy = true) {
            Text("NETWORK", color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text("Usage totals for this app during the selected battery session.", color = Muted, fontSize = 11.sp, lineHeight = 16.sp)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column { Text("Wi-Fi", color = Muted, fontSize = 10.sp); Text(app.wifiBytes?.let(::formatBytes) ?: "Unavailable", color = Ink, fontSize = 15.sp, fontWeight = FontWeight.Bold) }
                Column(horizontalAlignment = Alignment.End) { Text("Mobile data", color = Muted, fontSize = 10.sp); Text(app.mobileBytes?.let(::formatBytes) ?: "Unavailable", color = Ink, fontSize = 15.sp, fontWeight = FontWeight.Bold) }
            }
            if (app.wifiBytes == null || app.mobileBytes == null) Text("Android did not return one or both network counters. Usage access must remain enabled.", color = Muted, fontSize = 10.sp)
        }
        CardBox(roomy = true) {
            Text("ABOUT THIS APP", color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f)) { Text("Category", color = Muted, fontSize = 10.sp); Text(app.category, color = Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) { Text("Installed", color = Muted, fontSize = 10.sp); Text(if (app.installedAt > 0L) dateFormat.format(java.util.Date(app.installedAt)) else "Unavailable", color = Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
            }
            Divider(color = Bg)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f)) { Text("Last updated", color = Muted, fontSize = 10.sp); Text(if (app.updatedAt > 0L) dateFormat.format(java.util.Date(app.updatedAt)) else "Unavailable", color = Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) { Text("Package", color = Muted, fontSize = 10.sp); Text(app.packageName.substringAfterLast("."), color = Ink, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) }
            }
        }
    }
}
@Composable
private fun DrainSection(samples: List<Sample>) {
    CardBox(roomy = true) {
        Text("DRAIN", color = Ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        DrainDetails(samples)
    }
}

@Composable
private fun HistoryTabCard(label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Card(modifier.height(54.dp).clickable { onClick() }, shape = RoundedCornerShape(17.dp),
        colors = CardDefaults.cardColors(containerColor = if (selected) Purple.copy(alpha = 0.10f) else Color.White),
        elevation = CardDefaults.cardElevation(defaultElevation = if (selected) 1.dp else 0.dp)) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(label, color = if (selected) Purple else Ink, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun EmptyHistory(message: String) { CardBox { Text(message, color = Muted, fontSize = 13.sp) } }
@Composable
private fun SessionCard(session: BatterySession) {
    val mins = session.durationMs / 60000L
    val duration = if (mins >= 60) "${mins / 60}h ${mins % 60}m" else "${mins}m"
    CardBox {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(if (session.charging) "Charge session" else "Discharge session", color = Ink, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Text(java.text.DateFormat.getDateTimeInstance().format(java.util.Date(session.start.time)), color = Muted, fontSize = 11.sp)
            }
            Text("${session.start.level}% → ${session.end.level}%", color = Purple, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        }
        Spacer(Modifier.height(8.dp))
        Text("$duration  ·  ${kotlin.math.abs(session.percentChange)}% ${if (session.charging) "gained" else "used"}", color = Muted, fontSize = 12.sp)
    }
}
@Composable
private fun RowScope.DrainMetricCard(title: String, duration: Long, used: Int, rate: String, accent: Color) {
    CardBox(Modifier.weight(1f)) {
        Text(title, color = Muted, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp)
        Text(timeLabel(duration), color = Ink, fontSize = 21.sp, fontWeight = FontWeight.Bold)
        Text("$used% battery", color = Ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        Text(rate, color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun DrainDetails(samples: List<Sample>) {
    val pairs = samples.takeLast(2880).sortedBy { it.time }.zipWithNext()
    // The first sample's screen state describes the interval up to the next transition sample.
    val screen = pairs.filter { it.first.screenOn }
    val off = pairs.filter { !it.first.screenOn }
    fun duration(list: List<Pair<Sample, Sample>>) = list.sumOf { (a, b) -> (b.time - a.time).coerceAtLeast(0L) }
    fun used(list: List<Pair<Sample, Sample>>) = list.sumOf { (a, b) -> (a.level - b.level).coerceAtLeast(0) }
    fun rate(list: List<Pair<Sample, Sample>>): String {
        val elapsed = duration(list)
        return if (elapsed < 60_000L) "Learning…" else String.format(Locale.US, "%.2f%% / hr", used(list) * 3_600_000f / elapsed)
    }
    val onMs = duration(screen)
    val offMs = duration(off)
    val onPct = used(screen)
    val offPct = used(off)
    val totalMs = onMs + offMs
    val totalPct = onPct + offPct
    val sleep = off.sumOf { (a, b) ->
        ((b.elapsed - a.elapsed) - (b.uptime - a.uptime)).coerceAtLeast(0L)
    }.coerceAtMost(offMs)
    val awake = (offMs - sleep).coerceAtLeast(0L)

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DrainMetricCard("SCREEN ON", onMs, onPct, rate(screen), Purple)
            DrainMetricCard("SCREEN OFF", offMs, offPct, rate(off), Blue)
        }
        CardBox {
            Text("COMBINED AVERAGE", color = Muted, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column {
                    Text(timeLabel(totalMs), color = Ink, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Text("$totalPct% battery used", color = Muted, fontSize = 11.sp)
                }
                Text(if (totalMs < 60_000L) "Learning…" else String.format(Locale.US, "%.2f%% / hr", totalPct * 3_600_000f / totalMs),
                    color = Green, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
        }
        CardBox {
            Text("SCREEN-OFF BREAKDOWN", color = Ink, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("Deep sleep", color = Muted, fontSize = 10.sp)
                    Text(timeLabel(sleep), color = Ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                }
                Column(Modifier.weight(1f)) {
                    Text("Held awake", color = Muted, fontSize = 10.sp)
                    Text(timeLabel(awake), color = Ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                }
            }
            if (offMs == 0L) Text("Screen-off data starts recording when the screen next turns off.", color = Muted, fontSize = 10.sp)
        }
        Text("App drain is attributed only during foreground intervals with battery samples. Screen-off drain remains a device-wide total.", color = Muted, fontSize = 10.sp, lineHeight = 14.sp)
    }
}
