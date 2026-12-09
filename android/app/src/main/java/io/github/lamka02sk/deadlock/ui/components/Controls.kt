package io.github.lamka02sk.deadlock.ui.components

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import io.github.lamka02sk.deadlock.R
import io.github.lamka02sk.deadlock.ui.theme.DestructiveFill
import io.github.lamka02sk.deadlock.ui.theme.Dl

enum class ButtonKind { Primary, Outlined, Text, Destructive, DestructiveOutlined, DestructiveText }

/** `.b` and its variants: primary `bp`, outlined `bo`, text `b`, destructive `bd`, destructive outlined `bo bt`, destructive text `b bt`. */
@Composable
fun DlButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: ButtonKind = ButtonKind.Primary,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    busy: Boolean = false,
    large: Boolean = false,
    height: Dp = if (large) 48.dp else 40.dp,
) {
    val c = Dl.colors
    val (bg, fg, border) = when (kind) {
        ButtonKind.Primary -> Triple(c.blue, Color.White, Color.Transparent)
        ButtonKind.Outlined -> Triple(Color.Transparent, c.tx, c.line2)
        ButtonKind.Text -> Triple(Color.Transparent, c.link, Color.Transparent)
        ButtonKind.Destructive -> Triple(DestructiveFill, Color.White, Color.Transparent)
        ButtonKind.DestructiveOutlined -> Triple(Color.Transparent, c.danger, c.line2)
        ButtonKind.DestructiveText -> Triple(Color.Transparent, c.danger, Color.Transparent)
    }
    val shape = RoundedCornerShape(8.dp)
    val source = remember { MutableInteractionSource() }
    Row(
        modifier
            .pressScale(source)
            .alpha(if (enabled) 1f else 0.38f)
            .heightIn(min = height)
            .clip(shape)
            .background(bg)
            .border(1.dp, border, shape)
            .clickable(source, LocalIndication.current, enabled = enabled && !busy, role = Role.Button, onClick = onClick)
            .padding(horizontal = if (large) 20.dp else 14.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (busy) Spinner(tint = fg) else icon?.let { Icon(it, null, Modifier.size(20.dp), tint = fg) }
        Text(text, style = if (large) Dl.type.buttonLarge else Dl.type.button, color = fg, maxLines = 1)
    }
}

/** 48×48 touch target with a 20 dp glyph; [label] is the canvas's aria-label. */
@Composable
fun DlIconButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = Dl.colors.tx2,
    enabled: Boolean = true,
) {
    Box(
        modifier
            .size(48.dp)
            .alpha(if (enabled) 1f else 0.38f)
            .clip(RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, Modifier.size(20.dp), tint = tint) }
}

/** `.pill`: PROD is amber, everything else neutral. */
@Composable
fun Pill(text: String, prod: Boolean = false, color: Color? = null) {
    val c = Dl.colors
    val shape = RoundedCornerShape(4.dp)
    Box(
        Modifier
            .heightIn(min = 20.dp)
            .clip(shape)
            .background(if (prod) c.warnBg else Color.Transparent)
            .border(1.dp, if (prod) c.warnLine else c.line2, shape)
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = Dl.type.pill, color = color ?: if (prod) c.warn else c.tx2, maxLines = 1) }
}

/** The environment pill of a connection: production is PROD, staging STAGE, anything else none. */
@Composable
fun EnvPill(environment: String) {
    when (environment) {
        "production" -> Pill(stringResource(R.string.env_prod), prod = true)
        "staging" -> Pill(stringResource(R.string.env_stage))
    }
}

/** `.dot`: filled green when connected, hollow otherwise. */
@Composable
fun StatusDot(connected: Boolean, label: String? = null) {
    val c = Dl.colors
    Box(
        Modifier
            .size(8.dp)
            .clip(CircleShape)
            .then(if (connected) Modifier.background(c.ok) else Modifier.border(1.5.dp, c.tx3, CircleShape))
            .then(if (label != null) Modifier.semantics { contentDescription = label } else Modifier)
    )
}

