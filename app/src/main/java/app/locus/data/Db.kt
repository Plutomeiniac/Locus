package app.locus.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "conversation")
data class ConversationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val updatedAt: Long = System.currentTimeMillis(),
)

/** role: user | assistant | tool | error. toolName set for tool rows. */
@Entity(tableName = "message")
data class MessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val conversationId: Long,
    val role: String,
    val content: String,
    val thinking: String = "",
    val toolName: String? = null,
    val taskId: Long? = null,
    val createdAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "memory")
data class MemoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val text: String,
    val source: String = "agent",
    val pinned: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
)

/**
 * One file-system change. [inverse] describes how to undo it; see [app.locus.agent.Undo].
 * kind: CREATE, COPY, MOVE, RENAME, TRASH, OVERWRITE
 */
@Entity(tableName = "operation")
data class OperationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val taskId: Long?,
    val kind: String,
    val source: String,
    val target: String,
    val detail: String = "",
    val undone: Boolean = false,
    val undoable: Boolean = true,
    val createdAt: Long = System.currentTimeMillis(),
)

/** One agent run. steps is a JSON array of timeline events. status: running | done | failed | cancelled */
@Entity(tableName = "task_run")
data class TaskEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val conversationId: Long,
    val request: String,
    val status: String = "running",
    val steps: String = "[]",
    val model: String = "",
    val tokens: Int = 0,
    val startedAt: Long = System.currentTimeMillis(),
    val endedAt: Long? = null,
)

@Dao
interface ChatDao {
    @Query("SELECT * FROM conversation ORDER BY updatedAt DESC") fun conversations(): Flow<List<ConversationEntity>>
    @Insert suspend fun insert(c: ConversationEntity): Long
    @Query("UPDATE conversation SET title = :title, updatedAt = :t WHERE id = :id") suspend fun touch(id: Long, title: String, t: Long = System.currentTimeMillis())
    @Query("DELETE FROM conversation WHERE id = :id") suspend fun deleteConversation(id: Long)
    @Query("DELETE FROM message WHERE conversationId = :id") suspend fun deleteMessages(id: Long)
    @Query("SELECT * FROM message WHERE conversationId = :id ORDER BY id") fun messages(id: Long): Flow<List<MessageEntity>>
    @Query("SELECT * FROM message WHERE conversationId = :id ORDER BY id") suspend fun messagesOnce(id: Long): List<MessageEntity>
    @Insert suspend fun insert(m: MessageEntity): Long
}

@Dao
interface MemoryDao {
    @Query("SELECT * FROM memory ORDER BY pinned DESC, createdAt DESC") fun all(): Flow<List<MemoryEntity>>
    @Query("SELECT * FROM memory ORDER BY pinned DESC, createdAt DESC LIMIT :n") suspend fun recent(n: Int): List<MemoryEntity>
    @Query("SELECT * FROM memory WHERE text LIKE '%' || :q || '%' ORDER BY createdAt DESC LIMIT 20") suspend fun search(q: String): List<MemoryEntity>
    @Insert suspend fun insert(m: MemoryEntity): Long
    @Update suspend fun update(m: MemoryEntity)
    @Query("DELETE FROM memory WHERE id = :id") suspend fun delete(id: Long): Int
    @Query("DELETE FROM memory") suspend fun clear()
}

@Dao
interface OpsDao {
    @Query("SELECT * FROM operation ORDER BY id DESC LIMIT 500") fun all(): Flow<List<OperationEntity>>
    @Query("SELECT * FROM operation WHERE taskId = :taskId ORDER BY id DESC") suspend fun forTask(taskId: Long): List<OperationEntity>
    @Query("SELECT * FROM operation WHERE id = :id") suspend fun get(id: Long): OperationEntity?
    @Insert suspend fun insert(o: OperationEntity): Long
    @Query("UPDATE operation SET undone = 1 WHERE id = :id") suspend fun markUndone(id: Long)
}

@Dao
interface TaskDao {
    @Query("SELECT * FROM task_run ORDER BY id DESC LIMIT 200") fun all(): Flow<List<TaskEntity>>
    @Query("SELECT * FROM task_run WHERE id = :id") fun observe(id: Long): Flow<TaskEntity?>
    @Insert suspend fun insert(t: TaskEntity): Long
    @Update suspend fun update(t: TaskEntity)
    @Query("SELECT * FROM task_run WHERE id = :id") suspend fun get(id: Long): TaskEntity?
    @Query("UPDATE task_run SET status = 'failed', endedAt = :t WHERE status = 'running'") suspend fun failOrphans(t: Long = System.currentTimeMillis())
}

@Database(
    entities = [ConversationEntity::class, MessageEntity::class, MemoryEntity::class, OperationEntity::class, TaskEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class LocusDb : RoomDatabase() {
    abstract fun chat(): ChatDao
    abstract fun memory(): MemoryDao
    abstract fun ops(): OpsDao
    abstract fun tasks(): TaskDao

    companion object {
        // Future schema changes must add Migrations; never use destructive fallback (it would wipe user memory on update).
        fun create(context: Context): LocusDb = Room.databaseBuilder(context, LocusDb::class.java, "locus.db").build()
    }
}
