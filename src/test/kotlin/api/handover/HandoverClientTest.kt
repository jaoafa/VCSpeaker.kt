package api.handover

import com.jaoafa.vcspeaker.api.handover.HandoverApiModule
import com.jaoafa.vcspeaker.api.handover.HandoverApiModule.Companion.HandoverJson
import com.jaoafa.vcspeaker.api.handover.types.HandoverConnectionInfo
import com.jaoafa.vcspeaker.api.handover.types.HandoverCredential
import com.jaoafa.vcspeaker.api.handover.types.HandoverSequence
import com.jaoafa.vcspeaker.handover.HandoverClient
import com.jaoafa.vcspeaker.handover.state.State
import com.jaoafa.vcspeaker.tts.Speech
import com.jaoafa.vcspeaker.tts.SpeechActor
import com.jaoafa.vcspeaker.tts.Voice
import com.jaoafa.vcspeaker.tts.narrators.NarratorState
import com.jaoafa.vcspeaker.tts.providers.soundmoji.SoundmojiContext
import com.jaoafa.vcspeaker.tts.providers.voicetext.VoiceTextContext
import dev.kord.common.entity.Snowflake
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.ktor.client.plugins.contentnegotiation.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.testing.*
import kotlinx.io.IOException

class HandoverClientTest : FunSpec({
    val serverCredential = HandoverCredential(id = "server-id", token = "token-123")
    val connectionInfo = HandoverConnectionInfo(port = 0, credential = serverCredential)

    val expectedState = State(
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

    test("start() completes handover") {
        val events = mutableListOf<String>()
        var receivedState: State? = null

        val module = HandoverApiModule(
            selfCredential = serverCredential,
            stateProvider = {
                events.add("server/state")
                expectedState
            },
            onReadyCalled = { events.add("server/ready") },
            onShutdownRequested = { events.add("server/shutdown") }
        )

        testApplication {
            application { with(module) { module() } }

            val httpClient = createClient {
                install(ContentNegotiation) {
                    json(HandoverJson)
                }
            }

            val handoverClient = HandoverClient(
                connectionInfo = connectionInfo,
                selfId = "server-id",
                client = httpClient,
                baseUrl = ""
            )

            handoverClient.start(
                onStateReceived = { state ->
                    events.add("client/state")
                    receivedState = state
                },
                onComplete = {
                    events.add("client/complete")
                }
            )
        }

        receivedState?.args?.toList() shouldContainExactly expectedState.args.toList()
        receivedState?.narrators shouldBe expectedState.narrators
        module.peerId shouldBe "server-id"
        module.sequence shouldBe HandoverSequence.Shutdown
        events shouldContainExactly listOf(
            "server/state",
            "client/state",
            "server/ready",
            "server/shutdown",
            "client/complete"
        )
    }

    test("requestInit throws IOException when token is invalid") {
        val module = HandoverApiModule(
            selfCredential = serverCredential,
            stateProvider = { expectedState }
        )

        testApplication {
            application { with(module) { module() } }

            val httpClient = createClient {
                install(ContentNegotiation) {
                    json(HandoverJson)
                }
            }
            val invalidInfo = HandoverConnectionInfo(
                port = 0,
                credential = HandoverCredential(id = serverCredential.id, token = "invalid-token")
            )
            val handoverClient = HandoverClient(
                connectionInfo = invalidInfo,
                selfId = "server-id",
                client = httpClient,
                baseUrl = ""
            )

            shouldThrow<IOException> { handoverClient.requestInit() }
            module.sequence shouldBe HandoverSequence.Init
        }
    }

    test("requestReady throws IOException when sequence is out of order") {
        val module = HandoverApiModule(
            selfCredential = serverCredential,
            stateProvider = { expectedState }
        )

        testApplication {
            application { with(module) { module() } }

            val httpClient = createClient {
                install(ContentNegotiation) {
                    json(HandoverJson)
                }
            }
            val handoverClient = HandoverClient(
                connectionInfo = connectionInfo,
                selfId = "server-id",
                client = httpClient,
                baseUrl = ""
            )

            shouldThrow<IOException> { handoverClient.requestReady() }
        }
    }
})
