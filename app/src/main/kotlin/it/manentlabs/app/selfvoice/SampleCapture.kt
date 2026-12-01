// SPDX-License-Identifier: MIT

package it.manentlabs.app.selfvoice

import android.content.Context
import android.os.SystemClock
import dagger.hilt.android.qualifiers.ApplicationContext
import it.manentlabs.app.recording.Recorder
import it.manentlabs.app.recording.RecordingStatus
import it.manentlabs.app.wearable.RecordingInput
import it.manentlabs.app.wearable.Wearable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

/** How recording a voice sample ended. */
sealed interface SampleResult {
    /** A usable m4a at [file]; the caller deletes it once uploaded or abandoned. */
    data class Captured(val file: File) : SampleResult

    /** Stopped before [minSpeechMs] could even have been read; nothing was kept. */
    data class TooShort(val elapsedMs: Long, val minSpeechMs: Long) : SampleResult

    data object MicFailed : SampleResult

    /** The wearable could not stream, or its link dropped during the sample. */
    data object WearableFailed : SampleResult
}

/** Creates a [SampleCapture] bound to a screen's coroutine scope and cache file. */
class SampleCaptureFactory @Inject constructor(
    @ApplicationContext private val context: Context,
    private val phone: PhoneSampleRecorder,
    private val worn: WearableSampleRecorder,
    private val recorder: Recorder,
    private val wearable: Wearable,
) {
    fun create(scope: CoroutineScope, fileName: String): SampleCapture = SampleCapture(
        scope = scope,
        file = File(context.cacheDir, fileName),
        phone = phone,
        worn = worn,
        recordingStatus = recorder.status,
        wearableName = wearable.audio.name,
        wearableReady = wearable.audio.ready,
    )
}

/**
 * Shared recording lifecycle for voice-enrolment screens: picks wearable or
 * phone microphone, watches `micBusy`, ticks elapsed time up to [SampleLength.MAX_MS],
 * checks link loss, and cleans up the temporary cache file.
 */
class SampleCapture internal constructor(
    private val scope: CoroutineScope,
    private val file: File,
    private val phone: SampleSource,
    private val worn: SampleSource,
    recordingStatus: StateFlow<RecordingStatus>,
    /** What to call the wearable, such as "Omi". */
    val wearableName: String,
    /** Whether the wearable can stream now. */
    val wearableReady: StateFlow<Boolean>,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    private var startedAt = 0L
    private var ticker: Job? = null
    private var sampler: SampleSource? = null
    private var pendingResult: ((SampleResult) -> Unit)? = null
    private var minSpeechProvider: (() -> Long)? = null

    private val picked = MutableStateFlow<RecordingInput?>(null)

    /**
     * Where the next sample comes from: what the user picked, else the
     * wearable when it is linked, since that is what recordings hear.
     */
    val input: StateFlow<RecordingInput> = combine(picked, wearableReady) { choice, ready ->
        if (!ready) RecordingInput.PHONE else choice ?: RecordingInput.WEARABLE
    }.stateIn(
        scope,
        SharingStarted.Eagerly,
        if (wearableReady.value) RecordingInput.WEARABLE else RecordingInput.PHONE,
    )

    /** A recording from the phone's microphone is running, so the microphone is taken. */
    val micBusy: StateFlow<Boolean> = recordingStatus
        .map { (it as? RecordingStatus.Active)?.input == RecordingInput.PHONE }
        .stateIn(
            scope,
            SharingStarted.Eagerly,
            (recordingStatus.value as? RecordingStatus.Active)?.input == RecordingInput.PHONE,
        )

    private val _recordingElapsedMs = MutableStateFlow<Long?>(null)

    /** Elapsed time of the sample being recorded, or null while not recording. */
    val recordingElapsedMs: StateFlow<Long?> = _recordingElapsedMs.asStateFlow()

    val isRecording: Boolean get() = _recordingElapsedMs.value != null

    /** Whether [start] needs the microphone permission first. */
    val needsMicrophone: Boolean get() = input.value == RecordingInput.PHONE

    fun pickInput(choice: RecordingInput) {
        if (!isRecording) picked.value = choice
    }

    /**
     * Starts recording to the cache file. Returns true when capture started;
     * when the source fails immediately, [onResult] is called with the failure.
     */
    fun start(minSpeechMs: () -> Long, onResult: (SampleResult) -> Unit): Boolean {
        val onPhone = input.value == RecordingInput.PHONE
        if (isRecording || (onPhone && micBusy.value)) return false
        val source = if (onPhone) phone else worn
        if (!source.start(file)) {
            file.delete()
            onResult(if (onPhone) SampleResult.MicFailed else SampleResult.WearableFailed)
            return false
        }
        sampler = source
        startedAt = clock()
        pendingResult = onResult
        minSpeechProvider = minSpeechMs
        _recordingElapsedMs.value = 0L
        ticker = scope.launch {
            while (isActive) {
                delay(TICK_MS)
                val elapsed = clock() - startedAt
                _recordingElapsedMs.value = elapsed
                if (sampler?.lost == true) {
                    stopTicker()
                    sampler?.cancel()
                    file.delete()
                    clearRecording()?.invoke(SampleResult.WearableFailed)
                    break
                }
                if (elapsed >= SampleLength.MAX_MS) {
                    stop()
                    break
                }
            }
        }
        return true
    }

    /** Stops the sample and hands its outcome to the callback given to [start]. */
    fun stop() {
        if (!isRecording) return
        val elapsed = clock() - startedAt
        stopTicker()
        val source = sampler ?: return
        val minMs = minSpeechProvider?.invoke() ?: DEFAULT_MIN_SPEECH_MS
        val callback = clearRecording()
        val hasAudio = source.stop()
        val result = when {
            !hasAudio -> {
                file.delete()
                if (source === phone) SampleResult.MicFailed else SampleResult.WearableFailed
            }
            !SampleLength.longEnough(elapsed, minMs) -> {
                file.delete()
                SampleResult.TooShort(elapsed, minMs)
            }
            else -> SampleResult.Captured(file)
        }
        callback?.invoke(result)
    }

    /** Drops the sample being recorded, if any, and deletes the temporary clip. */
    fun cancel() {
        if (!isRecording) return
        stopTicker()
        sampler?.cancel()
        clearRecording()
        file.delete()
    }

    /** Deletes the temporary clip once uploaded or no longer needed. */
    fun deleteFile() {
        file.delete()
    }

    /** Stops any active capture and deletes the temporary clip when the owner clears. */
    fun close() {
        stopTicker()
        sampler?.cancel()
        clearRecording()
        file.delete()
    }

    private fun clearRecording(): ((SampleResult) -> Unit)? {
        val callback = pendingResult
        sampler = null
        pendingResult = null
        minSpeechProvider = null
        _recordingElapsedMs.value = null
        return callback
    }

    private fun stopTicker() {
        ticker?.cancel()
        ticker = null
    }

    companion object {
        const val TICK_MS = 200L
        const val DEFAULT_MIN_SPEECH_MS = 20_000L
    }
}
