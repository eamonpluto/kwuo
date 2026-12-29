package dev.kwuo.app

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Entity(tableName = "sessions")
data class SessionEntity(
    @PrimaryKey val id: String,
    val title: String,
    val cwd: String,
    val sortOrder: Int,
    val updatedAtMs: Long,
)

@Entity(
    tableName = "command_blocks",
    indices = [
        Index(value = ["sessionId", "sortIndex"]),
        Index(value = ["sessionId", "timestampMs"]),
    ],
)
data class CommandBlockEntity(
    @PrimaryKey val id: String,
    val sessionId: String,
    val command: String,
    val cwd: String,
    val output: String,
    val status: String,
    val exitCode: Int?,
    val isPinned: Boolean,
    val isCollapsed: Boolean,
    val timestampMs: Long,
    val sortIndex: Int,
)

@Fts4(contentEntity = CommandBlockEntity::class)
@Entity(tableName = "command_blocks_fts")
data class CommandBlockFtsEntity(
    val command: String,
    val output: String,
)

/**
 * Non-secret SFTP connection metadata.
 * Passwords, key passphrases, and OTPs are NEVER stored in Room.
 */
@Entity(tableName = "sftp_connections")
data class SftpConnectionEntity(
    @PrimaryKey val id: String,
    val label: String,
    val host: String,
    val port: Int,
    val username: String,
    val authType: String,
    val keyPath: String?,
    val initialPath: String,
    val jumpHost: String?,
    val lastUsedAtMs: Long,
)

/**
 * Non-secret SFTP transfer queue metadata for history/recovery.
 */
@Entity(tableName = "sftp_transfers")
data class SftpTransferEntity(
    @PrimaryKey val id: String,
    val direction: String,
    val fileName: String,
    val sourceLabel: String,
    val sourcePath: String,
    val destLabel: String,
    val destPath: String,
    val totalBytes: Long,
    val transferredBytes: Long,
    val state: String,
    val error: String?,
    val updatedAtMs: Long,
)

@Dao
interface KwuoDao {

    @Query("SELECT * FROM sessions ORDER BY sortOrder ASC, updatedAtMs ASC")
    fun getAllSessions(): List<SessionEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertSession(session: SessionEntity)

    @Query("DELETE FROM sessions WHERE id = :sessionId")
    fun deleteSession(sessionId: String)

    @Query(
        "SELECT * FROM command_blocks WHERE sessionId = :sessionId " +
            "ORDER BY sortIndex ASC, timestampMs ASC LIMIT :limit"
    )
    fun getBlocksForSession(sessionId: String, limit: Int = 10_000): List<CommandBlockEntity>

    @Query(
        "SELECT b.* FROM command_blocks b " +
            "JOIN command_blocks_fts f ON b.rowid = f.rowid " +
            "WHERE b.sessionId = :sessionId AND command_blocks_fts MATCH :ftsQuery " +
            "ORDER BY b.sortIndex ASC, b.timestampMs ASC LIMIT :limit"
    )
    fun searchBlocksFts(sessionId: String, ftsQuery: String, limit: Int = 500): List<CommandBlockEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertBlocks(blocks: List<CommandBlockEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertBlock(block: CommandBlockEntity)

    @Query("DELETE FROM command_blocks WHERE sessionId = :sessionId")
    fun deleteAllBlocksForSession(sessionId: String)

    @Query("DELETE FROM command_blocks WHERE sessionId = :sessionId AND isPinned = 0 AND status != 'RUNNING'")
    fun deleteUnpinnedBlocksForSession(sessionId: String)

    @Query("SELECT COUNT(*) FROM sessions")
    fun countSessions(): Int

    // --- SFTP non-secret persistence ---

    @Query("SELECT * FROM sftp_connections ORDER BY lastUsedAtMs DESC")
    fun getAllSftpConnections(): List<SftpConnectionEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertSftpConnection(connection: SftpConnectionEntity)

    @Query("DELETE FROM sftp_connections WHERE id = :id")
    fun deleteSftpConnection(id: String)

    @Query("SELECT * FROM sftp_transfers ORDER BY updatedAtMs DESC LIMIT 200")
    fun getRecentSftpTransfers(): List<SftpTransferEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertSftpTransfer(transfer: SftpTransferEntity)

    @Query("DELETE FROM sftp_transfers WHERE state IN ('COMPLETED', 'CANCELLED', 'FAILED')")
    fun clearFinishedSftpTransfers()
}

@Database(
    entities = [
        SessionEntity::class,
        CommandBlockEntity::class,
        CommandBlockFtsEntity::class,
        SftpConnectionEntity::class,
        SftpTransferEntity::class,
    ],
    version = 2,
    exportSchema = false,
)
abstract class KwuoDatabase : RoomDatabase() {
    abstract fun dao(): KwuoDao

    companion object {
        @Volatile
        private var instance: KwuoDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `sftp_connections` (
                        `id` TEXT NOT NULL,
                        `label` TEXT NOT NULL,
                        `host` TEXT NOT NULL,
                        `port` INTEGER NOT NULL,
                        `username` TEXT NOT NULL,
                        `authType` TEXT NOT NULL,
                        `keyPath` TEXT,
                        `initialPath` TEXT NOT NULL,
                        `jumpHost` TEXT,
                        `lastUsedAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `sftp_transfers` (
                        `id` TEXT NOT NULL,
                        `direction` TEXT NOT NULL,
                        `fileName` TEXT NOT NULL,
                        `sourceLabel` TEXT NOT NULL,
                        `sourcePath` TEXT NOT NULL,
                        `destLabel` TEXT NOT NULL,
                        `destPath` TEXT NOT NULL,
                        `totalBytes` INTEGER NOT NULL,
                        `transferredBytes` INTEGER NOT NULL,
                        `state` TEXT NOT NULL,
                        `error` TEXT,
                        `updatedAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
            }
        }

        fun getInstance(context: Context): KwuoDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    KwuoDatabase::class.java,
                    "kwuo_history.db",
                )
                    .addMigrations(MIGRATION_1_2)
                    .build()
                    .also { instance = it }
            }
    }
}
