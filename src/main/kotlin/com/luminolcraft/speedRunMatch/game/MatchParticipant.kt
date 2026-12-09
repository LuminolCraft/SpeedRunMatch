package com.luminolcraft.speedRunMatch.game

import java.util.UUID

/** 开局瞬间的参赛者快照，断线/离场玩家结算时仍以此为准。 */
class MatchParticipant(
    val uuid: UUID,
    val name: String,
    val teamId: String?,
    var failed: Boolean = false,
    var left: Boolean = false
)
