package com.luminolcraft.speedRunMatch.game

import org.bukkit.Location
import java.util.UUID

data class MatchPlayer(
    val uuid: UUID,
    var state: PlayerState,
    var teamId: String? = null,
    var enteredEnd: Boolean = false,
    var endSafeUntil: Long = 0L,
    var failed: Boolean = false,
    var lastLocation: Location? = null,
    var lastTimeMs: Long? = null
)
