package app.freeroute

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import java.time.LocalTime
import java.time.format.DateTimeFormatter

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { FreeRouteApp() }
    }
}

private enum class EventKind { SUCCESS, INFO, WARNING, ERROR }
private data class ActivityEvent(
    val time: String,
    val message: String,
    val detail: String? = null,
    val kind: EventKind = EventKind.INFO
)
private enum class ProbeState { WAITING, TESTING, REACHABLE, SLOW, FAILED, UDP_UNVERIFIED }
private data class ScannedServer(
    val server: ServerItem,
    val state: ProbeState,
    val pingMs: Long? = null,
    val failures: Int = 0,
    val detail: String? = null
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FreeRouteApp() {
    val repository = remember { ServerRepository() }
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("server_scanner", Context.MODE_PRIVATE) }
    // Reset scanner state created by the old retry loop: it could blacklist every
    // TCP server during a single scan, before the user ever tried a VPN tunnel.
    remember(prefs) {
        if (prefs.getInt("scanner_state_version", 0) < 2) {
            prefs.edit().apply {
                remove("blacklist")
                prefs.all.keys.filter { it.startsWith("failures_") }.forEach(::remove)
                putInt("scanner_state_version", 2)
            }.apply()
        }
        true
    }
    var pendingConfig by remember { mutableStateOf<String?>(null) }
    var vpnState by remember { mutableStateOf("DISCONNECTED") }
    var isRefreshing by remember { mutableStateOf(false) }
    var isScanning by remember { mutableStateOf(false) }
    var selectedServerId by remember { mutableStateOf<String?>(null) }
    var selectedTab by remember { mutableIntStateOf(0) }
    var totalServers by remember { mutableIntStateOf(0) }
    var blacklistedCount by remember { mutableIntStateOf(0) }
    val servers = remember { mutableStateListOf<ServerItem>() }
    val visibleServers = remember { mutableStateListOf<ScannedServer>() }
    val events = remember {
        mutableStateListOf(ActivityEvent(now(), "برنامه آماده است",
            "برای دریافت و بررسی خودکار سرورها، به‌روزرسانی را بزنید.", EventKind.SUCCESS))
    }
    val scope = rememberCoroutineScope()
    var scanJob by remember { mutableStateOf<Job?>(null) }
    var autoConnectCandidates by remember { mutableStateOf<List<ServerItem>>(emptyList()) }
    var autoConnectIndex by remember { mutableIntStateOf(0) }
    var autoConnectActive by remember { mutableStateOf(false) }
    var retryPending by remember { mutableStateOf(false) }

    fun addEvent(message: String, detail: String? = null, kind: EventKind = EventKind.INFO) {
        events.add(0, ActivityEvent(now(), message, detail, kind))
        while (events.size > 500) events.removeAt(events.lastIndex)
    }

    fun startScan(source: List<ServerItem>) {
        scanJob?.cancel()
        scanJob = scope.launch {
            isScanning = true
            visibleServers.clear()
            val blacklist = prefs.getStringSet("blacklist", emptySet()).orEmpty().toMutableSet()
            blacklistedCount = blacklist.size
            // Each server is probed once per scan. Failed entries naturally fall behind\n            // the next batch; counters accumulate across refreshes, not in a tight loop.\n            val queue = ArrayDeque(source.filter { it.id !in blacklist }.distinctBy { it.id })
            val udpCandidates = mutableListOf<ServerItem>()
            addEvent("بررسی هوشمند شروع شد", "حداکثر ۵ سرور هم‌زمان بررسی می‌شوند.", EventKind.INFO)

            try {
                while (queue.isNotEmpty() && isScanning) {
                    val batch = mutableListOf<ServerItem>()
                    repeat(5) { if (queue.isNotEmpty()) batch += queue.removeFirst() }
                    visibleServers.clear()
                    visibleServers.addAll(batch.map { server ->
                        val udp = server.protocol.equals("hysteria2", true) ||
                            server.protocol.equals("tuic", true) || server.protocol.equals("hy2", true)
                        if (udp) {
                            udpCandidates += server
                            ScannedServer(server, ProbeState.UDP_UNVERIFIED,
                                detail = "پروتکل UDP؛ بررسی TCP برای آن معتبر نیست")
                        } else ScannedServer(server, ProbeState.TESTING)
                    })
                    val tcpBatch = batch.filterNot { it.protocol.equals("hysteria2", true) ||
                        it.protocol.equals("tuic", true) || it.protocol.equals("hy2", true) }

                    val results = tcpBatch.map { server ->
                        async {
                            val result = ServerProbe.probe(server.configUri)
                            server to result
                        }
                    }.awaitAll()

                    val reachable = mutableListOf<Pair<ServerItem, Long>>()
                    results.forEach { (server, result) ->
                        val index = visibleServers.indexOfFirst { it.server.id == server.id }
                        val oldFailures = prefs.getInt("failures_${server.id}", 0)
                        if (result.reachable && result.latencyMs != null) {
                            prefs.edit().putInt("failures_${server.id}", 0).apply()
                            reachable += server to result.latencyMs
                            if (index >= 0) visibleServers[index] = ScannedServer(
                                server, if (result.latencyMs > 400) ProbeState.SLOW else ProbeState.REACHABLE,
                                result.latencyMs, detail = "پورت TCP پاسخ داد؛ تونل VPN هنوز تست نشده است")
                            addEvent("پاسخ سرور دریافت شد",
                                "${server.label ?: server.id.take(8)} · ${result.latencyMs} ms", EventKind.SUCCESS)
                        } else {
                            val failures = oldFailures + 1
                            prefs.edit().putInt("failures_${server.id}", failures).apply()
                            val blacklistedNow = failures >= 5
                            if (blacklistedNow) {
                                blacklist += server.id
                                prefs.edit().putStringSet("blacklist", blacklist).apply()
                                blacklistedCount = blacklist.size
                            }
                            if (index >= 0) visibleServers[index] = ScannedServer(
                                server, ProbeState.FAILED, failures = failures,
                                detail = if (blacklistedNow) "۵ بار ناموفق؛ انتقال به لیست سیاه"
                                    else "ناموفق؛ انتقال به انتهای صف ($failures/5)")
                            addEvent(if (blacklistedNow) "سرور به لیست سیاه منتقل شد" else "سرور پاسخ نداد",
                                "${server.label ?: server.id.take(8)} · تلاش $failures از ۵ · ${result.error.orEmpty()}",
                                if (blacklistedNow) EventKind.WARNING else EventKind.INFO)
                        }
                    }

                    if (reachable.isNotEmpty()) {
                        val best = reachable.minWithOrNull(compareBy<Pair<ServerItem, Long>>(
                            { if (it.second > 400) 1 else 0 }, { it.second }))!!
                        selectedServerId = best.first.id
                        visibleServers.sortWith(compareBy<ScannedServer>(
                            { if (it.pingMs == null) 2 else if (it.pingMs > 400) 1 else 0 },
                            { it.pingMs ?: Long.MAX_VALUE }))
                        isScanning = false
                        addEvent("کاندید قابل دسترس پیدا شد",
                            "${best.first.label ?: best.first.id.take(8)} · ${best.second} ms",
                            EventKind.SUCCESS)
                        break
                    }
                }

                if (isScanning && queue.isEmpty()) {
                    if (udpCandidates.isNotEmpty()) {
                        visibleServers.clear()
                        visibleServers.addAll(udpCandidates.take(5).map {
                            ScannedServer(it, ProbeState.UDP_UNVERIFIED,
                                detail = "برای UDP باید تونل واقعی برقرار شود؛ پینگ TCP قابل استفاده نیست")
                        })
                        addEvent("سرور TCP قابل دسترسی پیدا نشد",
                            "${udpCandidates.size} سرور UDP برای انتخاب دستی باقی مانده‌اند.", EventKind.WARNING)
                    } else {
                        visibleServers.clear()
                        addEvent("بررسی سرورها تمام شد", "سرور قابل دسترسی پیدا نشد.", EventKind.WARNING)
                    }
                    isScanning = false
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                addEvent("خطا در بررسی سرورها", error.message, EventKind.ERROR)
                isScanning = false
            } finally {
                isScanning = false
            }
        }
    }

    fun refreshServers() {
        if (isRefreshing) return
        scope.launch {
            isRefreshing = true
            addEvent("در حال دریافت فهرست سرورها")
            try {
                val result = repository.getServers()
                servers.clear()
                servers.addAll(result)
                totalServers = result.size
                addEvent("فهرست سرورها دریافت شد", "${result.size} کانفیگ دریافت شد.", EventKind.SUCCESS)
                startScan(result)
            } catch (error: Exception) {
                addEvent("دریافت فهرست سرورها ناموفق بود", error.message, EventKind.ERROR)
            } finally {
                isRefreshing = false
            }
        }
    }

    val vpnPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()) { result ->
        val config = pendingConfig
        if (result.resultCode == Activity.RESULT_OK && !config.isNullOrBlank()) {
            FreerouteVpnService.sendConnect(context, config)
            addEvent("درخواست اتصال ارسال شد", "در حال راه‌اندازی موتور VPN")
        } else {
            autoConnectActive = false
            vpnState = "DISCONNECTED"
            addEvent("مجوز VPN صادر نشد", "برای اتصال باید مجوز اندروید را تأیید کنید.", EventKind.WARNING)
        }
        pendingConfig = null
    }

    fun attemptNextAutoServer() {
        if (!autoConnectActive) return
        while (autoConnectIndex < autoConnectCandidates.size) {
            val server = autoConnectCandidates[autoConnectIndex++]
            selectedServerId = server.id
            val config = try {
                SingBoxConfigBuilder.fromShareLink(server.configUri)
            } catch (error: Exception) {
                addEvent("کانفیگ نامعتبر؛ تلاش برای سرور بعدی",
                    "${server.label ?: server.id.take(8)} · ${error.message}", EventKind.WARNING)
                continue
            }
            pendingConfig = config
            vpnState = "CONNECTING"
            addEvent("تلاش خودکار برای اتصال",
                "${server.label ?: server.id.take(8)} · ${server.protocol.uppercase()}")
            val permission = VpnService.prepare(context)
            if (permission == null) {
                FreerouteVpnService.sendConnect(context, config)
            } else {
                vpnPermissionLauncher.launch(permission)
            }
            return
        }
        autoConnectActive = false
        vpnState = "ERROR"
        addEvent("اتصال خودکار ناموفق بود",
            "تمام سرورهای قابل بررسی امتحان شدند؛ سرور سالمی پیدا نشد.", EventKind.ERROR)
    }

    fun scheduleNextAutoServer(reason: String) {
        if (!autoConnectActive || retryPending) return
        retryPending = true
        scope.launch {
            delay(900)
            retryPending = false
            if (autoConnectActive) {
                addEvent("تعویض خودکار سرور", reason, EventKind.WARNING)
                attemptNextAutoServer()
            }
        }
    }

    fun requestVpnConnection() {
        val blacklist = prefs.getStringSet("blacklist", emptySet()).orEmpty()
        val preferred = visibleServers
            .filter { it.state == ProbeState.REACHABLE || it.state == ProbeState.SLOW || it.state == ProbeState.UDP_UNVERIFIED }
            .sortedWith(compareBy<ScannedServer>(
                { if (it.state == ProbeState.REACHABLE) 0 else if (it.state == ProbeState.SLOW) 1 else 2 },
                { it.pingMs ?: Long.MAX_VALUE }))
            .map { it.server }
        val candidates = buildList {
            servers.firstOrNull { it.id == selectedServerId && it.id !in blacklist }?.let { add(it) }
            preferred.filter { it.id !in blacklist }.forEach { add(it) }
            servers.filter { it.id !in blacklist }.forEach { add(it) }
        }.distinctBy { it.id }
        if (candidates.isEmpty()) {
            addEvent("سروری برای اتصال وجود ندارد", "فهرست سرورها خالی است یا همه در لیست سیاه هستند.", EventKind.WARNING)
            return
        }
        autoConnectCandidates = candidates
        autoConnectIndex = 0
        autoConnectActive = true
        retryPending = false
        addEvent("اتصال هوشمند شروع شد",
            "${candidates.size} سرور به‌ترتیب اولویت برای اتصال واقعی بررسی می‌شوند.", EventKind.SUCCESS)
        attemptNextAutoServer()
    }

    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val state = intent?.getStringExtra(FreerouteVpnService.EXTRA_STATE) ?: return
                val message = intent.getStringExtra(FreerouteVpnService.EXTRA_MESSAGE) ?: state
                when (state) {
                    "CONNECTING" -> vpnState = "CONNECTING"
                    "CONNECTED" -> vpnState = "VERIFYING"
                    "INTERNET_VERIFIED" -> {
                        vpnState = "CONNECTED"
                        selectedServerId?.let { id ->
                            prefs.edit().putInt("vpn_failures_$id", 0).apply()
                        }
                    }
                    "TUNNEL_NO_INTERNET", "ERROR" -> {
                        vpnState = "ERROR"
                        if (autoConnectActive) {
                            selectedServerId?.let { id ->
                                val failures = prefs.getInt("vpn_failures_$id", 0) + 1
                                prefs.edit().putInt("vpn_failures_$id", failures).apply()
                                if (failures >= 5) {
                                    val blocked = prefs.getStringSet("blacklist", emptySet()).orEmpty().toMutableSet()
                                    blocked.add(id)
                                    prefs.edit().putStringSet("blacklist", blocked).apply()
                                    blacklistedCount = blocked.size
                                    addEvent("سرور پس از ۵ شکست وارد لیست سیاه شد", id.take(12), EventKind.WARNING)
                                }
                            }
                            scheduleNextAutoServer(message)
                        }
                    }
                    "DISCONNECTED" -> {
                        if (!autoConnectActive) {
                            vpnState = "DISCONNECTED"
                        } else {
                            vpnState = "CONNECTING"
                            scheduleNextAutoServer("تونل VPN به‌صورت غیرمنتظره قطع شد")
                        }
                    }
                }
                val kind = when (state) {
                    "INTERNET_VERIFIED", "SUCCESS" -> EventKind.SUCCESS
                    "WARNING", "TUNNEL_NO_INTERNET" -> EventKind.WARNING
                    "ERROR" -> EventKind.ERROR
                    else -> EventKind.INFO
                }
                addEvent(message, kind = kind)
            }
        }
        val filter = IntentFilter(FreerouteVpnService.ACTION_EVENT)
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else context.registerReceiver(receiver, filter)
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }

    LaunchedEffect(Unit) { refreshServers() }

    MaterialTheme {
        Scaffold(topBar = {
            TopAppBar(title = {
                Column {
                    Text("FreeRoute", fontWeight = FontWeight.SemiBold)
                    Text("اتصال ساده، گزارش شفاف", fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }, actions = {
                Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.padding(end = 12.dp)) {
                    Text(if (vpnState == "CONNECTED") "VPN فعال" else if (vpnState == "CONNECTING" || vpnState == "VERIFYING")
                        "در حال اتصال" else "VPN قطع است",
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp), fontSize = 11.sp)
                }
            })
        }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                TabRow(selectedTabIndex = selectedTab) {
                    Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("سرورها") })
                    Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 },
                        text = { Text("گزارش فعالیت (${events.size})") })
                }
                if (selectedTab == 0) {
                    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        item {
                            Spacer(Modifier.height(4.dp))
                            ConnectionCard(vpnState, selectedServerId != null, ::requestVpnConnection) {
                                autoConnectActive = false
                                retryPending = false
                                FreerouteVpnService.sendDisconnect(context)
                                vpnState = "DISCONNECTED"
                                addEvent("درخواست قطع اتصال ارسال شد")
                            }
                        }
                        item {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("سرورهای پیشنهادی", fontWeight = FontWeight.SemiBold,
                                        style = MaterialTheme.typography.titleMedium)
                                    Text("$totalServers سرور · حداکثر ۵ مورد در هر مرحله",
                                        fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                OutlinedButton(enabled = !isRefreshing && !isScanning, onClick = ::refreshServers) {
                                    if (isRefreshing) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                    else Icon(Icons.Default.Refresh, null)
                                    Text("به‌روزرسانی", modifier = Modifier.padding(start = 5.dp))
                                }
                            }
                        }
                        if (isScanning) item {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                Text("در حال بررسی و جایگزینی خودکار سرورها…",
                                    Modifier.padding(start = 10.dp), fontSize = 12.sp)
                            }
                        }
                        if (visibleServers.isEmpty() && !isScanning) item {
                            Text("هنوز سروری برای نمایش وجود ندارد.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        items(visibleServers, key = { it.server.id }) { item ->
                            ServerRow(item, selectedServerId == item.server.id) {
                                selectedServerId = item.server.id
                                addEvent("سرور انتخاب شد",
                                    "${item.server.protocol.uppercase()} · ${item.server.label ?: item.server.id.take(8)}")
                            }
                        }
                        item {
                            Text("لیست سیاه: $blacklistedCount سرور",
                                Modifier.padding(vertical = 10.dp), fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                } else {
                    Column(Modifier.fillMaxSize()) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text("${events.size} رویداد ثبت‌شده", Modifier.weight(1f),
                                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                            IconButton(onClick = {
                                val text = events.joinToString("\n") {
                                    "[${it.time}] ${it.message}" + (it.detail?.let { d -> " — $d" } ?: "")
                                }
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                clipboard.setPrimaryClip(ClipData.newPlainText("FreeRoute activity", text))
                                Toast.makeText(context, "گزارش در کلیپ‌بورد کپی شد", Toast.LENGTH_SHORT).show()
                            }) { Icon(Icons.Default.ContentCopy, contentDescription = "کپی گزارش") }
                            IconButton(onClick = {
                                events.clear()
                                addEvent("گزارش فعالیت پاک شد", kind = EventKind.SUCCESS)
                            }) { Icon(Icons.Default.DeleteOutline, contentDescription = "پاک کردن گزارش") }
                        }
                        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                            items(events) { EventRow(it) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectionCard(vpnState: String, hasSelection: Boolean,
    onConnect: () -> Unit, onDisconnect: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.fillMaxWidth().padding(18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surface) {
                Icon(Icons.Default.Bolt, null, Modifier.padding(16.dp), tint = MaterialTheme.colorScheme.primary)
            }
            Spacer(Modifier.height(8.dp))
            Text(when (vpnState) {
                "CONNECTED" -> "اتصال VPN تأیید شد"
                "VERIFYING" -> "تونل فعال؛ در حال تست اینترنت…"
                "CONNECTING" -> "در حال اتصال و بررسی سرورها…"
                "ERROR" -> "این سرور وصل نشد؛ تلاش بعدی…"
                else -> "آماده اتصال"
            }, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleLarge)
            Text(if (hasSelection) "با اتصال هوشمند، سرورهای بعدی خودکار امتحان می‌شوند."
                else "پس از پیدا شدن سرور، اتصال هوشمند را شروع کنید.",
                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
            Spacer(Modifier.height(12.dp))
            if (vpnState in setOf("CONNECTED", "VERIFYING", "CONNECTING"))
                OutlinedButton(onClick = onDisconnect, Modifier.fillMaxWidth()) { Text("قطع اتصال") }
            else Button(onClick = onConnect, enabled = hasSelection, modifier = Modifier.fillMaxWidth()) {
                Text("اتصال هوشمند")
            }
        }
    }
}

@Composable
private fun ServerRow(item: ScannedServer, selected: Boolean, onClick: () -> Unit) {
    val (label, color) = when (item.state) {
        ProbeState.WAITING -> "در انتظار تست" to MaterialTheme.colorScheme.onSurfaceVariant
        ProbeState.TESTING -> "در حال تست…" to MaterialTheme.colorScheme.primary
        ProbeState.REACHABLE -> "پورت پاسخ داد" to Color(0xFF2E7D32)
        ProbeState.SLOW -> "پینگ بالاتر از ۴۰۰" to Color(0xFFB26A00)
        ProbeState.FAILED -> "بدون پاسخ" to MaterialTheme.colorScheme.error
        ProbeState.UDP_UNVERIFIED -> "نیازمند تست تونل UDP" to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Card(modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor =
            if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface),
        border = CardDefaults.outlinedCardBorder()) {
        Row(Modifier.fillMaxWidth().padding(13.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(item.server.label ?: "سرور ${item.server.id.take(8)}",
                    fontWeight = FontWeight.Medium, fontSize = 14.sp)
                Text("${item.server.protocol.uppercase()} · ${item.server.countryCode ?: "موقعیت نامشخص"}",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
                item.detail?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 10.sp) }
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(label, color = color, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                Text(item.pingMs?.let { "${it} ms" } ?: if (item.state == ProbeState.FAILED)
                    "${item.failures}/5" else "—",
                    fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                if (selected) Text("انتخاب‌شده", color = MaterialTheme.colorScheme.primary, fontSize = 10.sp)
            }
        }
    }
}

@Composable
private fun EventRow(event: ActivityEvent) {
    val color = when (event.kind) {
        EventKind.SUCCESS -> Color(0xFF2E7D32)
        EventKind.INFO -> MaterialTheme.colorScheme.primary
        EventKind.WARNING -> Color(0xFFB26A00)
        EventKind.ERROR -> MaterialTheme.colorScheme.error
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.Top) {
        Surface(shape = CircleShape, color = color.copy(alpha = 0.13f)) {
            Spacer(Modifier.padding(5.dp).size(5.dp))
        }
        Column(Modifier.weight(1f).padding(start = 10.dp)) {
            Text(event.message, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            event.detail?.let { Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Text(event.time, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
}

private fun now(): String = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss"))
