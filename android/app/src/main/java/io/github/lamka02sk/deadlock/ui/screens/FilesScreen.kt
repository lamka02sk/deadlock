package io.github.lamka02sk.deadlock.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.lamka02sk.deadlock.R
import io.github.lamka02sk.deadlock.app.FileRow
import io.github.lamka02sk.deadlock.app.FilesState
import io.github.lamka02sk.deadlock.app.NameEdit
import io.github.lamka02sk.deadlock.app.fileRows
import io.github.lamka02sk.deadlock.app.nameOf
import io.github.lamka02sk.deadlock.app.parentOf
import io.github.lamka02sk.deadlock.remote.FileEntry
import io.github.lamka02sk.deadlock.ui.components.AppBar
import io.github.lamka02sk.deadlock.ui.components.BottomNav
import io.github.lamka02sk.deadlock.ui.components.BottomSheet
import io.github.lamka02sk.deadlock.ui.components.ButtonKind
import io.github.lamka02sk.deadlock.ui.components.ChangeDot
import io.github.lamka02sk.deadlock.ui.components.DlButton
import io.github.lamka02sk.deadlock.ui.components.DlDialog
import io.github.lamka02sk.deadlock.ui.components.DlIconButton
import io.github.lamka02sk.deadlock.ui.components.DlIcons
import io.github.lamka02sk.deadlock.ui.components.DlTextField
import io.github.lamka02sk.deadlock.ui.components.Ellipsized
import io.github.lamka02sk.deadlock.ui.components.ErrorLine
import io.github.lamka02sk.deadlock.ui.components.Fab
import io.github.lamka02sk.deadlock.ui.components.Hint
import io.github.lamka02sk.deadlock.ui.components.Notice
import io.github.lamka02sk.deadlock.ui.components.Page
import io.github.lamka02sk.deadlock.ui.components.Root
import io.github.lamka02sk.deadlock.ui.components.SheetRow
import io.github.lamka02sk.deadlock.ui.components.SheetSeparator
import io.github.lamka02sk.deadlock.ui.components.Spinner
import io.github.lamka02sk.deadlock.ui.components.TabCounter
import io.github.lamka02sk.deadlock.ui.theme.Dl

/** Callbacks of the Files root. */
class FilesActions(
    val onTabs: () -> Unit = {},
    val onNav: (Root) -> Unit = {},
    val onFilter: (String?) -> Unit = {},
    val onRefresh: () -> Unit = {},
    val onToggle: (String) -> Unit = {},
    val onOpen: (String) -> Unit = {},
    val onMenu: (FileEntry?) -> Unit = {},
    val onRename: (FileEntry) -> Unit = {},
    val onRenameEdit: (String) -> Unit = {},
    val onRenameDone: () -> Unit = {},
    val onRenameCancel: () -> Unit = {},
    val onAskDelete: (FileEntry?) -> Unit = {},
    val onDelete: () -> Unit = {},
    val onAskCreate: (dir: Boolean, folder: String) -> Unit = { _, _ -> },
    val onCreateEdit: (String) -> Unit = {},
    val onCreateDone: () -> Unit = {},
    val onCreateCancel: () -> Unit = {},
)

/**
 * `Files`: the project's `.sql` files as a tree. [open] are the paths open in a tab, [unsaved] those with
 * unsaved changes, [current] the current tab's path.
 */
