package com.luminolcraft.speedRunMatch.game

import java.util.*

/** 结算分配：胜利队（未离场者）记胜，其余一律记负。 */
object MatchSettlement {

    data class Result(val uuid: UUID, val name: String, val win: Boolean)

    fun assign(participants: List<MatchParticipant>, winnerTeamId: String?): List<Result> =
        participants.map { participant ->
            val win = !participant.left && winnerTeamId != null && participant.teamId == winnerTeamId
            Result(participant.uuid, participant.name, win)
        }

    /**
     * 全员失败判定：没有参赛者仍在比赛中（未失败且在线 GAMING）。
     * 只剩断线/已转观战的参赛者时同样判定全员失败，避免挂局；断线玩家此时随全员记负。
     * states 只包含在线玩家的状态。
     */
    fun shouldEndAllFailed(participants: List<MatchParticipant>, states: Map<UUID, PlayerState>): Boolean {
        if (participants.isEmpty()) return false
        return participants.none { !it.failed && states[it.uuid] == PlayerState.GAMING }
    }
}
