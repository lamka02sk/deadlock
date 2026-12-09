package io.github.lamka02sk.deadlock.remote

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class ReconnectorTest {
    @Test
    fun reconnectsWithBackoff() = runTest {
        val state = MutableStateFlow<State>(State.Disconnected)
        val sleeps = mutableListOf<Long>()
        val done = CompletableDeferred<Unit>()
        var attempt = 0
        val r = Reconnector(
            scope = backgroundScope,
            state = state,
            connect = {
                attempt++
                if (attempt in 2..6) throw IOException("refused")
                state.value = State.Connected("Deadlock")
            },
            sleep = { sleeps += it; if (sleeps.size == 7) done.complete(Unit); yield() },
        )
        // plays the network: every connection drops at once
        backgroundScope.launch {
            while (true) {
                state.first { it is State.Connected }
                state.value = State.Disconnected
            }
        }
        r.start()
        done.await()
        assertEquals(listOf(1000L, 2000, 4000, 8000, 15000, 15000, 1000), sleeps)
    }

    @Test
    fun unauthorizedStops() = runTest {
        val sleeps = mutableListOf<Long>()
        var attempts = 0
        val r = Reconnector(
            scope = backgroundScope,
            state = MutableStateFlow(State.Disconnected),
            connect = { attempts++; throw RemoteException(ErrorCode.Unauthorized, "unknown token") },
            sleep = { sleeps += it },
        )
        r.start()
        assertEquals("this phone was unpaired", r.stopped.first { it != null })
        assertEquals(1, attempts)
        assertEquals(emptyList<Long>(), sleeps)
    }
}
