// SPDX-License-Identifier: MIT

package it.manentlabs.app.selfvoice

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import it.manentlabs.app.audio.AacWriter
import it.manentlabs.app.audio.PcmFormat
import it.manentlabs.app.recording.phoneMicSource
import java.io.File
import javax.inject.Inject

/**
 * Records a voice sample from the phone's microphone into an m4a: AAC mono
 * at 16 kHz, from the same source as recordings, so the gateway hears the
 * user as it will in them. Use from the main thread.
 */
class PhoneSampleRecorder @Inject constructor(@ApplicationContext private val context: Context) : SampleSource {
    private var recorder: MediaRecorder? = null

    override val lost: Boolean get() = false

    override fun start(file: File): Boolean {
        cancel()
        file.delete()
        val r = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()
        return try {
            r.setAudioSource(phoneMicSource(context))
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioSamplingRate(PcmFormat.SAMPLE_RATE)
            r.setAudioChannels(1)
            r.setAudioEncodingBitRate(AacWriter.BIT_RATE)
            r.setOutputFile(file.path)
            r.prepare()
            r.start()
            recorder = r
            true
        } catch (e: Exception) {
            Log.w(TAG, "Microphone did not open", e)
            r.release()
            file.delete()
            false
        }
    }

    override fun stop(): Boolean {
        val r = recorder ?: return false
        recorder = null
        val stopped = try {
            r.stop()
            true
        } catch (e: RuntimeException) {
            Log.w(TAG, "The recorder stopped without audio", e)
            false
        }
        r.release()
        return stopped
    }

    override fun cancel() {
        stop()
    }

    private companion object {
        const val TAG = "Manent:PhoneSample"
    }
}
