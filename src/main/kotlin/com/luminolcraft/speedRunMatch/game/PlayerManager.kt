package com.luminolcraft.speedRunMatch.game

import com.luminolcraft.speedRunMatch.Main
import com.luminolcraft.speedRunMatch.config.DisconnectBehavior
import com.luminolcraft.speedRunMatch.config.Lang
import com.luminolcraft.speedRunMatch.config.Settings
import com.luminolcraft.speedRunMatch.item.LobbyItems
import com.luminolcraft.speedRunMatch.schedule.Scheduler
import com.luminolcraft.speedRunMatch.team.PartyManager
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.World
import org.bukkit.attribute.Attribute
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

    /** 比赛结束时已断线的参赛者：重连后先执行大厅清空重置再发菜单物品。 */
    private val pendingClear = ConcurrentHashMap.newKeySet<UUID>()

    fun markPendingClear(uuid: UUID) {
        pendingClear.add(uuid)
    }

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
        clearInventory(player)
        refreshItems(player)
        broadcastToWaiting(
            "lobby.queue-joined",
            Placeholder.component("player", Component.text(player.name)),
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
        broadcastQueueLeft(player)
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
        clearInventory(player)
        refreshItems(player)
    }

    /** /sr leave：按状态退出队列/比赛/观战，一律回大厅。 */
    fun leaveGame(player: Player) {
        when (of(player).state) {
            PlayerState.WAITING -> leaveQueue(player)

            PlayerState.GAMING -> {
                // 先广播并标记失败再离场，最后检查全员失败，避免 endMatch 重复处理本人
                broadcastGaming("game.player-left", player)
                plugin.matchManager.markGamingLeave(player.uniqueId)
                of(player).reset()
                resetToLobby(player)
                teleportToLobby(player)
                lang.send(player, "game.leave-gaming")
                plugin.matchManager.checkAllFailed()
            }

            PlayerState.WATCHING -> {
                of(player).reset()
                resetToLobby(player)
                teleportToLobby(player)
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
        broadcastQueueLeft(player)
        plugin.matchManager.onQueueChanged()
    }

    fun onJoin(player: Player) {
        val matchPlayer = of(player)
        when (matchPlayer.state) {
            // 断线即退出队列/观战；GAMING 按 gaming-disconnect 恢复
            PlayerState.WAITING -> {
                matchPlayer.reset()
                partyManager.leave(player.uniqueId)
                teleportToLobby(player)
                broadcastQueueLeft(player)
                plugin.matchManager.onQueueChanged()
            }

            PlayerState.WATCHING -> {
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
            // 残留旁观模式恢复；重连恢复比赛的玩家不受影响
            if (player.gameMode == GameMode.SPECTATOR && matchPlayer.state != PlayerState.WATCHING) {
                player.gameMode = GameMode.ADVENTURE
            }
        }
        if (pendingClear.remove(player.uniqueId)) {
            resetToLobby(player)
        } else {
            refreshItems(player)
        }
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
                broadcastQueueLeft(player)
                plugin.matchManager.onQueueChanged()
            }

            PlayerState.WATCHING -> {
                matchPlayer.reset()
                // 旁观模式在 onJoin 的实体线程里恢复，避免对将退休实体写状态
            }

            PlayerState.GAMING -> {
                // 退出事件在玩家实体线程执行，可直接读位置并清空背包
                matchPlayer.lastLocation = player.location.clone()
                broadcastGaming("game.player-disconnected", player)
                if (settings.disconnectBehavior == DisconnectBehavior.SPECTATE) {
                    // 掉线瞬间原地散落非插件物品并清空背包，仅触发一次
                    val deathLocation = player.location.clone()
                    val drops = run {
                        val inventory = player.inventory
                        val stacks = buildList {
                            addAll(inventory.storageContents)
                            addAll(inventory.armorContents)
                            add(inventory.itemInOffHand)
                        }
                        stacks
                            .filterNotNull()
                            .filter { !it.isEmpty && !lobbyItems.isPluginItem(it) }
                            .map { it.clone() }
                    }
                    player.inventory.clear()
                    scheduler.region(deathLocation) {
                        val world = deathLocation.world ?: return@region
                        drops.forEach { world.dropItemNaturally(deathLocation, it) }
                    }
                }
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

    /** 仅清空主背包、盔甲与副手（实体线程）；需早于 refreshItems。 */
    fun clearInventory(player: Player) {
        scheduler.entity(player) { player.inventory.clear() }
    }

    /** 调度完整回大厅重置：清空、恢复状态、清重生点并发菜单物品，同一实体任务内按序完成。 */
    fun resetToLobby(player: Player) {
        scheduler.entity(player) {
            val inventory = player.inventory
            inventory.clear()
            player.activePotionEffects.map { it.type }.forEach { player.removePotionEffect(it) }
            player.gameMode = GameMode.ADVENTURE
            player.health = player.getAttribute(Attribute.MAX_HEALTH)?.value ?: 20.0
            player.foodLevel = 20
            player.saturation = 20f
            player.exhaustion = 0f
            player.fireTicks = 0
            player.fallDistance = 0f
            player.exp = 0f
            player.level = 0
            player.setRespawnLocation(null, true)
            lobbyItems.refresh(player, of(player).state, false)
        }
    }

    private fun broadcastToWaiting(key: String, vararg placeholders: TagResolver) {
        waitingPlayers().forEach { lang.send(it, key, *placeholders) }
    }

    private fun broadcastQueueLeft(player: Player) {
        broadcastToWaiting(
            "lobby.queue-left",
            Placeholder.component("player", Component.text(player.name)),
            Placeholder.unparsed("current", waitingCount().toString()),
            Placeholder.unparsed("max", settings.maxPlayers.toString())
        )
    }

    private fun broadcastGaming(key: String, subject: Player) {
        Bukkit.getOnlinePlayers()
            .filter { it.uniqueId != subject.uniqueId && of(it).state == PlayerState.GAMING }
            .forEach {
                lang.send(it, key, Placeholder.component("player", Component.text(subject.name)))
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
        // Folia: teleportAsync 必须在实体所在 region 线程执行；死亡中玩家由重生回调带回大厅
        scheduler.entity(player) {
            if (!player.isDead) player.teleportAsync(location)
        }
    }
}
