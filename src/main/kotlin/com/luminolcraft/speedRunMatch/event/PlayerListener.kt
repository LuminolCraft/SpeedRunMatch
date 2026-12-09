package com.luminolcraft.speedRunMatch.event

import com.luminolcraft.speedRunMatch.game.PlayerManager
import com.luminolcraft.speedRunMatch.game.PlayerState
import com.luminolcraft.speedRunMatch.item.LobbyItems
import com.luminolcraft.speedRunMatch.item.StatsMenu
import com.luminolcraft.speedRunMatch.schedule.Scheduler
import com.luminolcraft.speedRunMatch.team.PartyManager
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.entity.PlayerDeathEvent
import org.bukkit.event.player.*

class PlayerListener(
    private val playerManager: PlayerManager,
    private val partyManager: PartyManager,
    private val lobbyItems: LobbyItems,
    private val statsMenu: StatsMenu,
    private val scheduler: Scheduler
) : Listener {

    @EventHandler
    fun onJoin(event: PlayerJoinEvent) {
        playerManager.onJoin(event.player)
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) {
        playerManager.onQuit(event.player)
    }

    @EventHandler
    fun onInteract(event: PlayerInteractEvent) {
        if (event.action != Action.RIGHT_CLICK_AIR && event.action != Action.RIGHT_CLICK_BLOCK) return
        val item = event.item ?: return
        if (!lobbyItems.isPluginItem(item) || item.type != Material.COMPASS) return
        event.isCancelled = true
        statsMenu.open(event.player)
    }

    @EventHandler
    fun onInteractEntity(event: PlayerInteractEntityEvent) {
        val target = event.rightClicked as? Player ?: return
        val player = event.player
        val item = player.inventory.getItem(event.hand)
        if (item.type == Material.AIR || !lobbyItems.isPluginItem(item) || item.type != Material.FEATHER) return
        event.isCancelled = true
        if (playerManager.of(player).state != PlayerState.WAITING) return
        if (playerManager.of(target).state != PlayerState.WAITING) return
        partyManager.invite(player, target)
    }

    @EventHandler
    fun onDrop(event: PlayerDropItemEvent) {
        if (lobbyItems.isPluginItem(event.itemDrop.itemStack)) event.isCancelled = true
    }

    @EventHandler
    fun onSwap(event: PlayerSwapHandItemsEvent) {
        if (lobbyItems.isPluginItem(event.mainHandItem) || lobbyItems.isPluginItem(event.offHandItem)) {
            event.isCancelled = true
        }
    }

    @EventHandler
    fun onDeath(event: PlayerDeathEvent) {
        event.drops.removeIf { lobbyItems.isPluginItem(it) }
    }

    @EventHandler
    fun onRespawn(event: PlayerRespawnEvent) {
        val player = event.player
        scheduler.entity(player) { playerManager.refreshItems(player) }
    }
}
