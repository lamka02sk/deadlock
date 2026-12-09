package io.github.lamka02sk.deadlock.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.lamka02sk.deadlock.R
import io.github.lamka02sk.deadlock.app.SqlKey
import io.github.lamka02sk.deadlock.app.SqlKeys
import io.github.lamka02sk.deadlock.remote.CompleteItem
import io.github.lamka02sk.deadlock.ui.theme.Dl

/** What the strip shows: the chips (none hides their row) and whether Undo and Redo have a step. */
data class StripState(val items: List<CompleteItem> = emptyList(), val canUndo: Boolean = false, val canRedo: Boolean = false)

/** The strip's height with chips: the canvas's 132 (61 + 1 + 70); 70 with the keys only. */
val StripKeysHeight = 44.dp
val StripChipsHeight = 45.dp

/**
 * `KeyStrip`, docked above the keyboard under a SQL editor: the desktop's suggestions in one scrolling row,
 * then Tab, the characters slow to reach on a phone keyboard, Undo and Redo. [state] is read here only, so a
 * key typed recomposes the strip and not the screen around it.
 */
@Composable
fun KeyStrip(
    state: () -> StripState,
    onItem: (CompleteItem) -> Unit,
    onKey: (SqlKey) -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Dl.colors
    val current by rememberUpdatedState(state)
    val s by remember { derivedStateOf { current() } }
    Column(
        modifier
            .fillMaxWidth()
            .background(c.panel),
    ) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
        if (s.items.isNotEmpty()) {
            val label = stringResource(R.string.strip_completions)
            val scroll = rememberScrollState()
            // New suggestions start at their first chip.
            LaunchedEffect(s.items) { scroll.animateScrollTo(0) }
            Row(
                Modifier.fillMaxWidth().height(StripChipsHeight - 1.dp).semantics { contentDescription = label }
                    .horizontalScroll(scroll).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val mono = Dl.type.mono.copy(fontWeight = FontWeight.Medium)
                for (item in s.items) {
                    val table = item.kind == "table"
                    Chip(
                        item.label, { onItem(item) }, if (table) stringResource(R.string.strip_table, item.label) else item.label,
                        Modifier.widthIn(max = 280.dp), icon = if (table) DlIcons.Table else null, style = mono,
                    )
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
        }
        val keys = stringResource(R.string.strip_keys)
        Row(
            Modifier.fillMaxWidth().height(StripKeysHeight).semantics { contentDescription = keys }
                .horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val tab = stringResource(R.string.strip_tab)
            Key(tab, { onKey(SqlKey(tab, "\t")) }, width = 48.dp, small = true)
            for (k in SqlKeys) Key(k.label, { onKey(k) })
            Key(stringResource(R.string.strip_undo), onUndo, icon = DlIcons.Undo, enabled = s.canUndo)
            Key(stringResource(R.string.strip_redo), onRedo, icon = DlIcons.Redo, enabled = s.canRedo)
        }
    }
}

/** `.ky`: 46×48, a 1 dp border, mono 16; Tab is 60 wide in 13. */
@Composable
private fun Key(
    label: String,
    onClick: () -> Unit,
    width: Dp = 40.dp,
    small: Boolean = false,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    val c = Dl.colors
    val shape = RoundedCornerShape(6.dp)
    Box(
        Modifier
            .padding(horizontal = 2.dp)
            .size(width, 36.dp)
            .alpha(if (enabled) 1f else 0.38f)
            .clip(shape)
            .background(c.bg)
            .border(1.dp, c.line2, shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(20.dp), tint = c.tx)
        else Text(label, style = Dl.type.mono.copy(fontSize = if (small) 13.sp else 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium), color = c.tx)
    }
}
