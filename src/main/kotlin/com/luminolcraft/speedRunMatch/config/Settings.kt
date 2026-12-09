package com.luminolcraft.speedRunMatch.config

import com.luminolcraft.speedRunMatch.data.DatabaseConfig
import com.luminolcraft.speedRunMatch.data.DbType
import com.luminolcraft.speedRunMatch.data.MysqlConfig
import org.bukkit.Color
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Particle
import org.bukkit.configuration.file.YamlConfiguration
import java.io.File
import java.util.*
import java.util.logging.Logger

data class TeamSettings(val id: String, val name: String, val color: String)

data class CountdownSettings(val minReachedSeconds: Int, val maxReachedSeconds: Int)

/** 大厅物品槽位，全部 0-based。 */
data class ItemSlots(
    val lobbyCompass: Int,
    val lobbyFeather: Int,
    val menuJoin: Int,
    val menuStats: Int
)

data class RtpSettings(
    val radius: Int,
    val minDistance: Int,
    val relaxedDistance: Int,
    val batchSize: Int,
    val maxBatches: Int,
    val timeoutMillis: Long,
    val biomeBlacklist: Set<String>
)

data class SupplyItemEntry(val material: Material, val weight: Double)

data class SupplySettings(
    val intervalTicks: Long,
    val minItems: Int,
    val maxItems: Int,
    val radius: Double,
    val residenceSeconds: Int,
    val offsetRange: Int,
    val offsetRetries: Int,
    val particle: Particle,
    val waypointColor: Color,
    val items: List<SupplyItemEntry>
)

data class WorldKeys(
    val match: NamespacedKey,
    val nether: NamespacedKey,
    val end: NamespacedKey
)

data class TeleportLocation(
    val world: String,
    val x: Int,
    val y: Int,
    val z: Int,
    val yaw: Float,
    val pitch: Float
)

data class WaitingLocation(
    val world: String,
    val x: Int,
    val y: Int,
    val z: Int,
    val yaw: Float,
    val pitch: Float
)

enum class DisconnectBehavior { REJOIN, SPECTATE }

/**
 * config.yml 生成、读取与校验。
 * 首次启动按代码内置默认值生成文件；非法值回退默认值并记录日志，不抛异常。
 */
class Settings(private val logger: Logger, private val configFile: File) {

    private var config = YamlConfiguration()

    var minPlayers: Int = 0
        private set
    var maxPlayers: Int = 0
        private set
    lateinit var disconnectBehavior: DisconnectBehavior
        private set
    var endSafeSeconds: Int = 0
        private set
    lateinit var countdown: CountdownSettings
        private set
    lateinit var teams: List<TeamSettings>
        private set

    /** 队伍数不足 4 时为 false，禁止开局。 */
    var teamsValid: Boolean = false
        private set

    lateinit var itemSlots: ItemSlots
        private set
    lateinit var rtp: RtpSettings
        private set
    lateinit var supply: SupplySettings
        private set
    lateinit var worldKeys: WorldKeys
        private set
    lateinit var teleportLocation: TeleportLocation
        private set

    /** 等待区位置；任一字段缺失/非法时为 null，加入队列时不传送。 */
    var waitingLocation: WaitingLocation? = null
        private set
    lateinit var database: DatabaseConfig
        private set

    fun reload() {
        initConfig()
        load()
    }

    /** /sr setlocation：把 sender 的整数坐标写回 teleport-location 并重载。 */
    fun updateTeleportLocation(world: String, x: Int, y: Int, z: Int, yaw: Float, pitch: Float) {
        val fileConfig = YamlConfiguration.loadConfiguration(configFile)
        fileConfig.set("teleport-location.world", world)
        fileConfig.set("teleport-location.x", x)
        fileConfig.set("teleport-location.y", y)
        fileConfig.set("teleport-location.z", z)
        fileConfig.set("teleport-location.yaw", yaw.toDouble())
        fileConfig.set("teleport-location.pitch", pitch.toDouble())
        fileConfig.save(configFile)
        reload()
    }

