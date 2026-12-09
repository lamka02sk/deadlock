package io.github.lamka02sk.deadlock.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.lamka02sk.deadlock.R
import io.github.lamka02sk.deadlock.app.BrowserState
import io.github.lamka02sk.deadlock.app.NodeLoad
import io.github.lamka02sk.deadlock.app.TreeItem
import io.github.lamka02sk.deadlock.app.canRename
import io.github.lamka02sk.deadlock.app.items
import io.github.lamka02sk.deadlock.app.objectKind
import io.github.lamka02sk.deadlock.remote.KindInfo
import io.github.lamka02sk.deadlock.ui.components.AppBar
import io.github.lamka02sk.deadlock.ui.components.BottomNav
import io.github.lamka02sk.deadlock.ui.components.BottomSheet
import io.github.lamka02sk.deadlock.ui.components.ButtonKind
import io.github.lamka02sk.deadlock.ui.components.Chip
import io.github.lamka02sk.deadlock.ui.components.DlButton
import io.github.lamka02sk.deadlock.ui.components.DlIconButton
import io.github.lamka02sk.deadlock.ui.components.DlIcons
import io.github.lamka02sk.deadlock.ui.components.EnvPill
import io.github.lamka02sk.deadlock.ui.components.ErrorLine
import io.github.lamka02sk.deadlock.ui.components.Hint
import io.github.lamka02sk.deadlock.ui.components.Notice
import io.github.lamka02sk.deadlock.ui.components.Page
import io.github.lamka02sk.deadlock.ui.components.Root
import io.github.lamka02sk.deadlock.ui.components.SecondRow
import io.github.lamka02sk.deadlock.ui.components.SheetRow
import io.github.lamka02sk.deadlock.ui.components.SheetSeparator
import io.github.lamka02sk.deadlock.ui.components.Spinner
import io.github.lamka02sk.deadlock.ui.components.TreeRow
import io.github.lamka02sk.deadlock.ui.theme.Dl

/** Callbacks of the object browser. */
class BrowserActions(
    val onBack: () -> Unit = {},
    val onTabs: () -> Unit = {},
    val onNav: (Root) -> Unit = {},
    val onSearch: () -> Unit = {},
    val onConsole: () -> Unit = {},
    val onSchemaSheet: (Boolean) -> Unit = {},
    val onPickSchema: (String) -> Unit = {},
    val onRefresh: () -> Unit = {},
    val onToggle: (TreeItem) -> Unit = {},
    val onRetry: (List<String>) -> Unit = {},
    val onOpen: (TreeItem) -> Unit = {},
    val onMenu: (TreeItem?) -> Unit = {},
    val onCopyName: (TreeItem) -> Unit = {},
    val onCopyCreate: (TreeItem) -> Unit = {},
    val onNewSheet: (Boolean) -> Unit = {},
    val onNewTable: () -> Unit = {},
    /** Rename, truncate or drop of a table: the action's kind. */
    val onAskTable: (TreeItem, String) -> Unit = { _, _ -> },
    /** New → an object kind. */
    val onNewObject: (String) -> Unit = {},
    /** Drop or rename of an object: `drop` or `rename`. */
    val onAskObject: (TreeItem, String) -> Unit = { _, _ -> },
)

/** `Browser`: one connection's objects. [schemaSheet], [menu] and [newSheet] are the open sheets; [notice] a "Copied". */
@Composable
fun BrowserScreen(
    state: BrowserState,
    tabs: Int,
    schemaSheet: Boolean,
    menu: TreeItem?,
    notice: String?,
    actions: BrowserActions,
    newSheet: Boolean = false,
    kinds: List<KindInfo> = emptyList(),
) {
    val c = Dl.colors
    val schemas = state.schemas
    Box(Modifier.fillMaxSize()) {
        Page {
            AppBar(
                state.connection.name, state.session.server_version, onBack = actions.onBack,
                backLabel = stringResource(R.string.browser_back), tabs = tabs, onTabs = actions.onTabs,
                titleTrailing = { EnvPill(state.connection.environment) },
            ) {
                DlIconButton(DlIcons.Search, stringResource(R.string.browser_search), actions.onSearch)
                DlIconButton(DlIcons.Console, stringResource(R.string.browser_console), actions.onConsole)
            }
            SecondRow {
                if (schemas != null && state.schema != null) Chip(
                    state.schema, { actions.onSchemaSheet(true) }, stringResource(R.string.browser_schema_label, state.schema),
                    Modifier.widthIn(max = 220.dp), icon = DlIcons.Database, chevron = true,
                )
                Box(Modifier.weight(1f))
                DlButton(stringResource(R.string.browser_new), { actions.onNewSheet(true) }, kind = ButtonKind.Text, icon = DlIcons.Plus, enabled = state.schema != null)
                DlIconButton(DlIcons.Refresh, stringResource(R.string.browser_refresh), actions.onRefresh)
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (val top = state.root.takeIf { it !is NodeLoad.Loaded } ?: state.loads[state.top]) {
                    NodeLoad.Loading, null -> Spinner(size = 24.dp, modifier = Modifier.align(Alignment.Center))
                    is NodeLoad.Failed -> Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ErrorLine(top.message)
                        DlButton(stringResource(R.string.connections_try_again), actions.onRefresh, kind = ButtonKind.Outlined)
                    }
                    is NodeLoad.Loaded -> {
                        val rows = state.items()
                        if (rows.isEmpty()) Hint(stringResource(R.string.browser_empty), Modifier.padding(16.dp))
                        LazyColumn {
                            // Rows of a node opened or closed fade, and the rows under them slide.
                            items(rows, key = { it.path.joinToString("\u0000") }) { item -> Box(Modifier.animateItem()) { Node(item, actions) } }
                        }
                    }
                }
            }
            BottomNav(Root.Connections, actions.onNav)
        }
        Notice(notice, Modifier.align(Alignment.BottomCenter).padding(bottom = 100.dp))
        if (schemaSheet && schemas != null) BottomSheet(stringResource(R.string.browser_schema_title), { actions.onSchemaSheet(false) }) {
            Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState())) {
                for (s in schemas) {
                    val on = s.name == state.schema
                    SheetRow(DlIcons.Database, s.name, { actions.onSchemaSheet(false); actions.onPickSchema(s.name) }, selected = on) {
                        if (on) Icon(DlIcons.Check, stringResource(R.string.browser_schema_current), Modifier.size(20.dp), tint = c.link)
                    }
                }
            }
        }
        menu?.let { ActionsSheet(it, kinds, actions) }
        if (newSheet) NewSheet(state.schema.orEmpty(), kinds, actions)
    }
}

