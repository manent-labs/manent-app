// SPDX-License-Identifier: MIT

package it.manentlabs.app.knownvoices.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import it.manentlabs.app.gateway.GatewayError
import it.manentlabs.app.gateway.GatewayPerson
import it.manentlabs.app.gateway.KnownVoice
import it.manentlabs.app.gateway.KnownVoiceRefusal
import it.manentlabs.app.gateway.KnownVoiceWho
import it.manentlabs.app.knownvoices.KnownVoiceEnrolOutcome
import it.manentlabs.app.knownvoices.KnownVoices
import it.manentlabs.app.knownvoices.KnownVoicesCheck
import it.manentlabs.app.knownvoices.PeopleSearchOutcome
import it.manentlabs.app.selfvoice.SampleCapture
import it.manentlabs.app.selfvoice.SampleCaptureFactory
import it.manentlabs.app.selfvoice.SampleResult
import it.manentlabs.app.wearable.RecordingInput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

/** What the known-voices screen is currently doing. */
sealed interface KnownVoicesTake {
    data object Idle : KnownVoicesTake

    data class Recording(val elapsedMs: Long) : KnownVoicesTake

    data object Sending : KnownVoicesTake

    data class Deleting(val voiceId: String) : KnownVoicesTake
}

/** Who a voice sample is being recorded for. */
data class EnrolTarget(
    val who: KnownVoiceWho,
    /** Display name shown on the read-aloud step, or null when a linked person was removed. */
    val displayName: String?,
    /** Non-null when re-enrolling an existing voice in place. */
    val voiceId: String? = null,
)

/** Which step of the known-voices screen is visible. */
sealed interface KnownVoicesStep {
    data object List : KnownVoicesStep

    /** Step 1 of adding a voice: pick a person in Omnesis or enter a name. */
    data object PickWho : KnownVoicesStep

    /** Step 2 of adding a voice, or re-enrolling an existing one. */
    data class ReadAloud(val target: EnrolTarget) : KnownVoicesStep
}

enum class WhoMode {
    PERSON,
    NAME,
}

sealed interface PeopleSearchState {
    data object Idle : PeopleSearchState

    data object Loading : PeopleSearchState

    data class Loaded(val people: List<GatewayPerson>) : PeopleSearchState

    data class Failed(val error: GatewayError) : PeopleSearchState
}

data class WhoForm(
    val mode: WhoMode = WhoMode.PERSON,
    /** True once `GET /people` returned 403 for this pairing; the screen falls back to a name. */
    val peopleForbidden: Boolean = false,
    val query: String = "",
    val search: PeopleSearchState = PeopleSearchState.Idle,
    val selectedPerson: GatewayPerson? = null,
    val name: String = "",
) {
    val trimmedName: String get() = name.trim()

    val nameTooLong: Boolean get() = trimmedName.length > KnownVoiceWho.MAX_NAME_LENGTH

    val canContinue: Boolean
        get() = when (mode) {
            WhoMode.PERSON -> !peopleForbidden && selectedPerson != null
            WhoMode.NAME -> trimmedName.isNotEmpty() && !nameTooLong
        }
}

/** The line under the controls after something happened. */
sealed interface KnownVoicesNotice {
    data class Enrolled(val displayName: String?) : KnownVoicesNotice

    data object Deleted : KnownVoicesNotice

    data class Refused(val refusal: KnownVoiceRefusal) : KnownVoicesNotice

    /** Re-enrolment returned 404: the voice is no longer on the gateway. */
    data object VoiceNotFound : KnownVoicesNotice

    data class SendFailed(val error: GatewayError) : KnownVoicesNotice

    data class DeleteFailed(val error: GatewayError) : KnownVoicesNotice

    /** Stopped before the minimum could even have been read; nothing was sent. */
    data class TooShortHere(val elapsedMs: Long, val minSpeechMs: Long) : KnownVoicesNotice

    data object MicFailed : KnownVoicesNotice

    /** The wearable could not stream, or its link dropped during the sample. */
    data object WearableFailed : KnownVoicesNotice

    data object MicDenied : KnownVoicesNotice

    data object NotPaired : KnownVoicesNotice
}

