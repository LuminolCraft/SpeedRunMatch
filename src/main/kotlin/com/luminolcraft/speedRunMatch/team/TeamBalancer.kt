package com.luminolcraft.speedRunMatch.team

import java.util.*
import kotlin.math.ceil

/**
 * 纯分队算法：组队优先单独成队，碎片化时暴力拆散为单人。
 */
object TeamBalancer {

    data class PartySnapshot(val id: UUID, val members: List<UUID>, val createdAt: Long)

    data class Counts(val teamCount: Int, val maxTeamSize: Int)

    data class Result(
        val teams: List<List<UUID>>,
        val splitPartyIds: Set<UUID>
    )

    fun counts(playerCount: Int, partyCount: Int, configuredTeamCount: Int): Counts {
        val teamCount = minOf(configuredTeamCount, maxOf(4, partyCount)).coerceAtLeast(1)
        val byTeam = ceil(playerCount.toDouble() / teamCount).toInt()
        val hardCap = ceil(playerCount.toDouble() / 4).toInt().coerceAtLeast(1)
        return Counts(teamCount, minOf(byTeam, hardCap))
    }

    fun assign(players: List<UUID>, parties: List<PartySnapshot>, configuredTeamCount: Int): Result {
        if (players.isEmpty()) return Result(emptyList(), emptySet())

        val playerSet = players.toSet()
        var activeParties = parties
            .map { PartySnapshot(it.id, it.members.filter { member -> member in playerSet }, it.createdAt) }
            .filter { it.members.size >= 2 }

        val splitPartyIds = mutableSetOf<UUID>()
        while (true) {
            val counts = counts(players.size, activeParties.size, configuredTeamCount)
            val oversized = activeParties.filter { it.members.size > counts.maxTeamSize }
            if (oversized.isEmpty()) break
            splitPartyIds += oversized.map { it.id }
            activeParties = activeParties.filter { it !in oversized }
        }

        val counts = counts(players.size, activeParties.size, configuredTeamCount)
        val sortedParties = activeParties.sortedWith(
            compareByDescending<PartySnapshot> { it.members.size }.thenBy { it.createdAt }
        )
        place(players, sortedParties, counts)?.let { return Result(it, splitPartyIds) }

        // 碎片化：清空全部组队关系，全部当单人重新分配
        splitPartyIds += activeParties.map { it.id }
        val singlesCounts = counts(players.size, 0, configuredTeamCount)
        val singles = place(players, emptyList(), singlesCounts)
            ?: error("单人分队失败: ${players.size} 人 / ${singlesCounts.teamCount} 队")
        return Result(singles, splitPartyIds)
    }

    private fun place(
        players: List<UUID>,
        parties: List<PartySnapshot>,
        counts: Counts
    ): List<List<UUID>>? {
        val teams = MutableList(counts.teamCount) { mutableListOf<UUID>() }
        val partyMembers = parties.flatMap { it.members }.toSet()

        //唉 审查依旧被这个傻逼引用卡住了
        for (party in parties) {
            val target = pickTeam(teams, party.members.size, counts.maxTeamSize) ?: return null
            target.addAll(party.members)
        }
        for (player in players) {
            if (player in partyMembers) continue
            val target = pickTeam(teams, 1, counts.maxTeamSize) ?: return null
            target.add(player)
        }
        return teams
    }

    private fun pickTeam(teams: List<MutableList<UUID>>, size: Int, maxTeamSize: Int): MutableList<UUID>? {
        teams.firstOrNull { it.isEmpty() }?.let { return it }
        return teams
            .filter { it.size + size <= maxTeamSize }
            .minWithOrNull(compareBy({ it.size }, { teams.indexOf(it) }))
    }
}
