package io.github.lamka02sk.deadlock.app

import io.github.lamka02sk.deadlock.remote.MatViewProps
import io.github.lamka02sk.deadlock.remote.ObjectError
import io.github.lamka02sk.deadlock.remote.ObjectRef
import io.github.lamka02sk.deadlock.remote.OrNull
import io.github.lamka02sk.deadlock.remote.SourceProps
import io.github.lamka02sk.deadlock.remote.StructureColumn
import io.github.lamka02sk.deadlock.remote.TriggerProps
import io.github.lamka02sk.deadlock.remote.ViewProps
import io.github.lamka02sk.deadlock.remote.WordsResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phone's PostgreSQL rules: the connection address, object pages and names, the lexer, types, errors. */
class PostgresTest {
    @Test
    fun addressIsALibpqUrlWithItsSslMode() {
        val f = ConnectionForm(engine = "postgres", host = "localhost", port = "5432", user = "app", database = "shop", encryption = "prefer")
        assertEquals("postgresql://app@localhost:5432/shop?sslmode=prefer", f.address())
        // No database: the one named after the user, and no `/db` part.
        assertEquals("postgresql://app@localhost:5432?sslmode=disable", f.copy(database = "", encryption = "off").address())
        assertEquals("postgresql://localhost:5432/shop?sslmode=require", f.copy(user = "", encryption = "require").address())
        assertEquals("postgresql://app@localhost:5432/shop?sslmode=verify-full", f.copy(encryption = "verify-certificate").address())
        // No SID or Thick on PostgreSQL, whatever the form held.
        val c = f.copy(sid = true, thick = true).config()
        assertFalse(c.sid)
        assertFalse(c.thick)
        assertEquals("shop", c.database)
    }

    private val view = ViewProps("undefined", "", "definer", "none", false, "", "SELECT 1")
    private val matView = MatViewProps("complete", "on_demand", "", "", false, false, "SELECT 1")
    private val trigger = TriggerProps("orders", "", "before", listOf("insert"), emptyList(), true, "", OrNull(null), "", true, "audit()")
    private val function = SourceProps("FUNCTION add(a integer, b integer)\nRETURNS integer\nLANGUAGE sql\nAS \$\$ SELECT a + b \$\$", "")

    @Test
    fun sourceObjectsAreOneSourcePage() {
        assertEquals(listOf(ObjectPage.Source), pages("function", function, oracle = false, postgres = true))
        assertEquals(listOf(ObjectPage.Source), pages("type", SourceProps("TYPE mood AS ENUM ('a')", ""), oracle = false, postgres = true))
        assertEquals(ObjectPage.Source, firstPage(pages("procedure", function, oracle = false, postgres = true)))
        assertEquals(Code.Spec, codeOn(ObjectPage.Source, function, oracle = false, postgres = true))
        // Oracle's source pages stay as they were.
        assertNull(codeOn(ObjectPage.Source, function, oracle = true))
        assertEquals(listOf(ObjectPage.Data, ObjectPage.Properties, ObjectPage.Source), pages("view", view, oracle = false, postgres = true))
    }

    @Test
    fun queryAndTriggerCallSitUnderTheForm() {
        assertEquals(Code.Query, codeOn(ObjectPage.Properties, matView, oracle = false, postgres = true))
        assertNull(codeOn(ObjectPage.Properties, matView, oracle = true))
        assertEquals(Code.Query, codeOn(ObjectPage.Properties, view, oracle = false, postgres = true))
        assertEquals(Code.Body, codeOn(ObjectPage.Properties, trigger, oracle = false, postgres = true))
        assertNull(codeOn(ObjectPage.Source, trigger, oracle = false, postgres = true))
        assertEquals(listOf(ObjectPage.Properties, ObjectPage.Source), pages("trigger", trigger, oracle = false, postgres = true))
    }

    @Test
    fun anErrorInASourceGoesToItsOneText() {
        val e = ObjectError("42601", "syntax error", OrNull(3), OrNull(null), OrNull(null), "", false)
        assertEquals(Code.Spec to 3, errorAt(e, function))
    }

    @Test
    fun namesCarryArgumentTypesAndTables() {
        assertEquals("audit", bareName("trigger", "audit on orders"))
        assertEquals("on on on", bareName("trigger", "on on on on t"))
        assertEquals("audit", bareName("trigger", "audit"))
        assertEquals("add", bareName("function", "add(integer, integer)"))
        assertEquals("p", bareName("procedure", "p()"))
        assertEquals("orders_v", bareName("view", "orders_v"))
        assertEquals("touch on orders", triggerNamed("audit on orders", "touch"))
        assertEquals("touch", triggerNamed("", "touch"))
    }

    @Test
    fun callNamesEachArgumentType() {
        assertEquals(listOf("integer", "numeric(10,2)", "character varying"), routineArgs("f(integer, numeric(10,2), character varying)"))
        assertEquals(emptyList<String>(), routineArgs("now()"))
        assertEquals(emptyList<String>(), routineArgs("plain"))
        assertEquals("select app.add(? /* integer */, ? /* integer */)", postgresCall(ObjectRef("app", "add(integer, integer)", "function")))
        assertEquals("call app.refresh()", postgresCall(ObjectRef("app", "refresh()", "procedure")))
    }

