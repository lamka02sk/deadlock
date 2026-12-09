package io.github.lamka02sk.deadlock.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.TextFieldValue
import io.github.lamka02sk.deadlock.remote.CompleteItem
import io.github.lamka02sk.deadlock.remote.CompleteResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

// The key strip: the desktop's suggestions for the caret, the SQL keys, and the undo they share.

/** `complete`'s answer for [text]: [items] replace `text[start, end)` (UTF-16). */
data class Answer(val text: String, val start: Int, val end: Int, val items: List<CompleteItem>)

/**
 * The range `old[start, end)` covers in [new]: moved by an edit before it, grown or shrunk by one inside or at
 * its edges (the word typed on); null when the edit straddles it.
 */
fun moved(old: String, new: String, start: Int, end: Int): IntRange? {
    if (old == new) return start until end
    val max = minOf(old.length, new.length)
    var p = 0
    while (p < max && old[p] == new[p]) p++
    var s = 0
    while (s < max - p && old[old.length - 1 - s] == new[new.length - 1 - s]) s++
    val editEnd = old.length - s
    val delta = new.length - old.length
    return when {
        p >= start && editEnd <= end -> start until end + delta
        editEnd <= start -> start + delta until end + delta
        p > end -> start until end
        else -> null
    }
}

/**
 * The chips [v] shows from [a] and the range a tap replaces; null hides them: no items, a selection, the caret
 * off the word, or the word typed already one of them.
 */
fun chips(a: Answer?, v: TextFieldValue): Pair<IntRange, List<CompleteItem>>? {
    if (a == null || a.items.isEmpty() || !v.selection.collapsed) return null
    val r = moved(a.text, v.text, a.start, a.end) ?: return null
    if (v.selection.start !in r.first..r.last + 1) return null
    val word = v.text.substring(r.first, r.last + 1)
    if (a.items.any { it.insert.equals(word, ignoreCase = true) }) return null
    return r to a.items
}

/**
 * Asks `complete` for the caret: [DEBOUNCE_MS] after the text or caret last changed, one request at a time,
 * an answer kept only while the text and caret are still the ones asked about. `loading` (the desktop is
 * loading a schema) asks again after [RETRY_MS], [RETRIES] times at most. Time is the scope's clock.
 */
class Suggester(private val scope: CoroutineScope, private val ask: suspend (text: String, offset: Int) -> CompleteResult) {
    /** The last answer kept; it stays shown, moved by [chips], until the next one. */
    var answer by mutableStateOf<Answer?>(null)
        private set

    private var last: TextFieldValue? = null
    private var job: Job? = null
    private val one = Mutex()

    /** The text or caret is now [v]; [now] asks without waiting (after a suggestion went in). */
    fun changed(value: TextFieldValue, now: Boolean = false) {
        val v = TextFieldValue(value.text, value.selection) // the keyboard's composition alone changes nothing
        if (v == last && !now) return
        last = v
        job?.cancel()
        if (!v.selection.collapsed) return
        job = scope.launch {
            delay(if (now) 0 else DEBOUNCE_MS)
            val offset = utf8Offset(v.text, v.selection.start)
            for (n in 0..RETRIES) {
                val r = try {
                    // Not cancelled half-way: the call stays the one outstanding until its answer comes.
                    one.withLock { withContext(NonCancellable) { ask(v.text, offset) } }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (last == v) answer = null // never shown: no chips, the next change asks again
                    return@launch
                }
                if (last != v) return@launch
                answer = Answer(v.text, utf16Index(v.text, r.replace[0]), utf16Index(v.text, r.replace[1]), r.items)
                if (!r.loading || n == RETRIES) return@launch
                delay(RETRY_MS)
            }
        }
    }

    /** The strip went away: nothing is asked, nothing shown. */
    fun stop() {
        job?.cancel()
        last = null
        answer = null
    }

    companion object {
        const val DEBOUNCE_MS = 150L
        const val RETRY_MS = 200L
        const val RETRIES = 25
    }
}

/**
 * The chips before a session: [keywords] (upper case) that start with the word before UTF-8 [offset], cased as
 * the desktop cases them (the word's first letter), shaped as `complete`'s answer. Names need the session.
 */
