package io.github.lamka02sk.deadlock.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.foundation.Image
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.lamka02sk.deadlock.R
import io.github.lamka02sk.deadlock.ui.theme.Dl

/** True while the computer is away: every app bar then shows the reconnecting band under itself. */
val LocalReconnecting = compositionLocalOf { false }

/** The project's connection names by id: a tab keeps the id, the screens show the name. */
val LocalConnectionNames = compositionLocalOf { emptyMap<String, String>() }

/** The name of the connection [id], or the id while the list is not loaded. */
@Composable
fun connectionName(id: String): String = LocalConnectionNames.current[id] ?: id

// The canvas draws a 32 dp status bar and a 20 dp gesture bar; on a phone the real insets are used when larger.
val TopInset = WindowInsets(top = 32.dp)
val BottomInset = WindowInsets(bottom = 20.dp)

@Composable
fun Modifier.statusBarSpace(): Modifier = windowInsetsPadding(WindowInsets.statusBars.union(TopInset))
@Composable
fun Modifier.navBarSpace(): Modifier = windowInsetsPadding(WindowInsets.navigationBars.union(BottomInset))

/** The screen's background with the keyboard pushed out of the way. */
@Composable
fun Page(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxSize().background(Dl.colors.bg).imePadding(), content = content)
}

/** `.bar`: back or nothing, title and subtitle, icon actions, the tab counter; then the reconnecting band when away. */
@Composable
fun AppBar(
    title: String,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    backLabel: String = stringResource(R.string.back),
    backIcon: ImageVector = DlIcons.Back,
    onTitle: (() -> Unit)? = null,
    titleLabel: String? = null,
    tabs: Int? = null,
    onTabs: () -> Unit = {},
    titleTrailing: @Composable RowScope.() -> Unit = {},
    subtitleTrailing: @Composable RowScope.() -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
) {
    val c = Dl.colors
    Column {
        Row(
            Modifier
                .fillMaxWidth()
                .background(c.panel)
                .statusBarSpace()
                .heightIn(min = 64.dp)
                .padding(start = if (onBack == null) 12.dp else 4.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            onBack?.let { DlIconButton(backIcon, backLabel, it) }
            Column(
                Modifier
                    .weight(1f)
                    .padding(horizontal = 4.dp)
                    .then(
                        if (onTitle != null) Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(role = Role.Button, onClick = onTitle)
                            .semantics(mergeDescendants = true) { titleLabel?.let { contentDescription = it } }
                        else Modifier
                    ),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        title, Modifier.weight(1f, fill = false).semantics { heading() }, style = Dl.type.title, color = c.tx,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    titleTrailing()
                }
                subtitle?.let {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(it, Modifier.weight(1f, fill = false), style = Dl.type.small, color = c.tx2, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (onTitle != null) Icon(DlIcons.ChevronDown, null, Modifier.size(16.dp), tint = c.tx2)
                        subtitleTrailing()
                    }
                }
            }
            actions()
            tabs?.let { TabCounter(it, onTabs) }
        }
        Divider()
        AnimatedVisibility(
            LocalReconnecting.current,
            enter = expandVertically(Motion.enter()) + fadeIn(Motion.enter()),
            exit = shrinkVertically(Motion.exit()) + fadeOut(Motion.exit()),
        ) { ReconnectingBand(stringResource(R.string.reconnecting)) }
    }
}

