package io.github.lamka02sk.deadlock.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.lamka02sk.deadlock.R
import io.github.lamka02sk.deadlock.app.Plan
import io.github.lamka02sk.deadlock.app.terminated
import io.github.lamka02sk.deadlock.ui.theme.Dl

// The preview-then-apply pieces every form shares: the dock with the SQL, and the confirm dialog.

/** `.dock`: the panel at a form's foot that holds the statement to run. */
@Composable
fun Dock(label: String, content: @Composable ColumnScope.() -> Unit) {
    val c = Dl.colors
    val shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .shadow(12.dp, shape)
            .clip(shape)
            .background(c.panel)
            .border(1.dp, c.line, shape)
            .semantics { contentDescription = label }
            .navBarSpace()
            .padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.padding(top = 8.dp).align(Alignment.CenterHorizontally).size(32.dp, 4.dp).clip(RoundedCornerShape(2.dp)).background(c.line2))
        content()
    }
}

/**
 * What a [Plan] says, as the dock draws it: the desktop's warnings in an amber band, a refused apply in a red
 * one, then the SQL; a validation message stands in place of the SQL.
 */
@Composable
fun PlanBody(plan: Plan, maxHeight: Dp = 102.dp, hints: Boolean = true) {
    if (hints && plan.invalid == null && plan.hints.isNotEmpty()) HintsBand(plan.hints)
    plan.failed?.let { Band(it, kind = BandKind.Danger) }
    PlanSql(plan, maxHeight)
}

/** The statements, a spinner while the first preview loads, or the validation message. */
@Composable
fun PlanSql(plan: Plan, maxHeight: Dp) {
    val c = Dl.colors
    val statements = plan.statements
    when {
        plan.invalid != null -> ErrorLine(plan.invalid)
        statements == null -> if (plan.loading) Spinner(size = 20.dp)
        else -> {
            val sql = statements.joinToString("\n", transform = ::terminated)
            CodeBox(remember(sql, c) { sqlColours(sql, c) }, stringResource(R.string.change_statements), maxHeight = maxHeight)
        }
    }
}

/** The hints in one band: the first line plain, the rest (the keys that point here) as a mono list under it. */
@Composable
fun HintsBand(hints: List<String>) {
    val c = Dl.colors
    val shape = RoundedCornerShape(6.dp)
    Row(
        Modifier.fillMaxWidth().clip(shape).background(c.warnBg).border(1.dp, c.warnLine, shape).padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(DlIcons.Warning, null, Modifier.size(20.dp), tint = c.warn)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // A key line reads "orders.customer_id: on delete cascade"; the other hints are sentences.
            val (keys, lines) = hints.partition { Regex("""^\S+(?: \([^)]*\))?: """).containsMatchIn(it) }
            for (h in lines) Text(h, style = Dl.type.band, color = c.warn)
            if (keys.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                for (k in keys) Text(k.replaceFirst(": ", " "), style = Dl.type.codeBox, color = c.warn)
            }
        }
    }
}

/**
 * The confirm dialog (`ColumnConfirm`, `BrowserDrop`): [title], the Production pill, the first hint as text and
 * the rest in a band, the SQL, Cancel and [action] (red when [destructive]). [extra] sits under the title (the
 * rename field). With [lead] false every hint goes in the band (`BrowserRename`).
 */
@Composable
fun ChangeConfirm(
    title: String,
    production: Boolean,
    plan: Plan,
    action: String,
    destructive: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    lead: Boolean = true,
    enabled: Boolean = true,
    body: (@Composable ColumnScope.() -> Unit)? = null,
    extra: @Composable ColumnScope.() -> Unit = {},
) {
    val c = Dl.colors
    DlDialog(
        title, onDismiss,
        titleTrailing = { if (production) Pill(stringResource(R.string.env_production), prod = true) },
        actions = {
            DlButton(stringResource(R.string.cancel), onDismiss, kind = ButtonKind.Text)
            DlButton(
                action, onConfirm, kind = if (destructive) ButtonKind.Destructive else ButtonKind.Primary,
                enabled = enabled && plan.ready, busy = plan.applying,
            )
        },
    ) {
        extra()
        val hints = if (plan.invalid == null) plan.hints else emptyList()
        val first = hints.firstOrNull()?.takeIf { lead }
        first?.let { Text(it, style = Dl.type.body, color = c.tx2) }
        val rest = if (first != null) hints.drop(1) else hints
        if (rest.isNotEmpty()) HintsBand(rest)
        plan.failed?.let { Band(it, kind = BandKind.Danger) }
        // [body] stands in place of the SQL (an object's steps).
        if (body != null) body() else PlanSql(plan, 160.dp)
    }
}
