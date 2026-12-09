package io.github.lamka02sk.deadlock.ui.screens

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.layout
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.lamka02sk.deadlock.R
import io.github.lamka02sk.deadlock.app.ConnState
import io.github.lamka02sk.deadlock.app.ObjectAsk
import io.github.lamka02sk.deadlock.app.ObjectPage
import io.github.lamka02sk.deadlock.app.ObjectState
import io.github.lamka02sk.deadlock.app.OpenTab
import io.github.lamka02sk.deadlock.app.PhoneSettings
import io.github.lamka02sk.deadlock.app.Plan
import io.github.lamka02sk.deadlock.app.SqlKey
import io.github.lamka02sk.deadlock.app.SqlSyntax
import io.github.lamka02sk.deadlock.app.Code
import io.github.lamka02sk.deadlock.app.code
import io.github.lamka02sk.deadlock.app.codeOn
import io.github.lamka02sk.deadlock.app.bareName
import io.github.lamka02sk.deadlock.app.triggerNamed
import io.github.lamka02sk.deadlock.app.orderKind
import io.github.lamka02sk.deadlock.app.orderOther
import io.github.lamka02sk.deadlock.app.pages
import io.github.lamka02sk.deadlock.app.unapplied
import io.github.lamka02sk.deadlock.app.valid
import io.github.lamka02sk.deadlock.remote.ApplyOutcome
import io.github.lamka02sk.deadlock.remote.CompleteItem
import io.github.lamka02sk.deadlock.remote.EventProps
import io.github.lamka02sk.deadlock.remote.Every
import io.github.lamka02sk.deadlock.remote.MatViewProps
import io.github.lamka02sk.deadlock.remote.ObjectChange
import io.github.lamka02sk.deadlock.remote.ObjectDraft
import io.github.lamka02sk.deadlock.remote.ObjectError
import io.github.lamka02sk.deadlock.remote.ObjectPlan
import io.github.lamka02sk.deadlock.remote.OrNull
import io.github.lamka02sk.deadlock.remote.Param
import io.github.lamka02sk.deadlock.remote.Properties
import io.github.lamka02sk.deadlock.remote.RoutineProps
import io.github.lamka02sk.deadlock.remote.Schedule
import io.github.lamka02sk.deadlock.remote.SequenceProps
import io.github.lamka02sk.deadlock.remote.SourceProps
import io.github.lamka02sk.deadlock.remote.SynonymProps
import io.github.lamka02sk.deadlock.remote.TriggerProps
import io.github.lamka02sk.deadlock.remote.ViewProps
import io.github.lamka02sk.deadlock.ui.components.LocalReconnecting
import io.github.lamka02sk.deadlock.ui.components.AppBar
import io.github.lamka02sk.deadlock.ui.components.Band
import io.github.lamka02sk.deadlock.ui.components.BandKind
import io.github.lamka02sk.deadlock.ui.components.BottomSheet
import io.github.lamka02sk.deadlock.ui.components.ButtonKind
import io.github.lamka02sk.deadlock.ui.components.ChangeConfirm
import io.github.lamka02sk.deadlock.ui.components.ChangeDot
import io.github.lamka02sk.deadlock.ui.components.CheckBox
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
import io.github.lamka02sk.deadlock.ui.components.KeyStrip
import io.github.lamka02sk.deadlock.ui.components.ListRow
import io.github.lamka02sk.deadlock.ui.components.Notice
import io.github.lamka02sk.deadlock.ui.components.Page
import io.github.lamka02sk.deadlock.ui.components.Pill
import io.github.lamka02sk.deadlock.ui.components.SectionHeader
import io.github.lamka02sk.deadlock.ui.components.Select
import io.github.lamka02sk.deadlock.ui.components.SheetRow
import io.github.lamka02sk.deadlock.ui.components.SheetSeparator
import io.github.lamka02sk.deadlock.ui.components.Spinner
import io.github.lamka02sk.deadlock.ui.components.SqlEditor
import io.github.lamka02sk.deadlock.ui.components.StripState
import io.github.lamka02sk.deadlock.ui.components.SwitchRow
import io.github.lamka02sk.deadlock.ui.components.TabBar
import io.github.lamka02sk.deadlock.ui.components.TabCounter
import io.github.lamka02sk.deadlock.ui.components.sqlColours
import io.github.lamka02sk.deadlock.ui.components.connectionName
import io.github.lamka02sk.deadlock.ui.theme.Dl

/** Callbacks of an object tab. */
class ObjectActions(
    val onBack: () -> Unit = {},
    val onTabs: () -> Unit = {},
    val onConnect: () -> Unit = {},
    val onRetry: () -> Unit = {},
    val onCloseTab: () -> Unit = {},
    val onPage: (ObjectPage) -> Unit = {},
    /** A view's Data tab: its rows in a table tab. */
    val onData: () -> Unit = {},
    val onProps: (Properties) -> Unit = {},
    val onName: (String) -> Unit = {},
    val onKind: (String) -> Unit = {},
    val onTables: () -> Unit = {},
    val onCode: (TextFieldValue) -> Unit = {},
    val onTyping: (Boolean) -> Unit = {},
    val onSuggestion: (CompleteItem) -> Unit = {},
    val onKey: (SqlKey) -> Unit = {},
    val onUndo: () -> Unit = {},
    val onRedo: () -> Unit = {},
    val onParam: (Int?) -> Unit = {},
    val onRevert: () -> Unit = {},
    val onApply: () -> Unit = {},
    val onConfirm: () -> Unit = {},
    val onDismiss: () -> Unit = {},
    val onStatements: (Boolean) -> Unit = {},
    val onJump: (ObjectError) -> Unit = {},
    val onCloseOutcome: () -> Unit = {},
    val onCopy: (String) -> Unit = {},
    /** Open source in console: a new query tab holding it. */
    val onConsole: (String) -> Unit = {},
    /** Drop… or Rename…: the browser's dialog. */
    val onAsk: (String) -> Unit = {},
    /** Recompile or Revert to last valid: their review. */
    val onReview: (String) -> Unit = {},
    val onCall: () -> Unit = {},
)

/**
 * What an object tab shows: its state and draft, the [page], the plan of the change [wanted] (and the desktop's
 * answer for it, [planned]). [keyboard] null reads the keyboard from the window; screenshots set it.
 */
class ObjectView(
    val tab: OpenTab,
    val state: ObjectState,
    val draft: ObjectDraft?,
    val page: ObjectPage?,
    val code: () -> TextFieldValue,
    val plan: Plan,
    val wanted: ObjectChange?,
    val planned: ObjectPlan?,
    val conn: ConnState,
    val oracle: Boolean,
    val placeholder: String = "",
    val postgres: Boolean = false,
    val canRename: Boolean = false,
    val settings: PhoneSettings = PhoneSettings(),
    val syntax: SqlSyntax = SqlSyntax.Default,
    val keyboard: Boolean? = null,
    val notice: String? = null,
    /** The Complete shortcut asked for the strip (a hardware keyboard brings no soft one up). */
    val strip: Boolean = false,
)

/** Edge to edge inside a form padded by [h] on each side. */
private fun Modifier.bleed(h: Dp) = layout { m, cons ->
    val px = h.roundToPx()
    val p = m.measure(cons.copy(minWidth = cons.minWidth + 2 * px, maxWidth = cons.maxWidth + 2 * px))
    layout(p.width - 2 * px, p.height) { p.place(-px, 0) }
}

/** "materialized view", "procedure": a kind as words. */
fun kindWords(kind: String) = kind.replace('_', ' ')

/** A keyword choice as the Select shows it: `instead_of` → INSTEAD OF. */
private fun sqlWord(s: String) = s.replace('_', ' ').uppercase()

/** The kind's row and tab icon. */
fun objectIcon(kind: String?): ImageVector = when (kind) {
    "view" -> DlIcons.Eye
    "materialized_view" -> DlIcons.Layers
    "type" -> DlIcons.ObjectType
    "trigger" -> DlIcons.Bolt
    "event" -> DlIcons.Calendar
    "sequence" -> DlIcons.NewQuery
    "synonym" -> DlIcons.ForeignKey
    else -> DlIcons.Braces
}

