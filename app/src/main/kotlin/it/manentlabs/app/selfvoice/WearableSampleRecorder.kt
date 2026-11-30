// SPDX-License-Identifier: MIT

package it.manentlabs.app.selfvoice

import android.util.Log
import it.manentlabs.app.audio.AacWriter
import it.manentlabs.app.audio.AudioHub
import it.manentlabs.app.audio.AudioSink
import it.manentlabs.app.audio.OpusDecoder
import it.manentlabs.app.audio.PcmDecoder
import it.manentlabs.app.audio.WearableAudio
import java.io.File
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import javax.inject.Inject

/**
 * Records a voice sample from the wearable: its Opus frames, decoded and
 * written as 16 kHz mono AAC, the same audio its recordings carry. The
 * wearable is shared through [AudioHub], so a recording or the wake words
 * may go on listening meanwhile. Decoding and encoding run on a thread of
 * their own, away from the Bluetooth thread that delivers the frames.
 */
class WearableSampleRecorder internal constructor(
    private val hub: AudioHub,
    private val newDecoder: () -> PcmDecoder,
) : SampleSource {
    @Inject constructor(hub: AudioHub) : this(hub, ::OpusDecoder)

    private class Take(val stream: WearableAudio, val worker: ExecutorService, val writer: AacWriter, val decoder: PcmDecoder) {
        @Volatile var failed = false
        @Volatile var lost = false

        /** Set on the worker once the writer is finished or closed; later frames are dropped. */
        @Volatile var closed = false
    }

    private var take: Take? = null

    override val lost: Boolean get() = take?.lost == true

    override fun start(file: File): Boolean {
        cancel()
        file.delete()
        val worker = Executors.newSingleThreadExecutor { Thread(it, "Manent:WearableSample") }
        val opened = runCatching {
            worker.submit<Pair<AacWriter, PcmDecoder>> { AacWriter(file) to newDecoder() }.get()
        }.getOrElse {
            Log.w(TAG, "Could not open the sample file", it)
            worker.shutdown()
            file.delete()
            return false
        }
        val (writer, decoder) = opened
        val stream = hub.open()
        val current = Take(stream, worker, writer, decoder)
        val sink = object : AudioSink {
            override fun onFrame(opus: ByteArray, receivedAtMs: Long) {
                // A frame can still arrive while the sample ends; it must not throw on this thread.
                try {
                    worker.execute { write(current, opus) }
                } catch (_: RejectedExecutionException) {
                }
            }

            override fun onLinkLost() {
                current.lost = true
            }
        }
        if (!stream.start(sink)) {
            worker.execute { close(current) }
            worker.shutdown()
            file.delete()
            return false
        }
        take = current
        return true
    }

    override fun stop(): Boolean {
        val current = take ?: return false
        current.stream.stop()
        val finished = runCatching {
            current.worker.submit<Boolean> {
                current.closed = true
                val audio = !current.failed && try {
                    current.writer.finish()
                } catch (e: IOException) {
                    Log.w(TAG, "Could not close the sample", e)
                    false
                }
                current.decoder.close()
                audio
            }.get()
        }.getOrDefault(false)
        current.worker.shutdown()
        take = null
        return finished && !current.lost
    }

    override fun cancel() {
        val current = take ?: return
        current.stream.stop()
        current.worker.execute { close(current) }
        current.worker.shutdown()
        take = null
    }

    private fun write(current: Take, opus: ByteArray) {
        if (current.failed || current.closed) return
        val pcm = current.decoder.decode(opus) ?: return
        if (pcm.isEmpty()) return
        try {
            current.writer.write(pcm)
        } catch (e: Exception) {
            Log.w(TAG, "Could not write the sample", e)
            current.failed = true
        }
    }

    private fun close(current: Take) {
        current.closed = true
        current.writer.close()
        current.decoder.close()
    }

    private companion object {
        const val TAG = "Manent:WearableSample"
    }
}
