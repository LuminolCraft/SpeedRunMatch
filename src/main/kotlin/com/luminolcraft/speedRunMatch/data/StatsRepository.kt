package com.luminolcraft.speedRunMatch.data

import java.sql.Connection
import java.sql.ResultSet
import java.util.*
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.logging.Level
import java.util.logging.Logger
import kotlin.math.floor

/**
 * speedrun_stats 读写。缓存 + 异步封装；写操作使用 SQL 原子自增，避免读改写竞争。
 */
class StatsRepository(
    private val logger: Logger,
    private val database: Database,
    private val executor: Executor = Executor { it.run() }
) {

    private val table = database.config.table
    private val cache = ConcurrentHashMap<UUID, PlayerStats>()
    private val pending: MutableSet<CompletableFuture<*>> = ConcurrentHashMap.newKeySet()

    init {
        require(TABLE_NAME_PATTERN.matches(table)) { "非法数据表名: $table" }
    }

    fun init() {
        database.withConnection { connection ->
            createTable(connection)
            migrate(connection)
        }
        logger.info("数据表 $table 已就绪")
    }

    fun cached(uuid: UUID): PlayerStats? = cache[uuid]

    fun load(uuid: UUID, useCache: Boolean = true): PlayerStats? {
        if (useCache) {
            cache[uuid]?.let { return it }
        }
        val stats = database.withConnection { connection ->
            connection.prepareStatement(
                "SELECT name, wins, losses, best_time_ms, last_time_ms FROM $table WHERE uuid = ?"
            ).use { statement ->
                statement.setString(1, uuid.toString())
                statement.executeQuery().use result@{ result ->
                    if (!result.next()) return@result null
                    PlayerStats(
                        uuid = uuid,
                        name = result.getString("name"),
                        wins = result.getInt("wins"),
                        losses = result.getInt("losses"),
                        bestTimeMs = result.longOrNull("best_time_ms"),
                        lastTimeMs = result.longOrNull("last_time_ms")
                    )
                }
            }
        }
        if (stats != null) cache[uuid] = stats
        return stats
    }

    fun loadOrEmpty(uuid: UUID, name: String): PlayerStats {
        return load(uuid) ?: PlayerStats(uuid, name)
    }

    fun save(stats: PlayerStats): CompletableFuture<Unit> = submit {
        database.withConnection { connection ->
            connection.prepareStatement(saveSql).use { statement ->
                statement.setString(1, stats.uuid.toString())
                statement.setString(2, stats.name)
                statement.setInt(3, stats.wins)
                statement.setInt(4, stats.losses)
                statement.setLongOrNull(5, stats.bestTimeMs)
                statement.setLongOrNull(6, stats.lastTimeMs)
                statement.executeUpdate()
            }
        }
        cache[stats.uuid] = stats
    }

    fun recordWin(uuid: UUID, name: String, elapsedMs: Long): CompletableFuture<Unit> = submit {
        database.withConnection { connection ->
            connection.prepareStatement(winSql).use { statement ->
                statement.setString(1, uuid.toString())
                statement.setString(2, name)
                statement.setLong(3, elapsedMs)
                statement.setLong(4, elapsedMs)
                statement.executeUpdate()
            }
        }
        cache.remove(uuid)
    }

    fun recordLoss(uuid: UUID, name: String): CompletableFuture<Unit> = submit {
        database.withConnection { connection ->
            connection.prepareStatement(lossSql).use { statement ->
                statement.setString(1, uuid.toString())
                statement.setString(2, name)
                statement.executeUpdate()
            }
        }
        cache.remove(uuid)
    }

    /** 最佳时间比自己慢的玩家占比，向下取整；无成绩返回 null。 */
    fun percentile(bestTimeMs: Long): CompletableFuture<Int?> = submit {
        database.withConnection { connection ->
            val total = connection.prepareStatement(
                "SELECT COUNT(*) FROM $table WHERE best_time_ms IS NOT NULL"
            ).use { statement ->
                statement.executeQuery().use { result -> result.next(); result.getLong(1) }
            }
            if (total <= 0) {
                null
            } else {
                val slower = connection.prepareStatement(
                    "SELECT COUNT(*) FROM $table WHERE best_time_ms IS NOT NULL AND best_time_ms > ?"
                ).use { statement ->
                    statement.setLong(1, bestTimeMs)
                    statement.executeQuery().use { result -> result.next(); result.getLong(1) }
                }
                floor(slower * 100.0 / total).toInt()
            }
        }
    }

    fun loadAsync(uuid: UUID): CompletableFuture<PlayerStats?> = submit { load(uuid) }

    fun loadOrEmptyAsync(uuid: UUID, name: String): CompletableFuture<PlayerStats> =
        submit { loadOrEmpty(uuid, name) }

    fun clearCache() {
        cache.clear()
    }

    private fun createTable(connection: Connection) {
        connection.createStatement().use { statement ->
            statement.executeUpdate(
                "CREATE TABLE IF NOT EXISTS $table (" +
                        "uuid VARCHAR(36) NOT NULL PRIMARY KEY, " +
                        "name VARCHAR(64) NOT NULL DEFAULT '', " +
                        "wins INTEGER NOT NULL DEFAULT 0, " +
                        "losses INTEGER NOT NULL DEFAULT 0, " +
                        "best_time_ms BIGINT NULL, " +
                        "last_time_ms BIGINT NULL)"
            )
        }
    }

    private fun migrate(connection: Connection) {
        val existing = existingColumns(connection)
        for ([column, definition] in COLUMNS) {
            if (column in existing) continue
            logger.info("数据表 $table 缺少列 $column，正在补齐")
            connection.createStatement().use { statement ->
                statement.executeUpdate("ALTER TABLE $table ADD COLUMN $column $definition")
            }
        }
    }

    private fun existingColumns(connection: Connection): Set<String> = when (database.config.type) {
        DbType.SQLITE -> connection.createStatement().use { statement ->
            statement.executeQuery("PRAGMA table_info($table)").use { result ->
                buildSet { while (result.next()) add(result.getString("name")) }
            }
        }

        DbType.MYSQL -> connection.prepareStatement(
            "SELECT COLUMN_NAME FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = ?"
        ).use { statement ->
            statement.setString(1, table)
            statement.executeQuery().use { result ->
                buildSet { while (result.next()) add(result.getString(1)) }
            }
        }
    }

    /** 等待所有在途写库完成（关服前调用），返回是否在超时前清空。 */
    fun awaitPending(timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val snapshot = pending.toList()
            if (snapshot.isEmpty()) return true
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0) {
                logger.severe("等待数据库写入超时，仍有 ${snapshot.size} 个操作未完成")
                return false
            }
            try {
                CompletableFuture.allOf(*snapshot.toTypedArray()).get(remaining, TimeUnit.MILLISECONDS)
            } catch (_: Exception) {
                // 某个写入失败或超时：完成的会被 whenComplete 移除，循环重算剩余时间
            }
        }
    }

    private fun <T> submit(block: () -> T): CompletableFuture<T> {
        val future = CompletableFuture.supplyAsync({ block() }, executor)
        pending.add(future)
        future.whenComplete { _, error ->
            pending.remove(future)
            if (error != null) {
                logger.log(Level.WARNING, "数据库操作失败 ($table)", error)
            }
        }
        return future
    }

    private fun ResultSet.longOrNull(column: String): Long? =
        (getObject(column) as? Number)?.toLong()

    private fun java.sql.PreparedStatement.setLongOrNull(index: Int, value: Long?) {
        if (value == null) setNull(index, java.sql.Types.BIGINT) else setLong(index, value)
    }

    private val saveSql: String = when (database.config.type) {
        DbType.SQLITE ->
            "INSERT INTO $table (uuid, name, wins, losses, best_time_ms, last_time_ms) VALUES (?, ?, ?, ?, ?, ?) " +
                    "ON CONFLICT(uuid) DO UPDATE SET name = excluded.name, wins = excluded.wins, " +
                    "losses = excluded.losses, best_time_ms = excluded.best_time_ms, last_time_ms = excluded.last_time_ms"

        DbType.MYSQL ->
            "INSERT INTO $table (uuid, name, wins, losses, best_time_ms, last_time_ms) VALUES (?, ?, ?, ?, ?, ?) " +
                    "ON DUPLICATE KEY UPDATE name = VALUES(name), wins = VALUES(wins), " +
                    "losses = VALUES(losses), best_time_ms = VALUES(best_time_ms), last_time_ms = VALUES(last_time_ms)"
    }

    private val winSql: String = when (database.config.type) {
        DbType.SQLITE ->
            "INSERT INTO $table (uuid, name, wins, losses, best_time_ms, last_time_ms) VALUES (?, ?, 1, 0, ?, ?) " +
                    "ON CONFLICT(uuid) DO UPDATE SET name = excluded.name, wins = wins + 1, " +
                    "best_time_ms = CASE WHEN best_time_ms IS NULL OR excluded.best_time_ms < best_time_ms " +
                    "THEN excluded.best_time_ms ELSE best_time_ms END, last_time_ms = excluded.last_time_ms"

        DbType.MYSQL ->
            "INSERT INTO $table (uuid, name, wins, losses, best_time_ms, last_time_ms) VALUES (?, ?, 1, 0, ?, ?) " +
                    "ON DUPLICATE KEY UPDATE name = VALUES(name), wins = wins + 1, " +
                    "best_time_ms = CASE WHEN best_time_ms IS NULL OR VALUES(best_time_ms) < best_time_ms " +
                    "THEN VALUES(best_time_ms) ELSE best_time_ms END, last_time_ms = VALUES(last_time_ms)"
    }

    private val lossSql: String = when (database.config.type) {
        DbType.SQLITE ->
            "INSERT INTO $table (uuid, name, wins, losses, best_time_ms, last_time_ms) VALUES (?, ?, 0, 1, NULL, NULL) " +
                    "ON CONFLICT(uuid) DO UPDATE SET name = excluded.name, losses = losses + 1"

        DbType.MYSQL ->
            "INSERT INTO $table (uuid, name, wins, losses, best_time_ms, last_time_ms) VALUES (?, ?, 0, 1, NULL, NULL) " +
                    "ON DUPLICATE KEY UPDATE name = VALUES(name), losses = losses + 1"
    }

    companion object {
        private val TABLE_NAME_PATTERN = Regex("^[A-Za-z0-9_]{1,64}$")

        private val COLUMNS = linkedMapOf(
            "name" to "VARCHAR(64) NOT NULL DEFAULT ''",
            "wins" to "INTEGER NOT NULL DEFAULT 0",
            "losses" to "INTEGER NOT NULL DEFAULT 0",
            "best_time_ms" to "BIGINT NULL",
            "last_time_ms" to "BIGINT NULL"
        )
    }
}
