package com.jaoafa.vcspeaker.api.handover

import com.jaoafa.vcspeaker.api.handover.types.HandoverConnectionInfo
import com.jaoafa.vcspeaker.api.handover.types.HandoverCredential
import io.github.oshai.kotlinlogging.KotlinLogging
import io.ktor.server.application.*
import io.ktor.server.cio.*
import io.ktor.server.engine.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.system.exitProcess

class HandoverServer(
    val selfCredential: HandoverCredential = HandoverCredential.generate(),
    val onReadyCalled: suspend () -> Unit = {},
    val onServerReady: (HandoverServer) -> Unit = {},
    private val exitHandler: (Int) -> Unit = { exitProcess(it) }
) {
    private val logger = KotlinLogging.logger {}

    var selfPort: Int = -1
        private set

    private var server: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>? = null

    fun getConnectionInfo(): HandoverConnectionInfo {
        if (selfPort == -1)
            throw IllegalStateException("Server is not yet started.")

        return HandoverConnectionInfo(
            port = selfPort,
            credential = selfCredential
        )
    }

    fun start() {
        logger.info { "Starting Handover API server as ${selfCredential.id}..." }

        val handoverModule = HandoverApiModule(
            selfCredential = selfCredential,
            onReadyCalled = onReadyCalled,
            onShutdownRequested = {
                CoroutineScope(Dispatchers.Default).launch {
                    stopSuspend()
                    logger.info { "Exiting VCSpeaker..." }
                    exitHandler(0)
                }
            }
        )

        val embedded = embeddedServer(CIO, host = "127.0.0.1", port = 0) {
            with(handoverModule) {
                module()
            }

            monitor.subscribe(ServerReady) {
                selfPort = runBlocking { engine.resolvedConnectors().first().port }
                logger.info { "Handover API server is ready at port $selfPort" }
                onServerReady(this@HandoverServer)
            }
        }

        this.server = embedded
        embedded.start(wait = false)
    }

    suspend fun stopSuspend() {
        val current = server ?: return
        logger.info { "Stopping Handover API server..." }
        current.stopSuspend()
        server = null
        logger.info { "Handover API server stopped." }
    }
}
