// SPDX-License-Identifier: MIT

package it.manentlabs.app.selfvoice

import java.io.File

/**
 * Where a voice sample is heard: the wearable or the phone's microphone. The
 * gateway compares the sample with what it hears in recordings, so the best
 * source is the one the user records conversations with.
 */
interface SampleSource {
    /** Starts writing 16 kHz mono AAC to [file]; false when the source cannot record now. */
    fun start(file: File): Boolean

    /** Stops and closes the file; false when it holds no audio or the source went away midway. */
    fun stop(): Boolean

    /** Stops without keeping anything usable; the caller deletes the file. */
    fun cancel()

    /** Whether the source went away during the current sample (the wearable's link dropped). */
    val lost: Boolean
}
