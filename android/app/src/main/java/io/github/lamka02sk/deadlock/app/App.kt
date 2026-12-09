package io.github.lamka02sk.deadlock.app

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.lamka02sk.deadlock.R
import io.github.lamka02sk.deadlock.remote.Connection
import io.github.lamka02sk.deadlock.ui.components.LocalConnectionNames
import io.github.lamka02sk.deadlock.ui.components.LocalReconnecting
import io.github.lamka02sk.deadlock.ui.components.Notice
import io.github.lamka02sk.deadlock.ui.components.Root
import io.github.lamka02sk.deadlock.ui.components.ScreenStack
import io.github.lamka02sk.deadlock.ui.theme.Dl
import io.github.lamka02sk.deadlock.ui.screens.BrowserActions
import io.github.lamka02sk.deadlock.ui.screens.BrowserScreen
import io.github.lamka02sk.deadlock.ui.screens.ComputerInfo
import io.github.lamka02sk.deadlock.ui.screens.ConnectionsActions
import io.github.lamka02sk.deadlock.ui.screens.ConnectionsScreen
import io.github.lamka02sk.deadlock.ui.screens.CloseUnsavedDialog
import io.github.lamka02sk.deadlock.ui.screens.FilesActions
import io.github.lamka02sk.deadlock.ui.screens.FilesScreen
import io.github.lamka02sk.deadlock.ui.screens.HistoryActions
import io.github.lamka02sk.deadlock.ui.screens.HistoryScreen
import androidx.compose.runtime.derivedStateOf
import io.github.lamka02sk.deadlock.ui.screens.OfflineScreen
import io.github.lamka02sk.deadlock.ui.screens.PairScreen
import io.github.lamka02sk.deadlock.ui.screens.ProjectsScreen
import io.github.lamka02sk.deadlock.ui.screens.PromptDialog
import io.github.lamka02sk.deadlock.ui.screens.SearchScreen
import io.github.lamka02sk.deadlock.ui.screens.SettingsScreen
import io.github.lamka02sk.deadlock.ui.screens.TableActions
import io.github.lamka02sk.deadlock.ui.screens.NewTableActions
import io.github.lamka02sk.deadlock.ui.screens.NewConnectionActions
import io.github.lamka02sk.deadlock.ui.screens.NewConnectionScreen
import io.github.lamka02sk.deadlock.ui.screens.NewTableScreen
import io.github.lamka02sk.deadlock.ui.screens.StructureActions
import io.github.lamka02sk.deadlock.ui.screens.StructureView
import io.github.lamka02sk.deadlock.ui.screens.TableAskDialog
import io.github.lamka02sk.deadlock.ui.screens.TableScreen
import io.github.lamka02sk.deadlock.ui.screens.TabsScreen
import io.github.lamka02sk.deadlock.ui.screens.QueryActions
import io.github.lamka02sk.deadlock.ui.screens.QueryLook
import io.github.lamka02sk.deadlock.ui.screens.QueryScreen
import io.github.lamka02sk.deadlock.ui.components.StripState
import io.github.lamka02sk.deadlock.ui.screens.SchemaSheet
import androidx.compose.runtime.DisposableEffect
import kotlinx.coroutines.delay
import io.github.lamka02sk.deadlock.remote.ObjectRef
import io.github.lamka02sk.deadlock.ui.screens.ObjectActions
import io.github.lamka02sk.deadlock.ui.screens.ObjectAskDialog
import io.github.lamka02sk.deadlock.ui.screens.ObjectScreen
import io.github.lamka02sk.deadlock.ui.screens.ObjectView
import io.github.lamka02sk.deadlock.ui.screens.ShortcutsScreen
import io.github.lamka02sk.deadlock.ui.components.CloseTxDialog

