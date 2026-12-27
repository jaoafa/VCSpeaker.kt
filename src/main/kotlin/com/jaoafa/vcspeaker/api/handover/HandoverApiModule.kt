package com.jaoafa.vcspeaker.api.handover

import com.jaoafa.vcspeaker.VCSpeaker
import com.jaoafa.vcspeaker.api.handover.types.HandoverCredential
import com.jaoafa.vcspeaker.api.handover.types.HandoverError
import com.jaoafa.vcspeaker.api.handover.types.HandoverSequence
import com.jaoafa.vcspeaker.handover.state.State
import com.jaoafa.vcspeaker.handover.state.StateManager
import com.jaoafa.vcspeaker.tts.providers.ProviderContext
import com.jaoafa.vcspeaker.tts.providers.soundmoji.SoundmojiContext
import com.jaoafa.vcspeaker.tts.providers.voicetext.VoiceTextContext
import io.github.oshai.kotlinlogging.KotlinLogging
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.application.*
import io.ktor.server.auth.*
import io.ktor.server.plugins.contentnegotiation.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.polymorphic
import kotlinx.serialization.modules.subclass
import java.security.MessageDigest
import kotlin.system.exitProcess

class HandoverApiModule(
    val selfCredential: HandoverCredential,
    private val stateProvider: () -> State = { StateManager.prepareTransfer() },
    private val onReadyCalled: suspend () -> Unit = {},
    private val onShutdownRequested: () -> Unit = { exitProcess(0) }
) {
    companion object {
        val HandoverJson = Json {
            explicitNulls = false
            serializersModule = SerializersModule {
                polymorphic(ProviderContext::class) {
                    subclass(SoundmojiContext::class)
                    subclass(VoiceTextContext::class)
                }
            }
        }
    }

    private val logger = KotlinLogging.logger {}
    private val mutex = Mutex()

    @Volatile
    var peerId: String? = null
        private set

    @Volatile
    var sequence: HandoverSequence = HandoverSequence.Init
        private set

    private suspend fun RoutingCall.receiveSequenceOrNull(): HandoverSequence? =
        try {
            HandoverJson.decodeFromString(HandoverSequence.serializer(), receiveText())
        } catch (_: SerializationException) {
            respond(HttpStatusCode.BadRequest, HandoverError("Invalid request body."))
            null
        }

    fun Application.module() {
        install(ContentNegotiation) {
            json(HandoverJson)
        }

        authentication {
            basic("handover-basic-auth") {
                realm = "VCSpeaker Handover API"
                validate { credentials ->
                    val currentPeerId = peerId
                    val namePass = currentPeerId == null || credentials.name == currentPeerId

                    if (namePass &&
                        MessageDigest.isEqual(
                            credentials.password.toByteArray(),
                            selfCredential.token.toByteArray()
                        )
                    ) {
                        UserIdPrincipal(credentials.name)
                    } else null
                }
            }
        }

        routing {
            get("/version") {
                call.respond(HttpStatusCode.OK, VCSpeaker.version)
            }

            route("/update") {
                authenticate("handover-basic-auth") {
                    post("/init") {
                        val principal = call.principal<UserIdPrincipal>() ?: run {
                            call.respond(HttpStatusCode.Unauthorized)
                            return@post
                        }
                        val requestSeq = call.receiveSequenceOrNull() ?: return@post

                        if (requestSeq != HandoverSequence.Init || sequence != HandoverSequence.Init) {
                            call.respond(HttpStatusCode.BadRequest, HandoverError("Sequence mismatch."))
                            return@post
                        }

                        val encodedState: String = mutex.withLock {
                            peerId = principal.name
                            logger.info { "[S0] ${principal.name} initialized. Preparing handover..." }

                            val state = stateProvider()
                            sequence = HandoverSequence.Ready
                            HandoverJson.encodeToString(State.serializer(), state)
                        }

                        call.respondText(encodedState, ContentType.Application.Json, HttpStatusCode.OK)
                        logger.info { "[S0] State transferred to ${principal.name}." }
                    }

                    post("/ready") {
                        val principal = call.principal<UserIdPrincipal>() ?: run {
                            call.respond(HttpStatusCode.Unauthorized)
                            return@post
                        }
                        val requestSeq = call.receiveSequenceOrNull() ?: return@post

                        if (requestSeq != HandoverSequence.Ready || sequence != HandoverSequence.Ready) {
                            call.respond(HttpStatusCode.BadRequest, HandoverError("Sequence mismatch."))
                            return@post
                        }

                        if (peerId != principal.name) {
                            call.respond(HttpStatusCode.Unauthorized)
                            return@post
                        }

                        mutex.withLock {
                            onReadyCalled()
                            sequence = HandoverSequence.Shutdown
                        }

                        call.respond(HttpStatusCode.OK)
                        logger.info { "[S1] ${principal.name} is ready. Stopping..." }
                        onShutdownRequested()
                    }
                }
            }
        }
    }
}
