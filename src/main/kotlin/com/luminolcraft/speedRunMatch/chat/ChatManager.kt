package com.luminolcraft.speedRunMatch.chat

import com.luminolcraft.speedRunMatch.config.Lang
import com.luminolcraft.speedRunMatch.config.Settings
import com.luminolcraft.speedRunMatch.game.MatchPlayer
import com.luminolcraft.speedRunMatch.game.PlayerState
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.Style
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder
import java.util.*

/**
 * 四状态隔离聊天：格式、颜色、全局标记全部来自 lang.yml/config.yml 的 MiniMessage。
 */
class ChatManager(private val settings: Settings, private val lang: Lang) {

    private val miniMessage = MiniMessage.miniMessage()

    fun handle(
        sender: MatchPlayer,
        senderName: String,
        raw: String,
        members: List<MatchPlayer>,
        send: (UUID, Component) -> Unit
    ) {
        val [text, global] = splitGlobal(raw)
        if (text.isEmpty()) return

        val format = render(
            global,
            sender.teamId?.let { teamName(it) },
            playerComponent(senderName, sender.teamId),
            Component.text(text)
        )
        audience(sender, members, global).forEach { send(it, format) }
    }

    fun render(global: Boolean, team: Component?, sender: Component, message: Component): Component =
        lang.component(
            if (global) "chat.global-format" else "chat.team-format",
            Placeholder.component("team", team ?: Component.empty()),
            Placeholder.component("player", sender),
            Placeholder.component("message", message)
        )

    /** 玩家名用队伍 color 包裹，不用字符串拼接。 */
    fun playerComponent(name: String, teamId: String?): Component {
        val team = teamId?.let { id -> settings.teams.firstOrNull { it.id == id } } ?: return Component.text(name)
        val style = runCatching { miniMessage.deserialize(team.color).style() }.getOrDefault(Style.empty())
        return Component.text(name).style(style)
    }

    fun teamName(teamId: String): Component {
        (val id, val name) = settings.teams.firstOrNull { it.id == teamId } ?: return Component.text(teamId)
        return runCatching { miniMessage.deserialize(name) }.getOrElse { Component.text(id) }
    }

    companion object {
        /** `!`、`@`、`！` 开头为全局聊天，发送前去掉前缀。 */
        fun splitGlobal(raw: String): Pair<String, Boolean> =
            if (raw.startsWith("!") || raw.startsWith("@") || raw.startsWith("！")) {
                raw.substring(1) to true
            } else {
                raw to false
            }

        /** IDLE/WAITING/WATCHING 各自内部；GAMING 队内（同队 GAMING+WATCHING）或全局（所有 GAMING+WATCHING）。 */
        fun audience(sender: MatchPlayer, members: List<MatchPlayer>, global: Boolean): List<UUID> =
            members.filter { (val state, val teamId) ->
                when (sender.state) {
                    PlayerState.IDLE -> state == PlayerState.IDLE
                    PlayerState.WAITING -> state == PlayerState.WAITING
                    PlayerState.WATCHING -> state == PlayerState.WATCHING
                    PlayerState.GAMING -> {
                        val gamingOrWatching =
                            state == PlayerState.GAMING || state == PlayerState.WATCHING
                        gamingOrWatching && (global || teamId == sender.teamId)
                    }
                }
            }.map { it.uuid }
    }
}
