package io.github.lamka02sk.deadlock.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.lamka02sk.deadlock.R
import io.github.lamka02sk.deadlock.app.ColumnWords
import io.github.lamka02sk.deadlock.app.FIRST
import io.github.lamka02sk.deadlock.app.LAST
import io.github.lamka02sk.deadlock.app.NewTableDraft
import io.github.lamka02sk.deadlock.app.Plan
import io.github.lamka02sk.deadlock.app.StructureForm
import io.github.lamka02sk.deadlock.app.StructureState
import io.github.lamka02sk.deadlock.app.TableAsk
import io.github.lamka02sk.deadlock.app.after
import io.github.lamka02sk.deadlock.app.byteSize
import io.github.lamka02sk.deadlock.app.columnNotes
import io.github.lamka02sk.deadlock.app.destructive
import io.github.lamka02sk.deadlock.app.grouped
import io.github.lamka02sk.deadlock.app.indexParts
import io.github.lamka02sk.deadlock.app.isIntType
import io.github.lamka02sk.deadlock.app.isTextType
import io.github.lamka02sk.deadlock.app.isTimeType
import io.github.lamka02sk.deadlock.app.moved
import io.github.lamka02sk.deadlock.app.movedPosition
import io.github.lamka02sk.deadlock.app.removeColumn
import io.github.lamka02sk.deadlock.app.saveColumn
import io.github.lamka02sk.deadlock.app.takesPrefix
import io.github.lamka02sk.deadlock.app.togglePk
import io.github.lamka02sk.deadlock.app.blankColumn
import io.github.lamka02sk.deadlock.remote.IndexPart
import io.github.lamka02sk.deadlock.remote.ListsResult
import io.github.lamka02sk.deadlock.remote.NewColumn
import io.github.lamka02sk.deadlock.remote.OrNull
import io.github.lamka02sk.deadlock.remote.StructureAction
import io.github.lamka02sk.deadlock.remote.StructureResult
import io.github.lamka02sk.deadlock.ui.components.AppBar
import io.github.lamka02sk.deadlock.ui.components.Band
import io.github.lamka02sk.deadlock.ui.components.BandKind
import io.github.lamka02sk.deadlock.ui.components.BottomSheet
import io.github.lamka02sk.deadlock.ui.components.ButtonKind
import io.github.lamka02sk.deadlock.ui.components.ChangeConfirm
import io.github.lamka02sk.deadlock.ui.components.CheckBox
import io.github.lamka02sk.deadlock.ui.components.Chip
import io.github.lamka02sk.deadlock.ui.components.CodeBox
import io.github.lamka02sk.deadlock.ui.components.Divider
import io.github.lamka02sk.deadlock.ui.components.DlButton
import io.github.lamka02sk.deadlock.ui.components.DlIconButton
import io.github.lamka02sk.deadlock.ui.components.DlIcons
import io.github.lamka02sk.deadlock.ui.components.DlTextField
import io.github.lamka02sk.deadlock.ui.components.Dock
import io.github.lamka02sk.deadlock.ui.components.EnvPill
import io.github.lamka02sk.deadlock.ui.components.ErrorLine
import io.github.lamka02sk.deadlock.ui.components.FieldLabel
import io.github.lamka02sk.deadlock.ui.components.Hint
import io.github.lamka02sk.deadlock.ui.components.ListRow
import io.github.lamka02sk.deadlock.ui.components.Page
import io.github.lamka02sk.deadlock.ui.components.Pill
import io.github.lamka02sk.deadlock.ui.components.PlanBody
import io.github.lamka02sk.deadlock.ui.components.SectionHeader
import io.github.lamka02sk.deadlock.ui.components.Segmented
import io.github.lamka02sk.deadlock.ui.components.Select
import io.github.lamka02sk.deadlock.ui.components.SheetRow
import io.github.lamka02sk.deadlock.ui.components.Spinner
import io.github.lamka02sk.deadlock.ui.components.sqlColours
import io.github.lamka02sk.deadlock.ui.components.connectionName
import io.github.lamka02sk.deadlock.ui.theme.Dl
import kotlinx.coroutines.launch

/** Callbacks of a table's Structure tab and its forms. */
class StructureActions(
    val onRetry: () -> Unit = {},
    val onAddColumn: () -> Unit = {},
    val onEditColumn: (Int) -> Unit = {},
    val onAddIndex: () -> Unit = {},
    val onAddForeignKey: () -> Unit = {},
    val onAddCheck: () -> Unit = {},
    /** An index, foreign key or check row's sheet: its drop kind and name; null closes it. */
    val onMenu: (Pair<String, String>?) -> Unit = {},
    val onDrop: (kind: String, name: String) -> Unit = { _, _ -> },
    val onCopy: (String) -> Unit = {},
    /** The open form changed (null closes it). */
    val onForm: (StructureForm?) -> Unit = {},
    val onPickTable: (String) -> Unit = {},
    val onSubmit: () -> Unit = {},
    val onConfirm: () -> Unit = {},
    val onDismiss: () -> Unit = {},
)

/** What the Structure tab draws: its state and the change [plan] with the action it is for; [section] the first shown (a [Section] ordinal). */
class StructureView(val state: StructureState, val plan: Plan, val wanted: StructureAction?, val section: Int = 0)

private enum class Section(val label: Int) {
    Columns(R.string.structure_columns), Indexes(R.string.structure_indexes), Keys(R.string.structure_foreign_keys),
    Checks(R.string.structure_checks), Definition(R.string.structure_definition),
}

