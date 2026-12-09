package io.github.lamka02sk.deadlock.app

import io.github.lamka02sk.deadlock.remote.WordsResult

// The editor's SQL lexer: just enough to colour keywords, strings, numbers and comments, run block by block.

/**
 * Where the lexer is at a point of the text: in code, or inside a block comment, a string, a quoted name or a
 * PostgreSQL dollar-quoted string ([tag] is its `$tag$`). [body] is the `$tag$` of the PostgreSQL function body
 * the point is in ("" outside one): a body is code, and its closing tag ends it.
 */
data class Lex(val mode: Mode, val tag: String = "", val body: String = "") {
    enum class Mode { Code, Comment, Single, Double, Back, Dollar }

    companion object {
        val Code = Lex(Mode.Code)
        val Comment = Lex(Mode.Comment)
        val Single = Lex(Mode.Single)
        val Double = Lex(Mode.Double)
        val Back = Lex(Mode.Back)
    }
}

/** What a coloured piece of text is. Quoted names and other words get no token. */
enum class Tok { Keyword, Str, Number, Comment }

/**
 * An engine's SQL as the colourer reads it: upper-case [keywords]; [functions] (kept plain: the canvas has no
 * function colour); backslash escapes in strings; backtick names; double quotes as a name or as a string.
 */
data class SqlSyntax(
    val keywords: Set<String>,
    val functions: Set<String> = emptySet(),
    val backslash: Boolean = true,
    val backtick: Boolean = true,
    val doubleIsName: Boolean = false,
    /** PostgreSQL's `$tag$…$tag$` strings; after AS or DO the quoted text is a function body, coloured as code. */
    val dollar: Boolean = false,
) {
    companion object {
        /** Until `words` answers: the small list, read like MySQL (as the old colourer did). */
        val Default = SqlSyntax(
            listOf(
                "select", "from", "where", "and", "or", "not", "null", "is", "in", "like", "between", "exists", "join", "inner", "left",
                "right", "outer", "full", "cross", "on", "using", "as", "order", "by", "group", "having", "limit", "offset", "union",
                "all", "distinct", "insert", "into", "values", "update", "set", "delete", "create", "alter", "drop", "table", "view",
                "index", "primary", "key", "foreign", "references", "default", "case", "when", "then", "else", "end", "asc", "desc",
                "interval", "with", "returning", "begin", "commit", "rollback", "truncate", "show", "use", "explain", "describe", "if",
                "replace", "call", "procedure", "function", "trigger", "true", "false",
                // The DDL the structure forms preview.
                "rename", "to", "add", "column", "change", "modify", "constraint", "check", "unique", "comment", "after", "cascade",
                "restrict",
            ).map { it.uppercase() }.toSet(),
        )
    }
}

/** [engine]'s rules (Oracle and PostgreSQL, else MySQL and MariaDB) with the words the desktop sent, the default list until then. */
fun sqlSyntax(engine: String?, words: WordsResult?): SqlSyntax {
    // Standard strings and "quoted names"; MySQL has backslash escapes, `backticks` and "strings".
    val standard = engine == "oracle" || engine == "postgres"
    return SqlSyntax(
        words?.keywords?.toSet() ?: SqlSyntax.Default.keywords,
        words?.functions?.toSet().orEmpty(),
        backslash = !standard,
        backtick = !standard,
        doubleIsName = standard,
        dollar = engine == "postgres",
    )
}

private fun Char.isWord() = isLetterOrDigit() || this == '_' || this == '$'

/** The end of a block comment's body from [i], and whether `*\/` closed it before [to]. */
private fun closeComment(text: String, from: Int, to: Int): Pair<Int, Boolean> {
    var i = from
    while (i + 1 < to) {
        if (text[i] == '*' && text[i + 1] == '/') return i + 2 to true
        i++
    }
    return to to false
}

/** The end of a [q]-quoted run's body from [from], and whether the quote closed before [to]. */
private fun closeQuote(text: String, from: Int, to: Int, q: Char, s: SqlSyntax): Pair<Int, Boolean> {
    var i = from
    while (i < to) {
        val ch = text[i]
        when {
            ch == '\\' && s.backslash && q != '`' -> i += 2
            ch == q && i + 1 < to && text[i + 1] == q -> i += 2 // doubled: still inside
            ch == q -> return i + 1 to true
            else -> i++
        }
    }
    return to to false
}

/** The `$tag$` (or `$$`) opening at [i], or null: a tag is a name that does not start with a digit (`$1` is a parameter). */
private fun dollarTag(text: String, i: Int, to: Int): String? {
    var j = i + 1
    if (j < to && text[j].isDigit()) return null
    while (j < to && (text[j].isLetterOrDigit() || text[j] == '_')) j++
    return if (j < to && text[j] == '$') text.substring(i, j + 1) else null
}

/** Whether the word before [at] is AS or DO: what opens a function body (`AS $$`, `DO $$`). */
private fun opensBody(text: String, at: Int): Boolean {
    var j = at
    while (j > 0 && text[j - 1].isWhitespace()) j--
    val end = j
    while (j > 0 && text[j - 1].isLetter()) j--
    return text.substring(j, end).uppercase().let { it == "AS" || it == "DO" }
}

/**
 * Lexes `text[from, to)` from state [start] and returns the state at [to]; [emit] hears each token, clipped to
 * the range. [to] is a line start or the text's end, so only strings, names and block comments run across it.
 */
