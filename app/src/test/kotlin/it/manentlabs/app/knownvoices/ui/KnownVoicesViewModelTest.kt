// SPDX-License-Identifier: MIT

package it.manentlabs.app.knownvoices.ui

import it.manentlabs.app.gateway.GatewayApi
import it.manentlabs.app.gateway.GatewayClients
import it.manentlabs.app.gateway.GatewayPerson
import it.manentlabs.app.gateway.KnownVoice
import it.manentlabs.app.gateway.KnownVoiceRefusal
import it.manentlabs.app.gateway.KnownVoiceWho
import it.manentlabs.app.knownvoices.KnownVoices
import it.manentlabs.app.knownvoices.KnownVoicesCheck
import it.manentlabs.app.recording.RecordingStatus
import it.manentlabs.app.selfvoice.SampleCapture
import it.manentlabs.app.selfvoice.SampleSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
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
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class KnownVoicesViewModelTest {
    @get:Rule
    val files = TemporaryFolder()

    private val server = MockWebServer()
    private val mainDispatcher = StandardTestDispatcher()

    private class FakeSource : SampleSource {
        var cancelled = 0
        override var lost = false
        override fun start(file: File): Boolean {
            file.writeBytes(byteArrayOf(9, 8, 7))
            return true
        }
        override fun stop(): Boolean = true
        override fun cancel() { cancelled++ }
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
        Dispatchers.resetMain()
    }

    private fun reply(code: Int = 200, body: String = "{}") =
        server.enqueue(MockResponse().setResponseCode(code).setBody(body))

    private fun TestScope.newViewModel(
        sampleFile: File = File(files.root, "known-voice.m4a"),
        phone: FakeSource = FakeSource(),
        worn: FakeSource = FakeSource(),
        wearableReady: Boolean = false,
    ): KnownVoicesViewModel {
        val client = OkHttpClient()
        val api = GatewayApi(server.url("/"), "tok", null, "dev-1", GatewayClients(client, client, client))
        val repo = KnownVoices(MutableStateFlow(api))
        return KnownVoicesViewModel(
            knownVoices = repo,
            captureFactory = { scope ->
                SampleCapture(
                    scope = scope,
                    file = sampleFile,
                    phone = phone,
                    worn = worn,
                    recordingStatus = MutableStateFlow(RecordingStatus.Idle),
                    wearableName = "Omi",
                    wearableReady = MutableStateFlow(wearableReady),
                    clock = { testScheduler.currentTime },
                )
            },
            searchDebounceMs = 250L,
        )
    }

    private fun awaitRequests(expected: Int) {
        val deadline = System.currentTimeMillis() + 3_000
        while (server.requestCount < expected && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
        }
    }

    private fun TestScope.drainUntil(predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 3_000
        while (!predicate() && System.currentTimeMillis() < deadline) {
            runCurrent()
            Thread.sleep(10)
        }
        runCurrent()
    }

    @Test
    fun `two-step add via person picker debounces search, enrols, and cleans up temp file`() = runTest(mainDispatcher) {
        val sampleFile = File(files.root, "known-voice.m4a")
        reply(body = """{"setting":"match","ready":true,"minSpeechMs":20000,"voices":[]}""")
        val vm = newViewModel(sampleFile = sampleFile)
        drainUntil { vm.check.value is KnownVoicesCheck.Answered }

        // Open step 1 -> immediate initial search, filters out isSelf.
        reply(
            body = """{"items":[
                {"id":"p-self","canonicalName":"Me","isSelf":true},
                {"id":"p-1","canonicalName":"Ada","isSelf":false}
            ]}""",
        )
        vm.startAdd()
        assertEquals(KnownVoicesStep.PickWho, vm.step.value)
        drainUntil { vm.who.value.search is PeopleSearchState.Loaded }
        assertEquals(listOf(GatewayPerson("p-1", "Ada", false)), (vm.who.value.search as PeopleSearchState.Loaded).people)

        // Typing debounces search: only the latest query runs.
        reply(body = """{"items":[{"id":"p-2","canonicalName":"Elena","isSelf":false}]}""")
        vm.onQueryChange("E")
        advanceTimeBy(100)
        vm.onQueryChange("El")
        advanceTimeBy(100)
        runCurrent()
        assertEquals(2, server.requestCount)
        advanceTimeBy(160)
        drainUntil {
            (vm.who.value.search as? PeopleSearchState.Loaded)?.people == listOf(GatewayPerson("p-2", "Elena", false))
        }

        // Pick person directly to move to step 2.
        assertFalse(vm.who.value.canContinue)
        vm.pickPerson(GatewayPerson("p-2", "Elena", false))
        assertEquals(
            KnownVoicesStep.ReadAloud(EnrolTarget(KnownVoiceWho.Person("p-2"), "Elena", voiceId = null)),
            vm.step.value,
        )

        // Record for 22 s and send.
        reply(
            code = 201,
            body = """{"id":"v-2","personId":"p-2","name":"Elena","enrolledAt":"2026-12-01T12:00:00Z","speechMs":22000,"current":true}""",
        )
        vm.record()
        assertTrue(sampleFile.exists())
        advanceTimeBy(22_000)
        runCurrent()
        vm.stopAndSend()
        drainUntil { vm.step.value == KnownVoicesStep.List }

        assertFalse(sampleFile.exists())
        assertEquals(KnownVoicesNotice.Enrolled("Elena"), vm.notice.value)
        val voices = (vm.check.value as KnownVoicesCheck.Answered).status.voices
        assertEquals(listOf("v-2"), voices.map { it.id })
    }

    @Test
    fun `403 on people search falls back cleanly to entering a name`() = runTest(mainDispatcher) {
        reply(body = """{"setting":"match","ready":true,"minSpeechMs":20000,"voices":[]}""")
        val vm = newViewModel()
        drainUntil { vm.check.value is KnownVoicesCheck.Answered }

        reply(403, """{"error":"missing read scope"}""")
        vm.startAdd()
        drainUntil { vm.who.value.peopleForbidden }

        assertEquals(WhoMode.NAME, vm.who.value.mode)
        assertFalse(vm.who.value.canContinue)

        vm.onNameChange("   ")
        assertFalse(vm.who.value.canContinue)

        vm.onNameChange("a".repeat(121))
        assertTrue(vm.who.value.nameTooLong)
        assertFalse(vm.who.value.canContinue)

        vm.onNameChange("  Marco  ")
        assertFalse(vm.who.value.nameTooLong)
        assertTrue(vm.who.value.canContinue)
        vm.confirmWho()
        assertEquals(
            KnownVoicesStep.ReadAloud(EnrolTarget(KnownVoiceWho.Name("Marco"), "Marco", voiceId = null)),
            vm.step.value,
        )
    }

    @Test
    fun `re-enrol skips identity picking, sends voiceId, and handles 404 cleanly`() = runTest(mainDispatcher) {
        val sampleFile = File(files.root, "known-voice.m4a")
        val existing = KnownVoice("v-1", null, "Marco", "2026-12-01T10:00:00Z", 21_000, current = false)
        reply(
            body = """{"setting":"match","ready":true,"minSpeechMs":20000,"voices":[
                {"id":"v-1","personId":null,"name":"Marco","enrolledAt":"2026-12-01T10:00:00Z","speechMs":21000,"current":false}
            ]}""",
        )
        val vm = newViewModel(sampleFile = sampleFile)
        drainUntil { vm.check.value is KnownVoicesCheck.Answered }

        vm.startReenrol(existing)
        assertEquals(
            KnownVoicesStep.ReadAloud(EnrolTarget(KnownVoiceWho.Name("Marco"), "Marco", voiceId = "v-1")),
            vm.step.value,
        )

        // Gateway returns 404 (deleted meanwhile) -> auto-refreshes and returns to List with VoiceNotFound.
        reply(404, """{"error":"voice not found"}""")
        reply(body = """{"setting":"match","ready":true,"minSpeechMs":20000,"voices":[]}""")
        vm.record()
        advanceTimeBy(21_000)
        runCurrent()
        vm.stopAndSend()
        drainUntil { vm.step.value == KnownVoicesStep.List }

        assertFalse(sampleFile.exists())
        assertEquals(KnownVoicesNotice.VoiceNotFound, vm.notice.value)
        assertTrue((vm.check.value as KnownVoicesCheck.Answered).status.voices.isEmpty())
    }

    @Test
    fun `refusal stays on ReadAloud and deletes temp file, cancel drops recording without uploading`() = runTest(mainDispatcher) {
        val sampleFile = File(files.root, "known-voice.m4a")
        val phone = FakeSource()
        reply(body = """{"setting":"match","ready":true,"minSpeechMs":20000,"voices":[]}""")
        val vm = newViewModel(sampleFile = sampleFile, phone = phone)
        drainUntil { vm.check.value is KnownVoicesCheck.Answered }

        vm.startReenrol(KnownVoice("v-1", null, "Ada", "2026-12-01T10:00:00Z", 21_000, current = true))
        reply(422, """{"error":"several","code":"VOICE_SEVERAL_VOICES"}""")
        vm.record()
        advanceTimeBy(21_000)
        runCurrent()
        vm.stopAndSend()
        drainUntil { vm.notice.value is KnownVoicesNotice.Refused }

        assertEquals(KnownVoicesNotice.Refused(KnownVoiceRefusal.SeveralVoices), vm.notice.value)
        assertTrue(vm.step.value is KnownVoicesStep.ReadAloud)
        assertFalse(sampleFile.exists())

        // Recording cancelled on ON_STOP deletes temp file and makes no extra request.
        val before = server.requestCount
        vm.record()
        assertTrue(sampleFile.exists())
        advanceTimeBy(5_000)
        runCurrent()
        vm.cancelRecording()
        assertFalse(sampleFile.exists())
        assertEquals(1, phone.cancelled)
        assertEquals(before, server.requestCount)
    }

    @Test
    fun `delete removes voice and updates notice`() = runTest(mainDispatcher) {
        reply(
            body = """{"setting":"match","ready":true,"minSpeechMs":20000,"voices":[
                {"id":"v-1","personId":null,"name":"Ada","enrolledAt":"2026-12-01T10:00:00Z","speechMs":21000,"current":true}
            ]}""",
        )
        val vm = newViewModel()
        drainUntil { vm.check.value is KnownVoicesCheck.Answered }

        server.enqueue(MockResponse().setResponseCode(204))
        reply(body = """{"setting":"match","ready":true,"minSpeechMs":20000,"voices":[]}""")
        vm.delete("v-1")
        awaitRequests(3)
        drainUntil { vm.notice.value == KnownVoicesNotice.Deleted }

        assertEquals(KnownVoicesNotice.Deleted, vm.notice.value)
        assertTrue((vm.check.value as KnownVoicesCheck.Answered).status.voices.isEmpty())
        vm.dismissNotice()
        assertNull(vm.notice.value)
    }
}
