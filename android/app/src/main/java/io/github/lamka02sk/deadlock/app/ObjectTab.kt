package io.github.lamka02sk.deadlock.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import io.github.lamka02sk.deadlock.remote.ApplyOutcome
import io.github.lamka02sk.deadlock.remote.CompleteItem
import io.github.lamka02sk.deadlock.remote.ErrorCode
import io.github.lamka02sk.deadlock.remote.ObjectApplied
import io.github.lamka02sk.deadlock.remote.ObjectChange
import io.github.lamka02sk.deadlock.remote.ObjectDefinition
import io.github.lamka02sk.deadlock.remote.ObjectDraft
import io.github.lamka02sk.deadlock.remote.ObjectError
import io.github.lamka02sk.deadlock.remote.ObjectPlan
import io.github.lamka02sk.deadlock.remote.Properties
import io.github.lamka02sk.deadlock.remote.RemoteClient
import io.github.lamka02sk.deadlock.remote.RemoteException
import io.github.lamka02sk.deadlock.remote.Requests
import io.github.lamka02sk.deadlock.remote.Session
import io.github.lamka02sk.deadlock.remote.StructurePreview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What an object tab shows besides its draft. [definition] is the loaded one: null while loading, when gone, or for a new object. */
data class ObjectState(
    val definition: ObjectDefinition? = null,
    val loading: Boolean = false,
    val error: String? = null,
    /** `object.get` said `not_found`. */
    val gone: Boolean = false,
    val page: ObjectPage? = null,
    /** The last apply's steps and where the object ended up, until closed. */
    val outcome: ApplyOutcome? = null,
    /** The Statements to run sheet. */
    val statements: Boolean = false,
    /** A routine parameter's sheet (its index; the end adds one). */
    val param: Int? = null,
    /** A trigger's tables, from `tree.children`. */
    val tables: List<String>? = null,
    /** An apply that left the object gone (`missing`): its backup stays in sight until the object is back. */
    val missing: ApplyOutcome? = null,
    /** The object is gone and the draft is kept: Apply creates it again. */
    val vanished: Boolean = false,
)

/**
 * One object tab, on the connection's browsing session like a table tab: `object.get` (or `object.template` for
 * a new one), the draft the form edits (kept in the tab list), its plan [DEBOUNCE_MS] after every edit, Apply and
 * the outcome. [code] is the SQL editor's text when the page shows one, with its own suggestions and undo.
 * [onApplied] reloads what the change touched outside the tab.
 */