    /** /sr setw：把 sender 的等待区位置写回 waiting-location 并重载。 */
    fun updateWaitingLocation(world: String, x: Int, y: Int, z: Int, yaw: Float, pitch: Float) {
        val fileConfig = YamlConfiguration.loadConfiguration(configFile)
        fileConfig.set("waiting-location.world", world)
        fileConfig.set("waiting-location.x", x)
        fileConfig.set("waiting-location.y", y)
        fileConfig.set("waiting-location.z", z)
        fileConfig.set("waiting-location.yaw", yaw.toDouble())
        fileConfig.set("waiting-location.pitch", pitch.toDouble())
        fileConfig.save(configFile)
        reload()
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
        changed = ensureInt("min-players", DEFAULT_MIN_PLAYERS, COMMENT_MIN_PLAYERS) || changed
        changed = ensureInt("max-players", DEFAULT_MAX_PLAYERS, COMMENT_MAX_PLAYERS) || changed
        changed = ensureString(
            "gaming-disconnect",
            DisconnectBehavior.REJOIN.name.lowercase(),
            COMMENT_DISCONNECT
        ) || changed
        changed = ensureInt("end-safe-seconds", DEFAULT_END_SAFE_SECONDS, COMMENT_END_SAFE) || changed

        changed = ensureInt(
            "countdown.min-reached-seconds",
            DEFAULT_COUNTDOWN_MIN_REACHED,
            COMMENT_COUNTDOWN
        ) || changed
        changed = ensureInt("countdown.max-reached-seconds", DEFAULT_COUNTDOWN_MAX_REACHED, emptyList()) || changed

        if (config.getConfigurationSection("teams") == null) {
            DEFAULT_TEAMS.forEachIndexed { index, (val id, val name, val color) ->
                changed = ensureString(
                    "teams.$id.name",
                    name,
                    if (index == 0) COMMENT_TEAMS else emptyList()
                ) || changed
                changed = ensureString("teams.$id.color", color, emptyList()) || changed
            }
        }

        changed = ensureInt("items.lobby-compass-slot", DEFAULT_COMPASS_SLOT, COMMENT_ITEM_SLOTS) || changed
        changed = ensureInt("items.lobby-feather-slot", DEFAULT_FEATHER_SLOT, emptyList()) || changed
        changed = ensureInt("items.menu-join-slot", DEFAULT_MENU_JOIN_SLOT, emptyList()) || changed
        changed = ensureInt("items.menu-stats-slot", DEFAULT_MENU_STATS_SLOT, emptyList()) || changed

        changed = ensureInt("rtp.radius", DEFAULT_RTP_RADIUS, COMMENT_RTP) || changed
        changed = ensureInt("rtp.min-distance", DEFAULT_RTP_MIN_DISTANCE, emptyList()) || changed
        changed = ensureInt("rtp.relaxed-distance", DEFAULT_RTP_RELAXED_DISTANCE, emptyList()) || changed
        changed = ensureInt("rtp.batch-size", DEFAULT_RTP_BATCH_SIZE, emptyList()) || changed
        changed = ensureInt("rtp.max-batches", DEFAULT_RTP_MAX_BATCHES, emptyList()) || changed
        changed = ensureInt("rtp.timeout-seconds", DEFAULT_RTP_TIMEOUT_SECONDS, emptyList()) || changed
        changed = ensureList("rtp.biome-blacklist", DEFAULT_BIOME_BLACKLIST.toList(), COMMENT_BIOMES) || changed

        changed = ensureInt("supply.interval-minutes", DEFAULT_SUPPLY_INTERVAL_MINUTES, COMMENT_SUPPLY) || changed
        changed = ensureInt("supply.min-items", DEFAULT_SUPPLY_MIN_ITEMS, emptyList()) || changed
        changed = ensureInt("supply.max-items", DEFAULT_SUPPLY_MAX_ITEMS, emptyList()) || changed
        changed = ensureDouble("supply.radius", DEFAULT_SUPPLY_RADIUS, emptyList()) || changed
        changed = ensureInt("supply.residence-seconds", DEFAULT_SUPPLY_RESIDENCE_SECONDS, emptyList()) || changed
        changed = ensureInt("supply.offset-range", DEFAULT_SUPPLY_OFFSET_RANGE, emptyList()) || changed
        changed = ensureInt("supply.offset-retries", DEFAULT_SUPPLY_OFFSET_RETRIES, emptyList()) || changed
        changed = ensureString("supply.particle", DEFAULT_SUPPLY_PARTICLE.name, emptyList()) || changed
        changed = ensureString("supply.waypoint-color", DEFAULT_WAYPOINT_COLOR_NAME, COMMENT_WAYPOINT) || changed
        if (config.getConfigurationSection("supply.items") == null) {
            DEFAULT_SUPPLY_ITEMS.forEach { (val material, val weight) ->
                changed = ensureDouble(
                    "supply.items.${material.name}",
                    weight,
                    COMMENT_SUPPLY_ITEMS
                ) || changed
            }
        }

        changed = ensureString("worlds.namespace", DEFAULT_WORLD_NAMESPACE, COMMENT_WORLDS) || changed
        changed = ensureString("worlds.match", DEFAULT_MATCH_WORLD, emptyList()) || changed
        changed = ensureString("worlds.nether", DEFAULT_NETHER_WORLD, emptyList()) || changed
        changed = ensureString("worlds.end", DEFAULT_END_WORLD, emptyList()) || changed

        changed = ensureString("teleport-location.world", DEFAULT_LOBBY_WORLD, COMMENT_TELEPORT) || changed
        changed = ensureInt("teleport-location.x", 0, emptyList()) || changed
        changed = ensureInt("teleport-location.y", DEFAULT_LOCATION_Y, emptyList()) || changed
        changed = ensureInt("teleport-location.z", 0, emptyList()) || changed
        changed = ensureDouble("teleport-location.yaw", 0.0, emptyList()) || changed
        changed = ensureDouble("teleport-location.pitch", 0.0, emptyList()) || changed

        changed = ensureString("waiting-location.world", DEFAULT_LOBBY_WORLD, COMMENT_WAITING) || changed
        changed = ensureInt("waiting-location.x", 0, emptyList()) || changed
        changed = ensureInt("waiting-location.y", DEFAULT_LOCATION_Y, emptyList()) || changed
        changed = ensureInt("waiting-location.z", 0, emptyList()) || changed
        changed = ensureDouble("waiting-location.yaw", 0.0, emptyList()) || changed
        changed = ensureDouble("waiting-location.pitch", 0.0, emptyList()) || changed

        changed = ensureString("database.type", "sqlite", COMMENT_DATABASE) || changed
        changed = ensureString("database.table", DEFAULT_TABLE, emptyList()) || changed
        changed = ensureString("database.sqlite.file", DEFAULT_SQLITE_FILE, emptyList()) || changed
        changed = ensureString("database.mysql.host", DEFAULT_MYSQL_HOST, COMMENT_MYSQL) || changed
        changed = ensureInt("database.mysql.port", DEFAULT_MYSQL_PORT, emptyList()) || changed
        changed = ensureString("database.mysql.database", DEFAULT_MYSQL_DATABASE, emptyList()) || changed
        changed = ensureString("database.mysql.username", DEFAULT_MYSQL_USERNAME, emptyList()) || changed
        changed = ensureString("database.mysql.password", "", emptyList()) || changed
        changed = ensureInt("database.mysql.pool-size", DEFAULT_MYSQL_POOL_SIZE, emptyList()) || changed
        changed = ensureString(
            "database.mysql.properties.useSSL",
            "false",
            COMMENT_MYSQL_PROPERTIES
        ) || changed
        changed = ensureString("database.mysql.properties.characterEncoding", "utf8", emptyList()) || changed

        if (changed) {
            runCatching { config.save(configFile) }.onFailure {
                logger.warning("保存 ${configFile.name} 失败: ${it.message}")
            }
        }
    }