/** `Trigger`, `ViewForm`, `Routine`, `FnForm`, `EventForm`, `SequenceForm`, the Oracle editors, `Package`, `ObjectType`, `ReadOnly`. */
@Composable
fun ObjectScreen(v: ObjectView, tabs: Int, actions: ObjectActions, strip: () -> StripState = { StripState() }) {
    val c = Dl.colors
    val d = v.draft
    val def = v.state.definition
    val ref = v.tab.ref
    val kind = d?.`object`?.kind ?: ref?.kind.orEmpty()
    var menu by remember { mutableStateOf(false) }
    val readOnly = def?.read_only?.value != null
    Box(Modifier.fillMaxSize()) {
        val ime = v.keyboard ?: (WindowInsets.ime.getBottom(LocalDensity.current) > 0)
        var focused by remember { mutableStateOf(false) }
        val field = v.page?.let { p -> d?.props?.let { codeOn(p, it, v.oracle, v.postgres) } }
        val typing = (v.keyboard ?: ((ime || v.strip) && focused)) && field != null && !readOnly
        Page {
            val named = d?.`object`?.name?.takeIf { def != null }?.let { if (v.postgres && kind == "trigger") bareName(kind, it) else it }
            val title = if (v.tab.fresh) stringResource(R.string.object_new_title, kindWords(kind)) else named ?: v.tab.name
            AppBar(
                title, subtitle(v, kind), onBack = actions.onBack,
                titleTrailing = {
                    if (unapplied(def, d)) ChangeDot(true, stringResource(R.string.object_unapplied))
                    EnvPill(v.tab.environment)
                },
                subtitleTrailing = {
                    def?.valid()?.let { ok ->
                        Pill(stringResource(if (ok) R.string.object_valid else R.string.object_invalid), color = if (ok) c.ok else c.danger)
                    }
                },
            ) {
                TabCounter(tabs, actions.onTabs)
                DlIconButton(DlIcons.Kebab, stringResource(R.string.object_more), { menu = true }, enabled = d != null)
            }
            if (v.conn !is ConnState.Connected) {
                return@Page NotConnected(stringResource(R.string.object_not_connected_lead, connectionName(v.tab.connection)), v.conn, actions.onConnect)
            }
            if (v.state.gone) return@Page Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.object_gone), style = Dl.type.body, color = c.tx2)
                DlButton(stringResource(R.string.file_close_tab), actions.onCloseTab, kind = ButtonKind.Outlined)
            }
            if (d == null) {
                v.state.error?.let { msg ->
                    return@Page Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        ErrorLine(msg)
                        DlButton(stringResource(R.string.connections_try_again), actions.onRetry, kind = ButtonKind.Outlined)
                    }
                }
                return@Page Loading(v)
            }
            val all = pages(kind, d.props, v.oracle, v.postgres)
            val page = v.page ?: all.first()
            TabBar(
                all.map { stringResource(pageLabel(it)) }, all.indexOf(page),
                { i -> if (all[i] == ObjectPage.Data) actions.onData() else actions.onPage(all[i]) },
                enabled = { i -> !(all[i] == ObjectPage.Data && v.tab.fresh) },
                badge = { i -> def?.errors?.size?.takeIf { all[i] == ObjectPage.Errors && it > 0 }?.toString() },
                scroll = all.size > 4,
            ) {
                // PostgreSQL's routines are source: their names carry the argument types to call with.
                val pgRoutine = v.postgres && d.props is SourceProps && (kind == "function" || kind == "procedure")
                if ((d.props is RoutineProps || pgRoutine) && !v.tab.fresh) {
                    Box(Modifier.weight(1f))
                    DlButton(stringResource(R.string.object_call), actions.onCall, Modifier.padding(end = 4.dp), kind = ButtonKind.Text, icon = DlIcons.Play)
                }
            }
            if (d.props is SourceProps && def != null && !v.postgres) StatusRow(v, page, actions)
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val scroll = rememberScrollState()
                val area = maxHeight
                Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
                    def?.read_only?.value?.let {
                        Box(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp)) { Band(it, kind = BandKind.Neutral, icon = DlIcons.Lock) }
                    }
                    v.state.error?.let { ErrorLine(it, Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)) }
                    if (v.state.vanished) Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Missing(v.state.missing, actions)
                    }
                    Content(v, page, field, readOnly, scroll, area, { focused = it }, actions)
                }
            }
            // A package or type body keeps its errors in sight under the editor (`Package`).
            if (page == ObjectPage.Body && def != null && def.errors.isNotEmpty() && !typing) Column(Modifier.heightIn(max = 200.dp).verticalScroll(rememberScrollState())) {
                Divider()
                SectionHeader(stringResource(R.string.object_errors)) { Hint(stringResource(R.string.object_errors_after), Modifier.padding(end = 10.dp)) }
                Errors(def.errors, actions)
            }
            ObjectDock(v, readOnly, actions)
            DisposableEffect(typing) {
                actions.onTyping(typing)
                onDispose { actions.onTyping(false) }
            }
            if (typing) KeyStrip(strip, actions.onSuggestion, actions.onKey, actions.onUndo, actions.onRedo)
        }
        Notice(v.notice, Modifier.align(Alignment.BottomCenter).padding(bottom = 140.dp))
        if (menu && d != null) MoreSheet(v, kind, readOnly, { menu = false }, actions)
        if (v.state.statements && v.planned != null) StatementsSheet(v, v.planned, readOnly, actions)
        val p = v.plan
        val w = v.wanted
        if (p.confirming && w != null) ObjectConfirm(v, w, actions)
        v.state.param?.let { i -> (d?.props as? RoutineProps)?.let { r -> ParamSheet(r, i, kind == "function", v.oracle, actions) } }
        v.state.outcome?.let { OutcomeSheet(it, actions) }
    }
}

private fun pageLabel(p: ObjectPage) = when (p) {
    ObjectPage.Summary -> R.string.object_summary
    ObjectPage.Data -> R.string.object_data
    ObjectPage.Properties -> R.string.object_properties
    ObjectPage.Source -> R.string.object_source
    ObjectPage.Spec -> R.string.object_spec
    ObjectPage.Body -> R.string.object_body
    ObjectPage.Errors -> R.string.object_errors
}

/** "Trigger on orders", "View on warehouse", "Function in BILLING on erp". */
@Composable
private fun subtitle(v: ObjectView, kind: String): String {
    val words = kindWords(kind).replaceFirstChar { it.uppercase() }
    val schema = v.draft?.`object`?.schema ?: v.tab.ref?.schema.orEmpty()
    val table = (v.draft?.props as? TriggerProps)?.table?.takeIf { it.isNotEmpty() && !v.oracle && !v.tab.fresh }
    return when {
        v.oracle -> stringResource(R.string.object_in_on, words, schema, connectionName(v.tab.connection))
        table != null -> stringResource(R.string.object_on, words, table)
        else -> stringResource(R.string.object_on, words, connectionName(v.tab.connection))
    }
}

/** `TriggerLoading`: what is read from where, and the form's shape. */
@Composable
private fun ColumnScope.Loading(v: ObjectView) {
    val c = Dl.colors
    Column(Modifier.weight(1f).padding(16.dp).semantics { contentDescription = "loading" }, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(stringResource(R.string.object_reading, v.tab.ref?.name.orEmpty(), connectionName(v.tab.connection)), style = Dl.type.body, color = c.tx2)
        @Composable
        fun Sk(m: Modifier, h: Dp = 48.dp) = Box(m.height(h).clip(RoundedCornerShape(6.dp)).background(c.hover))
        Sk(Modifier.fillMaxWidth())
        repeat(2) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { Sk(Modifier.weight(1f)); Sk(Modifier.weight(1f)) }
        }
        Sk(Modifier.fillMaxWidth(), 176.dp)
    }
}

/** Package and type status pills, and Recompile (a type's Summary says where it is edited instead). */
@Composable
private fun StatusRow(v: ObjectView, page: ObjectPage, actions: ObjectActions) {
    val c = Dl.colors
    val def = v.state.definition ?: return
    Column {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            for (s in def.status) {
                val part = if (s.part.uppercase().endsWith("BODY")) stringResource(R.string.object_part_body) else stringResource(R.string.object_part_spec)
                Pill(stringResource(if (s.valid) R.string.object_part_valid else R.string.object_part_invalid, part), color = if (s.valid) c.ok else c.danger)
            }
            Box(Modifier.weight(1f))
            if (page == ObjectPage.Summary) Hint(stringResource(R.string.object_type_read_only), Modifier.padding(end = 12.dp))
            else DlButton(stringResource(R.string.object_recompile), { actions.onReview("recompile") }, kind = ButtonKind.Text, icon = DlIcons.Refresh, enabled = def.read_only.value == null)
        }
        Divider()
    }
}

