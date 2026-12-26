package api.handover

import com.jaoafa.vcspeaker.api.handover.HandoverServer
import com.jaoafa.vcspeaker.api.handover.types.HandoverCredential
import com.jaoafa.vcspeaker.handover.HandoverClient
import com.jaoafa.vcspeaker.handover.state.State
import com.jaoafa.vcspeaker.handover.state.StateManager
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkAll
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.milliseconds

class HandoverServerTest : FunSpec({
    val expectedState = State(args = arrayOf("--some-option", "optopt"), narrators = emptyList())

    beforeSpec {
        mockkObject(StateManager)
        every { StateManager.prepareTransfer() } returns expectedState
    }

    afterSpec {
        unmockkAll()
    }

    test("start HandoverServer and complete handover") {
        val credential = HandoverCredential.generate()

        val serverReadyDeferred = CompletableDeferred<HandoverServer>()
        val exitDeferred = CompletableDeferred<Int>()

        var readyCalled = false
        var receivedState: State? = null
        var clientCompleted = false

        val server = HandoverServer(
            selfCredential = credential,
            onReadyCalled = { readyCalled = true },
            onServerReady = { serverReadyDeferred.complete(it) },
            exitHandler = { code -> exitDeferred.complete(code) }
        )

        try {
            server.start()

            val readyServer = withTimeout(10_000.milliseconds) { serverReadyDeferred.await() }
            readyServer.selfPort shouldBeGreaterThan 0

            val info = readyServer.getConnectionInfo()
            info.port shouldBe readyServer.selfPort
            info.credential shouldBe credential

            HandoverClient(info, selfId = "latest-integration").start(
                onStateReceived = { state -> receivedState = state },
                onComplete = { clientCompleted = true }
            )

            withTimeout(10_000.milliseconds) { exitDeferred.await() } shouldBe 0
            readyCalled shouldBe true
            clientCompleted shouldBe true
            receivedState?.args?.toList() shouldContainExactly expectedState.args.toList()
            receivedState?.narrators shouldBe emptyList()
        } finally {
            server.stopSuspend()
        }
    }
})
