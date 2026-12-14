package com.streamify.vault.spi

import app.cash.sqldelight.db.SqlDriver
import com.streamify.vault.db.VaultDatabase

/**
 * Platform factory for the SQLDelight catalog database driver.
 * Returns `null` on targets where local vault storage is disabled/unsupported.
 */
interface VaultSqlDriverFactory {
    val isSupported: Boolean

    fun createDriver(dbName: String = DEFAULT_DB_NAME): SqlDriver?

    fun createDatabase(dbName: String = DEFAULT_DB_NAME): VaultDatabase? {
        val driver = createDriver(dbName) ?: return null
        return VaultDatabase(driver)
    }

    companion object {
        const val DEFAULT_DB_NAME = "streamify_vault_v3.db"
    }
}