fun keywordAnswer(text: String, offset: Int, keywords: Set<String>): CompleteResult {
    val b = text.encodeToByteArray()
    var start = offset.coerceIn(0, b.size)
    while (start > 0 && b[start - 1].toInt().toChar().let { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' }) start--
    val word = b.decodeToString(start, offset.coerceIn(0, b.size))
    val upper = word.firstOrNull { it.isLetter() }?.isUpperCase() ?: return CompleteResult(listOf(offset, offset), emptyList(), false)
    val items = keywords.filter { it.length > word.length && it.startsWith(word, ignoreCase = true) }.sorted().take(MAX_KEYWORDS)
        .map { k -> (if (upper) k else k.lowercase()).let { CompleteItem(it, it, "keyword", "keyword") } }
    return CompleteResult(listOf(start, offset), items, false)
}

const val MAX_KEYWORDS = 20

/** A key of the strip: [text] goes in at the caret, the caret [caret] characters into it (inside a pair). */
data class SqlKey(val label: String, val text: String, val caret: Int = text.length)

/** The keys `KeyStrip` draws after Tab; Tab itself inserts the indent. */
val SqlKeys = listOf(
    SqlKey("(", "()", 1), SqlKey(")", ")"), SqlKey("'", "''", 1), SqlKey(";", ";"), SqlKey("*", "*"), SqlKey("=", "="),
    SqlKey(".", "."), SqlKey(",", ","), SqlKey("<", "<"), SqlKey(">", ">"), SqlKey("_", "_"),
)

/** [key] typed at the caret, over the selection. */
fun keyed(v: TextFieldValue, key: SqlKey) =
    replaced(v, v.selection.min until v.selection.max, key.text, v.selection.min + key.caret)

fun indentText(i: Indent) = when (i) {
    Indent.Two -> "  "
    Indent.Four -> "    "
    Indent.Tab -> "\t"
}

/**
 * Undo and Redo, [limit] steps deep. Consecutive typing is one step (a caret move ends it); Format, Insert at
 * caret and a suggestion are one step each.
 */
class Undo(private val limit: Int = 100) {
    private val back = ArrayDeque<TextFieldValue>()
    private val ahead = ArrayDeque<TextFieldValue>()
    private var typing = false

    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set

    /** The text went from [before] to [after]; [step] stands alone, else it is typing. */
    fun changed(before: TextFieldValue, after: TextFieldValue, step: Boolean) {
        if (before.text == after.text) {
            if (before.selection != after.selection) typing = false
            return
        }
        if (step || !typing) {
            back.addLast(before)
            if (back.size > limit) back.removeFirst()
        }
        typing = !step
        ahead.clear()
        sync()
    }

    fun undo(current: TextFieldValue): TextFieldValue? = move(back, ahead, current)

    fun redo(current: TextFieldValue): TextFieldValue? = move(ahead, back, current)

    /** The text was replaced from the desktop: nothing before it can be undone. */
    fun clear() {
        back.clear()
        ahead.clear()
        typing = false
        sync()
    }

    private fun move(from: ArrayDeque<TextFieldValue>, to: ArrayDeque<TextFieldValue>, current: TextFieldValue): TextFieldValue? {
        val v = from.removeLastOrNull() ?: return null
        to.addLast(current)
        typing = false
        sync()
        return v
    }

    private fun sync() {
        canUndo = back.isNotEmpty()
        canRedo = ahead.isNotEmpty()
    }
}

private val leading = Regex("""^(?:\s+|--[^\n]*|/\*[\s\S]*?\*/)*""")

/** A statement that changes what `complete` knows: its first keyword is create, alter, drop, rename or truncate. */
fun isDdl(statement: String): Boolean {
    val word = statement.replaceFirst(leading, "").takeWhile { it.isLetter() }.lowercase()
    return word in setOf("create", "alter", "drop", "rename", "truncate")
}

/**
 * A statement that moves the session to another schema: `USE x`, or Redis `SELECT n`. The run's answer does not
 * say where the session is now, so the tab asks `session.list` after one.
 */
fun changesSchema(statement: String, engine: String?): Boolean {
    val t = statement.replaceFirst(leading, "").trimEnd().trimEnd(';').trimEnd()
    return Regex("""(?i)^use\b""").containsMatchIn(t) || (engine == "redis" && Regex("""(?i)^select\s+\d+""").matches(t))
}
