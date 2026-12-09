package io.github.lamka02sk.deadlock.app

import io.github.lamka02sk.deadlock.remote.WordsResult
import io.github.lamka02sk.deadlock.ui.components.COLOUR_BLOCK
import io.github.lamka02sk.deadlock.ui.components.colourLines
import io.github.lamka02sk.deadlock.ui.components.colourWindow
import io.github.lamka02sk.deadlock.ui.theme.LightColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LexerTest {
    private val mysql = sqlSyntax("mysql", WordsResult(listOf("SELECT", "FROM", "WHERE", "AS"), listOf("NOW", "CONCAT")))
    private val oracle = sqlSyntax("oracle", WordsResult(listOf("SELECT", "FROM", "WHERE", "AS"), listOf("NVL")))

    private fun tokens(text: String, s: SqlSyntax, start: Lex = Lex.Code): List<Pair<Tok, String>> {
        val out = mutableListOf<Pair<Tok, String>>()
        lex(text, 0, text.length, start, s) { t, a, b -> out += t to text.substring(a, b) }
        return out
    }

    @Test
    fun mysqlStringsEscapeWithBackslashAndDoubling() {
        val sql = """select 'it\'s', "say \"hi\"", 'x''y', concat(a) from t"""
        assertEquals(
            listOf(Tok.Keyword to "select", Tok.Str to "'it\\'s'", Tok.Str to "\"say \\\"hi\\\"\"", Tok.Str to "'x''y'", Tok.Keyword to "from"),
            tokens(sql, mysql),
        )
    }

    @Test
    fun oracleHasNoBackslashEscapes() {
        val sql = """select 'a\' as x, 'b''c' from dual"""
        assertEquals(
            listOf(Tok.Keyword to "select", Tok.Str to "'a\\'", Tok.Keyword to "as", Tok.Str to "'b''c'", Tok.Keyword to "from"),
            tokens(sql, oracle),
        )
    }

    @Test
    fun eachEngineQuotesNamesItsOwnWay() {
        // MySQL: backticks are names (plain, keywords inside too), double quotes strings.
        assertEquals(listOf(Tok.Keyword to "select", Tok.Str to "\"from\""), tokens("select `from`, \"from\"", mysql))
        assertEquals(listOf(Tok.Keyword to "select", Tok.Keyword to "from"), tokens("select `a``from` from", mysql))
        // Oracle: double quotes are names; a backtick is just a character.
        assertEquals(listOf(Tok.Keyword to "select", Tok.Keyword to "from"), tokens("select \"from\", `from`", oracle))
    }

    @Test
    fun commentsDoNotNest() {
        val sql = "/* a /* b */ select */ -- where\nfrom"
        assertEquals(
            listOf(Tok.Comment to "/* a /* b */", Tok.Keyword to "select", Tok.Comment to "-- where", Tok.Keyword to "from"),
            tokens(sql, mysql),
        )
        // A string's quote inside a comment opens nothing.
        assertEquals(Lex.Code, lex("/* it's */ select", 0, 17, Lex.Code, mysql))
        assertEquals(Lex.Comment, lex("select /* open\n", 0, 15, Lex.Code, mysql))
    }

    @Test
    fun numbersAndNames() {
        val sql = "select 42, 1.5, t2.c, user:1002, 2fa, now() from t where o.from = 3"
        // Functions stay plain (the canvas has no function colour); `o.from` is a name.
        assertEquals(
            listOf("select", "42", "1.5", "from", "where", "3"),
            tokens(sql, mysql).map { it.second },
        )
    }

    @Test
    fun aRangeStartsInsideWhatWasOpenAboveIt() {
        assertEquals(listOf(Tok.Comment to "still */"), tokens("still */", mysql, Lex.Comment).take(1))
        assertEquals(listOf(Tok.Str to "line two'", Tok.Keyword to "from"), tokens("line two' from", mysql, Lex.Single))
        // An escaped line break keeps a MySQL string open.
        assertEquals(Lex.Single, lex("select 'a\\\n", 0, 11, Lex.Code, mysql))
    }

    // A comment opened on line 0, 500 lines inside it, then its end and a statement.
    private val longComment = (listOf("/* the old version") + List(500) { "select $it from t;" } + listOf("*/", "select 1 from t;")).joinToString("\n")

    @Test
    fun aCommentOpenedAboveTheWindowColoursInside() {
        val starts = lineStarts(longComment)
        val states = BlockStates(mysql, COLOUR_BLOCK)
        assertEquals(Lex.Comment, states.at(longComment, starts, 4))
        assertEquals(5, states.known)
        val window = colourWindow(450)
        assertEquals(300 until 600, window)
        val spans = colourLines(longComment, window, LightColors, syntax = mysql, states = states).spanStyles
        val italic = spans.filter { it.item.fontStyle != null }
        // One comment span from line 300 to the `*/` on line 501, then the statement's keywords and number.
        assertEquals(starts[300], italic.single().start)
        assertEquals(starts[501] + 2, italic.single().end)
        assertEquals(listOf("select", "1", "from"), spans.filter { it.item.fontStyle == null }.map { longComment.substring(it.start, it.end) })
    }

    @Test
    fun anEditDropsTheStatesFromItsBlockDown() {
        val text = List(500) { "select $it from t;" }.joinToString("\n")
        val starts = lineStarts(text)
        val states = BlockStates(mysql, COLOUR_BLOCK)
        assertEquals(Lex.Code, states.at(text, starts, 4))
        assertEquals(5, states.known)
        // "/*" typed on line 250: blocks 0..2 start before it and keep their states; 3 and 4 are lexed again.
        val at = starts[250]
        val edited = text.substring(0, at) + "/*" + text.substring(at)
        val editedStarts = lineStarts(edited)
        assertEquals(Lex.Code, states.at(edited, editedStarts, 2))
        assertEquals(3, states.known)
        assertEquals(Lex.Comment, states.at(edited, editedStarts, 4))
        assertEquals(5, states.known)
        // And closed again further down: the blocks after it are back in code.
        val closed = edited.substring(0, editedStarts[320]) + "*/" + edited.substring(editedStarts[320])
        val closedStarts = lineStarts(closed)
        assertEquals(Lex.Comment, states.at(closed, closedStarts, 3))
        assertEquals(Lex.Code, states.at(closed, closedStarts, 4))
        assertTrue(states.known <= 5)
    }
}