/** `.cd`: a 6 dp change dot, grey for unsaved, amber for pending or unapplied. */
@Composable
fun ChangeDot(warn: Boolean, label: String) {
    Box(
        Modifier
            .size(6.dp)
            .clip(CircleShape)
            .background(if (warn) Dl.colors.warn else Dl.colors.tx3)
            .semantics { contentDescription = label }
    )
}

@Composable
fun Spinner(tint: Color = Dl.colors.link, size: Dp = 16.dp, modifier: Modifier = Modifier) {
    val turn by rememberInfiniteTransition("spin").animateFloat(
        0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Restart), "turn",
    )
    Icon(DlIcons.Spinner, null, modifier.size(size).rotate(turn), tint = tint)
}

@Composable
fun Hint(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = Dl.type.small, color = Dl.colors.tx3)
}

/** `.hd`: a section heading with an optional trailing action. */
@Composable
fun SectionHeader(title: String, modifier: Modifier = Modifier, action: @Composable RowScope.() -> Unit = {}) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 16.dp, end = 6.dp, top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f).semantics { heading() }, style = Dl.type.section, color = Dl.colors.tx)
        action()
    }
}

/** `.err`: a danger line with the alert icon, under the field it is about. */
@Composable
fun ErrorLine(text: String, modifier: Modifier = Modifier) {
    Row(
        modifier.semantics { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(DlIcons.Alert, null, Modifier.padding(top = 1.dp).size(16.dp), tint = Dl.colors.danger)
        Text(text, style = Dl.type.band.copy(fontWeight = FontWeight.Medium), color = Dl.colors.danger)
    }
}

enum class BandKind { Warning, Danger, Done, Neutral }

/** `.band`: amber warning box, or the red `.band.bad`. */
@Composable
fun Band(text: String, modifier: Modifier = Modifier, kind: BandKind = BandKind.Warning, icon: ImageVector = DlIcons.Alert) {
    val c = Dl.colors
    val (fg, bg, border) = when (kind) {
        BandKind.Warning -> Triple(c.warn, c.warnBg, c.warnLine)
        // color-mix(danger 7 %, bg) and a 32 % danger border
        BandKind.Danger -> Triple(c.danger, mix(c.danger, c.bg, 0.07f), c.danger.copy(alpha = 0.32f))
        BandKind.Done -> Triple(c.ok, mix(c.ok, c.bg, 0.07f), c.ok.copy(alpha = 0.32f))
        BandKind.Neutral -> Triple(c.tx2, c.panel, c.line2)
    }
    val shape = RoundedCornerShape(6.dp)
    Row(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(bg)
            .border(1.dp, border, shape)
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(icon, null, Modifier.size(20.dp).padding(top = 0.dp), tint = fg)
        Text(text, style = Dl.type.band, color = fg)
    }
}

private fun mix(a: Color, b: Color, t: Float) = Color(
    red = a.red * t + b.red * (1 - t),
    green = a.green * t + b.green * (1 - t),
    blue = a.blue * t + b.blue * (1 - t),
)

/** The band under the app bar while the computer is away. */
@Composable
fun ReconnectingBand(text: String) {
    val c = Dl.colors
    Column {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 40.dp)
                .background(c.warnBg)
                .padding(horizontal = 16.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spinner(tint = c.warn)
            Text(text, style = Dl.type.band.copy(fontWeight = FontWeight.Medium), color = c.warn)
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.warnLine))
    }
}

