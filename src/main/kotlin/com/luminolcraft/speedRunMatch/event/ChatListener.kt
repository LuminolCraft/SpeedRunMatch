package com.luminolcraft.speedRunMatch.event

import com.luminolcraft.speedRunMatch.chat.ChatManager
import com.luminolcraft.speedRunMatch.game.PlayerManager
import io.papermc.paper.event.player.AsyncChatEvent
import org.bukkit.Bukkit
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener

class ChatListener(
    private val chatManager: ChatManager,
    private val playerManager: PlayerManager
) : Listener {

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onChat(event: AsyncChatEvent) {
        event.isCancelled = true
        val sender = playerManager.of(event.player)
        val members = Bukkit.getOnlinePlayers().map { playerManager.of(it) }
        chatManager.handle(
            sender,
            event.player.name,
            net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                .serialize(event.message()),
            members
        ) { uuid, component ->
            Bukkit.getPlayer(uuid)?.sendMessage(component)
        }
    }
}
