// SPDX-License-Identifier: MIT

package it.manentlabs.app.gateway.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import it.manentlabs.app.gateway.Gateway
import it.manentlabs.app.gateway.KnownVoicesStatus
import it.manentlabs.app.gateway.PairedGateway
import it.manentlabs.app.gateway.SelfVoiceStatus
import it.manentlabs.app.gateway.StatusLine
import it.manentlabs.app.knownvoices.KnownVoices
import it.manentlabs.app.knownvoices.KnownVoicesCheck
import it.manentlabs.app.selfvoice.SelfVoice
import it.manentlabs.app.selfvoice.SelfVoiceCheck
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import javax.inject.Inject

/** The Omnesis card: the pairing, its status line, enrolled voices, and checking or disconnecting. */
@HiltViewModel
class GatewayCardViewModel @Inject constructor(
    private val gateway: Gateway,
    private val selfVoice: SelfVoice,
    private val knownVoices: KnownVoices,
) : ViewModel() {
    val paired: StateFlow<PairedGateway?> = gateway.paired

    val statusLine: StateFlow<StatusLine> = gateway.status.map(StatusLine::of)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_DELAY_MS), StatusLine.of(gateway.status.value))

    /** The user's voice on the gateway, only while the gateway looks for it in recordings. */
    val selfVoiceStatus: StateFlow<SelfVoiceStatus?> = selfVoice.check
        .map { check -> (check as? SelfVoiceCheck.Answered)?.status?.takeIf { it.matching } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_DELAY_MS), null)

    /** Other people's voices on the gateway, only while the gateway looks for them in recordings. */
    val knownVoicesStatus: StateFlow<KnownVoicesStatus?> = knownVoices.check
        .map { check -> (check as? KnownVoicesCheck.Answered)?.status?.takeIf { it.matching } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_DELAY_MS), null)

    init {
        // Every new pairing (and the one found at startup) is checked once.
        viewModelScope.launch {
            gateway.paired.filterNotNull().distinctUntilChanged().collect { refresh() }
        }
    }

    fun check() {
        viewModelScope.launch { refresh() }
    }

    private suspend fun refresh() {
        gateway.refreshStatus()
        supervisorScope {
            launch { selfVoice.refresh() }
            launch { knownVoices.refresh() }
        }
    }

    fun disconnect() {
        viewModelScope.launch { gateway.unpair() }
    }

    private companion object {
        const val STOP_DELAY_MS = 5_000L
    }
}