/** `.fl` label + 48 dp `.in` input + hint or error. */
@Composable
fun DlTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    hint: String? = null,
    error: String? = null,
    invalid: Boolean = error != null,
    mono: Boolean = false,
    password: Boolean = false,
    enabled: Boolean = true,
    keyboardType: KeyboardType = KeyboardType.Text,
    height: Dp = 48.dp,
    textStyle: TextStyle = if (mono) Dl.type.monoInput else Dl.type.input,
    textAlign: TextAlign = TextAlign.Start,
    changed: Boolean = false,
    showLabel: Boolean = true,
    lines: Int = 1,
) {
    val c = Dl.colors
    val shape = RoundedCornerShape(6.dp)
    val line = animated(if (invalid) c.danger else c.line2)
    Column(modifier.animateContentSize(Motion.enter()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (showLabel) FieldLabel(label, changed)
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            enabled = enabled,
            singleLine = lines == 1,
            minLines = lines,
            textStyle = textStyle.copy(color = if (enabled) c.tx else c.tx3, textAlign = textAlign),
            cursorBrush = SolidColor(c.blue),
            visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else keyboardType),
            modifier = Modifier
                .fillMaxWidth()
                .semantics {
                    contentDescription = label
                    if (invalid) error(error ?: label)
                },
            decorationBox = { inner ->
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = height)
                        .clip(shape)
                        .background(if (enabled) c.bg else c.panel)
                        .border(1.dp, line, shape)
                        .padding(horizontal = 12.dp, vertical = if (lines > 1) 12.dp else 0.dp),
                    contentAlignment = if (lines > 1) Alignment.TopStart else Alignment.CenterStart,
                ) {
                    if (value.isEmpty() && placeholder.isNotEmpty()) {
                        Text(placeholder, Modifier.fillMaxWidth(), style = textStyle.copy(textAlign = textAlign), color = c.tx3)
                    }
                    Box(Modifier.fillMaxWidth(), propagateMinConstraints = true) { inner() } // full width, so textAlign works
                }
            },
        )
        when {
            error != null -> ErrorLine(error)
            hint != null -> Hint(hint)
        }
    }
}

/** `.lb`: a field's label, with the amber change dot when the value differs from what the database has. */
@Composable
fun FieldLabel(label: String, changed: Boolean = false) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = Dl.type.label, color = Dl.colors.tx2)
        if (changed) ChangeDot(true, stringResource(R.string.field_changed))
    }
}

/** `.cb`: an 18 dp box and its text, 40 dp tall. */
@Composable
fun CheckBox(text: String, checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val c = Dl.colors
    val shape = RoundedCornerShape(3.dp)
    Row(
        modifier
            .heightIn(min = 40.dp)
            .alpha(if (enabled) 1f else 0.38f)
            .toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val tick by animateFloatAsState(if (checked) 1f else 0f, Motion.enter(Motion.Fast), label = "tick")
        Box(
            Modifier.size(18.dp).clip(shape).background(animated(if (checked) c.blue else c.blue.copy(alpha = 0f)))
                .border(2.dp, animated(if (checked) c.blue else c.tx3), shape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                DlIcons.Check, null,
                Modifier.size(14.dp).graphicsLayer {
                    alpha = tick
                    scaleX = 0.5f + 0.5f * tick
                    scaleY = scaleX
                },
                tint = Color.White,
            )
        }
        Text(text, style = Dl.type.body, color = c.tx)
    }
}

/** `.set`: title and hint on the left, a 52×32 switch on the right. */
@Composable
fun SwitchRow(
    title: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    hint: String? = null,
    enabled: Boolean = true,
) {
    val c = Dl.colors
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = Dl.type.body, color = if (enabled) c.tx else c.tx3)
            hint?.let { Hint(it) }
        }
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            enabled = enabled,
            modifier = Modifier.semantics { contentDescription = title },
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White, checkedTrackColor = c.blue, checkedBorderColor = c.blue,
                uncheckedThumbColor = c.tx3, uncheckedTrackColor = c.hover, uncheckedBorderColor = c.line2,
                disabledCheckedThumbColor = Color.White, disabledCheckedTrackColor = c.blue.copy(alpha = 0.38f),
                disabledCheckedBorderColor = Color.Transparent,
                disabledUncheckedThumbColor = c.tx3.copy(alpha = 0.38f), disabledUncheckedTrackColor = c.hover,
                disabledUncheckedBorderColor = c.line2.copy(alpha = 0.38f),
            ),
        )
    }
}

