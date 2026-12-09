package io.github.lamka02sk.deadlock.ui.screens

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.lamka02sk.deadlock.R
import io.github.lamka02sk.deadlock.app.Chord
import io.github.lamka02sk.deadlock.app.PhoneSettings
import io.github.lamka02sk.deadlock.app.Refusal
import io.github.lamka02sk.deadlock.app.Section
import io.github.lamka02sk.deadlock.app.Shortcut
import io.github.lamka02sk.deadlock.app.chord
import io.github.lamka02sk.deadlock.app.keyChips
import io.github.lamka02sk.deadlock.ui.components.AppBar
import io.github.lamka02sk.deadlock.ui.components.ButtonKind
import io.github.lamka02sk.deadlock.ui.components.DlButton
import io.github.lamka02sk.deadlock.ui.components.ErrorLine
import io.github.lamka02sk.deadlock.ui.components.Hint
import io.github.lamka02sk.deadlock.ui.components.ListRow
import io.github.lamka02sk.deadlock.ui.components.Page
import io.github.lamka02sk.deadlock.ui.components.SectionHeader
import io.github.lamka02sk.deadlock.ui.components.navBarSpace
import io.github.lamka02sk.deadlock.ui.theme.Dl

/**
 * `Shortcuts`: the bindings by section; a tap records the next chord into that row ([recording]), [refusal]
 * says why the last one was not taken. The keys themselves reach the view model through the activity.
 */
@Composable
fun ShortcutsScreen(
    settings: PhoneSettings,
    recording: Shortcut?,
    refusal: Refusal?,
    onBack: () -> Unit,
    onRecord: (Shortcut?) -> Unit,
    onReset: () -> Unit,
    scroll: ScrollState = rememberScrollState(),
) {
    Page {
        AppBar(stringResource(R.string.keys_title), stringResource(R.string.keys_subtitle), onBack = onBack)
        Column(Modifier.weight(1f).verticalScroll(scroll)) {
            Hint(stringResource(R.string.keys_intro), Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp))
            for (section in Section.entries) {
                SectionHeader(stringResource(section.title))
                for (s in Shortcut.entries.filter { it.section == section }) {
                    val on = s == recording
                    ListRow(minHeight = if (on) 72.dp else 52.dp, onClick = if (on) null else ({ onRecord(s) }), selected = on) {
                        if (on) Column(Modifier.weight(1f).padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(stringResource(s.label), style = Dl.type.body.copy(fontWeight = FontWeight.Medium), color = Dl.colors.tx)
                            when (refusal) {
                                is Refusal.Taken -> ErrorLine(stringResource(R.string.keys_taken, stringResource(refusal.by.label)))
                                Refusal.Types -> ErrorLine(stringResource(R.string.keys_types))
                                null -> Hint(stringResource(R.string.keys_press))
                            }
                        } else Text(stringResource(s.label), Modifier.weight(1f), style = Dl.type.body, color = Dl.colors.tx)
                        KeyChips(settings.chord(s))
                        if (on) DlButton(stringResource(R.string.cancel), { onRecord(null) }, Modifier.offset(x = 10.dp), kind = ButtonKind.Text)
                    }
                }
            }
            Box(Modifier.navBarSpace().padding(16.dp)) {
                DlButton(stringResource(R.string.keys_reset), onReset, kind = ButtonKind.Outlined)
            }
        }
    }
}

/** `.kb` chips: Ctrl, Alt, Shift and the key, read out as one. */
@Composable
private fun KeyChips(c: Chord) {
    val names = keyChips(c)
    val label = names.joinToString(" ")
    Row(Modifier.semantics(mergeDescendants = true) { contentDescription = label }, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (n in names) {
            val shape = RoundedCornerShape(4.dp)
            Box(
                Modifier.heightIn(min = 24.dp).clip(shape).background(Dl.colors.panel).border(1.dp, Dl.colors.line2, shape).padding(horizontal = 6.dp),
                contentAlignment = Alignment.Center,
            ) { Text(n, style = Dl.type.monoSmall.copy(fontWeight = FontWeight.Medium), color = Dl.colors.tx) }
        }
    }
}