/** "New in …": Table… opens the form; then the kinds the session's engine has object editors for (`object.kinds`). */
@Composable
private fun NewSheet(schema: String, kinds: List<KindInfo>, actions: BrowserActions) {
    val close = { actions.onNewSheet(false) }
    BottomSheet(stringResource(R.string.browser_new_in, schema), close) {
        SheetRow(DlIcons.Table, stringResource(R.string.browser_new_table), { close(); actions.onNewTable() })
        for (k in kinds) SheetRow(objectIcon(k.kind), stringResource(R.string.browser_new_kind, k.label.replaceFirstChar { it.uppercase() }), { close(); actions.onNewObject(k.kind) })
    }
}

private fun opens(item: TreeItem) = item.node.kind == "table" || objectKind(item) != null

/** The kind's icon; objects by the group they are in. */
private fun iconOf(item: TreeItem): ImageVector? = when (item.node.kind) {
    "table" -> DlIcons.Table
    "column" -> null
    "key" -> DlIcons.Key
    else -> objectIcon(objectKind(item) ?: item.node.kind)
}

@Composable
private fun Node(item: TreeItem, actions: BrowserActions) {
    val c = Dl.colors
    val indent = (8 + 32 * item.depth).dp
    if (item.expandable) {
        val failed = item.load as? NodeLoad.Failed
        TreeRow(
            item.node.name, indent, open = item.open, label = item.count?.toString(), bold = true,
            onClick = { actions.onToggle(item) },
            second = failed?.let { { Text(it.message, style = Dl.type.monoSmall, color = c.danger) } },
        ) {
            when {
                item.load == NodeLoad.Loading -> Box(Modifier.padding(end = 12.dp)) { Spinner() }
                failed != null -> DlButton(stringResource(R.string.connections_try_again), { actions.onRetry(item.path) }, kind = ButtonKind.Text)
            }
        }
    } else {
        TreeRow(
            item.node.name, indent, icon = iconOf(item), label = item.node.detail.ifEmpty { null },
            onClick = if (opens(item)) ({ actions.onOpen(item) }) else null,
        ) {
            DlIconButton(DlIcons.Kebab, stringResource(R.string.browser_actions_for, item.node.name), { actions.onMenu(item) })
        }
    }
}

/** "Actions for …": open, copy name, copy CREATE; a table's rename, truncate and drop; an object's rename (where its kind can) and drop. */
@Composable
private fun ActionsSheet(item: TreeItem, kinds: List<KindInfo>, actions: BrowserActions) {
    val close = { actions.onMenu(null) }
    val table = item.node.kind == "table"
    val kind = objectKind(item)
    BottomSheet(item.node.name, close, icon = iconOf(item), titleStyle = Dl.type.sheetMono) {
        if (opens(item)) SheetRow(DlIcons.Open, stringResource(R.string.browser_open), { close(); actions.onOpen(item) })
        SheetRow(DlIcons.Copy, stringResource(R.string.browser_copy_name), { close(); actions.onCopyName(item) })
        // A Redis key has no CREATE statement.
        if (item.node.kind != "key") SheetRow(DlIcons.Copy, stringResource(R.string.browser_copy_create), { close(); actions.onCopyCreate(item) })
        if (table) {
            SheetSeparator()
            SheetRow(DlIcons.Pencil, stringResource(R.string.browser_rename), { close(); actions.onAskTable(item, "rename_table") })
            SheetRow(DlIcons.Truncate, stringResource(R.string.browser_truncate), { close(); actions.onAskTable(item, "truncate_table") })
            SheetRow(DlIcons.Trash, stringResource(R.string.browser_drop_table), { close(); actions.onAskTable(item, "drop_table") }, danger = true)
        }
        if (kind != null) {
            SheetSeparator()
            if (canRename(kinds, kind)) SheetRow(DlIcons.Pencil, stringResource(R.string.browser_rename), { close(); actions.onAskObject(item, "rename") })
            SheetRow(DlIcons.Trash, stringResource(R.string.object_drop_kind, kindWords(kind)), { close(); actions.onAskObject(item, "drop") }, danger = true)
        }
    }
}
