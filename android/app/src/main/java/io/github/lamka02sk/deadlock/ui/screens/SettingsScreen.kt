package io.github.lamka02sk.deadlock.ui.screens

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.size
import io.github.lamka02sk.deadlock.R
import io.github.lamka02sk.deadlock.app.Indent
import io.github.lamka02sk.deadlock.app.KeywordCase
import io.github.lamka02sk.deadlock.app.PhoneSettings
import io.github.lamka02sk.deadlock.app.ResultsPlace
import io.github.lamka02sk.deadlock.app.ThemeMode
import io.github.lamka02sk.deadlock.ui.components.AppBar
import io.github.lamka02sk.deadlock.ui.components.BottomNav
import io.github.lamka02sk.deadlock.ui.components.ButtonKind
import io.github.lamka02sk.deadlock.ui.components.Divider
import io.github.lamka02sk.deadlock.ui.components.DlButton
import io.github.lamka02sk.deadlock.ui.components.DlDialog
import io.github.lamka02sk.deadlock.ui.components.DlIcons
import io.github.lamka02sk.deadlock.ui.components.DlTextField
import io.github.lamka02sk.deadlock.ui.components.ErrorLine
import io.github.lamka02sk.deadlock.remote.SettingsResult
import io.github.lamka02sk.deadlock.ui.components.Hint
import io.github.lamka02sk.deadlock.ui.components.ListRow
import io.github.lamka02sk.deadlock.ui.components.Page
import io.github.lamka02sk.deadlock.ui.components.Root
import io.github.lamka02sk.deadlock.ui.components.RowIcon
import io.github.lamka02sk.deadlock.ui.components.SectionHeader
import io.github.lamka02sk.deadlock.ui.components.Segmented
import io.github.lamka02sk.deadlock.ui.components.Select
import io.github.lamka02sk.deadlock.ui.components.StatusDot
import io.github.lamka02sk.deadlock.ui.components.SwitchRow
import io.github.lamka02sk.deadlock.ui.components.TwoLines
import io.github.lamka02sk.deadlock.ui.theme.Dl

/** The Computer section's facts. [status] is "Connected · Deadlock 0.1.6" or the link's trouble. */
data class ComputerInfo(val address: String, val connected: Boolean, val status: String)

