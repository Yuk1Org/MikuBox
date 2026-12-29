package com.mikubox.mihomo.service

import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.RouteInfo
import android.os.Build
import android.os.Handler
import com.miku.ray.util.Utils
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicBoolean

/** Canonical masked IPv4/IPv6 CIDR prefix for exact route comparison without DNS lookups. */
internal class RoutePrefix private constructor(
    private val bytes: ByteArray,
    val prefixLength: Int,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RoutePrefix) return false
        return prefixLength == other.prefixLength && bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int = 31 * bytes.contentHashCode() + prefixLength

    override fun toString(): String =
        "${InetAddress.getByAddress(bytes).hostAddress.orEmpty()}/$prefixLength"

    companion object {
        fun fromBytes(raw: ByteArray, prefixLength: Int): RoutePrefix {
            require(raw.size == 4 || raw.size == 16) { "Unsupported address length: ${raw.size}" }
            val maxPrefix = raw.size * 8
            require(prefixLength in 0..maxPrefix) { "Invalid prefix length: $prefixLength" }
            val masked = raw.copyOf()
            for (bit in prefixLength until maxPrefix) {
                masked[bit / 8] = (masked[bit / 8].toInt() and (1 shl (7 - bit % 8)).inv()).toByte()
            }
            return RoutePrefix(masked, prefixLength)
        }

        fun parseCidr(cidr: String): RoutePrefix {
            val trimmed = cidr.trim()
            val slash = trimmed.indexOf('/')
            require(slash > 0 && slash == trimmed.lastIndexOf('/')) { "Invalid route: $cidr" }
            val ip = trimmed.substring(0, slash)
            val prefix = trimmed.substring(slash + 1).toIntOrNull()
                ?: throw IllegalArgumentException("Invalid route prefix: $cidr")
            val bytes = parseNumericAddressBytes(ip)
            require((bytes.size == 16) == (':' in ip)) { "Invalid route address: $cidr" }
            return fromBytes(bytes, prefix)
        }
    }
}

/** Exact (unmasked) interface address and prefix length for link-address verification. */
internal class ExactLinkAddress private constructor(
    private val bytes: ByteArray,
    val prefixLength: Int,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ExactLinkAddress) return false
        return prefixLength == other.prefixLength && bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int = 31 * bytes.contentHashCode() + prefixLength

    override fun toString(): String =
        "${InetAddress.getByAddress(bytes).hostAddress.orEmpty()}/$prefixLength"

    companion object {
        fun fromBytes(raw: ByteArray, prefixLength: Int): ExactLinkAddress {
            require(raw.size == 4 || raw.size == 16) { "Unsupported address length: ${raw.size}" }
            val maxPrefix = raw.size * 8
            require(prefixLength in 0..maxPrefix) { "Invalid prefix length: $prefixLength" }
            return ExactLinkAddress(raw.copyOf(), prefixLength)
        }

        fun parse(address: String, prefixLength: Int): ExactLinkAddress {
            val trimmed = address.trim()
            val bytes = parseNumericAddressBytes(trimmed)
            require((bytes.size == 16) == (':' in trimmed)) { "Invalid link address: $address" }
            return fromBytes(bytes, prefixLength)
        }
    }
}

private fun parseNumericAddressBytes(raw: String): ByteArray {
    require(raw.isNotEmpty() && '[' !in raw && ']' !in raw && Utils.isPureIpAddress(raw)) {
        "Invalid IP literal: $raw"
    }
    return InetAddress.getByName(raw).address
}

internal data class ObservedRoute(
    val destination: RoutePrefix,
    val interfaceName: String?,
    val isUnicast: Boolean,
    val isDefaultRoute: Boolean,
)

internal data class ObservedLinkProperties(
    val interfaceName: String?,
    val linkAddresses: Set<ExactLinkAddress>,
    val routes: List<ObservedRoute>,
)

/**
 * Expected Android [LinkProperties] contract derived from a single session's [MikuVpnService.TunSpec].
 * All expected link addresses and every expected route must be present as unicast routes
 * bound to the network's non-blank interface name.
 */
