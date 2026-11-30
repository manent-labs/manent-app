// SPDX-License-Identifier: MIT

package it.manentlabs.app.selfvoice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class SampleLengthTest {
    @Test
    fun `the clock reads minutes and seconds`() {
        assertEquals("0:00", SampleLength.clock(0))
        assertEquals("0:00", SampleLength.clock(-5))
        assertEquals("0:19", SampleLength.clock(19_999))
        assertEquals("1:05", SampleLength.clock(65_000))
        assertEquals("3:00", SampleLength.clock(SampleLength.MAX_MS))
    }

    @Test
    fun `a sample shorter than the minimum is not worth sending`() {
        assertFalse(SampleLength.longEnough(19_999, 20_000))
        assertTrue(SampleLength.longEnough(20_000, 20_000))
    }

    @Test
    fun `seconds round to the nearest`() {
        assertEquals(12L, SampleLength.seconds(12_345))
        assertEquals(13L, SampleLength.seconds(12_500))
        assertEquals(20L, SampleLength.seconds(20_000))
    }

    @Test
    fun `the longest sample stays far under the gateway's 10 MiB`() {
        val bytes = SampleLength.MAX_MS / 1000 * it.manentlabs.app.audio.AacWriter.BIT_RATE / 8
        assertTrue(bytes < 10L * 1024 * 1024 / 4)
    }

    /** About 25 to 30 seconds read aloud: 65 to 90 words at a calm pace, in every language. */
    @Test
    fun `the passage takes about half a minute to read`() {
        val res = File("src/main/res")
        val files = res.listFiles { f -> f.name.startsWith("values") }!!.map { File(it, "strings_selfvoice.xml") }.filter { it.isFile }
        assertTrue(files.size >= 2)
        for (file in files) {
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
            val strings = doc.getElementsByTagName("string")
            val passage = (0 until strings.length).map { strings.item(it) }
                .single { it.attributes.getNamedItem("name").nodeValue == "self_voice_passage" }.textContent
            val words = passage.split(Regex("\\s+")).count { it.isNotBlank() }
            assertTrue("${file.parentFile.name}: $words words", words in 65..90)
        }
    }
}
