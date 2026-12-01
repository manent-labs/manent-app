// SPDX-License-Identifier: MIT

package it.manentlabs.app.knownvoices.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import it.manentlabs.app.gateway.GatewayPerson
import it.manentlabs.app.gateway.KnownVoice
import it.manentlabs.app.gateway.KnownVoiceWho
import it.manentlabs.app.gateway.KnownVoicesStatus
import it.manentlabs.app.gateway.ui.GatewayText
import it.manentlabs.app.knownvoices.KnownVoicesCheck
import it.manentlabs.app.recording.RecordingDates
import it.manentlabs.app.selfvoice.SampleLength
import it.manentlabs.app.selfvoice.ui.InputPick
import it.manentlabs.app.selfvoice.ui.VoiceNoticeLine
import it.manentlabs.app.selfvoice.ui.VoiceSampleControls
import it.manentlabs.app.ui.theme.ChoiceChip
import it.manentlabs.app.ui.theme.Field
import it.manentlabs.app.ui.theme.Fine
import it.manentlabs.app.ui.theme.Hairline
import it.manentlabs.app.ui.theme.Manent
import it.manentlabs.app.ui.theme.ManentPage
import it.manentlabs.app.ui.theme.PrimaryButton
import it.manentlabs.app.ui.theme.SecondaryButton
import it.manentlabs.app.ui.theme.Section
import it.manentlabs.app.ui.theme.StatusLine
import it.manentlabs.app.ui.theme.StatusTone
import it.manentlabs.app.ui.theme.TextAction
import it.manentlabs.app.wearable.RecordingInput
import java.time.Instant
import java.time.ZoneId

/**
 * "Other voices": manages and enrols voices of other people the user records
 * often, linked to a person in Omnesis or to a name.
 */
@Composable
fun KnownVoicesScreen(onBack: () -> Unit, viewModel: KnownVoicesViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val check by viewModel.check.collectAsStateWithLifecycle()
    val take by viewModel.take.collectAsStateWithLifecycle()
    val step by viewModel.step.collectAsStateWithLifecycle()
    val who by viewModel.who.collectAsStateWithLifecycle()
    val notice by viewModel.notice.collectAsStateWithLifecycle()
    val micBusy by viewModel.micBusy.collectAsStateWithLifecycle()
    val input by viewModel.input.collectAsStateWithLifecycle()
    val wearableReady by viewModel.wearableReady.collectAsStateWithLifecycle()
    var confirmDelete by remember { mutableStateOf<KnownVoice?>(null) }

    // Leaving the screen drops a sample half read: it would go on recording unseen.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { viewModel.cancelRecording() }

    val status = (check as? KnownVoicesCheck.Answered)?.status?.takeIf { it.matching }
    val inSubStep = status != null && step != KnownVoicesStep.List

    BackHandler(enabled = inSubStep) { viewModel.backFromStep() }

    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) viewModel.record() else viewModel.micDenied()
    }
    val onRecord = {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (granted || !viewModel.needsMicrophone) viewModel.record() else microphone.launch(Manifest.permission.RECORD_AUDIO)
    }

    ManentPage(
        title = stringResource(R.string.known_voices_screen_title),
        onBack = if (inSubStep) viewModel::backFromStep else onBack,
    ) {
        if (status == null) {
            Unavailable(check, viewModel::refresh)
            return@ManentPage
        }
        when (val current = step) {
            KnownVoicesStep.List -> VoicesListContent(
                status = status,
                take = take,
                notice = notice,
                onAdd = viewModel::startAdd,
                onReenrol = viewModel::startReenrol,
                onDelete = { confirmDelete = it },
                onDismiss = viewModel::dismissNotice,
            )
            KnownVoicesStep.PickWho -> PickWhoContent(
                status = status,
                form = who,
                onMode = viewModel::pickWhoMode,
                onQueryChange = viewModel::onQueryChange,
                onRetrySearch = viewModel::retryPeopleSearch,
                onPickPerson = viewModel::pickPerson,
                onNameChange = viewModel::onNameChange,
                onContinue = viewModel::confirmWho,
                onCancel = viewModel::backFromStep,
            )
            is KnownVoicesStep.ReadAloud -> ReadAloudContent(
                status = status,
                target = current.target,
                take = take,
                notice = notice,
                micBusy = micBusy && input == RecordingInput.PHONE,
                inputs = if (wearableReady) InputPick(input, viewModel.wearableName, viewModel::pickInput) else null,
                onRecord = onRecord,
                onStop = viewModel::stopAndSend,
                onCancelRecording = viewModel::cancelRecording,
                onBack = viewModel::backFromStep,
                onDismiss = viewModel::dismissNotice,
            )
        }
    }

    val pendingDelete = confirmDelete
    if (pendingDelete != null) {
        val name = pendingDelete.name?.takeIf { it.isNotBlank() }
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            shape = RoundedCornerShape(0.dp),
            containerColor = Manent.colors.paper,
            title = {
                Text(
                    if (name != null) {
                        stringResource(R.string.known_voices_delete_title, name)
                    } else {
                        stringResource(R.string.known_voices_delete_title_plain)
                    },
                    color = Manent.colors.ink,
                )
            },
            text = { Text(stringResource(R.string.known_voices_delete_body), color = Manent.colors.ink) },
            confirmButton = {
                TextAction(stringResource(R.string.self_voice_delete_confirm), {
                    confirmDelete = null
                    viewModel.delete(pendingDelete.id)
                }, danger = true)
            },
            dismissButton = { TextAction(stringResource(R.string.self_voice_delete_keep), { confirmDelete = null }) },
        )
    }
}

