package io.github.lamka02sk.deadlock.remote

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

class RemoteClientTest {
    private val scope = CoroutineScope(SupervisorJob())
    private val client = RemoteClient(scope)
    private val server = ServerSocket(0, 5, InetAddress.getLoopbackAddress())

    @After
    fun tearDown() {
        client.close()
        server.close()
        scope.cancel()
    }

    private class Peer(socket: java.net.Socket) {
        private val input = socket.getInputStream().bufferedReader()
        private val output = socket.getOutputStream()
        val raw = mutableListOf<String>()
        val socket = socket

        fun read(): JsonObject {
            val line = input.readLine()!!
            raw += line
            return Json.parseToJsonElement(line) as JsonObject
        }

        fun send(line: String) {
            output.write((line + "\n").toByteArray())
            output.flush()
        }

        fun reply(request: JsonObject, result: String) = send("""{"id":${request.id()},"result":$result}""")
        fun hello() = reply(read(), """{"protocol":1,"server":"Deadlock 0.1.6"}""")
        fun JsonObject.id() = getValue("id").jsonPrimitive.long
    }

    private fun serve(script: Peer.() -> Unit) {
        thread(isDaemon = true) {
            runCatching { server.accept().use { Peer(it).script() } }
        }
    }

    private fun <T> run(body: suspend CoroutineScope.() -> T): T = runBlocking { withTimeout(10_000) { body() } }
    private suspend fun connect() = client.connect("127.0.0.1", server.localPort, "tok")

    @Test
    fun pair() {
        lateinit var seen: JsonObject
        serve {
            seen = read()
            reply(seen, """{"protocol":1,"token":"abc","device_id":"d1"}""")
        }
        val r = run { client.pair("127.0.0.1", server.localPort, "483920", "Pixel 9") }
        assertEquals(PairResult(1, "abc", "d1"), r)
        assertEquals("pair", seen["method"]!!.jsonPrimitive.content)
        assertEquals("""{"code":"483920","device":"Pixel 9"}""", seen["params"].toString())
    }

    @Test
    fun hello() {
        serve { hello(); read() } // stays open until the client closes
        val r = run { connect() }
        assertEquals("Deadlock 0.1.6", r.server)
        assertEquals(State.Connected("Deadlock 0.1.6"), client.state.value)
    }

    @Test
    fun answersMayComeOutOfOrder() {
        serve {
            hello()
            val a = read()
            val b = read()
            reply(b, """{"sessions":[]}""")
            reply(a, """{"projects":[{"path":"/p","name":"P"}]}""")
        }
        run {
            connect()
            val projects = async { client.call(Requests.projectsList()) }
            val sessions = async { client.call(Requests.sessionList()) }
            assertEquals(listOf(Project("/p", "P")), projects.await().projects)
            assertEquals(emptyList<Session>(), sessions.await().sessions)
        }
    }

    @Test
    fun errorAnswerThrowsWithItsCode() {
        serve {
            hello()
            read()
            send("""{"id":2,"error":{"code":"bad_params","message":"nope"}}""")
        }
        val e = run { connect(); runCatching { client.call(Requests.sessionClose(9)) }.exceptionOrNull() }
        assertTrue(e is RemoteException)
        assertEquals(ErrorCode.BadParams, (e as RemoteException).code)
        assertEquals("nope", e.message)
    }

    @Test
    fun unknownErrorCodeMapsToUnknown() {
        serve {
            hello()
            read()
            send("""{"id":2,"error":{"code":"from_the_future","message":"x"}}""")
        }
        val e = run { connect(); runCatching { client.call(Requests.ping()) }.exceptionOrNull() }
        assertEquals(ErrorCode.Unknown, (e as RemoteException).code)
    }

    @Test
    fun eventReachesTheFlow() {
        serve {
            hello()
            read()
            send("""{"event":"link","params":{"session":2,"state":"up"}}""")
            reply(Json.parseToJsonElement("""{"id":2}""") as JsonObject, "{}")
        }
        run {
            connect()
            val event = async(start = CoroutineStart.UNDISPATCHED) { client.events.first() }
            client.call(Requests.ping())
            val e = event.await()
            assertEquals("link", e.event)
            assertEquals(LinkEvent(2, "up"), RemoteJson.decodeFromJsonElement(LinkEvent.serializer(), e.params))
        }
    }

    @Test
    fun serverClosingFailsThePendingCall() {
        serve {
            hello()
            read()
            socket.close()
        }
        run {
            connect()
            try {
                client.call(Requests.ping())
                fail("expected Disconnected")
            } catch (e: Disconnected) {
            }
            client.state.first { it is State.Disconnected }
        }
    }

    @Test
    fun overlongRequestIsNotSent() {
        val seen = mutableListOf<String>()
        serve {
            hello()
            reply(read(), "{}") // the ping after the refused write: the socket is still good
            seen += raw
        }
        run {
            connect()
            val e = runCatching { client.call(Requests.filesWrite("/p", "big.sql", "x".repeat(MAX_LINE))) }.exceptionOrNull()
            assertEquals(ErrorCode.TooLarge, (e as RemoteException).code)
            client.call(Requests.ping())
        }
        Thread.sleep(200)
        assertEquals(2, seen.size)
        assertTrue(seen[1].contains("\"ping\""))
    }

    @Test
    fun paramlessRequestHasNoParamsKey() {
        val seen = mutableListOf<String>()
        serve {
            hello()
            reply(read(), "{}")
            reply(read(), """{"projects":[]}""")
            seen += raw
        }
        run {
            connect()
            client.call(Requests.ping())
            client.call(Requests.projectsList())
        }
        Thread.sleep(200)
        assertEquals(3, seen.size)
        assertFalse(seen[1].contains("params"))
        assertFalse(seen[2].contains("params"))
    }
}
