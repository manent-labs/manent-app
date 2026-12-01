// SPDX-License-Identifier: MIT

package it.manentlabs.app.selfvoice.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import it.manentlabs.app.R
import it.manentlabs.app.gateway.SelfVoiceStatus
import it.manentlabs.app.gateway.ui.GatewayText
import it.manentlabs.app.recording.RecordingDates
import it.manentlabs.app.selfvoice.SampleLength
import it.manentlabs.app.selfvoice.SelfVoiceCheck
import it.manentlabs.app.ui.theme.Fine
import it.manentlabs.app.ui.theme.Manent
import it.manentlabs.app.ui.theme.ManentPage
import it.manentlabs.app.ui.theme.SecondaryButton
import it.manentlabs.app.ui.theme.Section
import it.manentlabs.app.ui.theme.StatusLine
import it.manentlabs.app.ui.theme.StatusTone
import it.manentlabs.app.ui.theme.TextAction
import it.manentlabs.app.wearable.RecordingInput
import java.time.Instant
import java.time.ZoneId

/**
 * "Your voice": the user reads a passage aloud and the clip goes to the
 * gateway, which then recognises them in recordings made with this phone.
 */
@Composable
fun SelfVoiceScreen(onBack: () -> Unit, viewModel: SelfVoiceViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val check by viewModel.check.collectAsStateWithLifecycle()
    val take by viewModel.take.collectAsStateWithLifecycle()
    val notice by viewModel.notice.collectAsStateWithLifecycle()
    val micBusy by viewModel.micBusy.collectAsStateWithLifecycle()
    val input by viewModel.input.collectAsStateWithLifecycle()
    val wearableReady by viewModel.wearableReady.collectAsStateWithLifecycle()
    var confirmDelete by rememberSaveable { mutableStateOf(false) }

    // Leaving the screen drops a sample half read: it would go on recording unseen.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { viewModel.cancel() }

    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) viewModel.record() else viewModel.micDenied()
    }
    val onRecord = {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (granted || !viewModel.needsMicrophone) viewModel.record() else microphone.launch(Manifest.permission.RECORD_AUDIO)
    }

    ManentPage(title = stringResource(R.string.self_voice_screen_title), onBack = onBack) {
        val status = (check as? SelfVoiceCheck.Answered)?.status?.takeIf { it.matching }
        if (status == null) {
            Unavailable(check, viewModel::refresh)
            return@ManentPage
        }
        ProfileSection(status, take, onDelete = { confirmDelete = true })
        PassageSection(
            status = status,
            take = take,
            notice = notice,
            micBusy = micBusy && input == RecordingInput.PHONE,
            inputs = if (wearableReady) InputPick(input, viewModel.wearableName, viewModel::pickInput) else null,
            onRecord = onRecord,
            onStop = viewModel::stopAndSend,
            onCancel = viewModel::cancel,
            onDismiss = viewModel::dismiss,
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            shape = RoundedCornerShape(0.dp),
            containerColor = Manent.colors.paper,
            title = { Text(stringResource(R.string.self_voice_delete_title), color = Manent.colors.ink) },
            text = { Text(stringResource(R.string.self_voice_delete_body), color = Manent.colors.ink) },
            confirmButton = {
                TextAction(stringResource(R.string.self_voice_delete_confirm), {
                    confirmDelete = false
                    viewModel.delete()
                }, danger = true)
            },
            dismissButton = { TextAction(stringResource(R.string.self_voice_delete_keep), { confirmDelete = false }) },
        )
    }
}

/** Why there is nothing to enrol: no gateway, the feature off, an older gateway, or no answer. */
@Composable
private fun Unavailable(check: SelfVoiceCheck, onRetry: () -> Unit) {
    Section(1, stringResource(R.string.self_voice_label), stringResource(R.string.self_voice_title)) {
        when (check) {
            SelfVoiceCheck.Checking -> StatusLine(stringResource(R.string.self_voice_checking), StatusTone.Idle)
            SelfVoiceCheck.NotPaired -> Fine(stringResource(R.string.self_voice_not_paired))
            SelfVoiceCheck.Unsupported -> Fine(stringResource(R.string.self_voice_unsupported))
            is SelfVoiceCheck.Answered -> Fine(stringResource(R.string.self_voice_off))
            is SelfVoiceCheck.Failed -> {
                Fine(stringResource(R.string.self_voice_check_failed, GatewayText.error(check.error)), color = Manent.colors.danger)
            }
        }
        if (check !is SelfVoiceCheck.Checking && check !is SelfVoiceCheck.NotPaired) {
            SecondaryButton(stringResource(R.string.self_voice_retry), onRetry)
        }
    }
}

@Composable
private fun ProfileSection(status: SelfVoiceStatus, take: Take, onDelete: () -> Unit) {
    val profile = status.profile
    Section(
        number = 1,
        label = stringResource(R.string.self_voice_label),
        title = stringResource(R.string.self_voice_title),
        lede = stringResource(R.string.self_voice_lede),
    ) {
        val (word, tone) = SelfVoiceState.of(status)
        StatusLine(stringResource(word), tone)
        if (profile != null) {
            val locale = LocalConfiguration.current.locales[0]
            val enrolled = runCatching { Instant.parse(profile.enrolledAt) }.getOrNull()
                ?.let { RecordingDates.format(it, ZoneId.systemDefault(), locale) } ?: profile.enrolledAt
            Fine(stringResource(R.string.self_voice_enrolled_on, enrolled, SampleLength.seconds(profile.speechMs).toInt()))
            if (!profile.current) Fine(stringResource(R.string.self_voice_stale), color = Manent.colors.warning)
        } else {
            Fine(stringResource(R.string.self_voice_none))
        }
        if (!status.ready) Fine(stringResource(R.string.self_voice_not_ready), color = Manent.colors.warning)
        if (profile != null) {
            if (take == Take.Deleting) {
                StatusLine(stringResource(R.string.self_voice_deleting), StatusTone.Idle)
            } else {
                TextAction(stringResource(R.string.self_voice_delete), onDelete, enabled = take == Take.Idle, danger = true)
            }
        }
    }
}

@Composable
private fun PassageSection(
    status: SelfVoiceStatus,
    take: Take,
    notice: Notice?,
    micBusy: Boolean,
    inputs: InputPick?,
    onRecord: () -> Unit,
    onStop: () -> Unit,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
) {
    val minSeconds = SampleLength.seconds(status.minSpeechMs).toInt()
    Section(2, stringResource(R.string.self_voice_read_label), stringResource(R.string.self_voice_read_title)) {
        Fine(stringResource(R.string.self_voice_read_hint, minSeconds))
        VoiceSampleControls(
            minSpeechMs = status.minSpeechMs,
            recordingElapsedMs = (take as? Take.Recording)?.elapsedMs,
            sending = take == Take.Sending,
            recordLabel = stringResource(if (status.profile != null) R.string.self_voice_record_again else R.string.self_voice_record),
            recordEnabled = take == Take.Idle && status.ready && !micBusy,
            micBusy = micBusy,
            inputs = inputs,
            inputHint = stringResource(R.string.self_voice_input_hint),
            onRecord = onRecord,
            onStop = onStop,
            onCancel = onCancel,
        )
        if (notice != null) {
            val good = notice == Notice.Enrolled || notice == Notice.Deleted
            VoiceNoticeLine(SelfVoiceText.notice(notice), good, onDismiss)
        }
    }
}