@HiltViewModel
class KnownVoicesViewModel internal constructor(
    private val knownVoices: KnownVoices,
    captureFactory: (CoroutineScope) -> SampleCapture,
    private val searchDebounceMs: Long = SEARCH_DEBOUNCE_MS,
) : ViewModel() {
    @Inject constructor(
        knownVoices: KnownVoices,
        sampleCapture: SampleCaptureFactory,
    ) : this(knownVoices, { scope -> sampleCapture.create(scope, SAMPLE_FILE) })

    private sealed interface Busy {
        data object Idle : Busy

        data object Sending : Busy

        data class Deleting(val voiceId: String) : Busy
    }

    private val capture = captureFactory(viewModelScope)
    private val busy = MutableStateFlow<Busy>(Busy.Idle)
    private var searchJob: Job? = null

    /** What to call the wearable, such as "Omi". */
    val wearableName: String = capture.wearableName

    /** Whether the wearable can stream now. */
    val wearableReady: StateFlow<Boolean> = capture.wearableReady

    /** Where the next sample comes from. */
    val input: StateFlow<RecordingInput> = capture.input

    val check: StateFlow<KnownVoicesCheck> = knownVoices.check
        .stateIn(viewModelScope, SharingStarted.Eagerly, KnownVoicesCheck.Checking)

    /** A recording from the phone's microphone is running, so the microphone is taken. */
    val micBusy: StateFlow<Boolean> = capture.micBusy

    val take: StateFlow<KnownVoicesTake> = combine(busy, capture.recordingElapsedMs) { state, elapsed ->
        when {
            elapsed != null -> KnownVoicesTake.Recording(elapsed)
            state is Busy.Sending -> KnownVoicesTake.Sending
            state is Busy.Deleting -> KnownVoicesTake.Deleting(state.voiceId)
            else -> KnownVoicesTake.Idle
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, KnownVoicesTake.Idle)

    private val _step = MutableStateFlow<KnownVoicesStep>(KnownVoicesStep.List)
    val step: StateFlow<KnownVoicesStep> = _step.asStateFlow()

    private val _who = MutableStateFlow(WhoForm())
    val who: StateFlow<WhoForm> = _who.asStateFlow()

    private val _notice = MutableStateFlow<KnownVoicesNotice?>(null)
    val notice: StateFlow<KnownVoicesNotice?> = _notice.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        if (_step.value == KnownVoicesStep.List) {
            _who.update { it.copy(peopleForbidden = false) }
        }
        viewModelScope.launch { knownVoices.refresh() }
    }

    fun startAdd() {
        if (busy.value != Busy.Idle || capture.isRecording) return
        _notice.value = null
        searchJob?.cancel()
        val forbidden = _who.value.peopleForbidden
        _who.value = WhoForm(
            mode = if (forbidden) WhoMode.NAME else WhoMode.PERSON,
            peopleForbidden = forbidden,
        )
        _step.value = KnownVoicesStep.PickWho
        if (!forbidden) runPeopleSearch("")
    }

    fun startReenrol(voice: KnownVoice) {
        if (busy.value != Busy.Idle || capture.isRecording) return
        val identity = voice.who() ?: return
        _notice.value = null
        _step.value = KnownVoicesStep.ReadAloud(EnrolTarget(identity, voice.name, voiceId = voice.id))
    }

    fun pickWhoMode(mode: WhoMode) {
        val current = _who.value
        if (mode == WhoMode.PERSON && current.peopleForbidden) return
        if (current.mode == mode) return
        _who.value = current.copy(mode = mode)
        if (mode == WhoMode.PERSON && (current.search is PeopleSearchState.Idle || current.search is PeopleSearchState.Failed)) {
            runPeopleSearch(current.query)
        }
    }

    fun onQueryChange(query: String) {
        _who.update { it.copy(query = query) }
        if (_who.value.peopleForbidden) return
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            delay(searchDebounceMs)
            fetchPeople(query)
        }
    }

    fun retryPeopleSearch() {
        if (_who.value.peopleForbidden) return
        runPeopleSearch(_who.value.query)
    }

    fun selectPerson(person: GatewayPerson) {
        _who.update { it.copy(selectedPerson = person) }
    }

    /** Picks [person] from the search results and advances straight to reading aloud. */
    fun pickPerson(person: GatewayPerson) {
        _who.update { it.copy(mode = WhoMode.PERSON, selectedPerson = person) }
        confirmWho()
    }

    fun onNameChange(name: String) {
        _who.update { it.copy(name = name) }
    }

    fun confirmWho() {
        val form = _who.value
        if (!form.canContinue) return
        val target = when (form.mode) {
            WhoMode.PERSON -> {
                val person = form.selectedPerson ?: return
                EnrolTarget(
                    who = KnownVoiceWho.Person(person.id),
                    displayName = person.canonicalName.takeIf { it.isNotBlank() },
                )
            }
            WhoMode.NAME -> EnrolTarget(
                who = KnownVoiceWho.Name(form.trimmedName),
                displayName = form.trimmedName,
            )
        }
        searchJob?.cancel()
        _notice.value = null
        _step.value = KnownVoicesStep.ReadAloud(target)
    }

    fun backFromStep() {
        if (busy.value is Busy.Sending) return
        capture.cancel()
        searchJob?.cancel()
        _notice.value = null
        _step.value = when (val current = _step.value) {
            KnownVoicesStep.List, KnownVoicesStep.PickWho -> KnownVoicesStep.List
            is KnownVoicesStep.ReadAloud -> {
                if (current.target.voiceId == null) KnownVoicesStep.PickWho else KnownVoicesStep.List
            }
        }
    }

    fun pickInput(choice: RecordingInput) {
        if (busy.value == Busy.Idle) capture.pickInput(choice)
    }

    /** Whether [record] needs the microphone permission first. */
    val needsMicrophone: Boolean get() = capture.needsMicrophone

    fun record() {
        val target = (_step.value as? KnownVoicesStep.ReadAloud)?.target ?: return
        if (busy.value != Busy.Idle || capture.isRecording) return
        _notice.value = null
        capture.start(
            minSpeechMs = {
                (check.value as? KnownVoicesCheck.Answered)?.status?.minSpeechMs ?: SampleCapture.DEFAULT_MIN_SPEECH_MS
            },
            onResult = { result -> onSampleResult(target, result) },
        )
    }

    fun stopAndSend() {
        capture.stop()
    }

    /** Drops the sample being recorded, if any, and deletes the temporary clip. */
    fun cancelRecording() {
        capture.cancel()
    }

    fun micDenied() {
        _notice.value = KnownVoicesNotice.MicDenied
    }

    fun delete(voiceId: String) {
        if (busy.value != Busy.Idle || capture.isRecording) return
        _notice.value = null
        busy.value = Busy.Deleting(voiceId)
        viewModelScope.launch {
            val error = knownVoices.delete(voiceId)
            busy.value = Busy.Idle
            _notice.value = if (error == null) KnownVoicesNotice.Deleted else KnownVoicesNotice.DeleteFailed(error)
        }
    }

    fun dismissNotice() {
        _notice.value = null
    }

    private fun runPeopleSearch(query: String) {
        searchJob?.cancel()
        searchJob = viewModelScope.launch { fetchPeople(query) }
    }

    private suspend fun fetchPeople(query: String) {
        _who.update { it.copy(search = PeopleSearchState.Loading) }
        when (val outcome = knownVoices.searchPeople(query)) {
            is PeopleSearchOutcome.Found -> {
                _who.update { form ->
                    val kept = form.selectedPerson?.takeIf { picked -> outcome.people.any { it.id == picked.id } }
                    form.copy(search = PeopleSearchState.Loaded(outcome.people), selectedPerson = kept)
                }
            }
            PeopleSearchOutcome.Forbidden -> {
                _who.update { form ->
                    form.copy(
                        mode = WhoMode.NAME,
                        peopleForbidden = true,
                        search = PeopleSearchState.Idle,
                        selectedPerson = null,
                    )
                }
            }
            is PeopleSearchOutcome.Failed -> {
                _who.update { it.copy(search = PeopleSearchState.Failed(outcome.error)) }
            }
            PeopleSearchOutcome.NotPaired -> {
                _who.update { it.copy(search = PeopleSearchState.Idle) }
            }
        }
    }

    private fun onSampleResult(target: EnrolTarget, result: SampleResult) {
        when (result) {
            is SampleResult.Captured -> send(target, result.file)
            is SampleResult.TooShort -> _notice.value = KnownVoicesNotice.TooShortHere(result.elapsedMs, result.minSpeechMs)
            SampleResult.MicFailed -> _notice.value = KnownVoicesNotice.MicFailed
            SampleResult.WearableFailed -> _notice.value = KnownVoicesNotice.WearableFailed
        }
    }

    private fun send(target: EnrolTarget, file: File) {
        busy.value = Busy.Sending
        viewModelScope.launch {
            val outcome = try {
                knownVoices.enrol(file, target.who, target.voiceId)
            } finally {
                capture.deleteFile()
                busy.value = Busy.Idle
            }
            when (outcome) {
                is KnownVoiceEnrolOutcome.Enrolled -> {
                    _step.value = KnownVoicesStep.List
                    _notice.value = KnownVoicesNotice.Enrolled(outcome.voice.name ?: target.displayName)
                }
                is KnownVoiceEnrolOutcome.Refused -> {
                    if (outcome.refusal == KnownVoiceRefusal.Superseded && target.voiceId != null) {
                        _step.value = KnownVoicesStep.List
                    }
                    _notice.value = KnownVoicesNotice.Refused(outcome.refusal)
                }
                is KnownVoiceEnrolOutcome.Failed -> {
                    if (outcome.error is GatewayError.NotFound) {
                        _step.value = KnownVoicesStep.List
                        _notice.value = KnownVoicesNotice.VoiceNotFound
                    } else {
                        _notice.value = KnownVoicesNotice.SendFailed(outcome.error)
                    }
                }
                KnownVoiceEnrolOutcome.NotPaired -> {
                    _notice.value = KnownVoicesNotice.NotPaired
                }
            }
        }
    }

    override fun onCleared() {
        searchJob?.cancel()
        capture.close()
    }

    private companion object {
        const val SAMPLE_FILE = "known-voice.m4a"
        const val SEARCH_DEBOUNCE_MS = 250L
    }
}
