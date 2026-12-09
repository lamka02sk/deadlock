package io.github.lamka02sk.deadlock.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import io.github.lamka02sk.deadlock.R
import io.github.lamka02sk.deadlock.app.ConnState
import io.github.lamka02sk.deadlock.app.Prompt
import io.github.lamka02sk.deadlock.app.engineLabel
import io.github.lamka02sk.deadlock.app.userOf
import io.github.lamka02sk.deadlock.remote.Connection
import io.github.lamka02sk.deadlock.ui.components.AppBar
import io.github.lamka02sk.deadlock.ui.components.Band
import io.github.lamka02sk.deadlock.ui.components.BandKind
import io.github.lamka02sk.deadlock.ui.components.BottomNav
import io.github.lamka02sk.deadlock.ui.components.ButtonKind
import io.github.lamka02sk.deadlock.ui.components.DlButton
import io.github.lamka02sk.deadlock.ui.components.DlDialog
import io.github.lamka02sk.deadlock.ui.components.DlIconButton
import io.github.lamka02sk.deadlock.ui.components.DlIcons
import io.github.lamka02sk.deadlock.ui.components.DlTextField
import io.github.lamka02sk.deadlock.ui.components.EnvPill
import io.github.lamka02sk.deadlock.ui.components.Fab
import io.github.lamka02sk.deadlock.ui.components.Hint
import io.github.lamka02sk.deadlock.ui.components.ListRow
import io.github.lamka02sk.deadlock.ui.components.Page
import io.github.lamka02sk.deadlock.ui.components.Root
import io.github.lamka02sk.deadlock.ui.components.Spinner
import io.github.lamka02sk.deadlock.ui.components.StatusDot
import io.github.lamka02sk.deadlock.ui.components.TwoLines
import io.github.lamka02sk.deadlock.ui.theme.Dl

/** Callbacks of the Connections screen. */
class ConnectionsActions(
    val onSwitchProject: () -> Unit = {},
    val onTabs: () -> Unit = {},
    val onNav: (Root) -> Unit = {},
    val onSearch: () -> Unit = {},
    val onOpen: (Connection) -> Unit = {},
    val onConnect: (Connection) -> Unit = {},
    val onAskDisconnect: (Connection?) -> Unit = {},
    val onDisconnect: (Connection) -> Unit = {},
    val onPromptAnswer: (String) -> Unit = {},
    val onPromptDismiss: () -> Unit = {},
    val onNew: () -> Unit = {},
)

/** [connections] null means not loaded yet. [disconnecting] is the row whose Disconnect is being confirmed. */
@Composable
fun ConnectionsScreen(
    project: String,
    connections: List<Connection>?,
    states: Map<String, ConnState>,
    error: String?,
    tabs: Int,
    prompt: Prompt?,
    disconnecting: Connection?,
    actions: ConnectionsActions,
) {
    val c = Dl.colors
    Box(Modifier.fillMaxSize()) {
        Page {
            AppBar(
                stringResource(R.string.connections_title), project,
                onTitle = actions.onSwitchProject, titleLabel = stringResource(R.string.connections_switch_project, project),
                tabs = tabs, onTabs = actions.onTabs,
            ) {
                DlIconButton(DlIcons.Search, stringResource(R.string.connections_search), actions.onSearch)
            }
            Column(Modifier.weight(1f)) {
                error?.let { Band(it, Modifier.padding(16.dp), kind = BandKind.Danger) }
                if (connections?.isEmpty() == true) Hint(stringResource(R.string.connections_none), Modifier.padding(16.dp))
                LazyColumn {
                    items(connections.orEmpty(), key = { it.id }) { conn ->
                        Box(Modifier.animateItem()) { ConnectionRow(conn, states[conn.id] ?: ConnState.NotConnected, actions) }
                    }
                }
            }
            BottomNav(Root.Connections, actions.onNav)
        }
        Fab(DlIcons.Plus, stringResource(R.string.connections_new), actions.onNew, Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = 100.dp))

        prompt?.let { PromptDialog(it, actions.onPromptAnswer, actions.onPromptDismiss) }
        disconnecting?.let { conn ->
            DlDialog(
                stringResource(R.string.connections_disconnect_title, conn.name), { actions.onAskDisconnect(null) },
                actions = {
                    DlButton(stringResource(R.string.cancel), { actions.onAskDisconnect(null) }, kind = ButtonKind.Text, height = 44.dp)
                    DlButton(
                        stringResource(R.string.connections_disconnect),
                        { actions.onAskDisconnect(null); actions.onDisconnect(conn) },
                        kind = ButtonKind.Destructive, height = 44.dp,
                    )
                },
            ) { Text(stringResource(R.string.connections_disconnect_body), style = Dl.type.body, color = c.tx2) }
        }
    }
}

