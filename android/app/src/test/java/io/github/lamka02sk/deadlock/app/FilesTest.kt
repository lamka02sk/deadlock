package io.github.lamka02sk.deadlock.app

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import io.github.lamka02sk.deadlock.remote.FileEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FilesTest {
    private fun dir(p: String) = FileEntry(p, true, 0)
    private fun file(p: String) = FileEntry(p, false, 0)

    // Depth first, folders first, as files.list sends it.
    private val list = listOf(
        dir("migrations"), file("migrations/2026-11-01_add_refunds.sql"),
        dir("reports"), dir("reports/old"), file("reports/old/legacy.sql"), file("reports/daily_revenue.sql"), file("reports/recent_orders.sql"),
        file("seed.sql"),
    )

    @Test
    fun treeIndentsByDepthAndCountsChildren() {
        val rows = fileRows(list, emptySet(), "")
        assertEquals(list.map { it.path }, rows.map { it.entry.path })
        assertEquals(listOf(0, 1, 0, 1, 2, 1, 1, 0), rows.map { it.depth })
        assertEquals("legacy.sql", rows[4].name)
        assertEquals(3, rows.first { it.entry.path == "reports" }.count)
        assertTrue(rows.first { it.entry.path == "reports" }.open)
    }

    @Test
    fun collapsedFolderHidesEverythingUnderIt() {
        val rows = fileRows(list, setOf("reports"), "")
        assertEquals(listOf("migrations", "migrations/2026-11-01_add_refunds.sql", "reports", "seed.sql"), rows.map { it.entry.path })
        assertFalse(rows.first { it.entry.path == "reports" }.open)
        // A collapsed inner folder hides only its own files.
        assertEquals(7, fileRows(list, setOf("reports/old"), "").size)
    }

    @Test
    fun filterKeepsMatchesWithTheirFoldersOpen() {
        val rows = fileRows(list, setOf("reports", "reports/old"), "LEG")
        assertEquals(listOf("reports", "reports/old", "reports/old/legacy.sql"), rows.map { it.entry.path })
        assertTrue(rows.all { !it.entry.dir || it.open })
        assertEquals(1, rows[0].count)
        assertTrue(fileRows(list, emptySet(), "nothing").isEmpty())
    }

    @Test
    fun namesAndRenames() {
        assertEquals("q.sql", sqlName(" q "))
        assertEquals("Q.SQL", sqlName("Q.SQL"))
        assertEquals("reports/top.sql", renamed("reports/old.sql", false, "top"))
        assertEquals("archive", renamed("reports", true, "archive"))
        assertEquals("archive/old/legacy.sql", movedPath("reports/old/legacy.sql", "reports", "archive"))
        assertNull(movedPath("reportsX/a.sql", "reports", "archive"))
    }

    @Test
    fun dirtyFlagFollowsReadEditSave() {
        val tab = OpenTab("f", TabKind.File, "a.sql", "shop", "production", path = "a.sql")
        val read = tab.fileState("select 1", "select 1", 10, "Unsaved changes")
        assertFalse(read.unsaved)
        assertNull(read.base) // nothing kept: the next show reads the file
        val edited = read.fileState("select 2", "select 1", 10, "Unsaved changes")
        assertTrue(edited.unsaved)
        assertEquals("Unsaved changes", edited.dirty)
        assertEquals("select 1", edited.base)
        val saved = edited.fileState("select 2", "select 2", 11, "Unsaved changes")
        assertFalse(saved.unsaved)
        assertEquals(11L, saved.modified)
        val back = saved.fileState("select 2", "select 2", 11, "Unsaved changes").fileState("select 3", "select 2", 11, "x")
            .fileState("select 2", "select 2", 11, "x")
        assertFalse(back.unsaved)
        assertNull(back.dirty)
    }

    @Test
    fun formatReplacesTheSelectionOrTheBuffer() {
        val v = TextFieldValue("-- a\nSELECT 1 FROM t;\nselect 2", TextRange(5, 21))
        val range = formatRange(v)
        assertEquals("SELECT 1 FROM t;", v.text.substring(range.first, range.last + 1))
        val out = formatted(v, range, "select 1\nfrom t;")
        assertEquals("-- a\nselect 1\nfrom t;\nselect 2", out.text)
        assertEquals(TextRange(5 + "select 1\nfrom t;".length), out.selection)
        // No selection: the whole buffer, the caret kept where it was.
        val all = TextFieldValue("SELECT 1", TextRange(3))
        assertEquals(0 until 8, formatRange(all))
        assertEquals(TextFieldValue("select\n  1", TextRange(3)), formatted(all, formatRange(all), "select\n  1"))
    }

    @Test
    fun insertAtCaretReplacesTheSelection() {
        assertEquals(TextFieldValue("ab select 1 c", TextRange(11)), inserted(TextFieldValue("ab  c", TextRange(3)), "select 1"))
        assertEquals(TextFieldValue("a x", TextRange(3)), inserted(TextFieldValue("a bcd", TextRange(2, 5)), "x"))
    }
}