/** The words of a column's notes; the formats are read raw, so the notes can be built outside composition. */
@Composable
private fun words(): ColumnWords {
    val default = stringResource(R.string.structure_default)
    val generated = stringResource(R.string.structure_generated)
    val onUpdate = stringResource(R.string.structure_on_update)
    return ColumnWords(
        stringResource(R.string.structure_null), stringResource(R.string.structure_not_null), stringResource(R.string.structure_auto_increment),
        default = { default.format(it) }, generated = { generated.format(it) }, onUpdate = { onUpdate.format(it) },
        identity = stringResource(R.string.structure_identity),
    )
}

/** The Structure tab's body (`TableStructure`, `StructureKeys`), under the tab bar. */
@Composable
fun ColumnScope.StructurePage(tab: io.github.lamka02sk.deadlock.app.OpenTab, view: StructureView, actions: StructureActions) {
    val c = Dl.colors
    val state = view.state
    val s = state.structure
    if (s == null) {
        state.error?.let { Band(it, Modifier.padding(16.dp), kind = BandKind.Danger) }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            if (state.loading) Spinner(size = 24.dp)
            else DlButton(stringResource(R.string.connections_try_again), actions.onRetry, kind = ButtonKind.Outlined)
        }
        return
    }
    val w = words()
    val editable = !s.view
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("${tab.schema}.${tab.name}", Modifier.weight(1f), style = Dl.type.mono.copy(fontWeight = FontWeight.Medium), color = c.tx, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Hint(pluralStringResource(R.plurals.structure_column_count, s.columns.size, s.columns.size))
        if (editable) Hint(pluralStringResource(R.plurals.structure_index_count, s.indexes.size, s.indexes.size))
        val size = (s.facts.data_bytes.value ?: 0) + (s.facts.index_bytes.value ?: 0)
        if (size > 0) Hint(byteSize(size))
    }
    // Rows of the list, and where each section starts, for the chips.
    val rows = mutableListOf<@Composable () -> Unit>()
    val starts = mutableMapOf<Section, Int>()
    fun section(sec: Section, title: Int, add: Int? = null, onAdd: () -> Unit = {}) {
        starts.getOrPut(sec) { rows.size }
        rows += {
            SectionHeader(stringResource(title)) {
                if (add != null && editable) DlButton(stringResource(add), onAdd, kind = ButtonKind.Text, icon = DlIcons.Plus)
            }
        }
    }
    fun empty(text: Int) {
        rows += {
            Column { Hint(stringResource(text), Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp)); Divider() }
        }
    }
    section(Section.Columns, R.string.structure_columns, R.string.structure_add_column, actions.onAddColumn)
    s.columns.forEachIndexed { i, col ->
        rows += {
            ListRow(minHeight = 56.dp, onClick = if (editable) ({ actions.onEditColumn(i) }) else null) {
                when {
                    col.primary_key -> Icon(DlIcons.Key, stringResource(R.string.grid_primary_key), Modifier.size(20.dp), tint = c.warn)
                    col.foreign_key -> Icon(DlIcons.ForeignKey, stringResource(R.string.structure_foreign_key), Modifier.size(20.dp), tint = c.link)
                    else -> Box(Modifier.size(20.dp))
                }
                RowText(col.name, columnNotes(col, w), bold = true, monoHint = false, Modifier.weight(1f))
                Ty(typeLabel(col.column_type))
            }
        }
    }
    if (editable) {
        section(Section.Indexes, R.string.structure_indexes, R.string.structure_add_index, actions.onAddIndex)
        if (s.indexes.isEmpty()) empty(R.string.structure_no_indexes)
        for (ix in s.indexes) rows += {
            ListRow(minHeight = 56.dp, onClick = { actions.onMenu("drop_index" to ix.name) }) {
                RowText(ix.name, indexParts(ix.parts), modifier = Modifier.weight(1f))
                Ty(if (ix.primary) stringResource(R.string.structure_primary) else if (ix.unique) stringResource(R.string.structure_unique) else ix.kind.lowercase())
            }
        }
        section(Section.Keys, R.string.structure_foreign_keys, R.string.structure_add_foreign_key, actions.onAddForeignKey)
        if (s.foreign_keys.isEmpty()) empty(R.string.structure_no_foreign_keys)
        for (k in s.foreign_keys) rows += {
            ListRow(minHeight = 56.dp, onClick = { actions.onMenu("drop_foreign_key" to k.name) }) {
                Icon(DlIcons.ForeignKey, null, Modifier.size(20.dp), tint = c.link)
                val to = k.to.table + "." + k.to_columns.joinToString(", ")
                RowText(k.name, stringResource(R.string.structure_references, k.from_columns.joinToString(", "), to), modifier = Modifier.weight(1f))
                Ty(stringResource(R.string.structure_on_delete, k.on_delete))
            }
        }
        section(Section.Keys, R.string.structure_referenced_by)
        if (s.referenced_by.isEmpty()) empty(R.string.structure_no_references)
        for (k in s.referenced_by) rows += {
            ListRow(minHeight = 56.dp) {
                val from = k.from.table + "." + k.from_columns.joinToString(", ")
                RowText(k.name, stringResource(R.string.structure_references, from, k.to_columns.joinToString(", ")), modifier = Modifier.weight(1f))
                Ty(stringResource(R.string.structure_on_delete, k.on_delete))
            }
        }
        if (s.checks_unsupported) {
            section(Section.Checks, R.string.structure_checks_title)
            empty(R.string.structure_checks_unsupported)
        } else {
            section(Section.Checks, R.string.structure_checks_title, R.string.structure_add_check, actions.onAddCheck)
            if (s.checks.isEmpty()) empty(R.string.structure_no_checks)
            for (ch in s.checks) rows += {
                ListRow(minHeight = 56.dp, onClick = { actions.onMenu("drop_check" to ch.name) }) {
                    RowText(ch.name, ch.condition, modifier = Modifier.weight(1f))
                    if (!ch.enabled) Ty(stringResource(R.string.structure_disabled))
                }
            }
        }
    }
    val facts = facts(s)
    if (facts.isNotEmpty()) {
        section(Section.Definition, R.string.structure_details)
        rows += {
            Column {
                for ((label, value) in facts) Row(
                    Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(label, Modifier.width(112.dp), style = Dl.type.small, color = c.tx2)
                    Text(value, Modifier.weight(1f), style = Dl.type.mono, color = c.tx, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Divider()
            }
        }
    }
    starts.getOrPut(Section.Definition) { rows.size }
    rows += {
        SectionHeader(stringResource(R.string.structure_definition)) {
            DlButton(stringResource(R.string.structure_copy), { actions.onCopy(s.ddl) }, kind = ButtonKind.Text, icon = DlIcons.Copy)
        }
    }
    rows += {
        CodeBox(remember(s.ddl, c) { sqlColours(s.ddl, c) }, stringResource(R.string.structure_definition), Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), maxHeight = 640.dp)
    }
    val shown = Section.entries.filter { it in starts }
    val list = remember(s.view) { LazyListState(Section.entries.getOrNull(view.section)?.let { starts[it] } ?: 0) }
    val at by remember(starts) { derivedStateOf { shown.lastOrNull { (starts[it] ?: 0) <= list.firstVisibleItemIndex } ?: Section.Columns } }
    val scope = rememberCoroutineScope()
    Column {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(16.dp, 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (sec in shown) {
                val label = stringResource(sec.label)
                // Bounded: a chip's text takes a weight, which an unbounded scrolling row would squeeze to nothing.
                Chip(label, { scope.launch { list.animateScrollToItem(starts[sec] ?: 0) } }, label, Modifier.widthIn(max = 200.dp), on = sec == at)
            }
        }
        Divider()
    }
    LazyColumn(Modifier.weight(1f), state = list) {
        items(rows.size) { rows[it]() }
    }
}

