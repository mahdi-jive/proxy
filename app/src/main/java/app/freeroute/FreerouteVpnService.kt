package app.freeroute

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.net.IpPrefix
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.OsConstants
import android.util.Log
import io.nekohasekai.libbox.BridgeOptions
import io.nekohasekai.libbox.BridgeSession
import io.nekohasekai.libbox.CommandServer
import io.nekohasekai.libbox.CommandServerHandler
import io.nekohasekai.libbox.ConnectionOwner
import io.nekohasekai.libbox.InterfaceUpdateListener
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.LocalDNSTransport
import io.nekohasekai.libbox.NeighborUpdateListener
import io.nekohasekai.libbox.NetworkInterface
import io.nekohasekai.libbox.NetworkInterfaceIterator
import io.nekohasekai.libbox.Notification as LibboxNotification
import io.nekohasekai.libbox.OverrideOptions
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.PlatformUser
import io.nekohasekai.libbox.RoutePrefix
import io.nekohasekai.libbox.RoutePrefixIterator
import io.nekohasekai.libbox.SetupOptions
import io.nekohasekai.libbox.ShellSession
import io.nekohasekai.libbox.StringIterator
import io.nekohasekai.libbox.SystemProxyStatus
import io.nekohasekai.libbox.TunOptions
import io.nekohasekai.libbox.WIFIState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject

/**
 * Android VpnService adapter for the sing-box 1.14.10 gomobile API.
 * Optional root/shell/bridge integrations are intentionally disabled.
 */