@Composable
private fun Content(
    v: ObjectView,
    page: ObjectPage,
    field: Code?,
    readOnly: Boolean,
    scroll: ScrollState,
    area: Dp,
    onFocus: (Boolean) -> Unit,
    actions: ObjectActions,
) {
    val d = v.draft ?: return
    val def = v.state.definition
    when (page) {
        ObjectPage.Properties -> {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                PropsForm(v, d, !readOnly, actions)
            }
            if (field != null) {
                val base = def?.props
                val changed = base != null && base::class == d.props::class && base.code(field) != d.props.code(field)
                val title = when {
                    field == Code.Query -> R.string.object_query
                    d.props is EventProps -> R.string.object_body_do
                    // A PostgreSQL trigger runs a trigger function: its body is the call.
                    v.postgres && d.props is TriggerProps -> R.string.object_executes
                    else -> R.string.object_body
                }
                CodeHeader(stringResource(title), changed)
                // Below a form the editor is not at the top of the scroll: it numbers every line.
                CodeEditor(v, actions, rememberScrollState(), readOnly, onFocus, Modifier)
            }
        }
        ObjectPage.Source, ObjectPage.Spec, ObjectPage.Body -> {
            if (field != null && v.postgres && !readOnly) Hint(stringResource(R.string.object_postgres_source_hint), Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp))
            if (field != null) CodeEditor(v, actions, scroll, readOnly, onFocus, Modifier.heightIn(min = area))
            else if (def == null) Hint(stringResource(R.string.object_source_new), Modifier.padding(16.dp))
            else SqlEditor(
                TextFieldValue(def.source), {}, v.settings.editorSize, v.settings.wrap, scroll, stringResource(R.string.object_source_of, def.`object`.name),
                Modifier.heightIn(min = area), readOnly = true, syntax = v.syntax,
            )
        }
        ObjectPage.Errors -> {
            val errors = def?.errors.orEmpty()
            if (errors.isEmpty()) Hint(stringResource(R.string.object_no_errors), Modifier.padding(16.dp)) else Errors(errors, actions)
        }
        ObjectPage.Summary -> Summary(def)
        ObjectPage.Data -> {}
    }
}

@Composable
private fun CodeHeader(title: String, changed: Boolean) {
    Column {
        Divider()
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = Dl.type.section, color = Dl.colors.tx)
            if (changed) ChangeDot(true, stringResource(R.string.field_changed))
        }
    }
}

@Composable
private fun CodeEditor(v: ObjectView, actions: ObjectActions, scroll: ScrollState, readOnly: Boolean, onFocus: (Boolean) -> Unit, modifier: Modifier) {
    SqlEditor(
        v.code(), actions.onCode, v.settings.editorSize, v.settings.wrap, scroll, stringResource(R.string.object_editor),
        modifier.onFocusChanged { onFocus(it.isFocused) }, readOnly = readOnly, syntax = v.syntax,
    )
}

/** Compile errors: each moves the caret to its line. */
@Composable
private fun Errors(errors: List<ObjectError>, actions: ObjectActions) {
    val c = Dl.colors
    for (e in errors) {
        ListRow(minHeight = 56.dp, onClick = { actions.onJump(e) }) {
            Icon(if (e.warning) DlIcons.Warning else DlIcons.ErrorCircle, null, Modifier.size(20.dp), tint = if (e.warning) c.warn else c.danger)
            Column(Modifier.weight(1f).padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(e.message, style = Dl.type.body, color = c.tx, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(errorPlace(e), style = Dl.type.monoSmall, color = c.tx3, maxLines = 1)
            }
        }
    }
}

/** "PLS-00201, line 42, column 43". */
@Composable
private fun errorPlace(e: ObjectError): String = buildList {
    if (e.code.isNotEmpty()) add(e.code)
    (e.body_line.value ?: e.line.value)?.let { add(stringResource(R.string.object_error_line, it)) }
    e.position.value?.let { add(stringResource(R.string.object_error_column, it)) }
}.joinToString(", ")

/** A type's Summary: its facts (attributes, methods, what the desktop reports). */
@Composable
private fun Summary(def: io.github.lamka02sk.deadlock.remote.ObjectDefinition?) {
    val c = Dl.colors
    val facts = def?.facts.orEmpty()
    if (facts.isEmpty()) return Hint(stringResource(R.string.object_no_facts), Modifier.padding(16.dp))
    SectionHeader(stringResource(R.string.object_facts))
    for (f in facts) ListRow(minHeight = 56.dp) {
        Text(f.getOrNull(0).orEmpty(), Modifier.weight(1f), style = Dl.type.mono.copy(fontWeight = FontWeight.Medium), color = c.tx, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(f.getOrNull(1).orEmpty(), style = Dl.type.monoSmall, color = c.tx3, maxLines = 1)
    }
}

// ---- the forms, one per kind of properties

/** A keyword Select over [values]; a value the list lacks is offered too, so it is never lost. */
@Composable
private fun Kw(
    label: String,
    values: List<String>,
    value: String?,
    onPick: (String) -> Unit,
    modifier: Modifier = Modifier,
    changed: Boolean = false,
    enabled: Boolean = true,
    mono: Boolean = false,
    show: (String) -> String = ::sqlWord,
) {
    val opts = if (value != null && value !in values) values + value else values
    Select(label, opts.map(show), opts.indexOf(value).coerceAtLeast(0), { onPick(opts[it]) }, modifier, enabled = enabled, mono = mono, changed = changed)
}

/** Text fields that change one property. */
@Composable
private fun Field(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    changed: Boolean = false,
    enabled: Boolean = true,
    mono: Boolean = true,
    placeholder: String = "",
    number: Boolean = false,
    small: Boolean = false,
) = DlTextField(
    value, onChange, label, modifier, placeholder = placeholder, mono = mono, enabled = enabled, changed = changed,
    keyboardType = if (number) KeyboardType.Number else KeyboardType.Text,
    textStyle = if (small) Dl.type.mono else if (mono) Dl.type.monoInput else Dl.type.input,
)

@Composable
private fun NameField(v: ObjectView, d: ObjectDraft, enabled: Boolean, actions: ObjectActions, modifier: Modifier = Modifier) {
    val loaded = v.state.definition?.`object`?.name
    // A PostgreSQL trigger's name without its ` on table`, which the table field sets.
    val trigger = v.postgres && d.`object`.kind == "trigger"
    Field(
        if (trigger) bareName("trigger", d.`object`.name) else d.`object`.name,
        if (trigger) ({ actions.onName(triggerNamed(d.`object`.name, it)) }) else actions.onName,
        stringResource(R.string.field_name), modifier, changed = loaded != null && loaded != d.`object`.name,
        enabled = enabled, placeholder = v.placeholder,
    )
}

@Composable
private fun SwitchLine(text: String, checked: Boolean, onChange: (Boolean) -> Unit, changed: Boolean, enabled: Boolean) {
    val c = Dl.colors
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = Dl.type.body, color = if (enabled) c.tx else c.tx3)
        if (changed) ChangeDot(true, stringResource(R.string.field_changed))
        Switch(
            checked, onChange, Modifier.padding(start = 6.dp).semantics { contentDescription = text }, enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White, checkedTrackColor = c.blue, checkedBorderColor = c.blue,
                uncheckedThumbColor = c.tx3, uncheckedTrackColor = c.hover, uncheckedBorderColor = c.line2,
            ),
        )
    }
}

@Composable
private fun PropsForm(v: ObjectView, d: ObjectDraft, enabled: Boolean, a: ObjectActions) {
    val base = v.state.definition?.props
    when (val p = d.props) {
        is ViewProps -> ViewForm(v, d, p, base as? ViewProps, enabled, a)
        is MatViewProps -> MatViewForm(v, d, p, base as? MatViewProps, enabled, a)
        is RoutineProps -> RoutineForm(v, d, p, base as? RoutineProps, enabled, a)
        is TriggerProps -> when {
            v.oracle -> OraTriggerForm(v, d, p, base as? TriggerProps, enabled, a)
            v.postgres -> PgTriggerForm(v, d, p, base as? TriggerProps, enabled, a)
            else -> TriggerForm(v, d, p, base as? TriggerProps, enabled, a)
        }
        is EventProps -> EventForm(v, d, p, base as? EventProps, enabled, a)
        is SequenceProps -> SequenceForm(v, d, p, base as? SequenceProps, enabled, a)
        is SynonymProps -> SynonymForm(v, d, p, base as? SynonymProps, enabled, a)
        is SourceProps -> {}
    }
}

