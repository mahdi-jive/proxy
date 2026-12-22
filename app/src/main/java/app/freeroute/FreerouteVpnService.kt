package app.freeroute

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.OsConstants
import android.util.Log
import io.nekohasekai.libbox.AutoRedirectHandlerRef
import io.nekohasekai.libbox.AutoRedirectSession
import io.nekohasekai.libbox.BridgeOptions
import io.nekohasekai.libbox.BridgeSession
import io.nekohasekai.libbox.CommandServer
import io.nekohasekai.libbox.CommandServerHandler
import io.nekohasekai.libbox.ConnectionOwner
import io.nekohasekai.libbox.DNSModeDisabled
import io.nekohasekai.libbox.InterfaceTypeOther
import io.nekohasekai.libbox.InterfaceUpdateListenerRef
import io.nekohasekai.libbox.LocalDNSTransport
import io.nekohasekai.libbox.NeighborUpdateListenerRef
import io.nekohasekai.libbox.NetworkInterface
import io.nekohasekai.libbox.Notification as LibboxNotification
import io.nekohasekai.libbox.OverrideOptions
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.PlatformUser
import io.nekohasekai.libbox.SetupOptions
import io.nekohasekai.libbox.ShellSession
import io.nekohasekai.libbox.SystemProxyStatus
import io.nekohasekai.libbox.TunOptions
import io.nekohasekai.libbox.WIFIState
import io.nekohasekai.libbox.newCommandServer
import io.nekohasekai.libbox.setup
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Owns Android's VPN TUN and the sing-box command server.
 *
 * Unsupported optional platform integrations are deliberately disabled. The
 * core VPN path (socket protection, TUN establishment and lifecycle) is real.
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
            val base = filesDir
            val working = getExternalFilesDir(null) ?: filesDir
            working.mkdirs()
            cacheDir.mkdirs()
            if (!setupCompleted) synchronized(setupLock) {
                if (!setupCompleted) {
                    setup(
                SetupOptions(
                    basePath = base.absolutePath,
                    workingPath = working.absolutePath,
                    tempPath = cacheDir.absolutePath,
                    fixAndroidStack = false,
                    commandServerListenPort = 0,
                    commandServerSecret = "",
                    logMaxLines = 1000,
                    debug = BuildConfig.DEBUG,
                    crashReportSource = "FreeRoute",
                    appVersion = BuildConfig.VERSION_CODE.toString(),
                    appMarketingVersion = BuildConfig.VERSION_NAME,
                    oomKillerEnabled = false,
                    oomKillerDisabled = true,
                    oomMemoryLimit = 0,
                    powerReportEnabled = false,
                    platformMetadata = "{\"app\":\"FreeRoute\",\"platform\":\"Android\"}"
                )
                    )
                    setupCompleted = true
                }
            }

            val server = newCommandServer(this, this)
            commandServer = server
            server.start()
            publishEvent("CONNECTING", "در حال ایجاد تونل امن اندروید")
            server.startOrReloadService(config, OverrideOptions(false, emptyList(), emptyList()))
            publishEvent("CONNECTED", "موتور VPN فعال شد؛ ترافیک از تونل عبور می‌کند")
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
                    runCatching { server.goClose() }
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
        runCatching { commandServer?.goClose() }
        runCatching { commandServer?.close() }
        runCatching { tunDescriptor?.close() }
        serviceScope.cancel()
        super.onDestroy()
    }

    // PlatformInterface: these are the methods required for a normal Android TUN client.
    override fun localDNSTransport(): LocalDNSTransport? = null
    override fun usePlatformAutoDetectInterfaceControl(): Boolean = true

    override fun autoDetectInterfaceControl(fd: Int) {
        check(protect(fd)) { "Android failed to protect sing-box socket from VPN routing" }
    }

    override fun openTun(options: TunOptions): Int {
        check(VpnService.prepare(this) == null) { "Android VPN permission is not granted" }
        val builder = Builder().setSession("FreeRoute").setMtu(options.mtu)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setMetered(false)

        options.inet4Address.forEach { builder.addAddress(it.address, it.prefix) }
        options.inet6Address.forEach { builder.addAddress(it.address, it.prefix) }

        if (options.autoRoute) {
            if (options.dnsMode != DNSModeDisabled) options.dnsServerAddress.forEach { builder.addDnsServer(it) }
            builder.addRoute("0.0.0.0", 0)
            builder.addRoute("::", 0)
            options.includePackage.forEach { packageName ->
                runCatching { builder.addAllowedApplication(packageName) }
                    .onFailure { Log.w(TAG, "Could not allow package $packageName", it) }
            }
            options.excludePackage.forEach { packageName ->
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
    ): ConnectionOwner = ConnectionOwner(-1, "", "", emptyList(), emptyList())

    override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListenerRef?) {}
    override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListenerRef?) { listener?.close() }
    override fun getInterfaces(): List<NetworkInterface> =
        runCatching {
            java.net.NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .map { network ->
                    NetworkInterface(
                        index = network.index,
                        mtu = runCatching { network.mtu }.getOrDefault(0),
                        name = network.name,
                        addresses = network.interfaceAddresses.mapNotNull { item ->
                            item.address?.hostAddress?.substringBefore('%')?.let { "$it/${item.networkPrefixLength}" }
                        },
                        flags = OsConstants.IFF_UP or OsConstants.IFF_RUNNING,
                        type = InterfaceTypeOther,
                        dnsServer = emptyList(),
                        dnsSearchDomain = emptyList(),
                        gateway = emptyList(),
                        metered = false
                    )
                }
        }.getOrDefault(emptyList())
    override fun underNetworkExtension(): Boolean = false
    override fun underAppStore(): Boolean = false
    override fun includeAllNetworks(): Boolean = false
    override fun readWIFIState(): WIFIState = WIFIState("", "")
    override fun clearDNSCache() {}
    override fun sendNotification(notification: LibboxNotification) {}
    override fun cancelNotification(identifier: String, typeID: Int) {}
    override fun startNeighborMonitor(listener: NeighborUpdateListenerRef?) {}
    override fun closeNeighborMonitor(listener: NeighborUpdateListenerRef?) { listener?.close() }
    override fun registerMyInterface(name: String) {}
    override fun usePlatformShell(): Boolean = false
    override fun checkPlatformShell() { error("Platform shell is not available") }
    override fun openShellSession(user: PlatformUser, command: String, environ: List<String>, term: String, rows: Int, cols: Int): ShellSession {
        error("Platform shell is not available")
    }
    override fun lookupUser(username: String): PlatformUser { error("Platform user lookup is not available") }
    override fun lookupSFTPServer(): String { error("SFTP is not available") }
    override fun readSystemSSHHostKey(): String { error("SSH host key is not available") }
    override fun tailscaleHostname(): String = "FreeRoute"
    override fun usePlatformBridge(): Boolean = false
    override fun createBridge(options: BridgeOptions): BridgeSession { error("Platform bridge is not available") }
    override fun usePlatformAutoRedirect(): Boolean = false
    override fun createAutoRedirect(options: ByteArray, handler: AutoRedirectHandlerRef?): AutoRedirectSession {
        error("Platform auto-redirect is not available")
    }

    // CommandServerHandler
    override fun serviceStop() {
        publishEvent("DISCONNECTED", "موتور VPN سرویس را متوقف کرد")
        stopTunnel()
    }

    override fun serviceReload() {
        val config = activeConfig ?: return
        serviceScope.launch {
            runCatching {
                commandServer?.startOrReloadService(config, OverrideOptions(false, emptyList(), emptyList()))
            }.onFailure {
                publishEvent("ERROR", it.message ?: "بارگذاری مجدد ناموفق بود")
            }
        }
    }

    override fun getSystemProxyStatus(): SystemProxyStatus = SystemProxyStatus(false, false)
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
}