class FreerouteVpnService : VpnService(), PlatformInterface, CommandServerHandler {
    companion object {
        const val ACTION_CONNECT = "app.freeroute.action.CONNECT"
        const val ACTION_DISCONNECT = "app.freeroute.action.DISCONNECT"
        const val ACTION_EVENT = "app.freeroute.action.EVENT"
        const val EXTRA_CONFIG = "config"
        const val EXTRA_MESSAGE = "message"
        const val EXTRA_STATE = "state"

        private const val CHANNEL_ID = "freeroute-vpn"
        private const val NOTIFICATION_ID = 7001
        private const val TAG = "FreeRouteVpn"
        private val setupLock = Any()
        @Volatile private var setupCompleted = false

        fun sendConnect(context: android.content.Context, config: String) {
            val intent = Intent(context, FreerouteVpnService::class.java)
                .setAction(ACTION_CONNECT)
                .putExtra(EXTRA_CONFIG, config)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
            else context.startService(intent)
        }

        fun sendDisconnect(context: android.content.Context) {
            context.startService(Intent(context, FreerouteVpnService::class.java).setAction(ACTION_DISCONNECT))
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var commandServer: CommandServer? = null
    private var tunDescriptor: ParcelFileDescriptor? = null
    private var activeConfig: String? = null
    private var directExitIp: String? = null
    private val interfaceCallbacks = ConcurrentHashMap<InterfaceUpdateListener, ConnectivityManager.NetworkCallback>()
    @Volatile private var stopping = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DISCONNECT -> {
                stopTunnel()
                return START_NOT_STICKY
            }
            ACTION_CONNECT -> {
                val config = intent.getStringExtra(EXTRA_CONFIG)
                if (config.isNullOrBlank()) {
                    publishEvent("ERROR", "کانفیگ خالی است")
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                activeConfig = config
                startForeground(NOTIFICATION_ID, buildNotification("در حال راه‌اندازی VPN"))
                serviceScope.launch { startTunnel(config, startId) }
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun startTunnel(config: String, startId: Int) {
        try {
            publishEvent("CONNECTING", "در حال بررسی مسیر اینترنت پیش از اتصال")
            directExitIp = runCatching { readEgressInfo()?.clientIp }.getOrNull()
            publishEvent("CONNECTING", "در حال آماده‌سازی موتور sing-box")
            val working = getExternalFilesDir(null) ?: filesDir
            working.mkdirs()
            cacheDir.mkdirs()

            if (!setupCompleted) synchronized(setupLock) {
                if (!setupCompleted) {
                    val options = SetupOptions().apply {
                        setBasePath(filesDir.absolutePath)
                        setWorkingPath(working.absolutePath)
                        setTempPath(cacheDir.absolutePath)
                        setFixAndroidStack(false)
                        setCommandServerListenPort(0)
                        setCommandServerSecret("")
                        setLogMaxLines(1000)
                        setDebug(BuildConfig.DEBUG)
                        setCrashReportSource("FreeRoute")
                        setAppVersion(BuildConfig.VERSION_CODE.toString())
                        setAppMarketingVersion(BuildConfig.VERSION_NAME)
                        setOomKillerEnabled(false)
                        setOomKillerDisabled(true)
                        setOomMemoryLimit(0L)
                        setPowerReportEnabled(false)
                        setPlatformMetadata("{\"app\":\"FreeRoute\",\"platform\":\"Android\"}")
                    }
                    Libbox.setup(options)
                    setupCompleted = true
                }
            }

            publishEvent("CONNECTING", "در حال اعتبارسنجی کانفیگ با sing-box")
            Libbox.checkConfig(config)

            val server = Libbox.newCommandServer(this, this)
            commandServer = server
            server.start()
            publishEvent("CONNECTING", "در حال ایجاد تونل امن اندروید")
            server.startOrReloadService(config, createOverrideOptions())
            publishEvent("CONNECTED", "موتور VPN فعال شد؛ در حال بررسی عبور واقعی ترافیک")
            updateNotification("VPN فعال است")
            serviceScope.launch {
                if (!runQualityTests()) {
                    publishEvent("TUNNEL_NO_INTERNET", "تونل برقرار شد اما اینترنت از داخل آن تأیید نشد")
                    stopTunnel()
                } else {
                    monitorTunnelHealth()
                }
            }
        } catch (error: Throwable) {
            Log.e(TAG, "Failed to start VPN", error)
            publishEvent("ERROR", error.message ?: "خطا در راه‌اندازی VPN")
            stopTunnel()
            stopSelf(startId)
        }
    }

    private fun stopTunnel() {
        if (stopping) return
        stopping = true
        serviceScope.launch {
            try {
                commandServer?.let { server ->
                    runCatching { server.closeService() }
                    runCatching { server.close() }
                }
            } finally {
                commandServer = null
                runCatching { tunDescriptor?.close() }
                tunDescriptor = null
                activeConfig = null
                directExitIp = null
                stopping = false
                publishEvent("DISCONNECTED", "VPN قطع شد")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    override fun onRevoke() {
        publishEvent("DISCONNECTED", "مجوز VPN از تنظیمات اندروید لغو شد")
        stopTunnel()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopping = true
        interfaceCallbacks.keys.toList().forEach { closeDefaultInterfaceMonitor(it) }
        runCatching { commandServer?.closeService() }
        runCatching { commandServer?.close() }
        runCatching { tunDescriptor?.close() }
        serviceScope.cancel()
        super.onDestroy()
    }

    // PlatformInterface
    override fun localDNSTransport(): LocalDNSTransport? = null
    override fun usePlatformAutoDetectInterfaceControl(): Boolean = true

    override fun autoDetectInterfaceControl(fd: Int) {
        check(protect(fd)) { "Android failed to protect sing-box socket from VPN routing" }
    }

    override fun openTun(options: TunOptions): Int {
        check(VpnService.prepare(this) == null) { "Android VPN permission is not granted" }
        val builder = Builder().setSession("FreeRoute").setMtu(options.getMTU())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered)
        }

        val ipv4Addresses = options.getInet4Address().toList()
        val ipv6Addresses = options.getInet6Address().toList()
        ipv4Addresses.forEach { builder.addAddress(it.address(), it.prefix().toInt()) }
        ipv6Addresses.forEach { builder.addAddress(it.address(), it.prefix().toInt()) }

        if (options.getAutoRoute()) {
            if (options.getDNSMode().value != Libbox.DNSModeDisabled) {
                options.getDNSServerAddress().toList().forEach { builder.addDnsServer(it) }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val routes4 = options.getInet4RouteAddress().toList()
                if (routes4.isNotEmpty()) routes4.forEach {
                    builder.addRoute(IpPrefix(InetAddress.getByName(it.address()), it.prefix().toInt()))
                } else if (ipv4Addresses.isNotEmpty()) builder.addRoute("0.0.0.0", 0)

                val routes6 = options.getInet6RouteAddress().toList()
                if (routes6.isNotEmpty()) routes6.forEach {
                    builder.addRoute(IpPrefix(InetAddress.getByName(it.address()), it.prefix().toInt()))
                } else if (ipv6Addresses.isNotEmpty()) builder.addRoute("::", 0)

                options.getInet4RouteExcludeAddress().toList().forEach {
                    builder.excludeRoute(IpPrefix(InetAddress.getByName(it.address()), it.prefix().toInt()))
                }
                options.getInet6RouteExcludeAddress().toList().forEach {
                    builder.excludeRoute(IpPrefix(InetAddress.getByName(it.address()), it.prefix().toInt()))
                }
            } else {
                options.getInet4RouteRange().toList().forEach { builder.addRoute(it.address(), it.prefix().toInt()) }
                options.getInet6RouteRange().toList().forEach { builder.addRoute(it.address(), it.prefix().toInt()) }
            }

            options.getIncludePackage().toList().forEach { packageName ->
                runCatching { builder.addAllowedApplication(packageName) }
                    .onFailure { Log.w(TAG, "Could not allow package $packageName", it) }
            }
            options.getExcludePackage().toList().forEach { packageName ->
                runCatching { builder.addDisallowedApplication(packageName) }
                    .onFailure { Log.w(TAG, "Could not exclude package $packageName", it) }
            }
        }

        val descriptor = builder.establish() ?: error("Android did not establish the VPN interface")
        tunDescriptor?.close()
        tunDescriptor = descriptor
        return descriptor.fd
    }

    override fun findConnectionOwner(
        ipProtocol: Int,
        sourceAddress: String,
        sourcePort: Int,
        destinationAddress: String,
        destinationPort: Int
    ): ConnectionOwner = ConnectionOwner().apply {
        setUserId(-1)
        setUserName("")
        setProcessPath("")
        setAndroidPackageNames(StringListIterator(emptyList()))
    }

    override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
        val manager = getSystemService(ConnectivityManager::class.java)
        closeDefaultInterfaceMonitor(listener)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                updateDefaultInterface(manager, listener, network)
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                updateDefaultInterface(manager, listener, network)
            }

            override fun onLost(network: Network) {
                listener.updateDefaultInterface("", 0, true, false)
                listener.updateNetworkPath("none")
                runCatching { commandServer?.resetNetwork() }
            }
        }
        interfaceCallbacks[listener] = callback
        runCatching {
            manager.registerDefaultNetworkCallback(callback)
            manager.activeNetwork?.let { updateDefaultInterface(manager, listener, it) }
        }.onFailure {
            Log.w(TAG, "Could not monitor default network", it)
        }
    }

    override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
        val callback = interfaceCallbacks.remove(listener) ?: return
        runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(callback) }
    }