/** Opens Open tabs; shows how many there are. */
@Composable
fun TabCounter(count: Int, onClick: () -> Unit) {
    val label = stringResource(R.string.open_tabs_count, count)
    Box(
        Modifier
            .size(48.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { TabCount(count, Dl.colors.tx2) }
}

enum class Root { Connections, Files, History, Settings }

/** `.nav`: the four roots; the current one has the `--sel` pill. */
@Composable
fun BottomNav(current: Root, onSelect: (Root) -> Unit) {
    // While typing (a search, a rename) the keyboard has the bottom: the bar does not ride on top of it.
    if (WindowInsets.ime.getBottom(LocalDensity.current) > 0) return
    val c = Dl.colors
    val items = listOf(
        Triple(Root.Connections, DlIcons.Database, R.string.nav_connections),
        Triple(Root.Files, DlIcons.Folder, R.string.nav_files),
        Triple(Root.History, DlIcons.History, R.string.nav_history),
        Triple(Root.Settings, DlIcons.Settings, R.string.nav_settings),
    )
    Column(Modifier.background(c.panel)) {
        Divider()
        // Each item fills the whole bar, the system inset included; only its content keeps clear of it.
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(horizontal = 8.dp)) {
            for ((root, icon, text) in items) {
                val on = root == current
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clickable(role = Role.Tab) { onSelect(root) }
                        .semantics { selected = on }
                        .windowInsetsPadding(WindowInsets.navigationBars)
                        .heightIn(min = 64.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
                ) {
                    Box(
                        Modifier.width(56.dp).height(28.dp).clip(RoundedCornerShape(8.dp)).background(animated(if (on) c.sel else c.sel.copy(alpha = 0f))),
                        contentAlignment = Alignment.Center,
                    ) { Icon(icon, null, Modifier.size(20.dp), tint = animated(if (on) c.link else c.tx2)) }
                    Text(stringResource(text), style = Dl.type.navLabel, color = animated(if (on) c.tx else c.tx2))
                }
            }
        }
    }
}

/** `.bbar`: the fixed bottom bar of a screen (Pair, Open tabs). */
@Composable
fun BottomBar(content: @Composable RowScope.() -> Unit) {
    Column(Modifier.background(Dl.colors.panel)) {
        Divider()
        Row(
            Modifier.fillMaxWidth().navBarSpace().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
}

/** `.fab`: 56 dp, radius 14, blue; with [text] it widens to icon and label (Run, Stop), in [color]. */
@Composable
fun Fab(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    text: String? = null,
    color: Color = Dl.colors.blue,
    enabled: Boolean = true,
) {
    val shape = RoundedCornerShape(14.dp)
    val source = remember { MutableInteractionSource() }
    Row(
        modifier
            .pressScale(source, 0.94f)
            .alpha(if (enabled) 1f else 0.38f)
            .heightIn(min = 56.dp)
            .widthIn(min = 56.dp)
            .shadow(8.dp, shape)
            .clip(shape)
            .background(animated(color)) // Run turning into Stop
            .clickable(source, LocalIndication.current, enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = label }
            .animateContentSize(Motion.enter())
            .padding(horizontal = if (text != null) 18.dp else 0.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = Color.White)
        text?.let { Text(it, style = Dl.type.buttonLarge, color = Color.White) }
    }
}

/** `.dlg`: scrim and a centred card, drawn in the screen so it shows in screenshots; back dismisses it. */
@Composable
fun DlDialog(
    title: String,
    onDismiss: () -> Unit,
    actions: @Composable RowScope.() -> Unit,
    titleTrailing: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit = {},
) {
    val entrance = rememberEntrance(onDismiss)
    val scrim = Dl.colors.scrim
    BackHandler(onBack = entrance::dismiss)
    Box(
        Modifier
            .fillMaxSize()
            .drawBehind { drawRect(scrim, alpha = entrance.progress) }
            .clickable(remember { MutableInteractionSource() }, null, onClick = entrance::dismiss)
            .imePadding(),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .padding(horizontal = 24.dp)
                .fillMaxWidth()
                .graphicsLayer {
                    val p = entrance.progress
                    alpha = p
                    scaleX = 0.92f + 0.08f * p
                    scaleY = scaleX
                }
                .shadow(20.dp, RoundedCornerShape(12.dp))
                .clip(RoundedCornerShape(12.dp))
                .background(Dl.colors.raise)
                .clickable(remember { MutableInteractionSource() }, null) {} // taps inside stay inside
                .semantics { paneTitle = title }
                .padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f, fill = false).semantics { heading() }, style = Dl.type.dialogTitle, color = Dl.colors.tx)
                titleTrailing()
            }
            content()
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), content = actions)
        }
    }
}