/** `ViewForm`: MySQL's algorithm, check option, security and definer; Oracle's column list, check option and FORCE. */
@Composable
private fun ViewForm(v: ObjectView, d: ObjectDraft, p: ViewProps, b: ViewProps?, on: Boolean, a: ObjectActions) {
    fun ch(f: (ViewProps) -> Any) = b != null && f(b) != f(p)
    if (v.tab.fresh) NameField(v, d, on, a)
    if (v.postgres) {
        Field(p.columns, { a.onProps(p.copy(columns = it)) }, stringResource(R.string.object_view_columns), changed = ch { it.columns }, enabled = on, placeholder = stringResource(R.string.object_view_columns_none))
        Kw(stringResource(R.string.object_check_option), listOf("none", "cascaded", "local"), p.check, { a.onProps(p.copy(check = it)) }, changed = ch { it.check }, enabled = on, show = ::checkWord)
        Hint(stringResource(R.string.object_view_postgres_hint))
        return
    }
    if (v.oracle) {
        Field(p.columns, { a.onProps(p.copy(columns = it)) }, stringResource(R.string.object_view_columns), changed = ch { it.columns }, enabled = on, placeholder = stringResource(R.string.object_none))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Bottom) {
            Kw(stringResource(R.string.object_check_option), listOf("none", "cascaded", "read_only"), p.check, { a.onProps(p.copy(check = it)) }, Modifier.weight(1f), ch { it.check }, on, show = ::checkWord)
            CheckBox(stringResource(R.string.object_force), p.force, { a.onProps(p.copy(force = it)) }, Modifier.weight(1f).padding(bottom = 4.dp), enabled = on)
        }
        return
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Kw(stringResource(R.string.object_algorithm), listOf("undefined", "merge", "temptable"), p.algorithm, { a.onProps(p.copy(algorithm = it)) }, Modifier.weight(1f), ch { it.algorithm }, on)
        Kw(stringResource(R.string.object_check_option), listOf("none", "cascaded", "local"), p.check, { a.onProps(p.copy(check = it)) }, Modifier.weight(1f), ch { it.check }, on, show = ::checkWord)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Kw(stringResource(R.string.object_sql_security), listOf("definer", "invoker"), p.security, { a.onProps(p.copy(security = it)) }, Modifier.weight(1f), ch { it.security }, on)
        Field(p.definer, { a.onProps(p.copy(definer = it)) }, stringResource(R.string.object_definer), Modifier.weight(1f), ch { it.definer }, on)
    }
}

private fun checkWord(s: String) = if (s == "none") "none" else sqlWord(s)

/** `MatView`: refresh method and mode, start with, next, query rewrite; a new one's query. */
@Composable
private fun MatViewForm(v: ObjectView, d: ObjectDraft, p: MatViewProps, b: MatViewProps?, on: Boolean, a: ObjectActions) {
    fun ch(f: (MatViewProps) -> Any) = b != null && f(b) != f(p)
    if (v.tab.fresh) NameField(v, d, on, a)
    if (v.postgres) {
        // The query is edited below the form, like a view's.
        if (v.tab.fresh) CheckBox(stringResource(R.string.object_with_no_data), p.build_deferred, { a.onProps(p.copy(build_deferred = it)) }, enabled = on)
        Hint(stringResource(R.string.object_matview_postgres_hint))
        return
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Kw(stringResource(R.string.object_refresh_method), listOf("complete", "fast", "force", "never"), p.method, { a.onProps(p.copy(method = it)) }, Modifier.weight(1f), ch { it.method }, on)
        Kw(stringResource(R.string.object_refresh_mode), listOf("on_demand", "on_commit"), p.mode, { a.onProps(p.copy(mode = it)) }, Modifier.weight(1f), ch { it.mode }, on)
    }
    Field(p.start_with, { a.onProps(p.copy(start_with = it)) }, stringResource(R.string.object_start_with), changed = ch { it.start_with }, enabled = on)
    Field(p.next, { a.onProps(p.copy(next = it)) }, stringResource(R.string.object_next), changed = ch { it.next }, enabled = on)
    SwitchRow(stringResource(R.string.object_query_rewrite), p.query_rewrite, { a.onProps(p.copy(query_rewrite = it)) }, enabled = on)
    if (v.tab.fresh) DlTextField(p.query, { a.onProps(p.copy(query = it)) }, stringResource(R.string.object_query), mono = true, lines = 4, enabled = on)
}

/** `Routine` (procedure), `FnForm` (function), `OraFunction`: name, kind, the parameters, the characteristics. */
@Composable
private fun RoutineForm(v: ObjectView, d: ObjectDraft, p: RoutineProps, b: RoutineProps?, on: Boolean, a: ObjectActions) {
    fun ch(f: (RoutineProps) -> Any?) = b != null && f(b) != f(p)
    val function = d.`object`.kind == "function"
    val returns = @Composable { m: Modifier ->
        Field(p.returns, { a.onProps(p.copy(returns = it)) }, stringResource(R.string.object_returns), m, ch { it.returns }, on, placeholder = "DECIMAL(12,2)")
    }
    if (v.oracle) {
        if (v.tab.fresh) NameField(v, d, on, a)
        Params(p, b, on, v.oracle, a, top = !v.tab.fresh)
        Hint(stringResource(R.string.object_param_hint_oracle))
        SectionHeader(stringResource(if (function) R.string.object_returns_options else R.string.object_options), Modifier.bleed(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (function) returns(Modifier.weight(1f))
            Kw(stringResource(R.string.object_authid), listOf("definer", "invoker"), p.security, { a.onProps(p.copy(security = it)) }, Modifier.weight(1f), ch { it.security }, on, show = { if (it == "invoker") "CURRENT_USER" else sqlWord(it) })
            if (!function) Box(Modifier.weight(1f))
        }
        Checks {
            CheckBox(stringResource(R.string.object_deterministic), p.deterministic, { a.onProps(p.copy(deterministic = it)) }, enabled = on)
            if (function) {
                CheckBox(stringResource(R.string.object_result_cache), p.result_cache, { a.onProps(p.copy(result_cache = it)) }, enabled = on)
                CheckBox(stringResource(R.string.object_parallel), p.parallel_enable, { a.onProps(p.copy(parallel_enable = it)) }, enabled = on)
            }
        }
        return
    }
    val access = listOf("contains_sql", "no_sql", "reads_sql_data", "modifies_sql_data")
    // MySQL's default is CONTAINS SQL: a routine that names none shows it.
    val dataAccess = @Composable { m: Modifier ->
        Kw(stringResource(R.string.object_data_access), access, p.data_access.value ?: access[0], { a.onProps(p.copy(data_access = OrNull(it))) }, m, ch { it.data_access }, on)
    }
    val security = @Composable { m: Modifier ->
        Kw(stringResource(R.string.object_sql_security), listOf("definer", "invoker"), p.security, { a.onProps(p.copy(security = it)) }, m, ch { it.security }, on)
    }
    val comment = @Composable {
        Field(p.comment, { a.onProps(p.copy(comment = it)) }, stringResource(R.string.object_comment), changed = ch { it.comment }, enabled = on, mono = false, placeholder = stringResource(R.string.object_optional))
    }
    if (function) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            NameField(v, d, on, a, Modifier.weight(1f))
            returns(Modifier.weight(1f))
        }
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            NameField(v, d, on, a, Modifier.weight(1f))
            KindSelect(d, v.tab.fresh, on, a, Modifier.width(148.dp))
        }
        Field(p.definer, { a.onProps(p.copy(definer = it)) }, stringResource(R.string.object_definer), changed = ch { it.definer }, enabled = on)
        comment()
    }
    Params(p, b, on, v.oracle, a)
    SectionHeader(stringResource(R.string.object_characteristics), Modifier.bleed(16.dp))
    if (function) {
        dataAccess(Modifier)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Bottom) {
            security(Modifier.weight(1f))
            CheckBox(stringResource(R.string.object_deterministic), p.deterministic, { a.onProps(p.copy(deterministic = it)) }, Modifier.weight(1f).padding(bottom = 4.dp), enabled = on)
        }
        comment()
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            dataAccess(Modifier.weight(1f))
            security(Modifier.weight(1f))
        }
        CheckBox(stringResource(R.string.object_deterministic), p.deterministic, { a.onProps(p.copy(deterministic = it)) }, enabled = on)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Checks(content: @Composable () -> Unit) = FlowRow(horizontalArrangement = Arrangement.spacedBy(24.dp)) { content() }

/** A new routine's Kind: procedure or function; an existing one's kind is fixed, so it is text. */
@Composable
private fun KindSelect(d: ObjectDraft, fresh: Boolean, on: Boolean, a: ObjectActions, modifier: Modifier = Modifier) {
    if (fresh) return Kw(stringResource(R.string.object_kind), listOf("procedure", "function"), d.`object`.kind, a.onKind, modifier, enabled = on)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FieldLabel(stringResource(R.string.object_kind))
        Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
            Text(sqlWord(d.`object`.kind), style = Dl.type.input, color = Dl.colors.tx)
        }
    }
}

