package com.luminolcraft.speedRunMatch

import com.luminolcraft.speedRunMatch.config.Lang
import com.luminolcraft.speedRunMatch.config.Settings
import com.luminolcraft.speedRunMatch.data.Database
import com.luminolcraft.speedRunMatch.data.StatsRepository
import com.luminolcraft.speedRunMatch.schedule.Scheduler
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

    override fun onEnable() {
        instance = this

        settings = Settings(logger, File(dataFolder, "config.yml"))
        settings.reload()

        lang = Lang(logger, File(dataFolder, "lang.yml"))
        lang.reload()

        scheduler = Scheduler(this)

        database = Database(logger, settings.database, dataFolder)
        database.connect()

        statsRepository = StatsRepository(logger, database, Executor { task -> scheduler.async { task.run() } })
        statsRepository.init()

        logger.info("SpeedRunMatch 已启用（${settings.teams.size} 支队伍，数据库 ${settings.database.type}）")
    }

    override fun onDisable() {
        if (::scheduler.isInitialized) {
            scheduler.cancelAll()
        }
        if (::database.isInitialized) {
            database.close()
        }
    }
}
