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
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SelfVoiceApiTest {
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

    private fun refusal(code: Int, body: String): SelfVoiceRefusal? {
        reply(code, body)
        val audio = files.newFile().apply { writeBytes(byteArrayOf(1)) }
        return try {
            runBlocking { api.enrolSelfVoice(audio) }
            throw AssertionError("expected a refusal")
        } catch (e: GatewayError) {
            SelfVoiceRefusal.of(e)
        }
    }

    @Test
    fun `the status is read fresh, with its profile`() {
        reply(
            body = """{"setting":"match","ready":true,"minSpeechMs":20000,
                "profile":{"enrolledAt":"2026-11-30T10:00:00.000Z","speechMs":27400,"current":false}}""",
        )
        val status = runBlocking { api.selfVoice() }
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/gw/recordings/self-voice", request.path)
        assertEquals("no-store", request.getHeader("Cache-Control"))
        assertTrue(status.matching)
        assertTrue(status.ready)
        assertEquals(20_000L, status.minSpeechMs)
        assertEquals(SelfVoiceProfile("2026-11-30T10:00:00.000Z", 27_400, current = false), status.profile)
    }

    @Test
    fun `a gateway with the feature off has no profile and does not match`() {
        reply(body = """{"setting":"off","ready":false,"minSpeechMs":20000,"profile":null}""")
        val status = runBlocking { api.selfVoice() }
        assertFalse(status.matching)
        assertNull(status.profile)
    }

    @Test
    fun `a sample goes as one multipart audio part`() {
        val audio = files.newFile("self-voice.m4a").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        reply(body = """{"setting":"match","ready":true,"minSpeechMs":20000,"profile":{"enrolledAt":"2026-11-30T10:00:00Z","speechMs":24000,"current":true}}""")
        val status = runBlocking { api.enrolSelfVoice(audio) }
        val request = server.takeRequest()
        assertEquals("PUT", request.method)
        assertEquals("/gw/recordings/self-voice", request.path)
        assertEquals("Bearer tok", request.getHeader("Authorization"))
        assertTrue(request.getHeader("Content-Type")!!.startsWith("multipart/form-data"))
        val body = request.body.readUtf8()
        assertTrue(body.contains("""name="audio"; filename="self-voice.m4a""""))
        assertTrue(body.contains("Content-Type: audio/mp4"))
        assertEquals(1, Regex("Content-Disposition").findAll(body).count())
        assertEquals(24_000L, status.profile?.speechMs)
    }

    @Test
    fun `delete expects no body`() {
        server.enqueue(MockResponse().setResponseCode(204))
        runBlocking { api.deleteSelfVoice() }
        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/gw/recordings/self-voice", request.path)
    }

    @Test
    fun `each refusal is told apart by its code`() {
        fun envelope(code: String, detail: String = "") = """{"error":"x","code":"$code"$detail}"""
        assertEquals(SelfVoiceRefusal.Off, refusal(409, envelope("SELF_VOICE_OFF")))
        assertEquals(SelfVoiceRefusal.VoicesUnavailable, refusal(503, envelope("VOICES_UNAVAILABLE")))
        assertEquals(SelfVoiceRefusal.Unreadable, refusal(422, envelope("SELF_VOICE_UNREADABLE")))
        assertEquals(SelfVoiceRefusal.SeveralVoices, refusal(422, envelope("SELF_VOICE_SEVERAL_VOICES")))
        assertEquals(SelfVoiceRefusal.Superseded, refusal(409, envelope("SELF_VOICE_SUPERSEDED")))
        assertEquals(
            SelfVoiceRefusal.TooShort(12_345, 20_000),
            refusal(422, envelope("SELF_VOICE_TOO_SHORT", ""","detail":{"speechMs":12345,"minSpeechMs":20000}""")),
        )
        assertEquals(SelfVoiceRefusal.TooShort(null, null), refusal(422, envelope("SELF_VOICE_TOO_SHORT")))
    }

    @Test
    fun `other failures are not refusals`() {
        assertNull(refusal(413, """{"error":"too large","code":"PAYLOAD_TOO_LARGE"}"""))
        assertNull(refusal(502, "<html>bad gateway</html>"))
        assertNull(SelfVoiceRefusal.of(GatewayError.Unauthorized()))
    }
}
