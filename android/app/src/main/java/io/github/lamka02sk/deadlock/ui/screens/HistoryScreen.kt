package io.github.lamka02sk.deadlock.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.lamka02sk.deadlock.R
import io.github.lamka02sk.deadlock.app.Day
import io.github.lamka02sk.deadlock.app.HistoryMode
import io.github.lamka02sk.deadlock.app.HistoryState
import io.github.lamka02sk.deadlock.app.byDay
import io.github.lamka02sk.deadlock.app.dayOf
import io.github.lamka02sk.deadlock.app.historyResult
import io.github.lamka02sk.deadlock.remote.HistoryEntry
import io.github.lamka02sk.deadlock.ui.components.AppBar
import io.github.lamka02sk.deadlock.ui.components.BottomNav
import io.github.lamka02sk.deadlock.ui.components.BottomSheet
import io.github.lamka02sk.deadlock.ui.components.Chip
import io.github.lamka02sk.deadlock.ui.components.CodeBox
import io.github.lamka02sk.deadlock.ui.components.Divider
import io.github.lamka02sk.deadlock.ui.components.DlIconButton
import io.github.lamka02sk.deadlock.ui.components.DlIcons
import io.github.lamka02sk.deadlock.ui.components.EnvPill
import io.github.lamka02sk.deadlock.ui.components.ErrorLine
import io.github.lamka02sk.deadlock.ui.components.Hint
import io.github.lamka02sk.deadlock.ui.components.Notice
import io.github.lamka02sk.deadlock.ui.components.Page
import io.github.lamka02sk.deadlock.ui.components.Root
import io.github.lamka02sk.deadlock.ui.components.SectionHeader
import io.github.lamka02sk.deadlock.ui.components.SheetRow
import io.github.lamka02sk.deadlock.ui.components.Spinner
import io.github.lamka02sk.deadlock.ui.components.TabCounter
import io.github.lamka02sk.deadlock.ui.components.sqlColours
import io.github.lamka02sk.deadlock.ui.theme.Dl
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Callbacks of the History root. */
class HistoryActions(
    val onTabs: () -> Unit = {},
    val onNav: (Root) -> Unit = {},
    val onSearch: (String?) -> Unit = {},
    val onMode: (HistoryMode) -> Unit = {},
    val onMore: () -> Unit = {},
    val onDetail: (HistoryEntry?) -> Unit = {},
    val onCopy: (HistoryEntry) -> Unit = {},
    val onInsert: (HistoryEntry) -> Unit = {},
    val onOpen: (HistoryEntry) -> Unit = {},
)

/**
 * `History`: the project's statements under their day, newest first. [environments] are the project's
 * connections by id (Open in new query needs the connection); [canInsert] whether the user came from a tab.
 */