/** The parameter rows (`.r.c`) under their header, edge to edge inside the padded form. */
@Composable
private fun Params(p: RoutineProps, b: RoutineProps?, on: Boolean, oracle: Boolean, a: ObjectActions, top: Boolean = false) {
    val c = Dl.colors
    Column(Modifier.bleed(16.dp)) {
        if (!top) Divider()
        SectionHeader(stringResource(R.string.object_parameters)) {
            if (b != null && b.params != p.params) Box(Modifier.padding(end = 8.dp)) { ChangeDot(true, stringResource(R.string.field_changed)) }
            DlButton(stringResource(R.string.object_add_parameter), { a.onProps(p.copy(params = p.params + Param("in", "", "INT", "", false))); a.onParam(p.params.size) }, kind = ButtonKind.Text, icon = DlIcons.Plus, enabled = on)
        }
        if (p.params.isEmpty()) Hint(stringResource(R.string.object_no_parameters), Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp))
        p.params.forEachIndexed { i, q ->
            ListRow(minHeight = if (oracle) 56.dp else 52.dp, onClick = if (on) ({ a.onParam(i) }) else null) {
                Text("${i + 1}", Modifier.width(16.dp), style = Dl.type.monoSmall, color = c.tx3)
                Pill(paramMode(q.mode, oracle))
                Column(Modifier.weight(1f)) {
                    Text(q.name, style = Dl.type.mono, color = c.tx, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (q.default.isNotEmpty()) Hint(stringResource(R.string.object_param_default, q.default))
                }
                Text(q.data_type, style = Dl.type.monoSmall, color = c.tx3, maxLines = 1)
            }
        }
    }
}

/** IN, OUT, INOUT (Oracle: IN OUT). */
private fun paramMode(mode: String, oracle: Boolean) = if (mode == "in_out") (if (oracle) "IN OUT" else "INOUT") else sqlWord(mode)

/** The parameter sheet: mode, name, type, default (Oracle IN), NOCOPY (Oracle OUT); Remove and Done. */
@Composable
private fun ParamSheet(p: RoutineProps, i: Int, function: Boolean, oracle: Boolean, a: ObjectActions) {
    val q = p.params.getOrNull(i) ?: return
    fun set(n: Param) = a.onProps(p.copy(params = p.params.mapIndexed { j, x -> if (j == i) n else x }))
    BottomSheet(stringResource(R.string.object_parameter, i + 1), { a.onParam(null) }) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            // MySQL functions take IN parameters only.
            if (!(function && !oracle)) {
                val modes = listOf("in", "out", "in_out")
                io.github.lamka02sk.deadlock.ui.components.Segmented(
                    stringResource(R.string.object_param_mode), modes.map { paramMode(it, oracle) }, modes.indexOf(q.mode).coerceAtLeast(0), { set(q.copy(mode = modes[it])) },
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Field(q.name, { set(q.copy(name = it)) }, stringResource(R.string.field_name), Modifier.weight(1f))
                Field(q.data_type, { set(q.copy(data_type = it)) }, stringResource(R.string.column_type), Modifier.weight(1f))
            }
            if (oracle && q.mode == "in") Field(q.default, { set(q.copy(default = it)) }, stringResource(R.string.column_default), placeholder = stringResource(R.string.object_none))
            if (oracle && q.mode != "in") CheckBox("NOCOPY", q.nocopy, { set(q.copy(nocopy = it)) })
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                DlButton(stringResource(R.string.object_param_remove), { a.onParam(null); a.onProps(p.copy(params = p.params.filterIndexed { j, _ -> j != i })) }, kind = ButtonKind.DestructiveText)
                Box(Modifier.weight(1f))
                DlButton(stringResource(R.string.column_done), { a.onParam(null) })
            }
        }
    }
}

/** `Trigger` (MySQL): name, table and definer, timing and the one event, order, the body below. */
@Composable
private fun TriggerForm(v: ObjectView, d: ObjectDraft, p: TriggerProps, b: TriggerProps?, on: Boolean, a: ObjectActions) {
    fun ch(f: (TriggerProps) -> Any?) = b != null && f(b) != f(p)
    LaunchedEffect(Unit) { a.onTables() }
    NameField(v, d, on, a)
    val pick = stringResource(R.string.object_pick_table)
    val tables = v.state.tables.orEmpty().let { if (p.table.isEmpty() || p.table in it) it else listOf(p.table) + it }
    val table = @Composable { m: Modifier ->
        val opts = if (p.table.isEmpty()) listOf("") + tables else tables
        Kw(stringResource(R.string.object_table), opts, p.table, { a.onProps(p.copy(table = it)) }, m, ch { it.table }, on, mono = true, show = { it.ifEmpty { pick } })
    }
    if (v.tab.fresh) table(Modifier)
    else Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        table(Modifier.weight(1f))
        Field(p.definer, { a.onProps(p.copy(definer = it)) }, stringResource(R.string.object_definer), Modifier.weight(1f), ch { it.definer }, on)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Kw(stringResource(R.string.object_timing), listOf("before", "after"), p.timing, { a.onProps(p.copy(timing = it)) }, Modifier.weight(1f), ch { it.timing }, on)
        Kw(stringResource(R.string.object_event), listOf("insert", "update", "delete"), p.events.firstOrNull() ?: "insert", { a.onProps(p.copy(events = listOf(it))) }, Modifier.weight(1f), ch { it.events }, on)
    }
    if (!v.tab.fresh) {
        Order(v, p, b, on, a, Modifier)
        Hint(stringResource(R.string.object_trigger_mysql_hint))
    }
}

/** Order and the other trigger it follows or precedes (the siblings on the same table, timing and event). */
@Composable
private fun Order(v: ObjectView, p: TriggerProps, b: TriggerProps?, on: Boolean, a: ObjectActions, modifier: Modifier, oracle: Boolean = false) {
    val name = v.draft?.`object`?.name
    val others = v.state.definition?.siblings.orEmpty().filter { it != name }.let { s -> if (p.orderOther().isEmpty() || p.orderOther() in s) s else s + p.orderOther() }
    val kind = p.orderKind() ?: "none"
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Kw(
            stringResource(R.string.object_order), listOf("none", "follows", "precedes"), kind,
            { k -> a.onProps(p.copy(order = OrNull(if (k == "none") null else listOf(k, p.orderOther().ifEmpty { others.firstOrNull().orEmpty() })))) },
            if (oracle) Modifier.width(132.dp) else Modifier.weight(1f), b != null && b.order != p.order, on, show = { if (it == "none") "none" else sqlWord(it) },
        )
        Kw(
            stringResource(R.string.object_other_trigger), others, p.orderOther(), { o -> a.onProps(p.copy(order = OrNull(listOf(kind, o)))) },
            Modifier.weight(1f), enabled = on && kind != "none" && others.isNotEmpty(), mono = true, show = { it },
        )
    }
}

/** `OraTrigger`: kind and timing, the table, events, UPDATE OF columns, WHEN, order, row level, enabled. */
@Composable
private fun OraTriggerForm(v: ObjectView, d: ObjectDraft, p: TriggerProps, b: TriggerProps?, on: Boolean, a: ObjectActions) {
    fun ch(f: (TriggerProps) -> Any?) = b != null && f(b) != f(p)
    LaunchedEffect(Unit) { a.onTables() }
    if (v.tab.fresh) NameField(v, d, on, a)
    val insteadOf = p.timing == "instead_of"
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Select(
            stringResource(R.string.object_kind), listOf(stringResource(R.string.object_trigger_dml), "INSTEAD OF"), if (insteadOf) 1 else 0,
            { a.onProps(p.copy(timing = if (it == 1) "instead_of" else "before")) }, Modifier.weight(1f), enabled = on,
        )
        Kw(stringResource(R.string.object_timing), listOf("before", "after"), p.timing.takeIf { !insteadOf } ?: "before", { a.onProps(p.copy(timing = it)) }, Modifier.weight(1f), ch { it.timing }, on && !insteadOf)
    }
    val tables = v.state.tables.orEmpty().let { if (p.table.isEmpty() || p.table in it) it else listOf(p.table) + it }
    val pick = stringResource(R.string.object_pick_table)
    Kw(stringResource(R.string.object_on_table), if (p.table.isEmpty()) listOf("") + tables else tables, p.table, { a.onProps(p.copy(table = it)) }, changed = ch { it.table }, enabled = on, mono = true, show = { it.ifEmpty { pick } })
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FieldLabel(stringResource(R.string.object_events), ch { it.events })
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            for (e in listOf("insert", "update", "delete")) CheckBox(sqlWord(e), e in p.events, { on2 -> a.onProps(p.copy(events = if (on2) p.events + e else p.events - e)) }, enabled = on)
        }
    }
    Field(p.update_columns.joinToString(", "), { t -> a.onProps(p.copy(update_columns = t.split(',').map { it.trim() }.filter { it.isNotEmpty() })) }, stringResource(R.string.object_update_of), changed = ch { it.update_columns }, enabled = on && "update" in p.events)
    Field(p.`when`, { a.onProps(p.copy(`when` = it)) }, stringResource(R.string.object_when), changed = ch { it.`when` }, enabled = on && p.for_each_row)
    Order(v, p, b, on, a, Modifier, oracle = true)
    Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        CheckBox(stringResource(R.string.object_for_each_row), p.for_each_row, { a.onProps(p.copy(for_each_row = it)) }, enabled = on)
        Box(Modifier.weight(1f))
        SwitchLine(stringResource(R.string.object_enabled), p.enabled, { a.onProps(p.copy(enabled = it)) }, ch { it.enabled }, on)
    }
}

