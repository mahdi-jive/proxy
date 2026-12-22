package app.freeroute

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FreeRouteApp() {
    val repository = remember { ServerRepository() }
    val events = remember {
        mutableStateListOf(ActivityEvent(
            now(), "برنامه آماده است",
            "برای دریافت فهرست سرورها، به‌روزرسانی را بزنید.", EventKind.SUCCESS
        ))
    }
    val servers = remember { mutableStateListOf<ServerItem>() }
    val scope = rememberCoroutineScope()
    var isRefreshing by remember { mutableStateOf(false) }
    var selectedServerId by remember { mutableStateOf<String?>(null) }

    fun addEvent(message: String, detail: String? = null, kind: EventKind = EventKind.INFO) {
        events.add(0, ActivityEvent(now(), message, detail, kind))
        while (events.size > 200) events.removeAt(events.lastIndex)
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
                addEvent("فهرست سرورها دریافت شد", "${result.size} کانفیگ از سرویس دریافت شد.", EventKind.SUCCESS)
            } catch (error: Exception) {
                addEvent("دریافت فهرست سرورها ناموفق بود", error.message ?: "ارتباط با سرویس برقرار نشد.", EventKind.ERROR)
            } finally {
                isRefreshing = false
            }
        }
    }

    LaunchedEffect(Unit) {
        refreshServers()
    }

    MaterialTheme {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text("FreeRoute", fontWeight = FontWeight.SemiBold)
                            Text("اتصال ساده، گزارش شفاف", fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    },
                    actions = {
                        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.padding(end = 16.dp)) {
                            Text("VPN قطع است", modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp), fontSize = 11.sp)
                        }
                    }
                )
            }
        ) { padding ->
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    Spacer(Modifier.height(4.dp))
                    ConnectionCard(onConnect = {
                        addEvent("موتور اتصال هنوز آماده نیست",
                            "فهرست سرورها فعال است؛ اتصال واقعی پس از ادغام و تست موتور VPN فعال می‌شود.",
                            EventKind.WARNING)
                    })
                }
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("سرورها", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.weight(1f))
                        OutlinedButton(enabled = !isRefreshing, onClick = ::refreshServers) {
                            if (isRefreshing) CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            else Icon(Icons.Default.Refresh, contentDescription = null)
                            Text("به‌روزرسانی", modifier = Modifier.padding(start = 6.dp))
                        }
                    }
                }
                if (servers.isEmpty()) {
                    item {
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                            Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(if (isRefreshing) "در حال دریافت سرورها..." else "هنوز سروری دریافت نشده است", fontWeight = FontWeight.Medium)
                                Text("فهرست از سرویس Cloudflare دریافت می‌شود.",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                            }
                        }
                    }
                } else {
                    items(servers, key = { it.id }) { server ->
                        ServerRow(server, selectedServerId == server.id) {
                            selectedServerId = server.id
                            addEvent("سرور انتخاب شد", "${server.protocol.uppercase()} · ${server.label ?: server.id.take(8)}")
                        }
                    }
                }
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.List, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text("گزارش فعالیت", modifier = Modifier.padding(start = 8.dp),
                            fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.weight(1f))
                        Text("${events.size} رویداد", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
                        IconButton(onClick = {
                            events.clear()
                            addEvent("گزارش فعالیت پاک شد", kind = EventKind.SUCCESS)
                        }) { Icon(Icons.Default.DeleteOutline, contentDescription = "پاک کردن گزارش") }
                    }
                }
                items(events) { EventRow(it) }
                item { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
}

@Composable
private fun ConnectionCard(onConnect: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surface) {
                Icon(Icons.Default.Bolt, contentDescription = null, modifier = Modifier.padding(18.dp),
                    tint = MaterialTheme.colorScheme.primary)
            }
            Spacer(Modifier.height(12.dp))
            Text("هنوز متصل نیستید", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleLarge)
            Text("سرورها از سرویس دریافت می‌شوند؛ موتور اتصال در دست توسعه است.",
                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
            Spacer(Modifier.height(16.dp))
            Button(onClick = onConnect, modifier = Modifier.fillMaxWidth()) { Text("اتصال هوشمند") }
        }
    }
}

@Composable
private fun ServerRow(server: ServerItem, selected: Boolean, onClick: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor =
            if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface),
        border = CardDefaults.outlinedCardBorder()) {
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(server.label ?: "سرور ${server.id.take(8)}", fontWeight = FontWeight.Medium, fontSize = 14.sp)
                Text("${server.protocol.uppercase()} · ${server.countryCode ?: "موقعیت نامشخص"}",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
            }
            Text(if (selected) "انتخاب‌شده" else "آماده بررسی",
                color = MaterialTheme.colorScheme.primary, fontSize = 11.sp)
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
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.Top) {
        Surface(shape = CircleShape, color = color.copy(alpha = 0.13f)) {
            Spacer(Modifier.padding(5.dp).background(color, CircleShape))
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
