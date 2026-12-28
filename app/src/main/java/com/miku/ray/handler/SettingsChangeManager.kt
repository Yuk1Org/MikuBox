package com.miku.ray.handler

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update

object SettingsChangeManager {
    private val _restartService = MutableStateFlow(false)
    private val _setupGroupTab = MutableStateFlow(false)
    private val _refreshDisplayPrefs = MutableStateFlow(false)

    fun makeRestartService() {
        _restartService.value = true
    }

    fun consumeRestartService(): Boolean = _restartService.getAndUpdate { false }

    fun makeSetupGroupTab() {
        _setupGroupTab.value = true
    }

    fun consumeSetupGroupTab(): Boolean = _setupGroupTab.getAndUpdate { false }

    fun makeRefreshDisplayPrefs() {
        _refreshDisplayPrefs.value = true
    }

    fun consumeRefreshDisplayPrefs(): Boolean = _refreshDisplayPrefs.getAndUpdate { false }

    private val _uiCustomizationChanged = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val uiCustomizationChanged: SharedFlow<Unit> = _uiCustomizationChanged

    fun notifyUiCustomizationChanged() {
        _uiCustomizationChanged.tryEmit(Unit)
    }

    private val _recreateVersion = MutableStateFlow(0L)
    val recreateVersion: StateFlow<Long> = _recreateVersion

    fun requestRecreate() {
        _recreateVersion.update { it + 1 }
    }
}