@Composable
private fun facts(s: StructureResult): List<Pair<String, String>> {
    val f = s.facts
    return buildList {
        f.engine.value?.let { add(stringResource(R.string.structure_engine) to it) }
        f.collation.value?.let { add(stringResource(R.string.structure_collation) to it) }
        f.rows.value?.let { add(stringResource(R.string.structure_rows) to stringResource(R.string.structure_rows_about, grouped(it))) }
        f.data_bytes.value?.let { add(stringResource(R.string.structure_data_size) to byteSize(it)) }
        f.index_bytes.value?.let { add(stringResource(R.string.structure_index_size) to byteSize(it)) }
        f.tablespace.value?.let { add(stringResource(R.string.structure_tablespace) to it) }
        if (f.comment.isNotEmpty()) add(stringResource(R.string.structure_comment) to f.comment)
    }
}

/** `.two` of a structure row: the mono name over its hint. */
@Composable
private fun RowText(name: String, hint: String, bold: Boolean = false, monoHint: Boolean = true, modifier: Modifier = Modifier) {
    val c = Dl.colors
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(name, style = if (bold) Dl.type.mono.copy(fontWeight = FontWeight.Medium) else Dl.type.mono, color = c.tx, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (hint.isNotEmpty()) Text(hint, style = if (monoHint) Dl.type.monoSmall else Dl.type.small, color = c.tx3, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** A column's type as a row shows it: an enum or set by its member count, as the canvas does. */
@Composable
private fun typeLabel(type: String): String {
    val n = io.github.lamka02sk.deadlock.app.members(type) ?: return type
    return pluralStringResource(R.plurals.structure_members, n, type.substringBefore('(').trim().lowercase(), n)
}

/** `.ty`: the mono label at a row's end. */
@Composable
private fun Ty(text: String) {
    Text(text, Modifier.widthIn(max = 168.dp), style = Dl.type.monoSmall, color = Dl.colors.tx3, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/**
 * What opens over the Structure tab: the form, a row's sheet, the confirm dialog. [subtitle] is
 * `schema.table`, [connection] the confirm's "Run on …".
 */
@Composable
fun StructureOverlays(tab: io.github.lamka02sk.deadlock.app.OpenTab, view: StructureView, actions: StructureActions) {
    val state = view.state
    val s = state.structure ?: return
    val plan = view.plan
    val subtitle = "${tab.schema}.${tab.name}"
    when (val f = state.form) {
        is StructureForm.Column -> {
            val names = s.columns.map { it.name }
            ColumnFormPage(
                stringResource(if (f.edit != null) R.string.column_edit else R.string.column_add), subtitle, tab.environment,
                f.draft, f.base, state.lists, s.oracle, postgres = s.postgres,
                positions = if (s.oracle || s.postgres) null else names.filter { it != f.edit },
                plan = plan, action = stringResource(if (f.edit != null) R.string.change_apply else R.string.column_add),
                onDraft = { actions.onForm(f.copy(draft = it)) },
                onCancel = { actions.onForm(null) },
                onApply = actions.onSubmit,
                menu = f.edit?.let { name ->
                    // Oracle and PostgreSQL cannot reorder columns.
                    val moves = !s.oracle && !s.postgres
                    listOfNotNull(
                        movedPosition(names, name, -1)?.takeIf { moves }?.let { p -> Triple(DlIcons.ArrowUp, stringResource(R.string.column_move_up)) { actions.onForm(f.copy(draft = f.draft.copy(position = p))) } },
                        movedPosition(names, name, 1)?.takeIf { moves }?.let { p -> Triple(DlIcons.ArrowDown, stringResource(R.string.column_move_down)) { actions.onForm(f.copy(draft = f.draft.copy(position = p))) } },
                        Triple(DlIcons.Trash, stringResource(R.string.column_drop)) { actions.onDrop("drop_column", name) },
                    )
                },
            )
        }
        is StructureForm.Index -> IndexFormPage(f, s, state.lists, subtitle, tab.environment, plan, actions)
        is StructureForm.ForeignKey -> ForeignKeyFormPage(f, s, state, subtitle, tab.environment, plan, actions)
        is StructureForm.Check -> FormPage(
            stringResource(R.string.check_add), subtitle, tab.environment, { actions.onForm(null) },
            dock = { DockActions(plan, stringResource(R.string.check_add), { actions.onForm(null) }, actions.onSubmit, tall = true) },
        ) {
            DlTextField(f.name, { actions.onForm(f.copy(name = it)) }, stringResource(R.string.field_name), mono = true)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                DlTextField(f.condition, { actions.onForm(f.copy(condition = it)) }, stringResource(R.string.check_expression), mono = true, lines = 4, height = 112.dp)
                Hint(stringResource(R.string.check_hint))
            }
        }
        null -> {}
    }
    state.menu?.let { (kind, name) ->
        BottomSheet(name, { actions.onMenu(null) }, titleStyle = Dl.type.sheetMono) {
            SheetRow(DlIcons.Trash, dropLabel(kind), { actions.onDrop(kind, name) }, danger = true)
        }
    }
    val wanted = view.wanted
    if (plan.confirming && wanted != null) ConfirmFor(wanted, connectionName(tab.connection), tab.environment == "production", plan, actions.onConfirm, actions.onDismiss)
}

/** The confirm dialog of [a]: a drop names what it drops; anything else asks to run on the connection. */
@Composable
fun ConfirmFor(a: StructureAction, connection: String, production: Boolean, plan: Plan, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val drop = destructive(a.kind)
    val title = when {
        drop -> stringResource(dropTitle(a.kind), a.name.orEmpty())
        production -> stringResource(R.string.confirm_run_production, connection)
        else -> stringResource(R.string.confirm_run_on, connection)
    }
    ChangeConfirm(title, production, plan, if (drop) dropLabel(a.kind) else stringResource(R.string.confirm_run), drop, onDismiss, onConfirm)
}

private fun dropTitle(kind: String) = when (kind) {
    "drop_column" -> R.string.drop_column_title
    "drop_index" -> R.string.drop_index_title
    "drop_foreign_key" -> R.string.drop_foreign_key_title
    "drop_check" -> R.string.drop_check_title
    "truncate_table" -> R.string.truncate_title
    else -> R.string.drop_table_title
}

@Composable
private fun dropLabel(kind: String) = stringResource(
    when (kind) {
        "drop_column" -> R.string.column_drop
        "drop_index" -> R.string.drop_index
        "drop_foreign_key" -> R.string.drop_foreign_key
        "drop_check" -> R.string.drop_check
        "truncate_table" -> R.string.truncate
        else -> R.string.drop_table
    },
)

/** A form screen: close, title with the environment pill and `schema.table`, the fields scrolling, then the [dock]. */
@Composable
private fun FormPage(
    title: String,
    subtitle: String,
    environment: String,
    onCancel: () -> Unit,
    titleTrailing: @Composable () -> Unit = {},
    menu: List<Triple<androidx.compose.ui.graphics.vector.ImageVector, String, () -> Unit>>? = null,
    dock: @Composable ColumnScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    BackHandler(onBack = onCancel)
    var open by remember { mutableStateOf(false) }
    // It lies over the table's screen: a tap on an empty spot (where the tab counter is under it) stops here.
    Box(Modifier.fillMaxSize().pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }) {
        Page {
            AppBar(
                title, subtitle, onBack = onCancel, backLabel = stringResource(R.string.cancel), backIcon = DlIcons.Close,
                titleTrailing = { titleTrailing(); EnvPill(environment) },
            ) {
                if (menu != null) DlIconButton(DlIcons.Kebab, stringResource(R.string.column_more), { open = true })
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp), content = content)
            Dock(stringResource(R.string.change_statement), dock)
        }
        if (open && menu != null) BottomSheet(title, { open = false }) {
            for ((icon, text, go) in menu) SheetRow(icon, text, { open = false; go() }, danger = icon == DlIcons.Trash)
        }
    }
}

/** The dock's SQL and its Cancel and action buttons; without a [plan] (New table's column) only Cancel and Done. */
@Composable
private fun ColumnScope.DockActions(plan: Plan?, action: String, onCancel: () -> Unit, onApply: () -> Unit, tall: Boolean = false) {
    if (plan != null) PlanBody(plan)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
        val h = if (tall) 44.dp else 40.dp
        DlButton(stringResource(R.string.cancel), onCancel, kind = ButtonKind.Text, height = h)
        DlButton(action, onApply, enabled = plan?.ready ?: true, busy = plan?.applying == true, height = h)
    }
}

/**
 * The column form (`Column`): add or edit. [base] is the column as the database has it (the change dots);
 * [positions] the other columns (null hides Position: Oracle and PostgreSQL add at the end, a new table orders by its
 * list). [postgres]: no collation or ON UPDATE either, and auto increment is an identity column.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ColumnFormPage(
    title: String,
    subtitle: String,
    environment: String,
    draft: NewColumn,
    base: NewColumn?,
    lists: ListsResult?,
    oracle: Boolean,
    positions: List<String>?,
    plan: Plan?,
    action: String,
    onDraft: (NewColumn) -> Unit,
    onCancel: () -> Unit,
    onApply: () -> Unit,
    menu: List<Triple<androidx.compose.ui.graphics.vector.ImageVector, String, () -> Unit>>? = null,
    postgres: Boolean = false,
) {
    val type = draft.data_type
    // Collation and ON UPDATE are MySQL's and MariaDB's.
    val mysql = !oracle && !postgres
    FormPage(title, subtitle, environment, onCancel, menu = menu, dock = { DockActions(plan, action, onCancel, onApply) }) {
        DlTextField(draft.name, { onDraft(draft.copy(name = it)) }, stringResource(R.string.field_name), mono = true, changed = base != null && draft.name != base.name)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val types = lists?.column_types.orEmpty().let { if (type in it) it else listOf(type) + it }
            Select(
                stringResource(R.string.column_type), types, types.indexOf(type), { onDraft(draft.copy(data_type = types[it])) },
                Modifier.weight(1f), mono = true, changed = base != null && type != base.data_type,
            )
            DlTextField(
                draft.length, { onDraft(draft.copy(length = it)) }, stringResource(R.string.column_length), Modifier.width(140.dp),
                mono = true, changed = base != null && draft.length != base.length,
            )
        }
        DlTextField(draft.default, { onDraft(draft.copy(default = it)) }, stringResource(R.string.column_default), mono = true, changed = base != null && draft.default != base.default)
        if (positions != null || mysql) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (positions != null) {
                val (labels, values) = positionOptions(positions, base == null)
                val at = values.indexOf(draft.position).takeIf { it >= 0 } ?: 0
                Select(
                    stringResource(R.string.column_position), labels, at, { onDraft(draft.copy(position = values[it])) }, Modifier.weight(1f),
                    changed = base != null && draft.position != base.position,
                )
            }
            if (mysql) {
                val text = isTextType(type)
                val names = lists?.collations.orEmpty().mapNotNull { it.firstOrNull() }
                val labels = if (text) listOf(stringResource(R.string.column_collation_default)) + names else listOf(stringResource(R.string.column_collation_none, type))
                val at = if (text) draft.collation.value?.let { names.indexOf(it) + 1 }?.takeIf { it > 0 } ?: 0 else 0
                Select(
                    stringResource(R.string.column_collation), labels, at,
                    { onDraft(draft.copy(collation = OrNull(if (it == 0) null else names[it - 1]))) }, Modifier.weight(1f), enabled = text,
                    changed = base != null && draft.collation != base.collation,
                )
            }
        }
        DlTextField(draft.comment, { onDraft(draft.copy(comment = it)) }, stringResource(R.string.column_comment), changed = base != null && draft.comment != base.comment)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            CheckBox(stringResource(R.string.column_nullable), draft.nullable, { onDraft(draft.copy(nullable = it)) })
            if (!oracle && isIntType(type)) CheckBox(
                stringResource(if (postgres) R.string.column_identity else R.string.column_auto_increment), draft.auto_increment, { onDraft(draft.copy(auto_increment = it)) },
            )
            if (mysql && isTimeType(type)) CheckBox(stringResource(R.string.column_on_update), draft.on_update, { onDraft(draft.copy(on_update = it)) })
        }
        if (postgres && type.trim().lowercase().let { it.startsWith("date") || it.startsWith("timestamp") }) Hint(stringResource(R.string.column_on_update_postgres))
    }
}

@Composable
private fun positionOptions(columns: List<String>, adding: Boolean): Pair<List<String>, List<kotlinx.serialization.json.JsonElement>> {
    val labels = mutableListOf<String>()
    val values = mutableListOf<kotlinx.serialization.json.JsonElement>()
    if (adding) {
        labels += stringResource(R.string.column_last)
        values += LAST
    }
    labels += stringResource(R.string.column_first)
    values += FIRST
    for (c in columns) {
        labels += stringResource(R.string.column_after, c)
        values += after(c)
    }
    return labels to values
}

/** The index form (`Index`): name, type, the ordered columns with their order, direction and prefix. */
@Composable
private fun IndexFormPage(f: StructureForm.Index, s: StructureResult, lists: ListsResult?, subtitle: String, environment: String, plan: Plan, actions: StructureActions) {
    val c = Dl.colors
    val types = s.columns.associate { it.name to it.column_type }
    FormPage(
        stringResource(R.string.index_add), subtitle, environment, { actions.onForm(null) },
        dock = { DockActions(plan, stringResource(R.string.index_add), { actions.onForm(null) }, actions.onSubmit, tall = true) },
    ) {
        DlTextField(f.name, { actions.onForm(f.copy(name = it)) }, stringResource(R.string.field_name), mono = true)
        // A table has one primary key: when it has one, the kind is not offered.
        val kinds = lists?.index_kinds.orEmpty().filter { it != "primary key" || s.indexes.none { i -> i.primary } }.ifEmpty { listOf(f.kind) }
        Segmented(
            stringResource(R.string.index_type), kinds.map { k -> k.replaceFirstChar { it.uppercase() } }, kinds.indexOf(f.kind).coerceAtLeast(0),
            { actions.onForm(f.copy(kind = kinds[it])) },
        )
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            FieldLabel(stringResource(R.string.index_columns))
            val shape = RoundedCornerShape(6.dp)
            Column(Modifier.fillMaxWidth().clip(shape).border(1.dp, c.line2, shape)) {
                f.parts.forEachIndexed { i, p ->
                    fun set(q: IndexPart) = actions.onForm(f.copy(parts = f.parts.mapIndexed { j, x -> if (j == i) q else x }))
                    Column {
                        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("${i + 1}", Modifier.width(16.dp), style = Dl.type.mono, color = c.tx3, textAlign = TextAlign.End)
                            Column(Modifier.weight(1f)) {
                                Text(p.column, style = Dl.type.monoInput, color = c.tx, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(typeLabel(types[p.column].orEmpty()), style = Dl.type.monoSmall, color = c.tx3, maxLines = 1)
                            }
                            DlIconButton(DlIcons.ArrowUp, stringResource(R.string.index_move_up, p.column), { actions.onForm(f.copy(parts = moved(f.parts, i, -1))) }, enabled = i > 0)
                            DlIconButton(DlIcons.ArrowDown, stringResource(R.string.index_move_down, p.column), { actions.onForm(f.copy(parts = moved(f.parts, i, 1))) }, enabled = i < f.parts.lastIndex)
                            DlIconButton(DlIcons.Close, stringResource(R.string.index_remove, p.column), { actions.onForm(f.copy(parts = f.parts - p)) })
                        }
                        Row(Modifier.fillMaxWidth().padding(start = 38.dp, end = 12.dp, bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            CheckBox(stringResource(R.string.index_descending), p.descending, { set(p.copy(descending = it)) })
                            Box(Modifier.weight(1f))
                            val prefix = takesPrefix(types[p.column].orEmpty())
                            // PostgreSQL indexes whole columns: the desktop refuses a prefix.
                            if (!s.postgres) Text(stringResource(R.string.index_prefix), style = Dl.type.label, color = c.tx2)
                            if (!s.postgres) DlTextField(
                                p.prefix.value?.toString().orEmpty(), { t -> set(p.copy(prefix = OrNull(t.filter(Char::isDigit).toIntOrNull()))) },
                                stringResource(R.string.index_prefix), Modifier.width(104.dp), placeholder = stringResource(R.string.index_prefix_none),
                                mono = true, enabled = prefix, keyboardType = KeyboardType.Number, height = 40.dp, showLabel = false,
                            )
                        }
                        Divider()
                    }
                }
                val rest = s.columns.filter { col -> f.parts.none { it.column == col.name } }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(enabled = rest.isNotEmpty(), role = Role.Button) { actions.onForm(f.copy(picking = true)) }
                        .padding(start = 12.dp, end = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(DlIcons.Plus, null, Modifier.size(20.dp), tint = c.link)
                    Text(stringResource(R.string.index_add_column), Modifier.weight(1f), style = Dl.type.button, color = c.link)
                    Ty(stringResource(R.string.index_more, rest.size))
                }
            }
            val text = s.columns.firstOrNull { takesPrefix(it.column_type) }?.name
            if (!s.postgres) Hint(if (text != null) stringResource(R.string.index_prefix_hint_example, text) else stringResource(R.string.index_prefix_hint))
        }
    }
    if (f.picking) BottomSheet(stringResource(R.string.index_add_column), { actions.onForm(f.copy(picking = false)) }) {
        Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
            for (col in s.columns.filter { col -> f.parts.none { it.column == col.name } }) {
                SheetRow(null, col.name, { actions.onForm(f.copy(parts = f.parts + IndexPart(col.name, false, false, OrNull(null)), picking = false)) }, mono = true) {
                    Text(typeLabel(col.column_type), style = Dl.type.monoSmall, color = c.tx3)
                }
            }
        }
    }
}

