package com.luminolcraft.speedRunMatch.game

import com.luminolcraft.speedRunMatch.Main
import com.luminolcraft.speedRunMatch.config.Lang
import com.luminolcraft.speedRunMatch.config.Settings
import com.luminolcraft.speedRunMatch.item.LobbyItems
import com.luminolcraft.speedRunMatch.schedule.Scheduler
import com.luminolcraft.speedRunMatch.team.PartyManager
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.World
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
        when (plugin.matchManager.phase) {
            MatchPhase.PREPARING -> {
                lang.send(player, "lobby.world-preparing")
                return
            }

            MatchPhase.GAMING -> {
                // 菜单“加入/观看”：比赛进行中即主动观战
                spectate(player)
                return
            }

            MatchPhase.STARTING, MatchPhase.ENDING -> {
                lang.send(player, "lobby.already-gaming")
                return
            }

            MatchPhase.IDLE, MatchPhase.WAITING -> Unit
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

    /** 主动观战：转旁观并跟随随机存活玩家，提示 /sr leave。 */
    fun spectate(player: Player) {
        val matchPlayer = of(player)
        if (matchPlayer.state != PlayerState.IDLE) return
        matchPlayer.state = PlayerState.WATCHING
        scheduler.entity(player) {
            player.gameMode = GameMode.SPECTATOR
            val target = plugin.matchManager.randomSurvivor()
            if (target != null) {
                player.teleportAsync(target.location)
            } else {
                plugin.worldManager.overworld?.spawnLocation?.let { player.teleportAsync(it) }
            }
            lang.send(player, "game.watching")
        }
        refreshItems(player)
    }

    /** /sr leave：按状态退出队列/比赛/观战，一律回大厅。 */
    fun leaveGame(player: Player) {
        when (of(player).state) {
            PlayerState.WAITING -> leaveQueue(player)

            PlayerState.GAMING -> {
                // 先标记失败再离场，最后检查全员失败，避免 endMatch 重复处理本人
                plugin.matchManager.markGamingLeave(player.uniqueId)
                of(player).reset()
                clearRespawn(player)
                scheduler.entity(player) {
                    if (player.gameMode == GameMode.SPECTATOR) player.gameMode = GameMode.SURVIVAL
                }
                teleportToLobby(player)
                refreshItems(player)
                lang.send(player, "game.leave-gaming")
                plugin.matchManager.checkAllFailed()
            }

            PlayerState.WATCHING -> {
                of(player).reset()
                scheduler.entity(player) {
                    if (player.gameMode == GameMode.SPECTATOR) player.gameMode = GameMode.SURVIVAL
                }
                teleportToLobby(player)
                refreshItems(player)
            }

            PlayerState.IDLE -> lang.send(player, "general.not-in-match")
        }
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
        when (matchPlayer.state) {
            // 断线即退出队列/观战；GAMING 按 gaming-disconnect 恢复
            PlayerState.WAITING, PlayerState.WATCHING -> {
                matchPlayer.reset()
                partyManager.leave(player.uniqueId)
                teleportToLobby(player)
                plugin.matchManager.onQueueChanged()
            }

            PlayerState.GAMING -> plugin.matchManager.onRejoin(player)

            PlayerState.IDLE -> {
                // 开局结束/异常残留：站在比赛世界里的 IDLE 玩家回大厅
                if (inMatchWorld(player.world)) teleportToLobby(player)
            }
        }
        scheduler.entity(player) {
            // 旁观残留的模式恢复；重连恢复比赛的玩家保持原模式
            if (player.gameMode == GameMode.SPECTATOR && matchPlayer.state != PlayerState.WATCHING) {
                player.gameMode = GameMode.SURVIVAL
            }
        }
        refreshItems(player)
    }

    /**
     * 断线：WAITING/IDLE/WATCHING 一律重置为 IDLE（退出队列/观战）。
     * GAMING 保留状态与位置，由 gaming-disconnect 在重连时决定恢复方式。
     */
    fun onQuit(player: Player) {
        val matchPlayer = of(player)
        plugin.matchManager.cancelRespawnWatch(player.uniqueId)
        when (matchPlayer.state) {
            PlayerState.WAITING -> {
                matchPlayer.reset()
                partyManager.leave(player.uniqueId)
                plugin.matchManager.onQueueChanged()
            }

            PlayerState.WATCHING -> {
                matchPlayer.reset()
                // 不以旁观者身份回来
                player.gameMode = GameMode.SURVIVAL
            }

            PlayerState.GAMING -> {
                matchPlayer.lastLocation = player.location.clone()
                // 断线事件期间玩家仍在在线列表内，延迟一 tick 再判定是否已无人在打
                scheduler.globalLater(1L) { plugin.matchManager.checkAllFailed() }
            }

            PlayerState.IDLE -> Unit
        }
    }

    /** 世界比较用 key().asString()，不依赖世界名。 */
    fun inMatchWorld(world: World?): Boolean {
        if (world == null) return false
        val key = world.key().asString()
        return key == settings.worldKeys.match.asString() ||
                key == settings.worldKeys.nether.asString() ||
                key == settings.worldKeys.end.asString()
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
        // Folia: teleportAsync 必须在实体所在 region 线程执行；死亡中玩家由重生回调带回大厅
        scheduler.entity(player) {
            if (!player.isDead) player.teleportAsync(location)
        }
    }
}
