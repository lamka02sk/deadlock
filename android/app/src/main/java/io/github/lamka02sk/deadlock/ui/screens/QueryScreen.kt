package io.github.lamka02sk.deadlock.ui.screens

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import io.github.lamka02sk.deadlock.ui.components.Motion
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.lamka02sk.deadlock.R
import io.github.lamka02sk.deadlock.app.ConnState
import io.github.lamka02sk.deadlock.app.Message
import io.github.lamka02sk.deadlock.app.NodeLoad
import io.github.lamka02sk.deadlock.app.OpenTab
import io.github.lamka02sk.deadlock.app.PhoneSettings
import io.github.lamka02sk.deadlock.app.QueryAsk
import io.github.lamka02sk.deadlock.app.QueryState
import io.github.lamka02sk.deadlock.app.ResultPage
import io.github.lamka02sk.deadlock.app.SheetConn
import io.github.lamka02sk.deadlock.app.TabKind
import io.github.lamka02sk.deadlock.app.bindLabel
import io.github.lamka02sk.deadlock.app.showsText
import io.github.lamka02sk.deadlock.app.columnWidth
import io.github.lamka02sk.deadlock.app.errorCode
import io.github.lamka02sk.deadlock.app.gridCount
import io.github.lamka02sk.deadlock.app.grouped
import io.github.lamka02sk.deadlock.app.isNumeric
import io.github.lamka02sk.deadlock.remote.Connection
import io.github.lamka02sk.deadlock.remote.ResultSet
import io.github.lamka02sk.deadlock.remote.Statement
import io.github.lamka02sk.deadlock.remote.Tx
import io.github.lamka02sk.deadlock.ui.components.LocalReconnecting
import io.github.lamka02sk.deadlock.ui.components.AppBar
import io.github.lamka02sk.deadlock.ui.components.BottomSheet
import io.github.lamka02sk.deadlock.ui.components.ButtonKind
import io.github.lamka02sk.deadlock.ui.components.ChangeDot
import io.github.lamka02sk.deadlock.ui.components.Chip
import io.github.lamka02sk.deadlock.ui.components.CodeBox
import io.github.lamka02sk.deadlock.ui.components.DataGrid
import io.github.lamka02sk.deadlock.ui.components.DlButton
import io.github.lamka02sk.deadlock.ui.components.DlDialog
import io.github.lamka02sk.deadlock.ui.components.DlIconButton
import io.github.lamka02sk.deadlock.ui.components.DlTextField
import io.github.lamka02sk.deadlock.ui.components.DlIcons
import io.github.lamka02sk.deadlock.ui.components.EnvPill
import io.github.lamka02sk.deadlock.ui.components.ErrorLine
import io.github.lamka02sk.deadlock.ui.components.Fab
import io.github.lamka02sk.deadlock.ui.components.GridColumn
import io.github.lamka02sk.deadlock.ui.components.Hint
import io.github.lamka02sk.deadlock.ui.components.Notice
import io.github.lamka02sk.deadlock.ui.components.Page
import io.github.lamka02sk.deadlock.ui.components.Pill
import io.github.lamka02sk.deadlock.ui.components.RollbackDialog
import io.github.lamka02sk.deadlock.ui.components.SecondRow
import io.github.lamka02sk.deadlock.ui.components.Spinner
import io.github.lamka02sk.deadlock.ui.components.SqlEditor
import io.github.lamka02sk.deadlock.ui.components.StatusDot
import io.github.lamka02sk.deadlock.ui.components.TabCounter
import io.github.lamka02sk.deadlock.ui.components.TxButtons
import io.github.lamka02sk.deadlock.ui.components.TxChip
import io.github.lamka02sk.deadlock.ui.components.navBarSpace
import io.github.lamka02sk.deadlock.ui.components.sqlColours
import io.github.lamka02sk.deadlock.ui.components.KeyStrip
import io.github.lamka02sk.deadlock.ui.components.StripState
import io.github.lamka02sk.deadlock.ui.components.connectionName
import io.github.lamka02sk.deadlock.app.SqlKey
import io.github.lamka02sk.deadlock.app.SqlSyntax
import io.github.lamka02sk.deadlock.remote.CompleteItem
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.onFocusChanged
import io.github.lamka02sk.deadlock.ui.theme.DestructiveFill
import io.github.lamka02sk.deadlock.ui.theme.Dl
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Callbacks of a query or console tab. */
class QueryActions(
    val onBack: () -> Unit = {},
    val onTabs: () -> Unit = {},
    val onConnect: () -> Unit = {},
    val onEdit: (TextFieldValue) -> Unit = {},
    val onRun: () -> Unit = {},
    val onRunAt: (Int) -> Unit = {},
    val onRunFile: () -> Unit = {},
    val onStop: () -> Unit = {},
    val onClear: () -> Unit = {},
    val onSchemaSheet: (Boolean) -> Unit = {},
    val onPick: (Connection, String?) -> Unit = { _, _ -> },
    val onTxSheet: (Boolean) -> Unit = {},
    val onMode: (manual: Boolean) -> Unit = {},
    val onCommit: () -> Unit = {},
    val onAsk: (QueryAsk?) -> Unit = {},
    val onRollback: () -> Unit = {},
    val onSettle: (commit: Boolean) -> Unit = {},
    val onConfirmRun: () -> Unit = {},
    val onDismissConfirm: () -> Unit = {},
    val onBindEdit: (Int, String) -> Unit = { _, _ -> },
    val onRunBinds: () -> Unit = {},
    val onDismissBinds: () -> Unit = {},
    val onMessages: (Boolean) -> Unit = {},
    val onSet: (Int) -> Unit = {},
    val onVisible: (Int, Int) -> Unit = { _, _ -> },
    val onCell: (Int, Int) -> Unit = { _, _ -> },
    val onCellMore: () -> Unit = {},
    val onCellCopy: () -> Unit = {},
    val onCellClose: () -> Unit = {},
    val onOpenBlock: (Statement) -> Unit = {},
    val onClosePanel: () -> Unit = {},
    val onReload: () -> Unit = {},
    val onOverwrite: () -> Unit = {},
    val onSave: () -> Unit = {},
    val onFormat: () -> Unit = {},
    val onHistory: () -> Unit = {},
    val onSaveAs: () -> Unit = {},
    val onSaveAsEdit: (String) -> Unit = {},
    val onSaveAsDone: () -> Unit = {},
    val onSaveAsCancel: () -> Unit = {},
    val onCloseTab: () -> Unit = {},
    val onTyping: (Boolean) -> Unit = {},
    val onSuggestion: (CompleteItem) -> Unit = {},
    val onKey: (SqlKey) -> Unit = {},
    val onUndo: () -> Unit = {},
    val onRedo: () -> Unit = {},
)

