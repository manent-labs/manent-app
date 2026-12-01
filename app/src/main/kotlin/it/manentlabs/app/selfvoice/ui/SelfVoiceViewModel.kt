// SPDX-License-Identifier: MIT

package it.manentlabs.app.selfvoice.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import it.manentlabs.app.gateway.GatewayError
import it.manentlabs.app.gateway.SelfVoiceRefusal
import it.manentlabs.app.selfvoice.EnrolOutcome
import it.manentlabs.app.selfvoice.SampleCapture
import it.manentlabs.app.selfvoice.SampleCaptureFactory
import it.manentlabs.app.selfvoice.SampleResult
import it.manentlabs.app.selfvoice.SelfVoice
import it.manentlabs.app.selfvoice.SelfVoiceCheck
import it.manentlabs.app.wearable.RecordingInput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

/** What the voice screen is doing with a sample. */
sealed interface Take {
    data object Idle : Take

    data class Recording(val elapsedMs: Long) : Take

    data object Sending : Take

    data object Deleting : Take
}

/** The line under the controls after something happened. */
sealed interface Notice {
    data object Enrolled : Notice

    data object Deleted : Notice

    data class Refused(val refusal: SelfVoiceRefusal) : Notice

    data class SendFailed(val error: GatewayError) : Notice

    data class DeleteFailed(val error: GatewayError) : Notice

    /** Stopped before the minimum could even have been read; nothing was sent. */
    data class TooShortHere(val elapsedMs: Long, val minSpeechMs: Long) : Notice

    data object MicFailed : Notice

    /** The wearable could not stream, or its link dropped during the sample. */
    data object WearableFailed : Notice

    data object MicDenied : Notice

    data object NotPaired : Notice
}

@HiltViewModel
class SelfVoiceViewModel internal constructor(
    private val selfVoice: SelfVoice,
    captureFactory: (CoroutineScope) -> SampleCapture,
) : ViewModel() {
    @Inject constructor(
        selfVoice: SelfVoice,
        sampleCapture: SampleCaptureFactory,
    ) : this(selfVoice, { scope -> sampleCapture.create(scope, SAMPLE_FILE) })

    private enum class Busy { IDLE, SENDING, DELETING }

    private val capture = captureFactory(viewModelScope)
    private val busy = MutableStateFlow(Busy.IDLE)

    /** What to call the wearable, such as "Omi". */
    val wearableName: String = capture.wearableName

    /** Whether the wearable can stream now. */
    val wearableReady: StateFlow<Boolean> = capture.wearableReady

    /** Where the next sample comes from. */
    val input: StateFlow<RecordingInput> = capture.input

    val check: StateFlow<SelfVoiceCheck> = selfVoice.check
        .stateIn(viewModelScope, SharingStarted.Eagerly, SelfVoiceCheck.Checking)

    /** A recording from the phone's microphone is running, so the microphone is taken. */
    val micBusy: StateFlow<Boolean> = capture.micBusy

    val take: StateFlow<Take> = combine(busy, capture.recordingElapsedMs) { state, elapsed ->
        when {
            elapsed != null -> Take.Recording(elapsed)
            state == Busy.SENDING -> Take.Sending
            state == Busy.DELETING -> Take.Deleting
            else -> Take.Idle
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, Take.Idle)

    private val _notice = MutableStateFlow<Notice?>(null)
    val notice: StateFlow<Notice?> = _notice.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch { selfVoice.refresh() }
    }

    fun pickInput(choice: RecordingInput) {
        if (busy.value == Busy.IDLE) capture.pickInput(choice)
    }

    /** Whether [record] needs the microphone permission first. */
    val needsMicrophone: Boolean get() = capture.needsMicrophone

    fun record() {
        if (busy.value != Busy.IDLE || capture.isRecording) return
        _notice.value = null
        capture.start(
            minSpeechMs = {
                (check.value as? SelfVoiceCheck.Answered)?.status?.minSpeechMs ?: SampleCapture.DEFAULT_MIN_SPEECH_MS
            },
            onResult = ::onSampleResult,
        )
    }

    fun stopAndSend() {
        capture.stop()
    }

    /** Drops the sample being recorded, if any. */
    fun cancel() {
        capture.cancel()
    }

    fun micDenied() {
        _notice.value = Notice.MicDenied
    }

    fun delete() {
        if (busy.value != Busy.IDLE || capture.isRecording) return
        _notice.value = null
        busy.value = Busy.DELETING
        viewModelScope.launch {
            val error = selfVoice.delete()
            busy.value = Busy.IDLE
            _notice.value = if (error == null) Notice.Deleted else Notice.DeleteFailed(error)
        }
    }

    fun dismiss() {
        _notice.value = null
    }

    private fun onSampleResult(result: SampleResult) {
        when (result) {
            is SampleResult.Captured -> send(result.file)
            is SampleResult.TooShort -> _notice.value = Notice.TooShortHere(result.elapsedMs, result.minSpeechMs)
            SampleResult.MicFailed -> _notice.value = Notice.MicFailed
            SampleResult.WearableFailed -> _notice.value = Notice.WearableFailed
        }
    }

    private fun send(file: File) {
        busy.value = Busy.SENDING
        viewModelScope.launch {
            val notice = try {
                when (val outcome = selfVoice.enrol(file)) {
                    is EnrolOutcome.Enrolled -> Notice.Enrolled
                    is EnrolOutcome.Refused -> Notice.Refused(outcome.refusal)
                    is EnrolOutcome.Failed -> Notice.SendFailed(outcome.error)
                    EnrolOutcome.NotPaired -> Notice.NotPaired
                }
            } finally {
                capture.deleteFile()
                busy.value = Busy.IDLE
            }
            _notice.value = notice
        }
    }

    override fun onCleared() {
        capture.close()
    }

    private companion object {
        const val SAMPLE_FILE = "self-voice.m4a"
    }
}