/** `.seg`: one row of equal buttons, the chosen one in `--sel`. */
@Composable
fun Segmented(
    label: String,
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    hint: String? = null,
    enabled: Boolean = true,
) {
    val c = Dl.colors
    val shape = RoundedCornerShape(8.dp)
    Column(modifier.alpha(if (enabled) 1f else 0.38f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = Dl.type.label, color = c.tx2)
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).clip(shape).border(1.dp, c.line2, shape)) {
            options.forEachIndexed { i, text ->
                if (i > 0) Box(Modifier.width(1.dp).fillMaxHeight().background(c.line2))
                val on = i == selected
                Box(
                    Modifier
                        .weight(1f)
                        .heightIn(min = 40.dp) // Compose widens the touch area of a smaller clickable to 48 dp
                        .background(animated(if (on) c.sel else c.sel.copy(alpha = 0f)))
                        .clickable(enabled = enabled, role = Role.Button) { onSelect(i) }
                        .semantics { this.selected = on }
                        .padding(horizontal = 4.dp),
                    contentAlignment = Alignment.Center,
                ) { Text(text, style = Dl.type.chip, color = animated(if (on) c.link else c.tx2), maxLines = 1) }
            }
        }
        hint?.let { Hint(it) }
    }
}

/** `.sl`: an input-looking box with a chevron that opens a menu of [options]. */
@Composable
fun Select(
    label: String,
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    mono: Boolean = false,
    changed: Boolean = false,
    showLabel: Boolean = true,
    hint: String? = null,
) {
    val c = Dl.colors
    val shape = RoundedCornerShape(6.dp)
    var open by remember { mutableStateOf(false) }
    val style = if (mono) Dl.type.monoInput else Dl.type.input
    val shown = options.getOrNull(selected).orEmpty()
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (showLabel) FieldLabel(label, changed)
        Box {
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(shape)
                    .background(if (enabled) c.bg else c.panel)
                    .border(1.dp, c.line2, shape)
                    .clickable(enabled = enabled, role = Role.DropdownList) { open = true }
                    .semantics { contentDescription = "$label, $shown" }
                    .padding(start = 12.dp, end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(shown, Modifier.weight(1f), style = style, color = if (enabled) c.tx else c.tx3, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(DlIcons.ChevronDown, null, Modifier.size(20.dp), tint = c.tx3)
            }
            DropdownMenu(open, { open = false }, containerColor = c.raise) {
                options.forEachIndexed { i, text ->
                    DropdownMenuItem(
                        text = { Text(text, style = if (mono) Dl.type.mono else Dl.type.body, color = c.tx) },
                        onClick = { open = false; onSelect(i) },
                    )
                }
            }
        }
        hint?.let { Text(it, style = Dl.type.monoSmall, color = c.tx3, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}

/** A full-width list row: `.r` (48), `.r.c` (52) or `.r.tall` (64), with the bottom hairline of `.line`. */
@Composable
fun ListRow(
    modifier: Modifier = Modifier,
    minHeight: Dp = 64.dp,
    onClick: (() -> Unit)? = null,
    selected: Boolean = false,
    divider: Boolean = true,
    clickLabel: String? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val c = Dl.colors
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = minHeight)
                .background(animated(if (selected) c.sel else c.sel.copy(alpha = 0f)))
                .then(if (onClick != null) Modifier.clickable(onClickLabel = clickLabel, role = Role.Button, onClick = onClick) else Modifier)
                .padding(start = 16.dp, end = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
        if (divider) Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
    }
}

/** `.two`: primary line over a secondary line. */
@Composable
fun RowScope.TwoLines(top: @Composable RowScope.() -> Unit, bottom: @Composable RowScope.() -> Unit) {
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = top)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = bottom)
    }
}

@Composable
fun RowIcon(icon: ImageVector, tint: Color = Dl.colors.tx3) {
    Icon(icon, null, Modifier.size(20.dp), tint = tint)
}

@Composable
fun Ellipsized(text: String, style: TextStyle, color: Color, modifier: Modifier = Modifier) {
    Text(text, modifier, style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
fun Divider() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(Dl.colors.line))
}

/** The tab counter's 22 dp square. */
@Composable
internal fun TabCount(n: Int, tint: Color) {
    Box(
        Modifier.defaultMinSize(22.dp, 22.dp).border(BorderStroke(1.5.dp, tint), RoundedCornerShape(5.dp)).padding(horizontal = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            n.toString(),
            style = Dl.type.pill.copy(fontWeight = FontWeight.SemiBold),
            color = tint,
        )
    }
}
