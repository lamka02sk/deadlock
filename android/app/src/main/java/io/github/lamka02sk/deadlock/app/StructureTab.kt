package io.github.lamka02sk.deadlock.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.lamka02sk.deadlock.remote.ListsResult
import io.github.lamka02sk.deadlock.remote.RemoteClient
import io.github.lamka02sk.deadlock.remote.Requests
import io.github.lamka02sk.deadlock.remote.Session
import io.github.lamka02sk.deadlock.remote.StructureAction
import io.github.lamka02sk.deadlock.remote.StructureApplied
import io.github.lamka02sk.deadlock.remote.TableName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * One table tab's Structure tab: `structure.get` on first show and after every apply, the forms, and the
 * one [planner] every change goes through. [lists] is the session's `structure.lists`, asked once per
 * session by the app; [onApplied] reloads what the change touched outside this tab.
 */
class StructureTab(
    val tab: OpenTab,
    private val client: RemoteClient,
    private val scope: CoroutineScope,
    private val failure: (Throwable) -> String,
    private val lists: suspend (Long) -> ListsResult,
    private val onApplied: (StructureAction, StructureApplied) -> Unit,
) {
    var state by mutableStateOf(StructureState())
        private set

    /** The Structure tab is the one showing (rather than Data). */
    var showing by mutableStateOf(false)

    private var session: Session? = null

    val production get() = tab.environment == "production"

    val planner = Planner<StructureAction>(
        scope, failure,
        preview = { a -> client.call(Requests.structurePreview(sid(), tab.schema, tab.name, a)) },
        apply = { a -> applied(a, client.call(Requests.structureApply(sid(), tab.schema, tab.name, a, confirmed = true))) },
        ask = { a, hints -> mustConfirm(production, a.kind, hints) },
    )

    private fun sid() = session?.session ?: throw IllegalStateException("no session")

    /** Shown in [s]: loads the structure and the lists unless already loaded in that session. */
    fun show(s: Session) {
        if (session?.session == s.session && (state.structure != null || state.loading)) return
        session = s
        reload()
        scope.launch {
            try {
                val l = lists(s.session)
                state = state.copy(lists = l)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state = state.copy(error = failure(e))
            }
        }
    }

    fun reload() {
        val s = session ?: return
        state = state.copy(loading = true, error = null)
        scope.launch {
            state = try {
                state.copy(structure = client.call(Requests.structureGet(s.session, tab.schema, tab.name)), loading = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state.copy(loading = false, error = failure(e))
            }
        }
    }

    private fun applied(a: StructureAction, r: StructureApplied) {
        state = state.copy(form = null, menu = null, structure = r.structure ?: state.structure)
        planner.clear()
        onApplied(a, r)
    }

    // ---- forms

    /** Opens or changes the form; its action previews 300 ms later. */
    fun edit(form: StructureForm?) {
        val was = state.form
        state = state.copy(form = form)
        if (form == null) return planner.clear()
        planner.changed(form.action(), now = was == null || was::class != form::class)
    }

    fun addColumn() {
        val type = state.lists?.column_types?.firstOrNull() ?: "int"
        edit(StructureForm.Column(blankColumn(type)))
    }

    fun editColumn(i: Int) {
        val s = state.structure ?: return
        if (s.view) return
        val f = s.forms.getOrNull(i) ?: return
        edit(StructureForm.Column(f, edit = f.name, base = f))
    }

    fun addIndex() = edit(StructureForm.Index(kind = state.lists?.index_kinds?.firstOrNull() ?: "index"))

    fun addCheck() = edit(StructureForm.Check())

    /** The foreign key form, on the schema's first other table; its tables come from `tree.children`. */
    fun addForeignKey() {
        val actions = state.lists?.fk_actions.orEmpty()
        val first = state.structure?.columns?.firstOrNull()?.name.orEmpty()
        edit(StructureForm.ForeignKey(pairs = listOf(first to ""), onDelete = actions.firstOrNull().orEmpty(), onUpdate = actions.firstOrNull().orEmpty()))
        loadTables()
    }

    private fun loadTables() {
        val s = session ?: return
        if (state.tables != null) return pickFirstTable()
        scope.launch {
            try {
                val nodes = client.call(Requests.treeChildren(s.session, listOf(tab.schema))).nodes
                val group = nodes.firstOrNull { it.kind == "group" && it.name == "Tables" }
                val tables = (group?.children ?: client.call(Requests.treeChildren(s.session, listOf(tab.schema, "Tables"))).nodes)
                    .filter { it.kind == "table" }.map { it.name }
                state = state.copy(tables = tables)
                pickFirstTable()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state = state.copy(error = failure(e))
            }
        }
    }

    private fun pickFirstTable() {
        val f = state.form as? StructureForm.ForeignKey ?: return
        if (f.table == null) state.tables?.let { t -> (t.firstOrNull { it != tab.name } ?: t.firstOrNull())?.let(::pickTable) }
    }

    /** The referenced table: its columns come from its `structure.get`; empty referenced columns take its key. */
    fun pickTable(name: String) {
        val f = state.form as? StructureForm.ForeignKey ?: return
        edit(f.copy(table = TableName(tab.schema, name)))
        val s = session ?: return
        val known = state.refs[name]
        if (known != null) return fillRefs(name)
        scope.launch {
            try {
                val r = if (name == tab.name) state.structure else client.call(Requests.structureGet(s.session, tab.schema, name))
                if (r != null) state = state.copy(refs = state.refs + (name to r))
                fillRefs(name)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state = state.copy(error = failure(e))
            }
        }
    }

    private fun fillRefs(name: String) {
        val f = state.form as? StructureForm.ForeignKey ?: return
        val r = state.refs[name] ?: return
        val key = r.columns.firstOrNull { it.primary_key } ?: r.columns.firstOrNull() ?: return
        val names = r.columns.map { it.name }
        edit(f.copy(pairs = f.pairs.map { (c, to) -> c to (to.takeIf { it in names } ?: key.name) }))
    }

    // ---- drops

    /** An index, foreign key or check row's sheet. */
    fun menu(m: Pair<String, String>?) {
        state = state.copy(menu = m)
    }

    /** A drop opens its dialog, which is the review; the form under it (Drop column) stays. */
    fun drop(kind: String, name: String) {
        state = state.copy(menu = null)
        planner.review(dropAction(kind, name))
    }

    /** Cancel in the confirm dialog: a form under it previews its own change again. */
    fun dismiss() {
        val wanted = planner.wanted
        planner.dismiss()
        val f = state.form
        val formAction = f?.action()
        if (wanted != null && wanted != formAction) planner.changed(formAction, now = true)
    }
}
