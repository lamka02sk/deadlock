package io.github.lamka02sk.deadlock.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import io.github.lamka02sk.deadlock.R
import io.github.lamka02sk.deadlock.app.ConnSearch
import io.github.lamka02sk.deadlock.app.SEARCH_MIN
import io.github.lamka02sk.deadlock.app.SearchState
import io.github.lamka02sk.deadlock.app.groupHits
import io.github.lamka02sk.deadlock.app.hitKind
import io.github.lamka02sk.deadlock.remote.ObjectRef
import io.github.lamka02sk.deadlock.app.joinNames
import io.github.lamka02sk.deadlock.remote.Connection
import io.github.lamka02sk.deadlock.ui.components.Divider
import io.github.lamka02sk.deadlock.ui.components.DlIconButton
import io.github.lamka02sk.deadlock.ui.components.DlIcons
import io.github.lamka02sk.deadlock.ui.components.Hint
import io.github.lamka02sk.deadlock.ui.components.LocalReconnecting
import io.github.lamka02sk.deadlock.ui.components.Page
import io.github.lamka02sk.deadlock.ui.components.ReconnectingBand
import io.github.lamka02sk.deadlock.ui.components.Spinner
import io.github.lamka02sk.deadlock.ui.components.StatusDot
import io.github.lamka02sk.deadlock.ui.components.TreeRow
import io.github.lamka02sk.deadlock.ui.components.statusBarSpace
import io.github.lamka02sk.deadlock.ui.theme.Dl

/**
 * `ConnectionsSearch`: names across the connected databases of [connections] (or the scoped one), grouped
 * connection → schema → group → object. [versions] is each connected connection's server version.
 */
@Composable
fun SearchScreen(
    state: SearchState,
    connections: List<Connection>,
    versions: Map<String, String>,
    onText: (String) -> Unit,
    onClose: () -> Unit,
    onOpen: (connection: String, schema: String, table: String) -> Unit,
    onOpenObject: (connection: String, ObjectRef) -> Unit = { _, _ -> },
) {
    val c = Dl.colors
    val text = state.text.trim()
    val inScope = connections.filter { state.scope == null || it.id == state.scope }
    val off = inScope.filter { it.id !in versions }.map { it.name }
    val done = state.results.values.filterIsInstance<ConnSearch.Done>()
    val found = done.sumOf { it.hits.size }
    val searching = state.results.values.any { it == ConnSearch.Running }
    Page {
        SearchBar(state.text, onText, onClose)
        LazyColumn(Modifier.weight(1f)) {
            item {
                Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Hint(
                        when {
                            text.length < SEARCH_MIN -> stringResource(R.string.search_short)
                            found == 0 && !searching -> stringResource(R.string.search_nothing)
                            done.any { it.capped } -> stringResource(R.string.search_found_capped, found)
                            else -> stringResource(R.string.search_found, found)
                        },
                        Modifier.weight(1f),
                    )
                    if (searching) Spinner(size = 12.dp)
                }
            }
            var first = true
            for (conn in inScope) {
                val result = state.results[conn.id] ?: continue
                results(conn, versions[conn.id].orEmpty(), result, text, first, onOpen, onOpenObject)
                first = false
            }
            item {
                Column {
                    Divider()
                    Hint(
                        if (off.isEmpty()) stringResource(R.string.search_hint)
                        else stringResource(if (off.size == 1) R.string.search_hint_off_one else R.string.search_hint_off_many, joinNames(off)),
                        Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
            }
        }
    }
}

/** The search field in place of the app bar: close, the text, clear. */
@Composable
internal fun SearchBar(text: String, onText: (String) -> Unit, onClose: () -> Unit, label: String = stringResource(R.string.connections_search)) {
    val c = Dl.colors
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    Column {
        Row(
            Modifier.fillMaxWidth().background(c.panel).statusBarSpace().heightIn(min = 64.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DlIconButton(DlIcons.Back, stringResource(R.string.search_close), onClose)
            BasicTextField(
                text, onText,
                Modifier.weight(1f).padding(horizontal = 4.dp).focusRequester(focus).semantics { contentDescription = label },
                singleLine = true,
                textStyle = Dl.type.searchInput.copy(color = c.tx),
                cursorBrush = SolidColor(c.blue),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
            )
            DlIconButton(DlIcons.Close, stringResource(R.string.search_clear), { onText("") })
        }
        Divider()
        if (LocalReconnecting.current) ReconnectingBand(stringResource(R.string.reconnecting))
    }
}

private fun LazyListScope.results(
    conn: Connection,
    version: String,
    result: ConnSearch,
    match: String,
    first: Boolean,
    onOpen: (String, String, String) -> Unit,
    onOpenObject: (String, ObjectRef) -> Unit,
) {
    val hits = (result as? ConnSearch.Done)?.hits.orEmpty()
    item(key = conn.id) {
        val c = Dl.colors
        Column {
            if (!first) Divider()
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 16.dp, end = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusDot(true)
                val dim = result is ConnSearch.Done && hits.isEmpty()
                Text(conn.name, Modifier.weight(1f), style = if (dim) Dl.type.body else Dl.type.button, color = if (dim) c.tx2 else c.tx, maxLines = 1)
                when (result) {
                    ConnSearch.Running -> Spinner()
                    is ConnSearch.Failed -> Text(result.message, style = Dl.type.monoSmall, color = c.danger, maxLines = 2)
                    is ConnSearch.Done -> Text(
                        if (hits.isEmpty()) stringResource(R.string.search_no_matches) else version,
                        style = Dl.type.monoSmall, color = c.tx3, maxLines = 1,
                    )
                }
            }
        }
    }
    for (s in groupHits(hits)) {
        item(key = "${conn.id}/${s.schema}") { TreeRow(s.schema, 36.dp, icon = DlIcons.Folder) }
        for (g in s.groups) {
            item(key = "${conn.id}/${s.schema}/${g.label}") { TreeRow(g.label, 56.dp, label = g.objects.size.toString()) }
            for (o in g.objects) {
                val kind = hitKind(o.kind)
                item(key = "${conn.id}/${s.schema}/${o.kind}/${o.name}") {
                    TreeRow(
                        o.name, 76.dp, icon = kindIcon(o.kind), match = if (o.matched) match else "",
                        onClick = when {
                            o.kind == "table" || o.kind == "foreign table" -> ({ onOpen(conn.id, s.schema, o.name) })
                            kind != null -> ({ onOpenObject(conn.id, ObjectRef(s.schema, o.name, kind)) })
                            else -> null
                        },
                    )
                }
                for (col in o.columns) item(key = "${conn.id}/${s.schema}/${o.name}.${col[0]}") {
                    TreeRow(col[0], 108.dp, label = col.getOrNull(1), match = match)
                }
            }
        }
    }
}

private fun kindIcon(kind: String) = when (kind) {
    "table", "foreign table" -> DlIcons.Table
    "view" -> DlIcons.Eye
    "materialized view" -> DlIcons.Layers
    "type" -> DlIcons.ObjectType
    "trigger" -> DlIcons.Bolt
    "event" -> DlIcons.Calendar
    else -> DlIcons.Braces
}