/**
 * A PostgreSQL trigger (the desktop's form): name, table and timing, the events, UPDATE OF columns, WHEN, row level
 * and enabled; the trigger function call below. No order: PostgreSQL fires them by name.
 */
@Composable
private fun PgTriggerForm(v: ObjectView, d: ObjectDraft, p: TriggerProps, b: TriggerProps?, on: Boolean, a: ObjectActions) {
    fun ch(f: (TriggerProps) -> Any?) = b != null && f(b) != f(p)
    LaunchedEffect(Unit) { a.onTables() }
    NameField(v, d, on, a)
    val tables = v.state.tables.orEmpty().let { if (p.table.isEmpty() || p.table in it) it else listOf(p.table) + it }
    val pick = stringResource(R.string.object_pick_table)
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Kw(
            stringResource(R.string.object_on_table), if (p.table.isEmpty()) listOf("") + tables else tables, p.table, { a.onProps(p.copy(table = it)) },
            Modifier.weight(1f), ch { it.table }, on, mono = true, show = { it.ifEmpty { pick } },
        )
        Kw(stringResource(R.string.object_timing), listOf("before", "after", "instead_of"), p.timing, { a.onProps(p.copy(timing = it)) }, Modifier.weight(1f), ch { it.timing }, on)
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FieldLabel(stringResource(R.string.object_events), ch { it.events })
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            for (e in listOf("insert", "update", "delete")) CheckBox(sqlWord(e), e in p.events, { on2 -> a.onProps(p.copy(events = if (on2) p.events + e else p.events - e)) }, enabled = on)
        }
    }
    Field(
        p.update_columns.joinToString(", "), { t -> a.onProps(p.copy(update_columns = t.split(',').map { it.trim() }.filter { it.isNotEmpty() })) },
        stringResource(R.string.object_update_of), changed = ch { it.update_columns }, enabled = on && "update" in p.events, placeholder = stringResource(R.string.object_any_column),
    )
    Field(p.`when`, { a.onProps(p.copy(`when` = it)) }, stringResource(R.string.object_when), changed = ch { it.`when` }, enabled = on, placeholder = stringResource(R.string.object_always))
    Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        CheckBox(stringResource(R.string.object_for_each_row), p.for_each_row, { a.onProps(p.copy(for_each_row = it)) }, enabled = on)
        Box(Modifier.weight(1f))
        SwitchLine(stringResource(R.string.object_enabled), p.enabled, { a.onProps(p.copy(enabled = it)) }, ch { it.enabled }, on)
    }
    Hint(stringResource(R.string.object_trigger_postgres_hint))
}

/** `EventForm`: when it runs (every … or at …), starts and ends, completion, status, comment; the DO body below. */
@Composable
private fun EventForm(v: ObjectView, d: ObjectDraft, p: EventProps, b: EventProps?, on: Boolean, a: ObjectActions) {
    fun ch(f: (EventProps) -> Any?) = b != null && f(b) != f(p)
    if (v.tab.fresh) NameField(v, d, on, a)
    val every = p.schedule.every
    Select(
        stringResource(R.string.object_runs), listOf(stringResource(R.string.object_runs_every), stringResource(R.string.object_runs_at)), if (every != null) 0 else 1,
        { i ->
            val s = p.schedule
            a.onProps(p.copy(schedule = if (i == 0) s.takeIf { it.every != null } ?: Schedule(every = Every("1", "day", s.at.orEmpty(), "")) else Schedule(at = s.every?.starts.orEmpty())))
        },
        enabled = on, changed = b != null && (b.schedule.every == null) != (every == null),
    )
    val bEvery = b?.schedule?.every
    if (every != null) {
        fun set(e: Every) = a.onProps(p.copy(schedule = Schedule(every = e)))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Field(every.value, { set(every.copy(value = it)) }, stringResource(R.string.object_every), Modifier.width(104.dp), bEvery != null && bEvery.value != every.value, on, number = true)
            Kw(
                stringResource(R.string.object_unit),
                listOf("minute", "hour", "day", "week", "month", "quarter", "year", "second", "year_month", "day_hour", "day_minute", "day_second", "hour_minute", "hour_second", "minute_second"),
                every.unit, { set(every.copy(unit = it)) }, Modifier.weight(1f), bEvery != null && bEvery.unit != every.unit, on, show = { it.uppercase() },
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Field(every.starts, { set(every.copy(starts = it)) }, stringResource(R.string.object_starts), Modifier.weight(1f), bEvery != null && bEvery.starts != every.starts, on, placeholder = stringResource(R.string.object_now), small = true)
                Field(every.ends, { set(every.copy(ends = it)) }, stringResource(R.string.object_ends), Modifier.weight(1f), bEvery != null && bEvery.ends != every.ends, on, placeholder = stringResource(R.string.object_no_end), small = true)
            }
            Hint(stringResource(R.string.object_time_zone))
        }
    } else Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Field(p.schedule.at.orEmpty(), { a.onProps(p.copy(schedule = Schedule(at = it))) }, stringResource(R.string.object_at), changed = ch { it.schedule.at }, enabled = on, placeholder = "2026-11-25 02:00:00")
        Hint(stringResource(R.string.object_time_zone))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Select(
            stringResource(R.string.object_on_completion), listOf("PRESERVE", "NOT PRESERVE"), if (p.preserve) 0 else 1, { a.onProps(p.copy(preserve = it == 0)) },
            Modifier.weight(1f), enabled = on, changed = ch { it.preserve },
        )
        Kw(stringResource(R.string.object_status), listOf("enable", "disable", "disable_on_replica"), p.status, { a.onProps(p.copy(status = it)) }, Modifier.weight(1f), ch { it.status }, on)
    }
    Field(p.comment, { a.onProps(p.copy(comment = it)) }, stringResource(R.string.object_comment), changed = ch { it.comment }, enabled = on, mono = false, placeholder = stringResource(R.string.object_optional))
}

/** `SequenceForm` (MariaDB) and `OraSequence`: the numbers, restart, the read-only current value, cycle (Oracle: order, no cache). */
@Composable
private fun SequenceForm(v: ObjectView, d: ObjectDraft, p: SequenceProps, b: SequenceProps?, on: Boolean, a: ObjectActions) {
    fun ch(f: (SequenceProps) -> Any) = b != null && f(b) != f(p)
    val keep = stringResource(R.string.object_keep)
    @Composable
    fun num(value: String, set: (String) -> Unit, label: Int, m: Modifier, changed: Boolean, placeholder: String = "", small: Boolean = false, enabled: Boolean = on) =
        Field(value, set, stringResource(label), m, changed, enabled, placeholder = placeholder, number = true, small = small)
    if (v.tab.fresh) NameField(v, d, on, a)
    @Composable
    fun current(label: Int, hint: Int) = Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        num(p.current, {}, label, Modifier, false, enabled = false)
        Hint(stringResource(hint))
    }
    if (v.oracle) {
        if (v.tab.fresh) num(p.start, { a.onProps(p.copy(start = it)) }, R.string.object_start, Modifier, false)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            num(p.increment, { a.onProps(p.copy(increment = it)) }, R.string.object_increment_by, Modifier.weight(1f), ch { it.increment })
            num(p.cache, { a.onProps(p.copy(cache = it)) }, R.string.object_cache, Modifier.weight(1f), ch { it.cache })
        }
        num(p.max, { a.onProps(p.copy(max = it)) }, R.string.object_max, Modifier, ch { it.max }, small = true)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            num(p.min, { a.onProps(p.copy(min = it)) }, R.string.object_min, Modifier.weight(1f), ch { it.min })
            num(p.restart_with, { a.onProps(p.copy(restart_with = it)) }, R.string.object_restart_18c, Modifier.weight(1f), ch { it.restart_with }, keep)
        }
        if (!v.tab.fresh) current(R.string.object_last_number, R.string.object_last_number_hint)
        val noCache = p.cache.isEmpty() || p.cache == "0"
        Checks {
            CheckBox(stringResource(R.string.object_cycle), p.cycle, { a.onProps(p.copy(cycle = it)) }, enabled = on)
            CheckBox(stringResource(R.string.object_order_seq), p.order, { a.onProps(p.copy(order = it)) }, enabled = on)
            CheckBox(stringResource(R.string.object_no_cache), noCache, { a.onProps(p.copy(cache = if (it) "" else b?.cache?.takeIf { c -> c.isNotEmpty() && c != "0" } ?: "20")) }, enabled = on)
        }
        return
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        num(p.start, { a.onProps(p.copy(start = it)) }, R.string.object_start, Modifier.weight(1f), ch { it.start })
        num(p.increment, { a.onProps(p.copy(increment = it)) }, R.string.object_increment, Modifier.weight(1f), ch { it.increment })
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        num(p.min, { a.onProps(p.copy(min = it)) }, R.string.object_min, Modifier.weight(1f), ch { it.min })
        num(p.max, { a.onProps(p.copy(max = it)) }, R.string.object_max, Modifier.weight(1f), ch { it.max }, small = true)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        num(p.cache, { a.onProps(p.copy(cache = it)) }, R.string.object_cache, Modifier.weight(1f), ch { it.cache })
        num(p.restart_with, { a.onProps(p.copy(restart_with = it)) }, R.string.object_restart, Modifier.weight(1f), ch { it.restart_with }, keep)
    }
    if (!v.tab.fresh) {
        if (v.postgres) current(R.string.object_last_value, R.string.object_last_value_hint)
        else current(R.string.object_next_uncached, R.string.object_next_uncached_hint)
    }
    CheckBox(stringResource(R.string.object_cycle), p.cycle, { a.onProps(p.copy(cycle = it)) }, enabled = on)
}

