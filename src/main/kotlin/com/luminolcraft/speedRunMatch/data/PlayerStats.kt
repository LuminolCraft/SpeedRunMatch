package com.luminolcraft.speedRunMatch.data

import java.util.UUID

data class PlayerStats(
    val uuid: UUID,
    val name: String,
    val wins: Int = 0,
    val losses: Int = 0,
    val bestTimeMs: Long? = null,
    val lastTimeMs: Long? = null
)
