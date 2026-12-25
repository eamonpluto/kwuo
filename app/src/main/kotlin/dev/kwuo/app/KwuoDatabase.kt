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
}

@Database(
    entities = [
        SessionEntity::class,
        CommandBlockEntity::class,
        CommandBlockFtsEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class KwuoDatabase : RoomDatabase() {
    abstract fun dao(): KwuoDao

    companion object {
        @Volatile
        private var instance: KwuoDatabase? = null

        fun getInstance(context: Context): KwuoDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    KwuoDatabase::class.java,
                    "kwuo_history.db",
                )
                    .fallbackToDestructiveMigration()
                    .build()
                    .also { instance = it }
            }
    }
}
