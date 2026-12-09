package io.github.lamka02sk.deadlock.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import io.github.lamka02sk.deadlock.R
import io.github.lamka02sk.deadlock.app.CellView
import io.github.lamka02sk.deadlock.app.ConnState
import io.github.lamka02sk.deadlock.app.OpenTab
import io.github.lamka02sk.deadlock.app.Sort
import io.github.lamka02sk.deadlock.app.TableState
import io.github.lamka02sk.deadlock.app.Ask
import io.github.lamka02sk.deadlock.app.ChangesView
import io.github.lamka02sk.deadlock.app.RecordView
import io.github.lamka02sk.deadlock.app.byteSize
import io.github.lamka02sk.deadlock.app.grouped
import io.github.lamka02sk.deadlock.app.isNumeric
import io.github.lamka02sk.deadlock.app.prettyJson
import io.github.lamka02sk.deadlock.remote.Pending
import io.github.lamka02sk.deadlock.remote.PendingCell
import io.github.lamka02sk.deadlock.remote.PendingRow
import io.github.lamka02sk.deadlock.remote.View
import io.github.lamka02sk.deadlock.remote.Tx
import io.github.lamka02sk.deadlock.app.uncommitted
import io.github.lamka02sk.deadlock.ui.components.LocalReconnecting
import io.github.lamka02sk.deadlock.ui.components.RollbackDialog
import io.github.lamka02sk.deadlock.ui.components.TxButtons
import io.github.lamka02sk.deadlock.remote.Column as TableColumn
import io.github.lamka02sk.deadlock.ui.components.ChangeDot
import io.github.lamka02sk.deadlock.ui.components.DlDialog
import io.github.lamka02sk.deadlock.ui.components.Pill
import io.github.lamka02sk.deadlock.ui.components.sqlColours
import io.github.lamka02sk.deadlock.ui.components.AppBar
import io.github.lamka02sk.deadlock.ui.components.Band
import io.github.lamka02sk.deadlock.ui.components.BandKind
import io.github.lamka02sk.deadlock.ui.components.BottomSheet
import io.github.lamka02sk.deadlock.ui.components.ButtonKind
import io.github.lamka02sk.deadlock.ui.components.Chip
import io.github.lamka02sk.deadlock.ui.components.CodeBox
import io.github.lamka02sk.deadlock.ui.components.DataGrid
import io.github.lamka02sk.deadlock.ui.components.Divider
import io.github.lamka02sk.deadlock.ui.components.DlButton
import io.github.lamka02sk.deadlock.ui.components.DlIconButton
import io.github.lamka02sk.deadlock.ui.components.DlIcons
import io.github.lamka02sk.deadlock.ui.components.EnvPill
import io.github.lamka02sk.deadlock.ui.components.ErrorLine
import io.github.lamka02sk.deadlock.ui.components.GridColumn
import io.github.lamka02sk.deadlock.ui.components.Hint
import io.github.lamka02sk.deadlock.ui.components.Page
import io.github.lamka02sk.deadlock.ui.components.SecondRow
import io.github.lamka02sk.deadlock.ui.components.Segmented
import io.github.lamka02sk.deadlock.ui.components.SheetRow
import io.github.lamka02sk.deadlock.ui.components.Spinner
import io.github.lamka02sk.deadlock.ui.components.TabBar
import io.github.lamka02sk.deadlock.ui.components.TabCounter
import io.github.lamka02sk.deadlock.ui.components.WhereField
import io.github.lamka02sk.deadlock.ui.components.jsonColours
import io.github.lamka02sk.deadlock.ui.components.navBarSpace
import io.github.lamka02sk.deadlock.ui.components.connectionName
import io.github.lamka02sk.deadlock.ui.theme.Dl

