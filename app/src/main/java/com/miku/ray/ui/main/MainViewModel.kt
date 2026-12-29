package com.miku.ray.ui.main

import android.app.Application
import android.content.Context
import android.content.res.AssetManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import com.miku.ray.AngApplication
import com.miku.ray.AppConfig
import com.miku.ray.MikuCoreBridge
import com.miku.ray.MikuProfiles
import com.miku.ray.R
import com.miku.ray.dto.CountryCodeTestMessage
import com.miku.ray.dto.GroupMapItem
import com.miku.ray.dto.entities.ServersCache
import com.miku.ray.dto.entities.SubscriptionCache
import com.miku.ray.dto.SubscriptionUpdateResult
import com.miku.ray.dto.TestProgressInfo
import com.miku.ray.dto.TestServiceMessage
import com.miku.ray.extension.isComplexType
import com.miku.ray.core.LauncherManager
import com.miku.ray.handler.AngConfigManager
import com.miku.ray.handler.ExitIpSnapshot
import com.miku.ray.handler.MmkvManager
import com.miku.ray.handler.SettingsManager
import com.miku.ray.handler.SpeedtestManager
import com.miku.ray.util.LogUtil
import com.miku.ray.util.MessageUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val mainRepository = MainRepository(getApplication())
    private var mainServiceEventJob: Job? = null
    @Volatile
    private var serverList: List<String> = emptyList()
    @Volatile
    var subscriptionId: String = mainRepository.getSelectedSubscriptionId()
    @Volatile
    var keywordFilter = ""
    @Volatile
    private var activeTestId: String? = null
    @Volatile
    private var activeCurrentTestId: String? = null
    private var lastCurrentTestId: String? = null
    @Volatile
    private var activeCountryCodeTestId: String? = null
    private var activeTestCompleted = 0
    private var activeTestTotal = 0
    @Volatile
    private var isRestarting = false
    @Volatile
    private var pendingServerRestartGuid: String? = null
    private var restartWatchdogJob: Job? = null
    private val reloadGeneration = AtomicLong(0L)
    private val reloadJob = AtomicReference<Job?>(null)
    @Volatile
    private var serverCacheLoaded = false
    @Volatile
    var serversCache: List<ServersCache> = emptyList()
        private set

    private val _serversState = MutableStateFlow<List<ServersCache>>(emptyList())
    val serversState: StateFlow<List<ServersCache>> = _serversState.asStateFlow()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()
    private val activeRefreshCount = AtomicInteger(0)

    private val groupCache = ConcurrentHashMap<String, List<ServersCache>>()
    private val groupStates = ConcurrentHashMap<String, MutableStateFlow<List<ServersCache>>>()

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _testResultText = MutableStateFlow("")
    val testResultText: StateFlow<String> = _testResultText.asStateFlow()

    private val _ipResultText = MutableStateFlow("")
    val ipResultText: StateFlow<String> = _ipResultText.asStateFlow()

    private val _trafficSpeedText = MutableStateFlow("")
    val trafficSpeedText: StateFlow<String> = _trafficSpeedText.asStateFlow()

    private val _testProgress = MutableStateFlow<TestProgressInfo?>(null)
    val testProgress: StateFlow<TestProgressInfo?> = _testProgress.asStateFlow()

    private val _countryCodeProgress = MutableStateFlow<TestProgressInfo?>(null)
    val countryCodeProgress: StateFlow<TestProgressInfo?> = _countryCodeProgress.asStateFlow()
    
    val updateListAction by lazy { MutableLiveData<Int>() }

    private val _updateListItemEvent = MutableSharedFlow<Int>(extraBufferCapacity = 64)
    val updateListItemEvent: SharedFlow<Int> = _updateListItemEvent.asSharedFlow()

    private val _updateGroupBadgeEvent = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    val updateGroupBadgeEvent: SharedFlow<Unit> = _updateGroupBadgeEvent.asSharedFlow()

    private val _updateGroupOrderEvent = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    val updateGroupOrderEvent: SharedFlow<Unit> = _updateGroupOrderEvent.asSharedFlow()

    private val _requestServiceStartEvent = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val requestServiceStartEvent: SharedFlow<Unit> = _requestServiceStartEvent.asSharedFlow()

    private val _requestLayoutTestUiEvent = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val requestLayoutTestUiEvent: SharedFlow<Unit> = _requestLayoutTestUiEvent.asSharedFlow()

    private val _serviceRestartEvent = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val serviceRestartEvent: SharedFlow<Unit> = _serviceRestartEvent.asSharedFlow()

    private val _alertEvent = MutableSharedFlow<Pair<Boolean, String>>(extraBufferCapacity = 1)
    val alertEvent: SharedFlow<Pair<Boolean, String>> = _alertEvent.asSharedFlow()

    init {
        reloadServerList(notify = false)
        mainServiceEventJob = viewModelScope.launch {
            mainRepository.mainServiceEvent.collectLatest(::onMainServiceEvent)
        }
    }

    private fun setRunning(running: Boolean, refreshList: Boolean = true) {
        if (_isRunning.value == running) {
            if (refreshList) notifyListChanged(-1)
            return
        }
        cancelIpJobs()
        ipRetryCount = 0
        if (!running && !isRestarting) {
            _ipResultText.value = ""
            activeIpRequestId = null
        }
        _isRunning.value = running
        if (!running) {
            markConnectionStopped()
        } else {
            // The address the tunnel exits with is not the address the device
            // used before it came up; keep the stale reading on screen and a
            // slow measurement presents the DIRECT exit as the tunnel's. The
            // service measures right after announcing the tunnel, so the blank
            // moment is short and honest (see beginServerRestart for the same
            // call on node switches).
            _ipResultText.value = ""
            // The service measures on its own initiative (empty request id);
            // a stale id from a direct probe would make the UI drop that result.
            activeIpRequestId = null
        }
        if (refreshList) notifyListChanged(-1)
        if (!running && !isRestarting) {
            // The tunnel is down — probe the device's own connection so the
            // readout keeps proving the app is alive instead of going blank.
            fetchCurrentIp(delayMs = 500L)
        }
    }

    private fun notifyListChanged(index: Int = -1, refreshBadge: Boolean = true) {
        updateListAction.postValue(index)
        if (refreshBadge) {
            _updateGroupBadgeEvent.tryEmit(Unit)
        }
    }

    fun startListenBroadcast() {
        mainRepository.sendMsg2Service(AppConfig.MSG_REGISTER_CLIENT, "")

        mainRepository.queryRunningState { running ->
            if (running) {
                setRunning(true)
            } else if (!isRestarting) {
                setRunning(false)
                // Disconnected at launch: probe anyway so the status line does
                // not look dead before the user ever taps connect.
                fetchCurrentIp()
            }
        }
    }

    override fun onCleared() {
        reloadJob.getAndSet(null)?.cancel()
        restartWatchdogJob?.cancel()
        cancelIpJobs()
        activeCurrentTestId?.let { mainRepository.sendMsg2Service(AppConfig.MSG_MEASURE_DELAY_CANCEL, it) }
        activeCountryCodeTestId?.let {
            mainRepository.sendMsg2CountryCodeTestService(
                CountryCodeTestMessage(AppConfig.MSG_COUNTRY_CODE_CANCEL, requestId = it),
            )
        }
        mainServiceEventJob?.cancel()
        mainRepository.close()
        super.onCleared()
    }

    fun reloadServerList(notify: Boolean = true) {
        val generation: Long
        val targetSubId: String
        synchronized(this) {
            generation = reloadGeneration.incrementAndGet()
            targetSubId = subscriptionId
        }
        reloadServerListForGeneration(targetSubId, generation, notify)
    }

    private fun reloadServerListForGeneration(
        targetSubId: String,
        generation: Long,
        notify: Boolean,
    ) {
        if (reloadGeneration.get() != generation || subscriptionId != targetSubId) return
        val subId = targetSubId.ifEmpty { AppConfig.DEFAULT_SUBSCRIPTION_ID }
        val order = MmkvManager.decodeSettingsInt("${AppConfig.PREF_SERVER_ORDER}_$subId", 0)
        if (order == 0) {
            if (targetSubId.isEmpty()) {
                MmkvManager.decodeSubsList().forEach { MmkvManager.restoreOriginServerList(it) }
            } else {
                MmkvManager.restoreOriginServerList(targetSubId)
            }
        }

        if (reloadGeneration.get() != generation || subscriptionId != targetSubId) return
        val rawServerList = if (targetSubId.isEmpty()) {
            MmkvManager.decodeAllServerList()
        } else {
            MmkvManager.decodeServerList(targetSubId)
        }
        val snapshot = buildServerCache(targetSubId)
        if (reloadGeneration.get() != generation || subscriptionId != targetSubId) return
        val otherGroupSnapshots = buildAllGroupCaches(excludeGroupId = targetSubId)

        val shouldNotify = synchronized(this) {
            if (reloadGeneration.get() != generation || subscriptionId != targetSubId) return
            serverList = Collections.unmodifiableList(rawServerList.toList())
            serversCache = snapshot
            groupCache[targetSubId] = snapshot
            groupStates.computeIfAbsent(targetSubId) { MutableStateFlow(emptyList()) }.value = snapshot
            _serversState.value = snapshot
            publishGroupCaches(otherGroupSnapshots)
            serverCacheLoaded = true
            notify
        }
        if (shouldNotify) notifyListChanged(-1)
    }

    fun refreshServerList(updateSubscription: Boolean = false): Job {
        val generation = synchronized(this) { reloadGeneration.incrementAndGet() }
        val released = AtomicBoolean(false)
        fun releaseRefresh() {
            if (!released.compareAndSet(false, true)) return
            synchronized(activeRefreshCount) {
                if (activeRefreshCount.decrementAndGet() == 0) {
                    _isRefreshing.value = false
                }
            }
        }
        synchronized(activeRefreshCount) {
            activeRefreshCount.incrementAndGet()
            _isRefreshing.value = true
        }
        val job = try {
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    if (updateSubscription) {
                        updateConfigViaSubAll()
                        if (reloadGeneration.get() != generation) return@launch
                        refreshAllGroupCaches(generation)
                    }
                    val targetSubId = subscriptionId
                    reloadServerListForGeneration(targetSubId, generation, notify = false)
                    if (reloadGeneration.get() != generation) return@launch
                    withContext(Dispatchers.Main) {
                        if (reloadGeneration.get() == generation) {
                            notifyListChanged(-1)
                        }
                    }
                } finally {
                    releaseRefresh()
                }
            }
        } catch (t: Throwable) {
            releaseRefresh()
            throw t
        }
        job.invokeOnCompletion { releaseRefresh() }
        publishReloadJob(generation, job)
        return job
    }

    // Launch can interleave with another refresh. Only the current generation owns the slot.
    private fun publishReloadJob(generation: Long, job: Job) {
        val obsolete = synchronized(this) {
            if (reloadGeneration.get() == generation) reloadJob.getAndSet(job) else job
        }
        obsolete?.cancel()
    }

    private fun buildAllGroupCaches(excludeGroupId: String? = null): Map<String, List<ServersCache>> {
        val groupIds = buildList {
            add("")
            addAll(MmkvManager.decodeSubsList())
        }.distinct().filterNot { it == excludeGroupId }
        return buildMap(groupIds.size) {
            groupIds.forEach { groupId ->
                put(groupId, buildServerCache(groupId))
            }
        }
    }

    private fun publishGroupCaches(snapshots: Map<String, List<ServersCache>>) {
        snapshots.forEach { (groupId, snapshot) ->
            groupCache[groupId] = snapshot
            groupStates.computeIfAbsent(groupId) { MutableStateFlow(emptyList()) }.value = snapshot
        }
    }

    private fun refreshAllGroupCaches(generation: Long = reloadGeneration.get()) {
        val snapshots = buildAllGroupCaches()
        synchronized(this) {
            if (reloadGeneration.get() != generation) return
            publishGroupCaches(snapshots)
        }
    }

    fun refreshGroups() {
        refreshServerList(updateSubscription = false)
    }

    fun ensureServerCacheReady() {
        if (!serverCacheLoaded) reloadServerList()
    }

    /** All GUIDs the quick-action buttons should operate on. Falls back to the
     *  full MMKV list when the in-memory cache is empty (e.g. user hasn't visited
     *  a group tab yet, or the active subscription has no servers). */
    fun quickActionTargetGuids(): List<String> {
        ensureServerCacheReady()
        val fromCache = serversCache.map { it.guid }
        if (fromCache.isNotEmpty()) return fromCache
        return MmkvManager.decodeAllServerList()
    }

    @Synchronized
    fun removeServer(guid: String) {
        val generation = reloadGeneration.get()
        serverList = Collections.unmodifiableList(serverList.filterNot { it == guid })
        MmkvManager.removeServer(guid)
        updateCache()
        refreshAllGroupCaches(generation)
        notifyListChanged(-1)
    }

    fun swapServer(fromPosition: Int, toPosition: Int): Boolean =
        swapServer(subscriptionId, fromPosition, toPosition, serversCache.map { it.guid })

    @Synchronized
    fun swapServer(
        groupId: String,
        fromPosition: Int,
        toPosition: Int,
        visibleGuids: List<String>,
    ): Boolean {
        if (groupId.isBlank() || fromPosition == toPosition) return false
        if (keywordFilter.trim().isNotEmpty()) return false

        val orderKey = "${AppConfig.PREF_SERVER_ORDER}_${groupId.ifEmpty { AppConfig.DEFAULT_SUBSCRIPTION_ID }}"
        if (MmkvManager.decodeSettingsInt(orderKey, 0) != 0) return false

        val rawGuids = MmkvManager.decodeServerList(groupId)
        if (fromPosition !in rawGuids.indices || toPosition !in rawGuids.indices) return false
        if (MmkvManager.decodePinnedServers().any { it in rawGuids }) return false
        val expectedVisible = buildServerCache(groupId).map { it.guid }
        if (visibleGuids != rawGuids || expectedVisible != rawGuids) return false

        Collections.swap(rawGuids, fromPosition, toPosition)
        MmkvManager.encodeServerList(rawGuids, groupId)

        val updated = buildServerCache(groupId)
        groupCache[groupId] = updated
        groupStates.computeIfAbsent(groupId) { MutableStateFlow(emptyList()) }.value = updated
        if (subscriptionId == groupId) {
            serverList = Collections.unmodifiableList(rawGuids.toList())
            serversCache = updated
            _serversState.value = updated
        }
        return true
    }

    @Synchronized
    fun updateCache() {
        val groupId = subscriptionId
        val snapshot = buildServerCache(groupId)
        val rawServerList = if (groupId.isEmpty()) {
            MmkvManager.decodeAllServerList()
        } else {
            MmkvManager.decodeServerList(groupId)
        }
        groupCache[groupId] = snapshot
        groupStates.computeIfAbsent(groupId) { MutableStateFlow(emptyList()) }.value = snapshot
        if (subscriptionId == groupId) {
            serverList = Collections.unmodifiableList(rawServerList.toList())
            serversCache = snapshot
            _serversState.value = snapshot
        }
    }

    fun serversForGroup(groupId: String): StateFlow<List<ServersCache>> {
        val state = groupStates.computeIfAbsent(groupId) { MutableStateFlow(emptyList()) }
        if (state.value.isEmpty() && !groupCache.containsKey(groupId)) {
            val snapshot = buildServerCache(groupId)
            groupCache[groupId] = snapshot
            state.value = snapshot
        }
        return state.asStateFlow()
    }

    private fun buildServerCache(groupId: String): List<ServersCache> {
        val guids = if (groupId.isEmpty()) {
            MmkvManager.decodeAllServerList()
        } else {
            MmkvManager.decodeServerList(groupId)
        }
        val kw = keywordFilter.trim()
        val result = guids.mapNotNull { guid ->
            val profile = MmkvManager.decodeServerConfig(guid) ?: return@mapNotNull null
            if (kw.isEmpty()) return@mapNotNull ServersCache(guid, profile)
            val matches = profile.remarks.contains(kw, ignoreCase = true)
                || profile.description.orEmpty().contains(kw, ignoreCase = true)
                || profile.server.orEmpty().contains(kw, ignoreCase = true)
                || profile.configType.name.contains(kw, ignoreCase = true)
            if (matches) ServersCache(guid, profile) else null
        }.toMutableList()

        val subId = groupId.ifEmpty { AppConfig.DEFAULT_SUBSCRIPTION_ID }
        when (MmkvManager.decodeSettingsInt("${AppConfig.PREF_SERVER_ORDER}_$subId", 0)) {
            1 -> result.sortWith(compareBy { it.profile.remarks.lowercase() })
            2 -> result.sortWith(compareBy {
                    val delay = MmkvManager.decodeServerAffiliationInfo(it.guid)?.testDelayMillis ?: 0L
                    if (delay <= 0L) Long.MAX_VALUE else delay
            })
        }
        val pinnedServers = MmkvManager.decodePinnedServers()
        if (pinnedServers.isNotEmpty()) {
            result.sortByDescending { pinnedServers.contains(it.guid) }
        }
        return Collections.unmodifiableList(result)
    }

    @Synchronized
    fun togglePinServer(guid: String): Boolean {
        val generation = reloadGeneration.get()
        val nowPinned = MmkvManager.togglePinnedServer(guid)
        updateCache()
        refreshAllGroupCaches(generation)
        notifyListChanged(-1)
        return nowPinned
    }

    fun updateConfigViaSubAll(): SubscriptionUpdateResult {
        if (com.miku.ray.MikuProfiles.impl != null) return mainRepository.updateConfigViaSubAll()
        if (subscriptionId.isEmpty()) {
            return mainRepository.updateConfigViaSubAll()
        } else {
            val subItem = MmkvManager.decodeSubscription(subscriptionId) ?: return SubscriptionUpdateResult()
            return mainRepository.updateConfigViaSub(SubscriptionCache(subscriptionId, subItem))
        }
    }

    fun exportAllServer(): Int {
        val serverListCopy =
        if (subscriptionId.isEmpty() && keywordFilter.isEmpty()) {
            MmkvManager.decodeAllServerList()
        } else {
            serversCache.map { it.guid }.toList()
        }

        return mainRepository.shareNonCustomConfigsToClipboard(serverListCopy)
    }

    fun testAllRealPing(onlyTcp: Boolean = false) {
        val testId = UUID.randomUUID().toString()
        val targetGuids = quickActionTargetGuids()
        activeTestId = testId
        activeTestCompleted = 0
        activeTestTotal = targetGuids.size
        MmkvManager.clearAllTestDelayResults(targetGuids)
        notifyListChanged(-1)

        viewModelScope.launch(Dispatchers.Default) {
            val preparedGuids = if (targetGuids.isEmpty()) {
                withContext(Dispatchers.Main) { quickActionTargetGuids() }
            } else targetGuids
            if (preparedGuids.isEmpty()) {
                withContext(Dispatchers.Main) {
                    if (activeTestId == testId) {
                        activeTestId = null
                        _testProgress.value = null
                    }
                }
                return@launch
            }
            if (activeTestId != testId) return@launch
            mainRepository.sendMsg2TestService(
                TestServiceMessage(
                    key = AppConfig.MSG_MEASURE_CONFIG_START,
                    testId = testId,
                    subscriptionId = subscriptionId,
                    serverGuids = preparedGuids,
                    onlyTcp = onlyTcp
                ), requestId = testId
            )
        }
    }

    fun testAllCountryCodes() {
        val requestId = UUID.randomUUID().toString()
        activeCountryCodeTestId?.let {
            mainRepository.sendMsg2CountryCodeTestService(
                CountryCodeTestMessage(AppConfig.MSG_COUNTRY_CODE_CANCEL, requestId = it),
            )
        }
        activeCountryCodeTestId = requestId
        val targetGuids = quickActionTargetGuids()
        MmkvManager.clearAllCountryCodes(targetGuids)
        notifyListChanged(-1)

        viewModelScope.launch(Dispatchers.Default) {
            if (targetGuids.isEmpty()) {
                withContext(Dispatchers.Main) {
                    if (activeCountryCodeTestId == requestId) {
                        activeCountryCodeTestId = null
                        _countryCodeProgress.value = null
                    }
                }
                return@launch
            }
            if (activeCountryCodeTestId != requestId) return@launch
            mainRepository.sendMsg2CountryCodeTestService(
                CountryCodeTestMessage(
                    key = AppConfig.MSG_COUNTRY_CODE_START,
                    requestId = requestId,
                    subscriptionId = subscriptionId,
                    serverGuids = targetGuids,
                )
            )
        }
    }

    fun cancelCountryCodeTest() {
        val requestId = activeCountryCodeTestId
        activeCountryCodeTestId = null
        mainRepository.sendMsg2CountryCodeTestService(
            CountryCodeTestMessage(key = AppConfig.MSG_COUNTRY_CODE_CANCEL, requestId = requestId.orEmpty())
        )
        _countryCodeProgress.value = null
    }

    fun clearCountryCodes() {
        cancelCountryCodeTest()
        MmkvManager.clearAllCountryCodes(MmkvManager.decodeAllServerList())
        notifyListChanged(-1)
    }

    fun clearCountryCodesForGroup() {
        cancelCountryCodeTest()
        val targetGuids = if (subscriptionId.isBlank()) {
            MmkvManager.decodeAllServerList()
        } else {
            MmkvManager.decodeServerList(subscriptionId)
        }
        MmkvManager.clearAllCountryCodes(targetGuids)
        notifyListChanged(-1)
    }

    fun testCurrentServerRealPing() {
        val requestId = UUID.randomUUID().toString()
        activeCurrentTestId = requestId
        lastCurrentTestId = null
        mainRepository.testCurrentServerRealPing(requestId)
    }

    fun onFabClicked() {
        if (isRunning.value) {
            LauncherManager.stopService(getApplication())
        } else {
            _requestServiceStartEvent.tryEmit(Unit)
        }
    }

    fun onLayoutTestClicked() {
        if (!isRunning.value) return
        _requestLayoutTestUiEvent.tryEmit(Unit)
        testCurrentServerRealPing()
    }

    private var activeIpRequestId: String? = null
    private var pendingIpRefreshJob: Job? = null
    private var directIpJob: Job? = null

    private fun cancelIpJobs() {
        pendingIpRefreshJob?.cancel()
        pendingIpRefreshJob = null
        directIpJob?.cancel()
        directIpJob = null
    }

    fun fetchCurrentIp(delayMs: Long = 0L) {
        pendingIpRefreshJob?.cancel()
        pendingIpRefreshJob = null
        // A fresh, user-visible trigger starts a new retry budget.
        ipRetryCount = 0
        if (delayMs <= 0L) {
            doFetchCurrentIp()
        } else {
            pendingIpRefreshJob = viewModelScope.launch {
                delay(delayMs)
                pendingIpRefreshJob = null
                doFetchCurrentIp()
            }
        }
    }

    private var ipRetryCount = 0
    // The first requests routinely land inside the core's warm-up window (the
    // mixed inbound answers but the upstream handshakes fail), so the budget
    // has to outlast it.
    private val maxIpRetries = 5

    private fun doFetchCurrentIp() {
        // During a node-switch restart the readout is intentionally blank; any
        // probe now would report an address the tunnel is about to replace.
        if (isRestarting) return
        val requestId = UUID.randomUUID().toString()
        activeIpRequestId = requestId
        if (isRunning.value) {
            val backoffMs = ExitIpSnapshot.remainingBackoffMs()
            if (backoffMs > 0L) {
                scheduleIpRetry(backoffMs, incrementOnFire = false)
                return
            }
            if (ExitIpSnapshot.isFetchInFlight()) {
                scheduleIpRetry(IP_RETRY_DELAY_MS, incrementOnFire = false)
                return
            }
            mainRepository.requestIp(requestId)
            // Schedule a retry in case the measurement fails silently (proxy port not
            // yet ready, epoch changed mid-flight, or API timeout). The retry is
            // cancelled if a successful result arrives first.
            scheduleIpRetry(IP_RETRY_DELAY_MS, incrementOnFire = true)
        } else {
            // No tunnel (and possibly no service) to measure through — probe
            // the device's own connection directly instead. Whichever probe
            // finishes fills the readout: the guard at completion is "still
            // disconnected", not a race against newer request ids, because
            // concurrent fetches report the same direct exit anyway and a
            // strict id match used to drop the only answer that arrived.
            pendingIpRefreshJob?.cancel()
            pendingIpRefreshJob = null
            directIpJob?.cancel()
            directIpJob = viewModelScope.launch {
                val ip = try {
                    withContext(Dispatchers.IO) {
                        SpeedtestManager.getRemoteIPInfo(direct = true)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    null
                }
                if (!ip.isNullOrBlank() && !isRunning.value) {
                    _ipResultText.value = ip
                    ipRetryCount = 0
                    pendingIpRefreshJob?.cancel()
                    pendingIpRefreshJob = null
                } else if (!isRunning.value && !isRestarting && _ipResultText.value.isEmpty() && ipRetryCount < maxIpRetries) {
                    scheduleIpRetry(IP_RETRY_DELAY_MS, incrementOnFire = true)
                }
            }
        }
    }

    private fun scheduleIpRetry(delayMs: Long, incrementOnFire: Boolean) {
        pendingIpRefreshJob?.cancel()
        pendingIpRefreshJob = viewModelScope.launch {
            var nextDelayMs = delayMs
            while (true) {
                delay(nextDelayMs)
                if (isRestarting || _ipResultText.value.isNotEmpty()) {
                    pendingIpRefreshJob = null
                    return@launch
                }
                if (isRunning.value) {
                    val remaining = ExitIpSnapshot.remainingBackoffMs()
                    if (remaining > 0L) {
                        nextDelayMs = maxOf(remaining, IP_RETRY_DELAY_MS)
                        continue
                    }
                    if (ExitIpSnapshot.isFetchInFlight()) {
                        nextDelayMs = IP_RETRY_DELAY_MS
                        continue
                    }
                }
                if (ipRetryCount >= maxIpRetries) {
                    pendingIpRefreshJob = null
                    return@launch
                }
                if (incrementOnFire) ipRetryCount++
                pendingIpRefreshJob = null
                doFetchCurrentIp()
                return@launch
            }
        }
    }

    fun subscriptionIdChanged(id: String) {
        val generation: Long
        val changed: Boolean
        val previousJob: Job?
        synchronized(this) {
            generation = reloadGeneration.incrementAndGet()
            previousJob = reloadJob.getAndSet(null)
            changed = subscriptionId != id
            if (changed) {
                subscriptionId = id
            }
        }
        previousJob?.cancel()
        if (changed) {
            MmkvManager.encodeSettings(AppConfig.CACHE_SUBSCRIPTION_ID, id)
        }
        reloadServerListForGeneration(id, generation, notify = true)
    }

    fun subscriptionIdChangedAsync(id: String) {
        val generation: Long
        val changed: Boolean
        synchronized(this) {
            generation = reloadGeneration.incrementAndGet()
            changed = subscriptionId != id
            if (changed) {
                subscriptionId = id
            }
        }
        if (changed) {
            MmkvManager.encodeSettings(AppConfig.CACHE_SUBSCRIPTION_ID, id)
        }
        val job = viewModelScope.launch(Dispatchers.IO) {
            reloadServerListForGeneration(id, generation, notify = true)
        }
        publishReloadJob(generation, job)
    }

    fun getSubscriptions(context: Context): List<GroupMapItem> {
        val subscriptions = MmkvManager.decodeSubscriptions()
        if (subscriptionId.isNotEmpty()
            && !subscriptions.map { it.guid }.contains(subscriptionId)
        ) {
            subscriptionIdChanged("")
        }

        val groups = mutableListOf<GroupMapItem>()
        if (MmkvManager.decodeSettingsBool(AppConfig.PREF_GROUP_ALL_DISPLAY)) {
            groups.add(
                GroupMapItem(
                    id = "",
                    remarks = context.getString(R.string.filter_config_all),
                    serverCount = MmkvManager.decodeAllServerList().size,
                    icon = MmkvManager.decodeSettingsString(AppConfig.PREF_GROUP_ALL_TAB_ICON),
                )
            )
        }
        subscriptions.forEach { sub ->
            groups.add(
                GroupMapItem(
                    id = sub.guid,
                    remarks = sub.subscription.remarks,
                    serverCount = MmkvManager.decodeServerList(sub.guid).size,
                    icon = sub.subscription.tabIcon,
                )
            )
        }
        return groups
    }

    fun getPosition(guid: String): Int {
        serversCache.forEachIndexed { index, it ->
            if (it.guid == guid)
            return index
        }
        return -1
    }

    fun removeDuplicateServer(): Int {
        val serversCacheCopy = serversCache.toList()
        val deleteServer = mutableListOf<String>()
        val pinnedServers = MmkvManager.decodePinnedServers()
        val selectedGuid = MmkvManager.getSelectServer()

        val nativeProfiles = MikuProfiles.impl
        if (nativeProfiles != null) {
            val groupedByConfig = LinkedHashMap<String, MutableList<String>>()
            for (sc in serversCacheCopy) {
                val rawConfig = nativeProfiles.get(sc.guid)?.config ?: continue
                val key = normalizeCanonicalConfig(rawConfig)
                if (key.isEmpty()) continue
                groupedByConfig.getOrPut(key) { mutableListOf() }.add(sc.guid)
            }
            for (guids in groupedByConfig.values) {
                if (guids.size <= 1) continue
                val kept = guids.filter { pinnedServers.contains(it) }.toMutableSet()
                if (kept.isEmpty()) {
                    kept.add(guids.firstOrNull { it == selectedGuid } ?: guids.first())
                }
                for (guid in guids) {
                    if (guid !in kept && !pinnedServers.contains(guid)) {
                        deleteServer.add(guid)
                    }
                }
            }
        } else {
            serversCacheCopy.forEachIndexed { index, sc ->
                val profile = sc.profile
                if (profile.configType.isComplexType()) {
                    return@forEachIndexed
                }

                serversCacheCopy.forEachIndexed { index2, sc2 ->
                    if (index2 > index) {
                        val profile2 = sc2.profile
                        if (profile2.configType.isComplexType()) {
                            return@forEachIndexed
                        }

                        if (profile == profile2 && !deleteServer.contains(sc2.guid) && !pinnedServers.contains(sc2.guid)) {
                            deleteServer.add(sc2.guid)
                        }
                    }
                }
            }
        }
        for (it in deleteServer) {
            MmkvManager.removeServer(it)
        }

        return deleteServer.count()
    }

    private fun normalizeCanonicalConfig(config: String): String =
        config.replace("\r\n", "\n").replace("\r", "\n").trim()

    fun removeAllServer(): Int {
        val count =
        if (subscriptionId.isEmpty() && keywordFilter.isEmpty()) {
            MmkvManager.removeAllServer()
        } else {
            val pinnedServers = MmkvManager.decodePinnedServers()
            val serversCopy = serversCache.toList().filterNot { pinnedServers.contains(it.guid) }
            for (item in serversCopy) {
                MmkvManager.removeServer(item.guid)
            }
            serversCopy.count()
        }
        return count
    }

    fun removeInvalidServer(): Int {
        var count = 0
        if (subscriptionId.isEmpty() && keywordFilter.isEmpty()) {
            val targets = MmkvManager.decodeAllServerList()
            for (guid in targets) {
                count += MmkvManager.removeInvalidServer(guid)
            }
        } else {
            val serversCopy = serversCache.toList()
            for (item in serversCopy) {
                count += MmkvManager.removeInvalidServer(item.guid)
            }
        }
        return count
    }

    fun initAssets(assets: AssetManager) {
        viewModelScope.launch(Dispatchers.Default) {
            SettingsManager.initAssets(getApplication<AngApplication>(), assets)
        }
    }

    fun filterConfig(keyword: String) {
        if (keyword == keywordFilter) {
            return
        }
        keywordFilter = keyword
        val generation: Long
        synchronized(this) {
            groupCache.clear()
            generation = reloadGeneration.get()
        }
        refreshAllGroupCaches(generation)
        reloadServerList()
    }

    fun beginServerRestart(guid: String): Boolean {
        if (guid == MmkvManager.getSelectServer() || pendingServerRestartGuid != null) return false

        MmkvManager.setSelectServer(guid)
        pendingServerRestartGuid = guid
        isRestarting = true
        startRestartWatchdog(guid)
        cancelIpJobs()
        ipRetryCount = 0
        // Clear the old node's IP immediately so the user never sees stale IP
        // while the new core is still starting (the ~1.2s debounce + restart window).
        _ipResultText.value = ""
        activeIpRequestId = null
        return true
    }

    fun onServerRestartRequestResult(guid: String, handled: Boolean) {
        if (handled || pendingServerRestartGuid != guid) return

        clearRestartState()
        setRunning(false, refreshList = false)
    }

    private fun startRestartWatchdog(expectedGuid: String? = pendingServerRestartGuid) {
        restartWatchdogJob?.cancel()
        restartWatchdogJob = viewModelScope.launch {
            delay(RESTART_WATCHDOG_TIMEOUT_MS)
            if (isRestarting && (expectedGuid == null || pendingServerRestartGuid == expectedGuid)) {
                LogUtil.w(AppConfig.TAG, "Server restart timed out; resetting restart guard")
                clearRestartState()
                mainRepository.queryRunningState { running ->
                    setRunning(running)
                }
            }
        }
    }

    private fun clearRestartState() {
        restartWatchdogJob?.cancel()
        restartWatchdogJob = null
        pendingServerRestartGuid = null
        isRestarting = false
    }

    private fun markConnectionStopped() {
        MmkvManager.encodeSettings(AppConfig.PREF_VPN_CONNECT_START_TIME, 0L)
    }

    fun findSubscriptionIdBySelect(): String? {
        val selectedGuid = MmkvManager.getSelectServer()
        if (selectedGuid.isNullOrEmpty()) {
            return null
        }

        val config = MmkvManager.decodeServerConfig(selectedGuid)
        return config?.subscriptionId
    }

    fun onTestsFinished(cancelled: Boolean = false) {
        viewModelScope.launch(Dispatchers.Default) {
            if (cancelled) return@launch
            if (MmkvManager.decodeSettingsBool(AppConfig.PREF_AUTO_REMOVE_INVALID_AFTER_TEST)) {
                removeInvalidServer()
            }

            withContext(Dispatchers.Main) {
                reloadServerList()
            }
        }
    }

    fun resetCurrentProfileTraffic() {
        MmkvManager.getSelectServer()?.let { guid ->
            MikuCoreBridge.resetProfileTraffic(listOf(guid))
            MmkvManager.resetProfileTraffic(guid)
            notifyListChanged(getPosition(guid))
        }
    }

    fun resetGroupTraffic() {
        val profileIds = if (subscriptionId.isBlank()) {
            MikuProfiles.impl?.list().orEmpty().map { it.id }
        } else {
            MikuProfiles.impl?.list().orEmpty()
                .filter { it.groupId == subscriptionId }
                .map { it.id }
        }
        MikuCoreBridge.resetProfileTraffic(profileIds)
        MmkvManager.resetGroupTraffic(subscriptionId)
        notifyListChanged(-1)
    }

    fun resetAllTraffic() {
        MikuCoreBridge.resetProfileTraffic(MikuProfiles.impl?.list().orEmpty().map { it.id })
        MmkvManager.resetAllTraffic()
        notifyListChanged(-1)
    }

    fun cancelRealPingTest() {
        val testId = activeTestId.orEmpty()
        activeTestId = null
        val currentId = activeCurrentTestId
        activeCurrentTestId = null
        _testProgress.value = null
        MessageUtil.sendMsg2TestService(
            getApplication(),
            TestServiceMessage(
                key = AppConfig.MSG_MEASURE_CONFIG_CANCEL,
                testId = testId,
            )
        )
        currentId?.let { requestId ->
            MessageUtil.sendMsg2ServiceForResult(
                getApplication(), AppConfig.MSG_MEASURE_DELAY_CANCEL, "", requestId,
            ) { }
        }
    }

    fun clearTestResults() {
        activeCurrentTestId?.let { requestId ->
            MessageUtil.sendMsg2ServiceForResult(
                getApplication(), AppConfig.MSG_MEASURE_DELAY_CANCEL, "", requestId,
            ) { }
        }
        MessageUtil.sendMsg2TestService(
            getApplication(),
            TestServiceMessage(
                key = AppConfig.MSG_MEASURE_CONFIG_CANCEL,
                testId = activeTestId.orEmpty(),
            )
        )
        MmkvManager.clearAllTestDelayResults(MmkvManager.decodeAllServerList())
        updateCache()
        notifyListChanged(-1)
    }

    fun clearTestResultsForGroup() {
        MessageUtil.sendMsg2TestService(
            getApplication(),
            TestServiceMessage(
                key = AppConfig.MSG_MEASURE_CONFIG_CANCEL,
                testId = activeTestId.orEmpty(),
            )
        )
        val targetGuids = if (subscriptionId.isBlank()) {
            MmkvManager.decodeAllServerList()
        } else {
            MmkvManager.decodeServerList(subscriptionId)
        }
        MmkvManager.clearAllTestDelayResults(targetGuids)
        updateCache()
        notifyListChanged(-1)
    }

    private fun onMainServiceEvent(event: MainServiceEvent) {
        when (event) {
            MainServiceEvent.StateRunning -> {
                if (!isRestarting) setRunning(true)
            }

            MainServiceEvent.StateNotRunning -> {
                if (!isRestarting) setRunning(false)
            }

            MainServiceEvent.StateRestart -> {
                markConnectionStopped()
                isRestarting = true
                startRestartWatchdog()
                cancelIpJobs()
                ipRetryCount = 0
                _serviceRestartEvent.tryEmit(Unit)
            }

            is MainServiceEvent.StateStartSuccess -> {
                val app = getApplication<AngApplication>()
                clearRestartState()
                cancelIpJobs()
                ipRetryCount = 0
                _alertEvent.tryEmit(
                    true to app.getString(
                        if (event.restarted) R.string.toast_services_restart_success
                        else R.string.toast_services_success,
                    ),
                )
                setRunning(true)
            }

            is MainServiceEvent.StateStartFailure -> {
                val app = getApplication<AngApplication>()
                val msg = if (!event.message.isNullOrBlank()) {
                    event.message
                } else {
                    app.getString(R.string.toast_services_failure)
                }

                clearRestartState()
                _alertEvent.tryEmit(false to msg)
                setRunning(false)
            }

            MainServiceEvent.StateStopSuccess -> {
                clearRestartState()
                setRunning(false)
            }

            is MainServiceEvent.MeasureDelayResult -> {
                if (event.requestId == activeCurrentTestId && isRunning.value) {
                    lastCurrentTestId = event.requestId
                    activeCurrentTestId = null
                    _testResultText.value = event.text
                }
            }
            is MainServiceEvent.MeasureDelayCancelled -> {
                if (event.requestId == activeCurrentTestId) {
                    activeCurrentTestId = null
                }
            }

            is MainServiceEvent.MeasureIpResult -> {
                // The service already orders results per connection (epoch +
                // sequence, last one wins), so the screen only refuses results
                // that describe a test nobody is waiting for. An outstanding
                // fetch id must NOT reject the others: the service announces a
                // measurement of its own (empty id) on every tunnel start and
                // every client registration, and a stale id from an earlier
                // fetch used to swallow exactly those, freezing the readout on
                // "unknown" until the user happened to trigger a fresh one.
                val acceptedId = event.requestId == activeIpRequestId ||
                    event.requestId.isEmpty() ||
                    event.requestId == activeCurrentTestId ||
                    event.requestId == lastCurrentTestId
                if (acceptedId) {
                    if (isRunning.value && !event.ip.isNullOrBlank()) {
                        _ipResultText.value = event.ip
                        ipRetryCount = 0
                        pendingIpRefreshJob?.cancel()
                        pendingIpRefreshJob = null
                    }
                } else {
                    LogUtil.w(message = "Dropped an exit-IP result for an unknown request id")
                }
            }

            is MainServiceEvent.MeasureConfigResult -> {
                val result = event.result
                if (result != null) {
                    if (acceptsTestEvent(result.testId)) {
                        notifyListChanged(getPosition(result.guid))
                        _testProgress.value = TestProgressInfo(
                            guid = result.guid,
                            delayMillis = result.delayMillis,
                            current = activeTestCompleted,
                            total = activeTestTotal,
                        )
                    }
                } else {
                    notifyListChanged(getPosition(event.rawGuid.orEmpty()))
                }
            }

            is MainServiceEvent.MeasureConfigNotify -> {
                val progress = event.progress
                if (progress != null) {
                    if (acceptsTestEvent(progress.testId)) {
                        activeTestCompleted = maxOf(activeTestCompleted, progress.completed)
                        activeTestTotal = maxOf(activeTestTotal, progress.total)
                        _testProgress.value = TestProgressInfo(
                            guid = "",
                            delayMillis = -1L,
                            current = activeTestCompleted,
                            total = activeTestTotal,
                        )
                    }
                }
            }

            is MainServiceEvent.MeasureConfigFinish -> {
                val summary = event.summary
                if (summary != null) {
                    if (!acceptsTestEvent(summary.testId)) return
                    activeTestId = null
                    _testProgress.value = null
                    onTestsFinished(summary.cancelled)
                } else {
                    if (event.requestId.isNotEmpty() && event.requestId != activeTestId) return
                    activeTestId = null
                    _testProgress.value = null
                    onTestsFinished()
                }
            }

            is MainServiceEvent.CountryCodeSuccess -> {
                if (event.requestId == activeCountryCodeTestId) {
                    _updateListItemEvent.tryEmit(getPosition(event.guid))
                }
            }

            is MainServiceEvent.CountryCodeNotify -> {
                if (event.requestId == activeCountryCodeTestId) {
                    event.info?.let { _countryCodeProgress.value = it }
                }
            }

            is MainServiceEvent.CountryCodeFinish -> {
                if (event.requestId == activeCountryCodeTestId) {
                    activeCountryCodeTestId = null
                    _countryCodeProgress.value = null
                }
            }

            is MainServiceEvent.TrafficUpdated -> {
                _updateListItemEvent.tryEmit(getPosition(event.guid))
            }

            is MainServiceEvent.TrafficSpeedUpdated -> {
                _trafficSpeedText.value = event.speedText
            }

            MainServiceEvent.SubUpdateFinish -> {
                _updateGroupOrderEvent.tryEmit(Unit)
            }
        }
    }

    private fun acceptsTestEvent(testId: String): Boolean =
        testId.isEmpty() || testId == activeTestId

    companion object {
        private const val IP_RETRY_DELAY_MS = 3_000L
        private const val RESTART_WATCHDOG_TIMEOUT_MS = 15_000L
    }
}