fun lex(text: String, from: Int, to: Int, start: Lex, s: SqlSyntax, emit: ((Tok, Int, Int) -> Unit)? = null): Lex {
    var i = from
    var state = start
    var opened = from // where the string, name or comment being read began
    while (i < to) {
        if (state.mode != Lex.Mode.Code) {
            val (end, closed) = when (state.mode) {
                Lex.Mode.Comment -> closeComment(text, i, to)
                Lex.Mode.Single -> closeQuote(text, i, to, '\'', s)
                Lex.Mode.Double -> closeQuote(text, i, to, '"', s)
                Lex.Mode.Dollar -> text.indexOf(state.tag, i).let { at ->
                    if (at < 0 || at + state.tag.length > to) to to false else at + state.tag.length to true
                }
                else -> closeQuote(text, i, to, '`', s)
            }
            when {
                state.mode == Lex.Mode.Comment -> emit?.invoke(Tok.Comment, opened, end)
                state.mode == Lex.Mode.Back || (state.mode == Lex.Mode.Double && s.doubleIsName) -> {} // a quoted name stays plain
                else -> emit?.invoke(Tok.Str, opened, end)
            }
            // Back to code, inside the function body it was in.
            if (closed) state = Lex(Lex.Mode.Code, body = state.body)
            i = end
            continue
        }
        val begin = i
        val ch = text[i]
        val next = if (i + 1 < to) text[i + 1] else ' '
        when {
            ch == '-' && next == '-' -> {
                while (i < to && text[i] != '\n') i++
                emit?.invoke(Tok.Comment, begin, i)
            }
            ch == '/' && next == '*' -> { state = state.copy(mode = Lex.Mode.Comment); opened = begin; i += 2 }
            ch == '\'' -> { state = state.copy(mode = Lex.Mode.Single); opened = begin; i++ }
            ch == '"' -> { state = state.copy(mode = Lex.Mode.Double); opened = begin; i++ }
            ch == '`' && s.backtick -> { state = state.copy(mode = Lex.Mode.Back); opened = begin; i++ }
            ch == '$' && s.dollar && dollarTag(text, i, to) != null -> {
                val tag = dollarTag(text, i, to)!!
                i += tag.length
                when {
                    // The tags around a function body stay plain; the body is code.
                    state.body == tag -> state = Lex.Code
                    state.body.isEmpty() && opensBody(text, begin) -> state = Lex(Lex.Mode.Code, body = tag)
                    else -> { state = Lex(Lex.Mode.Dollar, tag, state.body); opened = begin }
                }
            }
            ch.isWord() -> {
                while (i < to && text[i].isWord()) i++
                val prev = if (begin > 0) text[begin - 1] else ' '
                if (ch.isDigit()) {
                    // A number: digits only, not a part of a name like `user:1002` or `2fa`.
                    if (prev == ':' || prev == '.' || (begin until i).any { !text[it].isDigit() }) continue
                    var end = i
                    if (end + 1 < to && text[end] == '.' && text[end + 1].isDigit()) {
                        var e = end + 1
                        while (e < to && text[e].isDigit()) e++
                        if (e >= to || !text[e].isWord()) end = e
                    }
                    if (end < to && text[end] == ':') continue
                    emit?.invoke(Tok.Number, begin, end)
                    i = end
                } else if (emit != null && prev != '.' && text.substring(begin, i).uppercase() in s.keywords) {
                    emit(Tok.Keyword, begin, i) // `t.order` is a name, not the keyword
                }
            }
            else -> i++
        }
    }
    return state
}

/**
 * The lexer's state at the start of each [block]-line block of one buffer, worked out as far as asked and
 * kept: an edit drops the states from the edited block down, so a key typed re-lexes only from there.
 */
class BlockStates(private val syntax: SqlSyntax, private val block: Int) {
    private var text = ""
    private val states = arrayListOf(Lex.Code)

    /** How many block starts are known (for tests). */
    val known get() = states.size

    /** The state at line `b * block` of [text], whose line starts are [starts]. */
    fun at(text: String, starts: IntArray, b: Int): Lex {
        if (text != this.text) {
            val old = this.text
            var p = 0
            val max = minOf(old.length, text.length)
            while (p < max && old[p] == text[p]) p++
            // A block's state depends only on the text before it: the blocks starting at or before the edit keep theirs.
            val keep = lineOf(starts, p) / block + 1
            while (states.size > keep) states.removeAt(states.size - 1)
            this.text = text
        }
        val want = b.coerceIn(0, (starts.size - 1) / block)
        while (states.size <= want) {
            val k = states.size - 1
            states += lex(text, starts[k * block], starts.getOrElse((k + 1) * block) { text.length }, states[k], syntax)
        }
        return states[want]
    }
}

/** Index of each line's first character. */
fun lineStarts(text: String): IntArray {
    var n = 1
    for (ch in text) if (ch == '\n') n++
    val starts = IntArray(n)
    var i = 1
    text.forEachIndexed { at, ch -> if (ch == '\n') starts[i++] = at + 1 }
    return starts
}

/** The line holding character [offset]. */
fun lineOf(starts: IntArray, offset: Int): Int {
    val i = starts.binarySearch(offset)
    return if (i >= 0) i else -i - 2
}