@Composable
private fun ConnectionRow(conn: Connection, state: ConnState, actions: ConnectionsActions) {
    val c = Dl.colors
    val connected = state is ConnState.Connected
    val name: @Composable RowScope.() -> Unit = {
        Text(conn.name, style = Dl.type.big, color = if (connected) c.tx else c.tx2, maxLines = 1)
        EnvPill(conn.environment)
    }
    val connect = { actions.onConnect(conn) }
    when (state) {
        is ConnState.Connected -> ListRow(onClick = { actions.onOpen(conn) }) {
            StatusDot(true, stringResource(R.string.connections_connected))
            TwoLines(name) { Text(state.session.server_version, style = Dl.type.monoSmall, color = c.tx3) }
            DlIconButton(
                DlIcons.Unlink, stringResource(R.string.connections_disconnect_label, conn.name), { actions.onAskDisconnect(conn) },
                Modifier.offset(x = 12.dp),
            )
        }
        ConnState.NotConnected -> ListRow(onClick = connect, clickLabel = stringResource(R.string.connections_connect)) {
            StatusDot(false, stringResource(R.string.connections_not_connected))
            TwoLines(name) { Text(engineLabel(conn.engine), style = Dl.type.monoSmall, color = c.tx3) }
            Text(stringResource(R.string.connections_connect), Modifier.padding(horizontal = 4.dp), style = Dl.type.button, color = c.link)
        }
        ConnState.Connecting -> ListRow {
            StatusDot(false, stringResource(R.string.connections_not_connected))
            TwoLines(name) { Text(engineLabel(conn.engine), style = Dl.type.monoSmall, color = c.tx3) }
            Row(
                Modifier.padding(horizontal = 4.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Spinner()
                Text(stringResource(R.string.connections_connecting), style = Dl.type.chip, color = c.tx2)
            }
        }
        is ConnState.Failed -> ListRow(onClick = connect, clickLabel = stringResource(R.string.connections_try_again)) {
            StatusDot(false, stringResource(R.string.connections_not_connected))
            Column(Modifier.weight(1f).padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { name() }
                Text(state.message, style = Dl.type.monoSmall, color = c.danger)
            }
            Text(stringResource(R.string.connections_try_again), Modifier.padding(horizontal = 4.dp), style = Dl.type.button, color = c.link)
        }
    }
}

/** The desktop needs a password (or the SSH tunnel's secret) it does not have. */
@Composable
internal fun PromptDialog(prompt: Prompt, onAnswer: (String) -> Unit, onDismiss: () -> Unit) {
    val c = Dl.colors
    val conn = prompt.connection
    var text by remember(prompt) { mutableStateOf("") }
    DlDialog(
        stringResource(if (prompt.ssh) R.string.ssh_title else R.string.password_title, conn.name), onDismiss,
        actions = {
            DlButton(stringResource(R.string.cancel), onDismiss, kind = ButtonKind.Text, height = 44.dp)
            DlButton(stringResource(R.string.connections_connect), { onAnswer(text) }, height = 44.dp)
        },
    ) {
        if (prompt.ssh) {
            Text(stringResource(R.string.ssh_lead), style = Dl.type.body, color = c.tx2)
        } else {
            val user = userOf(conn)
            val engine = engineLabel(conn.engine)
            Text(
                if (user == null) buildAnnotatedString { append(engine) } else buildAnnotatedString {
                    val line = stringResource(R.string.password_user, engine, user)
                    append(line.removeSuffix(user))
                    withStyle(Dl.type.mono.toSpanStyle()) { append(user) }
                },
                style = Dl.type.body, color = c.tx2,
            )
        }
        DlTextField(
            text, { text = it }, stringResource(if (prompt.ssh) R.string.ssh_label else R.string.password_label),
            placeholder = stringResource(R.string.password_placeholder), password = true,
        )
    }
}
