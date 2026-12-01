// SPDX-License-Identifier: MIT

package it.manentlabs.app.selfvoice

import it.manentlabs.app.recording.RecordingStatus
import it.manentlabs.app.wearable.RecordingInput
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class SampleCaptureTest {
    @get:Rule
    val files = TemporaryFolder()

    private class FakeSource(
        var startOk: Boolean = true,
        var stopOk: Boolean = true,
    ) : SampleSource {
        var startedFile: File? = null
        var stopped = 0
        var cancelled = 0
        override var lost: Boolean = false

        override fun start(file: File): Boolean {
            if (!startOk) return false
            startedFile = file
            file.writeBytes(byteArrayOf(1, 2, 3))
            return true
        }

        override fun stop(): Boolean {
            stopped++
            return stopOk
        }

        override fun cancel() {
            cancelled++
        }
    }

    private fun TestScope.newCapture(
        file: File = File(files.root, "sample.m4a"),
        phone: FakeSource = FakeSource(),
        worn: FakeSource = FakeSource(),
        recordingStatus: MutableStateFlow<RecordingStatus> = MutableStateFlow(RecordingStatus.Idle),
        wearableReady: MutableStateFlow<Boolean> = MutableStateFlow(true),
    ): SampleCapture = SampleCapture(
        scope = backgroundScope,
        file = file,
        phone = phone,
        worn = worn,
        recordingStatus = recordingStatus,
        wearableName = "Omi",
        wearableReady = wearableReady,
        clock = { testScheduler.currentTime },
    )

    @Test
    fun `defaults to wearable when ready and falls back to phone when disconnected`() = runTest {
        val ready = MutableStateFlow(true)
        val capture = newCapture(wearableReady = ready)
        runCurrent()
        assertEquals(RecordingInput.WEARABLE, capture.input.value)
        assertFalse(capture.needsMicrophone)

        capture.pickInput(RecordingInput.PHONE)
        runCurrent()
        assertEquals(RecordingInput.PHONE, capture.input.value)
        assertTrue(capture.needsMicrophone)

        capture.pickInput(RecordingInput.WEARABLE)
        runCurrent()
        assertEquals(RecordingInput.WEARABLE, capture.input.value)

        ready.value = false
        runCurrent()
        assertEquals(RecordingInput.PHONE, capture.input.value)
    }

    @Test
    fun `blocks phone capture while phone recording is active but allows wearable`() = runTest {
        val status = MutableStateFlow<RecordingStatus>(
            RecordingStatus.Active("s-1", null, RecordingInput.PHONE, false, 0L, 0L, 0, false),
        )
        val phone = FakeSource()
        val worn = FakeSource()
        val capture = newCapture(phone = phone, worn = worn, recordingStatus = status, wearableReady = MutableStateFlow(true))
        runCurrent()
        assertTrue(capture.micBusy.value)

        // Wearable still starts even though phone mic is busy.
        assertTrue(capture.start({ 20_000L }) {})
        assertEquals(1, worn.startedFile?.let { 1 } ?: 0)
        capture.cancel()

        // Phone is refused while micBusy is true.
        capture.pickInput(RecordingInput.PHONE)
        runCurrent()
        var called = false
        assertFalse(capture.start({ 20_000L }) { called = true })
        assertFalse(called)
        assertNull(phone.startedFile)
    }

    @Test
    fun `captures file once minSpeechMs reached and deletes temp file on short stop or cancel`() = runTest {
        val file = File(files.root, "voice.m4a")
        val phone = FakeSource()
        val capture = newCapture(file = file, phone = phone, wearableReady = MutableStateFlow(false))
        runCurrent()

        var result: SampleResult? = null
        assertTrue(capture.start({ 20_000L }) { result = it })
        assertTrue(file.exists())
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(5_000L, capture.recordingElapsedMs.value)

        capture.stop()
        assertEquals(SampleResult.TooShort(5_000L, 20_000L), result)
        assertFalse(file.exists())
        assertNull(capture.recordingElapsedMs.value)

        // Long enough -> returns Captured and keeps file for caller to upload and delete.
        result = null
        assertTrue(capture.start({ 20_000L }) { result = it })
        advanceTimeBy(21_000)
        runCurrent()
        capture.stop()
        assertEquals(SampleResult.Captured(file), result)
        assertTrue(file.exists())
        capture.deleteFile()
        assertFalse(file.exists())

        // Cancel deletes file and invokes no callback.
        result = null
        assertTrue(capture.start({ 20_000L }) { result = it })
        advanceTimeBy(1_000)
        runCurrent()
        capture.cancel()
        assertNull(result)
        assertFalse(file.exists())
        assertEquals(1, phone.cancelled)
    }

    @Test
    fun `wearable link loss stops capture, deletes file, and reports WearableFailed`() = runTest {
        val file = File(files.root, "wearable.m4a")
        val worn = FakeSource()
        val capture = newCapture(file = file, worn = worn, wearableReady = MutableStateFlow(true))
        runCurrent()

        var result: SampleResult? = null
        assertTrue(capture.start({ 20_000L }) { result = it })
        advanceTimeBy(1_000)
        runCurrent()
        worn.lost = true
        advanceTimeBy(SampleCapture.TICK_MS)
        runCurrent()

        assertEquals(SampleResult.WearableFailed, result)
        assertFalse(file.exists())
        assertEquals(1, worn.cancelled)
        assertNull(capture.recordingElapsedMs.value)
    }

    @Test
    fun `auto stops at MAX_MS`() = runTest {
        val file = File(files.root, "max.m4a")
        val capture = newCapture(file = file, wearableReady = MutableStateFlow(false))
        runCurrent()

        var result: SampleResult? = null
        assertTrue(capture.start({ 20_000L }) { result = it })
        advanceTimeBy(SampleLength.MAX_MS)
        runCurrent()

        assertEquals(SampleResult.Captured(file), result)
        assertNull(capture.recordingElapsedMs.value)
        capture.close()
        assertFalse(file.exists())
    }
}