/** `Synonym`: visibility, the target's schema and name, the DB link, and what it resolves to. */
@Composable
private fun SynonymForm(v: ObjectView, d: ObjectDraft, p: SynonymProps, b: SynonymProps?, on: Boolean, a: ObjectActions) {
    val c = Dl.colors
    fun ch(f: (SynonymProps) -> Any) = b != null && f(b) != f(p)
    if (v.tab.fresh) NameField(v, d, on, a)
    Select(
        stringResource(R.string.object_visibility), listOf(stringResource(R.string.object_private), stringResource(R.string.object_public)), if (p.public) 1 else 0,
        { a.onProps(p.copy(public = it == 1)) }, enabled = on, changed = ch { it.public },
    )
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Field(p.target_schema, { a.onProps(p.copy(target_schema = it)) }, stringResource(R.string.object_target_schema), Modifier.weight(1f), ch { it.target_schema }, on)
        Field(p.target, { a.onProps(p.copy(target = it)) }, stringResource(R.string.object_target), Modifier.weight(1f), ch { it.target }, on)
    }
    Field(p.db_link, { a.onProps(p.copy(db_link = it)) }, stringResource(R.string.object_db_link), changed = ch { it.db_link }, enabled = on, placeholder = stringResource(R.string.object_none))
    v.state.definition?.facts?.firstOrNull { it.getOrNull(0)?.lowercase()?.startsWith("resolves") == true }?.let { f ->
        Column(Modifier.bleed(16.dp)) {
            Divider()
            Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(DlIcons.Table, null, Modifier.size(20.dp), tint = c.tx3)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Hint(f[0])
                    Text(f.getOrNull(1).orEmpty(), style = Dl.type.mono, color = c.tx, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Divider()
        }
    }
}

// ---- the dock, its sheet and the confirm

/** One statement and no warning: the SQL shows in the dock; more (`Trigger`'s five) are behind Review. */
private fun inline(p: ObjectPlan) = p.statements <= 1 && p.warning == null

/** "5 statements. 1 change: Body." */
@Composable
private fun summary(p: ObjectPlan): String {
    val count = if (p.statements > 1) pluralStringResource(R.plurals.object_statements, p.statements, p.statements) + ". " else ""
    return count + p.hints.joinToString(" ") { it.trimEnd('.') + "." }
}

/** `.dock`: Statements to run, the verb (or Not atomic), the SQL or Review; the summary, Revert and Apply (Discard and Create for a new one). */
@Composable
private fun ObjectDock(v: ObjectView, readOnly: Boolean, a: ObjectActions) {
    val c = Dl.colors
    val plan = v.plan
    val p = v.planned?.takeIf { v.wanted?.kind == "save" }
    val nothing = v.wanted == null || (p == null && plan.statements?.isEmpty() == true)
    val finish = plan.invalid?.takeIf { it.startsWith("To finish") }
    Dock(stringResource(R.string.change_statements)) {
        Row(Modifier.heightIn(min = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.change_statements), style = Dl.type.section, color = c.tx)
            if (p != null && plan.invalid == null) {
                if (p.warning != null) Pill(stringResource(R.string.object_not_atomic), prod = true) else Pill(p.verb)
            }
            Box(Modifier.weight(1f))
            if (p != null && plan.invalid == null && !inline(p)) Row(
                Modifier.offset(x = 10.dp).heightIn(min = 40.dp).clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button) { a.onStatements(true) }.padding(horizontal = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.changes_review), style = Dl.type.button, color = c.link)
                Icon(DlIcons.ChevronUp, null, Modifier.size(16.dp), tint = c.link)
            }
        }
        if (p != null && plan.invalid == null && inline(p)) {
            val sql = p.preview.trimEnd()
            CodeBox(remember(sql, c, v.syntax) { sqlColours(sql, c, v.syntax) }, stringResource(R.string.change_statements), maxHeight = 162.dp)
        }
        plan.failed?.let { Band(it, kind = BandKind.Danger) }
        plan.invalid?.takeIf { finish == null }?.let { ErrorLine(it) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            val hint = when {
                finish != null -> finish
                plan.loading && p == null -> ""
                nothing -> stringResource(R.string.object_no_changes)
                p != null && plan.invalid == null -> summary(p)
                else -> ""
            }
            Hint(hint, Modifier.weight(1f))
            if (v.tab.fresh || v.state.vanished) {
                // A new object, or one an apply left gone (`missing`): its draft creates it, without `old`.
                DlButton(stringResource(R.string.new_table_discard_button), a.onCloseTab, kind = ButtonKind.Outlined)
                DlButton(
                    stringResource(if (v.tab.fresh) R.string.new_table_create else R.string.object_create_again), a.onApply,
                    enabled = plan.ready && !nothing && v.wanted.kind == "save" && !LocalReconnecting.current, busy = plan.applying,
                )
            } else {
                DlButton(stringResource(R.string.object_revert), a.onRevert, kind = ButtonKind.Outlined, enabled = !readOnly && unapplied(v.state.definition, v.draft))
                DlButton(stringResource(R.string.change_apply), a.onApply, enabled = !readOnly && plan.ready && !nothing && v.wanted.kind == "save" && !LocalReconnecting.current, busy = plan.applying)
            }
        }
    }
}

/** `TriggerStatements`: every statement, what is non-atomic about it, Drop…, Revert and Apply. */
@Composable
private fun StatementsSheet(v: ObjectView, p: ObjectPlan, readOnly: Boolean, a: ObjectActions) {
    val c = Dl.colors
    BottomSheet(stringResource(R.string.change_statements), { a.onStatements(false) }, trailing = { if (p.warning != null) Pill(stringResource(R.string.object_not_atomic), prod = true) }) {
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // The changed fields are in the dock already; the rest (restore steps, notices) and the warning say what runs how.
            val rest = if (p.plan.changes.isNotEmpty()) p.hints.drop(1) else p.hints
            val lead = (listOf(pluralStringResource(R.plurals.object_statements, p.statements, p.statements)) + rest).joinToString(", ") { it.trimEnd('.') } + "."
            Text(listOfNotNull(lead, p.warning).joinToString(" "), style = Dl.type.body, color = c.tx2)
            val sql = p.preview.trimEnd()
            CodeBox(remember(sql, c, v.syntax) { sqlColours(sql, c, v.syntax) }, stringResource(R.string.change_statements), maxHeight = 470.dp)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                val exists = !v.tab.fresh && !v.state.vanished
                if (exists && !readOnly) DlButton(stringResource(R.string.object_drop_dots), { a.onStatements(false); a.onAsk("drop") }, Modifier.offset(x = (-14).dp), kind = ButtonKind.DestructiveText)
                Box(Modifier.weight(1f))
                if (exists) DlButton(stringResource(R.string.object_revert), { a.onStatements(false); a.onRevert() }, kind = ButtonKind.Outlined)
                DlButton(pluralStringResource(R.plurals.object_apply_n, p.statements, p.statements), a.onApply, enabled = v.plan.ready && !readOnly, busy = v.plan.applying)
            }
        }
    }
}

