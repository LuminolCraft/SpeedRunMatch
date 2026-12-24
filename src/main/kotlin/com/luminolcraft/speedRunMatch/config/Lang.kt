package com.luminolcraft.speedRunMatch.config

import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import org.bukkit.configuration.file.YamlConfiguration
import java.io.File
import java.util.logging.Logger

/**
 * lang.yml 生成与读取。
 * 首次启动按代码内置默认值生成；所有值都按 MiniMessage 解析。
 */
class Lang(private val logger: Logger, private val configFile: File) {

    private val miniMessage = MiniMessage.miniMessage()
    private var config = YamlConfiguration()

    fun reload() {
        initConfig()
        config = YamlConfiguration.loadConfiguration(configFile)
    }

    private fun initConfig() {
        if (!configFile.parentFile.exists() && !configFile.parentFile.mkdirs()) {
            logger.warning("无法创建数据目录: ${configFile.parentFile.absolutePath}")
        }
        if (!configFile.exists()) {
            runCatching { configFile.createNewFile() }.onFailure {
                logger.warning("无法创建 ${configFile.name}: ${it.message}")
            }
        }
        config = YamlConfiguration.loadConfiguration(configFile)

        var changed = false
        for ((key, value) in DEFAULTS) {
            val existing = config.get(key)
            if (existing is String && value is String) continue
            if (existing is List<*> && value is List<*>) continue
            config.set(key, value)
            changed = true
        }
        if (changed) {
            runCatching { config.save(configFile) }.onFailure {
                logger.warning("保存 ${configFile.name} 失败: ${it.message}")
            }
        }
    }

    fun raw(key: String): String {
        val value = config.getString(key)
        if (value != null) return value
        val fallback = DEFAULTS[key]
        if (fallback is String) {
            logger.warning("lang.yml 缺少键: $key，使用内置默认值")
            return fallback
        }
        logger.warning("lang.yml 缺少键: $key")
        return key
    }

    fun rawLines(key: String): List<String> {
        val values = config.getStringList(key)
        if (values.isNotEmpty()) return values
        val fallback = DEFAULTS[key]
        if (fallback is List<*>) {
            logger.warning("lang.yml 缺少键: $key，使用内置默认值")
            return fallback.map { it.toString() }
        }
        logger.warning("lang.yml 缺少键: $key")
        return emptyList()
    }

    fun component(key: String, vararg placeholders: TagResolver): Component =
        miniMessage.deserialize(raw(key), *placeholders)

    fun lines(key: String, vararg placeholders: TagResolver): List<Component> =
        rawLines(key).map { miniMessage.deserialize(it, *placeholders) }

    fun prefix(): Component = component("prefix")

    /** 速通时间：`X分Y秒`；超过 1 小时 `X小时Y分Z秒`。 */
    fun duration(ms: Long): Component {
        val totalSeconds = ms / 1000
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return if (hours > 0) {
            component(
                "stats.time-format-hours",
                TagResolver.resolver(
                    Placeholder.unparsed("hours", hours.toString()),
                    Placeholder.unparsed("minutes", minutes.toString()),
                    Placeholder.unparsed("seconds", seconds.toString())
                )
            )
        } else {
            component(
                "stats.time-format-minutes",
                TagResolver.resolver(
                    Placeholder.unparsed("minutes", minutes.toString()),
                    Placeholder.unparsed("seconds", seconds.toString())
                )
            )
        }
    }

    fun send(audience: Audience, key: String, vararg placeholders: TagResolver) {
        audience.sendMessage(prefix().append(Component.text(" ")).append(component(key, *placeholders)))
    }

