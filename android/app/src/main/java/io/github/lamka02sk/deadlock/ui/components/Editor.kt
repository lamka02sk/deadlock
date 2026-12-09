package io.github.lamka02sk.deadlock.ui.components

import io.github.lamka02sk.deadlock.R
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Alignment
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.clickable
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.lamka02sk.deadlock.app.BlockStates
import io.github.lamka02sk.deadlock.app.Lex
import io.github.lamka02sk.deadlock.app.SqlSyntax
import io.github.lamka02sk.deadlock.app.Tok
import io.github.lamka02sk.deadlock.app.lex
import io.github.lamka02sk.deadlock.app.lineOf
import io.github.lamka02sk.deadlock.app.lineStarts
import io.github.lamka02sk.deadlock.ui.theme.DeadlockColors
import io.github.lamka02sk.deadlock.ui.theme.Dl
import kotlin.math.roundToInt

// The SQL editor (`.ed`): a BasicTextField with line numbers, the current line and colour drawn around it.

/** Lines coloured at a time: the block the screen is in and one on each side. */
const val COLOUR_BLOCK = 100

// Redis: the command (a line's first word) and other upper-case words such as MATCH and COUNT.
private val redisToken = Regex(
    """'(?:[^'\\]|\\.)*'|"(?:[^"\\]|\\.)*"|(?<![\w:.])\d+(?![\w:])|(?m)^[ \t]*[A-Za-z]+\b|\b[A-Z]{2,}\b""",
)

private fun tokenStyle(t: Tok, c: DeadlockColors) = when (t) {
    Tok.Comment -> SpanStyle(color = c.tx3, fontStyle = FontStyle.Italic)
    Tok.Str -> SpanStyle(color = c.ok)
    Tok.Number -> SpanStyle(color = c.warn)
    Tok.Keyword -> SpanStyle(color = c.link, fontWeight = FontWeight.Medium)
}

/**
 * [text] with SQL (or Redis, when [redis]) colours on [lines] only, as the canvas colours them: keywords `.k`,
 * strings `.s`, numbers `.n`, comments `.cm`. The rest stays plain, so a long buffer costs only what is shown.
 * [states] knows what is open where [lines] start (a comment or string from above); without it, nothing is.
 */
fun colourLines(
    text: String,
    lines: IntRange,
    c: DeadlockColors,
    redis: Boolean = false,
    syntax: SqlSyntax = SqlSyntax.Default,
    states: BlockStates? = null,
): AnnotatedString {
    val starts = lineStarts(text)
    val first = lines.first.coerceIn(0, starts.size - 1)
    val last = lines.last.coerceIn(first, starts.size - 1)
    val from = starts[first]
    val to = if (last + 1 < starts.size) starts[last + 1] else text.length
    val b = AnnotatedString.Builder(text)
    if (redis) {
        for (m in redisToken.findAll(text.substring(from, to))) {
            val t = m.value.trimStart()
            val start = from + m.range.last + 1 - t.length
            val tok = when {
                t.startsWith("'") || t.startsWith("\"") -> Tok.Str
                t[0].isDigit() -> Tok.Number
                else -> Tok.Keyword
            }
            b.addStyle(tokenStyle(tok, c), start, from + m.range.last + 1)
        }
    } else {
        // The window starts on a block boundary (colourWindow); other ranges start in code.
        val start = if (states != null && first % COLOUR_BLOCK == 0) states.at(text, starts, first / COLOUR_BLOCK) else Lex.Code
        lex(text, from, to, start, syntax) { tok, s, e -> if (e > s) b.addStyle(tokenStyle(tok, c), s, e) }
    }
    return b.toAnnotatedString()
}

/** SQL as the canvas's `.sql` box colours it. */
fun sqlColours(sql: String, c: DeadlockColors, syntax: SqlSyntax = SqlSyntax.Default): AnnotatedString =
    colourLines(sql, 0..Int.MAX_VALUE, c, syntax = syntax)

/** The editor's colour on [lines]; equal transformations are not run again. [states] belongs to one editor. */
data class SqlTransformation(
    val colors: DeadlockColors,
    val lines: IntRange,
    val redis: Boolean,
    val syntax: SqlSyntax,
    val states: BlockStates,
) : VisualTransformation {
    override fun filter(text: AnnotatedString) =
        TransformedText(colourLines(text.text, lines, colors, redis, syntax, states), OffsetMapping.Identity)
}

/** The lines coloured while line [top] is at the top of the screen: its block and the blocks around it. */
fun colourWindow(top: Int): IntRange {
    val block = top / COLOUR_BLOCK
    return ((block - 1) * COLOUR_BLOCK).coerceAtLeast(0) until (block + 2) * COLOUR_BLOCK
}

private val GutterWidth = 38.dp

/** The run buttons' column, left of the line numbers. */
private val RunWidth = 18.dp
private const val DIGIT_EM = 0.6f // JetBrains Mono's advance
private val EditorPad = 10.dp

/** The line height for editor text size [size] px: the canvas's 22 at 13. */
fun editorLineHeight(size: Int) = (size * 22f / 13f).roundToInt()

/**
 * The line-numbered mono editor. [scroll] is the vertical scroll the editor sits at the top of; it decides
 * which lines get colour and numbers. Without [wrap] long lines scroll sideways, the numbers staying put.
 */