    private fun ensureString(path: String, default: String, comment: List<String>): Boolean {
        if (config.get(path) != null && config.isString(path)) return false
        config.set(path, default)
        if (comment.isNotEmpty()) config.setComments(path, comment)
        return true
    }

    private fun ensureInt(path: String, default: Int, comment: List<String>): Boolean {
        if (config.get(path) != null && config.isInt(path)) return false
        config.set(path, default)
        if (comment.isNotEmpty()) config.setComments(path, comment)
        return true
    }

    private fun ensureDouble(path: String, default: Double, comment: List<String>): Boolean {
        if (config.get(path) != null && config.isDouble(path)) return false
        config.set(path, default)
        if (comment.isNotEmpty()) config.setComments(path, comment)
        return true
    }

    private fun ensureList(path: String, default: List<String>, comment: List<String>): Boolean {
        if (config.get(path) != null && config.isList(path)) return false
        config.set(path, default)
        if (comment.isNotEmpty()) config.setComments(path, comment)
        return true
    }

    private fun load() {
        val min = loadInt("min-players", DEFAULT_MIN_PLAYERS, 1..64)
        val max = loadInt("max-players", DEFAULT_MAX_PLAYERS, 1..100)
        if (max < min) {
            warnFallback("max-players", max, DEFAULT_MAX_PLAYERS)
            minPlayers = DEFAULT_MIN_PLAYERS
            maxPlayers = DEFAULT_MAX_PLAYERS
        } else {
            minPlayers = min
            maxPlayers = max
        }

        disconnectBehavior = when (config.getString("gaming-disconnect")?.trim()?.lowercase(Locale.ROOT)) {
            "spectate" -> DisconnectBehavior.SPECTATE
            else -> {
                val raw = config.getString("gaming-disconnect")
                if (raw != null && raw.trim().lowercase(Locale.ROOT) != "rejoin") {
                    warnFallback("gaming-disconnect", raw, "rejoin")
                }
                DisconnectBehavior.REJOIN
            }
        }

        endSafeSeconds = loadInt("end-safe-seconds", DEFAULT_END_SAFE_SECONDS, 0..3600)

        countdown = CountdownSettings(
            loadInt("countdown.min-reached-seconds", DEFAULT_COUNTDOWN_MIN_REACHED, 1..3600),
            loadInt("countdown.max-reached-seconds", DEFAULT_COUNTDOWN_MAX_REACHED, 1..3600)
        )

        teams = loadTeams()
        teamsValid = teams.size >= MIN_TEAMS
        if (!teamsValid) {
            logger.warning("config.yml teams 只有 ${teams.size} 个有效队伍，至少需要 $MIN_TEAMS 个，当前不允许开局")
        }

        itemSlots = ItemSlots(
            loadInt("items.lobby-compass-slot", DEFAULT_COMPASS_SLOT, 0..35),
            loadInt("items.lobby-feather-slot", DEFAULT_FEATHER_SLOT, 0..35),
            loadInt("items.menu-join-slot", DEFAULT_MENU_JOIN_SLOT, 0..8),
            loadInt("items.menu-stats-slot", DEFAULT_MENU_STATS_SLOT, 0..8)
        )

        val radius = loadInt("rtp.radius", DEFAULT_RTP_RADIUS, 1..30_000_000)
        val minDistance = loadInt("rtp.min-distance", DEFAULT_RTP_MIN_DISTANCE, 0..radius)
        rtp = RtpSettings(
            radius,
            minDistance,
            loadInt("rtp.relaxed-distance", DEFAULT_RTP_RELAXED_DISTANCE, 0..minDistance),
            loadInt("rtp.batch-size", DEFAULT_RTP_BATCH_SIZE, 1..64),
            loadInt("rtp.max-batches", DEFAULT_RTP_MAX_BATCHES, 1..1000),
            loadInt("rtp.timeout-seconds", DEFAULT_RTP_TIMEOUT_SECONDS, 1..600) * 1000L,
            loadBiomeBlacklist()
        )

        supply = loadSupply()

        val namespace = config.getString("worlds.namespace")?.trim()?.lowercase(Locale.ROOT)
            ?.takeIf { WORLD_NAMESPACE_PATTERN.matches(it) }
            ?: DEFAULT_WORLD_NAMESPACE
        worldKeys = WorldKeys(
            loadKey(namespace, "worlds.match", DEFAULT_MATCH_WORLD),
            loadKey(namespace, "worlds.nether", DEFAULT_NETHER_WORLD),
            loadKey(namespace, "worlds.end", DEFAULT_END_WORLD)
        )

        teleportLocation = TeleportLocation(
            config.getString("teleport-location.world")?.trim().orEmpty().ifEmpty { DEFAULT_LOBBY_WORLD },
            loadInt("teleport-location.x", 0, HORIZONTAL_RANGE),
            loadInt("teleport-location.y", 100, VERTICAL_RANGE),
            loadInt("teleport-location.z", 0, HORIZONTAL_RANGE),
            loadNumber("teleport-location.yaw", 0.0).toFloat(),
            loadNumber("teleport-location.pitch", 0.0).toFloat()
        )

        waitingLocation = loadWaitingLocation()

        database = loadDatabase()
    }

