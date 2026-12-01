// SPDX-License-Identifier: MIT

package it.manentlabs.app.knownvoices

import it.manentlabs.app.gateway.GatewayApi
import it.manentlabs.app.gateway.GatewayClients
import it.manentlabs.app.gateway.GatewayError
import it.manentlabs.app.gateway.GatewayPerson
import it.manentlabs.app.gateway.KnownVoice
import it.manentlabs.app.gateway.KnownVoiceRefusal
import it.manentlabs.app.gateway.KnownVoiceWho
import it.manentlabs.app.gateway.KnownVoicesStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class KnownVoicesTest {
    @get:Rule
    val files = TemporaryFolder()

    private val server = MockWebServer()
    private lateinit var client: OkHttpClient

    @Before
    fun start() {
        server.start()
        client = OkHttpClient()
    }

    @After
    fun stop() = server.shutdown()

    private fun newApi(token: String = "tok"): GatewayApi =
        GatewayApi(server.url("/"), token, null, "dev-1", GatewayClients(client, client, client))

    private fun reply(code: Int = 200, body: String = "{}") =
        server.enqueue(MockResponse().setResponseCode(code).setBody(body))

    private fun audioFile() = files.newFile().apply { writeBytes(byteArrayOf(1, 2, 3)) }

    @Test
    fun `check is pairing-scoped and resets when pairing changes`() = runBlocking {
        val api1 = newApi("tok-1")
        val apiFlow = MutableStateFlow<GatewayApi?>(null)
        val repo = KnownVoices(apiFlow)

        assertEquals(KnownVoicesCheck.NotPaired, repo.check.first())

        apiFlow.value = api1
        assertEquals(KnownVoicesCheck.Checking, repo.check.first())

        reply(body = """{"setting":"match","ready":true,"minSpeechMs":20000,"voices":[]}""")
        repo.refresh()
        assertEquals(
            KnownVoicesCheck.Answered(KnownVoicesStatus("match", true, 20_000, emptyList())),
            repo.check.first(),
        )

        // Switching pairing hides the previous pairing's answer immediately.
        apiFlow.value = newApi("tok-2")
        assertEquals(KnownVoicesCheck.Checking, repo.check.first())

        apiFlow.value = null
        assertEquals(KnownVoicesCheck.NotPaired, repo.check.first())
    }

    @Test
    fun `refresh maps 404 and 403 to Unsupported and 500 to Failed`() = runBlocking {
        val repo = KnownVoices(MutableStateFlow(newApi()))

        reply(404, """{"error":"not found"}""")
        repo.refresh()
        assertEquals(KnownVoicesCheck.Unsupported, repo.check.first())

        reply(403, """{"error":"forbidden"}""")
        repo.refresh()
        assertEquals(KnownVoicesCheck.Unsupported, repo.check.first())

        reply(500, """{"error":"boom"}""")
        repo.refresh()
        assertTrue(repo.check.first() is KnownVoicesCheck.Failed)
    }

    @Test
    fun `enrol appends new voice and replaces existing voice in place`() = runBlocking {
        val repo = KnownVoices(MutableStateFlow(newApi()))
        reply(
            body = """{"setting":"match","ready":true,"minSpeechMs":20000,"voices":[
                {"id":"v-1","personId":"p-1","name":"Ada","enrolledAt":"2026-12-01T10:00:00Z","speechMs":22000,"current":false}
            ]}""",
        )
        repo.refresh()

        // Add new voice.
        reply(
            code = 201,
            body = """{"id":"v-2","personId":null,"name":"Marco","enrolledAt":"2026-12-01T11:00:00Z","speechMs":25000,"current":true}""",
        )
        val added = repo.enrol(audioFile(), KnownVoiceWho.Name("Marco"))
        assertEquals(
            KnownVoiceEnrolOutcome.Enrolled(KnownVoice("v-2", null, "Marco", "2026-12-01T11:00:00Z", 25_000, true)),
            added,
        )
        val afterAdd = (repo.check.first() as KnownVoicesCheck.Answered).status.voices
        assertEquals(listOf("v-1", "v-2"), afterAdd.map { it.id })

        // Re-enrol v-1 in place.
        reply(
            code = 200,
            body = """{"id":"v-1","personId":"p-1","name":"Ada","enrolledAt":"2026-12-01T12:00:00Z","speechMs":27000,"current":true}""",
        )
        val updated = repo.enrol(audioFile(), KnownVoiceWho.Person("p-1"), voiceId = "v-1")
        assertTrue(updated is KnownVoiceEnrolOutcome.Enrolled)
        val afterUpdate = (repo.check.first() as KnownVoicesCheck.Answered).status.voices
        assertEquals(listOf("v-1", "v-2"), afterUpdate.map { it.id })
        assertTrue(afterUpdate.first().current)
        assertEquals(27_000L, afterUpdate.first().speechMs)
    }

    @Test
    fun `enrol auto-refreshes on Off, Superseded, VoicesUnavailable, and 404`() = runBlocking {
        val repo = KnownVoices(MutableStateFlow(newApi()))
        val matchBody = """{"setting":"match","ready":true,"minSpeechMs":20000,"voices":[]}"""
        val offBody = """{"setting":"off","ready":true,"minSpeechMs":20000,"voices":[]}"""

        // Off -> refreshes.
        reply(409, """{"error":"off","code":"KNOWN_VOICES_OFF"}""")
        reply(200, offBody)
        assertEquals(KnownVoiceEnrolOutcome.Refused(KnownVoiceRefusal.Off), repo.enrol(audioFile(), KnownVoiceWho.Name("Ada")))
        assertEquals("POST", server.takeRequest().method)
        assertEquals("GET", server.takeRequest().method)
        assertEquals(KnownVoicesStatus("off", true, 20_000, emptyList()), (repo.check.first() as KnownVoicesCheck.Answered).status)

        // Superseded -> refreshes.
        reply(409, """{"error":"superseded","code":"VOICE_SUPERSEDED"}""")
        reply(200, matchBody)
        assertEquals(KnownVoiceEnrolOutcome.Refused(KnownVoiceRefusal.Superseded), repo.enrol(audioFile(), KnownVoiceWho.Name("Ada")))
        assertEquals("POST", server.takeRequest().method)
        assertEquals("GET", server.takeRequest().method)

        // VoicesUnavailable -> refreshes.
        reply(503, """{"error":"unavailable","code":"VOICES_UNAVAILABLE"}""")
        reply(200, """{"setting":"match","ready":false,"minSpeechMs":20000,"voices":[]}""")
        assertEquals(
            KnownVoiceEnrolOutcome.Refused(KnownVoiceRefusal.VoicesUnavailable),
            repo.enrol(audioFile(), KnownVoiceWho.Name("Ada")),
        )
        assertEquals("POST", server.takeRequest().method)
        assertEquals("GET", server.takeRequest().method)

        // 404 on re-enrolment -> refreshes.
        reply(404, """{"error":"voice not found"}""")
        reply(200, matchBody)
        val missing = repo.enrol(audioFile(), KnownVoiceWho.Name("Ada"), voiceId = "v-gone")
        assertTrue((missing as KnownVoiceEnrolOutcome.Failed).error is GatewayError.NotFound)
        assertEquals("POST", server.takeRequest().method)
        assertEquals("GET", server.takeRequest().method)

        // TooShort -> does NOT trigger refresh.
        reply(422, """{"error":"short","code":"VOICE_TOO_SHORT","detail":{"speechMs":8000,"minSpeechMs":20000}}""")
        assertEquals(
            KnownVoiceEnrolOutcome.Refused(KnownVoiceRefusal.TooShort(8_000, 20_000)),
            repo.enrol(audioFile(), KnownVoiceWho.Name("Ada")),
        )
        assertEquals("POST", server.takeRequest().method)
        assertEquals(0, server.requestCount - 9)
    }

    @Test
    fun `delete removes voice, treats 404 as gone, and returns other errors`() = runBlocking {
        val repo = KnownVoices(MutableStateFlow(newApi()))
        reply(
            body = """{"setting":"match","ready":true,"minSpeechMs":20000,"voices":[
                {"id":"v-1","personId":null,"name":"Ada","enrolledAt":"2026-12-01T10:00:00Z","speechMs":22000,"current":true}
            ]}""",
        )
        repo.refresh()

        server.enqueue(MockResponse().setResponseCode(204))
        reply(body = """{"setting":"match","ready":true,"minSpeechMs":20000,"voices":[]}""")
        assertNull(repo.delete("v-1"))
        assertTrue((repo.check.first() as KnownVoicesCheck.Answered).status.voices.isEmpty())

        reply(404, """{"error":"voice not found"}""")
        reply(body = """{"setting":"match","ready":true,"minSpeechMs":20000,"voices":[]}""")
        assertNull(repo.delete("v-1"))

        reply(500, """{"error":"server error"}""")
        assertTrue(repo.delete("v-1") is GatewayError.Server)
    }

    @Test
    fun `searchPeople filters out isSelf and maps 403 to Forbidden`() = runBlocking {
        val repo = KnownVoices(MutableStateFlow(newApi()))
        reply(
            body = """{"items":[
                {"id":"p-me","canonicalName":"Owner","isSelf":true},
                {"id":"p-1","canonicalName":"Ada","isSelf":false},
                {"id":"p-2","canonicalName":"Marco","isSelf":false}
            ]}""",
        )
        val found = repo.searchPeople("a")
        assertEquals(
            PeopleSearchOutcome.Found(listOf(GatewayPerson("p-1", "Ada", false), GatewayPerson("p-2", "Marco", false))),
            found,
        )

        reply(403, """{"error":"missing read scope"}""")
        assertEquals(PeopleSearchOutcome.Forbidden, repo.searchPeople("a"))

        val unpaired = KnownVoices(MutableStateFlow(null))
        assertEquals(PeopleSearchOutcome.NotPaired, unpaired.searchPeople("a"))
    }
}
