package io.github.lamka02sk.deadlock.app

import io.github.lamka02sk.deadlock.remote.ConnectionConfig
import io.github.lamka02sk.deadlock.remote.ErrorCode
import io.github.lamka02sk.deadlock.remote.RemoteException
import io.github.lamka02sk.deadlock.remote.SshConfig

// The New connection form: its fields as typed and the pure rules around them.

/**
 * The form as typed. [password] and [sshSecret] live only here, in memory: never stored, never logged.
 * The starting values are MySQL's until `connection.defaults` answers.
 */
data class ConnectionForm(
    val engine: String = "mysql",
    val name: String = "",
    val host: String = "localhost",
    val port: String = "3306",
    /** MySQL / MariaDB: default schema; PostgreSQL: the database (empty: the user's); Oracle: service name or SID; Redis: database index. */
    val database: String = "",
    val sid: Boolean = false,
    val thick: Boolean = false,
    val user: String = "",
    val password: String = "",
    val keychain: Boolean = true,
    val environment: String = "development",
    val encryption: String = "prefer",
    val readOnly: Boolean = false,
    val ssh: Boolean = false,
    val sshHost: String = "",
    val sshPort: String = "22",
    val sshUser: String = "",
    /** key, agent or password */
    val sshAuth: String = "key",
    val keyFile: String = "",
    /** The key passphrase or the SSH password. */
    val sshSecret: String = "",
) {
    // A data class prints every field; the secrets must not reach a log by accident.
    override fun toString() = "ConnectionForm($engine, $host:$port)"
}

/** The form holding [c]'s values: `connection.defaults`' answer. */
fun formOf(c: ConnectionConfig) = ConnectionForm(
    engine = c.engine, name = c.name, host = c.host, port = c.port.toString(), database = c.database, sid = c.sid, thick = c.thick,
    user = c.user, keychain = c.keychain, environment = c.environment, encryption = c.encryption, readOnly = c.read_only,
    ssh = c.ssh_tunnel, sshHost = c.ssh?.host.orEmpty(), sshPort = (c.ssh?.port ?: 22).toString(), sshUser = c.ssh?.user.orEmpty(),
    sshAuth = c.ssh?.auth ?: "key", keyFile = c.ssh?.key_file.orEmpty(),
)

/** A port as the desktop takes it; 0 (which it refuses with its own message) when not 1 to 65535. */
private fun portOf(s: String) = s.trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: 0

/** What `connection.test` and `connection.create` send: only the fields the engine uses, no secrets. */
fun ConnectionForm.config(): ConnectionConfig {
    val oracle = engine == "oracle"
    return ConnectionConfig(
        id = "", name = name, engine = engine, host = host, port = portOf(port), database = database,
        sid = oracle && sid, thick = oracle && thick, user = user, environment = environment, encryption = encryption,
        read_only = readOnly, keychain = keychain, ssh_tunnel = ssh,
        ssh = if (ssh) SshConfig(sshHost, portOf(sshPort), sshUser, sshAuth, if (sshAuth == "key") keyFile else "") else null,
    )
}

/** The SSH secret to send: the passphrase (empty for none) or password; the agent needs none. */
fun ConnectionForm.sshSecretToSend(): String? = sshSecret.takeIf { ssh && sshAuth != "agent" }

private fun family(engine: String) = if (engine == "mariadb") "mysql" else engine

/**
 * The form after picking another engine, whose defaults are [next]; [base] is the form the old defaults made.
 * A field the user changed stays; an untouched one takes the new default. The port and the database mean
 * something else per engine, so they are kept only between engines that share them; the Oracle switches
 * go back to their defaults on other engines.
 */
fun ConnectionForm.switchedTo(base: ConnectionForm, next: ConnectionForm): ConnectionForm {
    fun <T> pick(typed: T, old: T, new: T) = if (typed == old) new else typed
    // base.engine is the engine the form had: the screen shows the new one before its defaults come.
    val sameDatabase = family(base.engine) == family(next.engine)
    return copy(
        engine = next.engine,
        name = pick(name, base.name, next.name),
        host = pick(host, base.host, next.host),
        port = if (base.port == next.port) port else next.port,
        database = if (sameDatabase) database else next.database,
        sid = if (next.engine == "oracle") sid else next.sid,
        thick = if (next.engine == "oracle") thick else next.thick,
        user = pick(user, base.user, next.user),
        keychain = pick(keychain, base.keychain, next.keychain),
        environment = pick(environment, base.environment, next.environment),
        encryption = pick(encryption, base.encryption, next.encryption),
        readOnly = pick(readOnly, base.readOnly, next.readOnly),
    )
}

/** Cancel asks first once anything was typed; picking an engine alone is not typing. */
fun ConnectionForm.asksBeforeDiscard(base: ConnectionForm) = copy(engine = base.engine) != base

/** The read-only "Connection address", built as the desktop builds it (`ConnectionConfig::address`). */
fun ConnectionForm.address(): String {
    val user = user.trim().let { if (it.isEmpty()) "" else "$it@" }
    val db = database.trim()
    val path = if (db.isEmpty()) "" else "/$db"
    val at = "${host.trim()}:${port.trim()}"
    val tls = encryption == "require" || encryption == "verify-certificate"
    return when (engine) {
        "oracle" -> {
            // Easy Connect, which has no way to name a SID.
            val scheme = if (tls) "tcps://" else ""
            if (sid) "$scheme$user$at (SID $db)" else "$scheme$user$at$path"
        }
        "mysql", "mariadb" -> {
            val mode = when (encryption) {
                "off" -> "DISABLED"
                "require" -> "REQUIRED"
                "verify-certificate" -> "VERIFY_IDENTITY"
                else -> "PREFERRED"
            }
            "$engine://$user$at$path?ssl-mode=$mode"
        }
        "postgres" -> {
            val mode = when (encryption) {
                "off" -> "disable"
                "require" -> "require"
                "verify-certificate" -> "verify-full"
                else -> "prefer"
            }
            "postgresql://$user$at$path?sslmode=$mode"
        }
        else -> "${if (tls) "rediss" else "redis"}://$user$at$path"
    }
}

/** The result of Test connection. */
sealed interface TestOutcome {
    data class Ok(val ms: Long, val version: String) : TestOutcome
    data class Failed(val message: String) : TestOutcome
}

/** The New connection screen's state. [base] is the form the current engine's defaults made. */
data class NewConnectionState(
    val form: ConnectionForm = ConnectionForm(),
    val base: ConnectionForm = ConnectionForm(),
    val testing: Boolean = false,
    val saving: Boolean = false,
    val test: TestOutcome? = null,
    /** The desktop's validation message, or why defaults or saving failed: at the top of the form. */
    val error: String? = null,
    /** What the desktop said about the tunnel itself: under the SSH section. */
    val sshError: String? = null,
    val askDiscard: Boolean = false,
) {
    val busy get() = testing || saving
}

/** `bad_value` messages about the tunnel's sign-in, which belong under the SSH section rather than at the top. */
// shortcut: matched by the desktop's wording, as the error has no field; give bad_value a field if this grows.
fun isTunnelMessage(message: String) = "tunnel must match" in message

/**
 * A refusal of test or save in the place the form shows it ([message] in plain words): tunnel messages under
 * SSH; any other check, a tunnel message worded differently included, at the top as the desktop wrote it.
 */
fun NewConnectionState.refused(e: Throwable, message: String) = when {
    e is RemoteException && (e.code == ErrorCode.SshSecretRequired || (e.code == ErrorCode.BadValue && isTunnelMessage(e.message.orEmpty()))) ->
        copy(sshError = message)
    else -> copy(error = message)
}
