// SPDX-License-Identifier: MIT

package it.manentlabs.app.selfvoice.ui

import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import it.manentlabs.app.gateway.GatewayError
import it.manentlabs.app.gateway.SelfVoiceRefusal
import it.manentlabs.app.recording.Recorder
import it.manentlabs.app.recording.RecordingStatus
import it.manentlabs.app.selfvoice.EnrolOutcome
import it.manentlabs.app.selfvoice.SampleLength
import it.manentlabs.app.selfvoice.SelfVoice
import it.manentlabs.app.selfvoice.SelfVoiceCheck
import it.manentlabs.app.selfvoice.VoiceSampleRecorder
import it.manentlabs.app.wearable.RecordingInput
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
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

    data object MicDenied : Notice

    data object NotPaired : Notice
}

@HiltViewModel
class SelfVoiceViewModel @Inject constructor(
    @ApplicationContext context: Context,
    private val selfVoice: SelfVoice,
    private val sampler: VoiceSampleRecorder,
    recorder: Recorder,
) : ViewModel() {
    private val sample = File(context.cacheDir, "self-voice.m4a")
    private var startedAt = 0L
    private var ticker: Job? = null

    val check: StateFlow<SelfVoiceCheck> = selfVoice.check
        .stateIn(viewModelScope, SharingStarted.Eagerly, SelfVoiceCheck.Checking)

    /** A recording from the phone's microphone is running, so the microphone is taken. */
    val micBusy: StateFlow<Boolean> = recorder.status
        .map { (it as? RecordingStatus.Active)?.input == RecordingInput.PHONE }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val _take = MutableStateFlow<Take>(Take.Idle)
    val take: StateFlow<Take> = _take.asStateFlow()

    private val _notice = MutableStateFlow<Notice?>(null)
    val notice: StateFlow<Notice?> = _notice.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch { selfVoice.refresh() }
    }

    fun record() {
        if (_take.value != Take.Idle || micBusy.value) return
        _notice.value = null
        if (!sampler.start(sample)) {
            _notice.value = Notice.MicFailed
            return
        }
        startedAt = SystemClock.elapsedRealtime()
        _take.value = Take.Recording(0)
        ticker = viewModelScope.launch {
            while (isActive) {
                delay(TICK_MS)
                val elapsed = SystemClock.elapsedRealtime() - startedAt
                _take.value = Take.Recording(elapsed)
                if (elapsed >= SampleLength.MAX_MS) {
                    stopAndSend()
                    break
                }
            }
        }
    }

    fun stopAndSend() {
        if (_take.value !is Take.Recording) return
        val elapsed = SystemClock.elapsedRealtime() - startedAt
        stopTicker()
        val hasAudio = sampler.stop()
        val minSpeechMs = (check.value as? SelfVoiceCheck.Answered)?.status?.minSpeechMs ?: DEFAULT_MIN_SPEECH_MS
        when {
            !hasAudio -> finish(Notice.MicFailed)
            !SampleLength.longEnough(elapsed, minSpeechMs) -> finish(Notice.TooShortHere(elapsed, minSpeechMs))
            else -> send()
        }
    }

    /** Drops the sample being recorded, if any. */
    fun cancel() {
        if (_take.value !is Take.Recording) return
        stopTicker()
        sampler.cancel()
        finish(null)
    }

    fun micDenied() {
        _notice.value = Notice.MicDenied
    }

    fun delete() {
        if (_take.value != Take.Idle) return
        _notice.value = null
        _take.value = Take.Deleting
        viewModelScope.launch {
            val error = selfVoice.delete()
            _take.value = Take.Idle
            _notice.value = if (error == null) Notice.Deleted else Notice.DeleteFailed(error)
        }
    }

    fun dismiss() {
        _notice.value = null
    }

    private fun send() {
        _take.value = Take.Sending
        viewModelScope.launch {
            val outcome = selfVoice.enrol(sample)
            finish(
                when (outcome) {
                    is EnrolOutcome.Enrolled -> Notice.Enrolled
                    is EnrolOutcome.Refused -> Notice.Refused(outcome.refusal)
                    is EnrolOutcome.Failed -> Notice.SendFailed(outcome.error)
                    EnrolOutcome.NotPaired -> Notice.NotPaired
                },
            )
        }
    }

    private fun finish(notice: Notice?) {
        sample.delete()
        _take.value = Take.Idle
        _notice.value = notice
    }

    private fun stopTicker() {
        ticker?.cancel()
        ticker = null
    }

    override fun onCleared() {
        stopTicker()
        sampler.cancel()
        sample.delete()
    }

    private companion object {
        const val TICK_MS = 200L
        const val DEFAULT_MIN_SPEECH_MS = 20_000L
    }
}
