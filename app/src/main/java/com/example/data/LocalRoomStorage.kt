package com.example.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlin.random.Random

@Entity(tableName = "local_rooms")
data class LocalRoomEntity(
    @PrimaryKey val id: String,
    val ownerId: String,
    val roomCode: String,
    val roomName: String,
    val roomPasscode: String,
    val memberDisplayName: String,
    val memberStatus: String,
    val memberAvatarBase64: String,
    val txCount: Int,
    val channelLockEnabled: Boolean,
    val updatedAtMs: Long
)

@Entity(tableName = "local_chat_messages")
data class LocalChatMessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val roomId: String,
    val senderUid: String,
    val senderName: String,
    val text: String,
    val createdAtMs: Long
)

@Dao
interface LocalRoomDao {
    @Query("SELECT * FROM local_rooms ORDER BY updatedAtMs DESC")
    fun observeAllRooms(): Flow<List<LocalRoomEntity>>

    @Query("SELECT * FROM local_rooms ORDER BY updatedAtMs DESC")
    suspend fun getAllRoomsOnce(): List<LocalRoomEntity>

    @Query("SELECT * FROM local_rooms WHERE id = :roomId LIMIT 1")
    fun observeRoom(roomId: String): Flow<LocalRoomEntity?>

    @Query("SELECT * FROM local_rooms WHERE id = :roomId LIMIT 1")
    suspend fun getRoomById(roomId: String): LocalRoomEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRoom(room: LocalRoomEntity)

    @Query("DELETE FROM local_rooms WHERE id = :roomId")
    suspend fun deleteRoom(roomId: String)

    @Query("DELETE FROM local_rooms")
    suspend fun clearAllRooms()

    @Query("SELECT * FROM local_chat_messages WHERE roomId = :roomId ORDER BY createdAtMs ASC LIMIT 50")
    fun observeMessages(roomId: String): Flow<List<LocalChatMessageEntity>>

    @Insert
    suspend fun insertMessage(message: LocalChatMessageEntity)

    @Query("DELETE FROM local_chat_messages WHERE roomId = :roomId")
    suspend fun deleteMessagesForRoom(roomId: String)
}

@Database(
    entities = [LocalRoomEntity::class, LocalChatMessageEntity::class],
    version = 1,
    exportSchema = false
)
abstract class GlassWaveLocalDatabase : RoomDatabase() {
    abstract fun roomDao(): LocalRoomDao

    companion object {
        @Volatile
        private var instance: GlassWaveLocalDatabase? = null

        fun getInstance(context: Context): GlassWaveLocalDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    GlassWaveLocalDatabase::class.java,
                    "glasswave_local.db"
                ).fallbackToDestructiveMigration().build().also { instance = it }
            }
        }
    }
}

class LocalRadioRepository(context: Context) {

    private val dao = GlassWaveLocalDatabase.getInstance(context).roomDao()

    fun observeMyRooms(uid: String): Flow<List<CloudRoom>> {
        return dao.observeAllRooms().map { entities ->
            entities.map { it.toCloudRoom(uid) }
        }
    }

    fun observeRoom(roomId: String, uid: String): Flow<CloudRoom?> {
        return dao.observeRoom(roomId).map { it?.toCloudRoom(uid) }
    }

    fun observeChatMessages(roomId: String): Flow<List<RoomChatMessage>> {
        return dao.observeMessages(roomId).map { list ->
            list.map { msg ->
                RoomChatMessage(
                    id = msg.id.toString(),
                    senderUid = msg.senderUid,
                    senderName = msg.senderName,
                    text = msg.text,
                    memberUids = listOf(msg.senderUid)
                )
            }
        }
    }

    suspend fun createLocalRoom(
        uid: String,
        roomName: String,
        passcode: String,
        creatorName: String,
        creatorStatus: String,
        creatorAvatar: String
    ): Result<CloudRoom> {
        val cleanPasscode = passcode.trim().take(32)
        if (cleanPasscode.length < 4) {
            return Result.failure(IllegalArgumentException("يرجى إدخال رمز دخول للغرفة (4 أحرف أو أرقام على الأقل)"))
        }
        val code = generateLocalCode()
        val cleanName = roomName.trim().ifBlank { "غرفة محلية" }.take(60)
        val safeName = creatorName.trim().ifBlank { "صديق" }.take(40)
        val entity = LocalRoomEntity(
            id = code,
            ownerId = uid,
            roomCode = code,
            roomName = cleanName,
            roomPasscode = cleanPasscode,
            memberDisplayName = safeName,
            memberStatus = creatorStatus.ifBlank { "متاح" }.take(24),
            memberAvatarBase64 = creatorAvatar.take(12000),
            txCount = 0,
            channelLockEnabled = false,
            updatedAtMs = System.currentTimeMillis()
        )
        dao.upsertRoom(entity)
        return Result.success(entity.toCloudRoom(uid))
    }

