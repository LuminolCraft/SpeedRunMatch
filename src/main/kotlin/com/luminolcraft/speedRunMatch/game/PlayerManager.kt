package com.luminolcraft.speedRunMatch.game

import com.luminolcraft.speedRunMatch.Main
import com.luminolcraft.speedRunMatch.config.Lang
import com.luminolcraft.speedRunMatch.config.Settings
import com.luminolcraft.speedRunMatch.item.LobbyItems
import com.luminolcraft.speedRunMatch.schedule.Scheduler
import com.luminolcraft.speedRunMatch.team.PartyManager
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.entity.Player
import java.util.*
import java.util.concurrent.ConcurrentHashMap

class PlayerManager(
    private val plugin: Main,
    private val settings: Settings,
    private val lang: Lang,
    private val scheduler: Scheduler,
    private val partyManager: PartyManager,
    private val lobbyItems: LobbyItems
) {

    private val players = ConcurrentHashMap<UUID, MatchPlayer>()

    fun of(uuid: UUID): MatchPlayer = players.computeIfAbsent(uuid) { MatchPlayer(it, PlayerState.IDLE) }

    fun of(player: Player): MatchPlayer = of(player.uniqueId)

    fun all(): Collection<MatchPlayer> = players.values

    /** 仅统计在线 WAITING 玩家。 */
    fun waitingCount(): Int =
        players.values.count { (val uuid, val state) -> state == PlayerState.WAITING && Bukkit.getPlayer(uuid)?.isOnline == true }

    fun waitingPlayers(): List<Player> = players.values.asSequence()
        .filter { it.state == PlayerState.WAITING }
        .mapNotNull { Bukkit.getPlayer(it.uuid)?.takeIf(Player::isOnline) }
        .toList()

    fun joinQueue(player: Player) {
        val phase = plugin.matchManager.phase
        if (phase != MatchPhase.IDLE && phase != MatchPhase.WAITING) {
            lang.send(player, "lobby.already-gaming")
            return
        }
        if (!settings.teamsValid) {
            lang.send(player, "lobby.teams-unavailable")
            return
        }
        val matchPlayer = of(player)
        when (matchPlayer.state) {
            PlayerState.WAITING -> {
                lang.send(player, "lobby.already-waiting")
                return
            }

            PlayerState.GAMING, PlayerState.WATCHING -> {
                lang.send(player, "lobby.already-gaming")
                return
            }

            PlayerState.IDLE -> Unit
        }
        if (waitingCount() >= settings.maxPlayers) {
            lang.send(player, "lobby.queue-full")
            return
        }

        matchPlayer.state = PlayerState.WAITING
        matchPlayer.teamId = null
        matchPlayer.failed = false
        matchPlayer.enteredEnd = false
        matchPlayer.endSafeUntil = 0L
        matchPlayer.lastTimeMs = null

        teleportToWaiting(player)
        refreshItems(player)
        lang.send(
            player,
            "lobby.join-waiting",
            Placeholder.unparsed("current", waitingCount().toString()),
            Placeholder.unparsed("max", settings.maxPlayers.toString())
        )
        plugin.matchManager.onQueueChanged()
    }

    fun leaveQueue(player: Player) {
        val matchPlayer = of(player)
        if (matchPlayer.state != PlayerState.WAITING) return

        matchPlayer.state = PlayerState.IDLE
        matchPlayer.teamId = null
        partyManager.leave(player.uniqueId)
        clearRespawn(player)
        teleportToLobby(player)
        refreshItems(player)
        lang.send(player, "lobby.leave-waiting")
        plugin.matchManager.onQueueChanged()
    }

    fun removeFromMatch(player: Player) {
        val matchPlayer = of(player)
        matchPlayer.state = PlayerState.IDLE
        matchPlayer.teamId = null
        matchPlayer.failed = false
        partyManager.leave(player.uniqueId)
        clearRespawn(player)
        teleportToLobby(player)
        refreshItems(player)
        plugin.matchManager.onQueueChanged()
    }

    fun onJoin(player: Player) {
        val matchPlayer = of(player)
        if (matchPlayer.state == PlayerState.WAITING) {
            // 断线即退出队列；兜底把残留 WAITING 重置为 IDLE 并回大厅
            matchPlayer.state = PlayerState.IDLE
            matchPlayer.teamId = null
            partyManager.leave(player.uniqueId)
            teleportToLobby(player)
            plugin.matchManager.onQueueChanged()
        }
        refreshItems(player)
    }

    /**
     * 断线：WAITING/IDLE/WATCHING 一律重置为 IDLE（退出队列/观战）。
     * GAMING 保留状态，由 gaming-disconnect 在重连时决定恢复方式。
     */
    fun onQuit(player: Player) {
        val matchPlayer = of(player)
        when (matchPlayer.state) {
            PlayerState.WAITING -> {
                matchPlayer.state = PlayerState.IDLE
                matchPlayer.teamId = null
                partyManager.leave(player.uniqueId)
                plugin.matchManager.onQueueChanged()
            }

            PlayerState.WATCHING -> {
                matchPlayer.state = PlayerState.IDLE
                matchPlayer.teamId = null
            }

            else -> Unit
        }
    }

    fun refreshItems(player: Player) {
        val state = of(player).state
        scheduler.entity(player) {
            lobbyItems.refresh(
                player,
                state,
                state == PlayerState.WAITING && partyManager.canUseFeather(player.uniqueId)
            )
        }
    }

    fun clearRespawn(player: Player) {
        scheduler.entity(player) { player.setRespawnLocation(null, true) }
    }

    fun teleportToWaiting(player: Player) {
        (val world1 = world, val x, val y, val z, val yaw, val pitch) = settings.waitingLocation ?: return
        val world = Bukkit.getWorld(world1) ?: return
        val location = Location(
            world,
            x + 0.5,
            y.toDouble(),
            z + 0.5,
            yaw,
            pitch
        )
        // Folia: teleportAsync 必须在实体所在 region 线程执行
        scheduler.entity(player) { player.teleportAsync(location) }
    }

    fun teleportToLobby(player: Player) {
        (val world1 = world, val x, val y, val z, val yaw, val pitch) = settings.teleportLocation
        val world = Bukkit.getWorld(world1)
        if (world == null) {
            plugin.logger.warning("大厅世界 $world1 不存在，跳过传送")
            return
        }
        val location = Location(
            world,
            x + 0.5,
            y.toDouble(),
            z + 0.5,
            yaw,
            pitch
        )
        scheduler.entity(player) { player.teleportAsync(location) }
    }
}
