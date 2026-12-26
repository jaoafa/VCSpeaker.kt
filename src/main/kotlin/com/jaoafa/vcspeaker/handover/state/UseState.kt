package com.jaoafa.vcspeaker.handover.state

abstract class UseState<T : StateEntry> {
    var locked = false
        private set

    fun lock() {
        locked = true
    }

    abstract fun prepareTransfer(): T
}
