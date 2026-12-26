package com.jaoafa.vcspeaker.api.handover.types

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class HandoverConnectionInfo(
    val port: Int,
    val credential: HandoverCredential
) {
    fun encode(): String = ConnectionInfoJson.encodeToString(serializer(), this)

    companion object {
        private val ConnectionInfoJson = Json {
            ignoreUnknownKeys = false
        }

        fun decode(line: String): HandoverConnectionInfo {
            return ConnectionInfoJson.decodeFromString(serializer(), line.trim())
        }
    }
}
