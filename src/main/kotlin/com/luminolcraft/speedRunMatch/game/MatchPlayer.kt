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
    var lastTimeMs: Long? = null,
    /** 断线重连恢复传送中：跳过“进入末地给满安全时间”逻辑。 */
    var restoring: Boolean = false
) {
    /** 比赛相关字段归位（状态由调用方决定）。 */
    fun reset() {
        state = PlayerState.IDLE
        teamId = null
        enteredEnd = false
        endSafeUntil = 0L
        failed = false
        lastLocation = null
        restoring = false
    }
}
