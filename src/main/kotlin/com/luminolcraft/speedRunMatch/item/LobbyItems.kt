package com.luminolcraft.speedRunMatch.item

import com.luminolcraft.speedRunMatch.Main
import com.luminolcraft.speedRunMatch.config.Lang
import com.luminolcraft.speedRunMatch.config.Settings
import com.luminolcraft.speedRunMatch.game.PlayerState
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType

/**
 * 大厅物品：PDC 标记、按状态刷新、识别插件物品。
 */
class LobbyItems(
    plugin: Main,
    private val settings: Settings,
    private val lang: Lang
) {

    private val itemKey = NamespacedKey(plugin, "lobby-item")

    fun isPluginItem(stack: ItemStack?): Boolean {
        val meta = stack?.itemMeta ?: return false
        return meta.persistentDataContainer.has(itemKey, PersistentDataType.BYTE)
    }

    fun refresh(player: Player, state: PlayerState, featherVisible: Boolean) {
        removeItems(player)
        when (state) {
            PlayerState.IDLE -> setItem(
                player,
                settings.itemSlots.lobbyCompass,
                create(Material.COMPASS, "item.lobby-compass-name")
            )

            PlayerState.WAITING -> if (featherVisible) {
                setItem(player, settings.itemSlots.lobbyFeather, create(Material.FEATHER, "item.lobby-feather-name"))
            }

            else -> Unit
        }
    }

    private fun setItem(player: Player, slot: Int, item: ItemStack) {
        player.inventory.setItem(slot, item)
    }

    private fun removeItems(player: Player) {
        val inventory = player.inventory
        val contents = inventory.contents
        for (index in contents.indices) {
            if (isPluginItem(contents[index])) contents[index] = null
        }
        inventory.contents = contents
        if (isPluginItem(inventory.itemInOffHand)) inventory.setItemInOffHand(null)
    }

    private fun create(material: Material, nameKey: String): ItemStack = ItemStack(material).apply {
        val meta = itemMeta
        meta.displayName(lang.component(nameKey))
        meta.persistentDataContainer.set(itemKey, PersistentDataType.BYTE, 1)
        itemMeta = meta
    }
}
