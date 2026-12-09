package com.luminolcraft.speedRunMatch.config

import com.luminolcraft.speedRunMatch.data.DbType
import org.bukkit.Color
import org.bukkit.Particle
import org.bukkit.configuration.file.YamlConfiguration
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.logging.Level
import java.util.logging.Logger
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SettingsTest {

    @TempDir
    lateinit var tempDir: File

    private val logger = Logger.getLogger("SettingsTest").apply { level = Level.OFF }
    private val configFile: File get() = File(tempDir, "config.yml")

    private fun settings(): Settings = Settings(logger, configFile).also { it.reload() }

    private fun writeConfig(block: YamlConfiguration.() -> Unit) {
        YamlConfiguration().apply(block).save(configFile)
    }

    @Test
    fun `empty directory generates defaults`() {
        val settings = settings()

        assertTrue(configFile.exists())
        assertEquals(4, settings.minPlayers)
        assertEquals(16, settings.maxPlayers)
        assertEquals(5, settings.endSafeSeconds)
        assertEquals(30, settings.countdown.minReachedSeconds)
        assertEquals(15, settings.countdown.maxReachedSeconds)
        assertEquals(4, settings.itemSlots.lobbyCompass)
        assertEquals(0, settings.itemSlots.lobbyFeather)
        assertEquals(0, settings.itemSlots.menuJoin)
        assertEquals(8, settings.itemSlots.menuStats)
        assertEquals(24362, settings.rtp.radius)
        assertEquals(1000, settings.rtp.minDistance)
        assertEquals(700, settings.rtp.relaxedDistance)
        assertEquals(8, settings.rtp.batchSize)
        assertEquals(12, settings.rtp.maxBatches)
        assertEquals(45_000L, settings.rtp.timeoutMillis)
        assertEquals(20 * 1200L, settings.supply.intervalTicks)
        assertEquals(6, settings.supply.items.size)
        assertEquals(8, settings.teams.size)
        assertTrue(settings.teamsValid)
        assertEquals("red", settings.teams.first().id)
        assertEquals("<red>红队</red>", settings.teams.first().name)
        assertTrue(settings.teams[1].name.contains("<gradient:"))
        assertEquals(DbType.SQLITE, settings.database.type)
        assertEquals("speedrun_stats", settings.database.table)
    }

    @Test
    fun `invalid values fall back to defaults`() {
        writeConfig {
            set("min-players", 0)
            set("max-players", 2)
            set("end-safe-seconds", -3)
            set("items.lobby-compass-slot", 99)
            set("items.menu-stats-slot", 42)
            set("rtp.radius", 0)
            set("rtp.min-distance", 99_999_999)
            set("supply.radius", -5.0)
            set("supply.particle", "NOT_A_PARTICLE")
            set("supply.waypoint-color", "NOT_A_COLOR")
            set("database.type", "postgres")
            set("database.table", "bad table; drop")
        }

        val settings = settings()

        assertEquals(4, settings.minPlayers)
        assertEquals(16, settings.maxPlayers)
        assertEquals(5, settings.endSafeSeconds)
        assertEquals(4, settings.itemSlots.lobbyCompass)
        assertEquals(8, settings.itemSlots.menuStats)
        assertEquals(24362, settings.rtp.radius)
        assertEquals(1000, settings.rtp.minDistance)
        assertEquals(3.0, settings.supply.radius)
        assertEquals(Particle.END_ROD, settings.supply.particle)
        assertEquals(Color.BLUE, settings.supply.waypointColor)
        assertEquals(DbType.SQLITE, settings.database.type)
        assertEquals("speedrun_stats", settings.database.table)
    }

    @Test
    fun `team count is derived from keys and less than four is rejected`() {
        writeConfig {
            set("teams.a.name", "<red>A队</red>")
            set("teams.a.color", "<red>")
            set("teams.b.name", "<blue>B队</blue>")
            set("teams.b.color", "<blue>")
            set("teams.c.name", "<green>C队</green>")
            set("teams.c.color", "<green>")
        }

        val settings = settings()

        assertEquals(3, settings.teams.size)
        assertEquals(listOf("a", "b", "c"), settings.teams.map { it.id })
        assertFalse(settings.teamsValid)
    }

    @Test
    fun `more than eight teams are allowed`() {
        writeConfig {
            repeat(10) { index ->
                set("teams.t$index.name", "队$index")
                set("teams.t$index.color", "<red>")
            }
        }

        val settings = settings()

        assertEquals(10, settings.teams.size)
        assertTrue(settings.teamsValid)
    }

    @Test
    fun `waiting location is generated and parsed`() {
        val settings = settings()
        val waiting = settings.waitingLocation

        assertNotNull(waiting)
        assertEquals("world", waiting.world)
        assertEquals(0, waiting.x)
        assertEquals(64, waiting.y)
        assertEquals(0, waiting.z)
        assertEquals(0.0f, waiting.yaw)
        assertEquals(0.0f, waiting.pitch)
    }

    @Test
    fun `invalid waiting location disables waiting teleport`() {
        settings()

        var config = YamlConfiguration.loadConfiguration(configFile)
        config.set("waiting-location.world", "")
        config.save(configFile)
        assertNull(settings().waitingLocation)

        config = YamlConfiguration.loadConfiguration(configFile)
        config.set("waiting-location.world", "world")
        config.set("waiting-location.x", 99_999_999)
        config.save(configFile)
        assertNull(settings().waitingLocation)
    }

    @Test
    fun `update waiting location writes ints and reloads runtime`() {
        val settings = settings()

        settings.updateWaitingLocation("world_nether", 10, 70, -5, 90f, 45f)

        val waiting = settings.waitingLocation
        assertNotNull(waiting)
        assertEquals("world_nether", waiting.world)
        assertEquals(10, waiting.x)
        assertEquals(70, waiting.y)
        assertEquals(-5, waiting.z)
        assertEquals(90f, waiting.yaw)
        assertEquals(45f, waiting.pitch)

        val config = YamlConfiguration.loadConfiguration(configFile)
        assertEquals("world_nether", config.getString("waiting-location.world"))
        assertEquals(10, config.getInt("waiting-location.x"))
        assertEquals(70, config.getInt("waiting-location.y"))
        assertEquals(-5, config.getInt("waiting-location.z"))
        assertEquals(90.0, config.getDouble("waiting-location.yaw"))
    }

    @Test
    fun `update teleport location writes and reloads runtime`() {
        val settings = settings()

        settings.updateTeleportLocation("world", 1, 200, -3, 180f, 0f)

        assertEquals("world", settings.teleportLocation.world)
        assertEquals(1, settings.teleportLocation.x)
        assertEquals(200, settings.teleportLocation.y)
        assertEquals(-3, settings.teleportLocation.z)
        assertEquals(180f, settings.teleportLocation.yaw)

        val config = YamlConfiguration.loadConfiguration(configFile)
        assertEquals(200, config.getInt("teleport-location.y"))
    }

    @Test
    fun `blank waiting world after update disables waiting teleport`() {
        val settings = settings()

        settings.updateWaitingLocation("", 0, 64, 0, 0f, 0f)

        assertNull(settings.waitingLocation)
    }

    @Test
    fun `reload keeps user values and restores missing defaults`() {
        settings()

        val config = YamlConfiguration.loadConfiguration(configFile)
        config.set("min-players", 6)
        config.set("teams.blue.name", "<aqua>蓝</aqua>")
        config.set("rtp.radius", null)
        config.save(configFile)

        val reloaded = settings()

        assertEquals(6, reloaded.minPlayers)
        assertEquals("<aqua>蓝</aqua>", reloaded.teams.first { it.id == "blue" }.name)
        assertEquals(24362, reloaded.rtp.radius)
    }
}