    private fun loadWaitingLocation(): WaitingLocation? {
        val world = config.getString("waiting-location.world")?.trim().orEmpty()
        if (world.isEmpty()) {
            logger.warning("config.yml waiting-location.world 缺失或为空，加入等待队列时不会传送")
            return null
        }
        val x = loadIntOrNull("waiting-location.x", HORIZONTAL_RANGE, "不传送") ?: return null
        val y = loadIntOrNull("waiting-location.y", VERTICAL_RANGE, "不传送") ?: return null
        val z = loadIntOrNull("waiting-location.z", HORIZONTAL_RANGE, "不传送") ?: return null
        val yaw = loadNumberOrNull("waiting-location.yaw", "不传送") ?: return null
        val pitch = loadNumberOrNull("waiting-location.pitch", "不传送") ?: return null
        return WaitingLocation(world, x, y, z, yaw.toFloat(), pitch.toFloat())
    }

    private fun loadTeams(): List<TeamSettings> {
        val section = config.getConfigurationSection("teams") ?: return emptyList()
        return section.getKeys(false).mapNotNull { id ->
            val name = section.getString("$id.name")?.trim()
            val color = section.getString("$id.color")?.trim()
            if (name.isNullOrEmpty() || color.isNullOrEmpty()) {
                logger.warning("config.yml teams.$id 缺少 name 或 color，已跳过该队伍")
                null
            } else {
                TeamSettings(id, name, color)
            }
        }
    }

