package io.github.lamka02sk.deadlock.ui.components

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import io.github.lamka02sk.deadlock.R
import io.github.lamka02sk.deadlock.ui.theme.Dl

/** A grid column as drawn: [sort] is null when unsorted, true when descending. */
data class GridColumn(val name: String, val width: Int, val numeric: Boolean, val key: Boolean, val sort: Boolean? = null)

/** A row's pending edit: [mark] is "M", "D" or "A"; [changed] columns are drawn changed, [defaults] as `default`. */
data class RowEdit(val mark: String, val changed: Set<Int> = emptySet(), val defaults: Set<Int> = emptySet())

private val RowNumberWidth = 44.dp
private val MarkWidth = 28.dp

/** A hairline over the bottom of the row, pinned cell included; cheaper than a Divider per row. */
private fun Modifier.bottomLine(color: Color) = drawWithContent {
    drawContent()
    drawLine(color, Offset(0f, size.height - 0.5f), Offset(size.width, size.height - 0.5f), 1f)
}

/**
 * The table grid (`.g`): a sticky header, rows virtualized vertically, all columns in one horizontal scroll
 * with the row-number column held at the left. [row] gives a loaded row or null (drawn as a skeleton);
 * [onVisible] reports the visible rows so the caller can load them.
 */
@Composable
fun DataGrid(
    columns: List<GridColumn>,
    count: Int,
    row: (Int) -> List<String?>?,
    nullText: String,
    modifier: Modifier = Modifier,
    footer: String? = null,
    list: LazyListState = androidx.compose.foundation.lazy.rememberLazyListState(),
    scroll: ScrollState = rememberScrollState(),
    onVisible: (first: Int, last: Int) -> Unit = { _, _ -> },
    onCell: (row: Int, column: Int) -> Unit = { _, _ -> },
    edits: ((Int) -> RowEdit?)? = null,
    onRow: ((Int) -> Unit)? = null,
) {
    val c = Dl.colors
    val marks = edits != null // a table's grid: the change-marker column before the row numbers
    // Wide enough for the last row's number in the grid font (a 1 M-row table needs seven digits).
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val gridStyle = Dl.type.grid
    val numbers = remember(count.toString().length, gridStyle, density) {
        with(density) { measurer.measure("0".repeat(count.toString().length), gridStyle).size.width.toDp() } + 20.dp
    }.coerceAtLeast(RowNumberWidth)
    val lead = if (marks) MarkWidth + numbers else numbers
    val total = lead + columns.sumOf { it.width }.dp
    val visible by rememberUpdatedState(onVisible)
    LaunchedEffect(list) {
        snapshotFlow { list.firstVisibleItemIndex to (list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) }
            .collect { (first, last) -> visible(first, last) }
    }
    // Pinned cells move right by the scroll so they stay put while the rest slides under them.
    val pin = Modifier.offset { IntOffset(scroll.value, 0) }.zIndex(1f)
    Column(modifier.horizontalScroll(scroll)) {
        Row(Modifier.width(total).height(36.dp).background(c.panel).bottomLine(c.line), verticalAlignment = Alignment.CenterVertically) {
            Box(pin.width(lead).fillMaxHeight().background(c.panel))
            for (col in columns) HeaderCell(col)
        }
        LazyColumn(Modifier.width(total).weight(1f), state = list) {
            items(count, key = { it }) { i ->
                val cells = row(i)
                val edit = edits?.invoke(i)
                val bg = if (edit?.mark == "A") c.warnBg else c.bg
                Row(Modifier.width(total).height(40.dp).background(bg).bottomLine(c.line), verticalAlignment = Alignment.CenterVertically) {
                    Row(pin.width(lead).fillMaxHeight().background(bg), verticalAlignment = Alignment.CenterVertically) {
                        if (marks) Text(
                            edit?.mark.orEmpty(), Modifier.width(MarkWidth).padding(start = 10.dp),
                            style = Dl.type.grid.copy(fontWeight = FontWeight.Medium), color = c.warn, maxLines = 1,
                        )
                        RowNumber(i + 1, numbers, edit?.mark, enabled = cells != null, onClick = onRow?.let { { it(i) } })
                    }
                    columns.forEachIndexed { j, col ->
                        if (cells == null) SkeletonCell(col.width)
                        else Cell(cells.getOrNull(j), col, nullText, edit, j) { onCell(i, j) }
                    }
                }
            }
            footer?.let { text ->
                item(key = "footer") {
                    Box(Modifier.width(total)) { Hint(text, pin.padding(16.dp)) }
                }
            }
        }
    }
}

