package com.luminolcraft.speedRunMatch.supply

import com.luminolcraft.speedRunMatch.Main
import com.luminolcraft.speedRunMatch.config.Lang
import com.luminolcraft.speedRunMatch.config.Settings
import com.luminolcraft.speedRunMatch.game.PlayerManager
import com.luminolcraft.speedRunMatch.game.PlayerState
import com.luminolcraft.speedRunMatch.schedule.Scheduler
import com.luminolcraft.speedRunMatch.world.WorldManager
import io.papermc.paper.threadedregions.scheduler.ScheduledTask
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import org.bukkit.*
import org.bukkit.attribute.Attribute
import org.bukkit.entity.ArmorStand
import org.bukkit.inventory.ItemStack
import java.security.SecureRandom
import java.util.*

/**
 * 20 分钟补给：选区、盔甲架 waypoint、粒子、驻留计时、奖励与清理。
 */
class SupplyManager(
    private val plugin: Main,
    private val settings: Settings,
    private val lang: Lang,
    private val scheduler: Scheduler,
    private val playerManager: PlayerManager,
    private val worldManager: WorldManager
) {

    private class ActiveSupply(
        val world: World,
        val location: Location,
        val armorStand: ArmorStand,
        val chunk: Chunk,
        val particleTask: ScheduledTask,
        val residenceTask: ScheduledTask
    ) {
        val residence = mutableMapOf<UUID, Int>()
        val announced = mutableSetOf<UUID>()
        var firstEntrant = false
    }

    private var spawnTask: ScheduledTask? = null

    @Volatile
    private var active: ActiveSupply? = null

    private val random = SecureRandom()

    /** 进入 GAMING 后首刷并循环。 */
    fun start() {
        stop()
        val interval = settings.supply.intervalTicks
        spawnTask = scheduler.globalTimer(interval, interval) { spawnSupply() }
    }

    /** 比赛结束：停掉调度并兜底清理未领取的补给。 */
    fun stop() {
        spawnTask?.cancel()
        spawnTask = null
        active?.let { cleanup(it) }
    }

    private fun spawnSupply() {
        if (!plugin.isEnabled) return
        if (active != null) {
            plugin.logger.info("已有未领取的补给，本次跳过")
            broadcastToMatch("supply.skipped")
            return
        }
        val world = worldManager.overworld ?: return
        val players = Bukkit.getOnlinePlayers().filter {
            playerManager.of(it).state == PlayerState.GAMING && it.world.key().asString() == world.key().asString()
        }
        if (players.isEmpty()) return

        val selected = players.shuffled().take(SupplyGeometry.pickCount(players.size))
        (val x, val z) = SupplyGeometry.enclosing(players.map { it.location.x to it.location.z })
        (val x1 = x, val z1 = z) = SupplyGeometry.enclosing(selected.map { it.location.x to it.location.z })
        val baseX = (x + x1) / 2.0
        val baseZ = (z + z1) / 2.0
        val fallback = selected.first().location.clone()

        findGround(world, baseX, baseZ, 0, fallback) { location -> createSupply(world, location) }
    }

    private fun findGround(
        world: World,
        baseX: Double,
        baseZ: Double,
        attempt: Int,
        fallback: Location,
        done: (Location) -> Unit
    ) {
        if (attempt > settings.supply.offsetRetries) {
            plugin.logger.warning("补给点 $attempt 次偏移均无效，退回被选玩家位置")
            done(fallback)
            return
        }
        val x = (baseX + offset()).toInt()
        val z = (baseZ + offset()).toInt()
        if (!plugin.isEnabled) return
        world.getChunkAtAsync(x shr 4, z shr 4, true).whenComplete { chunk, _ ->
            if (!plugin.isEnabled) return@whenComplete
            val snapshot = chunk?.getChunkSnapshot(true, true, false)
            val safe = snapshot?.let { safeGround(world, it, x, z) }
            if (safe != null) done(safe) else findGround(world, baseX, baseZ, attempt + 1, fallback, done)
        }
    }

    private fun offset(): Double = (random.nextDouble() * 2.0 - 1.0) * settings.supply.offsetRange

    private fun safeGround(world: World, snapshot: ChunkSnapshot, x: Int, z: Int): Location? {
        val localX = x and 15
        val localZ = z and 15
        val y = snapshot.getHighestBlockYAt(localX, localZ)
        val top = snapshot.getBlockType(localX, y, localZ)
        if (!top.isSolid || top in DANGEROUS_TOP) return null
        val feet = snapshot.getBlockType(localX, y + 1, localZ)
        val head = snapshot.getBlockType(localX, y + 2, localZ)
        if (feet.isSolid || feet in BLOCKED_SPACE) return null
        if (head.isSolid || head in BLOCKED_SPACE) return null
        return Location(world, x + 0.5, (y + 1).toDouble(), z + 0.5)
    }

    private fun createSupply(world: World, location: Location) {
        scheduler.region(location) {
            if (!plugin.isEnabled) return@region
            runCatching {
                val chunk = location.chunk
                chunk.addPluginChunkTicket(plugin)
                val stand = world.spawn(location, ArmorStand::class.java) { armorStand ->
                    armorStand.isInvisible = true
                    armorStand.isInvulnerable = true
                    armorStand.isMarker = true
                    armorStand.setGravity(false)
                    armorStand.isSmall = true
                    armorStand.setBasePlate(false)
                    armorStand.waypointColor = Color.BLUE
                    armorStand.getAttribute(Attribute.WAYPOINT_TRANSMIT_RANGE)?.baseValue = WAYPOINT_TRANSMIT_RANGE
                }

                val particleLocation = location.clone().add(0.0, 0.5, 0.0)
                val particleTask = scheduler.regionTimer(location, 1L, 1L) { // delayTicks > 0
                    // 每 tick 随机相位旋转 64 点圆圈，逐点单粒子形成完整光圈
                    val phase = random.nextDouble() * Math.PI * 2
                    val y = particleLocation.y
                    for ([dx, dz] in SupplyGeometry.ringPoints(settings.supply.radius, PARTICLE_RING_POINTS, phase)) {
                        world.spawnParticle(
                            settings.supply.particle,
                            particleLocation.x + dx,
                            y,
                            particleLocation.z + dz,
                            1,
                            0.0,
                            0.0,
                            0.0,
                            0.0
                        )
                    }
                }
                val residenceTask = scheduler.regionTimer(location, 20L, 20L) { tickResidence() }

                active = ActiveSupply(world, location, stand, chunk, particleTask, residenceTask)
                broadcastToMatch(
                    "supply.spawned",
                    Placeholder.unparsed("x", location.blockX.toString()),
                    Placeholder.unparsed("y", location.blockY.toString()),
                    Placeholder.unparsed("z", location.blockZ.toString())
                )
            }.onFailure {
                plugin.logger.log(java.util.logging.Level.WARNING, "创建补给失败", it)
                location.chunk.removePluginChunkTicket(plugin)
            }
        }
    }

    /** 每秒结算一次驻留：首次进入变红并广播一次，累计满 30 秒发奖。 */
    private fun tickResidence() {
        val supply = active ?: return
        val nearby = supply.world.getNearbyPlayers(supply.location, settings.supply.radius)
        for (player in nearby) {
            if (playerManager.of(player).state != PlayerState.GAMING) continue

            if (supply.announced.add(player.uniqueId)) {
                if (!supply.firstEntrant) {
                    supply.firstEntrant = true
                    supply.armorStand.waypointColor = Color.RED
                    broadcastToMatch("supply.entered", Placeholder.component("player", Component.text(player.name)))
                }
                lang.send(
                    player,
                    "supply.arrived",
                    Placeholder.unparsed("seconds", (supply.residence[player.uniqueId] ?: 0).toString())
                )
            }

            val seconds = (supply.residence[player.uniqueId] ?: 0) + 1
            supply.residence[player.uniqueId] = seconds
            val remaining = settings.supply.residenceSeconds - seconds
            if (remaining > 0) {
                // region 线程不直接操作玩家：ActionBar 与音效统一 hop 到 entity 线程
                scheduler.entity(player) {
                    player.sendActionBar(
                        lang.component("supply.residence-actionbar", Placeholder.unparsed("seconds", remaining.toString()))
                    )
                    if (remaining in 1..5) {
                        player.playSound(player.location, Sound.BLOCK_DISPENSER_LAUNCH, 1.0f, 1.0f)
                    }
                }
                continue
            }
            if (seconds >= settings.supply.residenceSeconds) {
                val count = if (settings.supply.maxItems <= settings.supply.minItems) {
                    settings.supply.minItems
                } else {
                    settings.supply.minItems + random.nextInt(settings.supply.maxItems - settings.supply.minItems + 1)
                }
                val pool = settings.supply.items.map { (val material, val weight) -> material to weight }
                val pickRandom = kotlin.random.Random(random.nextLong())
                val items = List(count) { SupplyGeometry.weightedPick(pool, pickRandom) }
                    .filterNotNull()
                    .map { ItemStack(it) }

                scheduler.entity(player) {
                    for (item in items) {
                        val leftover = player.inventory.addItem(item)
                        leftover.values.forEach { player.world.dropItemNaturally(player.location, it) }
                    }
                }

                broadcastToMatch("supply.claimed", Placeholder.component("player", Component.text(player.name)))
                cleanup(supply)

                return
            }
        }
    }

    private fun cleanup(supply: ActiveSupply) {
        if (active !== supply) return
        active = null
        supply.particleTask.cancel()
        supply.residenceTask.cancel()
        scheduler.entity(supply.armorStand) { supply.armorStand.remove() }
        scheduler.region(supply.location) { supply.chunk.removePluginChunkTicket(plugin) }
    }

    private fun broadcastToMatch(key: String, vararg placeholders: TagResolver) {
        Bukkit.getOnlinePlayers()
            .filter {
                val state = playerManager.of(it).state
                state == PlayerState.GAMING || state == PlayerState.WATCHING
            }
            .forEach { lang.send(it, key, *placeholders) }
    }

    companion object {
        private const val WAYPOINT_TRANSMIT_RANGE = 100000.0
        private const val PARTICLE_RING_POINTS = 64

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
