package com.luminolcraft.speedRunMatch.event

import com.luminolcraft.speedRunMatch.config.Lang
import com.luminolcraft.speedRunMatch.config.Settings
import com.luminolcraft.speedRunMatch.game.PlayerManager
import com.luminolcraft.speedRunMatch.game.PlayerState
import com.luminolcraft.speedRunMatch.world.WorldManager
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerChangedWorldEvent

class WorldListener(
    private val playerManager: PlayerManager,
    private val worldManager: WorldManager,
    private val settings: Settings,
    private val lang: Lang
) : Listener {

    /** 进入末地：给满安全时间；断线重连恢复传送用 restoring 标记跳过。 */
    @EventHandler
    fun onWorldChange(event: PlayerChangedWorldEvent) {
        val player = event.player
        val matchPlayer = playerManager.of(player)
        if (matchPlayer.state != PlayerState.GAMING) return

        if (matchPlayer.restoring) {
            matchPlayer.restoring = false
            return
        }

        val endKey = worldManager.endWorld?.key() ?: return
        if (player.world.key().asString() != endKey.asString() || event.from.key().asString() == endKey.asString()) return

        matchPlayer.enteredEnd = true
        matchPlayer.endSafeUntil = System.currentTimeMillis() + settings.endSafeSeconds * 1000L
        lang.send(
            player,
            "game.safe-time",
            Placeholder.unparsed("seconds", settings.endSafeSeconds.toString())
        )
    }
}