/** Picks the screen from the view model's state and hands it state and callbacks. */
@Composable
fun App(vm: AppViewModel) {
    val paired = vm.paired
    if (paired == null) return PairScreen(vm.pairForm, vm::editPair, vm::pair)
    val address = "${paired.host}:${paired.port}"

    when (vm.link) {
        Link.Unpaired -> return OfflineScreen(true, address, 0, {}, vm::forgetPairing)
        Link.Offline -> {
            var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
            LaunchedEffect(Unit) {
                while (true) {
                    now = SystemClock.elapsedRealtime()
                    delay(250)
                }
            }
            val seconds = ((vm.nextAttemptAt - now + 999) / 1000).toInt().coerceAtLeast(1)
            return OfflineScreen(false, address, seconds, vm::tryNow, vm::forgetPairing)
        }
        else -> {}
    }

    BackHandler(enabled = vm.canGoBack(), onBack = vm::back)
    val saved = rememberSaveableStateHolder()
    val top = vm.stack.last()
    var disconnecting by remember { mutableStateOf<Connection?>(null) }
    var askUnpair by remember { mutableStateOf(false) }
    var askClear by remember { mutableStateOf(false) }
    // Sheets of the screen on top; a new screen starts with them closed.
    var schemaSheet by remember(top) { mutableStateOf(false) }
    var menu by remember(top) { mutableStateOf<TreeItem?>(null) }
    var sorting by remember(top) { mutableStateOf(false) }
    var txSheet by remember(top) { mutableStateOf(false) }
    var picking by remember(top) { mutableStateOf<TabKind?>(null) }
    var newSheet by remember(top) { mutableStateOf(false) }
    var tableMenu by remember(top) { mutableStateOf(false) }
    // The Rename, Truncate or Drop dialog over the browser or a table tab.
    val askDialog: @Composable () -> Unit = {
        vm.tableAsk?.let { a ->
            TableAskDialog(
                a, vm.connections?.firstOrNull { it.id == a.connection }?.environment == "production", vm.tableAskPlanner.plan,
                vm::editRenameTo, vm::confirmTableAsk, vm::dismissTableAsk, vm::cascadeTableDrop,
            )
        }
    }

    // The Drop or Rename dialog of an object, over the browser or its editor.
    val objectDialog: @Composable () -> Unit = {
        vm.objectAsk?.let { a ->
            ObjectAskDialog(
                a, vm.connections?.firstOrNull { it.id == a.connection }?.environment == "production", vm.objectAskPlanner.plan,
                vm::editObjectRename, vm::confirmObjectAsk, vm::dismissObjectAsk,
            )
        }
    }

    CompositionLocalProvider(
        LocalReconnecting provides (vm.link == Link.Reconnecting),
        LocalConnectionNames provides remember(vm.connections) { vm.connections.orEmpty().associate { it.id to it.name } },
    ) {
        Box(Modifier.fillMaxSize().background(Dl.colors.bg)) {
        // The screen left behind stays composed until it has faded out; it reads the view model like the new one.
        ScreenStack(top, vm.stack.size, Modifier.fillMaxSize(), gone = vm::gone) { screen ->
        val project = vm.project
        val tabCount = vm.tabs.tabs.size
        saved.SaveableStateProvider(screen.toString()) { Box(Modifier.fillMaxSize()) {
            when (screen) {
                Screen.Shortcuts -> {
                    DisposableEffect(Unit) { onDispose { vm.record(null) } }
                    ShortcutsScreen(vm.settings, vm.recording, vm.refusal, vm::back, vm::record, vm::resetShortcuts)
                }
                Screen.Projects -> ProjectsScreen(
                    vm.projects, project?.path, paired.host, vm.projectsError, vm::openProject,
                ) { vm.go(Root.Settings) }
                Screen.Tabs -> Box(Modifier.fillMaxSize()) {
                    // New query and Console use the connection the user came from; without one they ask.
                    fun from(open: (String) -> Unit, kind: TabKind) = { vm.tabsContext()?.let(open) ?: run { picking = kind } }
                    TabsScreen(
                        project?.name.orEmpty(), vm.tabs, vm::back, { vm.closeTab(it.id) }, vm::showTab,
                        onConsole = from(vm::openConsole, TabKind.Console), onNewQuery = from(vm::newQuery, TabKind.Query),
                    )
                    vm.closing?.let { CloseUnsavedDialog(it.name, vm::saveAndClose, { vm.closeTab(it.id, force = true) }, vm::dismissClosing) }
                    picking?.let { kind ->
                        SchemaSheet(vm.sheetConnections(null).map { it.copy(schemas = null) }, null, null, offline = true, { picking = null }) { c, _ ->
                            picking = null
                            if (kind == TabKind.Console) vm.openConsole(c.id) else vm.newQuery(c.id)
                        }
                    }
                }
                is Screen.Browser -> {
                    val b = vm.browser?.takeIf { it.connection.id == screen.connection && vm.states[screen.connection] is ConnState.Connected }
                    if (b == null) Gone(vm, screen) // the session went away
                    else Box(Modifier.fillMaxSize()) {
                    BrowserScreen(
                        b, tabCount, schemaSheet, menu, vm.notice,
                        BrowserActions(
                            onBack = vm::back,
                            onTabs = { vm.push(Screen.Tabs) },
                            onNav = vm::go,
                            onSearch = { vm.openSearch(screen.connection) },
                            onConsole = { vm.openConsole(screen.connection) },
                            onSchemaSheet = { schemaSheet = it },
                            onPickSchema = vm::pickSchema,
                            onRefresh = vm::refreshBrowser,
                            onToggle = vm::toggleNode,
                            onRetry = vm::retryNode,
                            onOpen = { item ->
                                val kind = objectKind(item)
                                if (kind != null) vm.openObject(screen.connection, ObjectRef(b.schema.orEmpty(), item.node.name, kind))
                                else vm.openTable(screen.connection, b.schema.orEmpty(), item.node.name)
                            },
                            onMenu = { menu = it },
                            onCopyName = { vm.copy(it.node.name) },
                            onCopyCreate = vm::copyCreate,
                            onNewSheet = { newSheet = it },
                            onNewTable = vm::openNewTable,
                            onAskTable = { item, kind -> vm.askTable(screen.connection, b.schema.orEmpty(), item.node.name, kind) },
                            onNewObject = vm::newObject,
                            onAskObject = { item, kind ->
                                objectKind(item)?.let { vm.askObject(screen.connection, ObjectRef(b.schema.orEmpty(), item.node.name, it), kind) }
                            },
                        ),
                        newSheet,
                        vm.kindsOf(screen.connection),
                    )
                    askDialog()
                    objectDialog()
                    }
                }
                Screen.NewTable -> {
                    val t = vm.newTable
                    if (t == null) Gone(vm, screen)
                    else {
                        val c = vm.connections?.firstOrNull { it.id == t.connection }
                        Box(Modifier.fillMaxSize()) {
                            NewTableScreen(
                                t, vm.newTableLists, c?.environment.orEmpty(), c?.engine == "oracle", vm.newTablePlanner.plan, vm.newTablePlanner.wanted,
                                NewTableActions(
                                    onDraft = vm::editNewTable,
                                    onCancel = vm::closeNewTable,
                                    onCreate = vm.newTablePlanner::submit,
                                    onConfirm = vm.newTablePlanner::confirm,
                                    onDismiss = vm.newTablePlanner::dismiss,
                                ),
                                postgres = c?.engine == "postgres",
                            )
                            Notice(vm.notice, Modifier.align(Alignment.BottomCenter).padding(bottom = 100.dp))
                        }
                    }
                }
                Screen.NewConnection -> {
                    val s = vm.newConnection
                    if (s == null) Gone(vm, screen)
                    else NewConnectionScreen(
                        s,
                        NewConnectionActions(
                            onEdit = vm::editNewConnection,
                            onEngine = vm::pickEngine,
                            onCancel = vm::cancelNewConnection,
                            onDiscard = vm::closeNewConnection,
                            onKeepEditing = vm::keepEditingNewConnection,
                            onTest = vm::testNewConnection,
                            onSave = vm::saveNewConnection,
                        ),
                    )
                }
                is Screen.Search -> SearchScreen(
                    vm.search, vm.connections.orEmpty(),
                    vm.states.mapNotNull { (id, s) -> (s as? ConnState.Connected)?.let { id to it.session.server_version } }.toMap(),
                    vm::editSearch, vm::back, vm::openTable, vm::openObject,
                )
                is Screen.Table -> {
                    val t = vm.table(screen.tab)
                    if (t == null) Gone(vm, screen) // the tab was closed
                    else {
                        val conn = vm.states[t.tab.connection] ?: ConnState.NotConnected
                        val st = vm.structure(screen.tab)
                        LaunchedEffect(screen.tab, (conn as? ConnState.Connected)?.session?.session) { vm.showTable(screen.tab) }
                        if (st?.showing == true) LaunchedEffect(screen.tab, (conn as? ConnState.Connected)?.session?.session) { vm.showStructure(screen.tab) }
                        Box(Modifier.fillMaxSize()) {
                            TableScreen(
                                t.tab, t.state, conn, vm.settings.nullText, tabCount, sorting, tx = t.tx,
                                structure = st?.takeIf { it.showing }?.let { StructureView(it.state, it.planner.plan, it.planner.wanted) },
                                structureActions = st?.let { s ->
                                    StructureActions(
                                        onRetry = s::reload,
                                        onAddColumn = s::addColumn,
                                        onEditColumn = s::editColumn,
                                        onAddIndex = s::addIndex,
                                        onAddForeignKey = s::addForeignKey,
                                        onAddCheck = s::addCheck,
                                        onMenu = s::menu,
                                        onDrop = s::drop,
                                        onCopy = vm::copy,
                                        onForm = s::edit,
                                        onPickTable = s::pickTable,
                                        onSubmit = s.planner::submit,
                                        onConfirm = s.planner::confirm,
                                        onDismiss = s::dismiss,
                                    )
                                } ?: StructureActions(),
                                tableMenu = tableMenu,
                                actions =
                                TableActions(
                                    onBack = vm::back,
                                    onTabs = { vm.push(Screen.Tabs) },
                                    onConnect = { vm.connections?.firstOrNull { it.id == t.tab.connection }?.let { vm.connect(it) } },
                                    onRetry = { vm.showTable(screen.tab) },
                                    onFilter = t::editFilter,
                                    onApplyFilter = { t.query() },
                                    onSortSheet = { sorting = it },
                                    onSort = { sorting = false; t.query(it) },
                                    onVisible = t::visible,
                                    onCell = t::openCell,
                                    onCount = t::count,
                                    onCellMore = t::moreCell,
                                    onCellCopy = { vm.copyCell(screen.tab) },
                                    onCellClose = t::closeCell,
                                    onCellEdit = t::editCell,
                                    onRow = { t.openRecord(it) },
                                    onAddRow = t::addRow,
                                    onFieldFocus = t::focusField,
                                    onFieldType = t::typeField,
                                    onFieldCommit = t::commitField,
                                    onFieldNull = t::setNull,
                                    onFieldDefault = t::useDefault,
                                    onRecordDelete = t::deleteRow,
                                    onRecordRevert = t::revertRow,
                                    onRecordClose = t::closeRecord,
                                    onUndo = t::undo,
                                    onReview = t::openChanges,
                                    onChangesClose = t::closeChanges,
                                    onSubmit = t::submit,
                                    onAsk = t::ask,
                                    onConfirm = t::confirm,
                                    onCommit = t::commit,
                                    onPage = { st?.showing = it },
                                    onTableMenu = { tableMenu = it },
                                    onAskTable = { kind -> vm.askTable(t.tab.connection, t.tab.schema, t.tab.name, kind) },
                                ),
                            )
                            askDialog()
                            vm.prompt?.let { PromptDialog(it, vm::answerPrompt, vm::dismissPrompt) }
                            Notice(vm.notice, Modifier.align(Alignment.BottomCenter).padding(bottom = 64.dp))
                        }
                    }
                }
                is Screen.Object -> {
                    val o = vm.objectTab(screen.tab)
                    if (o == null) Gone(vm, screen) // the tab was closed
                    else Box(Modifier.fillMaxSize()) {
                        ObjectTabScreen(vm, o, tabCount)
                        objectDialog()
                    }
                }
                is Screen.Query -> {
                    val q = vm.query(screen.tab)
                    if (q == null) Gone(vm, screen) // the tab was closed
                    else QueryTabScreen(vm, q, tabCount, schemaSheet, txSheet, { schemaSheet = it }, { txSheet = it })
                }
                is Screen.Home -> when (screen.root) {
                    Root.Connections -> Box(Modifier.fillMaxSize()) {
                        ConnectionsScreen(
                        project?.name.orEmpty(), vm.connections, vm.states, vm.connectionsError, tabCount, vm.prompt, disconnecting,
                        ConnectionsActions(
                            onSwitchProject = { vm.push(Screen.Projects) },
                            onTabs = { vm.push(Screen.Tabs) },
                            onNav = vm::go,
                            onSearch = { vm.openSearch(null) },
                            onOpen = vm::openBrowser,
                            onConnect = { vm.connect(it) },
                            onAskDisconnect = { disconnecting = it },
                            onDisconnect = vm::disconnect,
                            onPromptAnswer = vm::answerPrompt,
                            onPromptDismiss = vm::dismissPrompt,
                            onNew = vm::openNewConnection,
                        ),
                        )
                        // A saved connection's keychain warning, when its connect failed and left the user here.
                        Notice(vm.notice, Modifier.align(Alignment.BottomCenter).padding(start = 16.dp, end = 16.dp, bottom = 172.dp))
                    }
                    Root.Settings -> {
                        LaunchedEffect(Unit) { vm.loadSafety() }
                        SettingsScreen(
                        vm.settings,
                        ComputerInfo(
                            address, vm.link == Link.Up,
                            when (vm.link) {
                                Link.Up -> stringResource(R.string.settings_link_up, vm.server)
                                Link.Reconnecting -> stringResource(R.string.settings_link_reconnecting)
                                else -> stringResource(R.string.settings_link_down)
                            },
                        ),
                        tabCount, askUnpair, vm::changeSettings,
                        onAskUnpair = { askUnpair = it },
                        onUnpair = { askUnpair = false; vm.forgetPairing() },
                        onTabs = { vm.push(Screen.Tabs) },
                        onNav = vm::go,
                        safety = vm.safety, safetyError = vm.safetyError, askClear = askClear,
                        onSafety = vm::changeSafety, onAskClear = { askClear = it }, onClearHistory = vm::clearHistory,
                        canLock = vm.canLock, onShortcuts = { vm.push(Screen.Shortcuts) },
                    )
                    }
                    Root.Files -> {
                        LaunchedEffect(Unit) { vm.loadFiles() }
                        val fileTabs = vm.tabs.tabs.filter { it.kind == TabKind.File }
                        FilesScreen(
                            project?.name.orEmpty(), vm.files, fileTabs.map { it.path }.toSet(),
                            fileTabs.filter { it.dirty != null }.map { it.path }.toSet(),
                            fileTabs.firstOrNull { it.id == vm.tabs.current }?.path, tabCount, vm.notice,
                            FilesActions(
                                onTabs = { vm.push(Screen.Tabs) },
                                onNav = vm::go,
                                onFilter = vm::filterFiles,
                                onRefresh = vm::loadFiles,
                                onToggle = vm::toggleFolder,
                                onOpen = vm::openFile,
                                onMenu = vm::fileMenu,
                                onRename = vm::startRename,
                                onRenameEdit = vm::editRename,
                                onRenameDone = vm::rename,
                                onRenameCancel = vm::cancelRename,
                                onAskDelete = vm::askDelete,
                                onDelete = vm::deleteFile,
                                onAskCreate = vm::askCreate,
                                onCreateEdit = vm::editCreate,
                                onCreateDone = vm::create,
                                onCreateCancel = vm::cancelCreate,
                            ),
                        )
                    }
                    Root.History -> {
                        LaunchedEffect(Unit) { vm.loadHistory() }
                        val h = vm.history
                        HistoryScreen(
                            h, vm.connections.orEmpty().associate { it.id to it.environment },
                            canInsert = h.from != null && vm.tabs.tabs.any { it.id == h.from }, tabCount, vm.notice,
                            HistoryActions(
                                onTabs = { vm.push(Screen.Tabs) },
                                onNav = vm::go,
                                onSearch = vm::searchHistory,
                                onMode = vm::historyMode,
                                onMore = vm::moreHistory,
                                onDetail = vm::historyDetail,
                                onCopy = { vm.historyDetail(null); vm.copy(it.statement) },
                                onInsert = vm::insertHistory,
                                onOpen = vm::queryFromHistory,
                            ),
                        )
                    }
                }
            }
        } }
        }
            // Over whichever screen closed the tab (Open tabs, a gone file's Close tab).
            vm.closingTx?.let { t ->
                CloseTxDialog(t.name, { vm.finishAndClose(true) }, { vm.finishAndClose(false) }, vm::dismissClosingTx)
            }
        }
    }
}