/**
 * What the screen shows besides the tab's state: phone settings, where results go, a file tab's unsaved dot,
 * the engine's colouring. [keyboard] null reads the keyboard from the window; screenshots set it.
 */
class QueryLook(
    val settings: PhoneSettings,
    val inline: Boolean,
    val redis: Boolean,
    val dirty: Boolean = false,
    val syntax: SqlSyntax = SqlSyntax.Default,
    val keyboard: Boolean? = null,
    /** The Complete shortcut asked for the strip (a hardware keyboard brings no soft one up). */
    val strip: Boolean = false,
)

/**
 * `Main` (a query tab, results in the panel), `Console` (inline results) and `Redis`. [sheet] rows are the
 * Connection and schema sheet's, shown when [schemaSheet]; [seconds] is how long the run has been going.
 */
@Composable
fun QueryScreen(
    tab: OpenTab,
    state: QueryState,
    tx: Tx?,
    text: () -> TextFieldValue,
    look: QueryLook,
    tabs: Int,
    sheet: List<SheetConn>,
    schemaSheet: Boolean,
    txSheet: Boolean,
    seconds: Int,
    notice: String?,
    actions: QueryActions,
    strip: () -> StripState = { StripState() },
    /** Where each statement starts in the text: a run button sits beside each. */
    statements: List<Int> = emptyList(),
) {
    val c = Dl.colors
    val session = state.session
    val console = tab.kind == TabKind.Console
    val file = tab.kind == TabKind.File
    val transactions = session?.capabilities?.transactions == true && !look.redis
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val screen = maxHeight
        val panel = session != null && (!look.inline || state.panel)
        var dock by remember { mutableStateOf(Dock.Half) }
        var drag by remember { mutableFloatStateOf(0f) }
        val ime = look.keyboard ?: (WindowInsets.ime.getBottom(LocalDensity.current) > 0)
        var focused by remember { mutableStateOf(false) }
        // The key strip: while the editor is typed into, above the keyboard.
        val typing = (look.keyboard ?: ((ime || look.strip) && focused)) && state.loaded && showsText(tab.kind, state.conn)
        val heights = listOf(DockCollapsed, DockHalf, (screen - 200.dp).coerceAtLeast(DockHalf))
        // The keyboard and a tall dock would leave no editor: while typing it stays collapsed.
        // Follows the finger while dragged, then glides to the height it snaps to.
        val dockHeight by animateDpAsState(
            if (ime) DockCollapsed else (heights[dock.ordinal] - with(LocalDensity.current) { drag.toDp() }).coerceIn(heights.first(), heights.last()),
            if (drag != 0f) snap() else Motion.enter(), label = "dock",
        )
        Page {
            AppBar(
                tab.name, onBack = actions.onBack,
                titleTrailing = {
                    if (console) EnvPill(tab.environment)
                    if (look.dirty) ChangeDot(warn = false, label = stringResource(R.string.unsaved_changes))
                },
            ) {
                // The keyboard covers the Run button: while typing, Run and Stop live here.
                if (typing && session != null) {
                    if (state.running) DlIconButton(DlIcons.Stop, stringResource(R.string.query_stop_label), actions.onStop)
                    else DlIconButton(DlIcons.Play, stringResource(R.string.query_run), actions.onRun, enabled = !LocalReconnecting.current)
                }
                if (file) DlIconButton(DlIcons.Save, stringResource(R.string.file_save), actions.onSave, enabled = state.loaded)
                TabCounter(tabs, actions.onTabs)
                More(look.redis, state.session != null && !state.running, state.session != null && state.loaded, tab.kind == TabKind.Query, actions)
            }
            state.readError?.let { msg ->
                return@Page Column(Modifier.weight(1f).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    ErrorLine(msg)
                    if (state.gone) DlButton(stringResource(R.string.file_close_tab), actions.onCloseTab, kind = ButtonKind.Outlined)
                }
            }
            if (!showsText(tab.kind, state.conn)) {
                return@Page NotConnected(stringResource(R.string.query_not_connected_lead, connectionName(tab.connection)), state.conn, actions.onConnect)
            }
            // A file tab before its session: the text, and the chip to pick where it runs.
            if (session == null) SecondRow { ConnChip(tab, null, console, look.redis, actions, connected = false) }
            else SecondRow {
                ConnChip(tab, session.schema, console, look.redis, actions)
                if (transactions) TxChip(tx ?: Tx(session.manual, false)) { actions.onTxSheet(true) }
                Box(Modifier.weight(1f))
                if (look.redis) Hint(session.server_version, Modifier.padding(end = 12.dp))
                else if (transactions) TxButtons((tx?.manual ?: session.manual) && !state.running, actions.onCommit) { actions.onAsk(QueryAsk.Rollback) }
            }
            ((state.conn as? ConnState.Failed)?.message ?: state.barError)?.let { ErrorLine(it, Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 10.dp)) }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val scroll = rememberScrollState()
                val area = maxHeight
                // A run's result goes under the ones before it: it is scrolled to, or a run under a tall grid seems to do nothing.
                val blocks = state.blocks
                val seen = remember { arrayOf(blocks) }
                LaunchedEffect(blocks) {
                    if (look.inline && blocks.isNotEmpty() && blocks != seen[0]) {
                        withFrameNanos {} // laid out first, so the end is where the new block is
                        scroll.animateScrollTo(scroll.maxValue)
                    }
                    seen[0] = blocks
                }
                // Inline results go under the text; until there are some, the editor fills the area so a tap below the text still focuses it.
                val fill = !look.inline || (state.blocks.isEmpty() && !state.running && state.runError == null)
                Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
                    Editor(text, look, scroll, !state.loaded, actions, { focused = it }, if (state.running || session == null) emptyList() else statements, if (fill) Modifier.heightIn(min = area) else Modifier)
                    if (look.inline) {
                        for (s in state.blocks) Block(s, look, actions)
                        if (state.running) RunningBlock(seconds)
                        state.runError?.let { ErrorLine(it, Modifier.padding(start = 38.dp, end = 12.dp, top = 4.dp, bottom = 8.dp)) }
                        if (look.redis) Hint(stringResource(R.string.redis_hint), Modifier.padding(start = 38.dp, end = 16.dp, top = 12.dp))
                    }
                    Spacer(Modifier.height(96.dp)) // the Run button never covers the last line
                }
            }
            if (panel) ResultsDock(
                state, dockHeight, seconds, look, closable = look.inline, actions,
                onDrag = { drag += it },
                onDragStop = {
                    val h = dockHeight
                    dock = Dock.entries.minBy { d -> (heights[d.ordinal] - h).value.let { it * it } }
                    drag = 0f
                },
            )
            DisposableEffect(typing) {
                actions.onTyping(typing)
                onDispose { actions.onTyping(false) }
            }
            if (typing) KeyStrip(strip, actions.onSuggestion, actions.onKey, actions.onUndo, actions.onRedo)
        }
        // While typing the keyboard covers the Run button's place; it comes back with the keyboard gone.
        if (session != null && state.conn is ConnState.Connected && !typing) {
            val fab = Modifier.align(Alignment.BottomEnd).padding(end = 16.dp)
            // Over a dock pulled nearly to the top it would cover the commit buttons and the first line: it goes on the dock's grid instead.
            val above = panel && screen - dockHeight >= FabRoom
            val place = if (above) fab.padding(bottom = dockHeight + 16.dp) else fab.navBarSpace().padding(bottom = 8.dp)
            // One button, so Run turns into Stop: the colour fades and the width follows the label.
            val running = state.running
            Fab(
                if (running) DlIcons.Stop else DlIcons.Play,
                stringResource(if (running) R.string.query_stop_label else R.string.query_run),
                if (running) actions.onStop else actions.onRun, place,
                text = stringResource(if (running) R.string.query_stop else R.string.query_run),
                color = if (running) DestructiveFill else Dl.colors.blue,
                enabled = running || !LocalReconnecting.current,
            )
        } else if (file && session == null && !typing) {
            // A file tab offline: Connect where Run goes.
            Fab(
                DlIcons.Database, stringResource(R.string.connections_connect), actions.onConnect,
                Modifier.align(Alignment.BottomEnd).padding(end = 16.dp).navBarSpace().padding(bottom = 8.dp),
                text = stringResource(R.string.connections_connect),
                enabled = state.conn != ConnState.Connecting && !LocalReconnecting.current,
            )
        }
        Notice(notice, Modifier.align(Alignment.BottomCenter).padding(bottom = 100.dp))
        if (schemaSheet) SchemaSheet(
            if (console) sheet.filter { it.connection.id == tab.connection } else sheet,
            tab.connection, session?.schema, offline = false, { actions.onSchemaSheet(false) },
        ) { conn, schema -> actions.onSchemaSheet(false); actions.onPick(conn, schema) }
        if (txSheet && session != null) TxSheet(tx?.manual ?: session.manual, { actions.onTxSheet(false) }) { actions.onTxSheet(false); actions.onMode(it) }
        state.confirm?.let { confirm ->
            DlDialog(
                stringResource(R.string.confirm_title, connectionName(tab.connection)), actions.onDismissConfirm,
                titleTrailing = { if (session?.environment == "production") Pill(stringResource(R.string.env_production), prod = true) },
                actions = {
                    DlButton(stringResource(R.string.cancel), actions.onDismissConfirm, kind = ButtonKind.Text)
                    DlButton(
                        stringResource(R.string.confirm_run), actions.onConfirmRun,
                        kind = if (confirm.danger) ButtonKind.Destructive else ButtonKind.Primary,
                    )
                },
            ) {
                for (p in confirm.text.split("\n\n").filter { it.isNotBlank() }) Text(p.trim(), style = Dl.type.body, color = c.tx2)
                val sql = confirm.statements.joinToString("\n")
                CodeBox(remember(sql, c, look.syntax) { sqlColours(sql, c, look.syntax) }, stringResource(R.string.changes_statements), maxHeight = 240.dp)
            }
        }
        state.binds?.let { ask ->
            DlDialog(
                stringResource(R.string.binds_title), actions.onDismissBinds,
                actions = {
                    DlButton(stringResource(R.string.cancel), actions.onDismissBinds, kind = ButtonKind.Text)
                    DlButton(stringResource(R.string.confirm_run), actions.onRunBinds)
                },
            ) {
                Text(stringResource(R.string.binds_body), style = Dl.type.body, color = c.tx2)
                Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    ask.fields.forEachIndexed { i, (name, value) ->
                        DlTextField(value, { actions.onBindEdit(i, it) }, bindLabel(name), placeholder = "NULL", mono = true)
                    }
                }
            }
        }
        state.cell?.let { cell ->
            state.shownSet?.set?.columns?.getOrNull(cell.column)?.let { col ->
                CellSheet(col.name, col.type, cell, look.settings.nullText, actions.onCellMore, actions.onCellCopy, actions.onCellClose, null)
            }
        }
        when (state.ask) {
            QueryAsk.Rollback -> RollbackDialog(stringResource(R.string.tx_rollback_query_body), { actions.onAsk(null) }, actions.onRollback)
            QueryAsk.SwitchAuto -> DlDialog(
                stringResource(R.string.tx_settle_title), { actions.onAsk(null) },
                actions = {
                    DlButton(stringResource(R.string.cancel), { actions.onAsk(null) }, kind = ButtonKind.Text)
                    DlButton(stringResource(R.string.tx_rollback_confirm), { actions.onSettle(false) }, kind = ButtonKind.DestructiveOutlined)
                    DlButton(stringResource(R.string.tx_commit_confirm), { actions.onSettle(true) })
                },
            ) { Text(stringResource(R.string.tx_settle_body, tab.name), style = Dl.type.body, color = c.tx2) }
            QueryAsk.Stale -> DlDialog(
                stringResource(if (file) R.string.file_stale_title else R.string.stale_title), { actions.onAsk(null) },
                actions = {
                    DlButton(stringResource(R.string.stale_reload), actions.onReload, kind = ButtonKind.Outlined)
                    DlButton(stringResource(R.string.stale_overwrite), actions.onOverwrite, kind = ButtonKind.Destructive)
                },
            ) { Text(stringResource(R.string.stale_body), style = Dl.type.body, color = c.tx2) }
            QueryAsk.Gone -> DlDialog(
                stringResource(R.string.file_gone_title), { actions.onAsk(null) },
                actions = {
                    DlButton(stringResource(R.string.cancel), { actions.onAsk(null) }, kind = ButtonKind.Text)
                    DlButton(stringResource(R.string.file_save_as), actions.onSaveAs)
                },
            ) { Text(stringResource(R.string.file_gone_body), style = Dl.type.body, color = c.tx2) }
            null -> {}
        }
        state.saveAs?.let {
            NameDialog(
                stringResource(R.string.file_save_as_title), it, stringResource(R.string.file_save_as_hint), stringResource(R.string.file_save),
                actions.onSaveAsEdit, actions.onSaveAsDone, actions.onSaveAsCancel,
            )
        }
    }
}

