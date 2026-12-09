package io.github.lamka02sk.deadlock.app

import android.view.KeyEvent
import androidx.annotation.StringRes
import io.github.lamka02sk.deadlock.R
import kotlinx.serialization.Serializable

// Hardware keyboard shortcuts (`Shortcuts`): the bindings, matching and rebinding. Pure, unit-tested.

/** A key with its modifiers; [key] is an Android key code. */
@Serializable
data class Chord(val key: Int, val ctrl: Boolean = false, val alt: Boolean = false, val shift: Boolean = false)

/** The screens shortcuts belong to; a shortcut with no places works everywhere. */
enum class Place { Query, Object, Table, Browser, Files }

enum class Section(@StringRes val title: Int) {
    Editor(R.string.keys_editor), Browse(R.string.keys_browse), Objects(R.string.keys_objects),
}

private fun ctrl(key: Int, shift: Boolean = false, alt: Boolean = false) = Chord(key, ctrl = true, alt = alt, shift = shift)

/**
 * The artboard's list, less what the phone has no action for (Move row up / down: object editors have no row
 * order to change). [places] null: on every screen.
 */
enum class Shortcut(val section: Section, @StringRes val label: Int, val default: Chord, val places: Set<Place>?) {
    RunStatement(Section.Editor, R.string.keys_run, ctrl(KeyEvent.KEYCODE_ENTER), setOf(Place.Query)),
    RunFile(Section.Editor, R.string.keys_run_file, ctrl(KeyEvent.KEYCODE_ENTER, shift = true), setOf(Place.Query)),
    Stop(Section.Editor, R.string.keys_stop, ctrl(KeyEvent.KEYCODE_F2), setOf(Place.Query)),
    Format(Section.Editor, R.string.keys_format, ctrl(KeyEvent.KEYCODE_L, alt = true), setOf(Place.Query)),
    Complete(Section.Editor, R.string.keys_complete, ctrl(KeyEvent.KEYCODE_SPACE), setOf(Place.Query, Place.Object)),
    NewQuery(Section.Editor, R.string.keys_new_query, ctrl(KeyEvent.KEYCODE_N), null),
    OpenConsole(Section.Editor, R.string.keys_console, ctrl(KeyEvent.KEYCODE_N, shift = true), null),
    OpenFile(Section.Editor, R.string.keys_open_file, ctrl(KeyEvent.KEYCODE_O), null),
    Save(Section.Editor, R.string.keys_save, ctrl(KeyEvent.KEYCODE_S), setOf(Place.Query)),
    Commit(Section.Editor, R.string.keys_commit, ctrl(KeyEvent.KEYCODE_ENTER, shift = true, alt = true), setOf(Place.Query, Place.Table)),
    Search(Section.Browse, R.string.keys_search, ctrl(KeyEvent.KEYCODE_F, shift = true), null),
    History(Section.Browse, R.string.keys_history, ctrl(KeyEvent.KEYCODE_H), null),
    Refresh(Section.Browse, R.string.keys_refresh, Chord(KeyEvent.KEYCODE_F5), setOf(Place.Browser)),
    RenameFile(Section.Browse, R.string.keys_rename_file, Chord(KeyEvent.KEYCODE_F2), setOf(Place.Files)),
    DeleteFile(Section.Browse, R.string.keys_delete_file, Chord(KeyEvent.KEYCODE_FORWARD_DEL), setOf(Place.Files)),
    Apply(Section.Objects, R.string.keys_apply, ctrl(KeyEvent.KEYCODE_ENTER), setOf(Place.Object)),
    Statements(Section.Objects, R.string.keys_statements, ctrl(KeyEvent.KEYCODE_P, shift = true), setOf(Place.Object)),
}

/** [s]'s chord: the user's, else the default. */
fun PhoneSettings.chord(s: Shortcut): Chord = keys[s.name] ?: s.default

/** Two shortcuts can fire on one screen. */
private fun Shortcut.meets(o: Shortcut) = places == null || o.places == null || places.any { it in o.places }

/** The shortcut [c] runs on [place] (null: a screen none belongs to), or null. */
fun PhoneSettings.match(c: Chord, place: Place?): Shortcut? =
    Shortcut.entries.firstOrNull { (it.places == null || place in it.places) && chord(it) == c }

/** Why a chord was not taken. */
sealed interface Refusal {
    /** [by] already has it on a screen [Shortcut] works on too. */
    data class Taken(val by: Shortcut) : Refusal

    /** A key that types text, without Ctrl or Alt: it would swallow typing. */
    data object Types : Refusal
}

