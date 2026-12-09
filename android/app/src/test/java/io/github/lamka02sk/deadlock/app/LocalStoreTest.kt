package io.github.lamka02sk.deadlock.app

import android.content.Context
import io.github.lamka02sk.deadlock.remote.ObjectDraft
import io.github.lamka02sk.deadlock.remote.ObjectRef
import io.github.lamka02sk.deadlock.remote.Project
import io.github.lamka02sk.deadlock.remote.RemoteClient
import io.github.lamka02sk.deadlock.remote.ViewProps
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LocalStoreTest {
    private val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("test", Context.MODE_PRIVATE)

    @Test
    fun roundTrips() {
        val store = LocalStore(prefs)
        assertEquals(PhoneSettings(), store.settings)
        assertNull(store.project)

        val s = PhoneSettings(ThemeMode.Dark, 16, Indent.Tab, KeywordCase.Upper, true, ResultsPlace.Inline, 5000, "∅")
        val p = Project("/home/me/shop", "shop", "#e5484d")
        val tabs = TabList(listOf(OpenTab("1", TabKind.Table, "orders", "shop_prod", "production", "4 pending changes")), "1")
        store.settings = s
        store.project = p
        store.saveTabs(p.path, tabs)

        val again = LocalStore(prefs)
        assertEquals(s, again.settings)
        assertEquals(p, again.project)
        assertEquals(tabs, again.tabs(p.path))
        assertEquals("tabs are per project", TabList(), again.tabs("/home/me/other"))

        again.project = null
        assertNull(LocalStore(prefs).project)
    }

    @Test
    fun damagedJsonFallsBackToDefaults() {
        prefs.edit().putString("settings", "{not json").commit()
        assertEquals(PhoneSettings(), LocalStore(prefs).settings)
    }

    private val view = ViewProps("undefined", "app@%", "definer", "none", false, "", "select 1")
    private val ref = ObjectRef("shop", "active_users", "view")
    private val all = TabList(
        listOf(
            OpenTab("table:shop/shop/orders", TabKind.Table, "orders", "shop", "production", "2 pending changes", schema = "shop", filter = "total > 10", sort = Sort("id", true)),
            OpenTab("query:1", TabKind.Query, "Query 1", "shop", "production", schema = "shop", text = "select 1"),
            OpenTab("file:2", TabKind.File, "report.sql", "shop", "production", "Unsaved changes", text = "select 2", path = "q/report.sql", base = "select 1", modified = 42),
            OpenTab("console:shop", TabKind.Console, "Console: shop", "shop", "production"),
            OpenTab("object:3", TabKind.Object, "active_users", "shop", "production", "Unapplied", schema = "shop", ref = ref, draft = ObjectDraft(ref, view.copy(query = "select 2"))),
        ),
        "file:2",
    )

    @Test
    fun everyTabKindRestores() {
        LocalStore(prefs).saveTabs("/p", all)
        val again = LocalStore(prefs).tabs("/p")
        assertEquals(all, again)
        // What each tab's screen starts from after a process death.
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val client = RemoteClient(scope)
        val (table, query, file, console, obj) = again.tabs
        val t = TableTab(table, client, scope, { "" }, {}, {}, { "" }, Transactions())
        assertEquals("total > 10", t.state.filter)
        assertEquals(Sort("id", true), t.tab.sort)
        fun q(tab: OpenTab) = QueryTab(tab, "/p", client, scope, Transactions(), { "" }, { "" }, { PhoneSettings() }, {}, { _, _ -> })
        assertEquals("select 1", q(query).text.text)
        assertTrue(q(query).state.loaded)
        q(file).let {
            assertEquals("select 2", it.text.text)
            assertTrue("the unsaved text is kept and known as unsaved", it.dirty)
            assertTrue(it.state.loaded)
        }
        assertFalse("a console reads its text from the computer", q(console).state.loaded)
        val o = ObjectTab(obj, client, scope, { "" }, { PhoneSettings() }, "", {}, { _, _ -> })
        assertEquals(obj.draft, o.draft)
        client.close()
    }

    @Test
    fun aTabOfAnotherShapeIsDroppedAndTheRestStay() {
        // Phase 32 wrote trigger tabs as their own kind; a later version may add fields; an object tab lost its ref.
        val good = """{"id":"query:1","kind":"Query","name":"Query 1","connection":"shop","environment":"","text":"select 1","later":true}"""
        val text = """{"tabs":[
            {"id":"trigger:1","kind":"Trigger","name":"t","connection":"shop","environment":""},
            $good,
            {"id":"object:2","kind":"Object","name":"v","connection":"shop","environment":""},
            {"id":"broken","kind":"Table"},
            "not a tab"
        ],"current":"trigger:1"}"""
        prefs.edit().putString("tabs:/p", text).commit()
        val tabs = LocalStore(prefs).tabs("/p")
        assertEquals(listOf("query:1"), tabs.tabs.map { it.id })
        assertEquals("select 1", tabs.tabs[0].text)
        assertNull("the current tab went with it", tabs.current)
        prefs.edit().putString("tabs:/p", "{not json").commit()
        assertEquals(TabList(), LocalStore(prefs).tabs("/p"))
        prefs.edit().putString("tabs:/p", "[1,2]").commit()
        assertEquals(TabList(), LocalStore(prefs).tabs("/p"))
    }

    @Test
    fun settingsKeepTheLockAndRebindings() {
        val s = PhoneSettings(lock = true, keys = mapOf(Shortcut.Format.name to Chord(40, ctrl = true, alt = true)))
        LocalStore(prefs).settings = s
        assertEquals(s, LocalStore(prefs).settings)
    }
}