/** `TriggerConfirm` for Apply (the warning and the steps); Recompile and Revert to last valid show their SQL. */
@Composable
private fun ObjectConfirm(v: ObjectView, w: ObjectChange, a: ObjectActions) {
    val c = Dl.colors
    val name = v.draft?.`object`?.name ?: v.tab.name
    val production = v.tab.environment == "production"
    val p = v.planned?.takeIf { v.wanted == w }
    if (w.kind != "save") {
        val title = stringResource(if (w.kind == "recompile") R.string.object_recompile_title else R.string.object_revert_valid_title, name)
        val action = stringResource(if (w.kind == "recompile") R.string.object_recompile else R.string.object_revert_valid)
        return ChangeConfirm(title, production, v.plan, action, false, a.onDismiss, a.onConfirm)
    }
    val title = stringResource(if (v.tab.fresh || v.state.vanished) R.string.object_create_title else R.string.object_replace_title, name, connectionName(v.tab.connection))
    val n = p?.statements ?: 1
    ChangeConfirm(
        title, production, v.plan.copy(hints = listOfNotNull(p?.warning) + p?.plan?.notices.orEmpty()),
        pluralStringResource(R.plurals.object_apply_n, n, n), false, a.onDismiss, a.onConfirm,
        body = {
        Column {
            p?.plan?.steps?.forEachIndexed { i, s ->
                Column {
                    Divider()
                    Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("${i + 1}", style = Dl.type.mono, color = c.tx3)
                        Text(s.description.ifEmpty { sqlWord(s.kind) }, Modifier.weight(1f), style = Dl.type.band, color = c.tx)
                        Text(pluralStringResource(R.plurals.object_statements, s.statements.size, s.statements.size), style = Dl.type.monoSmall, color = c.tx3)
                    }
                }
            }
            Divider()
        }
        },
    )
}

/** The kebab's sheet: rename, drop, recompile and revert to last valid (Oracle), copy, open the source in a console. */
@Composable
private fun MoreSheet(v: ObjectView, kind: String, readOnly: Boolean, onDismiss: () -> Unit, a: ObjectActions) {
    val def = v.state.definition
    val name = v.draft?.`object`?.name ?: v.tab.name
    BottomSheet(name, onDismiss, icon = objectIcon(kind), titleStyle = Dl.type.sheetMono) {
        fun go(f: () -> Unit) = { onDismiss(); f() }
        if (def != null) {
            SheetRow(DlIcons.Copy, stringResource(R.string.browser_copy_name), go { a.onCopy(def.`object`.name) })
            SheetRow(DlIcons.Copy, stringResource(if (v.oracle) R.string.object_copy_source else R.string.browser_copy_create), go { a.onCopy(def.source) })
            SheetRow(DlIcons.Console, stringResource(R.string.object_open_console), go { a.onConsole(def.source) })
            if (v.oracle && !readOnly) {
                SheetSeparator()
                SheetRow(DlIcons.Refresh, stringResource(R.string.object_recompile), go { a.onReview("recompile") })
                SheetRow(DlIcons.Undo, stringResource(R.string.object_revert_valid), go { a.onReview("revert") })
            }
            // A read-only object (no body for its definer) has no Rename or Drop on the phone.
            if (!readOnly) {
                SheetSeparator()
                if (v.canRename) SheetRow(DlIcons.Pencil, stringResource(R.string.browser_rename), go { a.onAsk("rename") })
                SheetRow(DlIcons.Trash, stringResource(R.string.object_drop_kind, kindWords(kind)), go { a.onAsk("drop") }, danger = true)
            }
        } else {
            if (v.state.vanished && v.plan.ready) SheetRow(DlIcons.Plus, stringResource(R.string.object_create_again), go(a.onApply))
            SheetRow(DlIcons.Close, stringResource(R.string.new_table_discard_button), go(a.onCloseTab))
        }
    }
}

/** After Apply: where the object ended up and each step, a failed one with its error (a tap goes to its line). */
@Composable
fun OutcomeSheet(o: ApplyOutcome, actions: ObjectActions) {
    val c = Dl.colors
    BottomSheet(stringResource(R.string.object_outcome_title), actions.onCloseOutcome) {
        Column(Modifier.heightIn(max = 640.dp).verticalScroll(rememberScrollState())) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when (o.state.kind) {
                    "changed" -> Band(stringResource(R.string.object_state_changed), kind = BandKind.Done, icon = DlIcons.Check)
                    "invalid" -> Band(stringResource(R.string.object_state_invalid))
                    "unchanged" -> Band(stringResource(R.string.object_state_unchanged), kind = BandKind.Danger)
                    "partial" -> Band(stringResource(R.string.object_state_partial), kind = BandKind.Danger)
                    "restored" -> Band(stringResource(R.string.object_state_restored))
                    "missing" -> Missing(o, actions)
                }
                for (n in o.notices) Hint(n)
            }
            for (s in o.steps) {
                val (icon, tint) = when (s.status) {
                    "done" -> DlIcons.Check to c.ok
                    "failed" -> DlIcons.ErrorCircle to c.danger
                    "skipped" -> DlIcons.Skip to c.warn
                    else -> DlIcons.Skip to c.tx3
                }
                val e = s.error.value
                ListRow(minHeight = 56.dp, onClick = e?.takeIf { it.body_line.value != null || it.line.value != null }?.let { { actions.onJump(it) } }) {
                    Icon(icon, null, Modifier.size(20.dp), tint = tint)
                    Column(Modifier.weight(1f).padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(s.description.ifEmpty { sqlWord(s.kind) }, style = Dl.type.body, color = if (s.status == "not_run") c.tx3 else c.tx)
                        e?.let {
                            Text(it.message, style = Dl.type.band, color = c.danger)
                            Text(errorPlace(it), style = Dl.type.monoSmall, color = c.tx3)
                        }
                    }
                    Text(stepStatus(s.status, s.elapsed.secs * 1000 + s.elapsed.nanos / 1_000_000), style = Dl.type.monoSmall, color = c.tx3)
                }
            }
            if (o.state.kind == "invalid" && o.errors.isNotEmpty()) {
                SectionHeader(stringResource(R.string.object_errors))
                Errors(o.errors, actions)
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.End) {
                DlButton(stringResource(R.string.object_close), actions.onCloseOutcome)
            }
        }
    }
}

/** The object is gone after an apply: the band and, when this apply made it, the backup of the original to copy. */
@Composable
private fun Missing(o: ApplyOutcome?, actions: ObjectActions) {
    val c = Dl.colors
    Band(stringResource(R.string.object_state_missing), kind = BandKind.Danger)
    if (o == null) return
    val backup = o.state.backup.orEmpty()
    CodeBox(remember(backup, c) { sqlColours(backup.trimEnd(), c) }, stringResource(R.string.object_backup), maxHeight = 160.dp)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Hint(o.state.path?.value?.let { stringResource(R.string.object_backup_path, it) } ?: stringResource(R.string.object_backup_none), Modifier.weight(1f))
        DlButton(stringResource(R.string.structure_copy), { actions.onCopy(backup) }, kind = ButtonKind.Text, icon = DlIcons.Copy)
    }
}

@Composable
private fun stepStatus(status: String, ms: Long) = when (status) {
    "done", "failed" -> stringResource(R.string.object_step_ms, ms)
    "skipped" -> stringResource(R.string.object_step_skipped)
    else -> stringResource(R.string.object_step_not_run)
}

/** Drop or Rename of an object (`BrowserDrop`, `BrowserRename` for its kind): the dialog is the review. */
@Composable
fun ObjectAskDialog(ask: ObjectAsk, production: Boolean, plan: Plan, onRename: (String) -> Unit, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val k = kindWords(ask.ref.kind)
    if (ask.kind == "rename") ChangeConfirm(
        stringResource(R.string.object_rename_title, k, ask.ref.name), production, plan, stringResource(R.string.rename), false, onDismiss, onConfirm,
        lead = false, enabled = ask.to.isNotBlank() && ask.to.trim() != ask.ref.name && ask.to.trim() != bareName(ask.ref.kind, ask.ref.name),
    ) {
        DlTextField(ask.to, onRename, stringResource(R.string.rename_new_name), mono = true)
    } else ChangeConfirm(stringResource(R.string.object_drop_title, k, ask.ref.name), production, plan, stringResource(R.string.object_drop, k), true, onDismiss, onConfirm)
}