@Composable
fun HistoryScreen(
    state: HistoryState,
    environments: Map<String, String>,
    canInsert: Boolean,
    tabs: Int,
    notice: String?,
    actions: HistoryActions,
    now: Long = System.currentTimeMillis(),
    zone: ZoneId = ZoneId.systemDefault(),
) {
    val c = Dl.colors
    val res = LocalContext.current.resources
    Box(Modifier.fillMaxSize()) {
        Page {
            if (state.search != null) SearchBar(state.search, { actions.onSearch(it) }, { actions.onSearch(null) }, stringResource(R.string.history_search))
            else AppBar(stringResource(R.string.nav_history)) {
                DlIconButton(DlIcons.Search, stringResource(R.string.history_search), { actions.onSearch("") })
                TabCounter(tabs, actions.onTabs)
            }
            val filterLabel = stringResource(R.string.history_filter)
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp)
                    .semantics { contentDescription = filterLabel },
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for ((mode, text) in listOf(HistoryMode.All to R.string.history_all, HistoryMode.This to R.string.history_this, HistoryMode.Failed to R.string.history_failed)) {
                    val enabled = mode != HistoryMode.This || state.connection != null
                    val name = stringResource(text)
                    Chip(name, if (enabled) ({ actions.onMode(mode) }) else null, name, Modifier.widthIn(max = 220.dp).alpha(if (enabled) 1f else 0.38f), on = state.mode == mode) // bounded: the text is weighted
                }
            }
            Divider()
            val list = rememberLazyListState()
            val nearEnd by remember { derivedStateOf { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= list.layoutInfo.totalItemsCount - 10 } == true } }
            if (nearEnd && state.more && !state.loading) LaunchedEffect(state.entries.size) { actions.onMore() }
            if (state.loaded && state.entries.isEmpty() && !state.loading && state.error == null) {
                val filtered = state.filter.let { it.text.isNotEmpty() || it.connection != null || it.failed }
                Column(
                    Modifier.weight(1f).fillMaxWidth().padding(start = 32.dp, end = 32.dp, bottom = 80.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
                ) {
                    Text(stringResource(R.string.history_empty_title), style = Dl.type.title.copy(lineHeight = 28.sp, letterSpacing = 0.sp), color = c.tx)
                    Text(stringResource(if (filtered) R.string.history_none_found else R.string.history_empty_body), style = Dl.type.lead, color = c.tx2)
                }
            } else LazyColumn(Modifier.weight(1f), state = list) {
                for ((day, entries) in byDay(state.entries, now, zone)) {
                    item(key = day.toString()) { SectionHeader(dayLabel(day), Modifier.animateItem()) }
                    items(entries, key = { it.id }) { e ->
                        Box(Modifier.animateItem()) { HistoryItem(e, historyResult(e.outcome, e.duration_ms, res), zone) { actions.onDetail(e) } }
                    }
                }
                item {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        state.error?.let { ErrorLine(it) }
                        if (state.loading) Spinner()
                        Hint(stringResource(R.string.history_hint))
                    }
                }
            }
            BottomNav(Root.History, actions.onNav)
        }
        Notice(notice, Modifier.align(Alignment.BottomCenter).padding(bottom = 100.dp))
        state.detail?.let { e ->
            val title = stringResource(R.string.history_detail_title, dayLabel(dayOf(e.at, now, zone)), time(e.at, zone))
            BottomSheet(title, { actions.onDetail(null) }, trailing = {
                Box(Modifier.weight(1f))
                val failed = e.outcome.failed != null
                Text(
                    historyResult(e.outcome, e.duration_ms, res),
                    style = if (failed) Dl.type.small.copy(fontWeight = FontWeight.Medium) else Dl.type.small, color = if (failed) c.danger else c.tx3,
                )
            }) {
                Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(e.connection_name, style = Dl.type.mono, color = c.tx)
                        environments[e.connection_id]?.let { EnvPill(it) }
                    }
                    e.outcome.failed?.let { ErrorLine(it.message) }
                    CodeBox(remember(e.statement, c) { sqlColours(e.statement, c) }, stringResource(R.string.query_editor), maxHeight = 320.dp)
                }
                SheetRow(DlIcons.Copy, stringResource(R.string.history_copy), { actions.onCopy(e) })
                SheetRow(DlIcons.InsertAtCaret, stringResource(R.string.history_insert), { actions.onInsert(e) }, enabled = canInsert)
                SheetRow(DlIcons.Open, stringResource(R.string.history_open), { actions.onOpen(e) }, enabled = e.connection_id in environments)
            }
        }
    }
}

private val clock = DateTimeFormatter.ofPattern("HH:mm", Locale.US)

private fun time(at: Long, zone: ZoneId) = clock.format(Instant.ofEpochSecond(at).atZone(zone))

@Composable
private fun dayLabel(day: Day) = when (day) {
    Day.Today -> stringResource(R.string.history_today)
    Day.Yesterday -> stringResource(R.string.history_yesterday)
    is Day.On -> day.date.format(DateTimeFormatter.ofPattern(if (day.date.year == java.time.LocalDate.now().year) "d MMM" else "d MMM yyyy", Locale.US))
}

/** `.hi`: the statement in two mono lines, coloured, then time, connection and the result. */
@Composable
private fun HistoryItem(e: HistoryEntry, result: String, zone: ZoneId, onClick: () -> Unit) {
    val c = Dl.colors
    val flat = remember(e.statement) { e.statement.trim().replace(Regex("\\s+"), " ") }
    Column {
        Column(
            Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                remember(flat, c) { sqlColours(flat, c) }, style = Dl.type.codeBox.copy(lineHeight = 19.sp), color = c.tx,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(time(e.at, zone), style = Dl.type.small, color = c.tx3)
                Text(e.connection_name, style = Dl.type.small, color = c.tx3, maxLines = 1)
                Box(Modifier.weight(1f))
                val failed = e.outcome.failed != null
                Text(
                    result, style = if (failed) Dl.type.small.copy(fontWeight = FontWeight.Medium) else Dl.type.small,
                    color = if (failed) c.danger else c.tx3, maxLines = 1,
                )
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
    }
}