/** Callbacks of a table tab. */
class TableActions(
    val onBack: () -> Unit = {},
    val onTabs: () -> Unit = {},
    val onConnect: () -> Unit = {},
    val onRetry: () -> Unit = {},
    val onFilter: (String) -> Unit = {},
    val onApplyFilter: () -> Unit = {},
    val onSortSheet: (Boolean) -> Unit = {},
    val onSort: (Sort?) -> Unit = {},
    val onVisible: (Int, Int) -> Unit = { _, _ -> },
    val onCell: (Int, Int) -> Unit = { _, _ -> },
    val onCount: () -> Unit = {},
    val onCellMore: () -> Unit = {},
    val onCellCopy: () -> Unit = {},
    val onCellClose: () -> Unit = {},
    val onCellEdit: () -> Unit = {},
    val onRow: (Int) -> Unit = {},
    val onAddRow: () -> Unit = {},
    val onFieldFocus: (Int) -> Unit = {},
    val onFieldType: (Int, String) -> Unit = { _, _ -> },
    val onFieldCommit: (Int) -> Unit = {},
    val onFieldNull: (Int) -> Unit = {},
    val onFieldDefault: (Int) -> Unit = {},
    val onRecordDelete: () -> Unit = {},
    val onRecordRevert: () -> Unit = {},
    val onRecordClose: () -> Unit = {},
    val onUndo: () -> Unit = {},
    val onReview: () -> Unit = {},
    val onChangesClose: () -> Unit = {},
    val onSubmit: (inSheet: Boolean) -> Unit = {},
    val onAsk: (Ask?) -> Unit = {},
    val onConfirm: () -> Unit = {},
    val onCommit: () -> Unit = {},
    /** Data (false) or Structure (true). */
    val onPage: (Boolean) -> Unit = {},
    val onTableMenu: (Boolean) -> Unit = {},
    /** Rename, truncate or drop from the kebab: the action's kind. */
    val onAskTable: (String) -> Unit = {},
)

/**
 * A table tab: its Data tab (`TableData`) or, with [structure] showing, its Structure tab. [conn] is the tab's
 * connection; [sorting] shows the order sheet, [tableMenu] the kebab's rename, truncate and drop.
 */