    private fun updateDefaultInterface(
        manager: ConnectivityManager,
        listener: InterfaceUpdateListener,
        network: Network
    ) {
        val interfaceName = manager.getLinkProperties(network)?.interfaceName.orEmpty()
        val interfaceIndex = runCatching {
            java.net.NetworkInterface.getByName(interfaceName)?.index ?: 0
        }.getOrDefault(0)
        val capabilities = manager.getNetworkCapabilities(network)
        val metered = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) != true
        val path = when {
            capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> "wifi"
            capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> "cellular"
            capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true -> "ethernet"
            else -> "other"
        }
        listener.updateDefaultInterface(interfaceName, interfaceIndex, metered, false)
        listener.updateNetworkPath(path)
        runCatching { commandServer?.resetNetwork() }
    }
    override fun getInterfaces(): NetworkInterfaceIterator {
        val interfaces = runCatching {
            java.net.NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback && !it.name.startsWith("tun", ignoreCase = true) }
                .map { network ->
                    NetworkInterface().apply {
                        setIndex(network.index)
                        setMTU(runCatching { network.mtu }.getOrDefault(0))
                        setName(network.name)
                        setAddresses(StringListIterator(network.interfaceAddresses.mapNotNull { item ->
                            item.address?.hostAddress?.substringBefore('%')?.let { "$it/${item.networkPrefixLength}" }
                        }))
                        setFlags(OsConstants.IFF_UP or OsConstants.IFF_RUNNING)
                        setType(Libbox.InterfaceTypeOther)
                        setDNSServer(StringListIterator(emptyList()))
                        setGateway(StringListIterator(emptyList()))
                        setMetered(getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered)
                    }
                }
        }.getOrDefault(emptyList())
        return NetworkInterfacesIterator(interfaces)
    }

    override fun underNetworkExtension(): Boolean = false
    override fun underAppStore(): Boolean = false
    override fun includeAllNetworks(): Boolean = false
    override fun readWIFIState(): WIFIState = WIFIState("", "")
    override fun clearDNSCache() {}
    override fun sendNotification(notification: LibboxNotification) {}
    override fun cancelNotification(identifier: String, typeID: Int) {}
    override fun startNeighborMonitor(listener: NeighborUpdateListener) {}
    override fun closeNeighborMonitor(listener: NeighborUpdateListener) {}
    override fun registerMyInterface(name: String) {}
    override fun usePlatformShell(): Boolean = false
    override fun checkPlatformShell() { error("Platform shell is not available") }
    override fun openShellSession(user: PlatformUser, command: String, environ: StringIterator, term: String, rows: Int, cols: Int): ShellSession {
        error("Platform shell is not available")
    }
    override fun lookupUser(username: String): PlatformUser { error("Platform user lookup is not available") }
    override fun lookupSFTPServer(): String { error("SFTP is not available") }
    override fun readSystemSSHHostKey(): String { error("SSH host key is not available") }
    override fun tailscaleHostname(): String = "FreeRoute"
    override fun usePlatformBridge(): Boolean = false
    override fun createBridge(options: BridgeOptions): BridgeSession { error("Platform bridge is not available") }

    // CommandServerHandler
    override fun serviceStop() {
        publishEvent("DISCONNECTED", "موتور VPN سرویس را متوقف کرد")
        if (stopping) return
        stopping = true
        serviceScope.launch {
            try {
                runCatching { commandServer?.close() }
            } finally {
                commandServer = null
                runCatching { tunDescriptor?.close() }
                tunDescriptor = null
                activeConfig = null
                directExitIp = null
                stopping = false
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    override fun serviceReload() {
        val config = activeConfig ?: return
        serviceScope.launch {
            runCatching {
                commandServer?.startOrReloadService(config, createOverrideOptions())
            }.onFailure {
                publishEvent("ERROR", it.message ?: "بارگذاری مجدد ناموفق بود")
            }
        }
    }

    override fun getSystemProxyStatus(): SystemProxyStatus = SystemProxyStatus().apply {
        setAvailable(false)
        setEnabled(false)
    }
    override fun setSystemProxyEnabled(enabled: Boolean) {}
    override fun triggerNativeCrash() {}
    override fun writeDebugMessage(message: String) {
        // Do not mirror engine debug output: it may contain user configuration details.
    }
    override fun connectSSHAgent(): Int = -1

    private data class EgressInfo(val clientIp: String, val country: String?, val elapsedMs: Double)

    private fun readEgressInfo(): EgressInfo? {
        val endpoint = BuildConfig.API_BASE_URL.trimEnd('/') + "/api/v1/quality/ping"
        val connection = URL(endpoint).openConnection() as HttpURLConnection
        val started = System.nanoTime()
        connection.requestMethod = "GET"
        connection.connectTimeout = 5000
        connection.readTimeout = 5000
        connection.useCaches = false
        connection.setRequestProperty("Cache-Control", "no-cache")
        connection.setRequestProperty("Connection", "close")
        try {
            if (connection.responseCode !in 200..299) return null
            val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val json = JSONObject(body)
            val ip = json.optString("client_ip").takeIf { it.isNotBlank() && it != "null" } ?: return null
            val country = json.optString("country").takeIf { it.isNotBlank() && it != "null" }
            val elapsed = (System.nanoTime() - started) / 1_000_000.0
            return EgressInfo(ip, country, elapsed)
        } finally {
            connection.disconnect()
        }
    }

    /**
     * A successful HTTPS request made after the TUN interface is established verifies
     * usable egress through the VPN. The public IP comparison is diagnostic only:
     * some providers legitimately use the same egress address.
     */
    private suspend fun runQualityTests(): Boolean {
        publishEvent("INFO", "در حال تأیید اینترنت از داخل تونل VPN")
        val first = try {
            readEgressInfo()
        } catch (error: Throwable) {
            Log.w(TAG, "VPN egress verification failed", error)
            null
        }
        if (first == null) return false

        val baselineIp = directExitIp
        if (!baselineIp.isNullOrBlank() && baselineIp == first.clientIp) {
            publishEvent("WARNING", "درخواست اینترنت پاسخ داد، اما IP خروجی با قبل از اتصال یکسان است")
        }
        publishEvent(
            "INTERNET_VERIFIED",
            "اینترنت از داخل تونل تأیید شد${first.country?.let { "؛ کشور خروجی: $it" } ?: ""} · IP: ${first.clientIp}"
        )

        // Quality measurements are supplementary. A failed speed test must not
        // invalidate an otherwise verified VPN connection.
        try {
            publishEvent("PING", "در حال اندازه‌گیری تأخیر HTTPS")
            val pingSamples = mutableListOf(first.elapsedMs)
            repeat(2) {
                val sample = readEgressInfo() ?: error("پاسخ تست تأخیر دریافت نشد")
                pingSamples += sample.elapsedMs
            }
            val ping = pingSamples.sorted()[pingSamples.size / 2]
            publishEvent("PING", "تأخیر HTTPS: ${ping.toLong()} ms")

            publishEvent("DOWNLOAD", "در حال تست دانلود")
            val downloadBytes = 1_000_000
            val downloadConnection = URL(
                BuildConfig.API_BASE_URL.trimEnd('/') + "/api/v1/quality/down?bytes=$downloadBytes"
            ).openConnection() as HttpURLConnection
            val downloadStarted = System.nanoTime()
            downloadConnection.connectTimeout = 10_000
            downloadConnection.readTimeout = 20_000
            downloadConnection.useCaches = false
            downloadConnection.setRequestProperty("Connection", "close")
            val received = try {
                check(downloadConnection.responseCode in 200..299) { "دانلود تستی ناموفق بود" }
                downloadConnection.inputStream.use { input ->
                    val buffer = ByteArray(16 * 1024)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                    }
                    total
                }
            } finally {
                downloadConnection.disconnect()
            }
            check(received == downloadBytes.toLong()) { "حجم پاسخ دانلود ناقص بود" }
            val downloadSeconds = (System.nanoTime() - downloadStarted) / 1_000_000_000.0
            val downloadMbps = received * 8.0 / downloadSeconds / 1_000_000.0
            publishEvent("DOWNLOAD", "سرعت دانلود: ${"%.2f".format(java.util.Locale.US, downloadMbps)} Mbps")

            publishEvent("UPLOAD", "در حال تست آپلود")
            val uploadBytes = 250_000
            val payload = ByteArray(uploadBytes).also { java.security.SecureRandom().nextBytes(it) }
            val uploadConnection = URL(
                BuildConfig.API_BASE_URL.trimEnd('/') + "/api/v1/quality/up?bytes=$uploadBytes"
            ).openConnection() as HttpURLConnection
            val uploadStarted = System.nanoTime()
            uploadConnection.requestMethod = "POST"
            uploadConnection.doOutput = true
            uploadConnection.connectTimeout = 10_000
            uploadConnection.readTimeout = 20_000
            uploadConnection.setRequestProperty("Content-Type", "application/octet-stream")
            uploadConnection.setRequestProperty("Connection", "close")
            uploadConnection.setFixedLengthStreamingMode(uploadBytes)
            val uploadResponse = try {
                uploadConnection.outputStream.use { it.write(payload) }
                check(uploadConnection.responseCode in 200..299) { "آپلود تستی ناموفق بود" }
                uploadConnection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } finally {
                uploadConnection.disconnect()
            }
            val uploaded = JSONObject(uploadResponse).optInt("received_bytes", -1)
            check(uploaded == uploadBytes) { "سرور حجم آپلود را تأیید نکرد" }
            val uploadSeconds = (System.nanoTime() - uploadStarted) / 1_000_000_000.0
            val uploadMbps = uploaded * 8.0 / uploadSeconds / 1_000_000.0
            publishEvent("UPLOAD", "سرعت آپلود: ${"%.2f".format(java.util.Locale.US, uploadMbps)} Mbps")
            publishEvent("SUCCESS", "تست کیفیت اتصال کامل شد")
        } catch (error: Throwable) {
            Log.w(TAG, "Network quality test failed", error)
            publishEvent("WARNING", error.message ?: "تست کیفیت اتصال کامل نشد")
        }
        return true
    }

    /**
     * Re-check HTTPS egress periodically. Two consecutive failures avoid
     * reconnecting on a single transient timeout.
     */
    private suspend fun monitorTunnelHealth() {
        var consecutiveFailures = 0
        while (activeConfig != null && !stopping) {
            delay(15_000)
            if (activeConfig == null || stopping) return
            val healthy = runCatching { readEgressInfo() != null }.getOrDefault(false)
            if (healthy) {
                consecutiveFailures = 0
            } else {
                consecutiveFailures++
                publishEvent("WARNING", "بررسی دوره‌ای اینترنت ناموفق بود ($consecutiveFailures/2)")
                if (consecutiveFailures >= 2) {
                    publishEvent("TUNNEL_NO_INTERNET", "ارتباط اینترنت از داخل تونل قطع شده؛ تلاش برای سرور جایگزین")
                    stopTunnel()
                    return
                }
            }
        }
    }

    private fun createOverrideOptions() = OverrideOptions().apply {
        setAutoRedirect(false)
        setIncludePackage(StringListIterator(emptyList()))
        setExcludePackage(StringListIterator(emptyList()))
    }

    private fun publishEvent(state: String, message: String) {
        sendBroadcast(
            Intent(ACTION_EVENT)
                .setPackage(packageName)
                .putExtra(EXTRA_STATE, state)
                .putExtra(EXTRA_MESSAGE, message)
        )
    }

    private fun buildNotification(text: String): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "FreeRoute VPN", NotificationManager.IMPORTANCE_LOW)
            )
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentTitle("FreeRoute")
                .setContentText(text)
                .setOngoing(true)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentTitle("FreeRoute")
                .setContentText(text)
                .setOngoing(true)
                .build()
        }
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(text))
    }

    private class StringListIterator(private val values: List<String>) : StringIterator {
        private var index = 0
        override fun len(): Int = values.size
        override fun hasNext(): Boolean = index < values.size
        override fun next(): String = values[index++]
    }

    private class NetworkInterfacesIterator(private val values: List<NetworkInterface>) : NetworkInterfaceIterator {
        private var index = 0
        override fun hasNext(): Boolean = index < values.size
        override fun next(): NetworkInterface = values[index++]
    }
}

private fun RoutePrefixIterator.toList(): List<RoutePrefix> = buildList {
    while (hasNext()) add(next())
}

private fun StringIterator.toList(): List<String> = buildList {
    while (hasNext()) add(next())
}