    companion object {
        private val DEFAULTS: Map<String, Any> = linkedMapOf(
            "prefix" to "<gradient:#00E5FF:#00FFAA>速通大赛</gradient> <dark_gray>»</dark_gray>",

            "general.no-permission" to "<red>你没有权限执行此操作。</red>",
            "general.player-only" to "<red>该命令只能由玩家执行。</red>",
            "general.unknown-subcommand" to "<red>未知子命令，使用 <white>/sr</white> 查看帮助。</red>",
            "general.database-error" to "<red>数据库操作失败，请稍后再试。</red>",
            "general.reload-success" to "<green>配置与语言文件已重载。</green>",
            "general.database-restart" to "<yellow>数据库配置已变更，需要重启服务器生效。</yellow>",
            "general.reload-failed" to "<red>重载失败，请查看控制台日志。</red>",
            "general.setlocation-success" to "<green>大厅传送点已保存。</green>",
            "general.setw-success" to "<green>等待区已保存：<white><world></white> <white><x></white>, <white><y></white>, <white><z></white></green>",
            "general.not-in-match" to "<red>你当前不在比赛中。</red>",
            "command.usage-team" to "<gray>用法：<white>/sr team accept|deny <玩家></white>",

            "command.help" to listOf(
                "<gradient:#00E5FF:#00FFAA>速通大赛指令</gradient>",
                "<gray>/sr <white>查看帮助",
                "<gray>/sr leave <white>退出队列 / 比赛 / 观战",
                "<gray>/sr team accept <玩家> <white>接受组队邀请",
                "<gray>/sr team deny <玩家> <white>拒绝组队邀请",
                "<gray>/sr setlocation <white>设置大厅传送点",
                "<gray>/sr setw <white>设置等待区位置",
                "<gray>/sr reload <white>重载配置与语言文件"
            ),

            "item.lobby-compass-name" to "<aqua>比赛菜单</aqua>",
            "item.lobby-feather-name" to "<white>组队</white>",
            "item.lobby-stats-clock-name" to "<gold>我的战绩</gold>",

            "menu.title" to "<dark_gray>速通大赛</dark_gray>",
            "menu.filler-name" to "<gray> </gray>",
            "menu.join-name" to "<green>加入比赛</green>",
            "menu.join-lore" to listOf(
                "<gray>点击加入等待队列",
                "<gray>当前状态：<white><phase></white>"
            ),
            "menu.phase.preparing" to "准备中",
            "menu.phase.idle" to "大厅",
            "menu.phase.waiting" to "等待中",
            "menu.phase.starting" to "即将开始",
            "menu.phase.gaming" to "比赛中",
            "menu.phase.ending" to "结算中",
            "menu.stats-lore" to listOf(
                "<gray>胜场：<green><wins></green>",
                "<gray>负场：<red><losses></red>",
                "<gray>最佳速通：<aqua><best></aqua>",
                "<gray>最近速通：<aqua><last></aqua>",
                "<gray>超越：<gold><percent></gold> 的玩家"
            ),

            "stats.no-time" to "暂无",
            "stats.load-failed" to "<red>战绩加载失败，请稍后再试。</red>",
            "stats.time-format-minutes" to "<white><minutes></white>分<white><seconds></white>秒",
            "stats.time-format-hours" to "<white><hours></white>小时<white><minutes></white>分<white><seconds></white>秒",

            "lobby.join-waiting" to "<green>已加入等待队列。</green> <gray>(<white><current></white>/<white><max></white>)</gray>",
            "lobby.leave-waiting" to "<gray>已离开等待队列。</gray>",
            "lobby.queue-joined" to "<green><player>加入了游戏 <white><current></white>/<white><max></white></green>",
            "lobby.queue-left" to "<gray><player>退出了游戏 <white><current></white>/<white><max></white></gray>",
            "lobby.queue-full" to "<red>比赛人数已满。</red>",
            "lobby.already-waiting" to "<red>你已经在等待队列中。</red>",
            "lobby.already-gaming" to "<red>比赛已经开始了。</red>",
            "lobby.world-preparing" to "<gray>比赛世界正在准备，请稍候。</gray>",
            "lobby.teams-unavailable" to "<red>队伍配置不足，暂时无法加入比赛。</red>",

            "countdown.waiting-for-players" to "<gray>等待玩家加入：<white><current></white>/<white><required></white>",
            "countdown.starting" to "<gradient:#00E5FF:#00FFAA>比赛即将开始</gradient>",
            "countdown.cancelled" to "<red>人数不足，倒计时已取消。</red>",
            "countdown.seconds" to "<yellow><seconds></yellow>",
            "countdown.actionbar" to "<yellow>倒计时：<countdown>s</yellow>",
            "countdown.title" to "<gradient:#00E5FF:#00FFAA>比赛开始倒计时</gradient>",
            "countdown.subtitle" to "<yellow><seconds></yellow>",

            "team.full" to "<red>他组建的队伍已满。</red>",
            "team.invite-sent" to "<green>已向 <white><player></white> 发送组队邀请，60 秒内有效。</green>",
            "team.invite-received" to "<gray><player> 邀请你组队：</gray>",
            "team.accept-button" to "<green>[接受]</green>",
            "team.deny-button" to "<red>[拒绝]</red>",
            "team.accepted" to "<green>你已接受 <white><player></white> 的组队邀请。</green>",
            "team.denied" to "<gray>已拒绝 <white><player></white> 的组队邀请。</gray>",
            "team.accept-full" to "<red>合并后人数超过队伍上限，无法接受。</red>",
            "team.invite-missing" to "<red>没有找到该玩家的组队邀请。</red>",
            "team.disbanded" to "<red>组队人数超过上限，你的组队已被拆散。</red>",
            "team.split-at-start" to "<red>队伍分配空间不足，你的组队已被拆散以开始比赛。</red>",

            "rtp.computing" to "<gray>正在计算传送位置</gray>",
            "rtp.teleporting" to "<gray>正在传送……</gray>",
            "rtp.failed" to "<red>传送位置计算失败，已使用比赛世界出生点。</red>",
            "rtp.teleport-failed" to "<red>传送失败，你已移出本局比赛。</red>",

            "game.start-aborted" to "<red>开局失败，本局已取消，请重新加入游戏。</red>",
            "game.start" to "<gradient:#00E5FF:#00FFAA>比赛开始！</gradient>",
            "game.safe-time" to "<green>你已获得 <white><seconds></white> 秒末地安全时间。</green>",
            "game.safe-time-death" to "<green>安全时间内死亡，物品与经验已保留，安全时间已重置。</green>",
            "game.eliminated" to "<red>你已出局，使用 <white>/sr leave</white> 返回大厅。</red>",
            "game.watching" to "<gray>你现在处于观战状态，使用 <white>/sr leave</white> 返回大厅。</gray>",
            "game.no-spectate-target" to "<gray>当前没有可跟随的玩家。</gray>",
            "game.dragon-win" to "<gradient:#FFD700:#FFA500><team> 击杀了末影龙，赢得比赛！</gradient>",
            "game.all-failed" to "<red>所有参赛者均已失败，本局无人获胜。</red>",
            "game.finished" to "<gradient:#FFD700:#FFA500>比赛结束</gradient>",
            "game.elapsed" to "<gray>速通用时：<aqua><time></aqua>",
            "game.leave-gaming" to "<gray>你已退出比赛。</gray>",
            "game.player-left" to "<gray><player>退出了游戏</gray>",
            "game.player-disconnected" to "<gray><player>断开连接</gray>",
            "game.reconnect-restored" to "<green>已恢复到比赛位置。</green>",
            "game.reconnect-location-unavailable" to "<gray>无法恢复原位，已传送至比赛世界出生点。</gray>",

            "chat.team-format" to "<team><dark_gray>│</dark_gray> <player><white>：</white><message>",
            "chat.global-format" to "<gray>[全局]</gray> <team><dark_gray>│</dark_gray> <player><white>：</white><message>",

            "supply.spawned" to "<gradient:#00FF7F:#32CD32>补给已空投</gradient> <gray>坐标：<white><x></white>, <white><y></white>, <white><z></white>",
            "supply.claimed" to "<gradient:#FFD700:#FFA500><player> 领取了补给！</gradient>",
            "supply.entered" to "<green><player> 已抵达补给点，开始驻留计时。</green>",
            "supply.arrived" to "<green>你已抵达补给点，累计驻留 <white><seconds></white> 秒。</green>",
            "supply.residence-actionbar" to "<yellow>坚持 <seconds> 秒后即可拿到补给</yellow>",
            "supply.skipped" to "<gray>上一份补给尚未领取，本次跳过。</gray>",

            "world.preparing" to "<gray>正在准备比赛世界……</gray>",
            "world.ready" to "<green>比赛世界已就绪。</green>",
            "world.failed" to "<red>比赛世界准备失败，请联系管理员。</red>",
            "world.regenerating" to "<gray>正在重新生成比赛世界……</gray>"
        )
    }
}
