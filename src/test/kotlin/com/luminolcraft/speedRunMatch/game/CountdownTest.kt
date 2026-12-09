package com.luminolcraft.speedRunMatch.game

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CountdownTest {

    private fun countdown() = Countdown(minPlayers = 4, maxPlayers = 16, minSeconds = 30, maxSeconds = 15)

    @Test
    fun `reaching minimum starts at 30 seconds`() {
        val countdown = countdown()
        countdown.onWaitingChanged(4)
        assertTrue(countdown.running)
        assertEquals(30, countdown.remainingSeconds)
    }

    @Test
    fun `reaching maximum shortens to 15 seconds`() {
        val countdown = countdown()
        countdown.onWaitingChanged(4)
        countdown.onWaitingChanged(16)
        assertEquals(15, countdown.remainingSeconds)
    }

    @Test
    fun `arriving maximum below 15 seconds keeps remaining`() {
        val countdown = countdown()
        countdown.onWaitingChanged(4)
        countdown.onWaitingChanged(16)
        repeat(3) { countdown.tick() }
        assertEquals(12, countdown.remainingSeconds)

        countdown.onWaitingChanged(15)
        countdown.onWaitingChanged(16)
        assertEquals(12, countdown.remainingSeconds)
    }

    @Test
    fun `dropping below minimum cancels`() {
        val countdown = countdown()
        countdown.onWaitingChanged(4)
        countdown.onWaitingChanged(3)
        assertFalse(countdown.running)
        assertEquals(0, countdown.remainingSeconds)
    }

    @Test
    fun `reaching minimum again restarts at 30 seconds`() {
        val countdown = countdown()
        countdown.onWaitingChanged(4)
        countdown.onWaitingChanged(3)
        countdown.onWaitingChanged(4)
        assertTrue(countdown.running)
        assertEquals(30, countdown.remainingSeconds)
    }

    @Test
    fun `tick reaches zero and stays there while not started`() {
        val countdown = countdown()
        countdown.onWaitingChanged(4)
        countdown.onWaitingChanged(16)
        while (countdown.remainingSeconds > 0) {
            countdown.tick()
        }
        assertTrue(countdown.tick())
        assertTrue(countdown.tick())
        assertEquals(0, countdown.remainingSeconds)
    }

    @Test
    fun `stopped countdown does not tick`() {
        val countdown = countdown()
        assertFalse(countdown.tick())
    }
}
