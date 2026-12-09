package com.luminolcraft.speedRunMatch.command

import com.luminolcraft.speedRunMatch.Main
import com.luminolcraft.speedRunMatch.game.MatchPhase
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder
import org.bukkit.Bukkit
import org.bukkit.command.Command
import org.bukkit.command.CommandSender
import org.bukkit.command.TabExecutor
import org.bukkit.entity.Player
import java.util.logging.Level

class SpeedRunCommand(private val plugin: Main) : TabExecutor {

    private val lang get() = plugin.lang
    private val settings get() = plugin.settings

    override fun onCommand(sender: CommandSender, command: Command, label: String, args: Array<String>): Boolean {
        if (args.isEmpty()) {
            lang.lines("command.help").forEach(sender::sendMessage)
            return true
        }

        when (args[0].lowercase()) {
            "reload" -> reload(sender)
            "setlocation" -> setLocation(sender)
            "setw" -> setWaiting(sender)
            "leave" -> leave(sender)
            "team" -> team(sender, args)
            else -> lang.send(sender, "general.unknown-subcommand")
        }
        return true
    }

    override fun onTabComplete(
        sender: CommandSender,
        command: Command,
        alias: String,
        args: Array<String>
    ): List<String> = when {
        args.size == 1 -> SUBCOMMANDS
            .filter { canUse(sender, it) && it.startsWith(args[0].lowercase()) }

        args.size == 2 && args[0].equals("team", true) ->
            listOf("accept", "deny").filter { it.startsWith(args[1].lowercase()) }

        args.size == 3 && args[0].equals("team", true) ->
            Bukkit.getOnlinePlayers().map { it.name }.filter { it.lowercase().startsWith(args[2].lowercase()) }

        else -> emptyList()
    }

    private fun reload(sender: CommandSender) {
        if (!checkPermission(sender, ADMIN)) return
        val previousDatabase = settings.database
        plugin.scheduler.global {
            runCatching {
                settings.reload()
                lang.reload()
                plugin.matchManager.reloadSettings()
            }.onSuccess {
                lang.send(sender, "general.reload-success")
                if (settings.database != previousDatabase) {
                    lang.send(sender, "general.database-restart")
                }
                if (plugin.matchManager.phase == MatchPhase.PREPARING) {
                    plugin.worldManager.retryNow { plugin.matchManager.onWorldsPrepared(it) }
                }
            }.onFailure {
                plugin.logger.log(Level.SEVERE, "重载配置失败", it)
                lang.send(sender, "general.reload-failed")
            }
        }
    }

    private fun setLocation(sender: CommandSender) {
        if (!checkPermission(sender, ADMIN)) return
        val player = requirePlayer(sender) ?: return
        val location = player.location
        val world = location.world.name
        val x = location.blockX
        val y = location.blockY
        val z = location.blockZ
        val yaw = location.yaw
        val pitch = location.pitch
        plugin.scheduler.global {
            runCatching { settings.updateTeleportLocation(world, x, y, z, yaw, pitch) }
                .onSuccess { lang.send(sender, "general.setlocation-success") }
                .onFailure {
                    plugin.logger.log(Level.SEVERE, "写入大厅传送点失败", it)
                    lang.send(sender, "general.reload-failed")
                }
        }
    }

    private fun setWaiting(sender: CommandSender) {
        if (!checkPermission(sender, ADMIN)) return
        val player = requirePlayer(sender) ?: return
        val location = player.location
        val world = location.world.name
        val x = location.blockX
        val y = location.blockY
        val z = location.blockZ
        val yaw = location.yaw
        val pitch = location.pitch
        plugin.scheduler.global {
            runCatching { settings.updateWaitingLocation(world, x, y, z, yaw, pitch) }
                .onSuccess {
                    lang.send(
                        sender,
                        "general.setw-success",
                        Placeholder.unparsed("world", world),
                        Placeholder.unparsed("x", x.toString()),
                        Placeholder.unparsed("y", y.toString()),
                        Placeholder.unparsed("z", z.toString())
                    )
                }
                .onFailure {
                    plugin.logger.log(Level.SEVERE, "写入等待区失败", it)
                    lang.send(sender, "general.reload-failed")
                }
        }
    }

    private fun leave(sender: CommandSender) {
        if (!checkPermission(sender, PLAY)) return
        val player = requirePlayer(sender) ?: return
        plugin.playerManager.leaveGame(player)
    }

    private fun team(sender: CommandSender, args: Array<String>) {
        if (!checkPermission(sender, PLAY)) return
        val player = requirePlayer(sender) ?: return
        val action = args.getOrNull(1)?.lowercase()
        val target = args.getOrNull(2)?.trim().orEmpty()
        if (action !in setOf("accept", "deny") || target.isEmpty()) {
            lang.send(sender, "command.usage-team")
            return
        }
        if (action == "accept") {
            plugin.partyManager.accept(player, target)
        } else {
            plugin.partyManager.deny(player, target)
        }
    }

    private fun checkPermission(sender: CommandSender, permission: String): Boolean {
        if (sender.hasPermission(permission)) return true
        lang.send(sender, "general.no-permission")
        return false
    }

    private fun requirePlayer(sender: CommandSender): Player? {
        val player = sender as? Player
        if (player == null) lang.send(sender, "general.player-only")
        return player
    }

    private fun canUse(sender: CommandSender, subcommand: String): Boolean = when (subcommand) {
        "reload", "setlocation", "setw" -> sender.hasPermission(ADMIN)
        "leave", "team" -> sender.hasPermission(PLAY)
        else -> true
    }

    companion object {
        private const val ADMIN = "speedrunmatch.admin"
        private const val PLAY = "speedrunmatch.play"

        private val SUBCOMMANDS = listOf("reload", "setlocation", "setw", "leave", "team")
    }
}