/** The foreign key form (`ForeignKey`): the referenced table from the schema, column pairs, the two actions. */
@Composable
private fun ForeignKeyFormPage(f: StructureForm.ForeignKey, s: StructureResult, state: StructureState, subtitle: String, environment: String, plan: Plan, actions: StructureActions) {
    val ref = f.table?.let { state.refs[it.table] }
    val fkActions = state.lists?.fk_actions.orEmpty()
    FormPage(
        stringResource(R.string.fk_add), subtitle, environment, { actions.onForm(null) },
        dock = { DockActions(plan, stringResource(R.string.change_apply), { actions.onForm(null) }, actions.onSubmit) },
    ) {
        DlTextField(f.name, { actions.onForm(f.copy(name = it)) }, stringResource(R.string.field_name), mono = true)
        val tables = state.tables
        if (tables == null) Spinner(size = 20.dp)
        else Select(stringResource(R.string.fk_table), tables, tables.indexOf(f.table?.table).coerceAtLeast(0), { actions.onPickTable(tables[it]) }, mono = true)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            FieldLabel(stringResource(R.string.fk_columns))
            val mine = s.columns.map { it.name }
            val theirs = ref?.columns?.map { it.name }.orEmpty()
            f.pairs.forEachIndexed { i, (col, to) ->
                fun set(p: Pair<String, String>) = actions.onForm(f.copy(pairs = f.pairs.mapIndexed { j, x -> if (j == i) p else x }))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val type = s.columns.firstOrNull { it.name == col }?.column_type.orEmpty()
                    Select(
                        stringResource(R.string.fk_column, i + 1), mine, mine.indexOf(col).coerceAtLeast(0), { set(mine[it] to to) },
                        Modifier.weight(1f), mono = true, showLabel = false, hint = type,
                    )
                    val rc = ref?.columns?.firstOrNull { it.name == to }
                    val rt = rc?.let { if (it.primary_key) stringResource(R.string.fk_type_pk, it.column_type) else it.column_type }.orEmpty()
                    val opts = theirs.ifEmpty { listOf(to) }
                    Select(
                        stringResource(R.string.fk_ref_column, i + 1), opts, opts.indexOf(to).coerceAtLeast(0), { set(col to opts[it]) },
                        Modifier.weight(1f), mono = true, showLabel = false, hint = rt, enabled = theirs.isNotEmpty(),
                    )
                    DlIconButton(DlIcons.Close, stringResource(R.string.fk_remove, i + 1), { actions.onForm(f.copy(pairs = f.pairs.filterIndexed { j, _ -> j != i })) }, enabled = f.pairs.size > 1)
                }
            }
            DlButton(
                stringResource(R.string.fk_add_column), { actions.onForm(f.copy(pairs = f.pairs + (mine.firstOrNull().orEmpty() to theirs.firstOrNull().orEmpty()))) },
                Modifier.offset(x = (-14).dp), kind = ButtonKind.Text, icon = DlIcons.Plus,
            )
        }
        if (fkActions.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Select(stringResource(R.string.fk_on_delete), fkActions, fkActions.indexOf(f.onDelete).coerceAtLeast(0), { actions.onForm(f.copy(onDelete = fkActions[it])) }, Modifier.weight(1f))
            if (!s.oracle) Select(stringResource(R.string.fk_on_update), fkActions, fkActions.indexOf(f.onUpdate).coerceAtLeast(0), { actions.onForm(f.copy(onUpdate = fkActions[it])) }, Modifier.weight(1f))
            else Box(Modifier.weight(1f))
        }
    }
}

