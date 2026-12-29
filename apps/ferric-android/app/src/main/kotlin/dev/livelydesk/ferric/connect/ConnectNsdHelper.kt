package dev.livelydesk.ferric.connect

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.net.Inet4Address
import java.util.ArrayDeque
import java.util.Collections
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import uniffi.ferric_mobile_ffi.FfiDeviceKind

private const val FERRIC_NSD_TYPE = "_ferric-connect._udp."

/**
 * Android NSD (mDNS) advertiser & discoverer for Zero-Pairing Ferric Connect.
 * Acquires a bounded [WifiManager.MulticastLock] only during the initial 10-second discovery burst
 * or while the user has the Connect sheet open, tracks API 34+ callbacks cleanly, serializes
 * API 28-33 resolves, prefers IPv4 addresses, and pauses discovery when backgrounded.
 */
class ConnectNsdHelper(
    private val context: Context,
    private val onPeerResolved: (
        deviceId: String,
        deviceName: String,
        deviceKind: FfiDeviceKind,
        ip: String,
        tcpPort: Int,
        roomTagsHex: String,
    ) -> Unit,
) {
    private val nsdManager: NsdManager? =
        context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val wifiManager: WifiManager? =
        context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val workerPool = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "ferric-nsd-callback").apply { isDaemon = true }
    }
    private val acceptingCallbacks = AtomicBoolean(true)
    private val callbackExecutor = Executor { runnable ->
        if (!acceptingCallbacks.get()) return@Executor
        try {
            workerPool.execute(runnable)
        } catch (_: RejectedExecutionException) {
            // Safe ignore if Android ConnectivityThread delivers late unregister callbacks.
        }
    }

    private val activeInfoCallbacks = Collections.synchronizedMap(LinkedHashMap<String, Any>())
    private val legacyResolveQueue = ArrayDeque<NsdServiceInfo>()
    private var legacyResolving = false

    private var multicastLock: WifiManager.MulticastLock? = null
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private var lastRegisteredKey: String? = null
    private var localDeviceId: String = ""
    private data class RegistrationParams(
        val deviceId: String,
        val deviceName: String,
        val tcpPort: Int,
        val roomTagsHex: String,
    )

    @Volatile
    private var isDiscoveryRunning = false
    private var lastRegistrationParams: RegistrationParams? = null
    private var boostPinned = false
    private var isForeground = true

    private val releaseBurstRunnable = Runnable {
        if (!boostPinned) {
            releaseMulticastLock()
        }
    }

    @Synchronized
    fun syncRegistration(
        deviceId: String,
        deviceName: String,
        tcpPort: Int,
        roomTagsHex: String,
    ) {
        acceptingCallbacks.set(true)
        val mgr = nsdManager ?: return
        if (tcpPort < 1024 || deviceId.isBlank()) return
        localDeviceId = deviceId
        val params = RegistrationParams(deviceId, deviceName, tcpPort, roomTagsHex)
        lastRegistrationParams = params
        val key = "$deviceId|$deviceName|$tcpPort|$roomTagsHex"
        if (key == lastRegisteredKey && registrationListener != null) {
            if (isForeground) ensureDiscoveryStarted()
            return
        }
        lastRegisteredKey = key
        unregisterServiceLocked(mgr)

        val info = NsdServiceInfo().apply {
            serviceName = "Ferric-${deviceId.takeLast(8)}"
            serviceType = FERRIC_NSD_TYPE
            port = tcpPort
            setAttribute("id", deviceId.take(64))
            setAttribute("name", deviceName.take(48))
            setAttribute("kind", "phone")
            setAttribute("tags", roomTagsHex.take(72))
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {}
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                synchronized(this@ConnectNsdHelper) {
                    if (registrationListener === this) {
                        registrationListener = null
                        lastRegisteredKey = null
                    }
                }
            }
            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {}
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
        }
        registrationListener = listener
        runCatching {
            mgr.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        }.onFailure {
            registrationListener = null
            lastRegisteredKey = null
        }
        if (isForeground) {
            ensureDiscoveryStarted()
            triggerInitialBurstLock()
        }
    }

    @Synchronized
    fun setAppForeground(foreground: Boolean) {
        isForeground = foreground
        val mgr = nsdManager ?: return
        if (foreground) {
            acceptingCallbacks.set(true)
            val pendingParams = lastRegistrationParams
            if (lastRegisteredKey == null && pendingParams != null) {
                syncRegistration(
                    pendingParams.deviceId,
                    pendingParams.deviceName,
                    pendingParams.tcpPort,
                    pendingParams.roomTagsHex,
                )
            } else if (lastRegisteredKey != null) {
                ensureDiscoveryStarted()
            }
        } else {
            stopDiscoveryLocked(mgr)
            if (!boostPinned) {
                mainHandler.removeCallbacks(releaseBurstRunnable)
                releaseMulticastLock()
            }
        }
    }

    @Synchronized
    fun restartDiscoveryOnNetworkChange() {
        val mgr = nsdManager ?: return
        val params = lastRegistrationParams ?: return
        acceptingCallbacks.set(true)
        if (lastRegisteredKey == null || registrationListener == null) {
            syncRegistration(params.deviceId, params.deviceName, params.tcpPort, params.roomTagsHex)
            return
        }
        if (isForeground) {
            stopDiscoveryLocked(mgr)
            ensureDiscoveryStarted()
        }
    }

    @Synchronized
    fun setSheetDiscoveryBoost(open: Boolean) {
        boostPinned = open
        if (open) {
            acquireMulticastLock()
            ensureDiscoveryStarted()
        } else {
            mainHandler.removeCallbacks(releaseBurstRunnable)
            releaseMulticastLock()
        }
    }

    @Synchronized
    fun shutdown() {
        acceptingCallbacks.set(false)
        mainHandler.removeCallbacks(releaseBurstRunnable)
        boostPinned = false
        val mgr = nsdManager
        if (mgr != null) {
            unregisterServiceLocked(mgr)
            stopDiscoveryLocked(mgr)
        }
        legacyResolveQueue.clear()
        legacyResolving = false
        lastRegisteredKey = null
        lastRegistrationParams = null
        releaseMulticastLock()
    }

    private fun stopDiscoveryLocked(mgr: NsdManager) {
        discoveryListener?.let { listener ->
            runCatching { mgr.stopServiceDiscovery(listener) }
        }
        discoveryListener = null
        isDiscoveryRunning = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val snapshot = synchronized(activeInfoCallbacks) {
                val copy = activeInfoCallbacks.values.toList()
                activeInfoCallbacks.clear()
                copy
            }
            if (snapshot.isNotEmpty()) {
                NsdApi34Bridge.unregisterCallbacks(mgr, snapshot)
            }
        }
    }

    private fun ensureDiscoveryStarted() {
        val mgr = nsdManager ?: return
        if (isDiscoveryRunning || discoveryListener != null) return
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {
                synchronized(this@ConnectNsdHelper) {
                    if (discoveryListener === this) {
                        isDiscoveryRunning = true
                    }
                }
            }

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (!serviceInfo.serviceType.contains("_ferric-connect")) return
                resolvePeerService(mgr, serviceInfo)
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {}

            override fun onDiscoveryStopped(serviceType: String) {
                synchronized(this@ConnectNsdHelper) {
                    if (discoveryListener === this) {
                        isDiscoveryRunning = false
                        discoveryListener = null
                    }
                }
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                // Never call stopServiceDiscovery when start failed; Android throws IllegalArgumentException.
                synchronized(this@ConnectNsdHelper) {
                    if (discoveryListener === this) {
                        isDiscoveryRunning = false
                        discoveryListener = null
                    }
                }
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                synchronized(this@ConnectNsdHelper) {
                    if (discoveryListener === this) {
                        isDiscoveryRunning = false
                        discoveryListener = null
                    }
                }
            }
        }
        discoveryListener = listener
        runCatching {
            mgr.discoverServices(FERRIC_NSD_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        }.onFailure {
            isDiscoveryRunning = false
            discoveryListener = null
        }
    }

    private fun resolvePeerService(mgr: NsdManager, serviceInfo: NsdServiceInfo) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            NsdApi34Bridge.registerResolveCallback(
                mgr = mgr,
                serviceInfo = serviceInfo,
                executor = callbackExecutor,
                activeCallbacks = activeInfoCallbacks,
                onResolved = ::emitResolved,
            )
        } else {
            synchronized(this) {
                if (legacyResolveQueue.size < 16) {
                    legacyResolveQueue.addLast(serviceInfo)
                }
                if (!legacyResolving) {
                    drainNextLegacyResolveLocked(mgr)
                }
            }
        }
    }

    private fun drainNextLegacyResolveLocked(mgr: NsdManager) {
        val next = legacyResolveQueue.pollFirst()
        if (next == null) {
            legacyResolving = false
            return
        }
        legacyResolving = true
        @Suppress("DEPRECATION")
        runCatching {
            mgr.resolveService(
                next,
                object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                        synchronized(this@ConnectNsdHelper) {
                            drainNextLegacyResolveLocked(mgr)
                        }
                    }

                    override fun onServiceResolved(resolved: NsdServiceInfo) {
                        emitResolved(resolved)
                        synchronized(this@ConnectNsdHelper) {
                            drainNextLegacyResolveLocked(mgr)
                        }
                    }
                },
            )
        }.onFailure {
            drainNextLegacyResolveLocked(mgr)
        }
    }

    private fun emitResolved(resolved: NsdServiceInfo) {
        val attrs = resolved.attributes
        val id = attrs["id"]?.decodeToString()?.trim().orEmpty()
        if (id.isBlank() || id == localDeviceId) return
        val name = attrs["name"]?.decodeToString()?.trim().orEmpty()
            .ifBlank { resolved.serviceName }
        val kindStr = attrs["kind"]?.decodeToString()?.trim().orEmpty()
        val kind = if (kindStr.equals("phone", ignoreCase = true)) {
            FfiDeviceKind.PHONE
        } else {
            FfiDeviceKind.DESKTOP
        }
        val tagsHex = attrs["tags"]?.decodeToString()?.trim().orEmpty()
        val port = resolved.port
        val hostAddr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            NsdApi34Bridge.pickHostAddress(resolved)
        } else {
            @Suppress("DEPRECATION")
            resolved.host?.hostAddress
        } ?: return
        if (port >= 1024) {
            onPeerResolved(id, name, kind, hostAddr, port, tagsHex)
        }
    }

    private fun unregisterServiceLocked(mgr: NsdManager) {
        registrationListener?.let { listener ->
            runCatching { mgr.unregisterService(listener) }
        }
        registrationListener = null
    }

    private fun triggerInitialBurstLock() {
        acquireMulticastLock()
        mainHandler.removeCallbacks(releaseBurstRunnable)
        mainHandler.postDelayed(releaseBurstRunnable, 10_000L)
    }

    private fun acquireMulticastLock() {
        val wm = wifiManager ?: return
        runCatching {
            val lock = multicastLock ?: wm.createMulticastLock("ferric-connect-nsd").apply {
                setReferenceCounted(false)
                multicastLock = this
            }
            if (!lock.isHeld) {
                lock.acquire()
            }
        }
    }

    private fun releaseMulticastLock() {
        runCatching {
            multicastLock?.let { lock ->
                if (lock.isHeld) lock.release()
            }
        }
    }
}