/** `.sheet`: scrim, rounded top, grab handle and a 16/24 title; [icon] and [trailing] sit beside the title (`.sh`). */
@Composable
fun BottomSheet(
    title: String,
    onDismiss: () -> Unit,
    icon: ImageVector? = null,
    titleStyle: TextStyle = Dl.type.sheetTitle,
    subtitle: String? = null,
    trailing: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val entrance = rememberEntrance(onDismiss)
    val scrim = Dl.colors.scrim
    // How far the handle has been dragged down; let go past a third of the way, or with a flick, it closes.
    var pulled by remember { mutableFloatStateOf(0f) }
    val height = remember { floatArrayOf(0f) }
    val pull = Modifier.draggable(
        rememberDraggableState { pulled = (pulled + it).coerceAtLeast(0f) },
        Orientation.Vertical,
        onDragStopped = { velocity ->
            if (pulled > height[0] / 3 || velocity > 1200f) entrance.dismiss()
            else animate(pulled, 0f, animationSpec = spring(stiffness = 500f)) { v, _ -> pulled = v }
        },
    )
    BackHandler(onBack = entrance::dismiss)
    Box(
        Modifier
            .fillMaxSize()
            .drawBehind { drawRect(scrim, alpha = entrance.progress) }
            .clickable(remember { MutableInteractionSource() }, null, onClick = entrance::dismiss)
            .imePadding(), // the record sheet's fields stay above the keyboard
        contentAlignment = Alignment.BottomCenter,
    ) {
        val shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
        Column(
            Modifier
                .fillMaxWidth()
                .graphicsLayer {
                    height[0] = size.height
                    translationY = pulled + (1f - entrance.progress) * (size.height - pulled)
                }
                .shadow(12.dp, shape)
                .clip(shape)
                .background(Dl.colors.raise)
                .clickable(remember { MutableInteractionSource() }, null) {}
                .semantics { paneTitle = title }
                .navBarSpace()
                .padding(bottom = 4.dp),
        ) {
            Box(Modifier.fillMaxWidth().then(pull), contentAlignment = Alignment.Center) {
                Box(Modifier.padding(top = 8.dp, bottom = 6.dp).size(32.dp, 4.dp).clip(RoundedCornerShape(2.dp)).background(Dl.colors.line2))
            }
            Row(
                Modifier.fillMaxWidth().then(pull).heightIn(min = 48.dp).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                icon?.let { Icon(it, null, Modifier.size(20.dp), tint = Dl.colors.tx3) }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(title, Modifier.semantics { heading() }, style = titleStyle, color = Dl.colors.tx, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    subtitle?.let { Text(it, style = Dl.type.small, color = Dl.colors.tx3, maxLines = 1) }
                }
                trailing()
            }
            content()
        }
    }
}

private val Logo = ImageVector.Builder("logo", 48.dp, 48.dp, 64f, 64f).apply {
    val round = { p: String, color: Color, w: Float ->
        addPath(addPathNodes(p), stroke = SolidColor(color), strokeLineWidth = w, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
    }
    addPath(addPathNodes("M15 0h34a15 15 0 0 1 15 15v34a15 15 0 0 1-15 15H15A15 15 0 0 1 0 49V15A15 15 0 0 1 15 0z"), fill = SolidColor(Color(0xFF0A0A0A)))
    addPath(
        addPathNodes("M15 .75h34a14.25 14.25 0 0 1 14.25 14.25v34a14.25 14.25 0 0 1-14.25 14.25H15A14.25 14.25 0 0 1 .75 49V15A14.25 14.25 0 0 1 15 .75z"),
        stroke = SolidColor(Color.White), strokeAlpha = 0.16f, strokeLineWidth = 1.5f,
    )
    round("M13 32H51M34 32L51 19M34 32L51 45", Color.White, 5f)
    round("M22 23V41", Color(0xFF3B82F6), 5f)
}.build()

/** The 48 dp app mark at the top of Pair and Open a project. */
@Composable
fun AppLogo(modifier: Modifier = Modifier) {
    Image(rememberVectorPainter(Logo), stringResource(R.string.app_name), modifier.size(48.dp))
}