/** A table's actions sheet from its tab's kebab (`BrowserMenu`'s last rows). */
@Composable
fun TableMenuSheet(name: String, onDismiss: () -> Unit, onAsk: (String) -> Unit) {
    BottomSheet(name, onDismiss, icon = DlIcons.Table, titleStyle = Dl.type.sheetMono) {
        SheetRow(DlIcons.Pencil, stringResource(R.string.browser_rename), { onDismiss(); onAsk("rename_table") })
        SheetRow(DlIcons.Truncate, stringResource(R.string.browser_truncate), { onDismiss(); onAsk("truncate_table") })
        SheetRow(DlIcons.Trash, stringResource(R.string.browser_drop_table), { onDismiss(); onAsk("drop_table") }, danger = true)
    }
}

/** Rename, Truncate or Drop of a table (`BrowserRename`, the `truncate` sheet, `BrowserDrop`): the dialog is the review. */
@Composable
fun TableAskDialog(
    ask: TableAsk, production: Boolean, plan: Plan, onRename: (String) -> Unit, onConfirm: () -> Unit, onDismiss: () -> Unit,
    onCascade: (Boolean) -> Unit = {},
) {
    when (ask.kind) {
        "rename_table" -> ChangeConfirm(
            stringResource(R.string.rename_title, ask.table), production, plan, stringResource(R.string.rename), false, onDismiss, onConfirm,
            lead = false, enabled = ask.to.isNotBlank() && ask.to.trim() != ask.table,
        ) {
            DlTextField(ask.to, onRename, stringResource(R.string.rename_new_name), mono = true)
        }
        "truncate_table" -> ChangeConfirm(stringResource(R.string.truncate_title, ask.table), production, plan, stringResource(R.string.truncate), true, onDismiss, onConfirm)
        else -> ChangeConfirm(
            stringResource(R.string.drop_table_title, ask.table), production, plan, stringResource(R.string.drop_table), true, onDismiss, onConfirm,
            extra = { if (ask.engine == "postgres") CheckBox(stringResource(R.string.drop_table_cascade_postgres), ask.cascade, onCascade) },
        )
    }
}

