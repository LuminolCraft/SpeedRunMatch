package com.luminolcraft.speedRunMatch.game

import com.luminolcraft.speedRunMatch.Main
import com.luminolcraft.speedRunMatch.config.DisconnectBehavior
import com.luminolcraft.speedRunMatch.config.Lang
import com.luminolcraft.speedRunMatch.config.Settings
import com.luminolcraft.speedRunMatch.data.StatsRepository
import com.luminolcraft.speedRunMatch.rtp.RtpEngine
import com.luminolcraft.speedRunMatch.schedule.Scheduler
import com.luminolcraft.speedRunMatch.supply.SupplyManager
import com.luminolcraft.speedRunMatch.team.PartyManager
import com.luminolcraft.speedRunMatch.team.TeamBalancer
import com.luminolcraft.speedRunMatch.team.TeamManager
import com.luminolcraft.speedRunMatch.world.WorldManager
import io.papermc.paper.threadedregions.scheduler.ScheduledTask
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.Sound
import org.bukkit.World
import org.bukkit.entity.Player
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/** 玩家死亡的处理结论，由 PlayerListener 转成事件标志。 */
enum class DeathOutcome { SAFE_KEEP, MATCH_CONTINUE, ELIMINATE, VANILLA }

class MatchManager(
    private val plugin: Main,
    private val settings: Settings,
    private val lang: Lang,
    private val scheduler: Scheduler,
    private val playerManager: PlayerManager,
    private val teamManager: TeamManager,
    private val partyManager: PartyManager,
    private val rtpEngine: RtpEngine,
    private val worldManager: WorldManager,
    private val statsRepository: StatsRepository,
    private val supplyManager: SupplyManager
) {

    @Volatile
    var phase: MatchPhase = MatchPhase.PREPARING
        private set

    @Volatile
    var matchStartMs: Long = 0L
        private set

    private var countdown = Countdown(
        settings.minPlayers,
        settings.maxPlayers,
        settings.countdown.minReachedSeconds,
        settings.countdown.maxReachedSeconds
    )
    private var countdownTask: ScheduledTask? = null
    private var worldWaitNotified = false

    /** 本局参赛者快照；结算以它为准，断线/离场玩家不移除。 */
    private val participants = CopyOnWriteArrayList<MatchParticipant>()
    private val ending = AtomicBoolean(false)

    /** 待处理复活：轮询任务与 PlayerRespawnEvent 快速路径共用，保存任务便于禁用时取消。 */
    private val pendingRespawns = ConcurrentHashMap<UUID, ScheduledTask>()
    private val finishing = AtomicBoolean(false)
    private var startupWatchdog: ScheduledTask? = null

    /** RTP 总超时 + 120 秒，覆盖计算与传送两侧卡死。 */
    private val startupWatchdogTicks: Long
        get() = settings.rtp.timeoutMillis / 50 + 2400L

    /** /sr reload：按新配置重建倒计时并重新评估队列。 */
    fun reloadSettings() {
        countdown = Countdown(
            settings.minPlayers,
            settings.maxPlayers,
            settings.countdown.minReachedSeconds,
            settings.countdown.maxReachedSeconds
        )
        stopTimer()
        onQueueChanged()
    }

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
            it.sendActionBar(lang.component("countdown.actionbar", Placeholder.unparsed("countdown", seconds.toString())))
        }
        if (seconds in 1..5) {
            // global 线程不直接操作玩家：hop 到各玩家 entity 线程播音效
            waiting.forEach { player ->
                scheduler.entity(player) {
                    player.playSound(player.location, Sound.BLOCK_DISPENSER_LAUNCH, 1.0f, 1.0f)
                }
            }
        }
    }

    private fun startMatch(players: List<Player>) {
        val world = worldManager.overworld ?: return
        phase = MatchPhase.STARTING
        countdown.stop()
        stopTimer()
        worldWaitNotified = false
        finishing.set(false)

        val uuids = players.map { it.uniqueId }
        applyTeams(players, teamManager.assign(uuids, partyManager.snapshots()))

        partyManager.clearAll()

        val succeeded = CopyOnWriteArrayList<Player>()
        startupWatchdog = scheduler.globalLater(startupWatchdogTicks) {
            if (phase != MatchPhase.STARTING) return@globalLater
            plugin.logger.severe("开局超时（RTP/传送未完成），按已成功传送的玩家收尾")
            finishTeleport(players, succeeded.toList())
        }

        rtpEngine.compute(world, players) { locations ->
            scheduler.global {
                // 看门狗可能已先行中止
                if (phase != MatchPhase.STARTING) return@global
                rtpEngine.teleport(
                    players,
                    locations,
                    { player ->
                        if (phase == MatchPhase.STARTING) {
                            succeeded.add(player)
                        } else if (playerManager.of(player).state == PlayerState.IDLE) {
                            // 看门狗已收尾：迟到的成功传送送回大厅，避免被留在赛场
                            playerManager.teleportToLobby(player)
                        }
                    },
                    { teleported -> finishTeleport(players, teleported) }
                )
            }
        }
    }

    /** 开局收尾：幂等；迟到/重复回调一律忽略。 */
    private fun finishTeleport(players: List<Player>, succeeded: List<Player>) {
        if (phase != MatchPhase.STARTING || !finishing.compareAndSet(false, true)) return
        startupWatchdog?.cancel()
        startupWatchdog = null

        val successIds = succeeded.map { it.uniqueId }.toSet()
        players.filter { it.uniqueId !in successIds }.forEach { player ->
            // 开局期间主动退出的玩家（已非 WAITING）不算传送失败
            if (playerManager.of(player).state == PlayerState.WAITING) {
                playerManager.removeFromMatch(player)
                lang.send(player, "rtp.teleport-failed")
            }
        }

        val active = succeeded.filter { playerManager.of(it).state == PlayerState.WAITING }
        if (active.size < settings.minPlayers) {
            active.forEach { player ->
                playerManager.removeFromMatch(player)
                lang.send(player, "game.start-aborted")
            }
            phase = MatchPhase.IDLE
            partyManager.clearAll()
            onQueueChanged()
            return
        }

        active.forEach { player ->
            playerManager.of(player).apply {
                state = PlayerState.GAMING
                failed = false
                enteredEnd = false
                endSafeUntil = 0L
            }
        }
        registerParticipants(active)
        matchStartMs = System.currentTimeMillis()
        phase = MatchPhase.GAMING
        supplyManager.start()
        active.forEach { lang.send(it, "game.start") }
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

    private fun registerParticipants(players: List<Player>) {
        participants.clear()
        players.forEach {
            participants.add(MatchParticipant(it.uniqueId, it.name, playerManager.of(it).teamId))
        }
    }

    /** 死亡判定：安全期内保装备并重置计时；安全期外出局转旁观；未进末地原版重生。 */
    fun handleDeath(player: Player): DeathOutcome {
        val matchPlayer = playerManager.of(player)
        // Folia 不保证触发 PlayerRespawnEvent：死者挂实体轮询等复活
        if (matchPlayer.state == PlayerState.GAMING || matchPlayer.state == PlayerState.WATCHING) {
            watchRespawn(player)
        }
        if (phase != MatchPhase.GAMING || matchPlayer.state != PlayerState.GAMING) return DeathOutcome.VANILLA

        val now = System.currentTimeMillis()
        val endKey = worldManager.endWorld?.key() ?: return DeathOutcome.MATCH_CONTINUE
        val inEnd = player.world.key().asString() == endKey.asString()

        if (inEnd) {
            if (now < matchPlayer.endSafeUntil) {
                matchPlayer.endSafeUntil = now + settings.endSafeSeconds * 1000L
                return DeathOutcome.SAFE_KEEP
            }
            matchPlayer.failed = true
            participants.find { it.uuid == player.uniqueId }?.failed = true
            checkAllFailed()
            return DeathOutcome.ELIMINATE
        }
        return DeathOutcome.MATCH_CONTINUE
    }

    /** 快速路径：部分服务端仍会触发 PlayerRespawnEvent；与轮询共用 pending 集合去重。 */
    fun onRespawn(player: Player) {
        val task = pendingRespawns.remove(player.uniqueId) ?: return
        task.cancel()
        scheduler.entityLater(player, 1L) { afterRespawn(player) }
    }

    fun cancelRespawnWatch(uuid: UUID) {
        pendingRespawns.remove(uuid)?.cancel()
    }

    /** 每名死者一个实体固定频率任务；复活后自取消，任务引用保存以便禁用时取消。 */
    private fun watchRespawn(player: Player) {
        if (pendingRespawns.containsKey(player.uniqueId)) return
        val task = scheduler.entityTimer(player, 1L, 10L) { scheduled ->
            if (!player.isDead) {
                scheduled.cancel()
                if (pendingRespawns.remove(player.uniqueId) != null) afterRespawn(player)
            }
        } ?: return
        pendingRespawns[player.uniqueId] = task
    }

    /** 复活后处理（实体线程）：安全期外死亡转旁观；开局结束后的残留重生回大厅。 */
    private fun afterRespawn(player: Player) {
        val matchPlayer = playerManager.of(player)
        if (phase == MatchPhase.GAMING && matchPlayer.failed && matchPlayer.state == PlayerState.GAMING) {
            matchPlayer.state = PlayerState.WATCHING
            player.gameMode = GameMode.SPECTATOR
            val target = randomSurvivor(player.uniqueId)
            if (target != null) {
                player.teleportAsync(target.location)
            } else {
                worldManager.endWorld?.spawnLocation?.let { player.teleportAsync(it) }
            }
            lang.send(player, "game.watching")
            playerManager.clearInventory(player)
            playerManager.refreshItems(player)
        } else if (matchPlayer.state == PlayerState.IDLE && playerManager.inMatchWorld(player.world)) {
            playerManager.clearRespawn(player)
            playerManager.teleportToLobby(player)
            playerManager.refreshItems(player)
        } else {
            playerManager.refreshItems(player)
        }
    }

    /** 断线玩家按 gaming-disconnect 恢复：rejoin 回断线位置（仅恢复剩余安全时间），spectate 转观战。 */
    fun onRejoin(player: Player) {
        val matchPlayer = playerManager.of(player)
        when (settings.disconnectBehavior) {
            DisconnectBehavior.REJOIN -> {
                val target = matchPlayer.lastLocation
                    ?.takeIf { playerManager.inMatchWorld(it.world ?: return@takeIf false) }
                    ?: worldManager.overworld?.spawnLocation
                if (target == null) {
                    lang.send(player, "game.reconnect-location-unavailable")
                    return
                }
                // 恢复标记：跨世界传送不触发“进入末地给满安全时间”
                matchPlayer.restoring = true
                scheduler.entity(player) {
                    player.teleportAsync(target).whenComplete { _, _ ->
                        scheduler.entity(player) {
                            playerManager.of(player).restoring = false
                            lang.send(player, "game.reconnect-restored")
                        }
                    }
                }
            }

            DisconnectBehavior.SPECTATE -> {
                matchPlayer.state = PlayerState.WATCHING
                scheduler.entity(player) {
                    player.gameMode = GameMode.SPECTATOR
                    val target = randomSurvivor(player.uniqueId)
                    if (target != null) {
                        player.teleportAsync(target.location)
                    } else {
                        worldManager.endWorld?.spawnLocation?.let { player.teleportAsync(it) }
                    }
                    lang.send(player, "game.watching")
                }
                playerManager.clearInventory(player)
                playerManager.refreshItems(player)
            }
        }
    }

    /** /sr leave 在 GAMING 时：标记失败并按失败结算（先标记后检查，避免 endMatch 重复处理本人）。 */
    fun markGamingLeave(uuid: UUID) {
        participants.find { it.uuid == uuid }?.apply {
            failed = true
            left = true
        }
    }

    /**
     * 全员失败：没有参赛者仍在比赛中（未失败且在线 GAMING）。
     * 只剩断线或已转观战的参赛者时同样结束本局，全员记负。
     */
    fun checkAllFailed() {
        if (phase != MatchPhase.GAMING || participants.isEmpty()) return
        val states = Bukkit.getOnlinePlayers().associate { it.uniqueId to playerManager.of(it).state }
        if (!MatchSettlement.shouldEndAllFailed(participants, states)) return
        broadcastToMatch("game.all-failed")
        endMatch(null, System.currentTimeMillis() - matchStartMs)
    }

    /** 末影龙死亡：击杀者所在队伍获胜；击杀者不是参赛者时无人获胜。 */
    fun onDragonDeath(world: World, killer: org.bukkit.entity.Entity?) {
        val endKey = worldManager.endWorld?.key() ?: return
        if (world.key().asString() != endKey.asString() || phase != MatchPhase.GAMING) return

        val participant = (killer as? Player)?.let { p -> participants.find { it.uuid == p.uniqueId } }
        val winnerTeamId = participant?.teamId
        if (winnerTeamId == null) {
            plugin.logger.warning("末影龙死亡但击杀者不是参赛玩家，本局无人获胜")
        } else {
            broadcastToMatch("game.dragon-win", Placeholder.component("team", teamNameComponent(winnerTeamId)))
        }
        endMatch(winnerTeamId, System.currentTimeMillis() - matchStartMs)
    }

    /** 比赛结束：入库结算、全员回大厅、异步重生成三世界。 */
    private fun endMatch(winnerTeamId: String?, elapsedMs: Long) {
        if (!ending.compareAndSet(false, true)) return
        phase = MatchPhase.ENDING
        countdown.stop()
        stopTimer()

        broadcastToMatch("game.finished")
        if (winnerTeamId != null) {
            broadcastToMatch("game.elapsed", Placeholder.component("time", lang.duration(elapsedMs)))
        }

        for ((val uuid, val name, val win) in MatchSettlement.assign(participants, winnerTeamId)) {
            if (win) {
                playerManager.of(uuid).lastTimeMs = elapsedMs
                statsRepository.recordWin(uuid, name, elapsedMs)
            } else {
                statsRepository.recordLoss(uuid, name)
            }
        }

        val targets = Bukkit.getOnlinePlayers().filter {
            val state = playerManager.of(it).state
            state == PlayerState.GAMING || state == PlayerState.WATCHING
        }
        // 断线参赛者重连后由 onJoin 先执行同套清空重置再发菜单物品
        participants.filter { Bukkit.getPlayer(it.uuid)?.isOnline != true }
            .forEach { playerManager.markPendingClear(it.uuid) }
        targets.forEach { player ->
            playerManager.of(player).reset()
            playerManager.teleportToLobby(player)
            playerManager.resetToLobby(player)
        }
        // 离线参赛者同样重置，重连时走大厅
        participants.forEach { playerManager.of(it.uuid).reset() }
        participants.clear()
        partyManager.clearAll()

        supplyManager.stop()
        worldManager.prepare { ready -> onWorldsPrepared(ready) }
    }

    /** 比赛结束/全员失败类通知只发给 GAMING 与 WATCHING，不打扰大厅玩家。 */
    private fun broadcastToMatch(key: String, vararg placeholders: TagResolver) {
        Bukkit.getOnlinePlayers()
            .filter {
                val state = playerManager.of(it).state
                state == PlayerState.GAMING || state == PlayerState.WATCHING
            }
            .forEach { lang.send(it, key, *placeholders) }
    }

    private fun teamNameComponent(teamId: String): net.kyori.adventure.text.Component =
        settings.teams.firstOrNull { it.id == teamId }
            ?.let { net.kyori.adventure.text.minimessage.MiniMessage.miniMessage().deserialize(it.name) }
            ?: net.kyori.adventure.text.Component.text(teamId)

    /** 插件禁用：停掉所有本插件拥有的定时任务（Folia 只自动取消 global/async）。 */
    fun shutdown() {
        stopTimer()
        countdown.stop()
        startupWatchdog?.cancel()
        startupWatchdog = null
        pendingRespawns.values.forEach { it.cancel() }
        pendingRespawns.clear()
        supplyManager.stop()
    }

    fun randomSurvivor(exclude: UUID? = null): Player? = playerManager.all().asSequence()
        .filter { (val uuid, val state, val failed) -> state == PlayerState.GAMING && !failed && uuid != exclude }
        .mapNotNull { Bukkit.getPlayer(it.uuid)?.takeIf(Player::isOnline) }
        .toList()
        .randomOrNull()
}