@Composable
fun TableScreen(
    tab: OpenTab,
    state: TableState,
    conn: ConnState,
    nullText: String,
    tabs: Int,
    sorting: Boolean,
    actions: TableActions,
    tx: Tx? = null,
    structure: StructureView? = null,
    structureActions: StructureActions = StructureActions(),
    tableMenu: Boolean = false,
) {
    val view = state.view
    val session = (conn as? ConnState.Connected)?.session
    // The server enforces read-only; the phone only says so and greys the controls.
    val readOnly = view?.read_only ?: if (session?.read_only == true) stringResource(R.string.record_read_only) else null
    val manual = tx?.manual ?: session?.manual ?: false
    Box(Modifier.fillMaxSize()) {
        Page {
            AppBar(tab.name, connectionName(tab.connection), onBack = actions.onBack, titleTrailing = { EnvPill(tab.environment) }) {
                TabCounter(tabs, actions.onTabs)
                // A view has no rename, truncate or drop here.
                if (!tab.view && structure?.state?.structure?.view != true) DlIconButton(
                    DlIcons.Kebab, stringResource(R.string.table_actions), { actions.onTableMenu(true) }, enabled = session != null,
                )
            }
            TabBar(listOf(stringResource(R.string.table_data), stringResource(R.string.table_structure)), if (structure != null) 1 else 0, { actions.onPage(it == 1) })
            if (conn !is ConnState.Connected) return@Page NotConnected(stringResource(R.string.table_not_connected_lead, connectionName(tab.connection)), conn, actions.onConnect)
            if (structure != null) return@Page StructurePage(tab, structure, structureActions)
            SecondRow {
                WhereField(
                    state.filter, actions.onFilter, actions.onApplyFilter, stringResource(R.string.table_where_label),
                    stringResource(R.string.table_where), Modifier.weight(1f), invalid = state.filterError != null,
                )
                val sort = tab.sort
                Chip(
                    sort?.column ?: stringResource(R.string.table_order_none), { actions.onSortSheet(true) },
                    when {
                        sort == null -> stringResource(R.string.table_order_none_label)
                        sort.desc -> stringResource(R.string.table_order_desc_label, sort.column)
                        else -> stringResource(R.string.table_order_asc_label, sort.column)
                    },
                    Modifier.widthIn(max = 150.dp),
                    icon = if (sort?.desc == false) DlIcons.SortAsc else DlIcons.SortDesc,
                    style = Dl.type.grid.copy(lineHeight = Dl.type.chip.lineHeight),
                )
                DlIconButton(DlIcons.Plus, stringResource(R.string.table_add_row), actions.onAddRow, enabled = view != null && readOnly == null)
            }
            if (tx.uncommitted) TxRow(actions)
            if (state.lost) Band(stringResource(R.string.changes_lost), Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp))
            state.filterError?.let { ErrorLine(it, Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 10.dp)) }
            state.error?.let { Band(it, Modifier.padding(16.dp), kind = BandKind.Danger) }
            if (view == null) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    if (state.opening) Spinner(size = 24.dp)
                    else if (state.error != null) DlButton(stringResource(R.string.connections_try_again), actions.onRetry, kind = ButtonKind.Outlined)
                }
            } else {
                val columns = remember(view, tab.sort, state.widths) { gridColumns(view, tab.sort, state.widths) }
                val list = remember(view) { LazyListState() } // a new filter or order starts at the top
                val overlay = state.overlay
                val window = state.window
                DataGrid(
                    columns,
                    overlay.count,
                    { i -> overlay.cells(window, i, view.columns.size) },
                    nullText,
                    Modifier.weight(1f),
                    footer = if (state.capped && state.endAt != null) stringResource(R.string.table_capped) else null,
                    list = list,
                    onVisible = actions.onVisible,
                    onCell = actions.onCell,
                    edits = overlay::mark,
                    onRow = actions.onRow,
                )
                if (state.pending.count > 0) ChangesDock(state.pending, manual, actions)
                else RowCount(view, state, actions.onCount)
            }
        }
        if (tableMenu) TableMenuSheet(tab.name, { actions.onTableMenu(false) }, actions.onAskTable)
        if (structure != null) return@Box StructureOverlays(tab, structure, structureActions)
        if (sorting && view != null) SortSheet(view, tab.sort, { actions.onSortSheet(false) }, actions.onSort)
        if (view != null) state.cell?.let {
            val col = view.columns[it.column]
            CellSheet(col.name, col.type, it, nullText, actions.onCellMore, actions.onCellCopy, actions.onCellClose, actions.onCellEdit.takeIf { readOnly == null })
        }
        if (view != null) state.record?.let { RecordSheet(view, it, state.overlay.edit(it.row), nullText, readOnly, actions) }
        state.changes?.let { ChangesSheet(state.pending, it, manual, tab.environment == "production", actions) }
        when (val a = state.ask) {
            is Ask.Discard -> DlDialog(
                pluralStringResource(R.plurals.changes_discard_title, state.pending.count, state.pending.count),
                { actions.onAsk(null) },
                actions = {
                    DlButton(stringResource(R.string.cancel), { actions.onAsk(null) }, kind = ButtonKind.Text)
                    DlButton(stringResource(R.string.changes_discard), actions.onConfirm, kind = ButtonKind.Destructive)
                },
            ) {
                Text(
                    stringResource(if (a.query) R.string.changes_discard_query_body else R.string.changes_discard_body),
                    style = Dl.type.body, color = Dl.colors.tx2,
                )
            }
            Ask.Rollback -> RollbackDialog(stringResource(R.string.tx_rollback_body), { actions.onAsk(null) }, actions.onConfirm)
            null -> {}
        }
    }
}

/**
 * Submitted in Manual mode and not committed: the line that says so and the Commit and Roll back buttons as
 * `Main` draws them. No Tx chip: a table tab cannot change its session's mode, and a chip that opens nothing
 * would be a dead control. Its own strip, since the where field and order chip fill the second row.
 */
@Composable
private fun TxRow(actions: TableActions) {
    SecondRow {
        Text(stringResource(R.string.tx_uncommitted), Modifier.weight(1f), style = Dl.type.small, color = Dl.colors.tx2)
        TxButtons(true, actions.onCommit) { actions.onAsk(Ask.Rollback) }
    }
}

