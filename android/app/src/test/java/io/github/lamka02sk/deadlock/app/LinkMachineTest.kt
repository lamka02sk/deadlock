package io.github.lamka02sk.deadlock.app

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LinkMachineTest {
    @Test
    fun bandThenOfflineAfterTenSeconds() = runTest {
        val m = LinkMachine(backgroundScope)
        m.up()
        m.dropped()
        assertEquals(Link.Reconnecting, m.link)
        advanceTimeBy(9_999)
        assertEquals(Link.Reconnecting, m.link)
        advanceTimeBy(2)
        assertEquals(Link.Offline, m.link)
        m.failed() // more failed attempts change nothing
        assertEquals(Link.Offline, m.link)
        m.up()
        assertEquals(Link.Up, m.link)
    }

    @Test
    fun reconnectInTimeKeepsTheScreen() = runTest {
        val m = LinkMachine(backgroundScope)
        m.up()
        m.dropped()
        advanceTimeBy(5_000)
        m.failed() // one retry failed: still the band
        assertEquals(Link.Reconnecting, m.link)
        m.up()
        advanceTimeBy(20_000)
        assertEquals(Link.Up, m.link)
    }

    @Test
    fun firstConnectShowsOfflineOnlyAfterAFailure() = runTest {
        val m = LinkMachine(backgroundScope)
        m.dropped() // the client's initial Disconnected
        advanceTimeBy(60_000)
        assertEquals(Link.Starting, m.link)
        m.failed()
        assertEquals(Link.Offline, m.link)
    }

    @Test
    fun unauthorizedUnpairs() = runTest {
        val m = LinkMachine(backgroundScope)
        m.up()
        m.dropped()
        m.unauthorized()
        advanceTimeBy(20_000)
        runCurrent()
        assertEquals(Link.Unpaired, m.link)
        m.up()
        assertEquals(Link.Unpaired, m.link)
        m.reset()
        assertEquals(Link.Starting, m.link)
    }
}
