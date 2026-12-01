// SPDX-License-Identifier: MIT

package it.manentlabs.app.knownvoices.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import it.manentlabs.app.R
import it.manentlabs.app.gateway.KnownVoiceRefusal
import it.manentlabs.app.gateway.KnownVoicesStatus
import it.manentlabs.app.gateway.ui.GatewayText
import it.manentlabs.app.selfvoice.SampleLength
import it.manentlabs.app.ui.theme.StatusTone

/** Summary state of enrolled voices, for Home and the known-voices screen. */
internal object KnownVoicesState {
    @Composable
    fun of(status: KnownVoicesStatus): Pair<String, StatusTone> {
        val staleCount = status.voices.count { !it.current }
        return when {
            !status.ready -> stringResource(R.string.self_voice_state_not_ready) to StatusTone.Warning
            status.voices.isEmpty() -> stringResource(R.string.known_voices_state_empty) to StatusTone.Idle
            staleCount > 0 -> pluralStringResource(R.plurals.known_voices_state_stale_count, staleCount, staleCount) to StatusTone.Warning
            else -> pluralStringResource(R.plurals.known_voices_state_count, status.voices.size, status.voices.size) to StatusTone.Good
        }
    }
}

/** The user's words for what happened to a known-voice action. */
internal object KnownVoicesText {
    @Composable
    fun notice(notice: KnownVoicesNotice): String = when (notice) {
        is KnownVoicesNotice.Enrolled -> {
            val name = notice.displayName?.takeIf { it.isNotBlank() }
            if (name != null) stringResource(R.string.known_voices_done, name) else stringResource(R.string.known_voices_done_plain)
        }
        KnownVoicesNotice.Deleted -> stringResource(R.string.known_voices_deleted)
        is KnownVoicesNotice.Refused -> refusal(notice.refusal)
        KnownVoicesNotice.VoiceNotFound -> stringResource(R.string.known_voices_err_not_found)
        is KnownVoicesNotice.SendFailed -> stringResource(R.string.self_voice_err_send, GatewayText.error(notice.error))
        is KnownVoicesNotice.DeleteFailed -> stringResource(R.string.self_voice_err_delete, GatewayText.error(notice.error))
        is KnownVoicesNotice.TooShortHere -> stringResource(
            R.string.known_voices_too_short_here,
            (notice.elapsedMs / 1000).toInt(),
            SampleLength.seconds(notice.minSpeechMs).toInt(),
        )
        KnownVoicesNotice.MicFailed -> stringResource(R.string.self_voice_mic_failed)
        KnownVoicesNotice.WearableFailed -> stringResource(R.string.self_voice_wearable_failed)
        KnownVoicesNotice.MicDenied -> stringResource(R.string.known_voices_mic_denied)
        KnownVoicesNotice.NotPaired -> stringResource(R.string.self_voice_not_paired)
    }

    @Composable
    private fun refusal(refusal: KnownVoiceRefusal): String = when (refusal) {
        KnownVoiceRefusal.Off -> stringResource(R.string.known_voices_err_off)
        KnownVoiceRefusal.VoicesUnavailable -> stringResource(R.string.self_voice_err_unavailable)
        KnownVoiceRefusal.Unreadable -> stringResource(R.string.self_voice_err_unreadable)
        is KnownVoiceRefusal.TooShort -> {
            val heard = refusal.speechMs
            val needed = refusal.minSpeechMs
            if (heard != null && needed != null) {
                stringResource(R.string.self_voice_err_too_short, SampleLength.seconds(heard).toInt(), SampleLength.seconds(needed).toInt())
            } else {
                stringResource(R.string.self_voice_err_too_short_plain)
            }
        }
        KnownVoiceRefusal.SeveralVoices -> stringResource(R.string.known_voices_err_several)
        KnownVoiceRefusal.Superseded -> stringResource(R.string.known_voices_err_superseded)
    }
}
