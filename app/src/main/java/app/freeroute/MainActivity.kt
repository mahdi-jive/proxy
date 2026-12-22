package app.freeroute

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
    val events = remember {
        mutableStateListOf(
            ActivityEvent(now(), "برنامه آماده است",
                "برای دریافت فهرست سرورها، به‌روزرسانی را بزنید.", EventKind.SUCCESS)
        )
    }
    var isRefreshing by remember { mutableStateOf(false) }
    var isConnecting by remember { mutableStateOf(false) }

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
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.padding(end = 16.dp)
                        ) {
                            Text("آفلاین", modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                fontSize = 11.sp)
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
                    ConnectionCard(isConnecting = isConnecting, onConnect = {
                        isConnecting = true
                        events.add(0, ActivityEvent(now(), "درخواست اتصال ثبت شد"))
                        events.add(0, ActivityEvent(now(),
                            "موتور VPN هنوز نصب و پیکربندی نشده است",
                            "اتصال واقعی در مرحله بعد با libbox اضافه می‌شود.", EventKind.WARNING))
                        isConnecting = false
                    })
                }
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("سرورها", fontWeight = FontWeight.SemiBold,
                            style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.weight(1f))
                        OutlinedButton(enabled = !isRefreshing, onClick = {
                            isRefreshing = true
                            events.add(0, ActivityEvent(now(), "دریافت فهرست سرورها شروع شد"))
                            events.add(0, ActivityEvent(now(), "آدرس API هنوز تنظیم نشده است",
                                "پس از استقرار Cloudflare Worker، آدرس آن در تنظیمات build قرار می‌گیرد.",
                                EventKind.WARNING))
                            isRefreshing = false
                        }) {
                            if (isRefreshing) CircularProgressIndicator(
                                modifier = Modifier.size(16.dp), strokeWidth = 2.dp
                            ) else Icon(Icons.Default.Refresh, contentDescription = null)
                            Text("به‌روزرسانی", modifier = Modifier.padding(start = 6.dp))
                        }
                    }
                }
                item {
                    Card(colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                    )) {
                        Column(Modifier.fillMaxWidth().padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("هنوز سروری دریافت نشده است", fontWeight = FontWeight.Medium)
                            Text("بعد از راه‌اندازی API، فهرست سرورها اینجا نمایش داده می‌شود.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                        }
                    }
                }
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Terminal, contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary)
                        Text("گزارش فعالیت", modifier = Modifier.padding(start = 8.dp),
                            fontWeight = FontWeight.SemiBold,
                            style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.weight(1f))
                        Text("${events.size} رویداد",
                            color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
                    }
                }
                items(events) { EventRow(it) }
                item { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
}

@Composable
private fun ConnectionCard(isConnecting: Boolean, onConnect: () -> Unit) {
    Card(colors = CardDefaults.cardColors(
        containerColor = MaterialTheme.colorScheme.surfaceVariant
    ), shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.fillMaxWidth().padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surface) {
                Icon(Icons.Default.Bolt, contentDescription = null,
                    modifier = Modifier.padding(18.dp), tint = MaterialTheme.colorScheme.primary)
            }
            Spacer(Modifier.height(12.dp))
            Text("هنوز متصل نیستید", fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.titleLarge)
            Text("بهترین سرور پس از دریافت و تست انتخاب می‌شود.",
                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
            Spacer(Modifier.height(16.dp))
            Button(onClick = onConnect, enabled = !isConnecting,
                modifier = Modifier.fillMaxWidth()) {
                if (isConnecting) CircularProgressIndicator(
                    modifier = Modifier.size(16.dp), strokeWidth = 2.dp
                )
                Text("اتصال هوشمند", modifier = Modifier.padding(start = 6.dp))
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
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp),
        verticalAlignment = Alignment.Top) {
        Surface(shape = CircleShape, color = color.copy(alpha = 0.13f)) {
            Spacer(Modifier.padding(5.dp).background(color, CircleShape))
        }
        Column(Modifier.weight(1f).padding(start = 10.dp)) {
            Text(event.message, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            event.detail?.let {
                Text(it, fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Text(event.time, fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
}

private fun now(): String =
    LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss"))