/** What [Gone] stands for: the screen's tab, session or form went away, so it has nothing left to show. */
private fun AppViewModel.gone(s: Screen) = when (s) {
    is Screen.Browser -> browser?.connection?.id != s.connection || states[s.connection] !is ConnState.Connected
    Screen.NewTable -> newTable == null
    Screen.NewConnection -> newConnection == null
    is Screen.Table -> tabs.tabs.none { it.id == s.tab }
    is Screen.Query -> tabs.tabs.none { it.id == s.tab }
    is Screen.Object -> tabs.tabs.none { it.id == s.tab }
    else -> false
}

/** The screen's tab or session went away: go back, unless the screen is already the one being left. */
@Composable
private fun Gone(vm: AppViewModel, screen: Screen) {
    LaunchedEffect(screen) { if (vm.stack.last() == screen) vm.back() }
}

/** An object tab: it loads in the connection's session when shown, and again in a new one. */
@Composable
private fun ObjectTabScreen(vm: AppViewModel, o: ObjectTab, tabCount: Int) {
    val conn = vm.states[o.tab.connection] ?: ConnState.NotConnected
    val sid = (conn as? ConnState.Connected)?.session?.session
    LaunchedEffect(o, sid) { vm.showObject(o.tab.id) }
    val engine = vm.connections?.firstOrNull { it.id == o.tab.connection }?.engine
    LaunchedEffect(engine) { engine?.let(vm::loadWords) }
    val fallback = remember(engine) { sqlSyntax(engine, null) }
    val ref = o.tab.ref
    val planner = o.planner
    ObjectScreen(
        ObjectView(
            o.tab, o.state, o.draft, o.page, { o.code }, planner.plan, planner.wanted, o.plan(planner.wanted), conn,
            oracle = engine == "oracle" || o.oracle, placeholder = o.placeholder, postgres = engine == "postgres" || o.postgres,
            canRename = ref != null && canRename(vm.kindsOf(o.tab.connection), ref.kind),
            settings = vm.settings, syntax = vm.syntaxes[engine] ?: fallback, notice = vm.notice, strip = o.strip,
        ),
        tabCount,
        ObjectActions(
            onBack = vm::back,
            onTabs = { vm.push(Screen.Tabs) },
            onConnect = { vm.connections?.firstOrNull { it.id == o.tab.connection }?.let { vm.connect(it) } },
            onRetry = o::reload,
            onCloseTab = { vm.closeTab(o.tab.id, force = true) },
            onPage = o::show,
            onData = { ref?.let { vm.openTable(o.tab.connection, it.schema, it.name, view = true) } },
            onProps = { o.edit(it) },
            onName = { o.rename(it) },
            onKind = { o.kind(it) },
            onTables = o::loadTables,
            onCode = o::editCode,
            onTyping = o::typing,
            onSuggestion = o::suggestion,
            onKey = o::key,
            onUndo = o::undo,
            onRedo = o::redo,
            onParam = o::param,
            onRevert = o::revert,
            onApply = planner::submit,
            onConfirm = planner::confirm,
            onDismiss = o::dismiss,
            onStatements = o::statements,
            onJump = o::jump,
            onCloseOutcome = o::closeOutcome,
            onCopy = vm::copy,
            onConsole = { vm.newQuery(o.tab.connection, it) },
            onAsk = { kind -> o.state.definition?.let { vm.askObject(o.tab.connection, it.`object`, kind) } },
            onReview = o::review,
            onCall = { vm.callRoutine(o.tab.id) },
        ),
        strip = { StripState(chips(o.suggest.answer, o.code)?.second.orEmpty(), o.steps.canUndo, o.steps.canRedo) },
    )
    vm.prompt?.let { PromptDialog(it, vm::answerPrompt, vm::dismissPrompt) }
}