class ObjectTab(
    tab: OpenTab,
    private val client: RemoteClient,
    private val scope: CoroutineScope,
    private val failure: (Throwable) -> String,
    private val settings: () -> PhoneSettings,
    private val unappliedLabel: String,
    private val onSaved: (OpenTab) -> Unit,
    private val onApplied: (ObjectChange, ObjectApplied) -> Unit,
) {
    var tab by mutableStateOf(tab)
        private set
    var state by mutableStateOf(ObjectState())
        private set
    var draft by mutableStateOf(tab.draft)
        private set
    var code by mutableStateOf(TextFieldValue())
        private set

    /** The last plan's answer for its change; null with the change when the desktop said "No changes". */
    var planned by mutableStateOf<Pair<ObjectChange, ObjectPlan?>?>(null)
        private set

    private var session: Session? = null
    private var saving: Job? = null
    private var typing = false

    val production get() = tab.environment == "production"
    val oracle get() = (state.definition?.flavor ?: session?.engine) == "oracle"
    val postgres get() = (state.definition?.flavor ?: session?.engine) == "postgres"
    val fresh get() = tab.fresh

    val steps = Undo()
    val suggest = Suggester(scope) { t, offset -> client.call(Requests.complete(sid(), t, offset)) }

    val planner = Planner<ObjectChange>(
        scope, failure,
        preview = { c ->
            try {
                val p = client.call(Requests.objectPlan(sid(), c))
                planned = c to p
                StructurePreview(listOf(p.preview), p.hints)
            } catch (e: RemoteException) {
                if (!noChanges(e)) throw e // shown as the desktop's message
                planned = c to null
                StructurePreview(emptyList(), emptyList())
            }
        },
        apply = { c -> applied(c, client.call(Requests.objectApply(sid(), c, confirmed = true))) },
        ask = { c, _ -> c.kind != "save" || production || plan(c)?.warning != null },
        debounce = DEBOUNCE_MS,
    )

    private fun sid() = session?.session ?: throw IllegalStateException("no session")

    /** The plan answer of [c], when the last one was for it. */
    fun plan(c: ObjectChange?): ObjectPlan? = planned?.takeIf { it.first == c }?.second

    /** Shown in [s]: loads the definition, or the template of a new object, unless already loaded in that session. */
    fun show(s: Session) {
        if (session?.session == s.session && (state.definition != null || state.loading || draft != null && fresh)) return
        session = s
        if (fresh) {
            if (draft == null) return template()
            replan(now = true)
            return syncCode()
        }
        reload()
    }

    fun reload() {
        val s = session ?: return
        val ref = tab.ref ?: return
        state = state.copy(loading = true, error = null)
        scope.launch {
            try {
                val d = client.call(Requests.objectGet(s.session, ref))
                state = state.copy(definition = d, loading = false, gone = false, vanished = false, missing = null)
                // A draft kept from before (a restart) stays; otherwise the form starts from what was loaded.
                if (draft == null || draft?.props?.let { it::class } != d.props::class) setDraft(d.draft(), now = true) else replan(now = true)
                syncCode()
            } catch (e: CancellationException) {
                throw e
            } catch (e: RemoteException) {
                state = when {
                    // Gone, and the tab came back with a draft (an apply lost the object, then a restart): it can create it again.
                    e.code == ErrorCode.NotFound && draft != null && state.definition == null -> state.copy(loading = false, vanished = true).also { replan(now = true) }
                    e.code == ErrorCode.NotFound -> state.copy(loading = false, gone = true)
                    else -> state.copy(loading = false, error = failure(e))
                }
            } catch (e: Exception) {
                state = state.copy(loading = false, error = failure(e))
            }
        }
    }

    private fun template() {
        val s = session ?: return
        val ref = tab.ref ?: return
        state = state.copy(loading = true, error = null)
        scope.launch {
            try {
                val t = client.call(Requests.objectTemplate(s.session, ref.schema, ref.kind))
                state = state.copy(loading = false)
                // The name is the user's to write: the template's stands as the placeholder.
                setDraft(t.copy(`object` = t.`object`.copy(name = "")), now = true)
                placeholder = t.`object`.name
                syncCode()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state = state.copy(loading = false, error = failure(e))
            }
        }
    }

    /** A new object's name field placeholder: the template's own name. */
    var placeholder by mutableStateOf("")
        private set

    // ---- the draft

    /** The page the editor shows. */
    val page: ObjectPage?
        get() {
            val p = draft?.props ?: return null
            val all = pages(tab.ref?.kind.orEmpty(), p, oracle, postgres)
            return state.page?.takeIf { it in all } ?: firstPage(all)
        }

    fun show(page: ObjectPage) {
        state = state.copy(page = page)
        syncCode()
    }

    /** Any form field: new properties. */
    fun edit(props: Properties) = draft?.let { setDraft(it.copy(props = props)) }

    fun rename(name: String) = draft?.let { setDraft(it.copy(`object` = it.`object`.copy(name = name))) }

    /** A routine's Kind on a new one: procedure or function. */
    fun kind(kind: String) = draft?.let { setDraft(it.copy(`object` = it.`object`.copy(kind = kind))) }

    /** Revert: back to the loaded definition. */
    fun revert() {
        val d = state.definition ?: return
        setDraft(d.draft())
        syncCode()
        steps.clear()
    }

    private fun setDraft(d: ObjectDraft, now: Boolean = false) {
        draft = d
        replan(now)
        saving?.cancel()
        saving = scope.launch {
            delay(DEBOUNCE_MS)
            keep()
        }
    }

    private fun replan(now: Boolean = false) {
        val d = draft ?: return planner.clear()
        planner.changed(saveChange(state.definition, d), now)
    }

    /** The draft goes into the tab list while it differs from the loaded definition (a new one's always). */
    private fun keep() {
        val d = draft
        val dirty = unapplied(state.definition, d)
        // A new object's and a gone one's draft is all there is of it.
        saved(tab.copy(draft = d.takeIf { fresh || dirty || state.vanished }, dirty = if (dirty) unappliedLabel else null))
    }

    private fun saved(next: OpenTab) {
        tab = next
        onSaved(next)
    }

    // ---- the SQL editor

    /** The code the shown page edits. */
    val codeField: Code? get() = page?.let { p -> draft?.props?.let { codeOn(p, it, oracle, postgres) } }

    /** The editor's text follows the draft: on load, a page switch, a revert or an apply. */
    private fun syncCode(selection: Int? = null) {
        val f = codeField ?: return
        val text = draft?.props?.code(f).orEmpty()
        if (text != code.text || selection != null) {
            code = TextFieldValue(text, TextRange((selection ?: 0).coerceIn(0, text.length)))
            steps.clear()
        }
    }

    fun editCode(v: TextFieldValue) = change(v, step = false)

    private fun change(v: TextFieldValue, step: Boolean, restore: Boolean = false, now: Boolean = false) {
        val f = codeField ?: return
        if (!restore) steps.changed(code, v, step)
        val changed = v.text != code.text
        code = v
        if (typing) suggest.changed(v, now)
        if (changed) draft?.let { setDraft(it.copy(props = it.props.withCode(f, v.text))) }
    }

    /** The strip came up or went away. */
    fun typing(on: Boolean) {
        typing = on
        if (!on) strip = false
        if (on && session != null) suggest.changed(code, now = true) else suggest.stop()
    }

    /** Asked for with Complete on a hardware keyboard, where no soft keyboard brings the strip up. */
    var strip by mutableStateOf(false)
        private set

    /** The Complete shortcut, where the page has an editor. */
    fun complete() {
        if (session == null || codeField == null) return
        strip = true
        if (typing) suggest.changed(code, now = true)
    }

    fun suggestion(item: CompleteItem) {
        val (range, _) = chips(suggest.answer, code) ?: return
        change(replaced(code, range, item.insert), step = true, now = true)
    }

    fun key(k: SqlKey) = editCode(keyed(code, if (k.text == "\t") SqlKey(k.label, indentText(settings().indent)) else k))

    fun undo() {
        steps.undo(code)?.let { change(it, step = false, restore = true) }
    }

    fun redo() {
        steps.redo(code)?.let { change(it, step = false, restore = true) }
    }

    /** An error's row: its code's page, the caret at the start of its line. */
    fun jump(e: ObjectError) {
        val d = draft ?: return
        val (field, line) = errorAt(e, d.props) ?: return
        val all = pages(tab.ref?.kind.orEmpty(), d.props, oracle, postgres)
        val target = all.firstOrNull { codeOn(it, d.props, oracle, postgres) == field } ?: return
        state = state.copy(page = target, outcome = null, statements = false)
        syncCode(lineStart(d.props.code(field), line))
    }

    // ---- sheets

    fun statements(open: Boolean) {
        state = state.copy(statements = open)
    }

    fun param(i: Int?) {
        state = state.copy(param = i)
    }

    fun closeOutcome() {
        state = state.copy(outcome = null)
    }

    /** A trigger's On list: the schema's tables, and its views where INSTEAD OF triggers sit on them (Oracle, PostgreSQL). */
    fun loadTables() {
        val s = session ?: return
        val schema = tab.ref?.schema ?: return
        if (state.tables != null) return
        state = state.copy(tables = emptyList())
        scope.launch {
            try {
                val nodes = client.call(Requests.treeChildren(s.session, listOf(schema))).nodes
                val group = nodes.firstOrNull { it.kind == "group" && it.name == "Tables" }
                val tables = (group?.children ?: client.call(Requests.treeChildren(s.session, listOf(schema, "Tables"))).nodes)
                    .filter { it.kind == "table" }.map { it.name }
                // An empty group is left out of the tree: no Views node, no views.
                val views = nodes.firstOrNull { it.kind == "group" && it.name == "Views" }?.takeIf { oracle || postgres }
                    ?.let { it.children ?: client.call(Requests.treeChildren(s.session, listOf(schema, "Views"))).nodes }
                    .orEmpty().filter { it.kind == "view" }.map { it.name }
                state = state.copy(tables = tables + views)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state = state.copy(tables = null, error = failure(e))
            }
        }
    }

    // ---- apply

    /** Recompile or Revert to last valid (Oracle): their dialog is the review. */
    fun review(kind: String) {
        val ref = state.definition?.`object` ?: return
        planner.review(ObjectChange(kind, `object` = ref))
    }

    /** Cancel in the confirm dialog: back to planning the draft. */
    fun dismiss() {
        val wanted = planner.wanted
        planner.dismiss()
        if (wanted != null && wanted.kind != "save") replan(now = true)
    }

    private fun applied(c: ObjectChange, r: ObjectApplied) {
        val d = draft ?: return
        val (definition, next) = afterApply(d, r)
        val missing = if (r.outcome.state.kind == "missing") r.outcome else state.missing.takeIf { definition == null }
        state = state.copy(definition = definition, outcome = r.outcome, statements = false, missing = missing, vanished = definition == null && !fresh)
        draft = next
        definition?.let {
            // A create became the object; a name changed in the form moved it.
            if (fresh || it.`object` != tab.ref) saved(tab.copy(ref = it.`object`, name = it.`object`.name, fresh = false))
        }
        keep()
        syncCode()
        planner.clear()
        replan(now = true)
        onApplied(c, r)
    }

    companion object {
        const val DEBOUNCE_MS = 500L
    }
}
