package io.github.lamka02sk.deadlock.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.lamka02sk.deadlock.R
import io.github.lamka02sk.deadlock.app.OpenTab
import io.github.lamka02sk.deadlock.app.TabKind
import io.github.lamka02sk.deadlock.app.TabList
import io.github.lamka02sk.deadlock.ui.components.AppBar
import io.github.lamka02sk.deadlock.ui.components.BottomBar
import io.github.lamka02sk.deadlock.ui.components.BottomNav
import io.github.lamka02sk.deadlock.ui.components.Root
import io.github.lamka02sk.deadlock.ui.components.ButtonKind
import io.github.lamka02sk.deadlock.ui.components.ChangeDot
import io.github.lamka02sk.deadlock.ui.components.DlButton
import io.github.lamka02sk.deadlock.ui.components.DlIconButton
import io.github.lamka02sk.deadlock.ui.components.DlIcons
import io.github.lamka02sk.deadlock.ui.components.Ellipsized
import io.github.lamka02sk.deadlock.ui.components.EnvPill
import io.github.lamka02sk.deadlock.ui.components.ListRow
import io.github.lamka02sk.deadlock.ui.components.Page
import io.github.lamka02sk.deadlock.ui.components.RowIcon
import io.github.lamka02sk.deadlock.ui.components.TwoLines
import io.github.lamka02sk.deadlock.ui.components.connectionName
import io.github.lamka02sk.deadlock.ui.theme.Dl

@Composable
fun TabsScreen(
    project: String,
    tabs: TabList,
    onBack: () -> Unit,
    onClose: (OpenTab) -> Unit,
    onOpen: (OpenTab) -> Unit = {},
    onConsole: () -> Unit = {},
    onNewQuery: () -> Unit = {},
) {
    val c = Dl.colors
    Page {
        AppBar(stringResource(R.string.tabs_title), project, onBack = onBack)
        if (tabs.tabs.isEmpty()) {
            Column(Modifier.weight(1f).padding(24.dp)) {
                Text(stringResource(R.string.tabs_none), style = Dl.type.sheetTitle, color = c.tx)
            }
        } else LazyColumn(Modifier.weight(1f)) {
            items(tabs.tabs, key = { it.id }) { t ->
                ListRow(Modifier.animateItem(), selected = t.id == tabs.current, onClick = { onOpen(t) }) {
                    RowIcon(if (t.kind == TabKind.Object) objectIcon(t.ref?.kind) else icon(t.kind))
                    TwoLines(
                        {
                            Ellipsized(t.name, Dl.type.big, c.tx, Modifier.weight(1f, fill = false))
                            t.dirty?.let { ChangeDot(warn = t.kind != TabKind.File, label = it) }
                        },
                        {
                            Text(connectionName(t.connection), style = Dl.type.monoSmall, color = c.tx3)
                            EnvPill(t.environment)
                        },
                    )
                    DlIconButton(DlIcons.Close, stringResource(R.string.tabs_close, t.name), { onClose(t) }, Modifier.offset(x = 12.dp))
                }
            }
        }
        BottomBar {
            DlButton(stringResource(R.string.tabs_console), onConsole, Modifier.weight(1f), kind = ButtonKind.Outlined, icon = DlIcons.Console)
            DlButton(stringResource(R.string.tabs_new_query), onNewQuery, Modifier.weight(1f), icon = DlIcons.NewQuery)
        }
    }
}

private fun icon(kind: TabKind) = when (kind) {
    TabKind.File -> DlIcons.File
    TabKind.Table -> DlIcons.Table
    TabKind.Console -> DlIcons.Console
    TabKind.Object -> DlIcons.Braces
    TabKind.Query -> DlIcons.NewQuery
}
