package io.github.lamka02sk.deadlock.app

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortcutsTest {
    private val s = PhoneSettings()
    private fun ctrl(key: Int, shift: Boolean = false) = Chord(key, ctrl = true, shift = shift)

    @Test
    fun defaultsMatchOnTheirScreens() {
        val enter = ctrl(KeyEvent.KEYCODE_ENTER)
        assertEquals(Shortcut.RunStatement, s.match(enter, Place.Query))
        // One chord, two screens: Apply in an object editor.
        assertEquals(Shortcut.Apply, s.match(enter, Place.Object))
        assertNull(s.match(enter, Place.Browser))
        assertEquals(Shortcut.RunFile, s.match(ctrl(KeyEvent.KEYCODE_ENTER, shift = true), Place.Query))
        // Everywhere ones work on screens no shortcut belongs to.
        assertEquals(Shortcut.Search, s.match(ctrl(KeyEvent.KEYCODE_F, shift = true), null))
        assertEquals(Shortcut.Refresh, s.match(Chord(KeyEvent.KEYCODE_F5), Place.Browser))
        assertNull(s.match(Chord(KeyEvent.KEYCODE_F5), Place.Query))
        assertNull(s.match(Chord(KeyEvent.KEYCODE_A), Place.Query))
        assertEquals(listOf("Ctrl", "Alt", "Shift", "Enter"), keyChips(Shortcut.Commit.default))
        assertEquals(listOf("Del"), keyChips(Shortcut.DeleteFile.default))
    }

    @Test
    fun noTwoDefaultsCollideOnAScreen() {
        for (p in Place.entries.map<Place, Place?> { it } + null) {
            val chords = Shortcut.entries.filter { it.places == null || p in it.places }.map { it.default }
            assertEquals("$p", chords.size, chords.toSet().size)
        }
    }

    @Test
    fun rebindingMovesTheShortcutAndBackToDefaultDropsTheOverride() {
        val (next, why) = s.rebind(Shortcut.Format, ctrl(KeyEvent.KEYCODE_F, shift = false).copy(alt = true))
        assertNull(why)
        next!!
        assertEquals(Shortcut.Format, next.match(Chord(KeyEvent.KEYCODE_F, ctrl = true, alt = true), Place.Query))
        assertNull("the old chord is free", next.match(Shortcut.Format.default, Place.Query))
        val (back, _) = next.rebind(Shortcut.Format, Shortcut.Format.default)
        assertEquals(emptyMap<String, Chord>(), back!!.keys)
    }

    @Test
    fun aChordInUseOnTheSameScreenIsRefused() {
        val (next, why) = s.rebind(Shortcut.Format, ctrl(KeyEvent.KEYCODE_S)) // Save, also on query tabs
        assertNull(next)
        assertEquals(Refusal.Taken(Shortcut.Save), why)
        // An everywhere shortcut clashes with every screen's.
        assertEquals(Refusal.Taken(Shortcut.NewQuery), s.rebind(Shortcut.Apply, ctrl(KeyEvent.KEYCODE_N)).second)
        // Screens apart: Apply's chord may also run the statement; Refresh may take Rename file's F2.
        assertNull(s.rebind(Shortcut.Refresh, Chord(KeyEvent.KEYCODE_F2)).second)
        assertNull(s.rebind(Shortcut.Stop, Shortcut.Statements.default).second)
    }

    @Test
    fun aKeyThatTypesNeedsCtrlOrAlt() {
        assertEquals(Refusal.Types, s.rebind(Shortcut.Refresh, Chord(KeyEvent.KEYCODE_R)).second)
        assertEquals(Refusal.Types, s.rebind(Shortcut.Refresh, Chord(KeyEvent.KEYCODE_R, shift = true)).second)
        assertEquals(Refusal.Types, s.rebind(Shortcut.Refresh, Chord(KeyEvent.KEYCODE_ENTER)).second)
        assertNull(s.rebind(Shortcut.Refresh, Chord(KeyEvent.KEYCODE_F6)).second)
        assertTrue(isModifier(KeyEvent.KEYCODE_CTRL_LEFT))
        assertFalse(isModifier(KeyEvent.KEYCODE_A))
    }

    @Test
    fun theLockComesBackAfterFiveMinutesAway() {
        var now = 1_000L
        val t = LockTimer({ now })
        assertFalse("never away", t.back(on = true))
        t.away()
        now += LOCK_AFTER_MS - 1
        assertFalse("just under five minutes", t.back(on = true))
        t.away()
        now += LOCK_AFTER_MS
        assertTrue(t.back(on = true))
        t.away()
        now += 10 * LOCK_AFTER_MS
        assertFalse("the lock is off", t.back(on = false))
        assertFalse("one return per absence", t.back(on = true))
    }
}
