package app.toque.core

import app.toque.core.machine.DelayedStart
import app.toque.core.machine.DelayedStart.Result
import app.toque.core.machine.LinkState
import app.toque.core.machine.Programs
import app.toque.core.machine.Snapshot
import app.toque.core.protocol.Direction
import org.junit.Assert.*
import org.junit.Test

class DelayedStartTest {
    private val ready = Snapshot(link = LinkState.READY, transportUp = true, hasSample = true, sampleAgeMs = 50)
    private val steam = Programs.steam()

    @Test fun halfAnHourThenOneStartOnly() {
        val delay = DelayedStart(steam, 30, 0)
        for (i in 1 until 1800) assertEquals(Result.WAIT, delay.observe(ready, i * 1000L))
        assertEquals(Result.WAIT, delay.observe(ready, 1_799_999))
        assertEquals(Result.START, delay.observe(ready, 1_800_000))
        assertEquals(Result.CANCEL, delay.observe(ready, 1_800_100))
    }

    @Test fun unsafeOrStaleSampleCancelsEvenIfTheNextOneIsGood() {
        for (bad in listOf(ready.copy(lidOpen = true), ready.copy(bowlRemoved = true), ready.copy(standby = true),
            ready.copy(heaterOn = true), ready.copy(motorOn = true), ready.copy(turboActive = true),
            ready.copy(jobState = "PAUSED"), ready.copy(jobState = "RUNNING"), ready.copy(boardErrorCode = 1),
            ready.copy(hasSample = false), ready.copy(sampleAgeMs = 801), ready.copy(faultCode = "error"),
            ready.copy(link = LinkState.LOST), ready.copy(transportUp = false))) {
            val delay = DelayedStart(steam, 5, 0)
            for (i in 1..299) assertEquals(Result.WAIT, delay.observe(ready, i * 1000L))
            assertEquals(Result.CANCEL, delay.observe(bad, 299_999))
            assertEquals(Result.CANCEL, delay.observe(ready, 300_000))
        }
    }

    @Test fun missingUpdatesOrLateDispatchCannotStartHeating() {
        assertEquals(Result.CANCEL, DelayedStart(steam, 5, 0).observe(ready, 300_000))
        val delay = DelayedStart(steam, 5, 0)
        for (i in 1..599) assertEquals(Result.WAIT, delay.observe(ready, i * 500L))
        assertEquals(Result.CANCEL, delay.observe(ready, 301_501))
    }

    @Test fun largerStepsAreReversibleAndNineHoursOnlyStartsOnce() {
        var m = 5
        assertEquals(5, DelayedStart.adjust(m, -1))
        while (m < 540) {
            val next = DelayedStart.adjust(m, 1)
            assertEquals(m + when { m < 60 -> 5; m < 120 -> 15; else -> 30 }, next)
            assertEquals(m, DelayedStart.adjust(next, -1))
            m = next
        }
        assertEquals(540, DelayedStart.adjust(m, 1))
        val delay = DelayedStart(steam, 540, 0)
        for (i in 1 until 32400) assertEquals(Result.WAIT, delay.observe(ready, i * 1000L))
        assertEquals(Result.START, delay.observe(ready, 32_400_000))
        assertEquals(Result.CANCEL, delay.observe(ready, 32_401_000))
    }

    @Test fun onlyStillBladeHeatingAndSteamMayBeScheduled() {
        assertTrue(DelayedStart.eligible(steam))
        assertTrue(DelayedStart.eligible(Programs.manual(0, 17, Direction.CLOCKWISE, 600_000)))
        assertFalse(DelayedStart.eligible(Programs.manual(1, 17, Direction.CLOCKWISE, 600_000)))
        assertFalse(DelayedStart.eligible(Programs.knead(45_000)))
        assertFalse(DelayedStart.eligible(Programs.withSteamPreheat(steam)))
        assertFalse(DelayedStart.eligible(steam.copy(cyclic = true)))
        for (minutes in listOf(0, 1, 61, 541)) assertThrows(IllegalArgumentException::class.java) {
            DelayedStart(steam, minutes, 0)
        }
    }
}
