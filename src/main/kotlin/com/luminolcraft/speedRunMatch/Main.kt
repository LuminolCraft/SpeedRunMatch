package com.luminolcraft.speedRunMatch

import com.luminolcraft.speedRunMatch.chat.ChatManager
import com.luminolcraft.speedRunMatch.command.SpeedRunCommand
import com.luminolcraft.speedRunMatch.config.Lang
import com.luminolcraft.speedRunMatch.config.Settings
import com.luminolcraft.speedRunMatch.data.Database
import com.luminolcraft.speedRunMatch.data.StatsRepository
import com.luminolcraft.speedRunMatch.event.ChatListener
import com.luminolcraft.speedRunMatch.event.EntityListener
import com.luminolcraft.speedRunMatch.event.InventoryListener
import com.luminolcraft.speedRunMatch.event.PlayerListener
import com.luminolcraft.speedRunMatch.event.WorldListener
import com.luminolcraft.speedRunMatch.game.MatchManager
import com.luminolcraft.speedRunMatch.game.PlayerManager
import com.luminolcraft.speedRunMatch.item.LobbyItems
import com.luminolcraft.speedRunMatch.item.StatsMenu
import com.luminolcraft.speedRunMatch.rtp.RtpEngine
import com.luminolcraft.speedRunMatch.schedule.Scheduler
import com.luminolcraft.speedRunMatch.supply.SupplyManager
import com.luminolcraft.speedRunMatch.team.PartyManager
import com.luminolcraft.speedRunMatch.team.TeamManager
import com.luminolcraft.speedRunMatch.world.WorldManager
import org.bukkit.plugin.java.JavaPlugin
import java.io.File
import java.util.concurrent.Executor

class Main : JavaPlugin() {

    companion object {
        lateinit var instance: Main
            private set
    }

    lateinit var settings: Settings
        private set
    lateinit var lang: Lang
        private set
    lateinit var scheduler: Scheduler
        private set
    lateinit var database: Database
        private set
    lateinit var statsRepository: StatsRepository
        private set
    lateinit var worldManager: WorldManager
        private set
    lateinit var teamManager: TeamManager
        private set
    lateinit var partyManager: PartyManager
        private set
    lateinit var lobbyItems: LobbyItems
        private set
    lateinit var statsMenu: StatsMenu
        private set
    lateinit var rtpEngine: RtpEngine
        private set
    lateinit var supplyManager: SupplyManager
        private set
    lateinit var playerManager: PlayerManager
        private set
    lateinit var matchManager: MatchManager
        private set

    override fun onEnable() {
        instance = this

        settings = Settings(logger, File(dataFolder, "config.yml"))
        settings.reload()

        lang = Lang(logger, File(dataFolder, "lang.yml"))
        lang.reload()

        scheduler = Scheduler(this)

        database = Database(logger, settings.database, dataFolder)
        database.connect()

        statsRepository = StatsRepository(logger, database) { task -> scheduler.async { task.run() } }
        statsRepository.init()

        worldManager = WorldManager(this, settings, lang, scheduler)
        teamManager = TeamManager(settings)
        partyManager = PartyManager(this, lang, scheduler, teamManager)
        lobbyItems = LobbyItems(this, settings, lang)
        statsMenu = StatsMenu(lang, scheduler, statsRepository, settings) { matchManager.phase }
        rtpEngine = RtpEngine(this, settings, lang, scheduler)
        playerManager = PlayerManager(this, settings, lang, scheduler, partyManager, lobbyItems)
        supplyManager = SupplyManager(this, settings, lang, scheduler, playerManager, worldManager)
        matchManager = MatchManager(
            this,
            settings,
            lang,
            scheduler,
            playerManager,
            teamManager,
            partyManager,
            rtpEngine,
            worldManager,
            statsRepository,
            supplyManager
        )
        val chatManager = ChatManager(settings, lang)

        partyManager.startInviteCleanup()
        server.pluginManager.registerEvents(
            PlayerListener(playerManager, matchManager, partyManager, lobbyItems, statsMenu, lang, scheduler),
            this
        )
        server.pluginManager.registerEvents(InventoryListener(playerManager, lobbyItems, settings), this)
        server.pluginManager.registerEvents(WorldListener(playerManager, worldManager, settings, lang), this)
        server.pluginManager.registerEvents(EntityListener(matchManager), this)
        server.pluginManager.registerEvents(ChatListener(chatManager, playerManager), this)

        getCommand("speedrun")?.let { command ->
            val executor = SpeedRunCommand(this)
            command.setExecutor(executor)
            command.tabCompleter = executor
        }

        worldManager.prepare { ready -> matchManager.onWorldsPrepared(ready) }

        logger.info("SpeedRunMatch 已启用（${settings.teams.size} 支队伍，数据库 ${settings.database.type}）")
    }

    override fun onDisable() {
        // 1. 停掉本插件拥有的全部定时任务（region/entity 不会被 Folia 自动取消）
        if (::matchManager.isInitialized) {
            matchManager.shutdown()
        }
        // 2. 等在途写库完成，必须早于 cancelAll，否则排队的 async 任务被丢弃
        if (::statsRepository.isInitialized) {
            statsRepository.awaitPending(5000)
        }
        // 3. 取消 global/async 任务
        if (::scheduler.isInitialized) {
            scheduler.cancelAll()
        }
        // 4. 关闭连接池
        if (::database.isInitialized) {
            database.close()
        }
    }
}