internal data class VpnRouteExpectation(
    val linkAddresses: Set<ExactLinkAddress>,
    val routes: Set<RoutePrefix>,
) {
    init {
        require(linkAddresses.isNotEmpty()) { "VPN link addresses must not be empty" }
        require(routes.isNotEmpty()) { "VPN routes must not be empty" }
    }

    fun matches(properties: ObservedLinkProperties): Boolean {
        val iface = properties.interfaceName?.takeIf { it.isNotBlank() } ?: return false
        if (!properties.linkAddresses.containsAll(linkAddresses)) return false
        val readyRoutes = properties.routes.asSequence()
            .filter { route ->
                route.isUnicast &&
                    route.interfaceName == iface &&
                    (route.destination.prefixLength > 0 || route.isDefaultRoute)
            }
            .map { it.destination }
            .toHashSet()
        return readyRoutes.containsAll(routes)
    }

    companion object {
        fun fromTunSpec(spec: MikuVpnService.TunSpec): VpnRouteExpectation {
            val addresses = LinkedHashSet<ExactLinkAddress>()
            addresses.add(ExactLinkAddress.parse(spec.ipv4Address, spec.ipv4Prefix))
            spec.ipv6Address?.takeIf { it.isNotBlank() }?.let { ipv6 ->
                addresses.add(ExactLinkAddress.parse(ipv6, spec.ipv6Prefix))
            }
            val prefixes = spec.routes.mapTo(LinkedHashSet()) { RoutePrefix.parseCidr(it) }
            return VpnRouteExpectation(
                linkAddresses = addresses,
                routes = prefixes,
            )
        }
    }
}

internal data class VpnRouteReadyEvent<N : Any>(
    val network: N,
    val interfaceName: String,
)

/**
 * Pure JVM state machine that matches one newly established VPN network against [expectation].
 * Pre-existing networks and callbacks observed before [beginEstablish] are ignored so a tearing-down
 * session cannot trigger readiness. Completion is strictly single-shot.
 */
