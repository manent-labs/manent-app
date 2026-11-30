// SPDX-License-Identifier: MIT

package it.manentlabs.app.gateway

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/** What `GET /recordings/self-voice` says about recognising the user's own voice. */
@Serializable
data class SelfVoiceStatus(
    /** `off`, `match`, or a newer value kept as sent. */
    val setting: String = SETTING_OFF,
    /** Whether the gateway's voice models are loaded; enrolling fails until they are. */
    val ready: Boolean = false,
    /** The speech an enrolment needs at least. */
    val minSpeechMs: Long = 20_000,
    val profile: SelfVoiceProfile? = null,
) {
    /** Whether the gateway looks for the user's voice in recordings, so enrolling makes sense. */
    val matching: Boolean get() = setting == SETTING_MATCH

    companion object {
        const val SETTING_OFF = "off"
        const val SETTING_MATCH = "match"
    }
}

/** The voice the gateway holds for the user. */
@Serializable
data class SelfVoiceProfile(
    /** ISO-8601 instant. */
    val enrolledAt: String,
    val speechMs: Long = 0,
    /** False once the gateway's voice model changed: the voice must be enrolled again. */
    val current: Boolean = true,
)

/** Why the gateway turned an enrolment down, read from its error code. */
sealed interface SelfVoiceRefusal {
    /** Recognising the user's voice is switched off on the gateway. */
    data object Off : SelfVoiceRefusal

    /** The voice models are off or still downloading. */
    data object VoicesUnavailable : SelfVoiceRefusal

    /** The clip could not be decoded. */
    data object Unreadable : SelfVoiceRefusal

    /** Too little speech; the numbers are null when the gateway did not give them. */
    data class TooShort(val speechMs: Long?, val minSpeechMs: Long?) : SelfVoiceRefusal

    /** More than one voice, or too much of a second one. */
    data object SeveralVoices : SelfVoiceRefusal

    /** The voice was deleted or the feature switched off while the clip was being read. */
    data object Superseded : SelfVoiceRefusal

    companion object {
        /** The refusal [error] stands for, or null when it is some other failure. */
        fun of(error: GatewayError): SelfVoiceRefusal? {
            val server = error as? GatewayError.Server ?: return null
            return when (server.code) {
                "SELF_VOICE_OFF" -> Off
                "VOICES_UNAVAILABLE" -> VoicesUnavailable
                "SELF_VOICE_UNREADABLE" -> Unreadable
                "SELF_VOICE_TOO_SHORT" -> TooShort(server.detail.number("speechMs"), server.detail.number("minSpeechMs"))
                "SELF_VOICE_SEVERAL_VOICES" -> SeveralVoices
                "SELF_VOICE_SUPERSEDED" -> Superseded
                else -> null
            }
        }

        private fun JsonObject?.number(key: String): Long? =
            (this?.get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.let { it.longOrNull ?: it.content.toDoubleOrNull()?.toLong() }
    }
}
