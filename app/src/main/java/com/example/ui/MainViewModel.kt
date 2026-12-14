package com.example.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.PulseQueueApp
import com.example.data.AutomationConfig
import com.example.data.db.ActionLog
import com.example.engine.EngineState
import com.example.network.SessionInfo
import com.example.network.TestResult
import com.example.service.AutomationService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed class IgVerifyUiState {
    data object Idle : IgVerifyUiState()
    data object Verifying : IgVerifyUiState()
    data class Verified(val username: String, val followingCount: Int) : IgVerifyUiState()
    data class Error(val message: String) : IgVerifyUiState()
}

sealed class PrTestUiState {
    data object Idle : PrTestUiState()
    data object Testing : PrTestUiState()
    data class Success(val serviceCount: Int, val latencyMs: Long) : PrTestUiState()
    data class Failure(val displayText: String) : PrTestUiState()
}

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as PulseQueueApp).container
    private val configRepo = container.configRepository
    private val dao = container.taskQueueDao
    private val igClient = container.igClient
    private val prClient = container.prClient
    private val engine = container.automationEngine

    val configState: StateFlow<AutomationConfig> = configRepo.configState
    val engineState: StateFlow<EngineState> = engine.state
    val tokenInvalidFlag: StateFlow<Boolean> = engine.tokenInvalidFlag

    val recentLogs: StateFlow<List<ActionLog>> = dao.observeRecentLogs(20)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allLogs: StateFlow<List<ActionLog>> = dao.observeAllLogs()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val followedCount: StateFlow<Int> = dao.observeFollowedTotalCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val unfollowedCount: StateFlow<Int> = dao.observeUnfollowedTotalCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val failedCount: StateFlow<Int> = dao.observeFailedCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val queueSize: StateFlow<Int> = dao.observePendingCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    private val _igVerifyState = MutableStateFlow<IgVerifyUiState>(IgVerifyUiState.Idle)
    val igVerifyState: StateFlow<IgVerifyUiState> = _igVerifyState.asStateFlow()

    private val _setupPrTestState = MutableStateFlow<PrTestUiState>(PrTestUiState.Idle)
    val setupPrTestState: StateFlow<PrTestUiState> = _setupPrTestState.asStateFlow()

    private val _sheetPrTestState = MutableStateFlow<PrTestUiState>(PrTestUiState.Idle)
    val sheetPrTestState: StateFlow<PrTestUiState> = _sheetPrTestState.asStateFlow()

    fun verifyInstagramCookie(cookieHeader: String) {
        viewModelScope.launch {
            _igVerifyState.value = IgVerifyUiState.Verifying
            configRepo.setIgCookieHeader(cookieHeader)
            when (val result = igClient.verifySession()) {
                is SessionInfo.Valid -> {
                    configRepo.setIgSessionMeta(result.username, result.followingCount)
                    _igVerifyState.value = IgVerifyUiState.Verified(result.username, result.followingCount)
                }
                is SessionInfo.Error -> {
                    _igVerifyState.value = IgVerifyUiState.Error("${result.code.name}: ${result.message}")
                }
            }
        }
    }

    fun testPrSocialFromSetup(baseUrl: String, token: String) {
        testPrSocial(baseUrl, token, _setupPrTestState)
    }

    fun testPrSocialFromSheet(baseUrl: String, token: String) {
        testPrSocial(baseUrl, token, _sheetPrTestState)
    }

    fun resetSheetTestState() {
        _sheetPrTestState.value = PrTestUiState.Idle
    }

    private fun testPrSocial(
        baseUrl: String,
        token: String,
        target: MutableStateFlow<PrTestUiState>,
    ) {
        viewModelScope.launch {
            target.value = PrTestUiState.Testing
            when (val res = prClient.testConnection(baseUrl, token, configState.value.parsedExtraHeaders())) {
                is TestResult.Success -> {
                    target.value = PrTestUiState.Success(res.serviceCount, res.latencyMs)
                }
                is TestResult.Failure -> {
                    val codePart = res.errorCode?.name ?: res.errorMessage
                    val httpPart = if (res.httpCode > 0) " · HTTP ${res.httpCode}" else ""
                    target.value = PrTestUiState.Failure("✘ $codePart$httpPart")
                }
            }
        }
    }

    fun saveApiConfig(baseUrl: String, token: String, onSaved: () -> Unit = {}) {
        viewModelScope.launch {
            configRepo.setPrApiConfig(baseUrl, token)
            onSaved()
        }
    }

    fun saveFullSetup(
        cookieHeader: String,
        baseUrl: String,
        token: String,
        followThreshold: Int,
        followDelayMinMs: Long,
        followDelayMaxMs: Long,
        unfollowDelayMinMs: Long,
        unfollowDelayMaxMs: Long,
        onComplete: () -> Unit,
    ) {
        viewModelScope.launch {
            configRepo.setIgCookieHeader(cookieHeader)
            configRepo.setPrApiConfig(baseUrl, token)
            val current = configState.value
            configRepo.setAutomationParams(
                followThreshold = followThreshold,
                followDelayMinMs = followDelayMinMs,
                followDelayMaxMs = followDelayMaxMs,
                unfollowDelayMinMs = unfollowDelayMinMs,
                unfollowDelayMaxMs = unfollowDelayMaxMs,
                hourlyFollowLimit = current.hourlyFollowLimit,
                dailyFollowLimit = current.dailyFollowLimit,
                onlyUnfollowSelfFollowed = current.onlyUnfollowSelfFollowed,
            )
            onComplete()
        }
    }

    fun startAutomation() {
        AutomationService.startService(getApplication())
    }

    fun pauseAutomation() {
        AutomationService.pauseService(getApplication())
    }

    fun resumeAutomation() {
        AutomationService.resumeService(getApplication())
    }

    fun stopAutomation() {
        AutomationService.stopService(getApplication())
    }

    fun clearQueue() {
        viewModelScope.launch {
            dao.clearQueue()
        }
    }
}
