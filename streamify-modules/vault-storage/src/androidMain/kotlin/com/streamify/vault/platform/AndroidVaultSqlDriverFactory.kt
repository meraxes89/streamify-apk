package com.streamify.vault.platform

import android.content.Context
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import com.streamify.vault.db.VaultDatabase
import com.streamify.vault.spi.VaultSqlDriverFactory

/**
 * Android SQLDelight driver backed by `AndroidSqliteDriver`.
 */
class AndroidVaultSqlDriverFactory(
    private val context: Context,
) : VaultSqlDriverFactory {
    override val isSupported: Boolean = true

    override fun createDriver(dbName: String): SqlDriver =
        AndroidSqliteDriver(
            schema = VaultDatabase.Schema,
            context = context,
            name = dbName,
        )
}