@Composable
fun SettingsScreen(
    settings: PhoneSettings,
    computer: ComputerInfo,
    tabs: Int,
    askUnpair: Boolean,
    onChange: (PhoneSettings) -> Unit,
    onAskUnpair: (Boolean) -> Unit,
    onUnpair: () -> Unit,
    onTabs: () -> Unit,
    onNav: (Root) -> Unit,
    scroll: ScrollState = rememberScrollState(),
    safety: SettingsResult? = null,
    safetyError: String? = null,
    askClear: Boolean = false,
    onSafety: (SettingsResult) -> Unit = {},
    onAskClear: (Boolean) -> Unit = {},
    onClearHistory: () -> Unit = {},
    /** The phone has a screen lock to unlock with; without one the lock switch says so and stays off. */
    canLock: Boolean = true,
    onShortcuts: () -> Unit = {},
) {
    val c = Dl.colors
    val s = settings
    Box(Modifier.fillMaxSize()) {
        Page {
            AppBar(stringResource(R.string.settings_title), tabs = tabs, onTabs = onTabs)
            Column(Modifier.weight(1f).verticalScroll(scroll)) {
                Hint(stringResource(R.string.settings_intro), Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp))
                SectionHeader(stringResource(R.string.settings_computer))
                ListRow(divider = false) {
                    RowIcon(DlIcons.Computer)
                    TwoLines({ Text(computer.address, style = Dl.type.monoInput, color = c.tx) }) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            StatusDot(computer.connected)
                            Text(computer.status, style = Dl.type.small, color = c.tx2)
                        }
                    }
                }
                Pad(top = 0.dp, gap = 6.dp) {
                    DlButton(stringResource(R.string.settings_unpair), { onAskUnpair(true) }, kind = ButtonKind.DestructiveOutlined, height = 44.dp)
                    Hint(stringResource(R.string.settings_unpair_hint))
                }
                Pad(top = 0.dp) {
                    SwitchRow(
                        stringResource(R.string.settings_lock), s.lock && canLock, { onChange(s.copy(lock = it)) },
                        hint = stringResource(if (canLock) R.string.settings_lock_hint else R.string.settings_lock_none), enabled = canLock,
                    )
                }

                Section(R.string.settings_appearance) {
                    Segmented(
                        stringResource(R.string.settings_theme),
                        listOf(R.string.settings_theme_system, R.string.settings_theme_light, R.string.settings_theme_dark).map { stringResource(it) },
                        s.theme.ordinal, { onChange(s.copy(theme = ThemeMode.entries[it])) },
                        hint = stringResource(R.string.settings_theme_hint),
                    )
                    Segmented(
                        stringResource(R.string.settings_editor_size), SIZES.map { stringResource(R.string.settings_px, it) },
                        SIZES.indexOf(s.editorSize).coerceAtLeast(0), { onChange(s.copy(editorSize = SIZES[it])) },
                        hint = stringResource(R.string.settings_editor_size_hint),
                    )
                }
                Section(R.string.settings_editor) {
                    Segmented(
                        stringResource(R.string.settings_indent),
                        listOf(R.string.settings_indent_2, R.string.settings_indent_4, R.string.settings_indent_tab).map { stringResource(it) },
                        s.indent.ordinal, { onChange(s.copy(indent = Indent.entries[it])) },
                        hint = stringResource(R.string.settings_indent_hint),
                    )
                    Select(
                        stringResource(R.string.settings_keywords),
                        listOf(R.string.settings_keywords_lower, R.string.settings_keywords_upper, R.string.settings_keywords_keep).map { stringResource(it) },
                        s.keywords.ordinal, { onChange(s.copy(keywords = KeywordCase.entries[it])) },
                    )
                    SwitchRow(
                        stringResource(R.string.settings_wrap), s.wrap, { onChange(s.copy(wrap = it)) },
                        hint = stringResource(R.string.settings_wrap_hint),
                    )
                }
                Section(R.string.settings_results) {
                    Segmented(
                        stringResource(R.string.settings_show_results),
                        listOf(stringResource(R.string.settings_results_inline), stringResource(R.string.settings_results_panel)),
                        s.results.ordinal, { onChange(s.copy(results = ResultsPlace.entries[it])) },
                        hint = stringResource(R.string.settings_results_hint),
                    )
                }
                Pad {
                    Segmented(
                        stringResource(R.string.settings_rows), ROWS.map { "%,d".format(it).replace(',', ' ') },
                        ROWS.indexOf(s.rowsPerPage).coerceAtLeast(0), { onChange(s.copy(rowsPerPage = ROWS[it])) },
                        hint = stringResource(R.string.settings_rows_hint),
                    )
                    DlTextField(
                        s.nullText, { onChange(s.copy(nullText = it)) }, stringResource(R.string.settings_null),
                        mono = true, hint = stringResource(R.string.settings_null_hint),
                    )
                }
                // The desktop owns these three (it enforces them): read with `settings.get`, changed with `settings.set`.
                Section(R.string.settings_safety) {
                    Hint(stringResource(R.string.settings_safety_shared))
                    val on = safety != null
                    val v = safety ?: SettingsResult(tx_manual = true, ask_dangerous = true, keep_history = true)
                    Segmented(
                        stringResource(R.string.settings_start_in),
                        listOf(stringResource(R.string.settings_auto_commit), stringResource(R.string.settings_manual)),
                        if (v.tx_manual) 1 else 0, { onSafety(v.copy(tx_manual = it == 1)) },
                        hint = stringResource(R.string.settings_start_in_hint), enabled = on,
                    )
                    SwitchRow(
                        stringResource(R.string.settings_ask), v.ask_dangerous, { onSafety(v.copy(ask_dangerous = it)) },
                        hint = stringResource(R.string.settings_ask_hint), enabled = on,
                    )
                    SwitchRow(
                        stringResource(R.string.settings_history), v.keep_history, { onSafety(v.copy(keep_history = it)) },
                        hint = stringResource(R.string.settings_history_hint), enabled = on,
                    )
                    safetyError?.let { ErrorLine(it) }
                    DlButton(stringResource(R.string.settings_clear_history), { onAskClear(true) }, kind = ButtonKind.DestructiveOutlined, enabled = on)
                }
                Divider()
                ListRow(divider = false, onClick = onShortcuts) {
                    RowIcon(DlIcons.Keyboard)
                    TwoLines({ Text(stringResource(R.string.settings_shortcuts), style = Dl.type.body, color = c.tx) }) {
                        Hint(stringResource(R.string.settings_shortcuts_hint))
                    }
                    Icon(DlIcons.ChevronRight, null, Modifier.size(20.dp), tint = c.tx3)
                }
            }
            BottomNav(Root.Settings, onNav)
        }
        if (askUnpair) DlDialog(
            stringResource(R.string.settings_unpair_title), { onAskUnpair(false) },
            actions = {
                DlButton(stringResource(R.string.cancel), { onAskUnpair(false) }, kind = ButtonKind.Text, height = 44.dp)
                DlButton(stringResource(R.string.settings_unpair_confirm), onUnpair, kind = ButtonKind.Destructive, height = 44.dp)
            },
        ) { Text(stringResource(R.string.settings_unpair_body), style = Dl.type.body, color = c.tx2) }
        if (askClear) DlDialog(
            stringResource(R.string.settings_clear_title), { onAskClear(false) },
            actions = {
                DlButton(stringResource(R.string.cancel), { onAskClear(false) }, kind = ButtonKind.Text, height = 44.dp)
                DlButton(stringResource(R.string.settings_clear_history), { onAskClear(false); onClearHistory() }, kind = ButtonKind.Destructive, height = 44.dp)
            },
        ) { Text(stringResource(R.string.settings_clear_body), style = Dl.type.body, color = c.tx2) }
    }
}

private val SIZES = listOf(12, 13, 14, 16)
private val ROWS = listOf(200, 500, 1000, 5000)

/** `.pad`: 16 dp padding, 14 dp between fields. */
@Composable
private fun Pad(top: androidx.compose.ui.unit.Dp = 16.dp, gap: androidx.compose.ui.unit.Dp = 14.dp, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.padding(start = 16.dp, end = 16.dp, top = top, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(gap), content = content)
}

/** A section: hairline, heading, then its fields. */
@Composable
private fun Section(title: Int, content: @Composable ColumnScope.() -> Unit) {
    Divider()
    SectionHeader(stringResource(title))
    Pad(top = 4.dp, content = content)
}
