package com.streamify.vault.platform

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.streamify.vault.db.VaultDatabase
import com.streamify.vault.spi.VaultSqlDriverFactory
import java.io.File

/**
 * Desktop JVM SQLDelight driver backed by JDBC SQLite under `~/.streamify/vault/`.
 * Initializes or migrates [VaultDatabase.Schema] idempotently via `PRAGMA user_version`.
 */
class DesktopVaultSqlDriverFactory(
    private val baseDir: File = File(System.getProperty("user.home", "."), ".streamify/vault"),
) : VaultSqlDriverFactory {
    override val isSupported: Boolean = true

    override fun createDriver(dbName: String): SqlDriver {
        if (!baseDir.exists()) {
            baseDir.mkdirs()
        }
        val dbFile = File(baseDir, dbName)
        val driver = JdbcSqliteDriver(url = "jdbc:sqlite:${dbFile.absolutePath}")
        ensureSchemaInitialized(driver)
        return driver
    }

    companion object {
        fun ensureSchemaInitialized(driver: SqlDriver) {
            val currentVersion =
                driver
                    .executeQuery(
                        identifier = null,
                        sql = "PRAGMA user_version",
                        mapper = { cursor ->
                            val hasRow = cursor.next().value
                            QueryResult.Value(if (hasRow) cursor.getLong(0) ?: 0L else 0L)
                        },
                        parameters = 0,
                    ).value

            val targetVersion = VaultDatabase.Schema.version
            if (currentVersion == 0L) {
                VaultDatabase.Schema.create(driver)
                driver.execute(null, "PRAGMA user_version = $targetVersion", 0)
            } else if (currentVersion < targetVersion) {
                VaultDatabase.Schema.migrate(driver, currentVersion, targetVersion)
                driver.execute(null, "PRAGMA user_version = $targetVersion", 0)
            }
            driver.execute(null, "PRAGMA journal_mode = WAL", 0)
        }

        fun createInMemoryDatabase(): VaultDatabase {
            val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
            VaultDatabase.Schema.create(driver)
            return VaultDatabase(driver)
        }
    }
}