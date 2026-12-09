package io.github.lamka02sk.deadlock.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The link to the desktop as the screens show it. */
enum class Link {
    /** Connecting for the first time since start or pairing: no Offline flash yet. */
    Starting,
    Up,

    /** Lost while a screen was open: the band shows, the screen stays. */
    Reconnecting,

    /** Retrying, full screen. */
    Offline,

    /** The desktop revoked this phone. */
    Unpaired,
}

/** Turns connect results and drops into [Link]. Time comes from [scope], so tests run it on virtual time. */
class LinkMachine(private val scope: CoroutineScope) {
    var link by mutableStateOf(Link.Starting)
        private set

    private var timer: Job? = null

    fun up() {
        timer?.cancel()
        if (link != Link.Unpaired) link = Link.Up
    }

    /** A connect attempt failed (refused, timed out, dropped mid-handshake). */
    fun failed() {
        if (link == Link.Starting) link = Link.Offline
    }

    /** The open connection went away. */
    fun dropped() {
        if (link != Link.Up) return
        link = Link.Reconnecting
        timer = scope.launch {
            delay(OFFLINE_AFTER_MS)
            if (link == Link.Reconnecting) link = Link.Offline
        }
    }

    fun unauthorized() {
        timer?.cancel()
        link = Link.Unpaired
    }

    /** After pairing or unpairing. */
    fun reset() {
        timer?.cancel()
        link = Link.Starting
    }

    companion object {
        const val OFFLINE_AFTER_MS = 10_000L
    }
}
