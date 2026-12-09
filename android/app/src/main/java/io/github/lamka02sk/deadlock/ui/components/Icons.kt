package io.github.lamka02sk.deadlock.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** A circle as SVG path data, since `addPathNodes` only reads paths. */
private fun circle(cx: Float, cy: Float, r: Float) = "M${cx - r} ${cy}a$r $r 0 1 0 ${2 * r} 0a$r $r 0 1 0 ${-2 * r} 0"

private fun ellipse(cx: Float, cy: Float, rx: Float, ry: Float) =
    "M${cx - rx} ${cy}a$rx $ry 0 1 0 ${2 * rx} 0a$rx $ry 0 1 0 ${-2 * rx} 0"

/** A rectangle with corner radius [r], as SVG path data. */
private fun rect(x: Float, y: Float, w: Float, h: Float, r: Float) =
    "M${x + r} ${y}h${w - 2 * r}a$r $r 0 0 1 $r ${r}v${h - 2 * r}a$r $r 0 0 1 ${-r} ${r}h${-(w - 2 * r)}" +
        "a$r $r 0 0 1 ${-r} ${-r}v${-(h - 2 * r)}a$r $r 0 0 1 $r ${-r}z"

/** The canvas's line icons: 16×16 viewBox, stroke 1.5, round caps and joins. `faint` paths are drawn at 35 % (spinner track). */
private fun line(name: String, vararg paths: String, faint: String? = null) =
    ImageVector.Builder(name, 16.dp, 16.dp, 16f, 16f).apply {
        faint?.let { addPath(addPathNodes(it), stroke = SolidColor(Color.Black), strokeAlpha = 0.35f, strokeLineWidth = 1.5f) }
        for (p in paths) {
            addPath(
                addPathNodes(p),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.5f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }
    }.build()

/** A filled glyph (`svg.fi`): the Run and Stop buttons. */
private fun filled(name: String, path: String) =
    ImageVector.Builder(name, 16.dp, 16.dp, 16f, 16f).apply { addPath(addPathNodes(path), fill = SolidColor(Color.Black)) }.build()

object DlIcons {
    val Back = line("back", "M13 8H3M7 4L3 8l4 4")
    val Close = line("close", "M4 4l8 8M12 4l-8 8")
    val ChevronDown = line("chevronDown", "M4 6l4 4 4-4")
    val ChevronRight = line("chevronRight", "M6 4l4 4-4 4")
    val Search = line("search", circle(7f, 7f, 4.5f), "M10.5 10.5L14 14")
    val Plus = line("plus", "M8 3v10M3 8h10")
    val Database = line("database", ellipse(8f, 4f, 5f, 2f), "M3 4v8c0 1.1 2.2 2 5 2s5-.9 5-2V4M3 8c0 1.1 2.2 2 5 2s5-.9 5-2")
    val Folder = line("folder", "M2 4.5h4l1.5 1.5H14v6.5H2z")
    val History = line("history", circle(8f, 8f, 5.5f), "M8 5v3l2 1.5")
    val Settings = line("settings", "M2 5h5M10 5h4M2 11h2M7 11h7", circle(8.5f, 5f, 1.5f), circle(5.5f, 11f, 1.5f))
    val Computer = line("computer", rect(2f, 3f, 12f, 8f, 1f), "M6 13.5h4")
    val ComputerOff = line("computerOff", rect(2f, 3f, 12f, 8f, 1f), "M6 13.5h4M2 1.5l12 13")
    val Unlink = line("unlink", "M7 4.5l1-1a3 3 0 0 1 4.5 4.5l-1 1M9 11.5l-1 1A3 3 0 0 1 3.5 8l1-1M2.5 2.5l11 11")
    val Alert = line("alert", circle(8f, 8f, 5.5f), "M8 5v3.5", circle(8f, 10.75f, 0.4f))
    val Spinner = line("spinner", "M8 2.5a5.5 5.5 0 0 1 5.5 5.5", faint = circle(8f, 8f, 5.5f))
    val Keyboard = line(
        "keyboard", rect(1.5f, 4f, 13f, 8f, 1f), "M5 9.5h6",
        circle(4.5f, 6.75f, 0.3f), circle(7f, 6.75f, 0.3f), circle(9.5f, 6.75f, 0.3f), circle(12f, 6.75f, 0.3f),
    )
    val File = line("file", "M9 2H4.5A1.5 1.5 0 0 0 3 3.5v9A1.5 1.5 0 0 0 4.5 14h7a1.5 1.5 0 0 0 1.5-1.5V6z", "M9 2v4h4")
    val NewQuery = line("newQuery", "M9 2H4.5A1.5 1.5 0 0 0 3 3.5v9A1.5 1.5 0 0 0 4.5 14h7a1.5 1.5 0 0 0 1.5-1.5V6z", "M9 2v4h4M8 8.5v3M6.5 10h3")
    val Table = line("table", rect(2f, 3f, 12f, 10f, 1f), "M2 7h12M6 7v6")
    val Console = line("console", rect(2f, 3f, 12f, 10f, 1f), "M4.5 6.5l2 1.5-2 1.5M8 10h3")
    val Bolt = line("bolt", "M9 2L4 9h3.5L7 14l5-7H8.5z")
    val Kebab = line("kebab", circle(8f, 3.5f, 0.6f), circle(8f, 8f, 0.6f), circle(8f, 12.5f, 0.6f))
    val Refresh = line("refresh", "M13 8a5 5 0 1 1-1.5-3.5", "M13 2.5v3h-3")
    val Key = line("key", circle(5f, 8f, 2.5f), "M7.5 8H14M11.5 8v2.5")
    val SortDesc = line("sortDesc", "M8 3v10M4.5 9.5L8 13l3.5-3.5")
    val SortAsc = line("sortAsc", "M8 13V3M4.5 6.5L8 3l3.5 3.5")
    val Open = line("open", "M6 4h6v6M12 4L4 12")
    val Copy = line("copy", rect(5.5f, 5.5f, 8f, 8f, 1f), "M10.5 5.5V3.5a1 1 0 0 0-1-1h-6a1 1 0 0 0-1 1v6a1 1 0 0 0 1 1h2")
    val Pencil = line("pencil", "M3 13l.5-2.5L11 3l2 2-7.5 7.5zM9.5 4.5l2 2")
    val Truncate = line("truncate", rect(2f, 3f, 12f, 10f, 1f), "M5.5 10.5l5-5")
    val Trash = line("trash", "M3 4.5h10M6.5 4.5V3h3v1.5M4.5 4.5l.6 8.5h5.8l.6-8.5")
    val Eye = line("eye", "M1.5 8S4 3.5 8 3.5 14.5 8 14.5 8 12 12.5 8 12.5 1.5 8 1.5 8z", circle(8f, 8f, 2f))
    val Calendar = line("calendar", rect(2.5f, 3.5f, 11f, 10f, 1f), "M2.5 6.5h11M5.5 2v3M10.5 2v3")
    val Check = line("check", "M3 8.5l3.5 3.5L13 5")
    val ChevronUp = line("chevronUp", "M4 10l4-4 4 4")
    val Undo = line("undo", "M3 6.5h6a3.5 3.5 0 0 1 0 7H6.5", "M5.5 4L3 6.5 5.5 9")
    val Redo = line("redo", "M13 6.5H7a3.5 3.5 0 0 0 0 7h2.5", "M10.5 4L13 6.5 10.5 9")
    val Rollback = line("rollback", "M3 7h6.5a3.5 3.5 0 0 1 0 7H7", "M6 4L3 7l3 3")
    val Play = filled("play", "M5 3v10l8-5z")
    val Stop = filled("stop", rect(4f, 4f, 8f, 8f, 1f))
    val ErrorCircle = line("errorCircle", circle(8f, 8f, 5.5f), "M6 6l4 4M10 6l-4 4")
    val Expand = line("expand", "M9.5 2.5h4v4M6.5 13.5h-4v-4M13.5 2.5L9 7M2.5 13.5L7 9")
    val NewFolder = line("newFolder", "M2 4.5h4l1.5 1.5H14v6.5H2z", "M8 7.5v3.5M6.25 9.25h3.5")
    val InsertAtCaret = line("insertAtCaret", "M13 3v5.5H4M7 5.5l-3 3 3 3")
    val Save = line("save", "M3 3h8l2 2v8H3z", "M5.5 3v3.5h4V3M5.5 13V9.5h5V13")
    val ForeignKey = line("foreignKey", "M3 8h8M8 5l3 3-3 3M13.5 4v8")
    val ArrowUp = line("arrowUp", "M8 13V3M4 7l4-4 4 4")
    val ArrowDown = line("arrowDown", "M8 3v10M4 9l4 4 4-4")
    val Warning = line("warning", "M8 2.5L14 13H2zM8 6.5v3", circle(8f, 11.25f, 0.4f))
    val Lock = line("lock", rect(3.5f, 7f, 9f, 6.5f, 1f), "M5.5 7V5a2.5 2.5 0 0 1 5 0v2")
    val Skip = line("skip", circle(8f, 8f, 5.5f), "M5.5 8h5")
    /** The desktop's `layers.svg`: materialized views. */
    val Layers = line("layers", "M8 2.5l5.5 2.75L8 8 2.5 5.25 8 2.5z", "M2.5 8.25L8 11l5.5-2.75M2.5 11.25L8 14l5.5-2.75")

    /** The desktop's `type.svg`: types. */
    val ObjectType = line("objectType", "M3.5 3.5h9M8 3.5v9M6 12.5h4")
    val Braces = line(
        "braces",
        "M6 3c-1.5 0-2 .7-2 2v1.5C4 7.3 3.5 8 2.5 8c1 0 1.5.7 1.5 1.5V11c0 1.3.5 2 2 2M10 3c1.5 0 2 .7 2 2v1.5c0 .8.5 1.5 1.5 1.5-1 0-1.5.7-1.5 1.5V11c0 1.3-.5 2-2 2",
    )
}
