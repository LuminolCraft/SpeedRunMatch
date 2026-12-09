package com.luminolcraft.speedRunMatch.event

import com.luminolcraft.speedRunMatch.config.Settings
import com.luminolcraft.speedRunMatch.game.PlayerManager
import com.luminolcraft.speedRunMatch.item.LobbyItems
import com.luminolcraft.speedRunMatch.item.StatsMenu
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityPickupItemEvent
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.inventory.InventoryMoveItemEvent

class InventoryListener(
    private val playerManager: PlayerManager,
    private val lobbyItems: LobbyItems,
    private val settings: Settings
) : Listener {

    @EventHandler
    fun onClick(event: InventoryClickEvent) {
        val top = event.view.topInventory
        if (top.holder is StatsMenu.Holder) {
            event.isCancelled = true
            if (event.clickedInventory == top && event.slot == settings.itemSlots.menuJoin) {
                val player = event.whoClicked as? Player ?: return
                player.closeInventory()
                playerManager.joinQueue(player)
            }
            return
        }
        if (lobbyItems.isPluginItem(event.currentItem) || lobbyItems.isPluginItem(event.cursor)) {
            event.isCancelled = true
        }
    }

    @EventHandler
    fun onDrag(event: InventoryDragEvent) {
        if (event.view.topInventory.holder is StatsMenu.Holder) {
            event.isCancelled = true
            return
        }
        if (event.newItems.values.any { lobbyItems.isPluginItem(it) }) event.isCancelled = true
    }

    @EventHandler
    fun onMove(event: InventoryMoveItemEvent) {
        if (lobbyItems.isPluginItem(event.item)) event.isCancelled = true
    }

    @EventHandler
    fun onPickup(event: EntityPickupItemEvent) {
        if (lobbyItems.isPluginItem(event.item.itemStack)) event.isCancelled = true
    }
}
