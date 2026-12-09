package com.luminolcraft.speedRunMatch.game

import com.luminolcraft.speedRunMatch.Main
import com.luminolcraft.speedRunMatch.config.Lang
import com.luminolcraft.speedRunMatch.config.Settings
import com.luminolcraft.speedRunMatch.rtp.RtpEngine
import com.luminolcraft.speedRunMatch.schedule.Scheduler
import com.luminolcraft.speedRunMatch.team.PartyManager
import com.luminolcraft.speedRunMatch.team.TeamBalancer
import com.luminolcraft.speedRunMatch.team.TeamManager
import com.luminolcraft.speedRunMatch.world.WorldManager
import io.papermc.paper.threadedregions.scheduler.ScheduledTask
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder
import org.bukkit.Bukkit
import org.bukkit.entity.Player

class MatchManager(
    private val plugin: Main,
    private val settings: Settings,
    private val lang: Lang,
    private val scheduler: Scheduler,
    private val playerManager: PlayerManager,
    private val teamManager: TeamManager,
    private val partyManager: PartyManager,
    private val rtpEngine: RtpEngine,
    private val worldManager: WorldManager
) {

    @Volatile
    var phase: MatchPhase = MatchPhase.PREPARING
        private set

    @Volatile
    var matchStartMs: Long = 0L
        private set

    private val countdown = Countdown(
        settings.minPlayers,
        settings.maxPlayers,
        settings.countdown.minReachedSeconds,
        settings.countdown.maxReachedSeconds
    )
    private var countdownTask: ScheduledTask? = null
    private var worldWaitNotified = false

    fun onWorldsPrepared(ready: Boolean) {
        phase = if (ready) MatchPhase.IDLE else MatchPhase.PREPARING
        worldWaitNotified = false
        if (ready) {
            onQueueChanged()
        }
    }

    fun onQueueChanged() {
        if (phase == MatchPhase.STARTING || phase == MatchPhase.GAMING || phase == MatchPhase.ENDING || phase == MatchPhase.PREPARING) return

        val waiting = playerManager.waitingCount()
        val wasRunning = countdown.running
        countdown.onWaitingChanged(waiting)
        partyManager.onWaitingChanged(waiting)

        phase = if (waiting <= 0) MatchPhase.IDLE else MatchPhase.WAITING
        if (wasRunning && !countdown.running) {
            playerManager.waitingPlayers().forEach { lang.send(it, "countdown.cancelled") }
        }
        if (countdown.running) startTimer() else stopTimer()
    }

    private fun startTimer() {
        if (countdownTask != null) return
        countdownTask = scheduler.globalTimer(20L, 20L) { tickCountdown() }
    }

    private fun stopTimer() {
        countdownTask?.cancel()
        countdownTask = null
    }

    private fun tickCountdown() {
        if (!countdown.running) {
            stopTimer()
            return
        }
        val waiting = playerManager.waitingPlayers()
        val reachedZero = countdown.tick()
        if (!countdown.running) {
            stopTimer()
            return
        }

        if (reachedZero) {
            if (!worldManager.isReady || phase == MatchPhase.PREPARING) {
                if (!worldWaitNotified) {
                    worldWaitNotified = true
                    waiting.forEach { lang.send(it, "lobby.world-preparing") }
                }
                return
            }
            if (waiting.size < settings.minPlayers) {
                onQueueChanged()
                return
            }
            startMatch(waiting)
            return
        }

        worldWaitNotified = false
        val seconds = countdown.remainingSeconds
        waiting.forEach {
            it.sendActionBar(lang.component("countdown.seconds", Placeholder.unparsed("seconds", seconds.toString())))
        }
    }

    private fun startMatch(players: List<Player>) {
        val world = worldManager.overworld ?: return
        phase = MatchPhase.STARTING
        countdown.stop()
        stopTimer()
        worldWaitNotified = false

        val uuids = players.map { it.uniqueId }
        applyTeams(players, teamManager.assign(uuids, partyManager.snapshots()))

        partyManager.clearAll()

        rtpEngine.compute(world, players) { locations ->
            scheduler.global {
                rtpEngine.teleport(players, locations) { succeeded ->
                    val successIds = succeeded.map { it.uniqueId }.toSet()
                    players.filter { it.uniqueId !in successIds }.forEach { player ->
                        playerManager.removeFromMatch(player)
                        lang.send(player, "rtp.teleport-failed")
                    }

                    if (succeeded.isEmpty()) {
                        phase = MatchPhase.IDLE
                        return@teleport
                    }

                    succeeded.forEach { player ->
                        playerManager.of(player).apply {
                            state = PlayerState.GAMING
                            failed = false
                            enteredEnd = false
                            endSafeUntil = 0L
                        }
                    }
                    matchStartMs = System.currentTimeMillis()
                    phase = MatchPhase.GAMING
                    succeeded.forEach { lang.send(it, "game.start") }
                }
            }
        }
    }

    private fun applyTeams(players: List<Player>, result: TeamBalancer.Result) {
        if (result.splitPartyIds.isNotEmpty()) {
            val splitMembers = partyManager.dissolve(result.splitPartyIds)
            splitMembers.forEach { uuid -> Bukkit.getPlayer(uuid)?.let { lang.send(it, "team.split-at-start") } }
            val reassigned = teamManager.assign(players.map { it.uniqueId }, partyManager.snapshots())
            assignTeamIds(players, reassigned)
            return
        }
        assignTeamIds(players, result)
    }

    private fun assignTeamIds(players: List<Player>, result: TeamBalancer.Result) {
        val byUuid = players.associateBy { it.uniqueId }
        result.teams.forEachIndexed { index, members ->
            val teamId = teamManager.teamId(index) ?: return@forEachIndexed
            members.forEach { uuid ->
                byUuid[uuid]?.let { playerManager.of(it).teamId = teamId }
            }
        }
    }

}
