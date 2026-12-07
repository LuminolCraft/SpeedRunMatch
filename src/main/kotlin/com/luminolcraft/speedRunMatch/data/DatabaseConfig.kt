package com.luminolcraft.speedRunMatch.data

/** 数据库类型。 */
enum class DbType { SQLITE, MYSQL }

data class MysqlConfig(
    val host: String,
    val port: Int,
    val database: String,
    val username: String,
    val password: String,
    val poolSize: Int,
    /** 用户自定义 JDBC 属性，原样传递给驱动。 */
    val properties: Map<String, String>
)

data class DatabaseConfig(
    val type: DbType,
    val table: String,
    val sqliteFile: String,
    val mysql: MysqlConfig
)