internal class VpnRouteReadinessTracker<N : Any>(
    private val expectation: VpnRouteExpectation,
    private val unregister: () -> Unit,
) {
    private enum class State { CREATED, REGISTERED, ESTABLISHING, READY, CANCELLED }

    private data class Candidate(
        val isVpn: Boolean? = null,
        val linkProperties: ObservedLinkProperties? = null,
    )

    private val lock = Any()
    private var state = State.CREATED
    private val ignoredNetworks = HashSet<N>()
    private val candidates = HashMap<N, Candidate>()
    private var matchedNetwork: N? = null
    private var matchedInterface: String? = null
    private var onReady: ((VpnRouteReadyEvent<N>) -> Unit)? = null

    fun canRegister(): Boolean = synchronized(lock) { state == State.CREATED }

    fun markRegistered(preExistingVpns: Set<N>): Boolean = synchronized(lock) {
        if (state != State.CREATED) return@synchronized false
        ignoredNetworks.addAll(preExistingVpns)
        state = State.REGISTERED
        true
    }

    fun beginEstablish(): Boolean = synchronized(lock) {
        when (state) {
            State.REGISTERED -> {
                state = State.ESTABLISHING
                true
            }
            else -> false
        }
    }

    fun onAvailable(network: N) {
        synchronized(lock) {
            if (state == State.CANCELLED || state == State.READY) return
            if (state == State.REGISTERED) {
                ignoredNetworks.add(network)
                return
            }
            if (network in ignoredNetworks) return
            candidates[network] = Candidate()
            if (matchedNetwork == network) {
                matchedNetwork = null
                matchedInterface = null
            }
        }
    }

    fun onCapabilitiesChanged(network: N, isVpn: Boolean) {
        var readyEvent: VpnRouteReadyEvent<N>? = null
        var callback: ((VpnRouteReadyEvent<N>) -> Unit)? = null
        synchronized(lock) {
            if (state == State.CANCELLED || state == State.READY) return
            if (state == State.REGISTERED) {
                if (isVpn) ignoredNetworks.add(network)
                return
            }
            if (network in ignoredNetworks) return
            val updated = (candidates[network] ?: Candidate()).copy(isVpn = isVpn)
            candidates[network] = updated
            if (!isVpn) {
                if (matchedNetwork == network) {
                    matchedNetwork = null
                    matchedInterface = null
                }
                return
            }
            evaluateLocked(network, updated)?.let { (ev, cb) ->
                readyEvent = ev
                callback = cb
            }
        }
        if (readyEvent != null && callback != null) {
            unregister()
            callback!!(readyEvent!!)
        }
    }

    fun onLinkPropertiesChanged(
        network: N,
        linkProperties: ObservedLinkProperties,
        fallbackIsVpn: (() -> Boolean)? = null,
    ) {
        val shouldProbeCaps = synchronized(lock) {
            when {
                state == State.CANCELLED || state == State.READY -> return
                state == State.REGISTERED -> {
                    ignoredNetworks.add(network)
                    return
                }
                network in ignoredNetworks -> return
                else -> candidates[network]?.isVpn == null &&
                    fallbackIsVpn != null &&
                    expectation.matches(linkProperties)
            }
        }
        val probedIsVpn = if (shouldProbeCaps) fallbackIsVpn?.invoke() else null
        var readyEvent: VpnRouteReadyEvent<N>? = null
        var callback: ((VpnRouteReadyEvent<N>) -> Unit)? = null
        synchronized(lock) {
            if (state != State.ESTABLISHING || network in ignoredNetworks) return
            val prev = candidates[network] ?: Candidate()
            val updated = prev.copy(
                isVpn = prev.isVpn ?: probedIsVpn,
                linkProperties = linkProperties,
            )
            candidates[network] = updated
            evaluateLocked(network, updated)?.let { (ev, cb) ->
                readyEvent = ev
                callback = cb
            }
        }
        if (readyEvent != null && callback != null) {
            unregister()
            callback!!(readyEvent!!)
        }
    }

    fun onLost(network: N) {
        synchronized(lock) {
            if (state == State.CANCELLED || state == State.READY) return
            candidates.remove(network)
            if (matchedNetwork == network) {
                matchedNetwork = null
                matchedInterface = null
            }
        }
    }

    fun arm(callback: (VpnRouteReadyEvent<N>) -> Unit) {
        val immediate = synchronized(lock) {
            if (state == State.CANCELLED || state == State.READY) return@synchronized null
            onReady = callback
            val net = matchedNetwork
            val iface = matchedInterface
            if (net != null && iface != null) {
                state = State.READY
                onReady = null
                candidates.clear()
                VpnRouteReadyEvent(net, iface)
            } else {
                null
            }
        }
        if (immediate != null) {
            unregister()
            callback(immediate)
        }
    }

    fun cancel() {
        val shouldUnregister = synchronized(lock) {
            if (state == State.CANCELLED || state == State.READY) {
                false
            } else {
                state = State.CANCELLED
                onReady = null
                matchedNetwork = null
                matchedInterface = null
                candidates.clear()
                true
            }
        }
        if (shouldUnregister) {
            unregister()
        }
    }

    private fun evaluateLocked(
        network: N,
        candidate: Candidate,
    ): Pair<VpnRouteReadyEvent<N>, (VpnRouteReadyEvent<N>) -> Unit>? {
        val lp = candidate.linkProperties
        val iface = lp?.interfaceName?.takeIf { it.isNotBlank() }
        val isReady = candidate.isVpn == true && lp != null && iface != null && expectation.matches(lp)
        if (!isReady) {
            if (matchedNetwork == network) {
                matchedNetwork = null
                matchedInterface = null
            }
            return null
        }
        val callback = onReady
        if (callback == null) {
            matchedNetwork = network
            matchedInterface = iface
            return null
        }
        state = State.READY
        onReady = null
        matchedNetwork = null
        matchedInterface = null
        candidates.clear()
        return VpnRouteReadyEvent(network, iface!!) to callback
    }
}