/** Why there is nothing to enrol: no gateway, the feature off, an older gateway, or no answer. */
@Composable
private fun Unavailable(check: KnownVoicesCheck, onRetry: () -> Unit) {
    Section(1, stringResource(R.string.known_voices_label), stringResource(R.string.known_voices_title)) {
        when (check) {
            KnownVoicesCheck.Checking -> StatusLine(stringResource(R.string.self_voice_checking), StatusTone.Idle)
            KnownVoicesCheck.NotPaired -> Fine(stringResource(R.string.self_voice_not_paired))
            KnownVoicesCheck.Unsupported -> Fine(stringResource(R.string.known_voices_unsupported))
            is KnownVoicesCheck.Answered -> Fine(stringResource(R.string.known_voices_off))
            is KnownVoicesCheck.Failed -> {
                Fine(stringResource(R.string.self_voice_check_failed, GatewayText.error(check.error)), color = Manent.colors.danger)
            }
        }
        if (check !is KnownVoicesCheck.Checking && check !is KnownVoicesCheck.NotPaired) {
            SecondaryButton(stringResource(R.string.self_voice_retry), onRetry)
        }
    }
}

@Composable
private fun VoicesListContent(
    status: KnownVoicesStatus,
    take: KnownVoicesTake,
    notice: KnownVoicesNotice?,
    onAdd: () -> Unit,
    onReenrol: (KnownVoice) -> Unit,
    onDelete: (KnownVoice) -> Unit,
    onDismiss: () -> Unit,
) {
    Section(
        number = 1,
        label = stringResource(R.string.known_voices_label),
        title = stringResource(R.string.known_voices_title),
        lede = stringResource(R.string.known_voices_lede),
    ) {
        val (label, tone) = KnownVoicesState.of(status)
        StatusLine(label, tone)
        if (!status.ready) Fine(stringResource(R.string.self_voice_not_ready), color = Manent.colors.warning)
        PrimaryButton(
            stringResource(R.string.known_voices_add),
            onClick = onAdd,
            enabled = take == KnownVoicesTake.Idle && status.ready,
        )
        if (notice != null) {
            val good = notice is KnownVoicesNotice.Enrolled || notice == KnownVoicesNotice.Deleted
            VoiceNoticeLine(KnownVoicesText.notice(notice), good, onDismiss)
        }
    }

    Section(
        number = 2,
        label = stringResource(R.string.known_voices_list_label),
        title = stringResource(R.string.known_voices_list_title),
    ) {
        if (status.voices.isEmpty()) {
            Fine(stringResource(R.string.known_voices_empty))
        } else {
            val locale = LocalConfiguration.current.locales[0]
            status.voices.forEachIndexed { index, voice ->
                if (index > 0) Hairline()
                VoiceRow(
                    voice = voice,
                    locale = locale,
                    ready = status.ready,
                    take = take,
                    onReenrol = { onReenrol(voice) },
                    onDelete = { onDelete(voice) },
                )
            }
        }
    }
}

