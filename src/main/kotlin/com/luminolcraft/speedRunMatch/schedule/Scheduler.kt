package com.luminolcraft.speedRunMatch.schedule

import io.papermc.paper.threadedregions.scheduler.ScheduledTask
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.entity.Entity
import org.bukkit.plugin.Plugin
import java.util.concurrent.TimeUnit

/**
 * Folia 调度封装。禁止使用 BukkitScheduler。
 */
class Scheduler(private val plugin: Plugin) {

    fun global(task: () -> Unit) {
        Bukkit.getGlobalRegionScheduler().execute(plugin) { task() }
    }

    fun globalLater(delayTicks: Long, task: () -> Unit): ScheduledTask =
        Bukkit.getGlobalRegionScheduler().runDelayed(plugin, { task() }, delayTicks)

    fun globalTimer(delayTicks: Long, periodTicks: Long, task: () -> Unit): ScheduledTask =
        Bukkit.getGlobalRegionScheduler().runAtFixedRate(plugin, { task() }, delayTicks, periodTicks)

    fun region(location: Location, task: () -> Unit) {
        Bukkit.getRegionScheduler().execute(plugin, location) { task() }
    }

    fun regionLater(location: Location, delayTicks: Long, task: () -> Unit): ScheduledTask =
        Bukkit.getRegionScheduler().runDelayed(plugin, location, { task() }, delayTicks)

    fun regionTimer(location: Location, delayTicks: Long, periodTicks: Long, task: () -> Unit): ScheduledTask =
        Bukkit.getRegionScheduler().runAtFixedRate(plugin, location, { task() }, delayTicks, periodTicks)

    fun entity(entity: Entity, task: () -> Unit) {
        entity.scheduler.execute(plugin, task, null, 1L)
    }

    fun entityLater(entity: Entity, delayTicks: Long, task: () -> Unit) {
        entity.scheduler.runDelayed(plugin, { task() }, null, delayTicks)
    }

    /** 实体固定频率任务；task 拿到 ScheduledTask 以便自己 cancel。 */
    fun entityTimer(
        entity: Entity,
        delayTicks: Long,
        periodTicks: Long,
        task: (ScheduledTask) -> Unit
    ): ScheduledTask? = entity.scheduler.runAtFixedRate(plugin, { task(it) }, null, delayTicks, periodTicks)

    fun async(task: () -> Unit) {
        Bukkit.getAsyncScheduler().runNow(plugin) { task() }
    }

    fun asyncLater(delay: Long, unit: TimeUnit, task: () -> Unit): ScheduledTask =
        Bukkit.getAsyncScheduler().runDelayed(plugin, { task() }, delay, unit)

    fun asyncTimer(delay: Long, period: Long, unit: TimeUnit, task: () -> Unit): ScheduledTask =
        Bukkit.getAsyncScheduler().runAtFixedRate(plugin, { task() }, delay, period, unit)

    fun cancelAll() {
        Bukkit.getGlobalRegionScheduler().cancelTasks(plugin)
        Bukkit.getAsyncScheduler().cancelTasks(plugin)
    }
}
