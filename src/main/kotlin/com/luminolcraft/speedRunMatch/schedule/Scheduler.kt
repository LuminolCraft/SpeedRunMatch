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
        if (!plugin.isEnabled) return
        Bukkit.getGlobalRegionScheduler().execute(plugin) { task() }
    }

    /** Folia 要求 tick 参数 > 0：<= 0 统一修正为 1L。 */
    fun globalLater(delayTicks: Long, task: () -> Unit): ScheduledTask =
        Bukkit.getGlobalRegionScheduler().runDelayed(plugin, { task() }, delayTicks.coerceAtLeast(1L))

    fun globalTimer(delayTicks: Long, periodTicks: Long, task: () -> Unit): ScheduledTask =
        Bukkit.getGlobalRegionScheduler().runAtFixedRate(
            plugin,
            { task() },
            delayTicks.coerceAtLeast(1L),
            periodTicks.coerceAtLeast(1L)
        )

    fun region(location: Location, task: () -> Unit) {
        if (!plugin.isEnabled) return
        Bukkit.getRegionScheduler().execute(plugin, location) { task() }
    }

    fun regionLater(location: Location, delayTicks: Long, task: () -> Unit): ScheduledTask =
        Bukkit.getRegionScheduler().runDelayed(
            plugin,
            location,
            { task() },
            delayTicks.coerceAtLeast(1L)
        )

    fun regionTimer(location: Location, delayTicks: Long, periodTicks: Long, task: () -> Unit): ScheduledTask =
        Bukkit.getRegionScheduler().runAtFixedRate(
            plugin,
            location,
            { task() },
            delayTicks.coerceAtLeast(1L),
            periodTicks.coerceAtLeast(1L)
        )

    fun entity(entity: Entity, task: () -> Unit) {
        entity(entity, null, task)
    }

    /** retired 回调在实体退休（玩家退出/实体移除）导致任务被丢弃时执行。 */
    fun entity(entity: Entity, onRetired: (() -> Unit)?, task: () -> Unit) {
        if (!plugin.isEnabled) return
        entity.scheduler.execute(plugin, task, onRetired, 1L)
    }

    fun entityLater(entity: Entity, delayTicks: Long, task: () -> Unit) {
        if (!plugin.isEnabled) return
        entity.scheduler.runDelayed(plugin, { task() }, null, delayTicks.coerceAtLeast(1L))
    }

    /** 实体固定频率任务；task 拿到 ScheduledTask 以便自己 cancel。 */
    fun entityTimer(
        entity: Entity,
        delayTicks: Long,
        periodTicks: Long,
        task: (ScheduledTask) -> Unit
    ): ScheduledTask? {
        if (!plugin.isEnabled) return null
        return entity.scheduler.runAtFixedRate(
            plugin,
            { task(it) },
            null,
            delayTicks.coerceAtLeast(1L),
            periodTicks.coerceAtLeast(1L)
        )
    }

    fun async(task: () -> Unit) {
        if (!plugin.isEnabled) return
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
