package com.jaoafa.vcspeaker.api.handover.types

import com.jaoafa.vcspeaker.handover.Handover
import kotlinx.serialization.Serializable
import java.security.SecureRandom
import kotlin.io.encoding.Base64

@Serializable
data class HandoverCredential(
    val id: String,
    val token: String
) {
    companion object {
        fun generate() = HandoverCredential(
            id = Handover.serverIds.random(),
            token = run {
                val random = SecureRandom()
                val bytes = ByteArray(32)
                random.nextBytes(bytes)
                Base64.encode(bytes)
            }
        )
    }
}
