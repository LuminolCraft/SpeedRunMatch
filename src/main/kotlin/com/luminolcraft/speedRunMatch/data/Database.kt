package com.luminolcraft.speedRunMatch.data

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import java.io.File
import java.lang.reflect.Method
import java.sql.Connection
import java.util.logging.Logger

/**
 * Hikari 连接池封装。SQLite 单连接；MySQL 支持动态 JDBC 属性。
 */
class Database(
    private val logger: Logger,
    val config: DatabaseConfig,
    private val dataFolder: File
) : AutoCloseable {

    private var dataSource: HikariDataSource? = null

    fun connect() {
        if (dataSource != null) return

        val hikari = HikariConfig().apply {
            poolName = "SpeedRunMatch"
            isAutoCommit = true
        }
        when (config.type) {
            DbType.SQLITE -> {
                hikari.driverClassName = driverClass(SQLITE_DRIVERS)
                hikari.jdbcUrl = "jdbc:sqlite:" + sqliteFile().absolutePath
                hikari.maximumPoolSize = 1
                hikari.minimumIdle = 1
                hikari.connectionTestQuery = "SELECT 1"
            }

            DbType.MYSQL -> {
                hikari.driverClassName = driverClass(MYSQL_DRIVERS)
                hikari.jdbcUrl = "jdbc:mysql://${config.mysql.host}:${config.mysql.port}/${config.mysql.database}"
                hikari.username = config.mysql.username
                hikari.password = config.mysql.password
                hikari.maximumPoolSize = config.mysql.poolSize
                hikari.minimumIdle = minOf(2, config.mysql.poolSize)
                applyMysqlProperties(hikari)
            }
        }

        dataSource = HikariDataSource(hikari)
        logger.info("数据库已连接: ${config.type} (${config.table})")
    }

    fun <T> withConnection(block: (Connection) -> T): T {
        val source = dataSource ?: error("数据库尚未连接")
        return source.connection.use(block)
    }

    override fun close() {
        dataSource?.close()
        dataSource = null
    }

    private fun sqliteFile(): File {
        val file = File(config.sqliteFile)
        val resolved = if (file.isAbsolute) file else File(dataFolder, config.sqliteFile)
        resolved.parentFile?.let { if (!it.exists()) it.mkdirs() }
        return resolved
    }

    /**
     * Shadow 重定位后原驱动类名不可用，按候选顺序查找实际存在的驱动。
     * 都找不到时返回 null，交给 Hikari 的 JDBC 4 服务加载。
     */
    private fun driverClass(candidates: List<String>): String? {
        val found = candidates.firstOrNull { runCatching { Class.forName(it) }.isSuccess }
        if (found == null) {
            logger.warning("未找到 JDBC 驱动 (${candidates.joinToString()})，尝试服务加载")
        }
        return found
    }

    private fun applyMysqlProperties(hikari: HikariConfig) {
        for ((key, value) in config.mysql.properties) {
            val setterName = "set" + key.replaceFirstChar { it.uppercaseChar() }
            val setter = HikariConfig::class.java.methods.firstOrNull {
                it.name == setterName && it.parameterCount == 1
            }
            if (setter != null && invokeSetter(hikari, setter, value)) continue
            hikari.addDataSourceProperty(key, value)
        }
    }

    private fun invokeSetter(target: HikariConfig, setter: Method, value: String): Boolean {
        val converted = when (setter.parameterTypes[0]) {
            String::class.java -> value
            Boolean::class.javaPrimitiveType, Boolean::class.javaObjectType -> value.toBooleanStrictOrNull()
            Int::class.javaPrimitiveType, Int::class.javaObjectType -> value.toIntOrNull()
            Long::class.javaPrimitiveType, Long::class.javaObjectType -> value.toLongOrNull()
            else -> null
        } ?: return false
        return runCatching { setter.invoke(target, converted) }.isSuccess
    }

    companion object {
        private val SQLITE_DRIVERS = listOf(
            "org.sqlite.JDBC",
            "com.luminolcraft.speedRunMatch.shaded.sqlite.JDBC"
        )
        private val MYSQL_DRIVERS = listOf(
            "com.mysql.cj.jdbc.Driver",
            "com.luminolcraft.speedRunMatch.shaded.mysql.cj.jdbc.Driver"
        )
    }
}