/** `.dock`: the pending changes over the grid's foot, with Undo, Review, Discard and Submit. */
@Composable
private fun ChangesDock(pending: Pending, manual: Boolean, actions: TableActions) {
    val c = Dl.colors
    val shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
    val title = pluralStringResource(R.plurals.pending_changes, pending.count, pending.count)
    Column(
        Modifier
            .fillMaxWidth()
            .shadow(12.dp, shape)
            .clip(shape)
            .background(c.panel)
            .border(1.dp, c.line, shape)
            .semantics { contentDescription = title }
            .navBarSpace()
            .padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.padding(top = 8.dp).align(Alignment.CenterHorizontally).size(32.dp, 4.dp).clip(RoundedCornerShape(2.dp)).background(c.line2))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = Dl.type.section, color = c.tx)
            if (manual) Hint(stringResource(R.string.changes_in_tx), Modifier.weight(1f)) else Box(Modifier.weight(1f))
            Row(
                Modifier.offset(x = 10.dp).heightIn(min = 40.dp).clip(RoundedCornerShape(8.dp))
                    .clickable(role = Role.Button, onClick = actions.onReview).padding(horizontal = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.changes_review), style = Dl.type.button, color = c.link)
                Icon(DlIcons.ChevronUp, null, Modifier.size(16.dp), tint = c.link)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            DlButton(stringResource(R.string.changes_undo), actions.onUndo, Modifier.offset(x = (-14).dp), kind = ButtonKind.Text)
            Box(Modifier.weight(1f))
            DlButton(stringResource(R.string.changes_discard), { actions.onAsk(Ask.Discard()) }, kind = ButtonKind.Outlined)
            DlButton(pluralStringResource(R.plurals.changes_submit, pending.count, pending.count), { actions.onSubmit(false) }, enabled = !LocalReconnecting.current)
        }
    }
}

/** The changes sheet (`TableChanges`): what will run, then Discard or Submit; a failed submit's message stays here. */
@Composable
private fun ChangesSheet(pending: Pending, changes: ChangesView, manual: Boolean, production: Boolean, actions: TableActions) {
    val c = Dl.colors
    BottomSheet(
        pluralStringResource(R.plurals.pending_changes, pending.count, pending.count), actions.onChangesClose,
        trailing = { if (production) Pill(stringResource(R.string.env_production), prod = true) },
    ) {
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                listOf(pending.summary, stringResource(if (manual) R.string.changes_manual else R.string.changes_auto))
                    .filter { it.isNotEmpty() }.joinToString(" "),
                style = Dl.type.body, color = c.tx2,
            )
            val statements = changes.statements
            if (statements == null) {
                if (changes.error == null) Spinner(size = 24.dp, modifier = Modifier.align(Alignment.CenterHorizontally))
            } else {
                val sql = statements.joinToString("\n") { it.sql.trimEnd(';') + ";" }
                CodeBox(remember(sql, c) { sqlColours(sql, c) }, stringResource(R.string.changes_statements), maxHeight = 360.dp)
            }
            changes.error?.let { ErrorLine(it) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                DlButton(stringResource(R.string.changes_discard), { actions.onAsk(Ask.Discard()) }, kind = ButtonKind.Outlined)
                DlButton(
                    pluralStringResource(R.plurals.changes_submit, pending.count, pending.count), { actions.onSubmit(true) },
                    busy = changes.submitting,
                )
            }
        }
    }
}

/**
 * The record sheet (`TableRecord`): one field per column, name and key icon on the left. A field shows as text
 * until it has focus or an error, then as the input drawn; leaving it sends what was typed.
 */
@Composable
private fun RecordSheet(view: View, record: RecordView, edit: PendingRow?, nullText: String, readOnly: String?, actions: TableActions) {
    val c = Dl.colors
    val mark = edit?.mark
    val requesters = remember(record.row) { List(view.columns.size) { FocusRequester() } }
    LaunchedEffect(record.row) { record.focus?.let { runCatching { requesters[it].requestFocus() } } }
    BottomSheet(
        stringResource(R.string.record_title, record.number), actions.onRecordClose,
        trailing = {
            mark?.let {
                Pill(stringResource(if (it == "D") R.string.row_deleted else if (it == "A") R.string.row_added else R.string.row_modified), prod = true)
            }
        },
    ) {
        readOnly?.let { Band(it, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) }
        record.error?.let { ErrorLine(it, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) }
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            view.columns.forEachIndexed { i, col ->
                Field(
                    view, i, col, record, record.value(i, edit), edit?.takeIf { mark == "M" }?.cells?.any { it.column == i } == true,
                    editable = readOnly == null && col.locked == null && mark != "D" && i !in record.loading,
                    nullText, requesters[i], actions,
                )
            }
            Divider()
        }
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (readOnly == null) {
                if (mark != "D") DlButton(
                    stringResource(R.string.record_delete), actions.onRecordDelete, Modifier.offset(x = (-14).dp),
                    kind = ButtonKind.DestructiveText, icon = DlIcons.Trash,
                )
                if (edit != null) DlButton(stringResource(R.string.record_revert), actions.onRecordRevert, kind = ButtonKind.Text)
            }
            Box(Modifier.weight(1f))
            DlButton(stringResource(R.string.record_done), actions.onRecordClose)
        }
    }
}