@Composable
fun FilesScreen(
    project: String,
    state: FilesState,
    open: Set<String>,
    unsaved: Set<String>,
    current: String?,
    tabs: Int,
    notice: String?,
    actions: FilesActions,
) {
    val c = Dl.colors
    val entries = state.entries
    Box(Modifier.fillMaxSize()) {
        Page {
            if (state.filter != null) SearchBar(state.filter, { actions.onFilter(it) }, { actions.onFilter(null) }, stringResource(R.string.files_filter))
            else AppBar(stringResource(R.string.nav_files), project) {
                DlIconButton(DlIcons.Search, stringResource(R.string.files_filter), { actions.onFilter("") })
                TabCounter(tabs, actions.onTabs)
                FilesMore(actions)
            }
            when {
                entries == null -> Box(Modifier.weight(1f).fillMaxWidth().padding(16.dp)) {
                    state.error?.let { ErrorLine(it) } ?: Spinner(modifier = Modifier.align(Alignment.Center))
                }
                entries.isEmpty() -> Column(
                    Modifier.weight(1f).fillMaxWidth().padding(start = 32.dp, end = 32.dp, bottom = 80.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
                ) {
                    Text(stringResource(R.string.files_empty_title), style = Dl.type.title.copy(lineHeight = 28.sp, letterSpacing = 0.sp), color = c.tx)
                    Text(stringResource(R.string.files_empty_body), style = Dl.type.lead, color = c.tx2)
                    DlButton(
                        stringResource(R.string.files_new_file), { actions.onAskCreate(false, "") }, Modifier.padding(top = 12.dp),
                        icon = DlIcons.Plus, large = true,
                    )
                }
                else -> {
                    val rows = remember(entries, state.collapsed, state.filter) { fileRows(entries, state.collapsed, state.filter.orEmpty()) }
                    LazyColumn(Modifier.weight(1f)) {
                        state.error?.let { item { ErrorLine(it, Modifier.padding(16.dp)) } }
                        items(rows, key = { it.entry.path }) { r ->
                            val rename = state.rename?.takeIf { it.path == r.entry.path }
                            Box(Modifier.animateItem()) {
                                when {
                                    rename != null -> RenameRow(r, rename, actions)
                                    r.entry.dir -> FolderLine(r, actions)
                                    else -> FileLine(r, r.entry.path in open, r.entry.path in unsaved, r.entry.path == current, actions)
                                }
                            }
                        }
                        item(key = "\u0000hints") { // no path holds a NUL
                            Column(Modifier.animateItem().padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                if (state.capped) Hint(stringResource(R.string.files_capped))
                                Hint(stringResource(R.string.files_open_hint))
                            }
                        }
                        item { Box(Modifier.height(80.dp)) } // the FAB never covers the last row
                    }
                }
            }
            BottomNav(Root.Files, actions.onNav)
        }
        if (!entries.isNullOrEmpty() && state.filter == null) {
            Fab(DlIcons.Plus, stringResource(R.string.files_new_file), { actions.onAskCreate(false, "") }, Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = 100.dp))
        }
        Notice(notice, Modifier.align(Alignment.BottomCenter).padding(bottom = 100.dp))
        state.menu?.let { FileMenu(it, project, actions) }
        state.delete?.let { e ->
            val folder = parentOf(e.path).let { if (it.isEmpty()) stringResource(R.string.files_root_folder) else "$it/" }
            DlDialog(
                stringResource(R.string.files_delete_title, nameOf(e.path)), { actions.onAskDelete(null) },
                actions = {
                    DlButton(stringResource(R.string.cancel), { actions.onAskDelete(null) }, kind = ButtonKind.Text, height = 44.dp)
                    DlButton(
                        stringResource(if (e.dir) R.string.files_delete_folder else R.string.files_delete_file), actions.onDelete,
                        kind = ButtonKind.Destructive, height = 44.dp,
                    )
                },
            ) {
                Text(stringResource(if (e.dir) R.string.files_delete_folder_body else R.string.files_delete_body, folder), style = Dl.type.body, color = c.tx2)
            }
        }
        state.create?.let { n ->
            val title = when {
                n.path.isEmpty() -> stringResource(if (n.dir) R.string.files_new_folder else R.string.files_new_file)
                else -> stringResource(if (n.dir) R.string.files_new_folder_in else R.string.files_new_file_in, nameOf(n.path))
            }
            NameDialog(
                title, n, if (n.dir) null else stringResource(R.string.files_name_hint), stringResource(R.string.files_create),
                actions.onCreateEdit, actions.onCreateDone, actions.onCreateCancel,
            )
        }
    }
}

/** A name dialog: New file, New folder, Save as file. */
@Composable
internal fun NameDialog(
    title: String,
    edit: NameEdit,
    hint: String?,
    confirm: String,
    onEdit: (String) -> Unit,
    onDone: () -> Unit,
    onCancel: () -> Unit,
) {
    DlDialog(
        title, onCancel,
        actions = {
            DlButton(stringResource(R.string.cancel), onCancel, kind = ButtonKind.Text, height = 44.dp)
            DlButton(confirm, onDone, enabled = edit.text.isNotBlank(), busy = edit.busy, height = 44.dp)
        },
    ) { DlTextField(edit.text, onEdit, stringResource(R.string.files_name), hint = hint, error = edit.error) }
}

/** Closing a file tab with unsaved changes: Save, Discard or Cancel. */
@Composable
fun CloseUnsavedDialog(name: String, onSave: () -> Unit, onDiscard: () -> Unit, onCancel: () -> Unit) {
    DlDialog(
        stringResource(R.string.file_close_title, name), onCancel,
        actions = {
            DlButton(stringResource(R.string.cancel), onCancel, kind = ButtonKind.Text, height = 44.dp)
            DlButton(stringResource(R.string.file_discard), onDiscard, kind = ButtonKind.DestructiveOutlined, height = 44.dp)
            DlButton(stringResource(R.string.file_save), onSave, height = 44.dp)
        },
    ) { Text(stringResource(R.string.file_close_body), style = Dl.type.body, color = Dl.colors.tx2) }
}

/** More: New folder at the root, Refresh. */
@Composable
private fun FilesMore(actions: FilesActions) {
    var open by remember { mutableStateOf(false) }
    val c = Dl.colors
    Box {
        DlIconButton(DlIcons.Kebab, stringResource(R.string.files_more), { open = true })
        DropdownMenu(open, { open = false }, containerColor = c.raise) {
            for ((text, action) in listOf(R.string.files_new_folder to { actions.onAskCreate(true, "") }, R.string.files_refresh to actions.onRefresh)) {
                DropdownMenuItem(text = { Text(stringResource(text), style = Dl.type.body, color = c.tx) }, onClick = { open = false; action() })
            }
        }
    }
}