    private fun loadBiomeBlacklist(): Set<String> {
        val raw = config.getStringList("rtp.biome-blacklist")
        if (raw.isEmpty()) return DEFAULT_BIOME_BLACKLIST
        return raw.mapNotNull { it.trim().lowercase(Locale.ROOT).ifEmpty { null } }.toSet()
    }

    private fun loadSupply(): SupplySettings {
        val items = buildList {
            addAll(
                this@Settings.config.getConfigurationSection("supply.items")
                    ?.getKeys(false)
                    ?.mapNotNull { key ->
                        val material = Material.matchMaterial(key)
                        val weight = this@Settings.config.getDouble("supply.items.$key", -1.0)
                        if (material == null || weight !in 0.0..1.0) {
                            this@Settings.logger.warning("config.yml supply.items.$key 非法，已跳过")
                            null
                        } else {
                            SupplyItemEntry(material, weight)
                        }
                    }
                    .orEmpty()
                    .ifEmpty { DEFAULT_SUPPLY_ITEMS })
        }

        val minItems = loadInt("supply.min-items", DEFAULT_SUPPLY_MIN_ITEMS, 1..64)
        val maxItems = loadInt("supply.max-items", DEFAULT_SUPPLY_MAX_ITEMS, minItems..64)

        val particleName = config.getString("supply.particle")?.trim().orEmpty()
        val particle = runCatching { Particle.valueOf(particleName.uppercase(Locale.ROOT)) }
            .getOrElse {
                if (particleName.isNotEmpty()) {
                    warnFallback("supply.particle", particleName, DEFAULT_SUPPLY_PARTICLE.name)
                }
                DEFAULT_SUPPLY_PARTICLE
            }

        val colorName = config.getString("supply.waypoint-color")?.trim()?.uppercase(Locale.ROOT).orEmpty()
        val waypointColor = WAYPOINT_COLORS[colorName] ?: run {
            if (colorName.isNotEmpty()) {
                warnFallback("supply.waypoint-color", colorName, DEFAULT_WAYPOINT_COLOR_NAME)
            }
            WAYPOINT_COLORS.getValue(DEFAULT_WAYPOINT_COLOR_NAME)
        }

        val supplyRadius = loadNumber("supply.radius", DEFAULT_SUPPLY_RADIUS)
            .takeIf { it in 1.0..16.0 }
            ?: DEFAULT_SUPPLY_RADIUS.also { warnFallback("supply.radius", config.get("supply.radius"), it) }

        return SupplySettings(
            loadInt("supply.interval-minutes", DEFAULT_SUPPLY_INTERVAL_MINUTES, 1..1440) * 1200L,
            minItems,
            maxItems,
            supplyRadius,
            loadInt("supply.residence-seconds", DEFAULT_SUPPLY_RESIDENCE_SECONDS, 1..3600),
            loadInt("supply.offset-range", DEFAULT_SUPPLY_OFFSET_RANGE, 0..1000),
            loadInt("supply.offset-retries", DEFAULT_SUPPLY_OFFSET_RETRIES, 0..1000),
            particle,
            waypointColor,
            items
        )
    }