/** Callbacks of New table. */
class NewTableActions(
    val onDraft: (NewTableDraft) -> Unit = {},
    val onCancel: () -> Unit = {},
    val onCreate: () -> Unit = {},
    val onConfirm: () -> Unit = {},
    val onDismiss: () -> Unit = {},
)

/** `NewTable`: name, engine and collation (MySQL, MariaDB), comment, the columns, the primary key; Create runs it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NewTableScreen(t: NewTableDraft, lists: ListsResult?, environment: String, oracle: Boolean, plan: Plan, wanted: StructureAction?, actions: NewTableActions, postgres: Boolean = false) {
    val c = Dl.colors
    BackHandler(onBack = actions.onCancel)
    val subtitle = "${t.schema}.${t.name.trim().ifEmpty { "…" }}"
    Box(Modifier.fillMaxSize()) {
        Page {
            AppBar(
                stringResource(R.string.new_table), subtitle, onBack = actions.onCancel, backLabel = stringResource(R.string.new_table_discard), backIcon = DlIcons.Close,
                titleTrailing = { Pill(stringResource(R.string.new_table_draft)); EnvPill(environment) },
            )
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    DlTextField(t.name, { actions.onDraft(t.copy(name = it)) }, stringResource(R.string.field_name), mono = true)
                    if (!oracle && !postgres) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        val engines = listOf(stringResource(R.string.new_table_server_default)) + lists?.engines.orEmpty()
                        Select(
                            stringResource(R.string.structure_engine), engines, t.engine?.let { lists?.engines?.indexOf(it)?.plus(1) }?.coerceAtLeast(0) ?: 0,
                            { actions.onDraft(t.copy(engine = if (it == 0) null else engines[it])) }, Modifier.weight(1f),
                        )
                        val names = lists?.collations.orEmpty().mapNotNull { it.firstOrNull() }
                        val labels = listOf(stringResource(R.string.new_table_schema_default)) + names
                        Select(
                            stringResource(R.string.column_collation), labels, t.collation?.let { names.indexOf(it) + 1 }?.coerceAtLeast(0) ?: 0,
                            { actions.onDraft(t.copy(collation = if (it == 0) null else names[it - 1])) }, Modifier.weight(1f),
                        )
                    }
                    DlTextField(t.comment, { actions.onDraft(t.copy(comment = it)) }, stringResource(R.string.column_comment))
                }
                Divider()
                val type = lists?.column_types?.firstOrNull() ?: "int"
                SectionHeader(stringResource(R.string.structure_columns)) {
                    DlButton(stringResource(R.string.structure_add_column), { actions.onDraft(t.copy(editing = -1, column = blankColumn(type))) }, kind = ButtonKind.Text, icon = DlIcons.Plus)
                }
                val w = words()
                t.columns.forEachIndexed { i, col ->
                    ListRow(minHeight = 56.dp, onClick = { actions.onDraft(t.copy(editing = i, column = col)) }) {
                        Text("${i + 1}", Modifier.width(20.dp), style = Dl.type.monoSmall, color = c.tx3)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(col.name, style = Dl.type.mono.copy(fontWeight = FontWeight.Medium), color = c.tx, maxLines = 1)
                                if (col.name in t.primaryKey) Icon(DlIcons.Key, stringResource(R.string.grid_primary_key), Modifier.size(16.dp), tint = c.warn)
                            }
                            Text(draftNotes(col, w, postgres), style = Dl.type.small, color = c.tx3, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Ty(col.data_type + col.length.takeIf { it.isNotBlank() }?.let { "($it)" }.orEmpty())
                    }
                }
                SectionHeader(stringResource(R.string.new_table_primary_key))
                FlowRow(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (k in t.primaryKey) Chip(
                        k, { actions.onDraft(t.copy(primaryKey = togglePk(t.primaryKey, k))) }, stringResource(R.string.new_table_pk_remove, k),
                        style = Dl.type.mono, trailing = { Icon(DlIcons.Close, null, Modifier.size(16.dp), tint = c.tx) },
                    )
                    if (t.columns.any { it.name !in t.primaryKey }) Chip(
                        stringResource(R.string.fk_add_column), { actions.onDraft(t.copy(picking = true)) }, stringResource(R.string.fk_add_column), icon = DlIcons.Plus,
                    )
                }
            }
            Dock(stringResource(R.string.change_statement)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.change_statement), style = Dl.type.section, color = c.tx)
                    Hint(pluralStringResource(R.plurals.new_table_summary, t.columns.size, t.columns.size), Modifier.weight(1f))
                    Row(
                        Modifier.offset(x = 10.dp).heightIn(min = 40.dp).clip(RoundedCornerShape(8.dp))
                            .clickable(role = Role.Button) { actions.onDraft(t.copy(review = !t.review)) }.padding(horizontal = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(stringResource(R.string.changes_review), style = Dl.type.button, color = c.link)
                        Icon(if (t.review) DlIcons.ChevronDown else DlIcons.ChevronUp, null, Modifier.size(16.dp), tint = c.link)
                    }
                }
                if (t.review) PlanBody(plan, maxHeight = 240.dp)
                else {
                    plan.failed?.let { Band(it, kind = BandKind.Danger) }
                    plan.invalid?.let { ErrorLine(it) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Hint(stringResource(R.string.new_table_after), Modifier.weight(1f))
                    DlButton(stringResource(R.string.new_table_discard_button), actions.onCancel, kind = ButtonKind.Outlined)
                    DlButton(stringResource(R.string.new_table_create), actions.onCreate, enabled = plan.ready, busy = plan.applying)
                }
            }
        }
        val i = t.editing
        val col = t.column
        if (i != null && col != null) ColumnFormPage(
            stringResource(if (i in t.columns.indices) R.string.column_edit else R.string.column_add), subtitle, environment, col, null, lists, oracle,
            positions = null, plan = null, action = stringResource(R.string.column_done), postgres = postgres,
            onDraft = { actions.onDraft(t.copy(column = it)) },
            onCancel = { actions.onDraft(t.copy(editing = null, column = null)) },
            onApply = { actions.onDraft(t.saveColumn(i, col)) },
            menu = if (i in t.columns.indices) listOf(Triple(DlIcons.Trash, stringResource(R.string.column_remove)) { actions.onDraft(t.removeColumn(i)) }) else null,
        )
        if (t.picking) BottomSheet(stringResource(R.string.new_table_pk_add), { actions.onDraft(t.copy(picking = false)) }) {
            for (cl in t.columns.filter { it.name !in t.primaryKey }) {
                SheetRow(null, cl.name, { actions.onDraft(t.copy(primaryKey = togglePk(t.primaryKey, cl.name), picking = false)) }, mono = true) {
                    Text(cl.data_type, style = Dl.type.monoSmall, color = c.tx3)
                }
            }
        }
        if (plan.confirming && wanted != null) ConfirmFor(wanted, connectionName(t.connection), environment == "production", plan, actions.onConfirm, actions.onDismiss)
    }
}

/** A new table's column under its name: "not null, auto increment, default 'x'". */
private fun draftNotes(c: NewColumn, w: ColumnWords, postgres: Boolean) = buildList {
    add(if (c.nullable) w.nullable else w.notNull)
    if (c.auto_increment) add(if (postgres) w.identity else w.autoIncrement)
    if (c.default.isNotBlank()) add(w.default(c.default))
    if (c.on_update) add(w.onUpdate("CURRENT_TIMESTAMP"))
}.joinToString(", ")
