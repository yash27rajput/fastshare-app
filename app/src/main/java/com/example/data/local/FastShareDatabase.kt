package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Local Room database for Fast Share.
 *
 * Schema export note: `exportSchema` is intentionally kept `false` so the repository stays
 * minimal without checked-in schema JSON artifacts; every schema upgrade is covered by explicit,
 * non-destructive [Migration] objects verified against raw SQLite fixtures in Robolectric tests.
 */
@Database(
    entities = [TransferHistoryEntity::class, TransferSessionEntity::class, SavedPeerEntity::class],
    version = 4,
    exportSchema = false
)
abstract class FastShareDatabase : RoomDatabase() {
    abstract fun transferHistoryDao(): TransferHistoryDao
    abstract fun transferSessionDao(): TransferSessionDao
    abstract fun savedPeerDao(): SavedPeerDao

    companion object {
        @Volatile
        private var instance: FastShareDatabase? = null

        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                var hasTransferKey = false
                db.query("PRAGMA table_info(`transfer_history`)").use { cursor ->
                    val nameIdx = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        if (nameIdx >= 0 && cursor.getString(nameIdx) == "transferKey") {
                            hasTransferKey = true
                            break
                        }
                    }
                }
                if (!hasTransferKey) {
                    db.execSQL(
                        "ALTER TABLE transfer_history ADD COLUMN transferKey TEXT NOT NULL DEFAULT ''"
                    )
                }
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_transfer_history_transferKey` ON `transfer_history` (`transferKey`)"
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `transfer_sessions` (
                        `transferId` TEXT NOT NULL,
                        `fileName` TEXT NOT NULL,
                        `sizeBytes` INTEGER NOT NULL,
                        `bytesTransferred` INTEGER NOT NULL,
                        `prefixBytes` INTEGER NOT NULL,
                        `prefixSha256` TEXT NOT NULL,
                        `partialFilePath` TEXT NOT NULL,
                        `peerIp` TEXT NOT NULL,
                        `peerName` TEXT NOT NULL,
                        `direction` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`transferId`)
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `saved_peers` (
                        `ipAddress` TEXT NOT NULL,
                        `deviceName` TEXT NOT NULL,
                        `deviceModel` TEXT NOT NULL,
                        `tcpPort` INTEGER NOT NULL,
                        `httpPort` INTEGER NOT NULL,
                        `protocolLabel` TEXT NOT NULL,
                        `isTrusted` INTEGER NOT NULL,
                        `lastSeenAt` INTEGER NOT NULL,
                        PRIMARY KEY(`ipAddress`)
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `saved_peers_new` (
                        `ipAddress` TEXT NOT NULL,
                        `deviceName` TEXT NOT NULL,
                        `deviceModel` TEXT NOT NULL,
                        `tcpPort` INTEGER NOT NULL,
                        `httpPort` INTEGER NOT NULL,
                        `protocolLabel` TEXT NOT NULL,
                        `isTrusted` INTEGER NOT NULL,
                        `lastSeenAt` INTEGER NOT NULL,
                        `peerId` TEXT NOT NULL,
                        PRIMARY KEY(`peerId`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT OR IGNORE INTO `saved_peers_new`
                    (`ipAddress`, `deviceName`, `deviceModel`, `tcpPort`, `httpPort`, `protocolLabel`, `isTrusted`, `lastSeenAt`, `peerId`)
                    SELECT `ipAddress`, `deviceName`, `deviceModel`, `tcpPort`, `httpPort`, `protocolLabel`, `isTrusted`, `lastSeenAt`, `ipAddress`
                    FROM `saved_peers`
                    """.trimIndent()
                )
                db.execSQL("DROP TABLE `saved_peers`")
                db.execSQL("ALTER TABLE `saved_peers_new` RENAME TO `saved_peers`")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_saved_peers_ipAddress` ON `saved_peers` (`ipAddress`)"
                )
            }
        }

        fun getInstance(context: Context): FastShareDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    FastShareDatabase::class.java,
                    "fast_share_history.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                    .fallbackToDestructiveMigrationOnDowngrade(true)
                    .build()
                    .also { instance = it }
            }
        }
    }
}
