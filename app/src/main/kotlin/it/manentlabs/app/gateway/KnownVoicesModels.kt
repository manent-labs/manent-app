// SPDX-License-Identifier: MIT

package it.manentlabs.app.gateway

import kotlinx.serialization.Serializable

/** What `GET /recordings/voices` says about recognising other people's voices. */
@Serializable
data class KnownVoicesStatus(
    /** `off`, `match`, or a newer value kept as sent. */
    val setting: String = SETTING_OFF,
    /** Whether the gateway's voice models are loaded; enrolling fails until they are. */
    val ready: Boolean = false,
    /** The speech an enrolment needs at least. */
    val minSpeechMs: Long = 20_000,
    val voices: List<KnownVoice> = emptyList(),
) {
    /** Whether the gateway looks for other people's voices in recordings, so enrolling makes sense. */
    val matching: Boolean get() = setting == SETTING_MATCH

    companion object {
        const val SETTING_OFF = "off"
        const val SETTING_MATCH = "match"
    }
}

/** One enrolled voice of someone the user records often. */
@Serializable
data class KnownVoice(
    val id: String,
    /** The linked person in Omnesis, or null when enrolled with a name only. */
    val personId: String? = null,
    /** The linked person's name or the given name; null when the linked person is no longer in Omnesis. */
    val name: String? = null,
    /** ISO-8601 instant. */
    val enrolledAt: String,
    val speechMs: Long = 0,
    /** False once the gateway's voice model changed: the voice must be enrolled again. */
    val current: Boolean = true,
) {
    /** The identity to send when enrolling this voice again in place, or null if none is known. */
    fun who(): KnownVoiceWho? = when {
        !personId.isNullOrBlank() -> KnownVoiceWho.Person(personId)
        !name.isNullOrBlank() -> KnownVoiceWho.Name(name)
        else -> null
    }
}

/** Who an enrolled voice belongs to, as sent to `POST /recordings/voices`. */
sealed interface KnownVoiceWho {
    /** A person in Omnesis (1 to 128 characters). */
    data class Person(val personId: String) : KnownVoiceWho

    /** A given name (trimmed, 1 to 120 characters). */
    data class Name(val name: String) : KnownVoiceWho

    companion object {
        const val MAX_NAME_LENGTH = 120
    }
}

/** Why the gateway turned a known-voice enrolment down, read from its error code. */
sealed interface KnownVoiceRefusal {
    /** Recognising other people's voices is switched off on the gateway. */
    data object Off : KnownVoiceRefusal

    /** The voice models are off or still downloading. */
    data object VoicesUnavailable : KnownVoiceRefusal

    /** The clip could not be decoded. */
    data object Unreadable : KnownVoiceRefusal

    /** Too little speech; the numbers are null when the gateway did not give them. */
    data class TooShort(val speechMs: Long?, val minSpeechMs: Long?) : KnownVoiceRefusal

    /** More than one voice, or too much of a second one. */
    data object SeveralVoices : KnownVoiceRefusal

    /** The voice was deleted, switched off, or enrolled again while the clip was being read. */
    data object Superseded : KnownVoiceRefusal

    companion object {
        /** The refusal [error] stands for, or null when it is some other failure. */
        fun of(error: GatewayError): KnownVoiceRefusal? {
            val server = error as? GatewayError.Server ?: return null
            return when (server.code) {
                "KNOWN_VOICES_OFF" -> Off
                "VOICES_UNAVAILABLE" -> VoicesUnavailable
                "VOICE_UNREADABLE" -> Unreadable
                "VOICE_TOO_SHORT" -> TooShort(server.detail.jsonLong("speechMs"), server.detail.jsonLong("minSpeechMs"))
                "VOICE_SEVERAL_VOICES" -> SeveralVoices
                "VOICE_SUPERSEDED" -> Superseded
                else -> null
            }
        }
    }
}