// Folders start at 8 dp and files at 40 (under the folder icon); each level adds 32.
private fun folderIndent(depth: Int) = (8 + 32 * depth).dp
private fun fileIndent(depth: Int) = (40 + 32 * depth).dp

@Composable
private fun FolderLine(r: FileRow, actions: FilesActions) {
    val c = Dl.colors
    val state = stringResource(if (r.open) R.string.tree_expanded else R.string.tree_collapsed)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { actions.onToggle(r.entry.path) }
            .semantics { stateDescription = state }.padding(start = folderIndent(r.depth), end = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(if (r.open) DlIcons.ChevronDown else DlIcons.ChevronRight, null, Modifier.size(20.dp), tint = c.tx3)
        Icon(DlIcons.Folder, null, Modifier.size(20.dp), tint = c.tx3)
        Ellipsized(r.name, Dl.type.body, c.tx, Modifier.weight(1f))
        Text(r.count.toString(), style = Dl.type.monoSmall, color = c.tx3)
        DlIconButton(DlIcons.Kebab, stringResource(R.string.files_actions, r.name), { actions.onMenu(r.entry) })
    }
}

@Composable
private fun FileLine(r: FileRow, open: Boolean, unsaved: Boolean, current: Boolean, actions: FilesActions) {
    val c = Dl.colors
    Row(Modifier.fillMaxWidth().background(if (current) c.sel else Color.Transparent).padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).heightIn(min = 48.dp).clickable(role = Role.Button) { actions.onOpen(r.entry.path) }
                .padding(start = fileIndent(r.depth), end = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(DlIcons.File, null, Modifier.size(20.dp), tint = c.tx3)
            Ellipsized(r.name, if (open) Dl.type.button else Dl.type.body, c.tx, Modifier.weight(1f, fill = false))
            if (unsaved) ChangeDot(warn = false, label = stringResource(R.string.unsaved_changes))
        }
        DlIconButton(DlIcons.Kebab, stringResource(R.string.files_actions, r.name), { actions.onMenu(r.entry) })
    }
}

/** `FilesRename`: the row becomes a field with the `.sql` suffix fixed, Rename and Cancel. */
@Composable
private fun RenameRow(r: FileRow, edit: NameEdit, actions: FilesActions) {
    val c = Dl.colors
    val shape = RoundedCornerShape(6.dp)
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val indent = if (r.entry.dir) folderIndent(r.depth) else fileIndent(r.depth)
    val label = stringResource(R.string.files_rename_label, r.name)
    Column(Modifier.background(c.sel)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = indent, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (r.entry.dir) DlIcons.Folder else DlIcons.File, null, Modifier.size(20.dp), tint = c.tx3)
            BasicTextField(
                edit.text, actions.onRenameEdit,
                Modifier.weight(1f).padding(start = 12.dp).focusRequester(focus).semantics { contentDescription = label },
                singleLine = true,
                textStyle = Dl.type.body.copy(color = c.tx),
                cursorBrush = SolidColor(c.blue),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done, autoCorrectEnabled = false),
                keyboardActions = KeyboardActions(onDone = { actions.onRenameDone() }),
                decorationBox = { inner ->
                    Row(
                        Modifier.height(40.dp).clip(shape).background(c.bg).border(2.dp, if (edit.error != null) c.danger else c.blue, shape)
                            .padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.weight(1f)) { inner() }
                        if (!r.entry.dir) Text(".sql", style = Dl.type.body, color = c.tx3)
                    }
                },
            )
            DlIconButton(DlIcons.Check, stringResource(R.string.files_rename), actions.onRenameDone, tint = c.link, enabled = !edit.busy)
            DlIconButton(DlIcons.Close, stringResource(R.string.files_rename_cancel), actions.onRenameCancel)
        }
        val under = Modifier.padding(start = indent + 32.dp, end = 16.dp, top = 6.dp, bottom = 10.dp)
        edit.error?.let { ErrorLine(it, under) } ?: Hint(stringResource(R.string.files_rename_hint), under)
    }
}

/** `FilesMenu`: Rename, New file / New folder in the entry's folder (a folder's own), Delete. */
@Composable
private fun FileMenu(e: FileEntry, project: String, actions: FilesActions) {
    val folder = if (e.dir) e.path else parentOf(e.path)
    val folderName = if (folder.isEmpty()) project else nameOf(folder)
    BottomSheet(
        nameOf(e.path), { actions.onMenu(null) }, icon = if (e.dir) DlIcons.Folder else DlIcons.File,
        titleStyle = Dl.type.sheetTitle.copy(fontSize = 15.sp), subtitle = parentOf(e.path).ifEmpty { project },
    ) {
        SheetRow(DlIcons.Pencil, stringResource(R.string.files_rename), { actions.onRename(e) })
        SheetRow(DlIcons.NewQuery, stringResource(R.string.files_new_file_in, folderName), { actions.onAskCreate(false, folder) })
        SheetRow(DlIcons.NewFolder, stringResource(R.string.files_new_folder_in, folderName), { actions.onAskCreate(true, folder) })
        SheetSeparator()
        SheetRow(DlIcons.Trash, stringResource(R.string.files_delete), { actions.onAskDelete(e) }, danger = true)
    }
}
