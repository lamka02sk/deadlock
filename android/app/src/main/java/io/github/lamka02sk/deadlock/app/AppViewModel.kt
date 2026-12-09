package io.github.lamka02sk.deadlock.app

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.lamka02sk.deadlock.R
import io.github.lamka02sk.deadlock.remote.Connection
import io.github.lamka02sk.deadlock.remote.ErrorCode
import io.github.lamka02sk.deadlock.remote.FileEntry
import io.github.lamka02sk.deadlock.remote.HistoryEntry
import io.github.lamka02sk.deadlock.remote.SettingsResult
import io.github.lamka02sk.deadlock.remote.SettingsSetParams
import io.github.lamka02sk.deadlock.remote.KeystoreTokenStore
import io.github.lamka02sk.deadlock.remote.LinkEvent
import io.github.lamka02sk.deadlock.remote.Paired
import io.github.lamka02sk.deadlock.remote.Project
import io.github.lamka02sk.deadlock.remote.Reconnector
import io.github.lamka02sk.deadlock.remote.RemoteClient
import io.github.lamka02sk.deadlock.remote.RemoteException
import io.github.lamka02sk.deadlock.remote.RemoteJson
import io.github.lamka02sk.deadlock.remote.Requests
import io.github.lamka02sk.deadlock.remote.Session
import io.github.lamka02sk.deadlock.remote.ListsResult
import io.github.lamka02sk.deadlock.remote.NewConnectionParams
import io.github.lamka02sk.deadlock.remote.StructureAction
import io.github.lamka02sk.deadlock.remote.StructureApplied
import io.github.lamka02sk.deadlock.remote.State
import io.github.lamka02sk.deadlock.remote.KindInfo
import io.github.lamka02sk.deadlock.remote.ObjectApplied
import io.github.lamka02sk.deadlock.remote.ObjectChange
import io.github.lamka02sk.deadlock.remote.ObjectRef
import io.github.lamka02sk.deadlock.remote.RoutineProps
import io.github.lamka02sk.deadlock.remote.StructurePreview
import io.github.lamka02sk.deadlock.ui.components.Root
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import java.io.IOException

/** Where the app is. Root screens switch through the bottom nav; the others are pushed on top. */
/**
 * The stack with tab [id]'s screens gone, and a screen left twice in a row by that (Open tabs, opened from the
 * tab and again from the screen under it) once, so Back does not land on the screen already shown.
 */
fun List<Screen>.withoutTab(id: String): List<Screen> {
    val left = filter { it != Screen.Table(id) && it != Screen.Query(id) && it != Screen.Object(id) }
    return left.filterIndexed { i, s -> i == 0 || s != left[i - 1] }.ifEmpty { listOf(Screen.Home(Root.Connections)) }
}

sealed interface Screen {
    data class Home(val root: Root) : Screen
    data object Projects : Screen
    data object Tabs : Screen

    /** One connection's object browser. */
    data class Browser(val connection: String) : Screen

    /** Search across connected databases, or in one connection when [scope] is set. */
    data class Search(val scope: String?) : Screen

    /** A table tab's data, by tab id. */
    data class Table(val tab: String) : Screen

    /** A query or console tab, by tab id. */
    data class Query(val tab: String) : Screen

    /** The New table form of the open browser's schema. */
    data object NewTable : Screen

    /** An object tab's editor, by tab id. */
    data class Object(val tab: String) : Screen

    /** The New connection form of the open project. */
    data object NewConnection : Screen

    /** Settings → Keyboard shortcuts. */
    data object Shortcuts : Screen
}

/**
 * The one ViewModel: owns the client, the reconnector and the stored pairing, and holds every piece of
 * state the screens read. Server calls run on [viewModelScope]; the client does its socket work on IO.
 */
