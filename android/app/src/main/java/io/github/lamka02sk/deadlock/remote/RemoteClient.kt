package io.github.lamka02sk.deadlock.remote

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

class RemoteException(val code: ErrorCode, message: String) : Exception(message)

/** The socket closed before the call was answered. */
class Disconnected : IOException("disconnected")

sealed interface State {
    data object Disconnected : State
    data object Connecting : State

    /** [server] is empty after `pair`, which does not tell it. */
    data class Connected(val server: String) : State
    data class Failed(val reason: String) : State
}

/** One authenticated connection at a time; `pair` and `connect` each replace it. */
class RemoteClient(
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private class Conn(val socket: Socket) {
        val pending = ConcurrentHashMap<Long, CompletableDeferred<JsonElement>>()
        val writes = Mutex()
        val out = socket.getOutputStream()

        // Buffered: readLine takes one byte at a time, and result pages are large.
        val input = socket.getInputStream().buffered()

        @Volatile
        var closed = false
    }

    private val _state = MutableStateFlow<State>(State.Disconnected)
    val state: StateFlow<State> = _state

    private val _events = MutableSharedFlow<Event>(extraBufferCapacity = 64)
    val events: SharedFlow<Event> = _events

    private val ids = AtomicLong()

    @Volatile
    private var conn: Conn? = null

    /** A wrong code keeps the socket (the desktop allows more tries) but a retry reconnects anyway. */
    suspend fun pair(host: String, port: Int, code: String, deviceName: String): PairResult =
        handshake(host, port, Requests.pair(code, deviceName)) { State.Connected("") }

    suspend fun connect(host: String, port: Int, token: String): HelloResult =
        handshake(host, port, Requests.hello(token)) { State.Connected(it.server) }

    private suspend fun <R> handshake(host: String, port: Int, request: Request<R>, ok: (R) -> State): R {
        conn?.let { shut(it) }
        _state.value = State.Connecting
        val c = try {
            withContext(io) {
                Socket().apply { connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS) }
            }.let { Conn(it) }
        } catch (e: IOException) {
            _state.value = State.Failed(e.message ?: "cannot connect")
            throw e
        }
        conn = c
        scope.launch(io) { read(c) }
        try {
            val r = call(request)
            _state.value = ok(r)
            return r
        } catch (e: RemoteException) {
            if (e.code != ErrorCode.BadCode) fail(c, e)
            throw e
        } catch (e: IOException) {
            fail(c, e)
            throw e
        }
    }

    suspend fun <R> call(request: Request<R>): R {
        val c = conn ?: throw Disconnected()
        val id = ids.incrementAndGet()
        val line = RemoteJson.encodeToString(Line.serializer(), Line(id, request.method, request.params)).toByteArray()
        // The desktop closes the socket on a longer line, which would fail every other call too.
        if (line.size > MAX_LINE) throw RemoteException(ErrorCode.TooLarge, "request over 1 MiB")
        val bytes = line + '\n'.code.toByte()
        val answer = CompletableDeferred<JsonElement>()
        c.pending[id] = answer
        try {
            if (c.closed) throw Disconnected() // closed between the check above and the put
            try {
                c.writes.withLock { withContext(io) { c.out.write(bytes); c.out.flush() } }
            } catch (e: IOException) {
                shut(c)
                throw Disconnected()
            }
            return RemoteJson.decodeFromJsonElement(request.result, answer.await())
        } finally {
            c.pending.remove(id) // also on cancellation
        }
    }

    fun close() {
        conn?.let { shut(it) }
    }

    private fun fail(c: Conn, e: Exception) {
        shut(c)
        _state.value = State.Failed(e.message ?: "failed")
    }

    private fun shut(c: Conn, reason: String? = null) {
        if (c.closed) return
        c.closed = true
        runCatching { c.socket.close() }
        c.pending.values.forEach { it.completeExceptionally(Disconnected()) }
        if (conn === c) {
            conn = null
            _state.value = if (reason != null) State.Failed(reason) else State.Disconnected
        }
    }

    private fun read(c: Conn) {
        var reason: String? = null
        try {
            while (true) {
                val line = readLine(c.input) ?: break
                dispatch(c, RemoteJson.decodeFromString(Line.serializer(), line))
            }
        } catch (e: Exception) {
            if (!c.closed) reason = e.message ?: "read failed"
        }
        shut(c, reason)
    }

    private fun dispatch(c: Conn, line: Line) {
        when {
            line.event != null -> _events.tryEmit(Event(line.event, line.params ?: JsonObject(emptyMap())))
            line.id == null -> {}
            line.error != null -> c.pending[line.id]?.completeExceptionally(RemoteException(line.error.code, line.error.message))
            line.result != null -> c.pending[line.id]?.complete(line.result)
        }
    }

    private fun readLine(input: java.io.InputStream): String? {
        val buf = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) return if (buf.size() == 0) null else throw IOException("truncated line")
            if (b == '\n'.code) return buf.toString(Charsets.UTF_8)
            if (buf.size() >= MAX_LINE) throw IOException("line over 1 MiB")
            buf.write(b)
        }
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 5_000
    }
}
