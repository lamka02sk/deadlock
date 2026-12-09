package io.github.lamka02sk.deadlock.app

import io.github.lamka02sk.deadlock.remote.ConnectionConfig
import io.github.lamka02sk.deadlock.remote.ErrorCode
import io.github.lamka02sk.deadlock.remote.RemoteException
import io.github.lamka02sk.deadlock.remote.NewConnectionParams
import io.github.lamka02sk.deadlock.remote.RemoteJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class NewConnectionTest {
    private fun defaults(engine: String, port: Int) =
        formOf(ConnectionConfig("", "", engine, "localhost", port, environment = "development", encryption = "prefer", read_only = false, keychain = true))

    private val mysql = defaults("mysql", 3306)
    private val oracle = defaults("oracle", 1521)
    private val redis = defaults("redis", 6379)

    private fun json(c: ConnectionConfig) = RemoteJson.encodeToJsonElement(ConnectionConfig.serializer(), c).jsonObject

    @Test
    fun mysqlConfigIsTheFixtureRequest() {
        val f = mysql.copy(name = "Shop staging", host = "db.internal", database = "shop", user = "app", environment = "staging", password = "hunter2")
        val url = javaClass.classLoader!!.getResource("connection.create.request.json")!!
        val params = Json.parseToJsonElement(File(url.toURI()).readText()).jsonObject["params"]!!.jsonObject
        val sent = RemoteJson.encodeToJsonElement(
            NewConnectionParams.serializer(), NewConnectionParams("/home/me/shop", f.config(), f.password, f.sshSecretToSend()),
        )
        assertEquals(params, sent)
    }

    @Test
    fun otherEnginesFieldsAreNotSent() {
        // Oracle switches typed, then MySQL picked: they stay in the form but are not sent.
        val f = mysql.copy(sid = true, thick = true, ssh = false, sshHost = "bastion", keyFile = "~/.ssh/id")
        val sent = json(f.config())
        assertFalse("sid" in sent)
        assertFalse("thick" in sent)
        assertFalse("ssh" in sent)
        assertFalse("ssh_tunnel" in sent)
        assertNull(f.sshSecretToSend())

        val o = oracle.copy(sid = true, thick = true, database = "FREE").config()
        assertTrue(o.sid && o.thick)
        assertEquals("FREE", o.database)
    }

    @Test
    fun sshPerSignIn() {
        val f = mysql.copy(ssh = true, sshHost = "bastion", sshPort = "2222", sshUser = "deploy", keyFile = "~/.ssh/id", sshSecret = "pp")
        val key = f.config().ssh!!
        assertEquals(listOf("bastion", "2222", "deploy", "key", "~/.ssh/id"), listOf(key.host, key.port.toString(), key.user, key.auth, key.key_file))
        assertEquals("pp", f.sshSecretToSend())
        assertEquals("", f.copy(sshAuth = "password").config().ssh!!.key_file) // the key file goes only with key sign-in
        assertNull(f.copy(sshAuth = "agent").sshSecretToSend())
        // An empty passphrase is sent as empty, so the test does not stop at ssh_secret_required.
        assertEquals("", f.copy(sshSecret = "").sshSecretToSend())
    }

    @Test
    fun badPortsSendZeroForTheDesktopsMessage() {
        assertEquals(0, mysql.copy(port = "abc").config().port)
        assertEquals(0, mysql.copy(port = "70000").config().port)
        assertEquals(3307, mysql.copy(port = " 3307 ").config().port)
    }

    @Test
    fun switchingKeepsSharedFieldsAndTakesNewDefaults() {
        val typed = mysql.copy(engine = "oracle", name = "erp", host = "erp-db", user = "app", password = "pw", environment = "production", database = "shop", readOnly = true)
        val f = typed.switchedTo(mysql, oracle)
        assertEquals("oracle", f.engine)
        assertEquals(listOf("erp", "erp-db", "app", "pw", "production"), listOf(f.name, f.host, f.user, f.password, f.environment))
        assertTrue(f.readOnly)
        assertEquals("1521", f.port) // the port is the engine's
        assertEquals("", f.database) // a schema is no service name

        // An untouched field takes the new default; Oracle-only switches go back off on Redis.
        val r = oracle.copy(engine = "redis", sid = true, thick = true).switchedTo(oracle, redis.copy(encryption = "off"))
        assertEquals("off", r.encryption)
        assertEquals("6379", r.port)
        assertFalse(r.sid || r.thick)

        // MySQL and MariaDB share the port and the schema.
        val maria = defaults("mariadb", 3306)
        val m = mysql.copy(engine = "mariadb", port = "3307", database = "shop").switchedTo(mysql, maria)
        assertEquals("3307", m.port)
        assertEquals("shop", m.database)
    }

    @Test
    fun addressPerEngine() {
        val my = mysql.copy(host = "replica-2.db.internal", user = "readonly", database = "shop", encryption = "require")
        assertEquals("mysql://readonly@replica-2.db.internal:3306/shop?ssl-mode=REQUIRED", my.address())
        assertEquals("mariadb://readonly@replica-2.db.internal:3306?ssl-mode=DISABLED", my.copy(engine = "mariadb", database = "", encryption = "off").address())
        val ora = oracle.copy(user = "app", database = "FREEPDB1")
        assertEquals("app@localhost:1521/FREEPDB1", ora.address())
        assertEquals("tcps://app@localhost:1521 (SID FREE)", ora.copy(sid = true, database = "FREE", encryption = "require").address())
        assertEquals("rediss://localhost:6379/2", redis.copy(database = "2", encryption = "verify-certificate").address())
        assertEquals("redis://localhost:6379", redis.address())
    }

    @Test
    fun discardAsksOnlyAfterTyping() {
        assertFalse(mysql.asksBeforeDiscard(mysql))
        assertFalse(mysql.copy(engine = "oracle").asksBeforeDiscard(mysql)) // an engine picked, its defaults not here yet
        assertFalse(mysql.copy(engine = "oracle").switchedTo(mysql, oracle).asksBeforeDiscard(oracle))
        assertTrue(mysql.copy(host = "db").asksBeforeDiscard(mysql))
        assertTrue(mysql.copy(password = "x").asksBeforeDiscard(mysql))
        assertTrue(mysql.copy(ssh = true).asksBeforeDiscard(mysql))
    }

    @Test
    fun secretsStayOutOfToString() {
        val s = mysql.copy(password = "hunter2", sshSecret = "passphrase").toString()
        assertFalse("hunter2" in s || "passphrase" in s)
    }

    @Test
    fun tunnelMessagesGoUnderSsh() {
        assertTrue(isTunnelMessage("To use a key file or the SSH agent from the phone, the tunnel must match one already used in this project."))
        assertFalse(isTunnelMessage("Enter a host."))
    }

    @Test
    fun aTunnelMessageGoesUnderSshAndAnyOtherAtTheTop() {
        val tunnel = "To use a key file or the SSH agent from the phone, the tunnel must match one already used in this project."
        val s = NewConnectionState()
        assertEquals(s.copy(sshError = tunnel), s.refused(RemoteException(ErrorCode.BadValue, tunnel), tunnel))
        assertEquals(s.copy(sshError = "Enter the passphrase."), s.refused(RemoteException(ErrorCode.SshSecretRequired, "x"), "Enter the passphrase."))
        // Reworded on the desktop: not lost, it shows at the top as the desktop wrote it.
        val reworded = "Key files from the phone need a tunnel this project already uses."
        assertEquals(s.copy(error = reworded), s.refused(RemoteException(ErrorCode.BadValue, reworded), reworded))
        assertEquals(s.copy(error = "Enter a host."), s.refused(RemoteException(ErrorCode.BadValue, "Enter a host."), "Enter a host."))
        assertEquals(s.copy(error = "offline"), s.refused(java.io.IOException(), "offline"))
    }

    private operator fun JsonObject.contains(key: String) = containsKey(key)
}
