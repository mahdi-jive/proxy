package app.freeroute

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.net.IpPrefix
import android.net.ProxyInfo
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
import java.net.InetAddress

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
            publishEvent("CONNECTING", "در حال آماده‌سازی موتور sing-box")
            val working = getExternalFilesDir(null) ?: filesDir
            working.mkdirs()
            cacheDir.mkdirs()

            if (!setupCompleted) synchronized(setupLock) {
                if (!setupCompleted) {
                    val options = SetupOptions().apply {
                        basePath = filesDir.absolutePath
                        workingPath = working.absolutePath
                        tempPath = cacheDir.absolutePath
                        fixAndroidStack = false
                        commandServerListenPort = 0
                        commandServerSecret = ""
                        logMaxLines = 1000
                        debug = BuildConfig.DEBUG
                        crashReportSource = "FreeRoute"
                        appVersion = BuildConfig.VERSION_CODE.toString()
                        appMarketingVersion = BuildConfig.VERSION_NAME
                        oomKillerEnabled = false
                        oomKillerDisabled = true
                        oomMemoryLimit = 0L
                        powerReportEnabled = false
                        platformMetadata = "{\"app\":\"FreeRoute\",\"platform\":\"Android\"}"
                    }
                    Libbox.setup(options)
                    setupCompleted = true
                }
            }

            val server = Libbox.newCommandServer(this, this)
            commandServer = server
            server.start()
            publishEvent("CONNECTING", "در حال ایجاد تونل امن اندروید")
            server.startOrReloadService(config, OverrideOptions().apply {
                autoRedirect = false
                includePackage = StringListIterator(emptyList())
                excludePackage = StringListIterator(emptyList())
            })
            publishEvent("CONNECTED", "موتور VPN فعال شد؛ تونل اندروید برقرار است")
            updateNotification("VPN فعال است")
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
        val builder = Builder().setSession("FreeRoute").setMtu(options.mtu)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setMetered(false)

        val ipv4Addresses = options.inet4Address.toList()
        val ipv6Addresses = options.inet6Address.toList()
        ipv4Addresses.forEach { builder.addAddress(it.address, it.prefix.toInt()) }
        ipv6Addresses.forEach { builder.addAddress(it.address, it.prefix.toInt()) }

        if (options.autoRoute) {
            if (options.dnsMode.value != Libbox.DNSModeDisabled) {
                options.dnsServerAddress.toList().forEach { builder.addDnsServer(it) }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val routes4 = options.inet4RouteAddress.toList()
                if (routes4.isNotEmpty()) routes4.forEach {
                    builder.addRoute(IpPrefix(InetAddress.getByName(it.address), it.prefix.toInt()))
                } else if (ipv4Addresses.isNotEmpty()) builder.addRoute("0.0.0.0", 0)

                val routes6 = options.inet6RouteAddress.toList()
                if (routes6.isNotEmpty()) routes6.forEach {
                    builder.addRoute(IpPrefix(InetAddress.getByName(it.address), it.prefix.toInt()))
                } else if (ipv6Addresses.isNotEmpty()) builder.addRoute("::", 0)

                options.inet4RouteExcludeAddress.toList().forEach {
                    builder.excludeRoute(IpPrefix(InetAddress.getByName(it.address), it.prefix.toInt()))
                }
                options.inet6RouteExcludeAddress.toList().forEach {
                    builder.excludeRoute(IpPrefix(InetAddress.getByName(it.address), it.prefix.toInt()))
                }
            } else {
                options.inet4RouteRange.toList().forEach { builder.addRoute(it.address, it.prefix.toInt()) }
                options.inet6RouteRange.toList().forEach { builder.addRoute(it.address, it.prefix.toInt()) }
            }

            options.includePackage.toList().forEach { packageName ->
                runCatching { builder.addAllowedApplication(packageName) }
                    .onFailure { Log.w(TAG, "Could not allow package $packageName", it) }
            }
            options.excludePackage.toList().forEach { packageName ->
                runCatching { builder.addDisallowedApplication(packageName) }
                    .onFailure { Log.w(TAG, "Could not exclude package $packageName", it) }
            }
        }

        if (options.isHTTPProxyEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setHttpProxy(
                ProxyInfo.buildDirectProxy(
                    options.httpProxyServer,
                    options.httpProxyServerPort,
                    options.httpProxyBypassDomain.toList()
                )
            )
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
        userId = -1
        userName = ""
        processPath = ""
        setAndroidPackageNames(StringListIterator(emptyList()))
    }

    override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {}
    override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {}
    override fun getInterfaces(): NetworkInterfaceIterator {
        val interfaces = runCatching {
            java.net.NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .map { network ->
                    NetworkInterface().apply {
                        index = network.index
                        mtu = runCatching { network.mtu }.getOrDefault(0)
                        name = network.name
                        addresses = StringListIterator(network.interfaceAddresses.mapNotNull { item ->
                            item.address?.hostAddress?.substringBefore('%')?.let { "$it/${item.networkPrefixLength}" }
                        })
                        flags = OsConstants.IFF_UP or OsConstants.IFF_RUNNING
                        type = Libbox.InterfaceTypeOther
                        dnsServer = StringListIterator(emptyList())
                        gateway = StringListIterator(emptyList())
                        metered = false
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
        stopTunnel()
    }

    override fun serviceReload() {
        val config = activeConfig ?: return
        serviceScope.launch {
            runCatching {
                commandServer?.startOrReloadService(config, OverrideOptions().apply {
                    autoRedirect = false
                    includePackage = StringListIterator(emptyList())
                    excludePackage = StringListIterator(emptyList())
                })
            }.onFailure {
                publishEvent("ERROR", it.message ?: "بارگذاری مجدد ناموفق بود")
            }
        }
    }

    override fun getSystemProxyStatus(): SystemProxyStatus = SystemProxyStatus().apply {
        available = false
        enabled = false
    }
    override fun setSystemProxyEnabled(enabled: Boolean) {}
    override fun triggerNativeCrash() {}
    override fun writeDebugMessage(message: String) { Log.d(TAG, message) }
    override fun connectSSHAgent(): Int = -1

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
