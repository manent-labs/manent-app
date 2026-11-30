// SPDX-License-Identifier: MIT

package it.manentlabs.app.selfvoice

/** How long a voice sample runs, and whether one is worth sending. */
object SampleLength {
    /** The sample stops and goes by itself here, far under the gateway's 10 MiB at 32 kbit/s. */
    const val MAX_MS = 3 * 60_000L

    /**
     * Whether a sample of [elapsedMs] can hold the gateway's [minSpeechMs] of
     * speech at all. Longer is no promise (pauses do not count), so the gateway
     * still has the last word.
     */
    fun longEnough(elapsedMs: Long, minSpeechMs: Long): Boolean = elapsedMs >= minSpeechMs

    /** "m:ss". */
    fun clock(ms: Long): String {
        val seconds = maxOf(0, ms) / 1000
        return "%d:%02d".format(seconds / 60, seconds % 60)
    }

    /** Whole seconds, rounded as the gateway rounds them in its messages. */
    fun seconds(ms: Long): Long = (ms + 500) / 1000
}