@Composable
private fun VoiceRow(
    voice: KnownVoice,
    locale: java.util.Locale,
    ready: Boolean,
    take: KnownVoicesTake,
    onReenrol: () -> Unit,
    onDelete: () -> Unit,
) {
    val displayName = voice.name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.known_voices_unnamed)
    val enrolled = runCatching { Instant.parse(voice.enrolledAt) }.getOrNull()
        ?.let { RecordingDates.format(it, ZoneId.systemDefault(), locale) } ?: voice.enrolledAt
    val deleting = (take as? KnownVoicesTake.Deleting)?.voiceId == voice.id
    val idle = take == KnownVoicesTake.Idle

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(displayName, style = MaterialTheme.typography.titleMedium, color = Manent.colors.ink)
        Fine(stringResource(R.string.self_voice_enrolled_on, enrolled, SampleLength.seconds(voice.speechMs).toInt()))
        if (!voice.current) Fine(stringResource(R.string.known_voices_stale), color = Manent.colors.warning)
        if (deleting) {
            StatusLine(stringResource(R.string.self_voice_deleting), StatusTone.Idle)
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (voice.who() != null) {
                    TextAction(
                        stringResource(R.string.known_voices_enrol_again),
                        onReenrol,
                        enabled = idle && ready,
                    )
                    Spacer(Modifier.width(20.dp))
                }
                TextAction(
                    stringResource(R.string.known_voices_delete),
                    onDelete,
                    enabled = idle,
                    danger = true,
                )
            }
        }
    }
}

@Composable
private fun PickWhoContent(
    status: KnownVoicesStatus,
    form: WhoForm,
    onMode: (WhoMode) -> Unit,
    onQueryChange: (String) -> Unit,
    onRetrySearch: () -> Unit,
    onPickPerson: (GatewayPerson) -> Unit,
    onNameChange: (String) -> Unit,
    onContinue: () -> Unit,
    onCancel: () -> Unit,
) {
    Section(
        number = 1,
        label = stringResource(R.string.known_voices_who_label),
        title = stringResource(R.string.known_voices_who_title),
        lede = stringResource(R.string.known_voices_who_lede),
    ) {
        if (!form.peopleForbidden) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ChoiceChip(
                    stringResource(R.string.known_voices_who_person),
                    form.mode == WhoMode.PERSON,
                    { onMode(WhoMode.PERSON) },
                )
                ChoiceChip(
                    stringResource(R.string.known_voices_who_name),
                    form.mode == WhoMode.NAME,
                    { onMode(WhoMode.NAME) },
                )
            }
        } else {
            Fine(stringResource(R.string.known_voices_people_forbidden))
        }

        if (form.mode == WhoMode.PERSON && !form.peopleForbidden) {
            Field(
                value = form.query,
                onValueChange = onQueryChange,
                label = stringResource(R.string.known_voices_search_label),
                placeholder = stringResource(R.string.known_voices_search_placeholder),
            )
            when (val search = form.search) {
                PeopleSearchState.Idle, PeopleSearchState.Loading -> {
                    StatusLine(stringResource(R.string.known_voices_searching), StatusTone.Idle)
                }
                is PeopleSearchState.Failed -> {
                    Fine(
                        stringResource(R.string.known_voices_search_failed, GatewayText.error(search.error)),
                        color = Manent.colors.danger,
                    )
                    SecondaryButton(stringResource(R.string.self_voice_retry), onRetrySearch)
                }
                is PeopleSearchState.Loaded -> {
                    if (search.people.isEmpty()) {
                        Fine(stringResource(R.string.known_voices_search_empty))
                    } else {
                        val enrolledPersonIds = remember(status.voices) { status.voices.mapNotNull { it.personId }.toSet() }
                        Column {
                            search.people.forEachIndexed { index, person ->
                                if (index > 0) Hairline()
                                val label = person.canonicalName.ifBlank { person.id }
                                PersonPickRow(
                                    name = label,
                                    hint = if (person.id in enrolledPersonIds) {
                                        stringResource(R.string.known_voices_person_enrolled_hint)
                                    } else {
                                        null
                                    },
                                    onClick = { onPickPerson(person) },
                                )
                            }
                        }
                    }
                }
            }
            TextAction(stringResource(R.string.self_voice_cancel), onCancel)
        } else {
            Field(
                value = form.name,
                onValueChange = onNameChange,
                label = stringResource(R.string.known_voices_name_label),
                placeholder = stringResource(R.string.known_voices_name_placeholder),
                hint = if (form.nameTooLong) {
                    stringResource(R.string.known_voices_name_too_long, KnownVoiceWho.MAX_NAME_LENGTH)
                } else {
                    stringResource(R.string.known_voices_name_hint, KnownVoiceWho.MAX_NAME_LENGTH)
                },
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                PrimaryButton(
                    stringResource(R.string.known_voices_continue),
                    onClick = onContinue,
                    enabled = form.canContinue,
                )
                Spacer(Modifier.width(20.dp))
                TextAction(stringResource(R.string.self_voice_cancel), onCancel)
            }
        }
    }
}

