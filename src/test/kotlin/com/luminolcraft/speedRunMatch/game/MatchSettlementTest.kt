package com.luminolcraft.speedRunMatch.game

import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.test.assertEquals

class MatchSettlementTest {

    private fun participant(teamId: String?, left: Boolean = false, failed: Boolean = false) =
        MatchParticipant(UUID.randomUUID(), "p", teamId, failed, left)

    @Test
    fun `winner team members win others lose`() {
        val winner1 = participant("red")
        val winner2 = participant("red")
        val loser = participant("blue")

        val results = MatchSettlement.assign(listOf(winner1, winner2, loser), "red")

        assertEquals(mapOf(winner1.uuid to true, winner2.uuid to true, loser.uuid to false), results.associate { it.uuid to it.win })
    }

    @Test
    fun `leaver loses even in winner team`() {
        val leaver = participant("red", left = true, failed = true)
        val teammate = participant("red")

        val results = MatchSettlement.assign(listOf(leaver, teammate), "red")

        assertEquals(mapOf(leaver.uuid to false, teammate.uuid to true), results.associate { it.uuid to it.win })
    }

    @Test
    fun `no winner means all lose`() {
        val a = participant("red")
        val b = participant("blue")

        val results = MatchSettlement.assign(listOf(a, b), null)

        assertEquals(mapOf(a.uuid to false, b.uuid to false), results.associate { it.uuid to it.win })
    }

    @Test
    fun `failed teammate in winner team still wins`() {
        val deadWinner = participant("red", failed = true)

        val results = MatchSettlement.assign(listOf(deadWinner), "red")

        assertEquals(true, results.single().win)
    }

    @Test
    fun `names are preserved`() {
        val p = MatchParticipant(UUID.randomUUID(), "Steve", "red")

        val result = MatchSettlement.assign(listOf(p), "red").single()

        assertEquals("Steve", result.name)
    }

    @Test
    fun `online unfailed gaming player blocks all-failed`() {
        val playing = participant("red")
        val dead = participant("red", failed = true)
        val offline = participant("blue")

        val states = mapOf(playing.uuid to PlayerState.GAMING, dead.uuid to PlayerState.WATCHING)

        assertEquals(false, MatchSettlement.shouldEndAllFailed(listOf(playing, dead, offline), states))
    }

    @Test
    fun `only failed and offline participants trigger all-failed`() {
        val dead = participant("red", failed = true)
        val offline = participant("blue")

        val states = mapOf(dead.uuid to PlayerState.WATCHING)

        assertEquals(true, MatchSettlement.shouldEndAllFailed(listOf(dead, offline), states))
    }

    @Test
    fun `spectating unfailed participant does not block all-failed`() {
        val spectatorRejoin = participant("red")
        val dead = participant("blue", failed = true)

        val states = mapOf(spectatorRejoin.uuid to PlayerState.WATCHING, dead.uuid to PlayerState.WATCHING)

        assertEquals(true, MatchSettlement.shouldEndAllFailed(listOf(spectatorRejoin, dead), states))
    }

    @Test
    fun `all participants offline triggers all-failed`() {
        val a = participant("red")
        val b = participant("blue")

        assertEquals(true, MatchSettlement.shouldEndAllFailed(listOf(a, b), emptyMap()))
    }

    @Test
    fun `empty participants never trigger all-failed`() {
        assertEquals(false, MatchSettlement.shouldEndAllFailed(emptyList(), emptyMap()))
    }
}