/** `.kv`: one column of the record, 120 dp of name, then its value. */
@Composable
private fun Field(
    view: View, i: Int, col: TableColumn, record: RecordView, value: PendingCell, changed: Boolean, editable: Boolean,
    nullText: String, requester: FocusRequester, actions: TableActions,
) {
    val c = Dl.colors
    val focused = record.focus == i
    val bad = record.errors[i]
    val boxed = editable && (focused || bad != null)
    val text = record.drafts[i] ?: value.value.text.orEmpty()
    var had by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    Column(Modifier.fillMaxWidth()) {
        Divider()
        Row(
            Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(Modifier.width(120.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (i in view.key) Icon(DlIcons.Key, stringResource(R.string.grid_primary_key), Modifier.size(16.dp), tint = c.warn)
                Text(col.name, Modifier.weight(1f, fill = false), style = Dl.type.grid, color = c.tx2, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (changed) ChangeDot(true, stringResource(R.string.record_changed))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val shape = RoundedCornerShape(6.dp)
                val placeholder = when {
                    record.drafts[i] != null -> null
                    value.default -> stringResource(R.string.grid_default)
                    value.value.text == null -> nullText
                    else -> null
                }
                BasicTextField(
                    value = text,
                    onValueChange = { actions.onFieldType(i, it) },
                    enabled = editable,
                    singleLine = true,
                    textStyle = Dl.type.mono.copy(color = if (editable) c.tx else c.tx3),
                    cursorBrush = SolidColor(c.blue),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done, autoCorrectEnabled = false),
                    keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }), // leaving the field sends it
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(requester)
                        .onFocusChanged {
                            if (it.isFocused) actions.onFieldFocus(i) else if (had) actions.onFieldCommit(i)
                            had = it.isFocused
                        }
                        .semantics {
                            contentDescription = col.name
                            if (bad != null) error(bad)
                        },
                    decorationBox = { inner ->
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = if (boxed) 48.dp else 40.dp)
                                .then(
                                    if (boxed) Modifier.clip(shape).background(c.bg)
                                        .border(if (bad != null) 1.dp else 2.dp, if (bad != null) c.danger else c.blue, shape)
                                        .padding(horizontal = 12.dp)
                                    else Modifier
                                ),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            placeholder?.let { Text(it, style = Dl.type.mono.copy(fontStyle = FontStyle.Italic), color = c.tx3) }
                            inner()
                        }
                    },
                )
                when {
                    i in record.loading -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Spinner(size = 12.dp)
                        Hint(stringResource(R.string.record_loading))
                    }
                    bad != null -> ErrorLine(bad)
                    col.locked != null -> Hint(col.locked)
                    focused || changed -> {
                        val type = stringResource(if (col.nullable) R.string.record_nullable else R.string.record_not_null, col.type)
                        val was = if (changed && record.row.loaded != null) {
                            stringResource(R.string.record_was, record.full[i] ?: record.cells.getOrNull(i) ?: nullText) + " "
                        } else ""
                        Hint(was + type)
                    }
                }
                if (focused && editable) Row(Modifier.offset(x = (-14).dp)) {
                    if (col.nullable) DlButton(stringResource(R.string.record_set_null), { actions.onFieldNull(i) }, kind = ButtonKind.Text, height = 36.dp)
                    DlButton(stringResource(R.string.record_use_default), { actions.onFieldDefault(i) }, kind = ButtonKind.Text, height = 36.dp)
                }
            }
        }
    }
}

private fun gridColumns(view: View, sort: Sort?, widths: List<Int>) = view.columns.mapIndexed { i, col ->
    GridColumn(col.name, widths.getOrElse(i) { 120 }, isNumeric(col.type), i in view.key, sort?.takeIf { it.column == col.name }?.desc)
}

/** The tab's connection is not connected (after a restart, or the desktop dropped the session); [lead] says what for. */
@Composable
internal fun NotConnected(lead: String, conn: ConnState, onConnect: () -> Unit) {
    val c = Dl.colors
    Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.table_not_connected), style = Dl.type.sheetTitle, color = c.tx)
        Text(lead, style = Dl.type.body, color = c.tx2)
        if (conn is ConnState.Failed) ErrorLine(conn.message)
        DlButton(
            stringResource(if (conn is ConnState.Failed) R.string.connections_try_again else R.string.connections_connect),
            onConnect, busy = conn == ConnState.Connecting,
        )
    }
}