@Composable
private fun PersonPickRow(name: String, hint: String?, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(name, style = MaterialTheme.typography.titleSmall, color = Manent.colors.ink)
            if (hint != null) Fine(hint)
        }
        Spacer(Modifier.width(12.dp))
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Manent.colors.muted, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun ReadAloudContent(
    status: KnownVoicesStatus,
    target: EnrolTarget,
    take: KnownVoicesTake,
    notice: KnownVoicesNotice?,
    micBusy: Boolean,
    inputs: InputPick?,
    onRecord: () -> Unit,
    onStop: () -> Unit,
    onCancelRecording: () -> Unit,
    onBack: () -> Unit,
    onDismiss: () -> Unit,
) {
    val minSeconds = SampleLength.seconds(status.minSpeechMs).toInt()
    val name = target.displayName?.takeIf { it.isNotBlank() }
    val title = if (name != null) {
        stringResource(R.string.known_voices_read_title, name)
    } else {
        stringResource(R.string.known_voices_read_title_plain)
    }
    val stepNumber = if (target.voiceId == null) 2 else 1

    Section(
        number = stepNumber,
        label = stringResource(R.string.self_voice_read_label),
        title = title,
        lede = stringResource(R.string.known_voices_read_lede),
    ) {
        if (!status.ready) Fine(stringResource(R.string.self_voice_not_ready), color = Manent.colors.warning)
        Fine(stringResource(R.string.known_voices_read_hint, minSeconds))
        VoiceSampleControls(
            minSpeechMs = status.minSpeechMs,
            recordingElapsedMs = (take as? KnownVoicesTake.Recording)?.elapsedMs,
            sending = take == KnownVoicesTake.Sending,
            recordLabel = stringResource(if (target.voiceId != null) R.string.self_voice_record_again else R.string.self_voice_record),
            recordEnabled = take == KnownVoicesTake.Idle && status.ready && !micBusy,
            micBusy = micBusy,
            inputs = inputs,
            inputHint = stringResource(R.string.known_voices_input_hint),
            onRecord = onRecord,
            onStop = onStop,
            onCancel = onCancelRecording,
        )
        if (take == KnownVoicesTake.Idle) {
            TextAction(
                stringResource(if (target.voiceId == null) R.string.known_voices_change_person else R.string.self_voice_cancel),
                onBack,
            )
        }
        if (notice != null) {
            val good = notice is KnownVoicesNotice.Enrolled || notice == KnownVoicesNotice.Deleted
            VoiceNoticeLine(KnownVoicesText.notice(notice), good, onDismiss)
        }
    }
}
