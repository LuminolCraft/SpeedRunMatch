package com.luminolcraft.speedRunMatch.data

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.UUID
import java.util.concurrent.Executor
import java.util.logging.Level
import java.util.logging.Logger
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StatsRepositoryTest {

    @TempDir
    lateinit var tempDir: File

    private val logger = Logger.getLogger("StatsRepositoryTest").apply { level = Level.OFF }
    private var database: Database? = null

    @AfterEach
    fun tearDown() {
        database?.close()
    }

    private fun newDatabase(table: String = "speedrun_stats"): Database {
        val config = DatabaseConfig(
            type = DbType.SQLITE,
            table = table,
            sqliteFile = "test.db",
            mysql = MysqlConfig("localhost", 3306, "speedrunmatch", "root", "", 10, emptyMap())
        )
        return Database(logger, config, tempDir).also {
            it.connect()
            database = it
        }
    }

    private fun repository(): StatsRepository =
        StatsRepository(logger, newDatabase()).also { it.init() }

    @Test
    fun `await pending waits for deferred writes`() {
        val queued = mutableListOf<Runnable>()
        val deferred = Executor { command -> queued.add(command) }
        val repository = StatsRepository(logger, newDatabase(), deferred)
        repository.init()

        repository.recordWin(UUID.randomUUID(), "Eve", 1234)

        assertFalse(repository.awaitPending(100))

        queued.forEach { it.run() }

        assertTrue(repository.awaitPending(1000))
    }

    @Test
    fun `failed write leaves pending set empty`() {
        val database = newDatabase()
        val executor = Executor { command -> command.run() }
        val repository = StatsRepository(logger, database, executor)
        repository.init()
        database.close()

        val future = repository.recordWin(UUID.randomUUID(), "Eve", 1234)

        assertTrue(future.isCompletedExceptionally)
        assertTrue(repository.awaitPending(1000))
    }

    @Test
    fun `unknown player returns null and empty stats`() {
        val repository = repository()
        val uuid = UUID.randomUUID()

        assertNull(repository.load(uuid))

        val empty = repository.loadOrEmpty(uuid, "Alice")
        assertEquals(0, empty.wins)
        assertEquals(0, empty.losses)
        assertNull(empty.bestTimeMs)
        assertNull(empty.lastTimeMs)
    }

    @Test
    fun `win keeps best time and updates last time`() {
        val repository = repository()
        val uuid = UUID.randomUUID()

        repository.recordWin(uuid, "Alice", 5000).get()
        repository.recordWin(uuid, "Alice", 8000).get()

        val stats = repository.load(uuid)
        assertNotNull(stats)
        assertEquals(2, stats.wins)
        assertEquals(0, stats.losses)
        assertEquals(5000, stats.bestTimeMs)
        assertEquals(8000, stats.lastTimeMs)

        repository.recordWin(uuid, "Alice", 3000).get()

        val faster = repository.load(uuid)
        assertNotNull(faster)
        assertEquals(3, faster.wins)
        assertEquals(3000, faster.bestTimeMs)
        assertEquals(3000, faster.lastTimeMs)
    }

    @Test
    fun `loss increments without touching times`() {
        val repository = repository()
        val uuid = UUID.randomUUID()

        repository.recordLoss(uuid, "Bob").get()
        repository.recordLoss(uuid, "Bob").get()

        val stats = repository.load(uuid)
        assertNotNull(stats)
        assertEquals(0, stats.wins)
        assertEquals(2, stats.losses)
        assertNull(stats.bestTimeMs)
        assertNull(stats.lastTimeMs)
    }

    @Test
    fun `save writes full row`() {
        val repository = repository()
        val uuid = UUID.randomUUID()

        repository.save(PlayerStats(uuid, "Carol", wins = 4, losses = 1, bestTimeMs = 9000, lastTimeMs = 12000)).get()

        val stats = repository.load(uuid)
        assertNotNull(stats)
        assertEquals("Carol", stats.name)
        assertEquals(4, stats.wins)
        assertEquals(1, stats.losses)
        assertEquals(9000, stats.bestTimeMs)
        assertEquals(12000, stats.lastTimeMs)
    }

    @Test
    fun `percentile counts slower players`() {
        val repository = repository()
        listOf(1000L, 2000L, 3000L).forEachIndexed { index, time ->
            repository.recordWin(UUID.randomUUID(), "p$index", time).get()
        }

        assertEquals(33, repository.percentile(2000).get())
        assertEquals(66, repository.percentile(1000).get())
        assertEquals(0, repository.percentile(3000).get())
    }

    @Test
    fun `migration adds missing columns to legacy table`() {
        val database = newDatabase()
        database.withConnection { connection ->
            connection.createStatement().use { statement ->
                statement.executeUpdate(
                    "CREATE TABLE speedrun_stats (uuid VARCHAR(36) NOT NULL PRIMARY KEY, name VARCHAR(64) NOT NULL DEFAULT '')"
                )
            }
        }

        val repository = StatsRepository(logger, database)
        repository.init()

        val uuid = UUID.randomUUID()
        repository.recordWin(uuid, "Dave", 1234).get()

        val stats = repository.load(uuid)
        assertNotNull(stats)
        assertEquals(1, stats.wins)
        assertEquals(1234, stats.bestTimeMs)
    }
}