/** A printable key needs Ctrl or Alt; F keys, Del, Esc and the like do not. */
private fun types(c: Chord) = !c.ctrl && !c.alt && (c.key in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 ||
    c.key in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z || c.key in typing)

private val typing = setOf(
    KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_COMMA,
    KeyEvent.KEYCODE_PERIOD, KeyEvent.KEYCODE_MINUS, KeyEvent.KEYCODE_EQUALS, KeyEvent.KEYCODE_SEMICOLON,
    KeyEvent.KEYCODE_APOSTROPHE, KeyEvent.KEYCODE_SLASH, KeyEvent.KEYCODE_BACKSLASH, KeyEvent.KEYCODE_GRAVE,
    KeyEvent.KEYCODE_LEFT_BRACKET, KeyEvent.KEYCODE_RIGHT_BRACKET, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
)

/** The settings with [s] on [c], or why not. A chord equal to the default is stored as no override. */
fun PhoneSettings.rebind(s: Shortcut, c: Chord): Pair<PhoneSettings?, Refusal?> {
    if (types(c)) return null to Refusal.Types
    Shortcut.entries.firstOrNull { it != s && it.meets(s) && chord(it) == c }?.let { return null to Refusal.Taken(it) }
    return copy(keys = if (c == s.default) keys - s.name else keys + (s.name to c)) to null
}

/** Ctrl, Alt, Shift and Meta pressed alone: recording waits for the key they go with. */
fun isModifier(key: Int) = key in setOf(
    KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_CTRL_RIGHT, KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_ALT_RIGHT,
    KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT, KeyEvent.KEYCODE_META_LEFT, KeyEvent.KEYCODE_META_RIGHT,
)

/** The chips of [c]: "Ctrl", "Alt", "Shift", then the key. */
fun keyChips(c: Chord): List<String> = listOfNotNull("Ctrl".takeIf { c.ctrl }, "Alt".takeIf { c.alt }, "Shift".takeIf { c.shift }) + keyName(c.key)

fun keyName(key: Int): String = when (key) {
    in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z -> ('A' + (key - KeyEvent.KEYCODE_A)).toString()
    in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> ('0' + (key - KeyEvent.KEYCODE_0)).toString()
    in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 -> "F${key - KeyEvent.KEYCODE_F1 + 1}"
    KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> "Enter"
    KeyEvent.KEYCODE_SPACE -> "Space"
    KeyEvent.KEYCODE_FORWARD_DEL -> "Del"
    KeyEvent.KEYCODE_DEL -> "Backspace"
    KeyEvent.KEYCODE_TAB -> "Tab"
    KeyEvent.KEYCODE_ESCAPE -> "Esc"
    KeyEvent.KEYCODE_DPAD_UP -> "Up"
    KeyEvent.KEYCODE_DPAD_DOWN -> "Down"
    KeyEvent.KEYCODE_DPAD_LEFT -> "Left"
    KeyEvent.KEYCODE_DPAD_RIGHT -> "Right"
    KeyEvent.KEYCODE_MOVE_HOME -> "Home"
    KeyEvent.KEYCODE_MOVE_END -> "End"
    KeyEvent.KEYCODE_PAGE_UP -> "PgUp"
    KeyEvent.KEYCODE_PAGE_DOWN -> "PgDn"
    KeyEvent.KEYCODE_INSERT -> "Ins"
    KeyEvent.KEYCODE_COMMA -> ","
    KeyEvent.KEYCODE_PERIOD -> "."
    KeyEvent.KEYCODE_SLASH -> "/"
    KeyEvent.KEYCODE_SEMICOLON -> ";"
    KeyEvent.KEYCODE_MINUS -> "-"
    KeyEvent.KEYCODE_EQUALS -> "="
    KeyEvent.KEYCODE_LEFT_BRACKET -> "["
    KeyEvent.KEYCODE_RIGHT_BRACKET -> "]"
    else -> "#$key"
}

// ---- the app lock

const val LOCK_AFTER_MS = 5 * 60_000L

/**
 * When the lock shows: at start (when on) and on coming back after [after] away. [now] is a monotonic clock,
 * injected for tests. Pure state, read by the activity.
 */
class LockTimer(private val now: () -> Long, private val after: Long = LOCK_AFTER_MS) {
    private var awayAt: Long? = null

    /** The app went to the background. */
    fun away() {
        awayAt = now()
    }

    /** The app came back: true when it must lock. */
    fun back(on: Boolean): Boolean {
        val at = awayAt ?: return false
        awayAt = null
        return on && now() - at >= after
    }
}