@Composable
private fun HeaderCell(col: GridColumn) {
    val c = Dl.colors
    Row(
        Modifier.width(col.width.dp).padding(horizontal = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp, if (col.numeric) Alignment.End else Alignment.Start),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (col.key) Icon(DlIcons.Key, stringResource(R.string.grid_primary_key), Modifier.size(16.dp), tint = c.warn)
        Text(
            col.name, Modifier.weight(1f, fill = false), style = Dl.type.gridHead, color = if (col.sort != null) c.tx else c.tx2,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        col.sort?.let { desc ->
            Icon(
                if (desc) DlIcons.SortDesc else DlIcons.SortAsc,
                stringResource(if (desc) R.string.grid_sorted_desc else R.string.grid_sorted_asc),
                Modifier.size(16.dp), tint = c.link,
            )
        }
    }
}

/** The row number: a button that opens the record sheet when [onClick] is given (`.gb`). */
@Composable
private fun RowNumber(n: Int, width: Dp, mark: String?, enabled: Boolean, onClick: (() -> Unit)?) {
    val c = Dl.colors
    val label = if (onClick == null) null else stringResource(
        R.string.grid_edit_row, n,
        stringResource(
            when (mark) {
                "M" -> R.string.row_modified
                "D" -> R.string.row_deleted
                "A" -> R.string.row_added
                else -> R.string.row_unchanged
            },
        ).lowercase(),
    )
    Box(
        Modifier.width(width).fillMaxHeight()
            .then(if (onClick != null) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick).semantics { contentDescription = label!! } else Modifier),
        contentAlignment = Alignment.CenterEnd,
    ) { Text(n.toString(), Modifier.padding(horizontal = 10.dp), style = Dl.type.grid, color = c.tx3, maxLines = 1) }
}

/** A cell; a pending [edit] draws it changed (`.chg`), deleted (struck through) or as the database's `default`. */
@Composable
private fun Cell(text: String?, col: GridColumn, nullText: String, edit: RowEdit?, j: Int, onClick: () -> Unit) {
    val c = Dl.colors
    val default = edit != null && j in edit.defaults
    val changed = edit != null && j in edit.changed
    val dim = text == null || default
    var style = if (dim) Dl.type.grid.copy(fontStyle = FontStyle.Italic) else Dl.type.grid
    if (changed) style = style.copy(fontWeight = FontWeight.Medium)
    if (edit?.mark == "D") style = style.copy(textDecoration = TextDecoration.LineThrough)
    Text(
        if (default) stringResource(R.string.grid_default) else text ?: nullText,
        Modifier.width(col.width.dp).fillMaxHeight().background(if (changed) c.warnBg else Color.Transparent)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = 10.dp, end = 10.dp, top = 12.dp), // (40 - 16) / 2: one line, centred without a wrapper
        style = style,
        color = when {
            changed -> c.warn
            dim || edit?.mark == "D" -> c.tx3
            else -> c.tx
        },
        textAlign = if (col.numeric) TextAlign.End else TextAlign.Start,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun SkeletonCell(width: Int) {
    Box(Modifier.width(width.dp).padding(horizontal = 10.dp)) {
        Box(Modifier.fillMaxWidth(0.6f).height(10.dp).clip(RoundedCornerShape(6.dp)).background(Dl.colors.line))
    }
}
