package io.github.lamka02sk.deadlock.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.test.junit4.createComposeRule
import io.github.lamka02sk.deadlock.app.ConnectionForm
import io.github.lamka02sk.deadlock.app.NewConnectionState
import io.github.lamka02sk.deadlock.app.TestOutcome
import io.github.lamka02sk.deadlock.ui.screens.NewConnectionActions
import io.github.lamka02sk.deadlock.ui.screens.NewConnectionScreen
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The New connection form of Phase 33b, light and dark, at the canvas's 412×915. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-mdpi")
class NewConnectionShotTest {
    @get:Rule val rule = createComposeRule()

    @Test
    fun newConnection() = rule.shots(
        "new_connection_top" to { form(MYSQL) },
        "new_connection_end" to { form(MYSQL, end = true, test = OK) },
        "new_connection_oracle" to { form(ORACLE) },
        "new_connection_redis" to { form(REDIS) },
        "new_connection_postgres" to { form(POSTGRES) },
        "new_connection_postgres_end" to { form(POSTGRES, end = true, test = TestOutcome.Ok(12, "PostgreSQL 17.2")) },
        "new_connection_ssh" to { form(SSH, end = true, test = OK) },
        "new_connection_failed" to { form(MYSQL, end = true, test = FAILED) },
        "new_connection_invalid" to { form(MYSQL.copy(host = ""), error = "Enter a host.") },
        "new_connection_tunnel" to {
            form(SSH, end = true, sshError = "To use a key file or the SSH agent from the phone, the tunnel must match one already used in this project.")
        },
        "new_connection_testing" to { form(MYSQL, end = true, testing = true) },
        "new_connection_discard" to { form(MYSQL, askDiscard = true) },
    )

    @Composable
    private fun form(
        f: ConnectionForm,
        end: Boolean = false,
        test: TestOutcome? = null,
        error: String? = null,
        sshError: String? = null,
        testing: Boolean = false,
        askDiscard: Boolean = false,
    ) = NewConnectionScreen(
        NewConnectionState(f, test = test, error = error, sshError = sshError, testing = testing, askDiscard = askDiscard),
        NewConnectionActions(),
        remember { ScrollState(if (end) Int.MAX_VALUE else 0) },
    )

    private companion object {
        val MYSQL = ConnectionForm(
            name = "analytics_replica", host = "replica-2.db.internal", database = "shop", user = "readonly",
            environment = "production", encryption = "require", readOnly = true,
        )
        val ORACLE = ConnectionForm(engine = "oracle", name = "erp_reporting", host = "erp-db.internal", port = "1521", database = "FREEPDB1", user = "app_reader")
        val POSTGRES = ConnectionForm(engine = "postgres", name = "shop_pg", host = "localhost", port = "5432", database = "shop", user = "app")
        val REDIS = ConnectionForm(engine = "redis", name = "cache_replica", host = "cache-2.db.internal", port = "6379", database = "0")
        val SSH = MYSQL.copy(ssh = true, sshHost = "bastion.db.internal", sshUser = "deploy", keyFile = "~/.ssh/id_ed25519")
        val OK = TestOutcome.Ok(84, "MySQL 8.4.3")
        val FAILED = TestOutcome.Failed("Cannot connect: Access denied for user 'readonly'@'10.0.3.14' (using password: YES)")
    }
}
