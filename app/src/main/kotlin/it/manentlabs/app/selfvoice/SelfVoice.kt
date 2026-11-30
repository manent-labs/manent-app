// SPDX-License-Identifier: MIT

package it.manentlabs.app.selfvoice

import it.manentlabs.app.gateway.Gateway
import it.manentlabs.app.gateway.GatewayApi
import it.manentlabs.app.gateway.GatewayError
import it.manentlabs.app.gateway.SelfVoiceRefusal
import it.manentlabs.app.gateway.SelfVoiceStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** What the app knows about the gateway's copy of the user's voice. */
sealed interface SelfVoiceCheck {
    data object NotPaired : SelfVoiceCheck

    /** Not asked yet for the current pairing. */
    data object Checking : SelfVoiceCheck

    /** The gateway has no such route (an older one), or this pairing may not use it. */
    data object Unsupported : SelfVoiceCheck

    data class Failed(val error: GatewayError) : SelfVoiceCheck

    data class Answered(val status: SelfVoiceStatus) : SelfVoiceCheck
}

/** How sending a voice sample ended. */
sealed interface EnrolOutcome {
    data class Enrolled(val status: SelfVoiceStatus) : EnrolOutcome

    data class Refused(val refusal: SelfVoiceRefusal) : EnrolOutcome

    data class Failed(val error: GatewayError) : EnrolOutcome

    data object NotPaired : EnrolOutcome
}

/**
 * The user's own voice on the paired gateway, which uses it to tell them
 * apart in recordings made with this phone. Home and the voice screen share
 * this one view of it, so an enrolment shows everywhere at once.
 */
@Singleton
class SelfVoice @Inject constructor(private val gateway: Gateway) {
    /** The last answer and the pairing it belongs to. */
    private data class Known(val api: GatewayApi?, val check: SelfVoiceCheck)

    private val known = MutableStateFlow(Known(null, SelfVoiceCheck.Checking))

    /** The state for the current pairing; an answer for an earlier one never shows. */
    val check: Flow<SelfVoiceCheck> = combine(gateway.api, known) { api, last ->
        when {
            api == null -> SelfVoiceCheck.NotPaired
            last.api === api -> last.check
            else -> SelfVoiceCheck.Checking
        }
    }

    /** Asks the gateway again. Failures end up in [check], never thrown. */
    suspend fun refresh() {
        val api = gateway.api.value ?: return
        val answer = try {
            SelfVoiceCheck.Answered(api.selfVoice())
        } catch (e: GatewayError) {
            if (e is GatewayError.NotFound || e is GatewayError.Forbidden) SelfVoiceCheck.Unsupported else SelfVoiceCheck.Failed(e)
        }
        known.value = Known(api, answer)
    }

    /** Sends [audio], an m4a of the user reading aloud alone, as their voice. */
    suspend fun enrol(audio: File): EnrolOutcome {
        val api = gateway.api.value ?: return EnrolOutcome.NotPaired
        return try {
            val status = api.enrolSelfVoice(audio)
            known.value = Known(api, SelfVoiceCheck.Answered(status))
            EnrolOutcome.Enrolled(status)
        } catch (e: GatewayError) {
            val refusal = SelfVoiceRefusal.of(e)
            // These say the gateway's state changed under us: show the new one.
            if (refusal == SelfVoiceRefusal.Off || refusal == SelfVoiceRefusal.Superseded ||
                refusal == SelfVoiceRefusal.VoicesUnavailable
            ) {
                refresh()
            }
            if (refusal != null) EnrolOutcome.Refused(refusal) else EnrolOutcome.Failed(e)
        }
    }

    /** Deletes the enrolled voice; returns the failure, or null when it is gone. */
    suspend fun delete(): GatewayError? {
        val api = gateway.api.value ?: return null
        try {
            api.deleteSelfVoice()
        } catch (e: GatewayError) {
            if (e !is GatewayError.NotFound) return e
        }
        known.update { last ->
            val status = (last.check as? SelfVoiceCheck.Answered)?.status?.takeIf { last.api === api }
            if (status != null) Known(api, SelfVoiceCheck.Answered(status.copy(profile = null))) else last
        }
        refresh()
        return null
    }
}