    @Test
    fun foreignTablesOpenAsTables() {
        assertNull(hitKind("foreign table"))
        assertEquals("materialized_view", hitKind("materialized view"))
    }

    private val pg = sqlSyntax("postgres", WordsResult(listOf("SELECT", "AS", "BEGIN", "END", "RETURN", "LANGUAGE"), emptyList()))

    private fun tokens(text: String, s: SqlSyntax = pg): List<Pair<Tok, String>> {
        val out = mutableListOf<Pair<Tok, String>>()
        lex(text, 0, text.length, Lex.Code, s) { t, a, b -> out += t to text.substring(a, b) }
        return out
    }

    @Test
    fun dollarQuotedStringsAreStrings() {
        assertEquals(listOf(Tok.Keyword to "select", Tok.Str to "\$\$it's\$\$"), tokens("select \$\$it's\$\$"))
        assertEquals(listOf(Tok.Keyword to "select", Tok.Str to "\$q\$a \$\$ b\$q\$"), tokens("select \$q\$a \$\$ b\$q\$"))
        // `$1` is a parameter, not a tag.
        assertEquals(listOf(Tok.Keyword to "select"), tokens("select \$1"))
        // An open one runs across lines and carries its tag.
        assertEquals(Lex(Lex.Mode.Dollar, "\$x\$"), lex("select \$x\$ one\n", 0, 15, Lex.Code, pg))
        // MySQL has no dollar quotes.
        assertEquals(listOf(Tok.Keyword to "select"), tokens("select \$\$it", sqlSyntax("mysql", WordsResult(listOf("SELECT"), emptyList()))))
    }

    @Test
    fun aFunctionBodyIsCode() {
        val sql = "AS \$fn\$\nBEGIN\n  RETURN 'x';\nEND;\n\$fn\$ LANGUAGE plpgsql"
        assertEquals(
            listOf(Tok.Keyword to "AS", Tok.Keyword to "BEGIN", Tok.Keyword to "RETURN", Tok.Str to "'x'", Tok.Keyword to "END", Tok.Keyword to "LANGUAGE"),
            tokens(sql),
        )
        // Inside the body across a line start, a string closes back into the body; its tag closes it.
        val afterBegin = sql.indexOf("  RETURN")
        val body = lex(sql, 0, afterBegin, Lex.Code, pg)
        assertEquals(Lex(Lex.Mode.Code, body = "\$fn\$"), body)
        assertEquals(Lex.Code, lex(sql, afterBegin, sql.length, body, pg))
        val opened = lex("AS \$\$ SELECT 'a\n", 0, 16, Lex.Code, pg)
        assertEquals(Lex(Lex.Mode.Single, body = "\$\$"), opened)
        assertEquals(Lex(Lex.Mode.Code, body = "\$\$"), lex("b' x\n", 0, 5, opened, pg))
    }

    @Test
    fun postgresTypesAlignRight() {
        for (t in listOf("int2", "int4", "int8", "float4", "float8", "integer", "smallint", "bigint", "numeric(10,2)", "double precision", "real", "smallserial", "bigserial", "serial", "oid", "money")) {
            assertTrue(t, isNumeric(t))
        }
        for (t in listOf("int4[]", "_int4", "text", "interval", "timestamptz", "bool", "uuid")) assertFalse(t, isNumeric(t))
    }

    @Test
    fun errorsShowTheirSqlstate() {
        assertEquals("ERROR 42P01" to "relation \"x\" does not exist", errorCode("ERROR 42P01: relation \"x\" does not exist"))
        assertEquals("ERROR 23505" to "duplicate key\nDETAIL: Key (id)=(1) already exists.", errorCode("ERROR 23505: duplicate key\nDETAIL: Key (id)=(1) already exists."))
        // MySQL's stay as they were.
        assertEquals("Error 1451" to "Cannot delete", errorCode("ERROR 1451 (23000): Cannot delete"))
    }

    @Test
    fun identityColumns() {
        assertTrue(isIntType("integer"))
        assertTrue(isIntType("bigint"))
        assertFalse(isIntType("integer[]"))
        val words = ColumnWords("null", "not null", "auto increment", { "default $it" }, { "generated $it" }, { "on update $it" }, identity = "identity")
        val id = StructureColumn(
            "id", "integer", false, OrNull(null), OrNull(null), "generated by default as identity", "", true, false,
            OrNull(null), OrNull(null), OrNull(null), OrNull(null), OrNull(null),
        )
        assertEquals("not null, identity", columnNotes(id, words))
    }

    @Test
    fun dropCascadeIsSentOnlyWhenOn() {
        assertNull(dropTableAction(false).cascade)
        assertEquals(true, dropTableAction(true).cascade)
        assertEquals("drop_table", dropTableAction(true).kind)
    }
}
