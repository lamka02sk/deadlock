package io.github.lamka02sk.deadlock.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import io.github.lamka02sk.deadlock.R
import io.github.lamka02sk.deadlock.ui.theme.DeadlockColors
import io.github.lamka02sk.deadlock.ui.theme.Dl

/** `.sheet .r`: a 52 dp sheet row with a 20 dp icon; [danger] is the red `.r.dg`. */
@Composable
fun SheetRow(
    icon: ImageVector?,
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    danger: Boolean = false,
    selected: Boolean = false,
    mono: Boolean = false,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val c = Dl.colors
    val fg = if (danger) c.danger else c.tx
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .background(animated(if (selected) c.sel else c.sel.copy(alpha = 0f)))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { this.selected = selected }
            .alpha(if (enabled) 1f else 0.38f)
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon?.let { Icon(it, null, Modifier.size(20.dp), tint = if (danger) c.danger else c.tx3) }
        Text(
            text, Modifier.weight(1f), style = if (mono) Dl.type.mono else Dl.type.body, color = fg,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        trailing()
    }
}

/** `.sep`. */
@Composable
fun SheetSeparator() {
    Box(Modifier.padding(vertical = 6.dp).fillMaxWidth().height(1.dp).background(Dl.colors.line))
}

/** `.chip`: 36 dp, outlined; [on] is the selected `--sel` look; without [onClick] it only shows a state. */
@Composable
fun Chip(
    text: String,
    onClick: (() -> Unit)?,
    label: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    chevron: Boolean = false,
    style: TextStyle = Dl.type.chip,
    on: Boolean = false,
    dim: String? = null,
    trailing: @Composable RowScope.() -> Unit = {},
    leading: @Composable RowScope.() -> Unit = {},
) {
    val c = Dl.colors
    val shape = RoundedCornerShape(8.dp)
    Row(
        modifier
            .height(36.dp)
            .clip(shape)
            .background(animated(if (on) c.sel else c.sel.copy(alpha = 0f)))
            .border(1.dp, animated(if (on) c.line2.copy(alpha = 0f) else c.line2), shape)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .semantics(mergeDescendants = true) { contentDescription = label }
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val fg = animated(if (on) c.link else c.tx)
        leading()
        icon?.let { Icon(it, null, Modifier.size(16.dp), tint = fg) }
        dim?.let { Text(it, style = style, color = c.tx3, maxLines = 1) }
        Text(text, style = style, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        trailing()
        if (chevron) Icon(DlIcons.ChevronDown, null, Modifier.size(16.dp), tint = fg)
    }
}

/** `.row2`: the 56 dp strip under the app bar. */
@Composable
fun SecondRow(content: @Composable RowScope.() -> Unit) {
    Column {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
        Divider()
    }
}

/** `.tabs`: tabs under the app bar; a disabled one is drawn at 38 %. */
@Composable
fun TabBar(
    tabs: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    enabled: (Int) -> Boolean = { true },
    badge: (Int) -> String? = { null },
    scroll: Boolean = false,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val c = Dl.colors
    Column(Modifier.background(c.panel)) {
        Row(
            Modifier.fillMaxWidth().then(if (scroll) Modifier.horizontalScroll(rememberScrollState()) else Modifier).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            tabs.forEachIndexed { i, t ->
                val on = i == selected
                Column(
                    Modifier
                        .height(48.dp)
                        .width(IntrinsicSize.Max)
                        .clickable(enabled = enabled(i), role = Role.Tab) { onSelect(i) }
                        .semantics { this.selected = on }
                        .alpha(if (enabled(i)) 1f else 0.38f),
                ) {
                    Row(Modifier.weight(1f).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(t, style = Dl.type.button, color = animated(if (on) c.tx else c.tx3))
                        badge(i)?.let { Pill(it, color = c.danger) }
                    }
                    Box(Modifier.fillMaxWidth().height(2.dp).background(animated(if (on) c.blue else c.blue.copy(alpha = 0f))))
                }
            }
            trailing()
        }
        Divider()
    }
}

/** [text] with every case-blind occurrence of [match] marked as `mark.hl`: `--sel` behind, weight 600. */
@Composable
fun Highlighted(text: String, match: String, style: TextStyle, color: Color, modifier: Modifier = Modifier) {
    val sel = Dl.colors.sel
    val marked = buildAnnotatedString {
        var at = 0
        if (match.isNotEmpty()) while (true) {
            val i = text.indexOf(match, at, ignoreCase = true)
            if (i < 0) break
            append(text.substring(at, i))
            withStyle(SpanStyle(background = sel, fontWeight = FontWeight.SemiBold)) { append(text.substring(i, i + match.length)) }
            at = i + match.length
        }
        append(text.substring(at))
    }
    Text(marked, modifier, style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/**
 * A row of a tree (`.r` at 48 dp): indent, a chevron for a node that opens or the kind's icon, the name,
 * a mono `.ty` label on the right, and an optional trailing action that sits in the row's end padding.
 */
@Composable
fun TreeRow(
    name: String,
    indent: Dp,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    open: Boolean? = null,
    label: String? = null,
    bold: Boolean = false,
    dim: Boolean = false,
    match: String = "",
    onClick: (() -> Unit)? = null,
    second: (@Composable () -> Unit)? = null,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val c = Dl.colors
    val state = open?.let { stringResource(if (it) R.string.tree_expanded else R.string.tree_collapsed) }
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .then(if (state != null) Modifier.semantics { stateDescription = state } else Modifier)
            .padding(start = indent, end = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // One chevron, turned a quarter when the node is open.
        if (open != null) {
            val turn by animateFloatAsState(if (open) 90f else 0f, Motion.enter(), label = "chevron")
            Icon(DlIcons.ChevronRight, null, Modifier.size(20.dp).rotate(turn), tint = c.tx3)
        } else icon?.let { Icon(it, null, Modifier.size(20.dp), tint = c.tx3) }
        Column(Modifier.weight(1f).padding(vertical = if (second != null) 6.dp else 0.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                val style = if (bold) Dl.type.button else Dl.type.body
                Highlighted(name, match, style, if (dim) c.tx2 else c.tx, Modifier.weight(1f))
                label?.let { Text(it, style = Dl.type.monoSmall, color = c.tx3, maxLines = 1, modifier = Modifier.padding(end = 12.dp)) }
            }
            second?.invoke()
        }
        trailing()
    }
}

/** `.wf`: the 40 dp `where` field of a table; the keyboard's action applies it. */
@Composable
fun WhereField(value: String, onChange: (String) -> Unit, onApply: () -> Unit, label: String, prefix: String, modifier: Modifier = Modifier, invalid: Boolean = false) {
    val c = Dl.colors
    val shape = RoundedCornerShape(6.dp)
    BasicTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        textStyle = Dl.type.grid.copy(color = c.tx),
        cursorBrush = SolidColor(c.blue),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
        keyboardActions = KeyboardActions(onSearch = { onApply() }),
        modifier = modifier.semantics { contentDescription = label },
        decorationBox = { inner ->
            Row(
                Modifier.height(40.dp).clip(shape).background(c.bg).border(1.dp, if (invalid) c.danger else c.line2, shape).padding(horizontal = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(prefix, style = Dl.type.small, color = c.tx3)
                Box(Modifier.weight(1f)) { inner() }
            }
        },
    )
}

/** `.sql`: a bordered mono box that scrolls when its text is taller than [maxHeight]. */
@Composable
fun CodeBox(text: AnnotatedString, label: String, modifier: Modifier = Modifier, maxHeight: Dp = 420.dp) {
    val c = Dl.colors
    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier
            .fillMaxWidth()
            .heightIn(max = maxHeight)
            .clip(shape)
            .background(c.bg)
            .border(1.dp, c.line, shape)
            .verticalScroll(rememberScrollState())
            .semantics { contentDescription = label }
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) { Text(text, style = Dl.type.codeBox, color = c.tx) }
}

private val jsonToken = Regex(""""(?:[^"\\]|\\.)*"(\s*:)?|-?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?|\btrue\b|\bfalse\b|\bnull\b""")

/** Pretty JSON coloured as the canvas draws it: strings `.s`, numbers `.n`, true / false / null `.k`; keys plain. */
fun jsonColours(json: String, c: DeadlockColors): AnnotatedString = buildAnnotatedString {
    var at = 0
    for (m in jsonToken.findAll(json)) {
        append(json.substring(at, m.range.first))
        val t = m.value
        val style = when {
            t.startsWith("\"") && m.groupValues[1].isNotEmpty() -> null // a key
            t.startsWith("\"") -> SpanStyle(color = c.ok)
            t[0] == '-' || t[0].isDigit() -> SpanStyle(color = c.warn)
            else -> SpanStyle(color = c.link, fontWeight = FontWeight.Medium)
        }
        if (style == null) append(t) else withStyle(style) { append(t) }
        at = m.range.last + 1
    }
    append(json.substring(at))
}

/** A short confirmation ("Copied") floating above the bottom of the screen; it rises in and fades out when [text] goes. */
@Composable
fun Notice(text: String?, modifier: Modifier = Modifier) {
    val c = Dl.colors
    val shape = RoundedCornerShape(8.dp)
    val shown = remember { arrayOf(text) } // what to draw while it fades out
    if (text != null) shown[0] = text
    AnimatedVisibility(
        text != null, modifier,
        enter = fadeIn(Motion.enter()) + slideInVertically(Motion.enter()) { it / 2 },
        exit = fadeOut(Motion.exit(Motion.Base)),
    ) {
        Box(
            Modifier
                .shadow(8.dp, shape)
                .clip(shape)
                .background(c.tx)
                .semantics { liveRegion = LiveRegionMode.Polite }
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) { Text(shown[0].orEmpty(), style = Dl.type.band.copy(fontWeight = FontWeight.Medium), color = c.bg) }
    }
}
