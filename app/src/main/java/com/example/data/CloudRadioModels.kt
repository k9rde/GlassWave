package com.example.data

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

@Keep
@IgnoreExtraProperties
data class CloudRoom(
    @DocumentId val id: String = "",
    val ownerId: String = "",
    val roomCode: String = "",
    val roomName: String = "",
    val roomPasscode: String = "",
    val memberUids: List<String> = emptyList(),
    val memberNames: Map<String, String> = emptyMap(),
    val memberStatuses: Map<String, String> = emptyMap(),
    val memberAvatars: Map<String, String> = emptyMap(),
    val memberTxCounts: Map<String, Int> = emptyMap(),
    val channelLockEnabled: Boolean = false,
    val mutedUids: List<String> = emptyList(),
    val lastPingUid: String = "",
    val lastPingName: String = "",
    val lastPingAt: Long = 0L,
    val activeSpeakerUid: String = "",
    val activeSpeakerName: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class VoicePacket(
    @DocumentId val id: String = "",
    val senderUid: String = "",
    val senderName: String = "",
    val audioBase64: String = "",
    val channel: Int = 1,
    val memberUids: List<String> = emptyList(),
    @ServerTimestamp val createdAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class RoomChatMessage(
    @DocumentId val id: String = "",
    val senderUid: String = "",
    val senderName: String = "",
    val text: String = "",
    val memberUids: List<String> = emptyList(),
    @ServerTimestamp val createdAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CloudUserProfile(
    @DocumentId val uid: String = "",
    val email: String = "",
    val displayName: String = "",
    val avatarBase64: String = "",
    val memberStatus: String = "متاح",
    val glassOpacity: Float = 0.75f,
    val glassTheme: String = "CYAN",
    val rogerBeepEnabled: Boolean = true,
    val rogerBeepStyle: String = "CLASSIC",
    val radioFxEnabled: Boolean = false,
    val noiseSuppressionEnabled: Boolean = true,
    val squelchEnabled: Boolean = true,
    val hapticEnabled: Boolean = true,
    val keepScreenOn: Boolean = true,
    val volumeKeyPttEnabled: Boolean = true,
    val floatingBubbleEnabled: Boolean = false,
    val autoCheckUpdatesEnabled: Boolean = true,
    val autoMuteSeconds: Int = 0,
    val micGain: Float = 1.2f,
    val lastActiveRoomId: String = "",
    @ServerTimestamp val updatedAt: Timestamp? = null
)
