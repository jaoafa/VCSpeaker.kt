package com.jaoafa.vcspeaker.handover

import com.jaoafa.vcspeaker.api.handover.HandoverApiModule.Companion.HandoverJson
import com.jaoafa.vcspeaker.api.handover.types.HandoverConnectionInfo
import com.jaoafa.vcspeaker.api.handover.types.HandoverError
import com.jaoafa.vcspeaker.api.handover.types.HandoverSequence
import com.jaoafa.vcspeaker.handover.state.State
import io.github.oshai.kotlinlogging.KotlinLogging
import io.ktor.client.*
import io.ktor.client.call.*
import io.ktor.client.engine.cio.*
import io.ktor.client.plugins.contentnegotiation.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import kotlinx.io.IOException

class HandoverClient(
    val connectionInfo: HandoverConnectionInfo,
    val selfId: String = Handover.serverIds.random(),
    client: HttpClient? = null,
    private val baseUrl: String = "http://127.0.0.1:${connectionInfo.port}"
) {
    private val logger = KotlinLogging.logger {}

    private val client: HttpClient = client ?: HttpClient(CIO) {
        install(ContentNegotiation) {
            json(HandoverJson)
        }
    }

    private val peerId: String
        get() = connectionInfo.credential.id

    suspend fun requestInit(): State {
        logger.info { "[S0] Requesting state transfer from $peerId..." }

        val response = postStep("update/init", state = HandoverSequence.Init)
        checkOk(response)

        val bodyText = response.bodyAsText()
        return HandoverJson.decodeFromString(State.serializer(), bodyText).also {
            logger.info { "[S0] State received." }
        }
    }

    suspend fun requestReady() {
        logger.info { "[S1] Sending ready signal to $peerId..." }

        val response = postStep("update/ready", state = HandoverSequence.Ready)
        checkOk(response)

        logger.info { "[S1] Handover acked." }
    }

    suspend fun start(
        onStateReceived: (State) -> Unit,
        onComplete: suspend () -> Unit
    ) {
        client.use {
            val state = requestInit()
            onStateReceived(state)
            requestReady()
        }

        logger.info { "Handover complete. Resuming..." }
        onComplete()
    }

    private suspend fun postStep(route: String, state: HandoverSequence): HttpResponse {
        val url = "$baseUrl/$route"
        val payload = HandoverJson.encodeToString(
            HandoverSequence.serializer(),
            state
        )

        return client.post(url) {
            contentType(ContentType.Application.Json)
            accept(ContentType.Application.Json)
            basicAuth(username = selfId, password = connectionInfo.credential.token)
            setBody(payload)
        }
    }

    private suspend fun checkOk(response: HttpResponse) {
        if (response.status != HttpStatusCode.OK) {
            val errorMessage = runCatching { response.body<HandoverError>().message }
                .getOrElse { response.bodyAsText().ifBlank { response.status.description } }
            throw IOException("Handover failed: ${response.status} $errorMessage")
        }
    }
}
