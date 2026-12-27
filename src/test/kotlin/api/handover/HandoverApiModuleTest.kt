package api.handover

import com.jaoafa.vcspeaker.VCSpeaker
import com.jaoafa.vcspeaker.api.handover.HandoverApiModule
import com.jaoafa.vcspeaker.api.handover.HandoverApiModule.Companion.HandoverJson
import com.jaoafa.vcspeaker.api.handover.types.HandoverCredential
import com.jaoafa.vcspeaker.api.handover.types.HandoverSequence
import com.jaoafa.vcspeaker.handover.state.State
import com.jaoafa.vcspeaker.tts.Speech
import com.jaoafa.vcspeaker.tts.SpeechActor
import com.jaoafa.vcspeaker.tts.Voice
import com.jaoafa.vcspeaker.tts.narrators.NarratorState
import com.jaoafa.vcspeaker.tts.providers.soundmoji.SoundmojiContext
import com.jaoafa.vcspeaker.tts.providers.voicetext.VoiceTextContext
import dev.kord.common.entity.Snowflake
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.testing.*
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkAll

class HandoverApiModuleTest : FunSpec({
    val selfCredential = HandoverCredential(id = "current-server", token = "current-token-123")
    val peerId = "server-id"

    val sampleState = State(
        args = arrayOf("--some-option", "optopt"),
        narrators = listOf(
            NarratorState(
                guildId = Snowflake(10L),
                channelId = Snowflake(20L),
                queue = listOf(
                    Speech(
                        actor = SpeechActor.User,
                        guildName = "Nanka Guild",
                        contexts = listOf(
                            VoiceTextContext(voice = Voice(), text = "test text"),
                            SoundmojiContext(id = Snowflake(99L))
                        ),
                        tracks = emptyList()
                    )
                )
            )
        )
    )

    fun createModule(
        stateProvider: () -> State = { sampleState },
        onReadyCalled: suspend () -> Unit = {},
        onShutdownRequested: () -> Unit = {}
    ) = HandoverApiModule(
        selfCredential = selfCredential,
        stateProvider = stateProvider,
        onReadyCalled = onReadyCalled,
        onShutdownRequested = onShutdownRequested
    )

    beforeSpec {
        mockkObject(VCSpeaker)
        every { VCSpeaker.version } returns "0.0.0-test"
    }

    afterSpec {
        unmockkAll()
    }

    test("GET /version returns the current version") {
        val module = createModule()
        testApplication {
            application { with(module) { module() } }

            val response = client.get("/version")

            response.status shouldBe HttpStatusCode.OK
            response.bodyAsText() shouldBe "0.0.0-test"
        }
    }

    test("POST /update/init returns Unauthorized when credential is invalid") {
        val module = createModule()
        testApplication {
            application { with(module) { module() } }

            val noAuthRequest = client.post("/update/init") {
                contentType(ContentType.Application.Json)
                setBody(HandoverJson.encodeToString(HandoverSequence.serializer(), HandoverSequence.Init))
            }

            val invalidTokenRequest = client.post("/update/init") {
                contentType(ContentType.Application.Json)
                basicAuth(peerId, "invalid-token")
                setBody(HandoverJson.encodeToString(HandoverSequence.serializer(), HandoverSequence.Init))
            }

            noAuthRequest.status shouldBe HttpStatusCode.Unauthorized
            invalidTokenRequest.status shouldBe HttpStatusCode.Unauthorized
        }
    }

    test("POST /update/init returns Bad Request when request sequence is not Init") {
        val module = createModule()
        testApplication {
            application { with(module) { module() } }

            val response = client.post("/update/init") {
                contentType(ContentType.Application.Json)
                basicAuth(peerId, selfCredential.token)
                setBody(HandoverJson.encodeToString(HandoverSequence.serializer(), HandoverSequence.Ready))
            }

            response.status shouldBe HttpStatusCode.BadRequest
            module.sequence shouldBe HandoverSequence.Init
        }
    }

    test("POST /update/init transfers State") {
        val module = createModule()
        testApplication {
            application { with(module) { module() } }

            val response = client.post("/update/init") {
                contentType(ContentType.Application.Json)
                basicAuth(peerId, selfCredential.token)
                setBody(HandoverJson.encodeToString(HandoverSequence.serializer(), HandoverSequence.Init))
            }

            response.status shouldBe HttpStatusCode.OK
            module.peerId shouldBe peerId
            module.sequence shouldBe HandoverSequence.Ready

            val receivedState = HandoverJson.decodeFromString(State.serializer(), response.bodyAsText())
            receivedState.args.toList() shouldContainExactly sampleState.args.toList()
            receivedState.narrators shouldBe sampleState.narrators
        }
    }

    test("POST /update/init returns Bad Request to duplicate calls") {
        val module = createModule()
        testApplication {
            application { with(module) { module() } }

            val first = client.post("/update/init") {
                contentType(ContentType.Application.Json)
                basicAuth(peerId, selfCredential.token)
                setBody(HandoverJson.encodeToString(HandoverSequence.serializer(), HandoverSequence.Init))
            }

            val second = client.post("/update/init") {
                contentType(ContentType.Application.Json)
                basicAuth(peerId, selfCredential.token)
                setBody(HandoverJson.encodeToString(HandoverSequence.serializer(), HandoverSequence.Init))
            }

            first.status shouldBe HttpStatusCode.OK
            second.status shouldBe HttpStatusCode.BadRequest
        }
    }

    test("POST /update/ready returns Bad Request when called out-of-order") {
        val module = createModule()

        testApplication {
            application { with(module) { module() } }

            val response = client.post("/update/ready") {
                contentType(ContentType.Application.Json)
                basicAuth(peerId, selfCredential.token)
                setBody(HandoverJson.encodeToString(HandoverSequence.serializer(), HandoverSequence.Ready))
            }

            response.status shouldBe HttpStatusCode.BadRequest
        }
    }

    test("POST /update/ready returns Unauthorized for invalid peerId") {
        var readyCalled = false
        val module = createModule(onReadyCalled = { readyCalled = true })

        testApplication {
            application { with(module) { module() } }

            val initResponse = client.post("/update/init") {
                contentType(ContentType.Application.Json)
                basicAuth(peerId, selfCredential.token)
                setBody(HandoverJson.encodeToString(HandoverSequence.serializer(), HandoverSequence.Init))
            }

            val readyResponse = client.post("/update/ready") {
                contentType(ContentType.Application.Json)
                basicAuth("invalid-peer", selfCredential.token)
                setBody(HandoverJson.encodeToString(HandoverSequence.serializer(), HandoverSequence.Ready))
            }

            initResponse.status shouldBe HttpStatusCode.OK
            readyResponse.status shouldBe HttpStatusCode.Unauthorized
            readyCalled shouldBe false
            module.sequence shouldBe HandoverSequence.Ready
        }
    }
})