@Composable
fun SqlEditor(
    value: TextFieldValue,
    onChange: (TextFieldValue) -> Unit,
    size: Int,
    wrap: Boolean,
    scroll: ScrollState,
    label: String,
    modifier: Modifier = Modifier,
    redis: Boolean = false,
    readOnly: Boolean = false,
    syntax: SqlSyntax = SqlSyntax.Default,
    /** Where each statement starts; with [onRunAt] a green run button sits beside each, as on the desktop. */
    statements: List<Int> = emptyList(),
    onRunAt: ((Int) -> Unit)? = null,
) {
    val c = Dl.colors
    val lineHeight = editorLineHeight(size).sp
    val style = Dl.type.mono.copy(fontSize = size.sp, lineHeight = lineHeight, color = c.tx)
    val numberStyle = Dl.type.mono.copy(fontSize = size.sp, lineHeight = lineHeight)
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val starts = remember(value.text) { lineStarts(value.text) }
    val currentStarts by rememberUpdatedState(starts)
    val measurer = rememberTextMeasurer()
    val sideways = rememberScrollState()
    // The top visible line, in blocks only: scrolling inside a block keeps the transformation.
    val window by remember {
        derivedStateOf {
            val l = layout ?: return@derivedStateOf colourWindow(0)
            val visual = l.getLineForVerticalPosition(scroll.value.toFloat())
            colourWindow(lineOf(currentStarts, l.getLineStart(visual)))
        }
    }
    val states = remember(syntax) { BlockStates(syntax, COLOUR_BLOCK) }
    val transformation = remember(c, window, redis, states) { SqlTransformation(c, window, redis, syntax, states) }
    val caretLine = lineOf(starts, value.selection.start.coerceIn(0, value.text.length))
    // The canvas's 38 dp holds three digits; line 1 000 and on widen it by a digit's width each.
    val extra = (starts.size.toString().length - 3).coerceAtLeast(0)
    val runs = if (onRunAt != null) RunWidth else 0.dp
    val gutter = runs + GutterWidth + with(LocalDensity.current) { (numberStyle.fontSize * DIGIT_EM * extra).toDp() }

    BasicTextField(
        value = value,
        onValueChange = onChange,
        readOnly = readOnly,
        textStyle = style,
        cursorBrush = SolidColor(c.blue),
        visualTransformation = transformation,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
        onTextLayout = { layout = it },
        modifier = modifier.fillMaxWidth().semantics { contentDescription = label },
        decorationBox = { inner ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .drawBehind {
                        val l = layout ?: return@drawBehind
                        val pad = EditorPad.toPx()
                        val text = l.layoutInput.text.length
                        fun top(line: Int) = pad + l.getLineTop(l.getLineForOffset(starts[line].coerceAtMost(text)))
                        fun bottom(line: Int): Float {
                            val end = if (line + 1 < starts.size) starts[line + 1] - 1 else text
                            return pad + l.getLineBottom(l.getLineForOffset(end.coerceIn(0, text)))
                        }
                        if (caretLine < starts.size) {
                            drawRect(c.cur, Offset(0f, top(caretLine)), Size(this.size.width, bottom(caretLine) - top(caretLine)))
                        }
                        // Numbers for the visible lines only: a 5 000-line buffer draws a screenful.
                        val viewTop = scroll.value.toFloat()
                        val viewBottom = viewTop + (if (scroll.viewportSize > 0) scroll.viewportSize else this.size.height.toInt())
                        val firstVisual = l.getLineForVerticalPosition((viewTop - pad).coerceAtLeast(0f))
                        var line = lineOf(starts, l.getLineStart(firstVisual))
                        val right = gutter.toPx() - 10.dp.toPx()
                        while (line < starts.size) {
                            val visual = l.getLineForOffset(starts[line].coerceAtMost(text))
                            if (pad + l.getLineTop(visual) > viewBottom) break
                            val r = measurer.measure((line + 1).toString(), numberStyle)
                            // On the line's baseline, as the text field draws its text.
                            drawText(r, if (line == caretLine) c.tx else c.tx3, Offset(right - r.size.width, pad + l.getLineBaseline(visual) - r.firstBaseline))
                            line++
                        }
                    }
            ) {
                Box(Modifier.padding(start = gutter, top = EditorPad, bottom = EditorPad)) {
                    Box(if (wrap) Modifier else Modifier.horizontalScroll(sideways)) { inner() }
                }
                val l = layout
                if (onRunAt != null && l != null) {
                    val run = stringResource(R.string.query_run)
                    val pad = with(LocalDensity.current) { EditorPad.roundToPx() }
                    val length = l.layoutInput.text.length
                    statements.forEachIndexed { i, start ->
                        val line = l.getLineForOffset(start.coerceIn(0, length))
                        val height = with(LocalDensity.current) { (l.getLineBottom(line) - l.getLineTop(line)).toDp() }
                        Box(
                            Modifier
                                .offset { IntOffset(0, pad + l.getLineTop(line).roundToInt()) }
                                .size(RunWidth + 6.dp, height)
                                .clickable(role = Role.Button) { onRunAt(i) }
                                .semantics { contentDescription = "$run ${i + 1}" },
                            contentAlignment = Alignment.Center,
                        ) { Icon(DlIcons.Play, null, Modifier.size(14.dp), tint = c.ok) }
                    }
                }
            }
        },
    )
}
