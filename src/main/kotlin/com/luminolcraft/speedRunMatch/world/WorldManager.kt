package com.luminolcraft.speedRunMatch.world

import com.luminolcraft.speedRunMatch.Main
import com.luminolcraft.speedRunMatch.config.Lang
import com.luminolcraft.speedRunMatch.config.Settings
import com.luminolcraft.speedRunMatch.schedule.Scheduler
import net.kyori.adventure.key.Key
import net.thenextlvl.worlds.Dimension
import net.thenextlvl.worlds.Level
import net.thenextlvl.worlds.WorldsAccess
import io.papermc.paper.threadedregions.scheduler.ScheduledTask
import org.bukkit.Bukkit
import org.bukkit.NamespacedKey
import org.bukkit.World
import java.security.SecureRandom
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.logging.Level as LogLevel

/**
 * 三个比赛世界同种子创建/重生成。世界引用保存为 World 对象，不用名称比较。
 */
class WorldManager(
    private val plugin: Main,
    private val settings: Settings,
    private val lang: Lang,
    private val scheduler: Scheduler
) {

    @Volatile
    var overworld: World? = null
        private set

    @Volatile
    var netherWorld: World? = null
        private set

    @Volatile
    var endWorld: World? = null
        private set

    val isReady: Boolean
        get() = overworld != null && netherWorld != null && endWorld != null

    private val random = SecureRandom()
    private val preparing = AtomicBoolean(false)
    private val retryCount = AtomicInteger(0)
    private var retryTask: ScheduledTask? = null

    private data class Target(val name: String, val key: NamespacedKey, val dimension: Dimension)

    fun prepare(onComplete: (Boolean) -> Unit) {
        doPrepare(onComplete)
    }

    /** /sr reload 且当前 PREPARING 时调用：清零重试计数并立即再试。 */
    fun retryNow(onComplete: (Boolean) -> Unit) {
        retryCount.set(0)
        retryTask?.cancel()
        retryTask = null
        doPrepare(onComplete)
    }

    private fun doPrepare(onComplete: (Boolean) -> Unit) {
        if (!preparing.compareAndSet(false, true)) {
            return
        }
        val seed = random.nextLong()
        plugin.logger.info("准备比赛世界，三世界共用种子: $seed")

        val targets = listOf(
            Target("match", settings.worldKeys.match, Dimension.OVERWORLD),
            Target("match_nether", settings.worldKeys.nether, Dimension.THE_NETHER),
            Target("match_the_end", settings.worldKeys.end, Dimension.THE_END)
        )
        val worlds = HashMap<String, World>()
        var failed = false

        // 顺序链：任何一步失败后跳过剩余世界，不再递归
        var chain = CompletableFuture.completedFuture(Unit)
        for (target in targets) {
            chain = chain.thenCompose {
                if (failed) {
                    CompletableFuture.completedFuture(Unit)
                } else {
                    prepareTarget(target, seed).thenApply { world ->
                        if (world == null) failed = true else worlds[target.name] = world
                    }
                }
            }
        }

        chain.whenComplete { _, error ->
            preparing.set(false)
            if (error != null) {
                plugin.logger.log(LogLevel.SEVERE, "准备比赛世界失败", error)
            }
            val ok = error == null && !failed
            if (ok) {
                retryCount.set(0)
                overworld = worlds["match"]
                netherWorld = worlds["match_nether"]
                endWorld = worlds["match_the_end"]
                scheduler.global { onComplete(true) }
                return@whenComplete
            }

            val attempt = retryCount.incrementAndGet()
            if (attempt <= MAX_RETRIES) {
                plugin.logger.warning("比赛世界准备失败，将在 30 秒后进行第 $attempt/$MAX_RETRIES 次自动重试")
                retryTask = scheduler.globalLater(RETRY_DELAY_TICKS) {
                    retryTask = null
                    doPrepare(onComplete)
                }
            } else {
                plugin.logger.severe("比赛世界准备失败，已达 $MAX_RETRIES 次自动重试上限，等待 /sr reload 重试")
                scheduler.global {
                    Bukkit.getOnlinePlayers()
                        .filter { it.hasPermission("speedrunmatch.admin") }
                        .forEach { lang.send(it, "world.failed") }
                    onComplete(false)
                }
            }
        }
    }

    private fun prepareTarget(target: Target, seed: Long): CompletableFuture<World?> {
        val existing = Bukkit.getWorld(target.key.toAdventure()) ?: return createWorld(target, seed)

        return regenerate(existing, seed).thenCompose { first ->
            if (first != null) {
                CompletableFuture.completedFuture(first)
            } else {
                plugin.logger.warning("世界 ${existing.key().asString()} 重生成失败，重试一次")
                regenerate(existing, seed).thenCompose { second ->
                    if (second != null) {
                        CompletableFuture.completedFuture(second)
                    } else {
                        plugin.logger.warning("世界 ${existing.key().asString()} 重生成再次失败，改为删除后重建")
                        deleteAndCreate(existing, target, seed)
                    }
                }
            }
        }
    }

    private fun regenerate(world: World, seed: Long): CompletableFuture<World?> =
        WorldsAccess.access().regenerate(world) { it.seed(seed) }
            .handle { regenerated, error ->
                if (error != null) {
                    plugin.logger.log(LogLevel.WARNING, "重生成世界 ${world.key().asString()} 失败", error)
                }
                regenerated.takeIf { error == null }
            }

    private fun deleteAndCreate(world: World, target: Target, seed: Long): CompletableFuture<World?> =
        WorldsAccess.access().delete(world)
            .handle { deleted, error ->
                if (error != null) {
                    plugin.logger.log(LogLevel.SEVERE, "删除世界 ${world.key().asString()} 失败", error)
                    false
                } else {
                    deleted
                }
            }
            .thenCompose { deleted ->
                if (deleted) createWorld(target, seed) else CompletableFuture.completedFuture(null)
            }

    private fun createWorld(target: Target, seed: Long): CompletableFuture<World?> {
        val key = target.key.toAdventure()
        val level = Level.builder(key).dimension(target.dimension).seed(seed).build()
        return level.create().handle { world, error ->
            if (world == null) {
                plugin.logger.log(LogLevel.SEVERE, "创建比赛世界 ${key.asString()} 失败", error)
                null
            } else {
                runCatching { WorldsAccess.access().worldRegistry.register(level, true) }.onFailure {
                    plugin.logger.log(LogLevel.WARNING, "注册比赛世界 ${key.asString()} 失败", it)
                }
                world
            }
        }
    }

    private fun NamespacedKey.toAdventure(): Key = Key.key(namespace, key)

    companion object {
        private const val MAX_RETRIES = 3
        private const val RETRY_DELAY_TICKS = 600L
    }
}