/** The footer: the estimate first, the exact count after a tap. */
@Composable
private fun RowCount(view: View, state: TableState, onCount: () -> Unit) {
    val c = Dl.colors
    val count = state.count
    val text = when {
        count?.capped == true -> stringResource(R.string.table_count_capped, grouped(count.count))
        count != null -> stringResource(R.string.table_count, grouped(count.count))
        view.estimated_rows != null -> stringResource(R.string.table_count_about, grouped(view.estimated_rows))
        else -> stringResource(R.string.table_count_rows)
    }
    Column(Modifier.background(c.panel)) {
        Divider()
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(enabled = count == null && !state.counting, role = Role.Button, onClick = onCount)
                .navBarSpace()
                .heightIn(min = 40.dp)
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text, style = Dl.type.small, color = c.tx2)
            if (state.counting) Spinner(size = 12.dp)
            else if (count == null) Text(stringResource(R.string.table_count_exact), style = Dl.type.small, color = c.link)
        }
    }
}

/** One column to order by, ascending or descending, or none (the canvas's single order chip). */
@Composable
private fun SortSheet(view: View, sort: Sort?, onDismiss: () -> Unit, onSort: (Sort?) -> Unit) {
    val desc = sort?.desc ?: true
    BottomSheet(stringResource(R.string.table_order_title), onDismiss) {
        Segmented(
            stringResource(R.string.table_order_direction),
            listOf(stringResource(R.string.table_order_asc), stringResource(R.string.table_order_desc)),
            if (desc) 1 else 0,
            { i -> sort?.let { onSort(it.copy(desc = i == 1)) } },
            Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
            enabled = sort != null,
        )
        Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
            SheetRow(null, stringResource(R.string.table_order_none_row), { onSort(null) }, selected = sort == null) {
                if (sort == null) Check()
            }
            for (col in view.columns) {
                val on = sort?.column == col.name
                SheetRow(null, col.name, { onSort(Sort(col.name, desc)) }, selected = on, mono = true) { if (on) Check() }
            }
        }
    }
}

@Composable
private fun Check() {
    Icon(DlIcons.Check, stringResource(R.string.table_order_current), Modifier.size(20.dp), tint = Dl.colors.link)
}

/**
 * The cell viewer (`TableCell`, `TableCellLarge`): the whole value, JSON pretty-printed, the rest on demand.
 * Without [onEdit] (a query result, a read-only table) Edit is greyed.
 */
@Composable
internal fun CellSheet(
    name: String,
    type: String,
    cell: CellView,
    nullText: String,
    onMore: () -> Unit,
    onCopy: () -> Unit,
    onClose: () -> Unit,
    onEdit: (() -> Unit)?,
) {
    val c = Dl.colors
    val pretty = remember(cell.text) { cell.text?.let(::prettyJson) }
    BottomSheet(
        name, onClose, titleStyle = Dl.type.sheetMono,
        trailing = {
            Text(type, style = Dl.type.monoSmall, color = c.tx3, maxLines = 1)
            Box(Modifier.weight(1f))
            Hint(byteSize(cell.bytes))
        },
    ) {
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val text = when {
                cell.text == null -> buildAnnotatedString { withStyle(SpanStyle(color = c.tx3, fontStyle = FontStyle.Italic)) { append(nullText) } }
                pretty != null -> remember(pretty, c) { jsonColours(pretty, c) }
                else -> AnnotatedString(cell.text)
            }
            CodeBox(text, stringResource(R.string.cell_full_value))
            if (cell.more || cell.loading) Row(verticalAlignment = Alignment.CenterVertically) {
                Hint(stringResource(R.string.cell_showing, byteSize(cell.bytes)), Modifier.weight(1f))
                DlButton(stringResource(R.string.cell_load_more), onMore, kind = ButtonKind.Text, busy = cell.loading, height = 44.dp)
            }
            cell.error?.let { ErrorLine(it) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                DlButton(
                    stringResource(R.string.cell_copy), onCopy, kind = ButtonKind.Outlined, icon = DlIcons.Copy,
                    height = 44.dp, enabled = cell.text != null,
                )
                // Read-only: no Edit at all rather than a dead one.
                onEdit?.let { DlButton(stringResource(R.string.cell_edit), it, icon = DlIcons.Pencil, height = 44.dp) }
            }
        }
    }
}