    private fun loadKey(namespace: String, path: String, defaultPath: String): NamespacedKey {
        val raw = config.getString(path)?.trim().orEmpty()
        val value = raw.ifEmpty { defaultPath }
        return runCatching { NamespacedKey(namespace, value) }.getOrElse {
            warnFallback(path, raw, defaultPath)
            NamespacedKey(namespace, defaultPath)
        }
    }

    private fun loadDatabase(): DatabaseConfig {
        val type = when (config.getString("database.type")?.trim()?.lowercase(Locale.ROOT)) {
            "mysql" -> DbType.MYSQL
            else -> {
                val raw = config.getString("database.type")
                if (raw != null && raw.trim().lowercase(Locale.ROOT) !in setOf("sqlite", "")) {
                    warnFallback("database.type", raw, "sqlite")
                }
                DbType.SQLITE
            }
        }

        val rawTable = config.getString("database.table")?.trim().orEmpty()
        val table = if (TABLE_NAME_PATTERN.matches(rawTable)) {
            rawTable
        } else {
            if (rawTable.isNotEmpty()) warnFallback("database.table", rawTable, DEFAULT_TABLE)
            DEFAULT_TABLE
        }

        val sqliteFile = config.getString("database.sqlite.file")?.trim().orEmpty()
        if (sqliteFile.isEmpty()) {
            warnFallback("database.sqlite.file", config.get("database.sqlite.file"), DEFAULT_SQLITE_FILE)
        }

        val mysql = MysqlConfig(
            config.getString("database.mysql.host")?.trim().orEmpty().ifEmpty { DEFAULT_MYSQL_HOST },
            loadInt("database.mysql.port", DEFAULT_MYSQL_PORT, 1..65535),
            config.getString("database.mysql.database")?.trim().orEmpty().ifEmpty { DEFAULT_MYSQL_DATABASE },
            config.getString("database.mysql.username")?.trim().orEmpty().ifEmpty { DEFAULT_MYSQL_USERNAME },
            config.getString("database.mysql.password").orEmpty(),
            loadInt("database.mysql.pool-size", DEFAULT_MYSQL_POOL_SIZE, 2..64),
            config.getConfigurationSection("database.mysql.properties")
                ?.getValues(false)
                ?.mapValues { [_, value] -> value.toString() }
                ?: emptyMap()
        )

        return DatabaseConfig(
            type,
            table,
            sqliteFile.ifEmpty { DEFAULT_SQLITE_FILE },
            mysql
        )
    }

    private fun loadInt(path: String, default: Int, range: IntRange): Int =
        loadIntOrNull(path, range, default) ?: default

    private fun loadIntOrNull(path: String, range: IntRange, fallback: Any): Int? {
        val raw = config.get(path) ?: return null
        val value = (raw as? Number)?.toInt() ?: raw.toString().toIntOrNull()
        if (value == null || value !in range) {
            warnFallback(path, raw, fallback)
            return null
        }
        return value
    }

    private fun loadNumber(path: String, default: Double): Double =
        loadNumberOrNull(path, default) ?: default

    private fun loadNumberOrNull(path: String, fallback: Any): Double? {
        val raw = config.get(path) ?: return null
        val value = (raw as? Number)?.toDouble() ?: raw.toString().toDoubleOrNull()
        if (value == null || !value.isFinite()) {
            warnFallback(path, raw, fallback)
            return null
        }
        return value
    }

    private fun warnFallback(path: String, value: Any?, default: Any) {
        logger.warning("config.yml $path 非法($value)，回退默认值: $default")
    }

    private data class DefaultTeam(val id: String, val name: String, val color: String)