/** A query or console tab: its session opens when shown; leaving saves what was typed. */
@Composable
private fun QueryTabScreen(
    vm: AppViewModel,
    q: QueryTab,
    tabCount: Int,
    schemaSheet: Boolean,
    txSheet: Boolean,
    onSchemaSheet: (Boolean) -> Unit,
    onTxSheet: (Boolean) -> Unit,
) {
    val state = q.state
    LaunchedEffect(q) { q.show() }
    DisposableEffect(q) { onDispose { q.hide() } }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    if (state.running) LaunchedEffect(state.startedAt) {
        while (true) {
            now = System.currentTimeMillis()
            delay(500)
        }
    }
    val engine = vm.connections?.firstOrNull { it.id == q.tab.connection }?.engine ?: q.session?.engine
    LaunchedEffect(engine) { engine?.let(vm::loadWords) }
    val fallback = remember(engine) { sqlSyntax(engine, null) }
    val syntax = vm.syntaxes[engine] ?: fallback
    q.keywords = syntax.keywords
    // Read through derivedStateOf: a key typed recomposes this screen only when the dot appears or goes.
    val dirty by remember(q) { derivedStateOf { q.dirty } }
    // The run buttons need the statements as soon as the text and the session are there.
    LaunchedEffect(state.session?.session, state.loaded) { q.split() }
    Box(Modifier.fillMaxSize()) {
        QueryScreen(
            q.tab, state, q.tx, { q.text }, QueryLook(vm.settings, q.inline, engine == "redis", dirty, syntax, strip = q.strip), tabCount,
            if (schemaSheet) vm.sheetConnections(q) else emptyList(), schemaSheet, txSheet,
            ((now - state.startedAt) / 1000).toInt().coerceAtLeast(0), vm.notice,
            statements = q.statements.map { it.first },
            actions = QueryActions(
                onBack = vm::back,
                onTabs = { vm.push(Screen.Tabs) },
                onConnect = { q.open() },
                onEdit = q::edit,
                onRun = { q.run() },
                onRunAt = q::runAt,
                onRunFile = { q.run(file = true) },
                onStop = q::stop,
                onClear = q::clear,
                onSchemaSheet = { if (it) vm.loadSchemas(); onSchemaSheet(it) },
                onPick = q::switchTo,
                onTxSheet = onTxSheet,
                onMode = q::setMode,
                onCommit = q::commit,
                onAsk = q::ask,
                onRollback = q::rollback,
                onSettle = q::settle,
                onConfirmRun = q::confirmRun,
                onDismissConfirm = q::dismissConfirm,
                onBindEdit = q::editBind,
                onRunBinds = q::runBinds,
                onDismissBinds = q::dismissBinds,
                onMessages = q::showMessages,
                onSet = q::pick,
                onVisible = q::visible,
                onCell = q::openCell,
                onCellMore = q::moreCell,
                onCellCopy = { vm.copyQueryCell(q.tab.id) },
                onCellClose = q::closeCell,
                onOpenBlock = q::openBlock,
                onClosePanel = q::closePanel,
                onReload = q::reload,
                onOverwrite = q::overwrite,
                onSave = { q.saveFile() },
                onFormat = { engine?.let(q::format) },
                onHistory = { vm.historyFrom(q.tab.id) },
                onSaveAs = q::askSaveAs,
                onSaveAsEdit = q::editSaveAs,
                onSaveAsDone = q::saveAs,
                onSaveAsCancel = q::cancelSaveAs,
                onCloseTab = { vm.closeTab(q.tab.id, force = true) },
                onTyping = q::typing,
                onSuggestion = q::suggestion,
                onKey = q::key,
                onUndo = q::undo,
                onRedo = q::redo,
            ),
            strip = { StripState(chips(q.suggest.answer, q.text)?.second.orEmpty(), q.steps.canUndo, q.steps.canRedo) },
        )
        vm.prompt?.let { PromptDialog(it, vm::answerPrompt, vm::dismissPrompt) }
    }
}
