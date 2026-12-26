package com.jaoafa.vcspeaker.api.handover.types

import kotlinx.serialization.Serializable

@Serializable
enum class HandoverSequence {
    Init,
    Ready,
    Shutdown
}
