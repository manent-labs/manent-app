// SPDX-License-Identifier: MIT

package it.manentlabs.app.selfvoice.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import it.manentlabs.app.R
import it.manentlabs.app.gateway.SelfVoiceRefusal
import it.manentlabs.app.gateway.SelfVoiceStatus
import it.manentlabs.app.gateway.ui.GatewayText
import it.manentlabs.app.selfvoice.SampleLength
import it.manentlabs.app.ui.theme.StatusTone

/** The one-word state of the user's voice, for Home and the voice screen. */
internal object SelfVoiceState {
    fun of(status: SelfVoiceStatus): Pair<Int, StatusTone> {
        val profile = status.profile
        return when {
            !status.ready -> R.string.self_voice_state_not_ready to StatusTone.Warning
            profile == null -> R.string.self_voice_state_missing to StatusTone.Warning
            !profile.current -> R.string.self_voice_state_stale to StatusTone.Warning
            else -> R.string.self_voice_state_enrolled to StatusTone.Good
        }
    }
}

/** The user's words for what happened to a sample. */
internal object SelfVoiceText {
    @Composable
    fun notice(notice: Notice): String = when (notice) {
        Notice.Enrolled -> stringResource(R.string.self_voice_done)
        Notice.Deleted -> stringResource(R.string.self_voice_deleted)
        is Notice.Refused -> refusal(notice.refusal)
        is Notice.SendFailed -> stringResource(R.string.self_voice_err_send, GatewayText.error(notice.error))
        is Notice.DeleteFailed -> stringResource(R.string.self_voice_err_delete, GatewayText.error(notice.error))
        is Notice.TooShortHere -> stringResource(
            R.string.self_voice_too_short_here,
            (notice.elapsedMs / 1000).toInt(),
            SampleLength.seconds(notice.minSpeechMs).toInt(),
        )
        Notice.MicFailed -> stringResource(R.string.self_voice_mic_failed)
        Notice.WearableFailed -> stringResource(R.string.self_voice_wearable_failed)
        Notice.MicDenied -> stringResource(R.string.self_voice_mic_denied)
        Notice.NotPaired -> stringResource(R.string.self_voice_not_paired)
    }

    @Composable
    private fun refusal(refusal: SelfVoiceRefusal): String = when (refusal) {
        SelfVoiceRefusal.Off -> stringResource(R.string.self_voice_err_off)
        SelfVoiceRefusal.VoicesUnavailable -> stringResource(R.string.self_voice_err_unavailable)
        SelfVoiceRefusal.Unreadable -> stringResource(R.string.self_voice_err_unreadable)
        is SelfVoiceRefusal.TooShort -> {
            val heard = refusal.speechMs
            val needed = refusal.minSpeechMs
            if (heard != null && needed != null) {
                stringResource(R.string.self_voice_err_too_short, SampleLength.seconds(heard).toInt(), SampleLength.seconds(needed).toInt())
            } else {
                stringResource(R.string.self_voice_err_too_short_plain)
            }
        }
        SelfVoiceRefusal.SeveralVoices -> stringResource(R.string.self_voice_err_several)
        SelfVoiceRefusal.Superseded -> stringResource(R.string.self_voice_err_superseded)
    }
}
