package com.luminolcraft.speedRunMatch.team

import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TeamBalancerTest {

    private fun players(count: Int): List<UUID> = List(count) { UUID.randomUUID() }

    private fun party(members: List<UUID>, createdAt: Long = 0L): TeamBalancer.PartySnapshot =
        TeamBalancer.PartySnapshot(UUID.randomUUID(), members, createdAt)

    @Test
    fun `no parties 16 players`() {
        val result = TeamBalancer.assign(players(16), emptyList(), 8)
        assertEquals(listOf(4, 4, 4, 4), result.teams.map { it.size })
        assertTrue(result.splitPartyIds.isEmpty())
    }

    @Test
    fun `no parties 15 players`() {
        val result = TeamBalancer.assign(players(15), emptyList(), 8)
        assertEquals(listOf(4, 4, 4, 3), result.teams.map { it.size })
    }

    @Test
    fun `no parties 11 players`() {
        val result = TeamBalancer.assign(players(11), emptyList(), 8)
        assertEquals(listOf(3, 3, 3, 2), result.teams.map { it.size })
    }

    @Test
    fun `no parties 4 players`() {
        val result = TeamBalancer.assign(players(4), emptyList(), 8)
        assertEquals(listOf(1, 1, 1, 1), result.teams.map { it.size })
    }

    @Test
    fun `eight two player parties each get their own team`() {
        val all = players(16)
        val parties = all.chunked(2).mapIndexed { index, members -> party(members, index.toLong()) }

        val result = TeamBalancer.assign(all, parties, 8)

        assertEquals(8, result.teams.size)
        assertTrue(result.teams.all { it.size == 2 })
        assertTrue(result.splitPartyIds.isEmpty())
    }

    @Test
    fun `ten configured teams still limited by party count`() {
        val all = players(16)
        val parties = all.chunked(2).mapIndexed { index, members -> party(members, index.toLong()) }

        val result = TeamBalancer.assign(all, parties, 10)

        assertEquals(8, result.teams.size)
        assertTrue(result.teams.all { it.size == 2 })
    }

    @Test
    fun `excess parties merge into least loaded team`() {
        val all = players(14)
        val parties = List(5) { index -> party(all.subList(index * 2, index * 2 + 2), index.toLong()) }
        val singles = all.drop(10)

        val result = TeamBalancer.assign(all, parties, 4)

        assertTrue(result.splitPartyIds.isEmpty())
        assertEquals(4, result.teams.size)
        assertEquals(14, result.teams.sumOf { it.size })
        // 4 个 2 人队各占一队，第 5 个 2 人队合并进人数最少的队，单人补位
        assertEquals(listOf(4, 4, 3, 3), result.teams.map { it.size }.sortedDescending())
        val partyTeams = parties.map { p ->
            result.teams.indexOfFirst { team -> team.containsAll(p.members) }
        }
        assertTrue(partyTeams.all { it >= 0 })
        assertTrue(partyTeams.distinct().size < parties.size) // 至少两个 party 共用一队
        assertTrue(singles.all { player -> result.teams.any { it.contains(player) } })
    }

    @Test
    fun `singles fill empty teams first then backfill`() {
        val all = players(6)
        val result = TeamBalancer.assign(all, emptyList(), 8)

        assertEquals(4, result.teams.size)
        assertEquals(listOf(2, 2, 1, 1), result.teams.map { it.size })
    }

    @Test
    fun `fragmentation brute splits parties and still assigns everyone`() {
        val all = players(16)
        val parties = listOf(
            party(all.subList(0, 3), 0),
            party(all.subList(3, 6), 1),
            party(all.subList(6, 9), 2),
            party(all.subList(9, 12), 3),
            party(all.subList(12, 15), 4)
        )

        val result = TeamBalancer.assign(all, parties, 4)

        assertEquals(16, result.teams.sumOf { it.size })
        assertEquals(parties.map { it.id }.toSet(), result.splitPartyIds)
        assertEquals(listOf(4, 4, 4, 4), result.teams.map { it.size }.sortedDescending())
    }

    @Test
    fun `oversized party is split`() {
        val all = players(8)
        val big = party(all.subList(0, 5), 0)

        val result = TeamBalancer.assign(all, listOf(big), 8)

        assertTrue(result.splitPartyIds.contains(big.id))
        assertEquals(8, result.teams.sumOf { it.size })
        assertTrue(result.teams.all { it.size <= 2 })
    }

    @Test
    fun `max team size never exceeds ceil n over 4`() {
        val all = players(5)
        val result = TeamBalancer.assign(all, emptyList(), 8)
        assertTrue(result.teams.all { it.size <= 2 })
        assertEquals(5, result.teams.sumOf { it.size })
    }
}
