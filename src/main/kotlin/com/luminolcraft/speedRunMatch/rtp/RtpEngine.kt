package com.luminolcraft.speedRunMatch.rtp

import com.luminolcraft.speedRunMatch.Main
import com.luminolcraft.speedRunMatch.config.Lang
import com.luminolcraft.speedRunMatch.config.Settings
import com.luminolcraft.speedRunMatch.game.PlayerState
import com.luminolcraft.speedRunMatch.schedule.Scheduler
import io.papermc.paper.threadedregions.scheduler.ScheduledTask
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.attribute.Attribute
import org.bukkit.entity.Player
import java.security.SecureRandom
import java.util.*
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.logging.Level
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 均匀圆盘候选 + 区块快照校验 + 批量兜底 + 传送/重生点。
 */
class RtpEngine(
    private val plugin: Main,
    private val settings: Settings,
    private val lang: Lang,
    private val scheduler: Scheduler
) {

    private val random = SecureRandom()

    /** 计算全部玩家位置；回调线程不保证。 */
    fun compute(world: World, players: List<Player>, onComplete: (Map<UUID, Location>) -> Unit) {
        if (players.isEmpty()) {
            onComplete(emptyMap())
            return
        }
        val randomizedPlayers = players.shuffled(random)
        val chosen = mutableListOf<Location>()
        val results = LinkedHashMap<UUID, Location>()
        val deadline = System.currentTimeMillis() + settings.rtp.timeoutMillis
        val progress = scheduler.globalTimer(1L, 20L) { // delayTicks > 0
            randomizedPlayers.forEach { player ->
                if (player.isOnline) player.sendActionBar(lang.component("rtp.computing"))
            }
        }

        fun next(index: Int) {
            if (index >= randomizedPlayers.size) {
                progress.cancel()
                onComplete(results)
                return
            }
            val player = randomizedPlayers[index]
            findLocation(world, chosen, deadline) { location ->
                val resolved = location ?: run {
                    plugin.logger.warning("玩家 ${player.name} 未找到合法传送位置，使用比赛世界出生点")
                    world.spawnLocation.clone()
                }
                chosen.add(resolved)
                results[player.uniqueId] = resolved
                next(index + 1)
            }
        }

        next(0)
    }

    /** 全部传送；每位玩家保证回调一次，onComplete 在 global region 执行。 */
    fun teleport(
        players: List<Player>,
        locations: Map<UUID, Location>,
        onPlayerSuccess: (Player) -> Unit,
        onComplete: (List<Player>) -> Unit
    ) {
        if (players.isEmpty()) {
            scheduler.global { onComplete(emptyList()) }
            return
        }
        val pending = AtomicInteger(players.size)
        val succeeded = Collections.synchronizedList(mutableListOf<Player>())

        fun oneDone(ok: Boolean, player: Player) {
            if (ok) {
                succeeded.add(player)
                onPlayerSuccess(player)
            }
            if (pending.decrementAndGet() == 0) scheduler.global { onComplete(succeeded) }
        }

        players.forEach { player ->
            val location = locations[player.uniqueId]
            if (location == null || plugin.playerManager.of(player).state != PlayerState.WAITING) {
                oneDone(false, player)
                return@forEach
            }
            teleportPlayer(player, location) { ok -> oneDone(ok, player) }
        }
    }

    /**
     * 单玩家传送：retired 覆盖“实体退休导致任务被丢弃”，20 秒兜底超时覆盖 teleportAsync 不回调。
     * 无论成功/失败/重试，callback 恰好执行一次。
     */
    private fun teleportPlayer(player: Player, location: Location, callback: (Boolean) -> Unit) {
        val done = AtomicBoolean(false)
        var timeoutTask: ScheduledTask? = null

        fun finish(ok: Boolean) {
            if (!done.compareAndSet(false, true)) return
            timeoutTask?.cancel()
            callback(ok)
        }

        fun attempt(retry: Boolean) {
            scheduler.entity(player, { finish(false) }) {
                if (!retry) preparePlayer(player)
                player.teleportAsync(location).whenComplete { ok, error ->
                    if (ok == true) {
                        scheduler.entity(player) { player.setRespawnLocation(location, true) }
                        finish(true)
                    } else if (!retry) {
                        attempt(true)
                    } else {
                        if (error != null) plugin.logger.log(Level.WARNING, "传送玩家 ${player.name} 失败", error)
                        finish(false)
                    }
                }
            }
        }

        timeoutTask = scheduler.globalLater(TELEPORT_TIMEOUT_TICKS) { finish(false) }
        attempt(false)
    }

    private fun preparePlayer(player: Player) {
        player.inventory.clear()
        player.activePotionEffects.forEach { player.removePotionEffect(it.type) }
        player.gameMode = GameMode.SURVIVAL
        player.foodLevel = 20
        player.saturation = 20f
        player.exhaustion = 0f
        player.fireTicks = 0
        player.fallDistance = 0f
        player.health = player.getAttribute(Attribute.MAX_HEALTH)?.value ?: 20.0
        player.setRespawnLocation(null, true)
    }

    private fun findLocation(world: World, chosen: List<Location>, deadline: Long, callback: (Location?) -> Unit) {
        strictPhase(world, chosen, deadline, 0) { strict ->
            if (strict != null) {
                callback(strict)
                return@strictPhase
            }
            relaxedPhase(world, chosen, deadline, 0, null) { relaxed ->
                if (relaxed != null) {
                    callback(relaxed)
                    return@relaxedPhase
                }
                outerPhase(world, chosen, deadline, settings.rtp.radius.toDouble(), null, 0, callback)
            }
        }
    }

    private fun strictPhase(
        world: World,
        chosen: List<Location>,
        deadline: Long,
        batch: Int,
        done: (Location?) -> Unit
    ) {
        if (System.currentTimeMillis() > deadline || batch >= settings.rtp.maxBatches) {
            done(null)
            return
        }
        checkBatch(world, diskCandidates(settings.rtp.radius), settings.rtp.minDistance.toDouble(), chosen)
            .whenComplete { valid, _ ->
                val first = valid?.firstOrNull()
                if (first != null) done(first) else strictPhase(world, chosen, deadline, batch + 1, done)
            }
    }

    private fun relaxedPhase(
        world: World,
        chosen: List<Location>,
        deadline: Long,
        batch: Int,
        best: Location?,
        done: (Location?) -> Unit
    ) {
        if (System.currentTimeMillis() > deadline || batch >= settings.rtp.maxBatches) {
            done(best)
            return
        }
        checkBatch(world, diskCandidates(settings.rtp.radius), settings.rtp.relaxedDistance.toDouble(), chosen)
            .whenComplete { valid, _ ->
                val ranked = (valid.orEmpty() + listOfNotNull(best))
                    .maxByOrNull { minDistanceTo(chosen, it.blockX, it.blockZ) }
                relaxedPhase(world, chosen, deadline, batch + 1, ranked, done)
            }
    }

    private fun outerPhase(
        world: World,
        chosen: List<Location>,
        deadline: Long,
        innerRadius: Double,
        fallback: Location?,
        depth: Int = 0,
        done: (Location?) -> Unit
    ) {
        if (System.currentTimeMillis() > deadline || innerRadius >= MAX_COORDINATE) {
            done(fallback)
            return
        }
        val step = settings.rtp.radius.toDouble().coerceAtLeast(1000.0)
        val outerRadius = (innerRadius + step).coerceAtMost(MAX_COORDINATE)
        val candidates = ringCandidates(innerRadius, outerRadius, settings.rtp.batchSize)
        checkBatch(world, candidates, settings.rtp.relaxedDistance.toDouble(), chosen).whenComplete { valid, _ ->
            val first = valid?.firstOrNull()
            if (first != null) {
                done(first)
            } else {
                val nextDepth = depth + 1
                val continuation = { outerPhase(world, chosen, deadline, outerRadius, fallback, nextDepth, done) }
                if (nextDepth % RECURSION_GUARD == 0) scheduler.async { continuation() } else continuation()
            }
        }
    }

    private fun checkBatch(
        world: World,
        candidates: List<Pair<Int, Int>>,
        minDistance: Double,
        chosen: List<Location>
    ): CompletableFuture<List<Location>> {
        val filtered = candidates.filter { minDistanceTo(chosen, it.first, it.second) >= minDistance }
        if (filtered.isEmpty()) return CompletableFuture.completedFuture(emptyList())

        val futures = filtered.map { [x, z] ->
            world.getChunkAtAsync(x shr 4, z shr 4, true)
                .thenApply { chunk -> validate(world, chunk.getChunkSnapshot(true, true, false), x, z) }
                .exceptionally { null }
        }
        return CompletableFuture.allOf(*futures.toTypedArray()).thenApply {
            futures.mapNotNull { future -> future.join() }
        }
    }

    private fun validate(world: World, snapshot: org.bukkit.ChunkSnapshot, x: Int, z: Int): Location? {
        val localX = x and 15
        val localZ = z and 15
        val y = snapshot.getHighestBlockYAt(localX, localZ)
        if (y <= world.minHeight || y + 2 >= world.maxHeight) return null

        val top = snapshot.getBlockType(localX, y, localZ)
        if (!top.isSolid || top in DANGEROUS_TOP) return null

        val feet = snapshot.getBlockType(localX, y + 1, localZ)
        val head = snapshot.getBlockType(localX, y + 2, localZ)
        if (feet.isSolid || feet in BLOCKED_SPACE) return null
        if (head.isSolid || head in BLOCKED_SPACE) return null

        val biome = snapshot.getBiome(localX, y, localZ)
        if (biome.key().value().lowercase() in settings.rtp.biomeBlacklist) return null

        return Location(world, x + 0.5, (y + 1).toDouble(), z + 0.5)
    }

    private fun diskCandidates(radius: Int): List<Pair<Int, Int>> =
        List(settings.rtp.batchSize) {
            val r = radius * sqrt(random.nextDouble())
            val theta = 2 * Math.PI * random.nextDouble()
            Pair((r * cos(theta)).toInt(), (r * sin(theta)).toInt())
        }

    private fun ringCandidates(inner: Double, outer: Double, count: Int): List<Pair<Int, Int>> =
        List(count) {
            val r = sqrt(inner * inner + random.nextDouble() * (outer * outer - inner * inner))
            val theta = 2 * Math.PI * random.nextDouble()
            Pair((r * cos(theta)).toInt(), (r * sin(theta)).toInt())
        }

    private fun minDistanceTo(chosen: List<Location>, x: Int, z: Int): Double {
        if (chosen.isEmpty()) return Double.MAX_VALUE
        return chosen.minOf { location ->
            val dx = location.blockX - x
            val dz = location.blockZ - z
            sqrt((dx * dx + dz * dz).toDouble())
        }
    }

    companion object {
        private const val MAX_COORDINATE = 29_999_984.0
        private const val TELEPORT_TIMEOUT_TICKS = 400L
        private const val RECURSION_GUARD = 16

        private val DANGEROUS_TOP = setOf(
            Material.WATER,
            Material.LAVA,
            Material.POWDER_SNOW,
            Material.FIRE,
            Material.SOUL_FIRE,
            Material.CACTUS,
            Material.MAGMA_BLOCK,
            Material.SWEET_BERRY_BUSH
        )

        private val BLOCKED_SPACE = setOf(
            Material.WATER,
            Material.LAVA,
            Material.POWDER_SNOW,
            Material.FIRE,
            Material.SOUL_FIRE,
            Material.CACTUS,
            Material.MAGMA_BLOCK
        )
    }
}
