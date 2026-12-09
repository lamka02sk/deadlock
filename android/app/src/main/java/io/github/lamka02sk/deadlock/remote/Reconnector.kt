package io.github.lamka02sk.deadlock.remote

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Keeps a paired client connected until [stop] or until the desktop forgets this phone. */
class Reconnector(
    private val scope: CoroutineScope,
    private val state: StateFlow<State>,
    private val connect: suspend () -> Unit,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    private val _stopped = MutableStateFlow<String?>(null)

    /** Why it gave up; null while it still tries. */
    val stopped: StateFlow<String?> = _stopped

    private var job: Job? = null

    fun start() {
        job?.cancel()
        _stopped.value = null
        job = scope.launch {
            var failures = 0
            while (true) {
                try {
                    connect()
                    failures = 0
                    state.first { it is State.Disconnected || it is State.Failed }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: RemoteException) {
                    if (e.code == ErrorCode.Unauthorized) {
                        _stopped.value = "this phone was unpaired"
                        return@launch
                    }
                } catch (e: Exception) {
                    // refused, timed out, dropped mid-handshake: try again
                }
                sleep(BACKOFF_MS[minOf(failures++, BACKOFF_MS.size - 1)])
            }
        }
    }

    fun stop() {
        job?.cancel()
    }

    private companion object {
        val BACKOFF_MS = longArrayOf(1_000, 2_000, 4_000, 8_000, 15_000)
    }
}