/** The editor in its own scope: a key typed recomposes it alone, not the grid or the blocks. */
@Composable
private fun Editor(
    text: () -> TextFieldValue,
    look: QueryLook,
    scroll: androidx.compose.foundation.ScrollState,
    readOnly: Boolean,
    actions: QueryActions,
    onFocus: (Boolean) -> Unit,
    statements: List<Int>,
    modifier: Modifier,
) {
    SqlEditor(
        text(), actions.onEdit, look.settings.editorSize, look.settings.wrap, scroll, stringResource(R.string.query_editor),
        modifier.onFocusChanged { onFocus(it.isFocused) }, redis = look.redis, readOnly = readOnly, syntax = look.syntax,
        statements = statements, onRunAt = actions.onRunAt,
    )
}

private enum class Dock { Collapsed, Half, Full }

// The dock's heights: its tab row and the gesture bar; the canvas's 436; nearly the whole screen.
private val DockCollapsed = 80.dp
private val DockHalf = 436.dp

/** Above the dock the Run button needs the app bar, the connection row, a line of text and itself. */
private val FabRoom = 280.dp

/** The connection and schema chip; a schema named like its connection (a MySQL console) is not repeated. */
@Composable
private fun ConnChip(tab: OpenTab, schema: String?, console: Boolean, redis: Boolean, actions: QueryActions, connected: Boolean = true) {
    val c = Dl.colors
    val name = connectionName(tab.connection)
    val shown = schema?.takeIf { it != name }
    val label = when {
        redis -> stringResource(R.string.query_conn_label_redis, name, schema.orEmpty())
        console || schema == null -> stringResource(R.string.query_conn_label_console, name)
        else -> stringResource(R.string.query_conn_label, name, schema)
    }
    Chip(
        name, { actions.onSchemaSheet(true) }, label, Modifier.widthIn(max = 220.dp), chevron = true,
        leading = { StatusDot(connected) },
        trailing = { shown?.let { Text(it, style = Dl.type.chip, color = c.tx3, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
    )
}

/** More: Format (not for Redis), History, Save as file… (scratch queries), Clear results, Run file. */
@Composable
private fun More(redis: Boolean, canRun: Boolean, canFormat: Boolean, scratch: Boolean, actions: QueryActions) {
    var open by remember { mutableStateOf(false) }
    val c = Dl.colors
    Box {
        DlIconButton(DlIcons.Kebab, stringResource(R.string.query_more), { open = true })
        DropdownMenu(open, { open = false }, containerColor = c.raise) {
            @Composable
            fun item(text: Int, enabled: Boolean, onClick: () -> Unit) = DropdownMenuItem(
                text = { Text(stringResource(text), style = Dl.type.body, color = if (enabled) c.tx else c.tx3) },
                onClick = { open = false; onClick() }, enabled = enabled,
            )
            if (!redis) item(R.string.query_format, canFormat, actions.onFormat)
            item(R.string.query_history, true, actions.onHistory)
            if (scratch) item(R.string.file_save_as, true, actions.onSaveAs)
            item(R.string.query_clear, true, actions.onClear)
            item(R.string.query_run_file, canRun, actions.onRunFile)
        }
    }
}

/** A statement's line in Messages and the panel's summary: rows, rows affected, or the error. */
@Composable
private fun outcome(s: Statement, set: ResultSet?, page: ResultPage?): String {
    val rows = set?.takeIf { it.columns.isNotEmpty() }
    return when {
        s.error != null -> s.error
        rows != null -> {
            val end = page?.endAt ?: rows.rows?.takeIf { it.end }?.let { it.from + it.rows.size }
            if (end != null) pluralStringResource(R.plurals.query_rows_in, end, grouped(end.toLong()), s.elapsed_ms.toInt())
            else stringResource(R.string.query_rows_more_in, grouped((rows.rows?.loaded ?: 0).toLong()), s.elapsed_ms.toInt())
        }
        else -> {
            val n = s.results.sumOf { it.affected_rows ?: 0 }
            pluralStringResource(R.plurals.query_affected_in, n.toInt().coerceAtMost(Int.MAX_VALUE), grouped(n), s.elapsed_ms.toInt())
        }
    }
}

/** The results dock (`Main`): Result and Messages, the summary, and the grid of the shown result set. */
@Composable
private fun ResultsDock(
    state: QueryState,
    height: Dp,
    seconds: Int,
    look: QueryLook,
    closable: Boolean,
    actions: QueryActions,
    onDrag: (Float) -> Unit,
    onDragStop: () -> Unit,
) {
    val c = Dl.colors
    val shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
    val title = stringResource(R.string.query_results)
    val drag = rememberDraggableState(onDrag)
    Column(
        Modifier
            .fillMaxWidth()
            .height(height)
            .shadow(12.dp, shape)
            .clip(shape)
            .background(c.panel)
            .border(1.dp, c.line, shape)
            .semantics { contentDescription = title }
            .navBarSpace(),
    ) {
        Column(Modifier.draggable(drag, Orientation.Vertical, onDragStopped = { onDragStop() })) {
            Box(
                Modifier.padding(top = 8.dp).align(Alignment.CenterHorizontally).size(32.dp, 4.dp).clip(RoundedCornerShape(2.dp)).background(c.line2),
            )
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = if (closable) 4.dp else 12.dp), verticalAlignment = Alignment.CenterVertically) {
                DockTab(stringResource(R.string.query_result_tab), !state.messagesTab) { actions.onMessages(false) }
                DockTab(stringResource(R.string.query_messages_tab), state.messagesTab) { actions.onMessages(true) }
                Box(Modifier.weight(1f))
                if (!state.running) {
                    val summary = if (state.messagesTab) {
                        pluralStringResource(R.plurals.query_messages, state.messages.size, state.messages.size)
                    } else {
                        val shown = state.shownSet
                        (shown?.statement ?: state.last)?.let { outcome(it, shown?.set, state.page) }
                    }
                    val failed = !state.messagesTab && (state.shownSet?.statement ?: state.last)?.error != null
                    summary?.let {
                        Text(
                            it, Modifier.padding(start = 12.dp), style = if (failed) Dl.type.small.copy(fontWeight = FontWeight.Medium) else Dl.type.small,
                            color = if (failed) c.danger else c.tx3, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (closable) DlIconButton(DlIcons.Close, stringResource(R.string.query_close_panel), actions.onClosePanel)
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
        when {
            state.running -> Running(seconds)
            state.messagesTab -> Messages(state.messages)
            else -> ResultBody(state, look, actions)
        }
    }
}

@Composable
private fun DockTab(text: String, on: Boolean, onClick: () -> Unit) {
    val c = Dl.colors
    Column(Modifier.height(48.dp).width(IntrinsicSize.Max).clickable(role = Role.Tab, onClick = onClick).semantics { selected = on }) {
        Box(Modifier.weight(1f).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
            Text(text, style = Dl.type.button, color = if (on) c.tx else c.tx3)
        }
        Box(Modifier.fillMaxWidth().height(2.dp).background(if (on) c.blue else Color.Transparent))
    }
}

/** The dock while a run goes: the progress line and "Running… 3 s". */
@Composable
private fun Running(seconds: Int) {
    val c = Dl.colors
    val label = stringResource(R.string.query_running_label)
    BoxWithConstraints(Modifier.fillMaxWidth().height(2.dp).background(c.line).semantics { contentDescription = label }) {
        Box(Modifier.padding(start = maxWidth * 0.3f).width(maxWidth * 0.38f).fillMaxHeight().background(c.blue))
    }
    Box(Modifier.fillMaxSize().semantics { liveRegion = LiveRegionMode.Polite }, contentAlignment = Alignment.Center) {
        Text(stringResource(R.string.query_running, seconds), style = Dl.type.button, color = c.tx2)
    }
}

private val clock = SimpleDateFormat("HH:mm:ss", Locale.US)

/** `MainMessages`: one entry per statement, the time it finished, its excerpt, and what it did or the error. */
@Composable
private fun Messages(messages: List<Message>) {
    val c = Dl.colors
    val code = Dl.type.mono.copy(fontSize = Dl.type.codeBox.fontSize, lineHeight = Dl.type.codeBox.lineHeight)
    LazyColumn(Modifier.fillMaxSize().padding(vertical = 6.dp).semantics { liveRegion = LiveRegionMode.Polite }) {
        items(messages) { m ->
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(clock.format(Date(m.at)), style = code, color = c.tx3)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val s = m.statement
                    if (s == null) {
                        Text(m.note.orEmpty(), style = Dl.type.small.copy(fontWeight = if (m.error) FontWeight.Medium else FontWeight.Normal), color = if (m.error) c.danger else c.tx2)
                    } else {
                        Text(s.text, style = code, color = c.tx, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val line = outcome(s, s.results.lastOrNull { it.columns.isNotEmpty() }, null)
                        if (s.error != null) Text(line, style = Dl.type.small.copy(fontWeight = FontWeight.Medium), color = c.danger)
                        else Text(
                            if (s.results.all { it.columns.isEmpty() }) stringResource(R.string.query_ok, line) else line,
                            style = Dl.type.small, color = c.tx2,
                        )
                        for (t in s.messages) Text(t, style = Dl.type.small, color = c.tx2)
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
        }
    }
}

/** The Result tab: the selector when the run made several result sets, then the grid, the error or the count. */
@Composable
private fun ColumnScope.ResultBody(state: QueryState, look: QueryLook, actions: QueryActions) {
    val c = Dl.colors
    state.runError?.let { ErrorLine(it, Modifier.padding(16.dp)) }
    if (state.sets.size > 1) Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        state.sets.forEachIndexed { i, _ ->
            val name = stringResource(R.string.query_result_set, i + 1)
            Chip(name, { actions.onSet(i) }, name, Modifier.widthIn(max = 200.dp), on = i == state.shown) // bounded: the text is weighted
        }
    }
    val shown = state.shownSet
    val page = state.page
    val last = state.last
    when {
        shown != null && page != null -> {
            val columns = remember(shown) {
                shown.set.columns.mapIndexed { i, col -> GridColumn(col.name, page.widths.getOrElse(i) { 120 }, isNumeric(col.type), false) }
            }
            val list = remember(shown) { LazyListState() }
            DataGrid(
                columns, gridCount(page.window, page.endAt, page.extent), { i -> page.window.row(i) }, look.settings.nullText,
                Modifier.weight(1f, fill = false),
                footer = if (page.stopped) stringResource(R.string.query_run_again) else null,
                list = list, onVisible = actions.onVisible, onCell = actions.onCell,
            )
        }
        last?.error != null -> Text(last.error, Modifier.padding(16.dp), style = Dl.type.mono, color = c.danger)
        last != null -> Hint(outcome(last, null, null), Modifier.padding(16.dp))
        state.runError == null -> Hint(stringResource(R.string.query_no_result), Modifier.padding(16.dp))
    }
}

/** Rows a block's mini grid shows; "Open in panel" shows them all. */
private const val MINI_ROWS = 10

/** An inline result (`.res`): the summary, then a mini grid, `name = value`, a Redis reply, or the error. */
@Composable
private fun Block(s: Statement, look: QueryLook, actions: QueryActions) {
    val c = Dl.colors
    val shape = RoundedCornerShape(6.dp)
    Column(
        Modifier
            .padding(start = 38.dp, end = 12.dp, top = 4.dp, bottom = 8.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(c.panel)
            .border(1.dp, c.line, shape),
    ) {
        val set = s.results.lastOrNull { it.columns.isNotEmpty() }
        val rows = set?.rows?.rows.orEmpty()
        val names = set?.columns?.map { it.name }
        // The blocks sit under the editor, not under their statements: each says which one it is.
        Text(
            s.text, Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp), style = Dl.type.monoSmall, color = c.tx3,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        when {
            s.error != null -> {
                val (head, body) = errorCode(s.error) ?: (stringResource(R.string.query_error) to s.error)
                BlockHead {
                    Icon(DlIcons.ErrorCircle, null, Modifier.size(16.dp), tint = c.danger)
                    Text(head, style = Dl.type.small.copy(fontWeight = FontWeight.Medium), color = c.danger)
                }
                Text(body, Modifier.padding(start = 12.dp, end = 12.dp, bottom = 10.dp), style = Dl.type.band, color = c.tx)
            }
            set == null -> BlockHead { Text(outcome(s, null, null), style = Dl.type.small, color = c.tx2) }
            look.redis && names == listOf("Field", "Value") -> {
                BlockHead { Text(pluralStringResource(R.plurals.query_fields, rows.size, rows.size), style = Dl.type.small, color = c.tx2) }
                for (r in rows) Row(
                    Modifier.fillMaxWidth().height(32.dp).topLine(c.line),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Cell(r.getOrNull(0), look, Modifier.width(116.dp), dim = true)
                    Cell(r.getOrNull(1), look, Modifier.weight(1f))
                }
            }
            look.redis && set.columns.size == 1 -> Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 10.dp)) {
                for (r in rows) Text(r.firstOrNull() ?: look.settings.nullText, style = Dl.type.grid.copy(lineHeight = Dl.type.mono.lineHeight), color = c.tx)
            }
            rows.size == 1 && set.columns.size == 1 -> {
                BlockHead { Text(outcome(s, set, null), style = Dl.type.small, color = c.tx2) }
                Text(
                    set.columns[0].name + " = " + (rows[0][0] ?: look.settings.nullText),
                    Modifier.padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                    style = Dl.type.grid.copy(lineHeight = Dl.type.mono.lineHeight), color = c.tx,
                )
            }
            else -> {
                BlockHead {
                    Text(outcome(s, set, null), Modifier.weight(1f), style = Dl.type.small, color = c.tx2)
                    if (set.result != null) DlButton(
                        stringResource(R.string.query_open_in_panel), { actions.onOpenBlock(s) }, kind = ButtonKind.Text,
                        icon = DlIcons.Expand, height = 36.dp,
                    )
                }
                MiniGrid(set, rows.take(MINI_ROWS), look)
            }
        }
    }
}

@Composable
private fun BlockHead(content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 36.dp).padding(start = 12.dp, end = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/** `.res .g`: a hairline over the row. */
private fun Modifier.topLine(color: Color) = drawBehind { drawLine(color, Offset(0f, 0.5f), Offset(size.width, 0.5f), 1f) }

@Composable
private fun Cell(text: String?, look: QueryLook, modifier: Modifier, dim: Boolean = false, numeric: Boolean = false) {
    val c = Dl.colors
    Text(
        text ?: look.settings.nullText, modifier.padding(horizontal = 10.dp),
        style = if (text == null) Dl.type.grid.copy(fontStyle = FontStyle.Italic) else Dl.type.grid,
        color = if (dim || text == null) c.tx3 else c.tx, maxLines = 1, overflow = TextOverflow.Ellipsis,
        textAlign = if (numeric) TextAlign.End else TextAlign.Start,
    )
}

/** The block's grid: a 30 dp header and 32 dp rows, no row numbers, sideways when wide. */
@Composable
private fun MiniGrid(set: ResultSet, rows: List<List<String?>>, look: QueryLook) {
    val c = Dl.colors
    val widths = remember(set) {
        set.columns.mapIndexed { i, col -> columnWidth(col.name, false, rows.map { it.getOrNull(i) }, look.settings.nullText) }
    }
    Column(Modifier.horizontalScroll(rememberScrollState())) {
        Row(Modifier.height(30.dp).topLine(c.line), verticalAlignment = Alignment.CenterVertically) {
            set.columns.forEachIndexed { i, col ->
                Text(
                    col.name, Modifier.width(widths[i].dp).padding(horizontal = 10.dp), style = Dl.type.gridHead, color = c.tx2,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = if (isNumeric(col.type)) TextAlign.End else TextAlign.Start,
                )
            }
        }
        for (r in rows) Row(Modifier.height(32.dp).topLine(c.line), verticalAlignment = Alignment.CenterVertically) {
            set.columns.forEachIndexed { i, col -> Cell(r.getOrNull(i), look, Modifier.width(widths[i].dp), numeric = isNumeric(col.type)) }
        }
    }
}

/** An inline run still going. */
@Composable
private fun RunningBlock(seconds: Int) {
    val c = Dl.colors
    val shape = RoundedCornerShape(6.dp)
    Row(
        Modifier.padding(start = 38.dp, end = 12.dp, top = 4.dp, bottom = 8.dp).fillMaxWidth().clip(shape).background(c.panel)
            .border(1.dp, c.line, shape).heightIn(min = 36.dp).padding(horizontal = 12.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spinner(size = 12.dp)
        Text(stringResource(R.string.query_running, seconds), style = Dl.type.small, color = c.tx2)
    }
}

/**
 * `MainSchema`: the project's connections, each connected one with its schemas, a filter on top. [offline]
 * lets a connection that is not connected be picked (a new tab opens its own session anyway).
 */
@Composable
internal fun SchemaSheet(
    rows: List<SheetConn>,
    connection: String?,
    schema: String?,
    offline: Boolean,
    onDismiss: () -> Unit,
    onPick: (Connection, String?) -> Unit,
) {
    val c = Dl.colors
    var filter by remember { mutableStateOf("") }
    BottomSheet(stringResource(R.string.schema_title), onDismiss) {
        FilterInput(filter, { filter = it }, stringResource(R.string.schema_filter))
        Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState())) {
            for (r in rows) {
                val conn = r.connection
                val f = filter.trim()
                val schemas = (r.schemas as? NodeLoad.Loaded)?.nodes?.map { it.name }.orEmpty()
                val nameHit = f.isEmpty() || conn.name.contains(f, ignoreCase = true)
                val shown = if (nameHit) schemas else schemas.filter { it.contains(f, ignoreCase = true) }
                if (!nameHit && shown.isEmpty()) continue
                val connected = r.version != null
                val current = conn.id == connection
                SheetLine({ onPick(conn, null) }, enabled = connected || offline) {
                    StatusDot(connected)
                    Text(conn.name, style = if (current) Dl.type.button else Dl.type.body, color = if (connected) c.tx else c.tx2, maxLines = 1)
                    EnvPill(conn.environment)
                    Box(Modifier.weight(1f))
                    Text(r.version ?: stringResource(R.string.schema_not_connected), style = Dl.type.monoSmall, color = c.tx3, maxLines = 1)
                }
                if (r.schemas == NodeLoad.Loading) Box(Modifier.padding(start = 36.dp, top = 8.dp, bottom = 8.dp)) { Spinner() }
                (r.schemas as? NodeLoad.Failed)?.let { ErrorLine(it.message, Modifier.padding(start = 36.dp, end = 16.dp, bottom = 8.dp)) }
                for (s in shown) {
                    val on = current && s == schema
                    SheetLine({ onPick(conn, s) }, selected = on, indent = 36.dp) {
                        Icon(DlIcons.Folder, null, Modifier.size(20.dp), tint = c.tx3)
                        Text(s, style = if (on) Dl.type.button else Dl.type.body, color = c.tx, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (s == r.default) Pill(stringResource(R.string.schema_default))
                        Box(Modifier.weight(1f))
                        if (on) Icon(DlIcons.Check, stringResource(R.string.browser_schema_current), Modifier.size(20.dp), tint = c.link)
                    }
                }
            }
        }
        Hint(stringResource(R.string.schema_hint), Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp))
    }
}

/** `.sheet .r`: 52 dp, 16 dp between its parts. */
@Composable
private fun SheetLine(
    onClick: () -> Unit,
    enabled: Boolean = true,
    selected: Boolean = false,
    indent: Dp = 16.dp,
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
) {
    val c = Dl.colors
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .background(if (selected) c.sel else Color.Transparent)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(start = indent, end = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/** The sheet's `.in` filter: 48 dp, placeholder only. */
@Composable
private fun FilterInput(value: String, onChange: (String) -> Unit, placeholder: String) {
    val c = Dl.colors
    val shape = RoundedCornerShape(6.dp)
    BasicTextField(
        value, onChange, singleLine = true,
        textStyle = Dl.type.input.copy(color = c.tx),
        cursorBrush = SolidColor(c.blue),
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 10.dp).semantics { contentDescription = placeholder },
        decorationBox = { inner ->
            Box(
                Modifier.fillMaxWidth().height(48.dp).clip(shape).background(c.bg).border(1.dp, c.line2, shape).padding(horizontal = 12.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty()) Text(placeholder, style = Dl.type.input, color = c.tx3)
                inner()
            }
        },
    )
}

/** The Tx chip's sheet: Auto or Manual. */
@Composable
private fun TxSheet(manual: Boolean, onDismiss: () -> Unit, onMode: (Boolean) -> Unit) {
    val c = Dl.colors
    BottomSheet(stringResource(R.string.tx_mode), onDismiss) {
        for ((value, name, hint) in listOf(
            Triple(false, R.string.tx_auto, R.string.tx_auto_hint),
            Triple(true, R.string.tx_manual, R.string.tx_manual_hint),
        )) {
            val on = value == manual
            Row(
                Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(role = Role.RadioButton) { onMode(value) }
                    .semantics { selected = on }.padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(20.dp).border(2.dp, if (on) c.blue else c.tx3, CircleShape),
                    contentAlignment = Alignment.Center,
                ) { if (on) Box(Modifier.size(10.dp).clip(CircleShape).background(c.blue)) }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(stringResource(name), style = Dl.type.button, color = c.tx)
                    Hint(stringResource(hint))
                }
            }
        }
        Hint(stringResource(R.string.tx_sheet_hint), Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp))
    }
}