internal interface VpnRouteReadinessHandle {
    fun register()
    fun beginEstablish()
    fun arm(onReady: (VpnRouteReadyEvent<Network>) -> Unit)
    fun cancel()
}

internal class AndroidVpnRouteReadinessHandle(
    private val connectivityManager: ConnectivityManager?,
    private val handler: Handler,
    private val expectation: VpnRouteExpectation,
) : VpnRouteReadinessHandle {
    private val unregistered = AtomicBoolean(false)
    @Volatile private var registeredCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var registeredManager: ConnectivityManager? = null

    private val tracker = VpnRouteReadinessTracker<Network>(
        expectation = expectation,
        unregister = ::unregisterCallback,
    )

    override fun register() {
        val cm = connectivityManager ?: throw IllegalStateException("ConnectivityManager is unavailable")
        if (!tracker.canRegister()) {
            throw IllegalStateException("VPN startup cancelled")
        }
        val preExisting = cm.allNetworks.filterTo(HashSet()) { network ->
            cm.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }
        if (!tracker.markRegistered(preExisting)) {
            throw IllegalStateException("VPN startup cancelled")
        }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                tracker.onAvailable(network)
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                tracker.onCapabilitiesChanged(
                    network,
                    networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
                )
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                tracker.onLinkPropertiesChanged(
                    network = network,
                    linkProperties = linkProperties.toObservedLinkProperties(),
                    fallbackIsVpn = {
                        cm.getNetworkCapabilities(network)
                            ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
                    },
                )
            }

            override fun onLost(network: Network) {
                tracker.onLost(network)
            }
        }
        registeredManager = cm
        registeredCallback = callback
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                cm.registerDefaultNetworkCallback(callback, handler)
            } else {
                cm.registerDefaultNetworkCallback(callback)
            }
        } catch (error: Throwable) {
            registeredCallback = null
            registeredManager = null
            tracker.cancel()
            throw error
        }
        // Close the race where cancel() ran while registerDefaultNetworkCallback() was in flight.
        if (unregistered.get()) {
            runCatching { cm.unregisterNetworkCallback(callback) }
        }
    }

    override fun beginEstablish() {
        if (!tracker.beginEstablish()) {
            throw IllegalStateException("VPN startup cancelled")
        }
    }

    override fun arm(onReady: (VpnRouteReadyEvent<Network>) -> Unit) {
        tracker.arm(onReady)
    }

    override fun cancel() {
        tracker.cancel()
    }

    private fun unregisterCallback() {
        if (!unregistered.compareAndSet(false, true)) return
        val callback = registeredCallback ?: return
        val cm = registeredManager ?: return
        runCatching { cm.unregisterNetworkCallback(callback) }
    }
}

private fun LinkProperties.toObservedLinkProperties(): ObservedLinkProperties =
    ObservedLinkProperties(
        interfaceName = interfaceName,
        linkAddresses = linkAddresses.mapNotNullTo(LinkedHashSet()) { it.toExactLinkAddress() },
        routes = routes.mapNotNull { it.toObservedRoute() },
    )

private fun LinkAddress.toExactLinkAddress(): ExactLinkAddress? =
    address?.address?.let { bytes -> ExactLinkAddress.fromBytes(bytes, prefixLength) }

private fun RouteInfo.toObservedRoute(): ObservedRoute? {
    val dest = destination ?: return null
    val bytes = dest.address?.address ?: return null
    val isUnicast = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        type == RouteInfo.RTN_UNICAST
    } else {
        isLegacyUnicastRoute(this)
    }
    return ObservedRoute(
        destination = RoutePrefix.fromBytes(bytes, dest.prefixLength),
        interfaceName = `interface`,
        isUnicast = isUnicast,
        isDefaultRoute = isDefaultRoute,
    )
}

internal fun isLegacyUnicastRoute(route: RouteInfo): Boolean {
    if (route.`interface`.isNullOrBlank()) return false
    val text = route.toString().lowercase()
    return " unreachable" !in text &&
        " throw" !in text &&
        " prohibit" !in text &&
        " blackhole" !in text
}
