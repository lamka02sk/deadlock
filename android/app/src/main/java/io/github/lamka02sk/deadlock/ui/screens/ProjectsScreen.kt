package io.github.lamka02sk.deadlock.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.lamka02sk.deadlock.R
import io.github.lamka02sk.deadlock.app.shortPath
import io.github.lamka02sk.deadlock.remote.Project
import io.github.lamka02sk.deadlock.ui.components.AppLogo
import io.github.lamka02sk.deadlock.ui.components.Band
import io.github.lamka02sk.deadlock.ui.components.BandKind
import io.github.lamka02sk.deadlock.ui.components.Divider
import io.github.lamka02sk.deadlock.ui.components.DlIcons
import io.github.lamka02sk.deadlock.ui.components.Ellipsized
import io.github.lamka02sk.deadlock.ui.components.ListRow
import io.github.lamka02sk.deadlock.ui.components.LocalReconnecting
import io.github.lamka02sk.deadlock.ui.components.Page
import io.github.lamka02sk.deadlock.ui.components.Pill
import io.github.lamka02sk.deadlock.ui.components.ReconnectingBand
import io.github.lamka02sk.deadlock.ui.components.RowIcon
import io.github.lamka02sk.deadlock.ui.components.SectionHeader
import io.github.lamka02sk.deadlock.ui.components.StatusDot
import io.github.lamka02sk.deadlock.ui.components.TwoLines
import io.github.lamka02sk.deadlock.ui.components.statusBarSpace
import io.github.lamka02sk.deadlock.ui.theme.Dl
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role

/** [projects] null means not loaded yet; [current] is the open project's path. */
@Composable
fun ProjectsScreen(
    projects: List<Project>?,
    current: String?,
    address: String,
    error: String?,
    onOpen: (Project) -> Unit,
    onSettings: () -> Unit,
) {
    val c = Dl.colors
    val away = LocalReconnecting.current
    Page {
        Column(Modifier.statusBarSpace()) {
            if (away) ReconnectingBand(stringResource(R.string.reconnecting))
            Column(
                Modifier.padding(start = 24.dp, end = 24.dp, top = 44.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                AppLogo(Modifier.padding(bottom = 10.dp))
                Text(stringResource(R.string.projects_title), Modifier.semantics { heading() }, style = Dl.type.hero, color = c.tx)
                Text(stringResource(R.string.projects_lead), style = Dl.type.lead, color = c.tx2)
                val label = stringResource(R.string.projects_connected_to_label, address)
                Row(
                    Modifier
                        .offset(x = (-14).dp)
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(role = Role.Button, onClick = onSettings)
                        .semantics(mergeDescendants = true) { contentDescription = label }
                        .padding(horizontal = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusDot(!away)
                    Text(stringResource(R.string.projects_connected_to, address), style = Dl.type.button, color = c.link)
                }
            }
        }
        Divider()
        error?.let { Band(it, Modifier.padding(16.dp), kind = BandKind.Danger) }
        when {
            projects == null -> {}
            projects.isEmpty() -> Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.projects_none_title), Modifier.semantics { heading() }, style = Dl.type.sheetTitle, color = c.tx)
                Text(stringResource(R.string.projects_none_lead), style = Dl.type.body, color = c.tx2)
            }
            else -> {
                SectionHeader(stringResource(R.string.projects_recent))
                LazyColumn(Modifier.weight(1f)) {
                    items(projects, key = { it.path }) { p ->
                        ListRow(onClick = { onOpen(p) }) {
                            RowIcon(DlIcons.Folder)
                            TwoLines(
                                { Ellipsized(p.name, Dl.type.big, c.tx) },
                                { Ellipsized(shortPath(p.path), Dl.type.monoSmall, c.tx3) },
                            )
                            if (p.path == current) Pill(stringResource(R.string.projects_open))
                        }
                    }
                }
            }
        }
    }
}
