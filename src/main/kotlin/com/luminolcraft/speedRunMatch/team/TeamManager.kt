package com.luminolcraft.speedRunMatch.team

import com.luminolcraft.speedRunMatch.config.Settings
import java.util.UUID

class TeamManager(private val settings: Settings) {

    fun counts(playerCount: Int, partyCount: Int): TeamBalancer.Counts =
        TeamBalancer.counts(playerCount, partyCount, settings.teams.size)

    fun assign(players: List<UUID>, parties: List<TeamBalancer.PartySnapshot>): TeamBalancer.Result =
        TeamBalancer.assign(players, parties, settings.teams.size)

    /** 队伍顺序来自 config.yml teams 键顺序。 */
    fun teamId(index: Int): String? = settings.teams.getOrNull(index)?.id
}
