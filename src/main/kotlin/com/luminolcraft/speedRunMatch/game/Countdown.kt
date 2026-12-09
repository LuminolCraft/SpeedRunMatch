package com.luminolcraft.speedRunMatch.game

/**
 * 纯倒计时状态机：人数变化驱动起始/缩短/取消，tick 由外部每秒调用。
 */
class Countdown(
    private val minPlayers: Int,
    private val maxPlayers: Int,
    private val minSeconds: Int,
    private val maxSeconds: Int
) {

    var remainingSeconds: Int = 0
        private set

    var running: Boolean = false
        private set

    /**
     * 人数变化：
     * - 低于最少人数：取消并归零
     * - 未在倒计时且达到最少人数：从 minSeconds 重新开始
     * - 已达到最多人数且剩余时间大于 maxSeconds：缩短为 maxSeconds
     */
    fun onWaitingChanged(waiting: Int) {
        if (waiting < minPlayers) {
            running = false
            remainingSeconds = 0
            return
        }
        if (!running) {
            running = true
            remainingSeconds = minSeconds
            return
        }
        if (waiting >= maxPlayers && remainingSeconds > maxSeconds) {
            remainingSeconds = maxSeconds
        }
    }

    /** 返回 true 表示已到 0（世界未就绪时保持 0 并持续返回 true）。 */
    fun tick(): Boolean {
        if (!running) return false
        if (remainingSeconds <= 0) return true
        return --remainingSeconds <= 0
    }

    fun stop() {
        running = false
        remainingSeconds = 0
    }
}
