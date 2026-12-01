// SPDX-License-Identifier: MIT

package it.manentlabs.app.gateway

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class KnownVoicesApiTest {
    @get:Rule
    val files = TemporaryFolder()

    private val server = MockWebServer()
    private lateinit var api: GatewayApi

    @Before
    fun start() {
        server.start()
        val client = OkHttpClient()
        api = GatewayApi(server.url("/gw/"), "tok", null, "dev-1", GatewayClients(client, client, client))
    }

    @After
    fun stop() = server.shutdown()

    private fun reply(code: Int = 200, body: String = "{}") = server.enqueue(MockResponse().setResponseCode(code).setBody(body))

    private fun refusal(code: Int, body: String): KnownVoiceRefusal? {
        reply(code, body)
        val audio = files.newFile().apply { writeBytes(byteArrayOf(1)) }
        return try {
            runBlocking { api.enrolKnownVoice(audio, KnownVoiceWho.Name("Ada")) }
            throw AssertionError("expected a failure")
        } catch (e: GatewayError) {
            KnownVoiceRefusal.of(e)
        }
    }

    @Test
    fun `E15 reads status fresh with enrolled voices including nullable fields`() {
        reply(
            body = """{"setting":"match","ready":true,"minSpeechMs":20000,"voices":[
                {"id":"v-1","personId":"p-1","name":"Ada","enrolledAt":"2026-12-01T10:00:00Z","speechMs":24500,"current":true},
                {"id":"v-2","personId":null,"name":"Marco","enrolledAt":"2026-12-01T11:00:00Z","speechMs":21000,"current":false},
                {"id":"v-3","personId":"p-gone","name":null,"enrolledAt":"2026-12-01T12:00:00Z","speechMs":22000,"current":true}
            ]}""",
        )
        val status = runBlocking { api.knownVoices() }
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/gw/recordings/voices", request.path)
        assertEquals("no-store", request.getHeader("Cache-Control"))
        assertTrue(status.matching)
        assertTrue(status.ready)
        assertEquals(20_000L, status.minSpeechMs)
        assertEquals(
            listOf(
                KnownVoice("v-1", "p-1", "Ada", "2026-12-01T10:00:00Z", 24_500, current = true),
                KnownVoice("v-2", null, "Marco", "2026-12-01T11:00:00Z", 21_000, current = false),
                KnownVoice("v-3", "p-gone", null, "2026-12-01T12:00:00Z", 22_000, current = true),
            ),
            status.voices,
        )
    }

    @Test
    fun `E15 reports feature off with empty voices`() {
        reply(body = """{"setting":"off","ready":false,"minSpeechMs":20000,"voices":[]}""")
        val status = runBlocking { api.knownVoices() }
        assertFalse(status.matching)
        assertFalse(status.ready)
        assertTrue(status.voices.isEmpty())
    }

    @Test
    fun `E16 enrols by personId with 201 and audio multipart`() {
        val audio = files.newFile("known-voice.m4a").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        reply(
            code = 201,
            body = """{"id":"v-1","personId":"p-42","name":"Ada","enrolledAt":"2026-12-01T10:00:00Z","speechMs":25000,"current":true}""",
        )
        val voice = runBlocking { api.enrolKnownVoice(audio, KnownVoiceWho.Person("p-42")) }
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/gw/recordings/voices", request.path)
        assertEquals("Bearer tok", request.getHeader("Authorization"))
        assertTrue(request.getHeader("Content-Type")!!.startsWith("multipart/form-data"))
        val body = request.body.readUtf8()
        assertTrue(body.contains("""name="audio"; filename="known-voice.m4a""""))
        assertTrue(body.contains("Content-Type: audio/mp4"))
        assertTrue(body.contains("""name="personId""""))
        assertTrue(body.contains("p-42"))
        assertFalse(body.contains("""name="name""""))
        assertFalse(body.contains("""name="voiceId""""))
        assertEquals(KnownVoice("v-1", "p-42", "Ada", "2026-12-01T10:00:00Z", 25_000, true), voice)
    }

    @Test
    fun `E16 enrols by trimmed name and supports re-enrolment with voiceId and 200`() {
        val audio = files.newFile("known-voice.m4a").apply { writeBytes(byteArrayOf(4, 5, 6)) }
        reply(
            code = 200,
            body = """{"id":"v-9","personId":null,"name":"Marco","enrolledAt":"2026-12-01T10:05:00Z","speechMs":26000,"current":true}""",
        )
        val voice = runBlocking { api.enrolKnownVoice(audio, KnownVoiceWho.Name("  Marco  "), voiceId = "v-9") }
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/gw/recordings/voices", request.path)
        val body = request.body.readUtf8()
        assertTrue(body.contains("""name="name""""))
        assertTrue(body.contains("\r\n\r\nMarco\r\n"))
        assertTrue(body.contains("""name="voiceId""""))
        assertTrue(body.contains("\r\n\r\nv-9\r\n"))
        assertFalse(body.contains("""name="personId""""))
        assertEquals("v-9", voice.id)
        assertEquals("Marco", voice.name)
    }

    @Test
    fun `E17 deletes a voice expecting 204 and maps 404 to NotFound`() {
        server.enqueue(MockResponse().setResponseCode(204))
        runBlocking { api.deleteKnownVoice("v-1") }
        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/gw/recordings/voices/v-1", request.path)

        reply(404, """{"error":"voice not found"}""")
        try {
            runBlocking { api.deleteKnownVoice("v-missing") }
            fail("expected NotFound")
        } catch (e: GatewayError.NotFound) {
            assertEquals("voice not found", e.reason)
        }
    }

    @Test
    fun `each refusal code is mapped accurately`() {
        fun envelope(code: String, detail: String = "") = """{"error":"x","code":"$code"$detail}"""
        assertEquals(KnownVoiceRefusal.Off, refusal(409, envelope("KNOWN_VOICES_OFF")))
        assertEquals(KnownVoiceRefusal.VoicesUnavailable, refusal(503, envelope("VOICES_UNAVAILABLE")))
        assertEquals(KnownVoiceRefusal.Unreadable, refusal(422, envelope("VOICE_UNREADABLE")))
        assertEquals(KnownVoiceRefusal.SeveralVoices, refusal(422, envelope("VOICE_SEVERAL_VOICES")))
        assertEquals(KnownVoiceRefusal.Superseded, refusal(409, envelope("VOICE_SUPERSEDED")))
        assertEquals(
            KnownVoiceRefusal.TooShort(11_200, 20_000),
            refusal(422, envelope("VOICE_TOO_SHORT", ""","detail":{"speechMs":11200,"minSpeechMs":20000}""")),
        )
        assertEquals(KnownVoiceRefusal.TooShort(null, null), refusal(422, envelope("VOICE_TOO_SHORT")))
    }

    @Test
    fun `400, 404, and other failures are not refusals`() {
        assertNull(refusal(400, """{"error":"no such person"}"""))
        assertNull(refusal(404, """{"error":"voice not found"}"""))
        assertNull(refusal(413, """{"error":"too large","code":"PAYLOAD_TOO_LARGE"}"""))
        assertNull(refusal(502, "<html>bad gateway</html>"))
        assertNull(KnownVoiceRefusal.of(GatewayError.Unauthorized()))
    }
}
