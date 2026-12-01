// SPDX-License-Identifier: MIT

package it.manentlabs.app.knownvoices

import it.manentlabs.app.gateway.Gateway
import it.manentlabs.app.gateway.GatewayApi
import it.manentlabs.app.gateway.GatewayError
import it.manentlabs.app.gateway.GatewayPerson
import it.manentlabs.app.gateway.KnownVoice
import it.manentlabs.app.gateway.KnownVoiceRefusal
import it.manentlabs.app.gateway.KnownVoiceWho
import it.manentlabs.app.gateway.KnownVoicesStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** What the app knows about other people's voices on the gateway. */
sealed interface KnownVoicesCheck {
    data object NotPaired : KnownVoicesCheck

    /** Not asked yet for the current pairing. */
    data object Checking : KnownVoicesCheck

    /** The gateway has no such route (an older one), or this pairing may not use it. */
    data object Unsupported : KnownVoicesCheck

    data class Failed(val error: GatewayError) : KnownVoicesCheck

    data class Answered(val status: KnownVoicesStatus) : KnownVoicesCheck
}

/** How sending a known-voice sample ended. */
sealed interface KnownVoiceEnrolOutcome {
    data class Enrolled(val voice: KnownVoice) : KnownVoiceEnrolOutcome

    data class Refused(val refusal: KnownVoiceRefusal) : KnownVoiceEnrolOutcome

    data class Failed(val error: GatewayError) : KnownVoiceEnrolOutcome

    data object NotPaired : KnownVoiceEnrolOutcome
}

/** How looking up people in Omnesis ended. */
sealed interface PeopleSearchOutcome {
    data class Found(val people: List<GatewayPerson>) : PeopleSearchOutcome

    /** This pairing lacks `read` scope; fall back to typing a name. */
    data object Forbidden : PeopleSearchOutcome

    data class Failed(val error: GatewayError) : PeopleSearchOutcome

    data object NotPaired : PeopleSearchOutcome
}

/**
 * Other people's voices on the paired gateway, which uses them to recognise
 * people the user records often. Home and the voices screen share this one
 * view of them, so additions, re-enrolments and deletions show everywhere at once.
 */
@Singleton
class KnownVoices internal constructor(private val apiFlow: StateFlow<GatewayApi?>) {
    @Inject constructor(gateway: Gateway) : this(gateway.api)

    /** The last answer and the pairing it belongs to. */
    private data class Known(val api: GatewayApi?, val check: KnownVoicesCheck)

    private val known = MutableStateFlow(Known(null, KnownVoicesCheck.Checking))

    /** The state for the current pairing; an answer for an earlier one never shows. */
    val check: Flow<KnownVoicesCheck> = combine(apiFlow, known) { api, last ->
        when {
            api == null -> KnownVoicesCheck.NotPaired
            last.api === api -> last.check
            else -> KnownVoicesCheck.Checking
        }
    }

    /** Asks the gateway again. Failures end up in [check], never thrown. */
    suspend fun refresh() {
        val api = apiFlow.value ?: return
        val answer = try {
            KnownVoicesCheck.Answered(api.knownVoices())
        } catch (e: GatewayError) {
            if (e is GatewayError.NotFound || e is GatewayError.Forbidden) {
                KnownVoicesCheck.Unsupported
            } else {
                KnownVoicesCheck.Failed(e)
            }
        }
        known.value = Known(api, answer)
    }

    /**
     * Sends [audio], an m4a of [who] reading aloud alone, as their voice, or
     * enrols [voiceId] again in place.
     */
    suspend fun enrol(audio: File, who: KnownVoiceWho, voiceId: String? = null): KnownVoiceEnrolOutcome {
        val api = apiFlow.value ?: return KnownVoiceEnrolOutcome.NotPaired
        return try {
            val voice = api.enrolKnownVoice(audio, who, voiceId)
            var updated = false
            known.update { last ->
                val status = (last.check as? KnownVoicesCheck.Answered)?.status?.takeIf { last.api === api }
                if (status != null) {
                    updated = true
                    val exists = status.voices.any { it.id == voice.id }
                    val next = if (exists) {
                        status.voices.map { if (it.id == voice.id) voice else it }
                    } else {
                        status.voices + voice
                    }
                    Known(api, KnownVoicesCheck.Answered(status.copy(voices = next)))
                } else {
                    last
                }
            }
            if (!updated) refresh()
            KnownVoiceEnrolOutcome.Enrolled(voice)
        } catch (e: GatewayError) {
            val refusal = KnownVoiceRefusal.of(e)
            if (refusal == KnownVoiceRefusal.Off || refusal == KnownVoiceRefusal.Superseded ||
                refusal == KnownVoiceRefusal.VoicesUnavailable || e is GatewayError.NotFound
            ) {
                refresh()
            }
            if (refusal != null) KnownVoiceEnrolOutcome.Refused(refusal) else KnownVoiceEnrolOutcome.Failed(e)
        }
    }

    /** Deletes one enrolled voice; returns the failure, or null when it is gone. */
    suspend fun delete(voiceId: String): GatewayError? {
        val api = apiFlow.value ?: return null
        try {
            api.deleteKnownVoice(voiceId)
        } catch (e: GatewayError) {
            if (e !is GatewayError.NotFound) return e
        }
        known.update { last ->
            val status = (last.check as? KnownVoicesCheck.Answered)?.status?.takeIf { last.api === api }
            if (status != null) {
                Known(api, KnownVoicesCheck.Answered(status.copy(voices = status.voices.filterNot { it.id == voiceId })))
            } else {
                last
            }
        }
        refresh()
        return null
    }

    /** Searches people in Omnesis, filtering out the owner (`isSelf`). */
    suspend fun searchPeople(query: String): PeopleSearchOutcome {
        val api = apiFlow.value ?: return PeopleSearchOutcome.NotPaired
        return try {
            PeopleSearchOutcome.Found(api.searchPeople(query).filterNot { it.isSelf })
        } catch (_: GatewayError.Forbidden) {
            PeopleSearchOutcome.Forbidden
        } catch (e: GatewayError) {
            PeopleSearchOutcome.Failed(e)
        }
    }
}