    suspend fun joinLocalRoom(
        uid: String,
        rawCode: String,
        passcode: String,
        memberName: String,
        memberStatus: String,
        memberAvatar: String
    ): Result<CloudRoom> {
        val code = rawCode.trim().uppercase().filter { it in 'A'..'Z' || it in '0'..'9' || it == '_' || it == '-' }
        val cleanPasscode = passcode.trim().take(32)
        if (code.length < 4) {
            return Result.failure(IllegalArgumentException("رمز الغرفة غير صحيح"))
        }
        if (cleanPasscode.length < 4) {
            return Result.failure(IllegalArgumentException("يرجى إدخال رمز دخول الغرفة (4 أحرف أو أرقام على الأقل)"))
        }
        val existing = dao.getRoomById(code)
            ?: return Result.failure(IllegalStateException("لا توجد غرفة محلية بهذا الرمز — أنشئ غرفة أو سجّل بحساب Google للاتصال السحابي"))
        if (existing.roomPasscode != cleanPasscode) {
            return Result.failure(IllegalArgumentException("رمز الدخول غير صحيح"))
        }
        val updated = existing.copy(
            memberDisplayName = memberName.trim().ifBlank { existing.memberDisplayName },
            memberStatus = memberStatus.ifBlank { existing.memberStatus },
            memberAvatarBase64 = memberAvatar.ifBlank { existing.memberAvatarBase64 },
            updatedAtMs = System.currentTimeMillis()
        )
        dao.upsertRoom(updated)
        return Result.success(updated.toCloudRoom(uid))
    }

    suspend fun updateDisplayName(roomId: String, name: String) {
        val existing = dao.getRoomById(roomId) ?: return
        dao.upsertRoom(existing.copy(memberDisplayName = name.trim().take(40), updatedAtMs = System.currentTimeMillis()))
    }

    suspend fun updateStatus(roomId: String, status: String) {
        val existing = dao.getRoomById(roomId) ?: return
        dao.upsertRoom(existing.copy(memberStatus = status.trim().take(24), updatedAtMs = System.currentTimeMillis()))
    }

    suspend fun updateAvatar(roomId: String, avatar: String) {
        val existing = dao.getRoomById(roomId) ?: return
        dao.upsertRoom(existing.copy(memberAvatarBase64 = avatar.take(12000), updatedAtMs = System.currentTimeMillis()))
    }

    suspend fun updatePasscode(roomId: String, passcode: String): Result<Unit> {
        val clean = passcode.trim().take(32)
        if (clean.length < 4) {
            return Result.failure(IllegalArgumentException("رمز الدخول يجب أن يكون 4 أحرف أو أرقام على الأقل"))
        }
        val existing = dao.getRoomById(roomId) ?: return Result.success(Unit)
        dao.upsertRoom(existing.copy(roomPasscode = clean, updatedAtMs = System.currentTimeMillis()))
        return Result.success(Unit)
    }

    suspend fun toggleChannelLock(roomId: String, enabled: Boolean) {
        val existing = dao.getRoomById(roomId) ?: return
        dao.upsertRoom(existing.copy(channelLockEnabled = enabled, updatedAtMs = System.currentTimeMillis()))
    }

    suspend fun incrementTxCount(roomId: String) {
        val existing = dao.getRoomById(roomId) ?: return
        dao.upsertRoom(existing.copy(txCount = existing.txCount + 1, updatedAtMs = System.currentTimeMillis()))
    }

    suspend fun deleteRoom(roomId: String) {
        dao.deleteRoom(roomId)
        dao.deleteMessagesForRoom(roomId)
    }

    suspend fun sendChatMessage(roomId: String, uid: String, senderName: String, text: String) {
        val clean = text.trim().take(400)
        if (clean.isBlank()) return
        dao.insertMessage(
            LocalChatMessageEntity(
                roomId = roomId,
                senderUid = uid,
                senderName = senderName.ifBlank { "صديق" },
                text = clean,
                createdAtMs = System.currentTimeMillis()
            )
        )
    }

    suspend fun getAllLocalRoomsSnapshot(): List<LocalRoomEntity> = dao.getAllRoomsOnce()

    suspend fun clearAllLocalRooms() = dao.clearAllRooms()

    private fun LocalRoomEntity.toCloudRoom(uid: String): CloudRoom {
        return CloudRoom(
            id = id,
            ownerId = uid,
            roomCode = roomCode,
            roomName = roomName,
            roomPasscode = roomPasscode,
            memberUids = listOf(uid),
            memberNames = mapOf(uid to memberDisplayName),
            memberStatuses = mapOf(uid to memberStatus),
            memberAvatars = if (memberAvatarBase64.isNotBlank()) mapOf(uid to memberAvatarBase64) else emptyMap(),
            memberTxCounts = mapOf(uid to txCount),
            channelLockEnabled = channelLockEnabled
        )
    }

    private fun generateLocalCode(): String {
        val chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        return buildString(6) {
            repeat(6) {
                append(chars[Random.nextInt(chars.length)])
            }
        }
    }
}