@androidx.annotation.RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
private object NsdApi34Bridge {
    private const val MAX_ACTIVE_INFO_CALLBACKS = 16

    @androidx.annotation.DoNotInline
    fun registerResolveCallback(
        mgr: NsdManager,
        serviceInfo: NsdServiceInfo,
        executor: Executor,
        activeCallbacks: MutableMap<String, Any>,
        onResolved: (NsdServiceInfo) -> Unit,
    ) {
        val key = serviceInfo.serviceName.orEmpty().ifBlank { serviceInfo.toString() }
        val cb = object : NsdManager.ServiceInfoCallback {
            override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                synchronized(activeCallbacks) {
                    if (activeCallbacks[key] === this) activeCallbacks.remove(key)
                }
            }

            override fun onServiceUpdated(resolved: NsdServiceInfo) {
                if (resolved.hostAddresses.isNotEmpty()) {
                    onResolved(resolved)
                    synchronized(activeCallbacks) {
                        if (activeCallbacks[key] === this) activeCallbacks.remove(key)
                    }
                    runCatching { mgr.unregisterServiceInfoCallback(this) }
                }
            }

            override fun onServiceLost() {
                synchronized(activeCallbacks) {
                    if (activeCallbacks[key] === this) activeCallbacks.remove(key)
                }
                runCatching { mgr.unregisterServiceInfoCallback(this) }
            }

            override fun onServiceInfoCallbackUnregistered() {
                synchronized(activeCallbacks) {
                    if (activeCallbacks[key] === this) activeCallbacks.remove(key)
                }
            }
        }
        val evicted = mutableListOf<Any>()
        synchronized(activeCallbacks) {
            activeCallbacks.put(key, cb)?.let { evicted.add(it) }
            while (activeCallbacks.size > MAX_ACTIVE_INFO_CALLBACKS) {
                val oldestKey = activeCallbacks.keys.firstOrNull() ?: break
                if (oldestKey == key) break
                activeCallbacks.remove(oldestKey)?.let { evicted.add(it) }
            }
        }
        if (evicted.isNotEmpty()) {
            unregisterCallbacks(mgr, evicted)
        }
        runCatching {
            mgr.registerServiceInfoCallback(serviceInfo, executor, cb)
        }.onFailure {
            synchronized(activeCallbacks) {
                if (activeCallbacks[key] === cb) activeCallbacks.remove(key)
            }
        }
    }

    @androidx.annotation.DoNotInline
    fun unregisterCallbacks(mgr: NsdManager, callbacks: List<Any>) {
        callbacks.forEach { cb ->
            (cb as? NsdManager.ServiceInfoCallback)?.let {
                runCatching { mgr.unregisterServiceInfoCallback(it) }
            }
        }
    }

    @androidx.annotation.DoNotInline
    fun pickHostAddress(resolved: NsdServiceInfo): String? {
        val addrs = resolved.hostAddresses
        return (addrs.firstOrNull { it is Inet4Address }
            ?: addrs.firstOrNull { !it.isLinkLocalAddress }
            ?: addrs.firstOrNull())
            ?.hostAddress
    }
}
