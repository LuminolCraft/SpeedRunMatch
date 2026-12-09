package com.luminolcraft.speedRunMatch.item

import com.luminolcraft.speedRunMatch.config.Lang
import com.luminolcraft.speedRunMatch.config.Settings
import com.luminolcraft.speedRunMatch.data.PlayerStats
import com.luminolcraft.speedRunMatch.data.StatsRepository
import com.luminolcraft.speedRunMatch.game.MatchPhase
import com.luminolcraft.speedRunMatch.schedule.Scheduler
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemStack

class StatsMenu(
    private val lang: Lang,
    private val scheduler: Scheduler,
    private val statsRepository: StatsRepository,
    private val settings: Settings,
    private val phase: () -> MatchPhase
) {

    class Holder : InventoryHolder {
        lateinit var inv: Inventory
        override fun getInventory(): Inventory = inv
    }

    fun open(player: Player) {
        statsRepository.loadOrEmptyAsync(player.uniqueId, player.name).whenComplete { stats, error ->
            if (error != null || stats == null) {
                pluginOpen(player, null, null, failed = true)
            } else if (stats.bestTimeMs == null) {
                pluginOpen(player, stats, null, failed = false)
            } else {
                statsRepository.percentile(stats.bestTimeMs).whenComplete { percent, percentError ->
                    pluginOpen(player, stats, if (percentError == null) percent else null, failed = false)
                }
            }
        }
    }

    private fun pluginOpen(player: Player, stats: PlayerStats?, percent: Int?, failed: Boolean) {
        scheduler.entity(player) { openNow(player, stats, percent, failed) }
    }

    private fun openNow(player: Player, stats: PlayerStats?, percent: Int?, failed: Boolean) {
        val holder = Holder()
        val inventory = Bukkit.createInventory(holder, 9, lang.component("menu.title"))
        holder.inv = inventory

        val filler = ItemStack(Material.LIGHT_GRAY_STAINED_GLASS_PANE).apply {
            val meta = itemMeta
            meta.displayName(lang.component("menu.filler-name"))
            itemMeta = meta
        }
        for (slot in 0..8) inventory.setItem(slot, filler)

        inventory.setItem(settings.itemSlots.menuJoin, ItemStack(Material.DIAMOND_SWORD).apply {
            val meta = itemMeta
            meta.displayName(lang.component("menu.join-name"))
            meta.lore(lang.lines("menu.join-lore", phasePlaceholder()))
            itemMeta = meta
        })

        inventory.setItem(settings.itemSlots.menuStats, ItemStack(Material.CLOCK).apply {
            val meta = itemMeta
            meta.displayName(lang.component("item.lobby-stats-clock-name"))
            meta.lore(if (failed) listOf(lang.component("stats.load-failed")) else statsLore(stats, percent))
            itemMeta = meta
        })

        player.openInventory(inventory)
    }

    private fun statsLore(stats: PlayerStats?, percent: Int?): List<Component> {
        val resolvers = arrayOf<TagResolver>(
            Placeholder.unparsed("wins", (stats?.wins ?: 0).toString()),
            Placeholder.unparsed("losses", (stats?.losses ?: 0).toString()),
            Placeholder.component("best", formatTime(stats?.bestTimeMs)),
            Placeholder.component("last", formatTime(stats?.lastTimeMs)),
            Placeholder.component("percent", percentComponent(stats, percent))
        )
        return lang.lines("menu.stats-lore", *resolvers)
    }

    private fun percentComponent(stats: PlayerStats?, percent: Int?): Component =
        if (stats?.bestTimeMs == null || percent == null) lang.component("stats.no-time")
        else Component.text("$percent%")

    private fun formatTime(ms: Long?): Component {
        if (ms == null || ms < 0) return lang.component("stats.no-time")
        val totalSeconds = ms / 1000
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return if (hours > 0) {
            lang.component(
                "stats.time-format-hours",
                Placeholder.unparsed("hours", hours.toString()),
                Placeholder.unparsed("minutes", minutes.toString()),
                Placeholder.unparsed("seconds", seconds.toString())
            )
        } else {
            lang.component(
                "stats.time-format-minutes",
                Placeholder.unparsed("minutes", minutes.toString()),
                Placeholder.unparsed("seconds", seconds.toString())
            )
        }
    }

    private fun phasePlaceholder(): TagResolver {
        val label = when (phase()) {
            MatchPhase.PREPARING -> "menu.phase.preparing"
            MatchPhase.IDLE -> "menu.phase.idle"
            MatchPhase.WAITING -> "menu.phase.waiting"
            MatchPhase.STARTING -> "menu.phase.starting"
            MatchPhase.GAMING -> "menu.phase.gaming"
            MatchPhase.ENDING -> "menu.phase.ending"
        }
        return Placeholder.component("phase", lang.component(label))
    }
}
