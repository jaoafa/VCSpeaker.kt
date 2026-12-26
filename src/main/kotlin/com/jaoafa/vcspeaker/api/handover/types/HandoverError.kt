package com.jaoafa.vcspeaker.api.handover.types

import kotlinx.serialization.Serializable

@Serializable
data class HandoverError(
    val message: String
)
