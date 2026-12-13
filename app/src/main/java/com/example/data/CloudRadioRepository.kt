package com.example.data

import android.content.Context
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import kotlin.random.Random

class CloudRadioRepository(private val db: FirebaseFirestore) {

    companion object {
        fun createIfAvailable(context: Context): CloudRadioRepository? {
            if (!FirebaseSafety.ensureFirebaseInitialized(context)) return null
            return runCatching {
                val dbId = FirebaseSafety.getFirestoreDatabaseId(context)
                val firestore = if (!dbId.isNullOrBlank()) {
                    FirebaseFirestore.getInstance(dbId)
                } else {
                    FirebaseFirestore.getInstance()
                }
                CloudRadioRepository(firestore)
            }.getOrNull()
        }
    }

    private val auth = Firebase.auth

    private fun requireUserId(): String {
        return auth.currentUser?.uid
            ?: throw IllegalStateException("User must be signed in with Google.")
    }

    private fun currentDisplayName(): String {
        val user = auth.currentUser
        val name = user?.displayName?.trim()
        return if (!name.isNullOrBlank()) name.take(40) else "صديق"
    }

    fun observeMyRooms(): Flow<List<CloudRoom>> = flow {
        val uid = requireUserId()
        val path = "rooms"
        emitAll(
            db.collection(path)
                .whereArrayContains("memberUids", uid)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        CloudRoom::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    ).sortedByDescending { it.updatedAt?.seconds ?: 0L }
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    fun observeRoom(roomId: String): Flow<CloudRoom?> = flow {
        val uid = requireUserId()
        val path = "rooms/$roomId"
        emitAll(
            db.collection("rooms").document(roomId)
                .snapshots()
                .map { snapshot ->
                    if (snapshot.exists()) {
                        snapshot.toObject(
                            CloudRoom::class.java,
                            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                        )
                    } else null
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.GET, path)
                    }
                    throw error
                }
        )
    }

    suspend fun fetchUserProfile(): Result<CloudUserProfile?> {
        val uid = runCatching { requireUserId() }.getOrNull() ?: return Result.success(null)
        val path = "users/$uid"
        return try {
            val snap = db.collection("users").document(uid).get().await()
            if (!snap.exists()) return Result.success(null)
            val profile = snap.toObject(
                CloudUserProfile::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
            )
            Result.success(profile)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, path)
            Result.failure(e)
        }
    }

    suspend fun saveUserProfile(settings: UserSettings, email: String): Result<Unit> {
        val uid = runCatching { requireUserId() }.getOrNull() ?: return Result.success(Unit)
        val path = "users/$uid"
        return try {
            val cleanName = settings.displayName.trim().ifBlank { currentDisplayName() }.take(40)
            val cleanEmail = email.trim().ifBlank { settings.userEmail.trim() }.take(160)
            val payload = mapOf(
                "uid" to uid,
                "email" to cleanEmail,
                "displayName" to cleanName,
                "avatarBase64" to settings.avatarThumbBase64.take(12000),
                "memberStatus" to settings.memberStatus.trim().ifBlank { "متاح" }.take(24),
                "glassOpacity" to settings.glassOpacity.coerceIn(0.25f, 1.0f),
                "glassTheme" to settings.glassTheme.take(24),
                "rogerBeepEnabled" to settings.rogerBeepEnabled,
                "rogerBeepStyle" to settings.rogerBeepStyle.take(24),
                "radioFxEnabled" to settings.radioFxEnabled,
                "noiseSuppressionEnabled" to settings.noiseSuppressionEnabled,
                "squelchEnabled" to settings.squelchEnabled,
                "hapticEnabled" to settings.hapticEnabled,
                "keepScreenOn" to settings.keepScreenOn,
                "volumeKeyPttEnabled" to settings.volumeKeyPttEnabled,
                "floatingBubbleEnabled" to settings.floatingBubbleEnabled,
                "autoCheckUpdatesEnabled" to settings.autoCheckUpdatesEnabled,
                "autoMuteSeconds" to settings.autoMuteSeconds.coerceIn(0, 600),
                "micGain" to settings.micGain.coerceIn(1.0f, 2.5f),
                "lastActiveRoomId" to settings.lastActiveRoomId.trim().take(32),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            db.collection("users").document(uid).set(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    fun observeVoicePackets(roomId: String): Flow<List<VoicePacket>> = flow {
        val uid = requireUserId()
        val path = "rooms/$roomId/packets"
        emitAll(
            db.collection("rooms").document(roomId).collection("packets")
                .whereArrayContains("memberUids", uid)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        VoicePacket::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                        .sortedWith(
                            compareByDescending<VoicePacket> { it.createdAt?.seconds ?: Long.MAX_VALUE }
                                .thenByDescending { it.createdAt?.nanoseconds ?: Int.MAX_VALUE }
                        )
                        .take(8)
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    private fun normalizeAsciiDigits(input: String): String {
        return buildString(input.length) {
            for (ch in input) {
                when (ch) {
                    in '\u0660'..'\u0669' -> append(('0'.code + (ch.code - '\u0660'.code)).toChar())
                    in '\u06F0'..'\u06F9' -> append(('0'.code + (ch.code - '\u06F0'.code)).toChar())
                    else -> append(ch)
                }
            }
        }
    }

    suspend fun createRoom(
        roomName: String,
        passcode: String,
        creatorName: String? = null,
        creatorStatus: String = "متاح",
        creatorAvatar: String = ""
    ): Result<CloudRoom> {
        val code = generateRoomCode()
        val path = "rooms/$code"
        val cleanPasscode = normalizeAsciiDigits(passcode.trim()).take(32)
        if (cleanPasscode.length < 4) {
            return Result.failure(IllegalArgumentException("يرجى إدخال رمز دخول للغرفة (4 أحرف أو أرقام على الأقل)"))
        }
        return try {
            val uid = requireUserId()
            val cleanName = roomName.trim().ifBlank { "غرفة الأصدقاء" }.take(60)
            val displayName = creatorName?.trim()?.take(40)?.ifBlank { currentDisplayName() } ?: currentDisplayName()
            val memberNames = mapOf(uid to displayName)
            val memberStatuses = mapOf(uid to creatorStatus.ifBlank { "متاح" }.take(24))
            val safeAvatar = creatorAvatar.take(12000)
            val memberAvatars = if (safeAvatar.isNotBlank()) mapOf(uid to safeAvatar) else emptyMap()
            val payload = mapOf(
                "ownerId" to uid,
                "roomCode" to code,
                "roomName" to cleanName,
                "roomPasscode" to cleanPasscode,
                "memberUids" to listOf(uid),
                "memberNames" to memberNames,
                "memberStatuses" to memberStatuses,
                "memberAvatars" to memberAvatars,
                "memberTxCounts" to mapOf(uid to 0),
                "channelLockEnabled" to false,
                "activeSpeakerUid" to "",
                "activeSpeakerName" to "",
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            db.collection("rooms").document(code).set(payload).await()
            Result.success(
                CloudRoom(
                    id = code,
                    ownerId = uid,
                    roomCode = code,
                    roomName = cleanName,
                    roomPasscode = cleanPasscode,
                    memberUids = listOf(uid),
                    memberNames = memberNames,
                    memberStatuses = memberStatuses,
                    memberAvatars = memberAvatars,
                    memberTxCounts = mapOf(uid to 0),
                    channelLockEnabled = false
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun joinRoomByCode(
        rawCode: String,
        passcode: String,
        memberName: String? = null,
        memberStatus: String = "متاح",
        memberAvatar: String = ""
    ): Result<CloudRoom> {
        val normalizedRaw = normalizeAsciiDigits(rawCode.trim()).uppercase()
        val hasUnsupportedChars = normalizedRaw.any {
            !it.isWhitespace() && it !in 'A'..'Z' && it !in '0'..'9' && it != '_' && it != '-'
        }
        val code = normalizedRaw.filter { it in 'A'..'Z' || it in '0'..'9' || it == '_' || it == '-' }
        val cleanPasscode = normalizeAsciiDigits(passcode.trim()).take(32)
        if (hasUnsupportedChars || code.length < 4 || code.length > 12) {
            return Result.failure(IllegalArgumentException("رمز الغرفة غير صحيح (استخدم الأحرف والأرقام الإنجليزية فقط مثل 29X68J)"))
        }
        if (cleanPasscode.length < 4) {
            return Result.failure(IllegalArgumentException("يرجى إدخال رمز دخول الغرفة (4 أحرف أو أرقام على الأقل)"))
        }
        val path = "rooms/$code"
        return try {
            val uid = requireUserId()
            val docRef = db.collection("rooms").document(code)
            val snap = docRef.get().await()
            if (!snap.exists()) {
                return Result.failure(IllegalStateException("رمز الغرفة أو كلمة المرور غير صحيحة"))
            }
            val room = snap.toObject(
                CloudRoom::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
            ) ?: return Result.failure(IllegalStateException("بيانات الغرفة غير صالحة"))

            if (room.roomPasscode.isBlank() || room.roomPasscode.trim() != cleanPasscode) {
                return Result.failure(IllegalArgumentException("رمز الغرفة أو كلمة المرور غير صحيحة"))
            }

            val displayName = memberName?.trim()?.take(40)?.ifBlank { currentDisplayName() } ?: currentDisplayName()
            val updatedNames = room.memberNames + (uid to displayName)
            val updatedStatuses = room.memberStatuses + (uid to memberStatus.ifBlank { "متاح" }.take(24))
            val safeAvatar = memberAvatar.take(12000)
            val updatedAvatars = if (safeAvatar.isNotBlank()) {
                room.memberAvatars + (uid to safeAvatar)
            } else {
                room.memberAvatars
            }
            if (uid !in room.memberUids) {
                if (room.memberUids.size >= 25) {
                    return Result.failure(IllegalStateException("الغرفة ممتلئة"))
                }
                val updatedMembers = room.memberUids + uid
                docRef.update(
                    mapOf(
                        "memberUids" to updatedMembers,
                        "memberNames" to updatedNames,
                        "memberStatuses" to updatedStatuses,
                        "memberAvatars" to updatedAvatars,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
                Result.success(
                    room.copy(
                        memberUids = updatedMembers,
                        memberNames = updatedNames,
                        memberStatuses = updatedStatuses,
                        memberAvatars = updatedAvatars
                    )
                )
            } else {
                docRef.update(
                    mapOf(
                        "memberNames" to updatedNames,
                        "memberStatuses" to updatedStatuses,
                        "memberAvatars" to updatedAvatars,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
                Result.success(
                    room.copy(
                        memberNames = updatedNames,
                        memberStatuses = updatedStatuses,
                        memberAvatars = updatedAvatars
                    )
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun updateMemberDisplayName(room: CloudRoom, displayName: String): Result<Unit> {
        val path = "rooms/${room.id}"
        return try {
            val uid = requireUserId()
            val clean = displayName.trim().take(40).ifBlank { currentDisplayName() }
            db.collection("rooms").document(room.id).update(
                mapOf(
                    "memberNames.$uid" to clean,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun leaveRoom(room: CloudRoom): Result<Unit> {
        val path = "rooms/${room.id}"
        return try {
            val uid = requireUserId()
            val docRef = db.collection("rooms").document(room.id)
            val snap = docRef.get().await()
            if (!snap.exists()) return Result.success(Unit)
            val liveRoom = snap.toObject(CloudRoom::class.java) ?: room
            val remaining = liveRoom.memberUids.filter { it != uid }
            if (remaining.isEmpty()) {
                docRef.delete().await()
                return Result.success(Unit)
            }
            docRef.update(
                mapOf(
                    "memberUids" to FieldValue.arrayRemove(uid),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun deleteRoom(roomId: String): Result<Unit> {
        val path = "rooms/$roomId"
        return try {
            requireUserId()
            db.collection("rooms").document(roomId).delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    suspend fun updateActiveSpeaker(
        roomId: String,
        speaking: Boolean,
        speakerName: String? = null
    ): Result<Unit> {
        val path = "rooms/$roomId"
        return try {
            val uid = requireUserId()
            val name = speakerName?.trim()?.take(40)?.ifBlank { currentDisplayName() } ?: currentDisplayName()
            val payload = mapOf(
                "activeSpeakerUid" to if (speaking) uid else "",
                "activeSpeakerName" to if (speaking) name else "",
                "updatedAt" to FieldValue.serverTimestamp()
            )
            db.collection("rooms").document(roomId).update(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun sendVoicePacket(
        roomId: String,
        memberUids: List<String>,
        audioBase64: String,
        speakerName: String? = null,
        channel: Int = 1
    ): Result<String> {
        val docRef = db.collection("rooms").document(roomId).collection("packets").document()
        val path = docRef.path
        return try {
            val uid = requireUserId()
            if (audioBase64.isBlank() || audioBase64.length > 64000) {
                return Result.failure(IllegalArgumentException("حجم الحزمة الصوتية غير صالح"))
            }
            val safeMembers = if (uid in memberUids) memberUids.take(25) else (memberUids + uid).take(25)
            val name = speakerName?.trim()?.take(40)?.ifBlank { currentDisplayName() } ?: currentDisplayName()
            val payload = mapOf(
                "senderUid" to uid,
                "senderName" to name,
                "audioBase64" to audioBase64,
                "channel" to channel.coerceIn(1, 99),
                "memberUids" to safeMembers,
                "createdAt" to FieldValue.serverTimestamp()
            )
            docRef.set(payload).await()
            Result.success(docRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun deleteVoicePacket(roomId: String, packetId: String) {
        runCatching {
            db.collection("rooms").document(roomId)
                .collection("packets").document(packetId)
                .delete().await()
        }
    }

    suspend fun updateMemberStatus(room: CloudRoom, status: String): Result<Unit> {
        val path = "rooms/${room.id}"
        return try {
            val uid = requireUserId()
            val clean = status.trim().ifBlank { "متاح" }.take(24)
            db.collection("rooms").document(room.id).update(
                mapOf(
                    "memberStatuses.$uid" to clean,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun updateMemberAvatar(room: CloudRoom, avatarBase64: String): Result<Unit> {
        val path = "rooms/${room.id}"
        return try {
            val uid = requireUserId()
            val safe = avatarBase64.take(12000)
            val value: Any = if (safe.isBlank()) FieldValue.delete() else safe
            db.collection("rooms").document(room.id).update(
                mapOf(
                    "memberAvatars.$uid" to value,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun incrementMemberTxCount(room: CloudRoom): Result<Unit> {
        val path = "rooms/${room.id}"
        return try {
            val uid = requireUserId()
            db.collection("rooms").document(room.id).update(
                mapOf(
                    "memberTxCounts.$uid" to FieldValue.increment(1),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun setChannelLock(room: CloudRoom, enabled: Boolean): Result<Unit> {
        val path = "rooms/${room.id}"
        return try {
            val uid = requireUserId()
            if (room.ownerId != uid) {
                return Result.failure(IllegalArgumentException("فقط مالك الغرفة يمكنه تغيير قفل القناة"))
            }
            db.collection("rooms").document(room.id).update(
                mapOf(
                    "channelLockEnabled" to enabled,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun sendPing(roomId: String, senderName: String? = null): Result<Unit> {
        val path = "rooms/$roomId"
        return try {
            val uid = requireUserId()
            val name = senderName?.trim()?.take(40)?.ifBlank { currentDisplayName() } ?: currentDisplayName()
            db.collection("rooms").document(roomId).update(
                mapOf(
                    "lastPingUid" to uid,
                    "lastPingName" to name,
                    "lastPingAt" to System.currentTimeMillis(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun toggleMuteMember(room: CloudRoom, targetUid: String): Result<Unit> {
        val path = "rooms/${room.id}"
        return try {
            val uid = requireUserId()
            if (room.ownerId != uid || targetUid == room.ownerId) {
                return Result.failure(IllegalArgumentException("غير مصرح"))
            }
            val updatedMuted = if (targetUid in room.mutedUids) {
                room.mutedUids.filter { it != targetUid }
            } else {
                (room.mutedUids + targetUid).distinct().take(25)
            }
            db.collection("rooms").document(room.id).update(
                mapOf(
                    "mutedUids" to updatedMuted,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun kickMember(room: CloudRoom, targetUid: String): Result<Unit> {
        val path = "rooms/${room.id}"
        return try {
            val uid = requireUserId()
            if (room.ownerId != uid || targetUid == room.ownerId) {
                return Result.failure(IllegalArgumentException("غير مصرح"))
            }
            val updatedMembers = room.memberUids.filter { it != targetUid }
            val updatedMuted = room.mutedUids.filter { it != targetUid }
            val updatedNames = room.memberNames - targetUid
            val updatedStatuses = room.memberStatuses - targetUid
            val updatedAvatars = room.memberAvatars - targetUid
            db.collection("rooms").document(room.id).update(
                mapOf(
                    "memberUids" to updatedMembers,
                    "mutedUids" to updatedMuted,
                    "memberNames" to updatedNames,
                    "memberStatuses" to updatedStatuses,
                    "memberAvatars" to updatedAvatars,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun updateRoomPasscode(room: CloudRoom, newPasscode: String): Result<Unit> {
        val path = "rooms/${room.id}"
        val clean = normalizeAsciiDigits(newPasscode.trim()).take(32)
        if (clean.length < 4) {
            return Result.failure(IllegalArgumentException("رمز الدخول يجب أن يكون 4 أحرف أو أرقام على الأقل"))
        }
        return try {
            val uid = requireUserId()
            if (room.ownerId != uid) {
                return Result.failure(IllegalArgumentException("فقط مالك الغرفة يمكنه تغيير الرمز"))
            }
            db.collection("rooms").document(room.id).update(
                mapOf(
                    "roomPasscode" to clean,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    fun observeChatMessages(roomId: String): Flow<List<RoomChatMessage>> = flow {
        val uid = requireUserId()
        val path = "rooms/$roomId/messages"
        emitAll(
            db.collection("rooms").document(roomId).collection("messages")
                .whereArrayContains("memberUids", uid)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        RoomChatMessage::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                        .sortedWith(
                            compareBy<RoomChatMessage> { it.createdAt?.seconds ?: Long.MAX_VALUE }
                                .thenBy { it.createdAt?.nanoseconds ?: Int.MAX_VALUE }
                        )
                        .takeLast(40)
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    suspend fun sendChatMessage(
        roomId: String,
        memberUids: List<String>,
        text: String,
        senderName: String? = null
    ): Result<Unit> {
        val cleanText = text.trim().take(400)
        if (cleanText.isBlank()) return Result.failure(IllegalArgumentException("الرسالة فارغة"))
        val docRef = db.collection("rooms").document(roomId).collection("messages").document()
        val path = docRef.path
        return try {
            val uid = requireUserId()
            val safeMembers = if (uid in memberUids) memberUids.take(25) else (memberUids + uid).take(25)
            val name = senderName?.trim()?.take(40)?.ifBlank { currentDisplayName() } ?: currentDisplayName()
            val payload = mapOf(
                "senderUid" to uid,
                "senderName" to name,
                "text" to cleanText,
                "memberUids" to safeMembers,
                "createdAt" to FieldValue.serverTimestamp()
            )
            docRef.set(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    private fun generateRoomCode(): String {
        val chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        return buildString(6) {
            repeat(6) {
                append(chars[Random.nextInt(chars.length)])
            }
        }
    }
}
