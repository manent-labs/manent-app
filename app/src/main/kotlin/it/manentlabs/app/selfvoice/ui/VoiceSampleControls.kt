// SPDX-License-Identifier: MIT

package it.manentlabs.app.selfvoice.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import it.manentlabs.app.R
import it.manentlabs.app.selfvoice.SampleLength
import it.manentlabs.app.ui.theme.ChoiceChip
import it.manentlabs.app.ui.theme.Eyebrow
import it.manentlabs.app.ui.theme.Fine
import it.manentlabs.app.ui.theme.Manent
import it.manentlabs.app.ui.theme.ManentText
import it.manentlabs.app.ui.theme.Panel
import it.manentlabs.app.ui.theme.PrimaryButton
import it.manentlabs.app.ui.theme.StatusLine
import it.manentlabs.app.ui.theme.StatusTone
import it.manentlabs.app.ui.theme.TextAction
import it.manentlabs.app.wearable.RecordingInput

/** The wearable and the phone to choose from, while the wearable is linked. */
class InputPick(val current: RecordingInput, val wearableName: String, val onPick: (RecordingInput) -> Unit)

/** The passage box, input selector, timer, and record/stop/send controls shared by voice-enrolment screens. */
@Composable
fun VoiceSampleControls(
    minSpeechMs: Long,
    recordingElapsedMs: Long?,
    sending: Boolean,
    recordLabel: String,
    recordEnabled: Boolean,
    micBusy: Boolean,
    inputs: InputPick?,
    inputHint: String,
    onRecord: () -> Unit,
    onStop: () -> Unit,
    onCancel: () -> Unit,
) {
    Panel {
        Text(stringResource(R.string.self_voice_passage), style = MaterialTheme.typography.bodyLarge, color = Manent.colors.ink)
    }
    when {
        recordingElapsedMs != null -> {
            StatusLine(stringResource(R.string.self_voice_recording), StatusTone.Live)
            Row(verticalAlignment = Alignment.Bottom) {
                Text(SampleLength.clock(recordingElapsedMs), style = ManentText.figure, color = Manent.colors.ink)
                Spacer(Modifier.width(12.dp))
                val reached = SampleLength.longEnough(recordingElapsedMs, minSpeechMs)
                Fine(
                    stringResource(R.string.self_voice_at_least, SampleLength.clock(minSpeechMs)),
                    Modifier.padding(bottom = 8.dp),
                    color = if (reached) Manent.colors.success else Manent.colors.muted,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                PrimaryButton(stringResource(R.string.self_voice_stop_send), onStop)
                Spacer(Modifier.width(20.dp))
                TextAction(stringResource(R.string.self_voice_cancel), onCancel)
            }
        }
        sending -> PrimaryButton(stringResource(R.string.self_voice_sending), {}, enabled = false)
        else -> {
            if (inputs != null) InputChips(inputs, inputHint)
            PrimaryButton(recordLabel, onRecord, enabled = recordEnabled)
            if (micBusy) Fine(stringResource(R.string.self_voice_mic_busy), color = Manent.colors.warning)
        }
    }
}

@Composable
private fun InputChips(pick: InputPick, hint: String) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Eyebrow(stringResource(R.string.self_voice_input_label))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ChoiceChip(pick.wearableName, pick.current == RecordingInput.WEARABLE, { pick.onPick(RecordingInput.WEARABLE) })
            ChoiceChip(stringResource(R.string.self_voice_input_phone), pick.current == RecordingInput.PHONE, { pick.onPick(RecordingInput.PHONE) })
        }
        Fine(hint)
    }
}

/** A dismissible status or error line announced politely to assistive services. */
@Composable
fun VoiceNoticeLine(text: String, good: Boolean, onDismiss: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Fine(text, color = if (good) Manent.colors.success else Manent.colors.danger)
        }
        Spacer(Modifier.width(8.dp))
        TextAction(stringResource(R.string.self_voice_dismiss), onDismiss)
    }
}