    companion object {
        const val MIN_TEAMS = 4

        private const val DEFAULT_MIN_PLAYERS = 4
        private const val DEFAULT_MAX_PLAYERS = 16
        private const val DEFAULT_END_SAFE_SECONDS = 5
        private const val DEFAULT_COUNTDOWN_MIN_REACHED = 30
        private const val DEFAULT_COUNTDOWN_MAX_REACHED = 15

        private const val DEFAULT_COMPASS_SLOT = 4
        private const val DEFAULT_FEATHER_SLOT = 0
        private const val DEFAULT_MENU_JOIN_SLOT = 0
        private const val DEFAULT_MENU_STATS_SLOT = 8

        private const val DEFAULT_RTP_RADIUS = 24362
        private const val DEFAULT_RTP_MIN_DISTANCE = 1000
        private const val DEFAULT_RTP_RELAXED_DISTANCE = 700
        private const val DEFAULT_RTP_BATCH_SIZE = 8
        private const val DEFAULT_RTP_MAX_BATCHES = 12
        private const val DEFAULT_RTP_TIMEOUT_SECONDS = 45

        private const val DEFAULT_SUPPLY_INTERVAL_MINUTES = 20
        private const val DEFAULT_SUPPLY_MIN_ITEMS = 2
        private const val DEFAULT_SUPPLY_MAX_ITEMS = 4
        private const val DEFAULT_SUPPLY_RADIUS = 3.0
        private const val DEFAULT_SUPPLY_RESIDENCE_SECONDS = 30
        private const val DEFAULT_SUPPLY_OFFSET_RANGE = 50
        private const val DEFAULT_SUPPLY_OFFSET_RETRIES = 32
        private val DEFAULT_SUPPLY_PARTICLE = Particle.END_ROD
        private const val DEFAULT_WAYPOINT_COLOR_NAME = "BLUE"

        private const val DEFAULT_WORLD_NAMESPACE = "speedrunmatch"
        private const val DEFAULT_MATCH_WORLD = "match"
        private const val DEFAULT_NETHER_WORLD = "match_nether"
        private const val DEFAULT_END_WORLD = "match_the_end"
        private const val DEFAULT_LOBBY_WORLD = "world"
        private const val DEFAULT_LOCATION_Y = 64
        private val HORIZONTAL_RANGE = -29_999_984..29_999_984
        private val VERTICAL_RANGE = -64..319

        private const val DEFAULT_TABLE = "speedrun_stats"
        private const val DEFAULT_SQLITE_FILE = "speedrunmatch.db"
        private const val DEFAULT_MYSQL_HOST = "localhost"
        private const val DEFAULT_MYSQL_PORT = 3306
        private const val DEFAULT_MYSQL_DATABASE = "speedrunmatch"
        private const val DEFAULT_MYSQL_USERNAME = "root"
        private const val DEFAULT_MYSQL_POOL_SIZE = 10

        private val WORLD_NAMESPACE_PATTERN = Regex("^[a-z0-9_.-]+$")
        private val TABLE_NAME_PATTERN = Regex("^[A-Za-z0-9_]{1,64}$")

        private val WAYPOINT_COLORS = mapOf(
            "WHITE" to Color.WHITE,
            "SILVER" to Color.SILVER,
            "GRAY" to Color.GRAY,
            "BLACK" to Color.BLACK,
            "RED" to Color.RED,
            "MAROON" to Color.MAROON,
            "YELLOW" to Color.YELLOW,
            "OLIVE" to Color.OLIVE,
            "LIME" to Color.LIME,
            "GREEN" to Color.GREEN,
            "AQUA" to Color.AQUA,
            "TEAL" to Color.TEAL,
            "BLUE" to Color.BLUE,
            "NAVY" to Color.NAVY,
            "FUCHSIA" to Color.FUCHSIA,
            "PURPLE" to Color.PURPLE,
            "ORANGE" to Color.ORANGE
        )

        private val DEFAULT_TEAMS = listOf(
            DefaultTeam("red", "<red>红队</red>", "<red>"),
            DefaultTeam("blue", "<gradient:#1E90FF:#00BFFF>蓝队</gradient>", "<#1E90FF>"),
            DefaultTeam("green", "<gradient:#00FF7F:#32CD32>绿队</gradient>", "<#00FF7F>"),
            DefaultTeam("yellow", "<yellow>黄队</yellow>", "<yellow>"),
            DefaultTeam("aqua", "<gradient:#00FFFF:#40E0D0>青队</gradient>", "<aqua>"),
            DefaultTeam("white", "<white>白队</white>", "<white>"),
            DefaultTeam("pink", "<gradient:#FF69B4:#FFB6C1>粉队</gradient>", "<#FF69B4>"),
            DefaultTeam("gray", "<gray>灰队</gray>", "<gray>")
        )

        private val DEFAULT_BIOME_BLACKLIST: Set<String> = setOf(
            "ocean", "deep_ocean", "warm_ocean", "lukewarm_ocean", "cold_ocean", "deep_lukewarm_ocean",
            "deep_cold_ocean", "deep_frozen_ocean", "frozen_ocean",
            "plains", "sunflower_plains", "snowy_plains",
            "lush_caves", "dripstone_caves", "deep_dark",
            "mushroom_fields", "meadow",
            "windswept_hills", "windswept_gravelly_hills",
            "pale_garden", "frozen_river", "snowy_beach",
            "stony_shore", "desert", "badlands", "eroded_badlands"
        )

        private val DEFAULT_SUPPLY_ITEMS: List<SupplyItemEntry> = listOf(
            SupplyItemEntry(Material.EXPERIENCE_BOTTLE, 0.65),
            SupplyItemEntry(Material.DIAMOND_BLOCK, 0.30),
            SupplyItemEntry(Material.DIAMOND, 0.70),
            SupplyItemEntry(Material.LAPIS_LAZULI, 0.95),
            SupplyItemEntry(Material.IRON_INGOT, 0.95),
            SupplyItemEntry(Material.GOLD_INGOT, 0.95)
        )

        private val COMMENT_MIN_PLAYERS = listOf("最少参赛人数，达到后开始倒计时。")
        private val COMMENT_MAX_PLAYERS = listOf("最多参赛人数，达到后倒计时缩短为 max-reached-seconds。")
        private val COMMENT_DISCONNECT = listOf("游戏中断线行为：rejoin 重连恢复比赛 / spectate 重连进入观战。")
        private val COMMENT_END_SAFE = listOf("进入末地后的安全时间（秒），期间死亡不掉落并重置计时。0 表示关闭。")
        private val COMMENT_COUNTDOWN = listOf(
            "刚达到最少人数时的倒计时秒数。",
            "达到最多人数时使用 countdown.max-reached-seconds。"
        )
        private val COMMENT_TEAMS = listOf(
            "队伍顺序决定分队优先级；至少 4 个，可继续添加。",
            "name 是完整 MiniMessage 展示名；color 是聊天中玩家名前缀的 MiniMessage 颜色。"
        )
        private val COMMENT_ITEM_SLOTS = listOf("大厅物品槽位，0-based；菜单槽位范围 0-8。")
        private val COMMENT_RTP = listOf(
            "随机传送半径与玩家最小 XZ 距离。",
            "严格距离失败后放宽到 relaxed-distance，仍失败则向外扩圈。"
        )
        private val COMMENT_BIOMES = listOf("拒绝生成的生物群系（小写，不含命名空间）。")
        private val COMMENT_SUPPLY = listOf("首次补给在开局后 interval-minutes 分钟，之后按同样间隔。")
        private val COMMENT_WAYPOINT = listOf("盔甲架 waypoint 颜色，Bukkit Color 名称。")
        private val COMMENT_SUPPLY_ITEMS = listOf("补给物品及抽取权重，有放回抽取。")
        private val COMMENT_WORLDS = listOf(
            "比赛世界键（命名空间固定），三世界同种子。",
            "命名空间非法时回退 speedrunmatch。"
        )
        private val COMMENT_TELEPORT = listOf("大厅传送点，/sr setlocation 会写回此处。")
        private val COMMENT_WAITING = listOf(
            "等待区位置，/sr setw 会写回此处；离开等待队列一律回大厅传送点。",
            "任一字段非法或 world 为空/不存在时，加入等待队列不传送。"
        )
        private val COMMENT_DATABASE = listOf("数据库类型：sqlite 或 mysql。变更后需重启。")
        private val COMMENT_MYSQL = listOf("MySQL 连接参数。")
        private val COMMENT_MYSQL_PROPERTIES = listOf(
            "额外 JDBC 属性原样传递；HikariConfig 有同名 setter 时优先调用 setter。"
        )
    }
}