class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val tokens = KeystoreTokenStore(app)
    private val store = LocalStore(app.getSharedPreferences("local", Context.MODE_PRIVATE))
    private val client = RemoteClient(viewModelScope)
    private val machine = LinkMachine(viewModelScope)
    private val reconnector = Reconnector(viewModelScope, client.state, ::connectOnce, sleep = { ms ->
        nextAttemptAt = SystemClock.elapsedRealtime() + ms
        delay(ms)
    })

    var paired by mutableStateOf(tokens.load())
        private set
    var pairForm by mutableStateOf(PairForm(name = Build.MODEL ?: ""))
        private set
    val link get() = machine.link

    /** `hello`'s server string, such as "Deadlock 0.1.6". */
    var server by mutableStateOf("")
        private set

    /** When the reconnector tries next, on the [SystemClock.elapsedRealtime] clock. */
    var nextAttemptAt by mutableLongStateOf(0L)
        private set

    var projects by mutableStateOf<List<Project>?>(null)
        private set
    var projectsError by mutableStateOf<String?>(null)
        private set
    var project by mutableStateOf(store.project)
        private set

    var connections by mutableStateOf<List<Connection>?>(null)
        private set
    var states by mutableStateOf<Map<String, ConnState>>(emptyMap())
        private set
    var connectionsError by mutableStateOf<String?>(null)
        private set
    var prompt by mutableStateOf<Prompt?>(null)
        private set

    var tabs by mutableStateOf(project?.let { store.tabs(it.path) } ?: TabList())
        private set
    var settings by mutableStateOf(store.settings)
        private set

    /** The open object browser; kept while its connection's session lives. */
    var browser by mutableStateOf<BrowserState?>(null)
        private set
    var search by mutableStateOf(SearchState())
        private set

    var files by mutableStateOf(FilesState())
        private set
    var history by mutableStateOf(HistoryState())
        private set

    /** The desktop's Safety settings; null until `settings.get` answers. */
    var safety by mutableStateOf<SettingsResult?>(null)
        private set
    var safetyError by mutableStateOf<String?>(null)
        private set

    /** A file tab asked to close with unsaved changes: Save, Discard or Cancel. */
    var closing by mutableStateOf<OpenTab?>(null)
        private set

    /** A query, console or file tab asked to close with its transaction open: Commit, Roll back or Cancel. */
    var closingTx by mutableStateOf<OpenTab?>(null)
        private set

    /** The lock screen is up; it starts up when the lock is on, and comes back after [LOCK_AFTER_MS] away. */
    var locked by mutableStateOf(store.settings.lock)
        private set
    var lockError by mutableStateOf<String?>(null)
        private set

    /** The phone has a screen lock (or fingerprint) to unlock with; the activity says, on each start. */
    var canLock by mutableStateOf(true)
    private val lockTimer = LockTimer(SystemClock::elapsedRealtime)

    /** The Shortcuts screen's row waiting for its new chord, and the last chord refused for it. */
    var recording by mutableStateOf<Shortcut?>(null)
        private set
    var refusal by mutableStateOf<Refusal?>(null)
        private set
    private var historyJob: Job? = null
    private var historyTyping: Job? = null

    /** A short confirmation such as "Copied", gone after two seconds. */
    var notice by mutableStateOf<String?>(null)
        private set
    private var noticeJob: Job? = null
    private var searchJob: Job? = null

    /** Calls made in a burst (search and the schema sheet per connection, a refresh's open nodes): a few at a time, as the desktop stops reading at 8. */
    private val fanOut = Semaphore(3)

    /** Each engine's colouring once `words` answered for it; the words are fixed per engine, so once per run. */
    var syntaxes by mutableStateOf<Map<String, SqlSyntax>>(emptyMap())
        private set
    private val askingWords = mutableSetOf<String>()

    /** Open table tabs' views, made when a tab is first shown. */
    private val tables = mutableMapOf<String, TableTab>()

    /** Open table tabs' Structure tabs, made when a tab is first shown. */
    private val structures = mutableMapOf<String, StructureTab>()

    /** `structure.lists` per session: asked once. */
    private val lists = mutableMapOf<Long, ListsResult>()

    /** The browser's or a table tab's Rename, Truncate or Drop dialog. */
    var tableAsk by mutableStateOf<TableAsk?>(null)
        private set
    val tableAskPlanner = Planner<StructureAction>(
        viewModelScope, ::failure,
        preview = { a -> tableAsk!!.let { client.call(Requests.structurePreview(it.session, it.schema, it.table, a)) } },
        apply = { a ->
            val t = tableAsk!!
            val r = client.call(Requests.structureApply(t.session, t.schema, t.table, a, confirmed = true))
            tableAsk = null
            applied(t.connection, t.session, t.schema, t.table, a, r)
        },
        ask = { _, _ -> false }, // the dialog is the review
    )

    /** The New table form; null when not open. */
    var newTable by mutableStateOf<NewTableDraft?>(null)
        private set
    private var newTableSession = 0L
    val newTablePlanner = Planner<StructureAction>(
        viewModelScope, ::failure,
        preview = { a -> client.call(Requests.structurePreview(newTableSession, newTable!!.schema, "", a)) },
        apply = { a ->
            val t = newTable!!
            val r = client.call(Requests.structureApply(newTableSession, t.schema, "", a, confirmed = true))
            stack.remove(Screen.NewTable)
            newTable = null
            applied(t.connection, newTableSession, t.schema, a.table?.name?.trim().orEmpty(), a, r)
        },
        ask = { a, hints -> mustConfirm(connections?.firstOrNull { it.id == newTable?.connection }?.environment == "production", a.kind, hints) },
    )
    var newTableLists by mutableStateOf<ListsResult?>(null)
        private set

    /** The New connection form; null when not open. Its password and SSH secret live only here. */
    var newConnection by mutableStateOf<NewConnectionState?>(null)
        private set
    private var newConnectionJob: Job? = null

    /** Open object tabs' editors, made when first shown; they use the connection's browsing session. */
    private val objects = mutableMapOf<String, ObjectTab>()

    /** `object.kinds` per session: asked once; empty on an engine without object editors. */
    var kinds by mutableStateOf<Map<Long, List<KindInfo>>>(emptyMap())
        private set

    /** The browser's or an object editor's Drop or Rename dialog. */
    var objectAsk by mutableStateOf<ObjectAsk?>(null)
        private set
    val objectAskPlanner = Planner<ObjectChange>(
        viewModelScope, ::failure,
        preview = { c ->
            val p = client.call(Requests.objectPlan(objectAsk!!.session, c))
            StructurePreview(listOf(p.preview), listOfNotNull(p.warning) + p.hints)
        },
        apply = { c ->
            val a = objectAsk!!
            val r = client.call(Requests.objectApply(a.session, c, confirmed = true))
            // A failed step is no wire error: the dialog says what stopped it and stays.
            if (r.outcome.state.kind != "changed") throw IllegalStateException(r.outcome.errors.firstOrNull()?.message ?: r.outcome.state.kind)
            objectAsk = null
            objectChanged(a, c, r)
        },
        ask = { _, _ -> false }, // the dialog is the review
    )

    /** Open query and console tabs, each with its own session, made when first shown. */
    private val queries = mutableMapOf<String, QueryTab>()

    /** Every session's transaction, so tabs on one session agree. */
    private val txs = Transactions()

    /** The Connection and schema sheet's schema lists, by connection. */
    var schemaLists by mutableStateOf<Map<String, NodeLoad>>(emptyMap())
        private set

    val stack = mutableStateListOf<Screen>(if (project != null) Screen.Home(Root.Connections) else Screen.Projects)

    init {
        viewModelScope.launch {
            client.state.collect { if (it is State.Disconnected || it is State.Failed) machine.dropped() }
        }
        viewModelScope.launch {
            client.events.collect { e ->
                if (e.event == "link") runCatching { onLink(RemoteJson.decodeFromJsonElement(LinkEvent.serializer(), e.params)) }
            }
        }
        if (paired != null) reconnector.start()
    }

    // ---- pairing and the link

    fun editPair(form: PairForm) {
        pairForm = form.copy(invalid = form.invalid.intersect(form.validate()), error = null)
    }

    fun pair() {
        val f = pairForm
        val invalid = f.validate()
        pairForm = f.copy(invalid = invalid, error = null)
        if (invalid.isNotEmpty() || f.busy) return
        pairForm = pairForm.copy(busy = true)
        val host = f.address.trim()
        val port = f.port.toInt()
        viewModelScope.launch {
            try {
                // A new socket per attempt; the timeout covers a computer that accepts and never answers.
                val r = withTimeout(HANDSHAKE_MS) { client.pair(host, port, f.code, f.name.trim()) }
                val p = Paired(host, port, r.token, r.device_id)
                tokens.save(p)
                pairForm = PairForm(address = host, port = f.port, name = f.name)
                selectProject(null)
                stack.clear()
                stack.add(Screen.Projects)
                paired = p
                machine.reset()
                reconnector.start()
            } catch (e: CancellationException) {
                if (e !is TimeoutCancellationException) throw e
                client.close()
                pairForm = pairForm.copy(busy = false, error = pairError(e))
            } catch (e: Exception) {
                pairForm = pairForm.copy(busy = false, error = pairError(e))
            }
        }
    }

    /** Unpair, Pair again, Pair with another computer: forget the computer and show Pair. */
    fun forgetPairing() {
        reconnector.stop()
        client.close()
        tokens.clear()
        machine.reset()
        selectProject(null)
        projects = null
        paired = null
        pairForm = PairForm(name = pairForm.name)
        stack.clear()
        stack.add(Screen.Projects)
    }

    fun tryNow() = reconnector.start()

    private suspend fun connectOnce() {
        val p = paired ?: throw IOException("not paired")
        try {
            val hello = try {
                withTimeout(HANDSHAKE_MS) { client.connect(p.host, p.port, p.token) }
            } catch (e: TimeoutCancellationException) {
                client.close()
                throw IOException("timed out") // not a cancellation: the reconnector must keep going
            }
            server = hello.server
            machine.up()
            refresh()
        } catch (e: RemoteException) {
            if (e.code == ErrorCode.Unauthorized) {
                tokens.clear()
                machine.unauthorized()
            } else machine.failed()
            throw e
        } catch (e: IOException) {
            machine.failed()
            throw e
        }
    }

    /** After every (re)connect: reload the lists and reconcile sessions the desktop may have dropped. */
    private fun refresh() {
        loadProjects()
        loadConnections()
    }

    private fun onLink(e: LinkEvent) {
        if (e.state != "lost") return
        queries.values.forEach { it.linkLost(e.session, e.message ?: str(R.string.failed_generic)) }
        val id = states.entries.firstOrNull { (it.value as? ConnState.Connected)?.session?.session == e.session }?.key ?: return
        states = states + (id to ConnState.Failed(e.message ?: str(R.string.failed_generic)))
        viewModelScope.launch { runCatching { client.call(Requests.sessionClose(e.session)) } }
    }

    // ---- projects and connections

    private fun loadProjects() = viewModelScope.launch {
        try {
            projects = client.call(Requests.projectsList()).projects
            projectsError = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            projectsError = failure(e)
        }
    }

    private fun loadConnections() {
        val p = project ?: return
        viewModelScope.launch {
            try {
                val list = client.call(Requests.projectsConnections(p.path)).connections
                val sessions = client.call(Requests.sessionList()).sessions
                if (project != p) return@launch
                connections = list
                // Tabs' own sessions are theirs; the connection's state is its browsing session.
                val own = queries.values.mapNotNull { it.session?.session }.toSet()
                states = reconcile(states, p.path, sessions.filter { it.session !in own })
                queries.values.forEach { it.reconcile(sessions) }
                connectionsError = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                connectionsError = failure(e)
            }
        }
    }

    private fun selectProject(p: Project?) {
        project = p
        store.project = p
        connections = null
        states = emptyMap()
        connectionsError = null
        prompt = null
        tabs = p?.let { store.tabs(it.path) } ?: TabList()
        browser = null
        tables.clear() // their views went with the old project's sessions
        structures.clear()
        lists.clear()
        tableAsk = null
        newTable = null
        newConnectionJob?.cancel()
        newConnection = null
        objects.clear()
        objectAsk = null
        queries.values.forEach { it.close() }
        queries.clear()
        schemaLists = emptyMap()
        files = FilesState()
        history = HistoryState()
        closing = null
    }

    fun openProject(p: Project) {
        if (p != project) selectProject(p)
        stack.clear()
        stack.add(Screen.Home(Root.Connections))
        loadConnections()
    }

    /** [open]: the object browser opens once connected (a connection just made on the phone). */
    fun connect(c: Connection, password: String? = null, sshSecret: String? = null, open: Boolean = false) {
        val p = project ?: return
        prompt = null
        states = states + (c.id to ConnState.Connecting)
        viewModelScope.launch {
            val next = try {
                ConnState.Connected(client.call(Requests.sessionOpen(p.path, c.id, password, sshSecret)))
            } catch (e: CancellationException) {
                throw e
            } catch (e: RemoteException) {
                when (e.code) {
                    ErrorCode.PasswordRequired -> ConnState.NotConnected.also { prompt = Prompt(c, ssh = false) }
                    ErrorCode.SshSecretRequired -> ConnState.NotConnected.also { prompt = Prompt(c, ssh = true, password = password) }
                    else -> ConnState.Failed(failure(e))
                }
            } catch (e: Exception) {
                ConnState.Failed(failure(e))
            }
            if (project != p) return@launch
            states = states + (c.id to next)
            if (open && next is ConnState.Connected) openBrowser(c)
        }
    }

    /** The dialog's Connect: a password, or the SSH secret with the password given before it. */
    fun answerPrompt(text: String) {
        val q = prompt ?: return
        q.tab?.let { id ->
            prompt = null
            val t = queries[id] ?: return
            return if (q.ssh) t.open(q.password, text) else t.open(text)
        }
        if (q.ssh) connect(q.connection, q.password, text) else connect(q.connection, text)
    }

    fun dismissPrompt() {
        prompt = null
    }

    fun disconnect(c: Connection) {
        val s = (states[c.id] as? ConnState.Connected)?.session ?: return
        viewModelScope.launch {
            try {
                client.call(Requests.sessionClose(s.session))
                states = states + (c.id to ConnState.NotConnected)
                connectionsError = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                connectionsError = failure(e)
            }
        }
    }

    // ---- phone-only state

    private fun saveTabs(next: TabList) {
        tabs = next
        project?.let { store.saveTabs(it.path, next) }
    }

    /** Closes a tab; a file tab with unsaved changes asks first, unless [force]. */
    fun closeTab(id: String, force: Boolean = false) {
        val t = tabs.tabs.firstOrNull { it.id == id }
        if (!force && t?.kind == TabKind.File && (queries[id]?.dirty ?: t.unsaved)) {
            closing = t
            return
        }
        // Closing its session would roll the transaction back without a word.
        if (t != null && queries[id]?.tx.uncommitted) {
            closingTx = t
            return
        }
        if (closing?.id == id) closing = null
        tables.remove(id)?.close()
        structures.remove(id)
        objects.remove(id)
        queries.remove(id)?.close()
        saveTabs(tabs.close(id))
        val next = stack.withoutTab(id)
        if (next != stack.toList()) {
            stack.clear()
            stack.addAll(next)
        }
    }

    fun dismissClosing() {
        closing = null
    }

    /** The transaction question's Commit or Roll back; a failure opens the tab, which shows why. */
    fun finishAndClose(commit: Boolean) {
        val t = closingTx ?: return
        closingTx = null
        val q = queries[t.id] ?: return closeTab(t.id, force = true)
        q.finish(commit) { ok -> if (ok) closeTab(t.id, force = true) else showTab(t) }
    }

    fun dismissClosingTx() {
        closingTx = null
    }

    /** The close question's Save: written, then closed; a refusal (stale, gone) opens the tab, which asks. */
    fun saveAndClose() {
        val t = closing ?: return
        closing = null
        query(t.id)?.saveFile { ok -> if (ok) closeTab(t.id, force = true) else showTab(t) }
    }

    /** Opens [table] of [connection] in a tab, or switches to the tab it already has. */
    fun openTable(connection: String, schema: String, table: String, view: Boolean = false) {
        val conn = connections?.firstOrNull { it.id == connection } ?: return
        val id = tableTabId(connection, schema, table)
        val tab = tabs.tabs.firstOrNull { it.id == id }
            ?: OpenTab(id, TabKind.Table, table, connection, conn.environment, schema = schema, view = view)
        saveTabs(tabs.open(tab))
        push(Screen.Table(id))
    }

    /** A row of Open tabs. */
    fun showTab(t: OpenTab) {
        val screen = when (t.kind) {
            TabKind.Table -> Screen.Table(t.id)
            TabKind.Query, TabKind.Console, TabKind.File -> Screen.Query(t.id)
            TabKind.Object -> Screen.Object(t.id)
        }
        saveTabs(tabs.copy(current = t.id))
        push(screen)
    }

    /** The connection of the screen Open tabs was opened from: "New query" and "Console" use it. */
    fun tabsContext(): String? = when (val from = stack.getOrNull(stack.lastIndex - 1)) {
        is Screen.Browser -> from.connection
        is Screen.Table -> tabs.tabs.firstOrNull { it.id == from.tab }?.connection
        is Screen.Query -> tabs.tabs.firstOrNull { it.id == from.tab }?.connection
        is Screen.Object -> tabs.tabs.firstOrNull { it.id == from.tab }?.connection
        else -> null
    }

    /** A new query tab on [connection], titled "Query N", holding [text]. */
    fun newQuery(connection: String, text: String = "") {
        val conn = connections?.firstOrNull { it.id == connection } ?: return
        val n = nextQueryNumber(tabs.tabs, str(R.string.query_title_prefix))
        val tab = OpenTab("query:${System.currentTimeMillis()}", TabKind.Query, str(R.string.query_title_prefix) + " " + n, connection, conn.environment, text = text)
        saveTabs(tabs.open(tab))
        push(Screen.Query(tab.id))
    }

    /** Opens [connection]'s console tab, or switches to it. */
    fun openConsole(connection: String) {
        val conn = connections?.firstOrNull { it.id == connection } ?: return
        val id = consoleTabId(connection)
        val tab = tabs.tabs.firstOrNull { it.id == id }
            ?: OpenTab(id, TabKind.Console, getApplication<Application>().getString(R.string.console_title, conn.name), connection, conn.environment)
        saveTabs(tabs.open(tab))
        push(Screen.Query(id))
    }

    fun query(id: String): QueryTab? {
        val t = tabs.tabs.firstOrNull { it.id == id && it.kind in queryKinds } ?: return null
        val p = project ?: return null
        return queries.getOrPut(id) {
            QueryTab(
                t, p.path, client, viewModelScope, txs, ::failure, ::str, { settings },
                onSaved = { saved -> saveTabs(tabs.update(saved.id) { saved }) },
                onPrompt = { ssh, password ->
                    connections?.firstOrNull { it.id == queries[id]?.tab?.connection }?.let { prompt = Prompt(it, ssh, password, tab = id) }
                },
            )
        }
    }

    /** `words` for [engine], unless known or asked; a failure asks again next time. */
    fun loadWords(engine: String) {
        if (engine == "redis" || engine in syntaxes || !askingWords.add(engine)) return
        viewModelScope.launch {
            try {
                syntaxes = syntaxes + (engine to sqlSyntax(engine, client.call(Requests.words(engine))))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // the default list colours meanwhile
            } finally {
                askingWords.remove(engine)
            }
        }
    }

    /** The Connection and schema sheet opened: the schemas of every connected connection (root of `tree.children`). */
    fun loadSchemas() {
        for (c in connections.orEmpty()) {
            val s = sessionOf(c.id) ?: continue
            if (schemaLists[c.id] is NodeLoad.Loaded) continue
            schemaLists = schemaLists + (c.id to NodeLoad.Loading)
            viewModelScope.launch {
                val load = try {
                    NodeLoad.Loaded(fanOut.withPermit { client.call(Requests.treeChildren(s.session, emptyList())) }.nodes.filter { it.kind == "database" })
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    NodeLoad.Failed(failure(e))
                }
                schemaLists = schemaLists + (c.id to load)
            }
        }
    }

    /** The sheet's rows: every connection, with its schemas when connected; [tab]'s own counts as connected. */
    fun sheetConnections(tab: QueryTab?): List<SheetConn> = connections.orEmpty().map { c ->
        val browsing = sessionOf(c.id)
        val own = tab?.session?.takeIf { tab.tab.connection == c.id }
        val s = browsing ?: own
        SheetConn(c, s?.server_version, if (s == null) null else schemaLists[c.id] ?: own?.schema?.let { NodeLoad.Loaded(listOf(io.github.lamka02sk.deadlock.remote.ObjectNode(it, "database"))) }, browsing?.schema)
    }

    fun copyQueryCell(id: String) {
        queries[id]?.state?.cell?.text?.let(::copy)
    }

    fun table(id: String): TableTab? {
        val t = tabs.tabs.firstOrNull { it.id == id } ?: return null
        return tables.getOrPut(id) {
            TableTab(
                t, client, viewModelScope, ::failure,
                onLost = { states = states + (t.connection to ConnState.NotConnected) },
                onSaved = { saved -> saveTabs(tabs.update(saved.id) { saved }) },
                pendingLabel = { n -> getApplication<Application>().resources.getQuantityString(R.plurals.pending_changes, n, n) },
                txs = txs,
            )
        }
    }

    /** The table screen is showing: open its view in the connection's session, when there is one. */
    fun showTable(id: String) {
        val t = table(id) ?: return
        sessionOf(t.tab.connection)?.let(t::show)
    }

    fun structure(id: String): StructureTab? {
        val t = tabs.tabs.firstOrNull { it.id == id && it.kind == TabKind.Table } ?: return null
        return structures.getOrPut(id) {
            StructureTab(t, client, viewModelScope, ::failure, ::listsOf) { a, r ->
                sessionOf(t.connection)?.let { applied(t.connection, it.session, t.schema, t.name, a, r) }
            }
        }
    }

    /** The Structure tab is showing: `structure.get` in the connection's session. */
    fun showStructure(id: String) {
        val s = structure(id) ?: return
        sessionOf(s.tab.connection)?.let(s::show)
    }

    private suspend fun listsOf(session: Long): ListsResult =
        lists[session] ?: client.call(Requests.structureLists(session)).also { lists[session] = it }

    /**
     * A structure change ran on [table]: the open tab of it takes the new structure, reopens its data, closes
     * (a drop) or follows the new name; the browser and the session's autocomplete catch up.
     */
    private fun applied(connection: String, session: Long, schema: String, table: String, a: StructureAction, r: StructureApplied) {
        val reload = reloadAfter(a)
        viewModelScope.launch { runCatching { client.call(Requests.completeRefresh(session)) } }
        val id = tableTabId(connection, schema, table)
        if (reload.data) tables[id]?.reopen()
        if (reload.structure) structures[id]?.let { if (r.structure != null && it.state.structure != r.structure) it.reload() }
        if (reload.close) closeTab(id, force = true)
        reload.renamed?.let { retab(id, connection, schema, it) }
        if (reload.tree && browser?.connection?.id == connection) refreshBrowser()
        reload.open?.let { name ->
            openTable(connection, schema, name)
            structure(tableTabId(connection, schema, name))?.showing = true
        }
    }

    /** A renamed table's tab: same place in the list, the new name and id; its views open again under it. */
    private fun retab(old: String, connection: String, schema: String, to: String) {
        if (tabs.tabs.none { it.id == old }) return
        val id = tableTabId(connection, schema, to)
        val structure = structures.remove(old)?.showing == true
        tables.remove(old)?.close()
        val next = tabs.update(old) { it.copy(id = id, name = to, dirty = null) }
        saveTabs(if (next.current == old) next.copy(current = id) else next)
        stack.replaceAll { if (it == Screen.Table(old)) Screen.Table(id) else it }
        if (structure) structure(id)?.showing = true
    }

    // ---- object editors

    /** Opens [ref] of [connection] in an object tab, or switches to the tab it has. */
    fun openObject(connection: String, ref: ObjectRef) {
        val conn = connections?.firstOrNull { it.id == connection } ?: return
        val tab = tabs.tabs.firstOrNull { it.kind == TabKind.Object && it.connection == connection && it.ref == ref && !it.fresh }
            ?: OpenTab("object:${System.currentTimeMillis()}", TabKind.Object, ref.name, connection, conn.environment, schema = ref.schema, ref = ref)
        saveTabs(tabs.open(tab))
        push(Screen.Object(tab.id))
    }

    /** The browser's New → a kind: a new object tab in the browser's schema, from `object.template`. */
    fun newObject(kind: String) {
        val b = browser ?: return
        val schema = b.schema ?: return
        val name = getApplication<Application>().getString(R.string.object_new_title, kind.replace('_', ' '))
        val tab = OpenTab(
            "object:${System.currentTimeMillis()}", TabKind.Object, name, b.connection.id, b.connection.environment,
            schema = schema, ref = ObjectRef(schema, "", kind), fresh = true,
        )
        saveTabs(tabs.open(tab))
        push(Screen.Object(tab.id))
    }

    fun objectTab(id: String): ObjectTab? {
        val t = tabs.tabs.firstOrNull { it.id == id && it.kind == TabKind.Object } ?: return null
        return objects.getOrPut(id) {
            ObjectTab(
                t, client, viewModelScope, ::failure, { settings }, str(R.string.object_unapplied),
                onSaved = { saved -> saveTabs(tabs.update(saved.id) { saved }) },
                onApplied = { c, r -> objectApplied(t.connection, c, r) },
            )
        }
    }

    /** The object screen is showing: load in the connection's browsing session. */
    fun showObject(id: String) {
        val o = objectTab(id) ?: return
        sessionOf(o.tab.connection)?.let(o::show)
    }

    /** The session's kinds, once: the New sheet lists them and Rename asks them. */
    private fun loadKinds(s: Session) {
        if (s.session in kinds || s.engine == "redis") return
        viewModelScope.launch {
            val k = try {
                client.call(Requests.objectKinds(s.session)).kinds
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList() // unsupported: no object editors here
            }
            kinds = kinds + (s.session to k)
        }
    }

    fun kindsOf(connection: String): List<KindInfo> = sessionOf(connection)?.let { kinds[it.session] }.orEmpty()

    /** An object tab applied a change: autocomplete catches up, the browser too when the tree changed. */
    private fun objectApplied(connection: String, c: ObjectChange, r: ObjectApplied) {
        sessionOf(connection)?.let { s -> viewModelScope.launch { runCatching { client.call(Requests.completeRefresh(s.session)) } } }
        val moved = c.kind != "save" || c.old == null || r.definition?.`object` != c.old
        if (moved && browser?.connection?.id == connection) refreshBrowser()
    }

    /** Routines' Call…: a new query tab with the call statement, not run. */
    fun callRoutine(id: String) {
        val o = objects[id] ?: return
        val d = o.draft ?: return
        if (o.postgres) return newQuery(o.tab.connection, postgresCall(d.`object`))
        val r = d.props as? RoutineProps ?: return
        newQuery(o.tab.connection, callStatement(d.`object`, r, o.oracle))
    }

    /** Drop… or Rename… of [ref]; a drop's dialog previews at once, a rename's when a new name is typed. */
    fun askObject(connection: String, ref: ObjectRef, kind: String) {
        val s = sessionOf(connection) ?: return
        // PostgreSQL: the name alone; the desktop keeps a routine's argument types and a trigger's table.
        val postgres = connections?.firstOrNull { it.id == connection }?.engine == "postgres"
        objectAsk = ObjectAsk(connection, s.session, ref, kind, if (kind != "rename") "" else if (postgres) bareName(ref.kind, ref.name) else ref.name)
        objectAskPlanner.clear()
        if (kind == "drop") objectAskPlanner.review(ObjectChange("drop", `object` = ref))
    }

    fun editObjectRename(text: String) {
        val a = objectAsk ?: return
        objectAsk = a.copy(to = text)
        objectAskPlanner.changed(if (text.isBlank() || text.trim() == a.ref.name || text.trim() == bareName(a.ref.kind, a.ref.name)) null else ObjectChange("rename", `object` = a.ref, to = text.trim()))
    }

    fun confirmObjectAsk() = objectAskPlanner.confirm()

    fun dismissObjectAsk() {
        objectAskPlanner.clear()
        objectAsk = null
    }

    /** A drop closes the object's tabs; a rename moves them, an unapplied draft with them. */
    private fun objectChanged(a: ObjectAsk, c: ObjectChange, r: ObjectApplied) {
        objectApplied(a.connection, c, r)
        for (t in tabs.tabs.filter { it.kind == TabKind.Object && it.connection == a.connection && it.ref == a.ref && !it.fresh }) {
            if (c.kind == "drop") closeTab(t.id, force = true)
            else {
                // The desktop's name for it: a PostgreSQL routine keeps its argument types, a trigger its table.
                val to = r.definition?.`object`?.name ?: c.to ?: continue
                val draft = objects.remove(t.id)?.draft ?: t.draft
                saveTabs(tabs.update(t.id) { it.copy(ref = a.ref.copy(name = to), name = to, draft = draft?.let { d -> d.copy(`object` = d.`object`.copy(name = to)) }) })
            }
        }
    }

    // ---- table actions: rename, truncate, drop

    /** Rename…, Truncate… or Drop table… of [table], from the browser or the tab's kebab; the dialog previews at once. */
    fun askTable(connection: String, schema: String, table: String, kind: String) {
        val s = sessionOf(connection) ?: return
        val engine = connections?.firstOrNull { it.id == connection }?.engine.orEmpty()
        tableAsk = TableAsk(connection, s.session, schema, table, kind, if (kind == "rename_table") table else "", engine)
        tableAskPlanner.clear()
        if (kind != "rename_table") tableAskPlanner.review(if (kind == "truncate_table") TruncateAction else DropTableAction)
    }

    fun editRenameTo(text: String) {
        val t = tableAsk ?: return
        tableAsk = t.copy(to = text)
        tableAskPlanner.changed(if (text.trim() == t.table) null else renameAction(text))
    }

    /** The drop dialog's Cascade (PostgreSQL): the dialog previews the new statement. */
    fun cascadeTableDrop(on: Boolean) {
        val t = tableAsk?.takeIf { it.kind == "drop_table" } ?: return
        tableAsk = t.copy(cascade = on)
        tableAskPlanner.changed(dropTableAction(on), now = true)
    }

    fun confirmTableAsk() = tableAskPlanner.confirm()

    fun dismissTableAsk() {
        tableAskPlanner.clear()
        tableAsk = null
    }

    // ---- new table

    /** The browser's New → Table…: the form in the browser's schema. */
    fun openNewTable() {
        val b = browser ?: return
        val schema = b.schema ?: return
        newTableSession = b.session.session
        newTable = NewTableDraft(b.connection.id, schema)
        newTableLists = lists[b.session.session]
        newTablePlanner.clear()
        push(Screen.NewTable)
        viewModelScope.launch {
            try {
                newTableLists = listsOf(b.session.session)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say(failure(e))
            }
        }
    }

    /** Every edit of the form; the statement previews 300 ms later, once there is a column. */
    fun editNewTable(t: NewTableDraft) {
        newTable = t
        newTablePlanner.changed(if (t.columns.isEmpty() && t.name.isBlank()) null else createAction(t))
    }

    fun closeNewTable() {
        newTablePlanner.clear()
        newTable = null
        stack.remove(Screen.NewTable)
        if (stack.isEmpty()) stack.add(Screen.Home(Root.Connections))
    }

    // ---- new connection

    /** The Connections FAB: the form with MySQL's defaults. */
    fun openNewConnection() {
        if (project == null) return
        newConnectionJob?.cancel()
        newConnection = NewConnectionState()
        push(Screen.NewConnection)
        pickEngine("mysql")
    }

    /** "Database type": shown at once; `connection.defaults` then fills what the user has not typed. */
    fun pickEngine(engine: String) {
        val s = newConnection ?: return
        newConnection = s.copy(form = s.form.copy(engine = engine), test = null)
        viewModelScope.launch {
            try {
                val next = formOf(client.call(Requests.connectionDefaults(engine)))
                val now = newConnection?.takeIf { it.form.engine == engine } ?: return@launch // another engine was picked meanwhile
                newConnection = now.copy(form = now.form.switchedTo(now.base, next), base = next)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                newConnection = newConnection?.copy(error = failure(e))
            }
        }
    }

    /** Every edit; a test result no longer says anything about the changed form. */
    fun editNewConnection(f: ConnectionForm) {
        newConnection = newConnection?.copy(form = f, test = null)
    }

    /** Cancel, the close icon, back: asks first when something was typed. */
    fun cancelNewConnection() {
        val s = newConnection ?: return closeNewConnection()
        if (s.form.asksBeforeDiscard(s.base)) newConnection = s.copy(askDiscard = true) else closeNewConnection()
    }

    fun keepEditingNewConnection() {
        newConnection = newConnection?.copy(askDiscard = false)
    }

    /** Leaving abandons a test or save still running. */
    fun closeNewConnection() {
        newConnectionJob?.cancel()
        newConnection = null
        stack.remove(Screen.NewConnection)
        if (stack.isEmpty()) stack.add(Screen.Home(Root.Connections))
    }

    private fun newConnectionParams(f: ConnectionForm) = NewConnectionParams(project!!.path, f.config(), f.password, f.sshSecretToSend())

    fun testNewConnection() {
        val s = newConnection?.takeIf { !it.busy } ?: return
        newConnection = s.copy(testing = true, test = null, error = null, sshError = null)
        newConnectionJob = viewModelScope.launch {
            val next = try {
                val r = client.call(Requests.connectionTest(newConnectionParams(s.form)))
                newConnection?.copy(test = TestOutcome.Ok(r.elapsed_ms, r.server_version))
            } catch (e: CancellationException) {
                throw e
            } catch (e: RemoteException) {
                if (e.code == ErrorCode.ConnectFailed) newConnection?.copy(test = TestOutcome.Failed(getApplication<Application>().getString(R.string.nc_cannot_connect, failure(e))))
                else newConnection?.refused(e, failure(e))
            } catch (e: Exception) {
                newConnection?.copy(test = TestOutcome.Failed(failure(e)))
            }
            newConnection = next?.copy(testing = false)
        }
    }

    /** Save and connect: saved by the desktop, then opened with the typed password; the browser opens on success. */
    fun saveNewConnection() {
        val s = newConnection?.takeIf { !it.busy } ?: return
        val p = project ?: return
        newConnection = s.copy(saving = true, error = null, sshError = null)
        newConnectionJob = viewModelScope.launch {
            val created = try {
                client.call(Requests.connectionCreate(newConnectionParams(s.form)))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                newConnection = newConnection?.refused(e, failure(e))?.copy(saving = false)
                return@launch
            }
            newConnectionJob = null // saved: closing the form must not cancel what follows
            closeNewConnection()
            if (project != p) return@launch
            val c = Connection(created.id, created.name, created.engine, created.address, created.environment, created.color, created.read_only, created.keychain, created.ssh_tunnel)
            connections = connections.orEmpty().filter { it.id != c.id } + c
            loadConnections()
            created.warning?.let { say(getApplication<Application>().getString(R.string.nc_keychain_warning, it), WARNING_MS) }
            // The desktop does not remember the SSH secret after create, so it goes along with the password.
            connect(c, s.form.password, s.form.sshSecretToSend(), open = true)
        }
    }

    fun copyCell(id: String) {
        tables[id]?.state?.cell?.text?.let(::copy)
    }

    // ---- object browser

    private fun sessionOf(connection: String) = (states[connection] as? ConnState.Connected)?.session

    fun openBrowser(c: Connection) {
        val s = sessionOf(c.id) ?: return
        val b = browser
        if (b == null || b.connection.id != c.id || b.session.session != s.session) {
            browser = BrowserState(c, s)
            loadNode(emptyList())
        }
        loadKinds(s)
        push(Screen.Browser(c.id))
    }

    /** `tree.children` of [path]; the root picks the schema, and open nodes under a fresh load load too. */
    private fun loadNode(path: List<String>) {
        val b = browser ?: return
        browser = b.copy(loads = b.loads + (path to NodeLoad.Loading))
        viewModelScope.launch {
            val load = try {
                NodeLoad.Loaded(fanOut.withPermit { client.call(Requests.treeChildren(b.session.session, path)) }.nodes)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                NodeLoad.Failed(failure(e))
            }
            val now = browser?.takeIf { it.session == b.session } ?: return@launch
            var next = now.copy(loads = now.loads + (path to load))
            val schemas = next.schemas
            if (path.isEmpty() && schemas != null && schemas.none { it.name == next.schema }) {
                val pick = b.session.schema?.takeIf { s -> schemas.any { it.name == s } }
                    ?: (schemas.firstOrNull { !it.system } ?: schemas.first()).name
                next = next.copy(schema = pick)
            }
            browser = next
            if (path.isEmpty() && next.top.isNotEmpty() && next.loads[next.top] == null) loadNode(next.top)
            if (load is NodeLoad.Loaded) for (n in load.nodes) {
                val p = path + n.name
                if (p in next.open && n.children == null && next.loads[p] == null) loadNode(p)
            }
        }
    }

    fun toggleNode(item: TreeItem) {
        val b = browser ?: return
        if (item.open) {
            browser = b.copy(open = b.open - setOf(item.path))
            return
        }
        browser = b.copy(open = b.open + setOf(item.path))
        if (item.node.children == null && b.loads[item.path] !is NodeLoad.Loaded) loadNode(item.path)
    }

    fun retryNode(path: List<String>) = loadNode(path)

    fun pickSchema(name: String) {
        val b = browser ?: return
        browser = b.copy(schema = name)
        if (b.loads[listOf(name)] == null) loadNode(listOf(name))
    }

    /** Drops what was loaded and loads the root and every open node again. */
    fun refreshBrowser() {
        val b = browser ?: return
        browser = b.copy(loads = emptyMap())
        loadNode(emptyList())
    }

    fun copy(text: String) {
        getApplication<Application>().getSystemService(ClipboardManager::class.java)
            ?.setPrimaryClip(ClipData.newPlainText(str(R.string.app_name), text))
        say(str(R.string.copied))
    }

    fun copyCreate(item: TreeItem) {
        val b = browser ?: return
        viewModelScope.launch {
            try {
                copy(client.call(Requests.treeDefinition(b.session.session, b.schema.orEmpty(), item.node.name, definitionKind(item))).sql)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say(failure(e))
            }
        }
    }

    private fun say(text: String, ms: Long = NOTICE_MS) {
        noticeJob?.cancel()
        notice = text
        noticeJob = viewModelScope.launch {
            delay(ms)
            notice = null
        }
    }

    // ---- search

    fun openSearch(scope: String?) {
        searchJob?.cancel()
        search = SearchState(scope)
        push(Screen.Search(scope))
    }

    /** 300 ms after the last key, `tree.search` on every connected session in scope; a newer text replaces the older. */
    fun editSearch(text: String) {
        searchJob?.cancel()
        val short = text.trim().length < SEARCH_MIN
        search = search.copy(text = text, results = if (short) emptyMap() else search.results)
        if (short) return
        val scope = search.scope
        searchJob = viewModelScope.launch {
            delay(SEARCH_DEBOUNCE_MS)
            val sessions = connectedSessions().filter { scope == null || it.connection == scope }
            search = search.copy(results = sessions.associate { it.connection to ConnSearch.Running })
            coroutineScope {
                for (s in sessions) launch {
                    val r = try {
                        fanOut.withPermit { client.call(Requests.treeSearch(s.session, text.trim())) }.let { ConnSearch.Done(it.hits, it.capped) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: RemoteException) {
                        if (e.code == ErrorCode.Cancelled) return@launch // a newer search replaced it
                        ConnSearch.Failed(failure(e))
                    } catch (e: Exception) {
                        ConnSearch.Failed(failure(e))
                    }
                    search = search.copy(results = search.results + (s.connection to r))
                }
            }
        }
    }

    private fun connectedSessions(): List<Session> =
        connections.orEmpty().mapNotNull { sessionOf(it.id) }

    // ---- files

    /** `files.list`: whenever the root is shown, and its Refresh. */
    fun loadFiles() {
        val p = project ?: return
        viewModelScope.launch {
            try {
                val r = client.call(Requests.filesList(p.path))
                if (project == p) files = files.copy(entries = r.entries, capped = r.capped, error = null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (project == p) files = files.copy(error = failure(e))
            }
        }
    }

    fun toggleFolder(path: String) {
        val c = files.collapsed
        files = files.copy(collapsed = if (path in c) c - path else c + path)
    }

    /** The filter field: null closes it. */
    fun filterFiles(text: String?) {
        files = files.copy(filter = text)
    }

    fun fileMenu(e: FileEntry?) {
        files = files.copy(menu = e)
    }

    /**
     * Opens [path] in a file tab, or switches to the tab it has. A new one runs where the current tab runs,
     * else on the first connected connection, else on the first one; its chip switches it.
     */
    fun openFile(path: String) {
        tabs.tabs.firstOrNull { it.kind == TabKind.File && it.path == path }?.let { return showTab(it) }
        val list = connections.orEmpty()
        val current = tabs.tabs.firstOrNull { it.id == tabs.current }?.connection
        val conn = list.firstOrNull { it.id == current } ?: list.firstOrNull { sessionOf(it.id) != null } ?: list.firstOrNull()
        val tab = OpenTab("file:${System.currentTimeMillis()}", TabKind.File, nameOf(path), conn?.id.orEmpty(), conn?.environment.orEmpty(), path = path)
        saveTabs(tabs.open(tab))
        push(Screen.Query(tab.id))
    }

    fun startRename(e: FileEntry) {
        val name = nameOf(e.path)
        files = files.copy(menu = null, rename = NameEdit(e.path, e.dir, if (e.dir) name else name.removeSuffix(".sql")))
    }

    fun editRename(text: String) {
        files.rename?.let { files = files.copy(rename = it.copy(text = text, error = null)) }
    }

    fun cancelRename() {
        files = files.copy(rename = null)
    }

    /** `files.rename` in the same folder; open tabs of the file (or of files in the folder) follow it. */
    fun rename() {
        val p = project ?: return
        val r = files.rename?.takeIf { !it.busy && it.text.isNotBlank() } ?: return
        val to = renamed(r.path, r.dir, r.text)
        if (to == r.path) return cancelRename()
        files = files.copy(rename = r.copy(busy = true, error = null))
        viewModelScope.launch {
            try {
                client.call(Requests.filesRename(p.path, r.path, to))
                files = files.copy(rename = null)
                for (t in tabs.tabs) {
                    if (t.kind != TabKind.File) continue
                    val moved = movedPath(t.path, r.path, to) ?: continue
                    queries[t.id]?.moved(moved) ?: saveTabs(tabs.update(t.id) { it.copy(path = moved, name = nameOf(moved)) })
                }
                loadFiles()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A folder's bad_params: hidden or holding more than .sql files (a hidden new name is the name's fault).
                val folder = r.dir && (e as? RemoteException)?.code == ErrorCode.BadParams && !r.text.trim().startsWith(".")
                files = files.copy(rename = r.copy(busy = false, error = if (folder) str(R.string.folder_other_files) else nameError(e, ::failure, ::str)))
            }
        }
    }

    fun askDelete(e: FileEntry?) {
        files = files.copy(menu = null, delete = e)
    }

    /** `files.delete` (to the computer's trash); the tabs of what was deleted close. */
    fun deleteFile() {
        val p = project ?: return
        val e = files.delete ?: return
        files = files.copy(delete = null)
        viewModelScope.launch {
            try {
                client.call(Requests.filesDelete(p.path, e.path))
                tabs.tabs.filter { it.kind == TabKind.File && movedPath(it.path, e.path, e.path) != null }.forEach { closeTab(it.id, force = true) }
                loadFiles()
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                val folder = e.dir && (ex as? RemoteException)?.code == ErrorCode.BadParams
                say(if (folder) str(R.string.folder_other_files) else failure(ex), if (folder) WARNING_MS else NOTICE_MS)
            }
        }
    }

    /** New file or New folder in [folder] ("" is the root): the name dialog. */
    fun askCreate(dir: Boolean, folder: String) {
        files = files.copy(menu = null, create = NameEdit(folder, dir, ""))
    }

    fun editCreate(text: String) {
        files.create?.let { files = files.copy(create = it.copy(text = text, error = null)) }
    }

    fun cancelCreate() {
        files = files.copy(create = null)
    }

    /** `files.create`; a new file opens in its tab. */
    fun create() {
        val p = project ?: return
        val n = files.create?.takeIf { !it.busy && it.text.isNotBlank() } ?: return
        val name = if (n.dir) n.text.trim() else sqlName(n.text)
        val path = if (n.path.isEmpty()) name else "${n.path}/$name"
        files = files.copy(create = n.copy(busy = true, error = null))
        viewModelScope.launch {
            try {
                client.call(Requests.filesCreate(p.path, path, n.dir))
                files = files.copy(create = null, collapsed = files.collapsed - n.path)
                loadFiles()
                if (!n.dir) openFile(path)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                files = files.copy(create = n.copy(busy = false, error = nameError(e, ::failure, ::str)))
            }
        }
    }

    // ---- history

    /** A query tab's More → History: the root on top of the tab, "This connection" on. */
    fun historyFrom(tab: String) {
        val t = tabs.tabs.firstOrNull { it.id == tab } ?: return
        history = history.copy(from = tab, connection = t.connection, mode = HistoryMode.This, detail = null)
        push(Screen.Home(Root.History))
    }

    /** The bottom nav to History: "This connection" is the browser's, when the user came from one. */
    private fun historyContext(from: Screen?) {
        val connection = when (from) {
            is Screen.Browser -> from.connection
            is Screen.Home -> if (from.root == Root.History) return else null
            else -> null
        }
        history = history.copy(
            from = null, connection = connection, detail = null,
            mode = if (connection == null && history.mode == HistoryMode.This) HistoryMode.All else history.mode,
        )
    }

    /** The first page of `history.page`, or the one [before] that id; an answer to an older filter is dropped. */
    fun loadHistory(before: Long? = null) {
        val p = project ?: return
        val f = history.filter
        historyJob?.cancel()
        history = history.copy(loading = true, error = null)
        historyJob = viewModelScope.launch {
            try {
                val r = client.call(Requests.historyPage(p.path, f, before))
                if (project != p || history.filter != f) return@launch
                history = history.copy(
                    entries = if (before == null) r.entries else history.entries + r.entries,
                    more = r.more, loading = false, loaded = true,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                history = history.copy(loading = false, error = failure(e))
            }
        }
    }

    /** The list scrolled near its end. */
    fun moreHistory() {
        val h = history
        if (h.loading || !h.more) return
        h.entries.lastOrNull()?.let { loadHistory(it.id) }
    }

    fun historyMode(m: HistoryMode) {
        history = history.copy(mode = m)
        loadHistory()
    }

    /** The search field: 300 ms after the last key; null closes it and lists everything again. */
    fun searchHistory(text: String?) {
        historyTyping?.cancel()
        val was = history.filter
        history = history.copy(search = text)
        if (history.filter == was) return
        historyTyping = viewModelScope.launch {
            if (text != null) delay(SEARCH_DEBOUNCE_MS)
            loadHistory()
        }
    }

    fun historyDetail(e: HistoryEntry?) {
        history = history.copy(detail = e)
    }

    /** Insert at caret: into the tab History was opened from, which shows again. */
    fun insertHistory(e: HistoryEntry) {
        val id = history.from ?: return
        val q = query(id) ?: return
        q.insert(e.statement)
        history = history.copy(detail = null)
        val i = stack.lastIndexOf(Screen.Query(id))
        if (i >= 0) while (stack.size > i + 1) stack.removeAt(stack.lastIndex) else push(Screen.Query(id))
    }

    /** Open in new query: a scratch tab on the entry's connection, if the project still has it. */
    fun queryFromHistory(e: HistoryEntry) {
        history = history.copy(detail = null)
        newQuery(e.connection_id, e.statement)
    }

    fun clearHistory() {
        val p = project ?: return
        viewModelScope.launch {
            try {
                client.call(Requests.historyClear(p.path))
                history = history.copy(entries = emptyList(), more = false, detail = null)
                say(str(R.string.history_cleared))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say(failure(e))
            }
        }
    }

    // ---- settings

    /** Settings is showing: the desktop's Safety settings. */
    fun loadSafety() {
        viewModelScope.launch {
            try {
                safety = client.call(Requests.settingsGet())
                safetyError = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                safetyError = failure(e)
            }
        }
    }

    /** One Safety control changed: `settings.set` with that field; a refusal puts it back and says why. */
    fun changeSafety(next: SettingsResult) {
        val before = safety ?: return
        safety = next
        val p = SettingsSetParams(
            next.tx_manual.takeIf { it != before.tx_manual },
            next.ask_dangerous.takeIf { it != before.ask_dangerous },
            next.keep_history.takeIf { it != before.keep_history },
        )
        viewModelScope.launch {
            try {
                safety = client.call(Requests.settingsSet(p))
                safetyError = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                safety = before
                safetyError = failure(e)
            }
        }
    }

    fun changeSettings(s: PhoneSettings) {
        settings = s
        store.settings = s
        if (!s.lock) locked = false
    }

    // ---- the app lock

    /** The app went to the background. */
    fun wentAway() = lockTimer.away()

    /** The app came back: locked again after five minutes away. */
    fun cameBack() {
        if (lockTimer.back(settings.lock)) locked = true
    }

    fun unlocked() {
        locked = false
        lockError = null
    }

    fun lockFailed(message: String) {
        lockError = message
    }

    /** What the lock screen covers: only a lock the phone can open, so a removed screen lock cannot lock the user out. */
    val showLock get() = locked && settings.lock && canLock

    // ---- keyboard shortcuts

    /** Tap a row to rebind it; null stops recording. */
    fun record(s: Shortcut?) {
        recording = s
        refusal = null
    }

    fun resetShortcuts() {
        changeSettings(settings.copy(keys = emptyMap()))
        record(null)
    }

    /** A key down on a hardware keyboard: a row recording takes it, else the shown screen's shortcut runs. True when used. */
    fun key(c: Chord): Boolean {
        val r = recording
        if (r != null) {
            when {
                c.key == android.view.KeyEvent.KEYCODE_ESCAPE -> record(null)
                isModifier(c.key) -> {} // waits for the key it goes with
                else -> {
                    val (next, why) = settings.rebind(r, c)
                    if (next != null) {
                        changeSettings(next)
                        record(null)
                    } else refusal = why
                }
            }
            return true
        }
        val screen = stack.last()
        val place = when (screen) {
            is Screen.Query -> Place.Query
            is Screen.Object -> Place.Object
            is Screen.Table -> Place.Table
            is Screen.Browser -> Place.Browser
            is Screen.Home -> Place.Files.takeIf { screen.root == Root.Files }
            else -> null
        }
        return settings.match(c, place)?.let { run(it, screen) } ?: false
    }

    /** Runs [s] on [screen]; false lets the key go on (Del into the Files filter). */
    private fun run(s: Shortcut, screen: Screen): Boolean {
        val id = when (screen) {
            is Screen.Query -> screen.tab
            is Screen.Object -> screen.tab
            is Screen.Table -> screen.tab
            else -> null
        }
        val q = id?.let(::query)
        val o = id?.let(::objectTab)
        val connection = (screen as? Screen.Browser)?.connection ?: tabs.tabs.firstOrNull { it.id == id }?.connection
        val file = files.entries?.firstOrNull { e -> e.path == tabs.tabs.firstOrNull { it.id == tabs.current && it.kind == TabKind.File }?.path }
        when (s) {
            Shortcut.RunStatement -> q?.run()
            Shortcut.RunFile -> q?.run(file = true)
            Shortcut.Stop -> q?.takeIf { it.state.running }?.stop()
            Shortcut.Format -> q?.let { t -> (connections?.firstOrNull { it.id == t.tab.connection }?.engine ?: t.session?.engine)?.let(t::format) }
            Shortcut.Complete -> q?.complete() ?: o?.complete()
            Shortcut.NewQuery -> connection?.let { newQuery(it) }
            Shortcut.OpenConsole -> connection?.let(::openConsole)
            Shortcut.OpenFile -> go(Root.Files)
            Shortcut.Save -> q?.let { if (it.file) it.saveFile() else it.askSaveAs() }
            Shortcut.Commit -> q?.takeIf { it.session != null && (it.tx?.manual ?: it.session?.manual) == true }?.commit()
                ?: (screen as? Screen.Table)?.let { tables[it.tab] }?.takeIf { it.tx.uncommitted }?.commit()
            Shortcut.Search -> openSearch((screen as? Screen.Browser)?.connection)
            Shortcut.History -> q?.let { historyFrom(it.tab.id) } ?: go(Root.History)
            Shortcut.Refresh -> refreshBrowser()
            Shortcut.RenameFile, Shortcut.DeleteFile -> {
                // A field or dialog is up (filter, rename, new, delete): the key is its own.
                val busy = files.filter != null || files.rename != null || files.create != null || files.delete != null || files.menu != null
                if (busy || file == null) return false
                if (s == Shortcut.RenameFile) startRename(file) else askDelete(file)
            }
            Shortcut.Apply -> o?.takeIf { it.state.definition?.read_only?.value == null }?.planner?.submit()
            Shortcut.Statements -> o?.takeIf { it.plan(it.planner.wanted) != null }?.statements(true)
        }
        return true
    }

    // ---- navigation

    fun go(root: Root) {
        if (root == Root.History) historyContext(stack.lastOrNull())
        stack.clear()
        stack.add(if (root == Root.Connections && project == null) Screen.Projects else Screen.Home(root))
    }

    fun push(s: Screen) {
        if (stack.last() != s) stack.add(s) // opening the screen already shown does not stack it twice
    }

    /** False when back should leave the app. */
    fun canGoBack() = stack.size > 1 || stack.last().let { it is Screen.Home && it.root != Root.Connections }

    fun back() {
        if (stack.size > 1) stack.removeAt(stack.lastIndex) else go(Root.Connections)
    }

    // ---- messages

    private fun str(id: Int) = getApplication<Application>().getString(id)

    /** A failed call in plain words: the desktop's own message, or "not connected" when the link is down. */
    private fun failure(e: Throwable) = when {
        // Either way over the 1 MiB line: a call's answer, or what the phone tried to send.
        e is RemoteException && e.code == ErrorCode.TooLarge -> str(R.string.too_large)
        e is RemoteException -> e.message ?: e.code.wire
        e is IOException -> str(R.string.offline_call)
        else -> e.message ?: str(R.string.failed_generic)
    }

    override fun onCleared() {
        client.close()
    }

    private companion object {
        const val HANDSHAKE_MS = 10_000L
        const val NOTICE_MS = 2_000L
        const val WARNING_MS = 8_000L // a longer sentence the user must read
        const val SEARCH_DEBOUNCE_MS = 300L
        val queryKinds = setOf(TabKind.Query, TabKind.Console, TabKind.File)
    }
}
