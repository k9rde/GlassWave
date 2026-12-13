package com.example.service

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Base64
import com.example.audio.AudioOutputRoute
import com.example.audio.AudioRouteHelper
import com.example.audio.WalkieTalkieAudioEngine
import com.example.data.CloudRadioRepository
import com.example.data.CloudRoom
import com.example.data.FirebaseSafety
import com.example.data.LocalRadioRepository
import com.example.data.LocationHelper
import com.example.data.RoomChatMessage
import com.example.data.UserSettings
import com.example.data.UserSettingsStore
import com.example.data.toArabicErrorMessage
import com.example.ui.HardwarePttBridge
import com.example.ui.RadioMode
import com.example.ui.components.encodeAvatarThumbnailBase64
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class RadioSessionState(
    val currentUserId: String = "",
    val currentUserEmail: String = "",
    val mode: RadioMode = RadioMode.PUSH_TO_TALK,
    val isPttPressed: Boolean = false,
    val isTransmitting: Boolean = false,
    val isReceiving: Boolean = false,
    val micLevel: Float = 0f,
    val myRooms: List<CloudRoom> = emptyList(),
    val activeRoom: CloudRoom? = null,
    val rogerBeepEnabled: Boolean = true,
    val hasMicPermission: Boolean = false,
    val isBusy: Boolean = false,
    val errorMessage: String? = null,
    val settings: UserSettings = UserSettings(),
    val lastVoiceSenderName: String = "",
    val canReplayVoice: Boolean = false,
    val pingBannerMessage: String? = null,
    val chatMessages: List<RoomChatMessage> = emptyList(),
    val audioRoute: AudioOutputRoute = AudioOutputRoute.SPEAKER,
    val autoMuteRemainingSec: Int = 0
)

/**
 * Process-wide singleton managing active room Firestore listeners, live audio engine,
 * cloud profile sync, and background persistence across Activity destruction.
 */
object RadioSessionManager {

    private val sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val audioEngine = WalkieTalkieAudioEngine()
    private val localState = MutableStateFlow(RadioSessionState())

    val state: StateFlow<RadioSessionState> = combine(
        localState,
        audioEngine.micLevel,
        audioEngine.isReceiving
    ) { s, micLevel, isReceiving ->
        val hasRoom = s.activeRoom != null
        val activelyTransmitting = s.hasMicPermission && hasRoom && when (s.mode) {
            RadioMode.ALWAYS_ON -> true
            RadioMode.PUSH_TO_TALK -> s.isPttPressed
            RadioMode.ALWAYS_OFF -> false
        }
        s.copy(
            isTransmitting = activelyTransmitting,
            isReceiving = if (s.mode == RadioMode.ALWAYS_OFF) false else isReceiving,
            micLevel = if (activelyTransmitting) (micLevel * s.settings.micGain).coerceIn(0f, 1f) else 0f
        )
    }.stateIn(
        scope = sessionScope,
        started = SharingStarted.Eagerly,
        initialValue = localState.value
    )

    private var appContext: Context? = null
    private var repository: CloudRadioRepository? = null
    private var localRepository: LocalRadioRepository? = null
    private var settingsStore: UserSettingsStore? = null

    private var roomsJob: Job? = null
    private var roomDetailJob: Job? = null
    private var packetsJob: Job? = null
    private var chatJob: Job? = null
    private var autoMuteJob: Job? = null
    private var profileSyncJob: Job? = null
    private var txStartedAtMs: Long = 0L
    private val playedPacketIds = LinkedHashSet<String>()
    private var initialPacketsLoaded = false
    private val lastReceivedChunks = ArrayDeque<String>()
    private val sentPacketIds = ArrayDeque<String>()
    private var activePacketRoomId: String = ""
    private var lastHandledPingAt: Long = 0L
    private var recentlyActivatedRoomId: String? = null
    private var recentlyActivatedAtMs: Long = 0L

    private fun isLocalOnlySession(): Boolean {
        return repository == null
    }

    private fun resolveUserEmail(
        user: FirebaseUser?,
        emailOverride: String?,
        storedEmail: String
    ): String {
        val candidates = listOfNotNull(
            emailOverride?.trim(),
            user?.email?.trim(),
            user?.providerData?.firstNotNullOfOrNull { info -> info.email?.trim()?.takeIf { it.isNotBlank() } },
            storedEmail.trim()
        )
        return candidates.firstOrNull { it.isNotBlank() }.orEmpty()
    }

    @Synchronized
    fun ensureInitialized(
        context: Context,
        userIdOverride: String? = null,
        emailOverride: String? = null
    ) {
        val ctx = context.applicationContext
        appContext = ctx
        if (localRepository == null) {
            localRepository = LocalRadioRepository(ctx)
        }
        val firebaseReady = FirebaseSafety.ensureFirebaseInitialized(ctx)
        val user = if (firebaseReady) runCatching { Firebase.auth.currentUser }.getOrNull() else null
        if (firebaseReady && repository == null) {
            repository = CloudRadioRepository.createIfAvailable(ctx)
        }

        val uid = if (!userIdOverride.isNullOrBlank()) userIdOverride else user?.uid.orEmpty()
        if (uid.isBlank()) return

        if (localState.value.currentUserId == uid && settingsStore != null) {
            val resolvedEmail = resolveUserEmail(user, emailOverride, localState.value.currentUserEmail)
            if (resolvedEmail.isNotBlank() && resolvedEmail != localState.value.currentUserEmail) {
                val updated = localState.value.settings.copy(userEmail = resolvedEmail)
                settingsStore?.save(updated)
                localState.update {
                    it.copy(currentUserEmail = resolvedEmail, settings = updated)
                }
            }
            if (roomsJob == null || roomsJob?.isActive != true) {
                observeRooms()
            }
            syncHardwarePttBridge()
            return
        }

        // Switching accounts cleanly
        cancelAllJobs()
        audioEngine.setMuted(false)
        recentlyActivatedRoomId = null
        recentlyActivatedAtMs = 0L
        sentPacketIds.clear()
        activePacketRoomId = ""

        val store = UserSettingsStore(ctx, uid)
        settingsStore = store
        val defaultName = user?.displayName?.takeIf { it.isNotBlank() } ?: "صديق"
        var initialSettings = store.load(defaultName = defaultName)
        val resolvedEmail = resolveUserEmail(user, emailOverride, initialSettings.userEmail)
        if (resolvedEmail.isNotBlank() && resolvedEmail != initialSettings.userEmail) {
            initialSettings = initialSettings.copy(userEmail = resolvedEmail)
            store.save(initialSettings)
        }

        val initialMode = RadioMode.entries.firstOrNull {
            it.name == initialSettings.savedRadioMode
        } ?: RadioMode.PUSH_TO_TALK

        audioEngine.rogerBeepStyle = initialSettings.rogerBeepStyle
        audioEngine.radioFxEnabled = initialSettings.radioFxEnabled
        audioEngine.noiseSuppressionEnabled = initialSettings.noiseSuppressionEnabled
        audioEngine.squelchEnabled = initialSettings.squelchEnabled
        audioEngine.setMuted(initialMode == RadioMode.ALWAYS_OFF)

        localState.value = RadioSessionState(
            currentUserId = uid,
            currentUserEmail = resolvedEmail,
            mode = initialMode,
            rogerBeepEnabled = initialSettings.rogerBeepEnabled,
            settings = initialSettings,
            hasMicPermission = android.content.pm.PackageManager.PERMISSION_GRANTED ==
                androidx.core.content.ContextCompat.checkSelfPermission(
                    ctx,
                    android.Manifest.permission.RECORD_AUDIO
                )
        )

        AudioRouteHelper.applyRoute(ctx, AudioOutputRoute.SPEAKER)
        syncHardwarePttBridge()

        if (initialMode == RadioMode.ALWAYS_OFF) {
            RadioForegroundService.stop(ctx)
            FloatingPttService.stop(ctx)
        } else if (initialSettings.floatingBubbleEnabled) {
            FloatingPttService.start(ctx)
        }

        backfillAvatarThumbnailIfNeeded(initialSettings)
        syncUserProfileFromCloud(ctx, uid, defaultName, resolvedEmail)
        observeRooms()
    }

    fun shouldStayAliveInBackground(): Boolean {
        val s = localState.value
        return s.currentUserId.isNotBlank() &&
            s.mode != RadioMode.ALWAYS_OFF &&
            s.activeRoom != null
    }

    fun activeRoomNameOrDefault(): String {
        return localState.value.activeRoom?.roomName?.takeIf { it.isNotBlank() } ?: "غرفة لاسلكي"
    }

    private fun syncUserProfileFromCloud(
        ctx: Context,
        uid: String,
        googleDefaultName: String,
        resolvedEmail: String
    ) {
        val repo = repository ?: return
        sessionScope.launch {
            repo.fetchUserProfile().onSuccess { cloud ->
                if (localState.value.currentUserId != uid) return@onSuccess
                val currentSettings = localState.value.settings
                if (cloud == null) {
                    repo.saveUserProfile(currentSettings, resolvedEmail)
                    return@onSuccess
                }

                val mergedEmail = listOf(
                    resolvedEmail,
                    cloud.email,
                    currentSettings.userEmail
                ).firstOrNull { it.isNotBlank() }.orEmpty()

                val hasCustomLocalName = currentSettings.displayName.isNotBlank() &&
                    currentSettings.displayName != "صديق" &&
                    currentSettings.displayName != googleDefaultName

                val mergedName = when {
                    cloud.displayName.isNotBlank() -> cloud.displayName.trim()
                    hasCustomLocalName -> currentSettings.displayName
                    else -> googleDefaultName.ifBlank { "صديق" }
                }

                val mergedThumb = currentSettings.avatarThumbBase64.ifBlank {
                    cloud.avatarBase64
                }

                val existingFileOk = !currentSettings.avatarUri.isNullOrBlank() &&
                    File(currentSettings.avatarUri).exists()

                var restoredAvatarUri = if (existingFileOk) currentSettings.avatarUri else null
                if (restoredAvatarUri == null && mergedThumb.isNotBlank()) {
                    restoredAvatarUri = withContext(Dispatchers.IO) {
                        runCatching {
                            val bytes = Base64.decode(mergedThumb, Base64.DEFAULT)
                            val file = File(ctx.filesDir, "avatar_${uid}_cloud.jpg")
                            file.writeBytes(bytes)
                            file.absolutePath
                        }.getOrNull()
                    }
                }

                val mergedSettings = currentSettings.copy(
                    displayName = mergedName,
                    userEmail = mergedEmail,
                    avatarUri = restoredAvatarUri ?: currentSettings.avatarUri,
                    avatarThumbBase64 = mergedThumb,
                    memberStatus = cloud.memberStatus.takeIf { it.isNotBlank() } ?: currentSettings.memberStatus,
                    glassOpacity = cloud.glassOpacity.coerceIn(0.25f, 1.0f),
                    glassTheme = cloud.glassTheme.takeIf { it.isNotBlank() } ?: currentSettings.glassTheme,
                    rogerBeepEnabled = cloud.rogerBeepEnabled,
                    rogerBeepStyle = cloud.rogerBeepStyle.takeIf { it.isNotBlank() } ?: currentSettings.rogerBeepStyle,
                    radioFxEnabled = cloud.radioFxEnabled,
                    noiseSuppressionEnabled = cloud.noiseSuppressionEnabled,
                    squelchEnabled = cloud.squelchEnabled,
                    hapticEnabled = cloud.hapticEnabled,
                    keepScreenOn = cloud.keepScreenOn,
                    volumeKeyPttEnabled = cloud.volumeKeyPttEnabled,
                    floatingBubbleEnabled = cloud.floatingBubbleEnabled,
                    autoCheckUpdatesEnabled = cloud.autoCheckUpdatesEnabled,
                    autoMuteSeconds = cloud.autoMuteSeconds.coerceIn(0, 600),
                    micGain = cloud.micGain.coerceIn(1.0f, 2.0f),
                    lastActiveRoomId = currentSettings.lastActiveRoomId.ifBlank { cloud.lastActiveRoomId }
                )

                settingsStore?.save(mergedSettings)
                audioEngine.rogerBeepStyle = mergedSettings.rogerBeepStyle
                audioEngine.radioFxEnabled = mergedSettings.radioFxEnabled
                audioEngine.noiseSuppressionEnabled = mergedSettings.noiseSuppressionEnabled
                audioEngine.squelchEnabled = mergedSettings.squelchEnabled

                localState.update {
                    it.copy(
                        currentUserEmail = mergedEmail.ifBlank { it.currentUserEmail },
                        settings = mergedSettings,
                        rogerBeepEnabled = mergedSettings.rogerBeepEnabled
                    )
                }
                syncHardwarePttBridge()

                if (mergedSettings.floatingBubbleEnabled && localState.value.mode != RadioMode.ALWAYS_OFF) {
                    FloatingPttService.start(ctx)
                }

                if (mergedEmail != cloud.email || (currentSettings.avatarThumbBase64.isNotBlank() && cloud.avatarBase64.isBlank())) {
                    repo.saveUserProfile(mergedSettings, mergedEmail)
                }

                // If activeRoom was loaded before profile restored, ensure room shows restored name/avatar
                localState.value.activeRoom?.let { active ->
                    if (active.memberNames[uid] != mergedSettings.displayName) {
                        repo.updateMemberDisplayName(active, mergedSettings.displayName)
                    }
                    if (mergedSettings.avatarThumbBase64.isNotBlank() &&
                        active.memberAvatars[uid] != mergedSettings.avatarThumbBase64
                    ) {
                        repo.updateMemberAvatar(active, mergedSettings.avatarThumbBase64)
                    }
                }
            }
        }
    }

    private fun scheduleCloudProfileSync(immediate: Boolean = false) {
        val repo = repository ?: return
        if (localState.value.currentUserId.isBlank()) return
        profileSyncJob?.cancel()
        profileSyncJob = sessionScope.launch {
            if (!immediate) {
                delay(450L)
            }
            val s = localState.value
            if (s.currentUserId.isNotBlank()) {
                repo.saveUserProfile(s.settings, s.currentUserEmail)
            }
        }
    }

    private fun backfillAvatarThumbnailIfNeeded(initialSettings: UserSettings) {
        if (initialSettings.avatarThumbBase64.isBlank() && !initialSettings.avatarUri.isNullOrBlank()) {
            sessionScope.launch(Dispatchers.IO) {
                val file = File(initialSettings.avatarUri)
                if (file.exists()) {
                    val bmp = BitmapFactory.decodeFile(file.absolutePath)
                    if (bmp != null) {
                        val thumb = encodeAvatarThumbnailBase64(bmp)
                        bmp.recycle()
                        if (thumb.isNotBlank()) {
                            updateSettings { it.copy(avatarThumbBase64 = thumb) }
                            localState.value.activeRoom?.let { room ->
                                if (isLocalOnlySession()) {
                                    localRepository?.updateAvatar(room.id, thumb)
                                } else {
                                    repository?.updateMemberAvatar(room, thumb)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun syncHardwarePttBridge() {
        val s = localState.value
        val allowPtt = s.mode == RadioMode.PUSH_TO_TALK && s.activeRoom != null
        HardwarePttBridge.isEnabled = s.settings.volumeKeyPttEnabled && allowPtt
        HardwarePttBridge.onVolumeDownPress = { onPttPressStart() }
        HardwarePttBridge.onVolumeDownRelease = { onPttPressEnd() }
        HardwarePttBridge.onFloatingStart = { onPttPressStart() }
        HardwarePttBridge.onFloatingStop = { onPttPressEnd() }
    }

    private fun syncBackgroundService(room: CloudRoom?, mode: RadioMode = localState.value.mode) {
        val ctx = appContext ?: return
        if (room != null && mode != RadioMode.ALWAYS_OFF) {
            RadioForegroundService.start(ctx, room.roomName)
        } else {
            RadioForegroundService.stop(ctx)
        }
    }

    private fun isWithinActivationGraceWindow(roomId: String?): Boolean {
        if (roomId.isNullOrBlank() || roomId != recentlyActivatedRoomId) return false
        return (System.currentTimeMillis() - recentlyActivatedAtMs) < 15_000L
    }

    private fun observeRooms() {
        val localMode = isLocalOnlySession()
        val repo = if (localMode) null else repository
        val localRepo = localRepository
        if (repo == null && localRepo == null) return

        roomsJob?.cancel()
        roomsJob = sessionScope.launch {
            val flow = if (localMode && localRepo != null) {
                localRepo.observeMyRooms(localState.value.currentUserId)
            } else {
                repo!!.observeMyRooms()
            }
            flow.catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                val root = firestoreError ?: error
                localState.update {
                    it.copy(errorMessage = toArabicErrorMessage(root, "تعذر الاتصال بالغرف السحابية"))
                }
            }.collect { rooms ->
                val currentActive = localState.value.activeRoom
                val currentActiveId = currentActive?.id

                if (recentlyActivatedRoomId != null && rooms.any { it.id == recentlyActivatedRoomId }) {
                    recentlyActivatedRoomId = null
                    recentlyActivatedAtMs = 0L
                }

                // Protect newly created/joined room during initial snapshot propagation
                val effectiveRooms = if (
                    currentActive != null &&
                    isWithinActivationGraceWindow(currentActiveId) &&
                    rooms.none { it.id == currentActiveId }
                ) {
                    (listOf(currentActive) + rooms).distinctBy { it.id }
                } else {
                    rooms
                }

                val preferredId = currentActiveId?.takeIf { it.isNotBlank() }
                    ?: localState.value.settings.lastActiveRoomId
                val matched = effectiveRooms.firstOrNull { it.id == preferredId }
                    ?: effectiveRooms.firstOrNull()

                localState.update { it.copy(myRooms = effectiveRooms, errorMessage = null) }

                if (matched != null && matched.id != currentActiveId) {
                    selectRoom(matched)
                } else if (matched != null && matched.id == currentActiveId && matched != currentActive) {
                    localState.update { it.copy(activeRoom = matched) }
                } else if (matched == null && currentActiveId != null && !isWithinActivationGraceWindow(currentActiveId)) {
                    clearActiveRoomState()
                }
            }
        }
    }

    private fun clearActiveRoomState(notice: String? = null) {
        stopAllTransmission()
        roomDetailJob?.cancel()
        packetsJob?.cancel()
        chatJob?.cancel()
        recentlyActivatedRoomId = null
        recentlyActivatedAtMs = 0L
        if (localState.value.settings.lastActiveRoomId.isNotBlank()) {
            val cleared = localState.value.settings.copy(lastActiveRoomId = "")
            settingsStore?.save(cleared)
            localState.update {
                it.copy(
                    activeRoom = null,
                    settings = cleared,
                    chatMessages = emptyList(),
                    errorMessage = notice ?: it.errorMessage
                )
            }
            scheduleCloudProfileSync(immediate = false)
        } else {
            localState.update {
                it.copy(
                    activeRoom = null,
                    chatMessages = emptyList(),
                    errorMessage = notice ?: it.errorMessage
                )
            }
        }
        syncBackgroundService(null)
        syncHardwarePttBridge()
    }

    fun selectRoom(room: CloudRoom, markRecentlyActivated: Boolean = false) {
        if (markRecentlyActivated) {
            recentlyActivatedRoomId = room.id
            recentlyActivatedAtMs = System.currentTimeMillis()
        }

        val inAlwaysOff = localState.value.mode == RadioMode.ALWAYS_OFF
        val alreadyWatching = when {
            inAlwaysOff -> false
            isLocalOnlySession() -> roomDetailJob?.isActive == true
            else -> packetsJob?.isActive == true
        }
        if (localState.value.activeRoom?.id == room.id && (alreadyWatching || inAlwaysOff)) {
            syncBackgroundService(room)
            return
        }

        stopAllTransmission()
        lastReceivedChunks.clear()
        lastHandledPingAt = room.lastPingAt
        sentPacketIds.clear()
        activePacketRoomId = room.id

        val currentSettings = localState.value.settings
        val updatedSettings = if (currentSettings.lastActiveRoomId != room.id) {
            currentSettings.copy(lastActiveRoomId = room.id).also {
                settingsStore?.save(it)
            }
        } else {
            currentSettings
        }

        localState.update {
            it.copy(
                activeRoom = room,
                settings = updatedSettings,
                myRooms = if (it.myRooms.any { r -> r.id == room.id }) {
                    it.myRooms.map { r -> if (r.id == room.id) room else r }
                } else {
                    listOf(room) + it.myRooms
                },
                errorMessage = null,
                canReplayVoice = false,
                lastVoiceSenderName = "",
                chatMessages = emptyList()
            )
        }
        if (updatedSettings !== currentSettings) {
            scheduleCloudProfileSync(immediate = false)
        }

        syncHardwarePttBridge()
        syncBackgroundService(room)

        val uid = localState.value.currentUserId
        val thumb = updatedSettings.avatarThumbBase64
        val displayName = updatedSettings.displayName.trim()
        if (displayName.isNotBlank() && room.memberNames[uid] != displayName) {
            sessionScope.launch {
                if (isLocalOnlySession()) {
                    localRepository?.updateDisplayName(room.id, displayName)
                } else {
                    repository?.updateMemberDisplayName(room, displayName)
                }
            }
        }
        if (thumb.isNotBlank() && room.memberAvatars[uid] != thumb) {
            sessionScope.launch {
                if (isLocalOnlySession()) {
                    localRepository?.updateAvatar(room.id, thumb)
                } else {
                    repository?.updateMemberAvatar(room, thumb)
                }
            }
        }

        if (!inAlwaysOff) {
            attachRoomListeners(room.id)
            if (localState.value.mode == RadioMode.ALWAYS_ON && localState.value.hasMicPermission) {
                beginCloudTransmission()
            }
        }
    }

    private fun attachRoomListeners(roomId: String) {
        val uid = localState.value.currentUserId
        val localMode = isLocalOnlySession()
        val repo = if (localMode) null else repository
        val localRepo = localRepository
        if (repo == null && localRepo == null) return

        roomDetailJob?.cancel()
        packetsJob?.cancel()
        chatJob?.cancel()
        playedPacketIds.clear()
        initialPacketsLoaded = false

        if (localMode && localRepo != null) {
            roomDetailJob = sessionScope.launch {
                localRepo.observeRoom(roomId, uid).collect { updatedRoom ->
                    if (updatedRoom != null && localState.value.mode != RadioMode.ALWAYS_OFF) {
                        localState.update { it.copy(activeRoom = updatedRoom) }
                    }
                }
            }
            chatJob = sessionScope.launch {
                localRepo.observeChatMessages(roomId).collect { messages ->
                    localState.update { it.copy(chatMessages = messages) }
                }
            }
            return
        }

        val cloudRepo = repo ?: return
        roomDetailJob = sessionScope.launch {
            cloudRepo.observeRoom(roomId)
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                }
                .collect { updatedRoom ->
                    if (updatedRoom == null) {
                        if (!isWithinActivationGraceWindow(roomId) &&
                            localState.value.activeRoom?.id == roomId
                        ) {
                            clearActiveRoomState("تم إغلاق الغرفة من قِبل المالك")
                        }
                        return@collect
                    }
                    if (uid.isNotBlank() && uid !in updatedRoom.memberUids) {
                        if (!isWithinActivationGraceWindow(roomId) &&
                            localState.value.activeRoom?.id == roomId
                        ) {
                            clearActiveRoomState("تمت إزالتك من الغرفة")
                        }
                        return@collect
                    }

                    if (localState.value.mode != RadioMode.ALWAYS_OFF) {
                        if (updatedRoom.lastPingAt > lastHandledPingAt &&
                            updatedRoom.lastPingUid.isNotBlank() &&
                            updatedRoom.lastPingUid != uid
                        ) {
                            lastHandledPingAt = updatedRoom.lastPingAt
                            audioEngine.playPingSiren()
                            val sender = updatedRoom.lastPingName.ifBlank { "صديق" }
                            localState.update { it.copy(pingBannerMessage = "نداء عاجل من $sender!") }
                            sessionScope.launch {
                                delay(4500L)
                                localState.update { it.copy(pingBannerMessage = null) }
                            }
                        } else if (updatedRoom.lastPingAt > lastHandledPingAt) {
                            lastHandledPingAt = updatedRoom.lastPingAt
                        }

                        if (uid in updatedRoom.mutedUids && localState.value.isTransmitting) {
                            stopAllTransmission(playTone = false)
                        }
                        localState.update { it.copy(activeRoom = updatedRoom) }
                    }
                }
        }

        packetsJob = sessionScope.launch {
            cloudRepo.observeVoicePackets(roomId)
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                }
                .collect { packets ->
                    if (!initialPacketsLoaded) {
                        packets.forEach { playedPacketIds.add(it.id) }
                        initialPacketsLoaded = true
                        return@collect
                    }

                    val ordered = packets.reversed()
                    for (packet in ordered) {
                        if (packet.id.isNotBlank() && playedPacketIds.add(packet.id)) {
                            if (playedPacketIds.size > 120) {
                                playedPacketIds.iterator().let { iter ->
                                    if (iter.hasNext()) {
                                        iter.next()
                                        iter.remove()
                                    }
                                }
                            }
                            if (packet.senderUid != uid &&
                                localState.value.mode != RadioMode.ALWAYS_OFF
                            ) {
                                if (localState.value.lastVoiceSenderName != packet.senderName) {
                                    lastReceivedChunks.clear()
                                }
                                if (lastReceivedChunks.size >= 24) {
                                    lastReceivedChunks.removeFirst()
                                }
                                lastReceivedChunks.addLast(packet.audioBase64)
                                localState.update {
                                    it.copy(
                                        lastVoiceSenderName = packet.senderName,
                                        canReplayVoice = lastReceivedChunks.isNotEmpty()
                                    )
                                }
                                audioEngine.playIncomingAudio(packet.audioBase64)
                            }
                        }
                    }
                }
        }

        chatJob = sessionScope.launch {
            cloudRepo.observeChatMessages(roomId)
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                }
                .collect { messages ->
                    localState.update { it.copy(chatMessages = messages) }
                }
        }
    }

    fun replayLastVoiceMessage() {
        val chunks = lastReceivedChunks.toList()
        if (chunks.isEmpty() || localState.value.mode == RadioMode.ALWAYS_OFF) return
        sessionScope.launch {
            for (chunk in chunks) {
                audioEngine.playIncomingAudio(chunk)
                delay(240L)
            }
        }
    }

    fun sendPing() {
        val room = localState.value.activeRoom ?: return
        audioEngine.playPingSiren()
        if (isLocalOnlySession()) {
            val sender = localState.value.settings.displayName.ifBlank { "صديق" }
            localState.update { it.copy(pingBannerMessage = "نداء عاجل من $sender!") }
            sessionScope.launch {
                delay(3500L)
                localState.update { it.copy(pingBannerMessage = null) }
            }
            return
        }
        sessionScope.launch {
            repository?.sendPing(room.id, localState.value.settings.displayName)
        }
    }

    fun toggleMuteMember(targetUid: String) {
        val room = localState.value.activeRoom ?: return
        if (isLocalOnlySession()) return
        sessionScope.launch {
            repository?.toggleMuteMember(room, targetUid)
        }
    }

    fun kickMember(targetUid: String) {
        val room = localState.value.activeRoom ?: return
        if (isLocalOnlySession()) return
        sessionScope.launch {
            repository?.kickMember(room, targetUid)
        }
    }

    fun updateRoomPasscode(newPasscode: String) {
        val room = localState.value.activeRoom ?: return
        sessionScope.launch {
            val result = if (isLocalOnlySession()) {
                localRepository?.updatePasscode(room.id, newPasscode)
            } else {
                repository?.updateRoomPasscode(room, newPasscode)
            }
            result?.onFailure { err ->
                localState.update {
                    it.copy(errorMessage = toArabicErrorMessage(err, "تعذر تحديث رمز الدخول"))
                }
            }
        }
    }

    fun sendChatMessage(text: String) {
        val room = localState.value.activeRoom ?: return
        sessionScope.launch {
            if (isLocalOnlySession()) {
                localRepository?.sendChatMessage(
                    roomId = room.id,
                    uid = localState.value.currentUserId,
                    senderName = localState.value.settings.displayName,
                    text = text
                )
            } else {
                repository?.sendChatMessage(
                    roomId = room.id,
                    memberUids = room.memberUids,
                    text = text,
                    senderName = localState.value.settings.displayName
                )
            }
        }
    }

    fun cycleAudioRoute() {
        val ctx = appContext ?: return
        val next = when (localState.value.audioRoute) {
            AudioOutputRoute.SPEAKER -> AudioOutputRoute.EARPIECE
            AudioOutputRoute.EARPIECE -> AudioOutputRoute.BLUETOOTH
            AudioOutputRoute.BLUETOOTH -> AudioOutputRoute.SPEAKER
        }
        val applied = AudioRouteHelper.applyRoute(ctx, next)
        if (!applied && next == AudioOutputRoute.BLUETOOTH) {
            AudioRouteHelper.applyRoute(ctx, AudioOutputRoute.SPEAKER)
            localState.update {
                it.copy(
                    audioRoute = AudioOutputRoute.SPEAKER,
                    errorMessage = "لم يتم العثور على سماعة بلوتوث متصلة — تم التحويل للسماعة الخارجية"
                )
            }
        } else {
            localState.update { it.copy(audioRoute = next, errorMessage = null) }
        }
    }

    fun setMemberStatus(status: String) {
        val clean = status.trim().ifBlank { "متاح" }.take(24)
        updateSettings { it.copy(memberStatus = clean) }
        val room = localState.value.activeRoom ?: return
        sessionScope.launch {
            if (isLocalOnlySession()) {
                localRepository?.updateStatus(room.id, clean)
            } else {
                repository?.updateMemberStatus(room, clean)
            }
        }
    }

    fun toggleChannelLock() {
        val room = localState.value.activeRoom ?: return
        if (room.ownerId != localState.value.currentUserId) return
        sessionScope.launch {
            if (isLocalOnlySession()) {
                localRepository?.toggleChannelLock(room.id, !room.channelLockEnabled)
            } else {
                repository?.setChannelLock(room, !room.channelLockEnabled)
                    ?.onFailure { err ->
                        localState.update {
                            it.copy(errorMessage = toArabicErrorMessage(err, "تعذر تغيير حالة قفل البث"))
                        }
                    }
            }
        }
    }

    fun sendQuickLocation(onResult: (Boolean, String) -> Unit) {
        val ctx = appContext ?: return
        val room = localState.value.activeRoom
        if (room == null) {
            onResult(false, "انضم إلى غرفة أولاً لإرسال موقعك")
            return
        }
        sessionScope.launch {
            val link = LocationHelper.getQuickMapsLink(ctx)
            if (link == null) {
                onResult(false, "تعذر تحديد الموقع الحالي، تأكد من تفعيل GPS")
            } else {
                val msgText = "موقعي الحالي:\n$link"
                if (isLocalOnlySession()) {
                    localRepository?.sendChatMessage(
                        roomId = room.id,
                        uid = localState.value.currentUserId,
                        senderName = localState.value.settings.displayName,
                        text = msgText
                    )
                } else {
                    repository?.sendChatMessage(
                        roomId = room.id,
                        memberUids = room.memberUids,
                        text = msgText,
                        senderName = localState.value.settings.displayName
                    )
                }
                onResult(true, "تم إرسال موقعك في دردشة الغرفة")
            }
        }
    }

    fun clearErrorMessage() {
        localState.update { it.copy(errorMessage = null) }
    }

    fun saveProfileAvatar(avatarFilePath: String, thumbBase64: String) {
        val oldPath = localState.value.settings.avatarUri
        updateSettings {
            it.copy(
                avatarUri = avatarFilePath,
                avatarThumbBase64 = thumbBase64
            )
        }
        scheduleCloudProfileSync(immediate = true)
        if (!oldPath.isNullOrBlank() && oldPath != avatarFilePath) {
            runCatching {
                val oldFile = File(oldPath)
                if (oldFile.exists() && oldFile.parentFile == appContext?.filesDir) {
                    oldFile.delete()
                }
            }
        }
        val active = localState.value.activeRoom
        if (active != null && thumbBase64.isNotBlank()) {
            sessionScope.launch {
                if (isLocalOnlySession()) {
                    localRepository?.updateAvatar(active.id, thumbBase64)
                } else {
                    repository?.updateMemberAvatar(active, thumbBase64)
                }
            }
        }
    }

    fun createRoom(roomName: String, passcode: String) {
        if (localState.value.mode == RadioMode.ALWAYS_OFF) {
            exitAlwaysOff(RadioMode.PUSH_TO_TALK)
        }
        sessionScope.launch {
            localState.update { it.copy(isBusy = true, errorMessage = null) }
            val result = if (isLocalOnlySession()) {
                localRepository?.createLocalRoom(
                    uid = localState.value.currentUserId,
                    roomName = roomName,
                    passcode = passcode,
                    creatorName = localState.value.settings.displayName,
                    creatorStatus = localState.value.settings.memberStatus,
                    creatorAvatar = localState.value.settings.avatarThumbBase64
                )
            } else {
                repository?.createRoom(
                    roomName = roomName,
                    passcode = passcode,
                    creatorName = localState.value.settings.displayName,
                    creatorStatus = localState.value.settings.memberStatus,
                    creatorAvatar = localState.value.settings.avatarThumbBase64
                )
            }
            if (result == null) {
                localState.update {
                    it.copy(isBusy = false, errorMessage = "تعذر الوصول لخدمة الغرف")
                }
                return@launch
            }
            result
                .onSuccess { room ->
                    localState.update { it.copy(isBusy = false) }
                    selectRoom(room, markRecentlyActivated = true)
                }
                .onFailure { err ->
                    localState.update {
                        it.copy(
                            isBusy = false,
                            errorMessage = toArabicErrorMessage(err, "تعذر إنشاء الغرفة")
                        )
                    }
                }
        }
    }

    fun joinRoomByCode(code: String, passcode: String) {
        if (localState.value.mode == RadioMode.ALWAYS_OFF) {
            exitAlwaysOff(RadioMode.PUSH_TO_TALK)
        }
        sessionScope.launch {
            localState.update { it.copy(isBusy = true, errorMessage = null) }
            val result = if (isLocalOnlySession()) {
                localRepository?.joinLocalRoom(
                    uid = localState.value.currentUserId,
                    rawCode = code,
                    passcode = passcode,
                    memberName = localState.value.settings.displayName,
                    memberStatus = localState.value.settings.memberStatus,
                    memberAvatar = localState.value.settings.avatarThumbBase64
                )
            } else {
                repository?.joinRoomByCode(
                    rawCode = code,
                    passcode = passcode,
                    memberName = localState.value.settings.displayName,
                    memberStatus = localState.value.settings.memberStatus,
                    memberAvatar = localState.value.settings.avatarThumbBase64
                )
            }
            if (result == null) {
                localState.update {
                    it.copy(isBusy = false, errorMessage = "تعذر الوصول لخدمة الغرف")
                }
                return@launch
            }
            result
                .onSuccess { room ->
                    localState.update { it.copy(isBusy = false) }
                    selectRoom(room, markRecentlyActivated = true)
                }
                .onFailure { err ->
                    localState.update {
                        it.copy(
                            isBusy = false,
                            errorMessage = toArabicErrorMessage(err, "تعذر الانضمام للغرفة")
                        )
                    }
                }
        }
    }

    fun leaveActiveRoom() {
        val room = localState.value.activeRoom ?: return
        sessionScope.launch {
            stopAllTransmission()
            localState.update { it.copy(isBusy = true, errorMessage = null) }
            if (isLocalOnlySession()) {
                localRepository?.deleteRoom(room.id)
                localState.update { it.copy(isBusy = false) }
                clearActiveRoomState()
                return@launch
            }
            repository?.leaveRoom(room)
                ?.onSuccess {
                    localState.update { it.copy(isBusy = false) }
                    clearActiveRoomState()
                }
                ?.onFailure { err ->
                    localState.update {
                        it.copy(
                            isBusy = false,
                            errorMessage = toArabicErrorMessage(err, "تعذر الخروج من الغرفة")
                        )
                    }
                }
        }
    }

    fun deleteActiveRoom() {
        val room = localState.value.activeRoom ?: return
        if (room.ownerId != localState.value.currentUserId) return
        sessionScope.launch {
            stopAllTransmission()
            localState.update { it.copy(isBusy = true, errorMessage = null) }
            if (isLocalOnlySession()) {
                localRepository?.deleteRoom(room.id)
                localState.update { it.copy(isBusy = false) }
                clearActiveRoomState()
                return@launch
            }
            repository?.deleteRoom(room.id)
                ?.onSuccess {
                    localState.update { it.copy(isBusy = false) }
                    clearActiveRoomState()
                }
                ?.onFailure { err ->
                    localState.update {
                        it.copy(
                            isBusy = false,
                            errorMessage = toArabicErrorMessage(err, "تعذر حذف الغرفة")
                        )
                    }
                }
        }
    }

    fun updateSettings(transform: (UserSettings) -> UserSettings) {
        val previous = localState.value.settings
        val updated = transform(previous)
        if (updated == previous) return

        settingsStore?.save(updated)
        audioEngine.rogerBeepStyle = updated.rogerBeepStyle
        audioEngine.radioFxEnabled = updated.radioFxEnabled
        audioEngine.noiseSuppressionEnabled = updated.noiseSuppressionEnabled
        audioEngine.squelchEnabled = updated.squelchEnabled
        localState.update {
            it.copy(
                settings = updated,
                rogerBeepEnabled = updated.rogerBeepEnabled
            )
        }
        syncHardwarePttBridge()
        syncBackgroundService(localState.value.activeRoom)
        val ctx = appContext
        if (ctx != null && updated.floatingBubbleEnabled != previous.floatingBubbleEnabled) {
            if (updated.floatingBubbleEnabled && localState.value.mode != RadioMode.ALWAYS_OFF) {
                FloatingPttService.start(ctx)
            } else {
                FloatingPttService.stop(ctx)
            }
        }
        if (updated.displayName != previous.displayName) {
            val active = localState.value.activeRoom
            if (active != null) {
                sessionScope.launch {
                    if (isLocalOnlySession()) {
                        localRepository?.updateDisplayName(active.id, updated.displayName)
                    } else {
                        repository?.updateMemberDisplayName(active, updated.displayName)
                    }
                }
            }
        }

        val onlyStatsChanged = updated.copy(
            totalTxSeconds = previous.totalTxSeconds,
            totalTxCount = previous.totalTxCount
        ) == previous

        if (!onlyStatsChanged) {
            val profileIdentityChanged = updated.displayName != previous.displayName ||
                updated.avatarThumbBase64 != previous.avatarThumbBase64 ||
                updated.memberStatus != previous.memberStatus
            scheduleCloudProfileSync(immediate = profileIdentityChanged)
        }
    }

    fun onMicPermissionChanged(granted: Boolean) {
        localState.update { it.copy(hasMicPermission = granted) }
        if (granted && localState.value.mode == RadioMode.ALWAYS_ON && localState.value.activeRoom != null) {
            beginCloudTransmission()
        }
    }

    fun onPttPressStart() {
        val current = localState.value
        if (!current.hasMicPermission || current.mode != RadioMode.PUSH_TO_TALK) return
        if (current.activeRoom == null || current.isPttPressed) return
        localState.update { it.copy(isPttPressed = true) }
        beginCloudTransmission()
    }

    fun onPttPressEnd() {
        val current = localState.value
        if (!current.isPttPressed) return
        localState.update { it.copy(isPttPressed = false) }
        if (current.mode == RadioMode.PUSH_TO_TALK) {
            stopAllTransmission(playTone = current.rogerBeepEnabled)
        }
    }

    fun toggleAlwaysOn() {
        val current = localState.value
        if (!current.hasMicPermission) return
        if (current.mode == RadioMode.ALWAYS_OFF) {
            exitAlwaysOff(RadioMode.ALWAYS_ON)
            return
        }
        if (current.activeRoom == null) return
        if (current.mode == RadioMode.ALWAYS_ON) {
            val newMode = RadioMode.PUSH_TO_TALK
            updateSettings { it.copy(savedRadioMode = newMode.name) }
            localState.update { it.copy(mode = newMode, isPttPressed = false) }
            audioEngine.setMuted(false)
            stopAllTransmission(playTone = current.rogerBeepEnabled)
            syncHardwarePttBridge()
            syncBackgroundService(current.activeRoom, newMode)
        } else {
            val newMode = RadioMode.ALWAYS_ON
            updateSettings { it.copy(savedRadioMode = newMode.name) }
            localState.update { it.copy(mode = newMode, isPttPressed = false) }
            audioEngine.setMuted(false)
            syncHardwarePttBridge()
            syncBackgroundService(current.activeRoom, newMode)
            beginCloudTransmission()
        }
    }

    fun toggleAlwaysOff() {
        if (localState.value.mode == RadioMode.ALWAYS_OFF) {
            exitAlwaysOff(RadioMode.PUSH_TO_TALK)
        } else {
            enterAlwaysOff()
        }
    }

    fun enterAlwaysOff(context: Context? = null) {
        if (context != null && appContext == null) {
            ensureInitialized(context)
        }
        val current = localState.value
        val updatedSettings = current.settings.copy(savedRadioMode = RadioMode.ALWAYS_OFF.name)
        settingsStore?.save(updatedSettings)
        stopAllTransmission(playTone = false)
        autoMuteJob?.cancel()
        roomDetailJob?.cancel()
        packetsJob?.cancel()
        chatJob?.cancel()
        autoMuteJob = null
        roomDetailJob = null
        packetsJob = null
        chatJob = null
        audioEngine.setMuted(true)
        localState.update {
            it.copy(
                mode = RadioMode.ALWAYS_OFF,
                isPttPressed = false,
                settings = updatedSettings,
                autoMuteRemainingSec = 0
            )
        }
        syncHardwarePttBridge()
        appContext?.let { ctx ->
            RadioForegroundService.stop(ctx)
            FloatingPttService.stop(ctx)
        }
    }

    private fun exitAlwaysOff(targetMode: RadioMode) {
        val current = localState.value
        val updatedSettings = current.settings.copy(savedRadioMode = targetMode.name)
        settingsStore?.save(updatedSettings)
        audioEngine.setMuted(false)
        localState.update {
            it.copy(
                mode = targetMode,
                isPttPressed = false,
                settings = updatedSettings
            )
        }
        syncHardwarePttBridge()
        appContext?.let { ctx ->
            if (updatedSettings.floatingBubbleEnabled) {
                FloatingPttService.start(ctx)
            }
        }
        observeRooms()
        val room = localState.value.activeRoom
        if (room != null) {
            syncBackgroundService(room, targetMode)
            attachRoomListeners(room.id)
            if (targetMode == RadioMode.ALWAYS_ON && localState.value.hasMicPermission) {
                beginCloudTransmission()
            }
        }
    }

    fun toggleRogerBeep() {
        updateSettings { it.copy(rogerBeepEnabled = !it.rogerBeepEnabled) }
    }

    private fun beginCloudTransmission() {
        val room = localState.value.activeRoom ?: return
        val uid = localState.value.currentUserId
        if (uid in room.mutedUids) {
            localState.update {
                it.copy(
                    isPttPressed = false,
                    errorMessage = "تم كتمك من قبل مالك الغرفة"
                )
            }
            return
        }
        if (room.channelLockEnabled &&
            room.activeSpeakerUid.isNotBlank() &&
            room.activeSpeakerUid != uid &&
            room.ownerId != uid
        ) {
            val who = room.activeSpeakerName.ifBlank { "عضو" }
            localState.update {
                it.copy(
                    isPttPressed = false,
                    mode = if (it.mode == RadioMode.ALWAYS_ON) RadioMode.PUSH_TO_TALK else it.mode,
                    errorMessage = "البث مقفول حالياً ($who يتحدث)"
                )
            }
            return
        }

        txStartedAtMs = System.currentTimeMillis()
        val speakerName = localState.value.settings.displayName
        if (!isLocalOnlySession()) {
            sessionScope.launch {
                repository?.updateActiveSpeaker(room.id, speaking = true, speakerName = speakerName)
            }
        }

        autoMuteJob?.cancel()
        val autoLimit = localState.value.settings.autoMuteSeconds
        if (localState.value.mode == RadioMode.ALWAYS_ON && autoLimit > 0) {
            autoMuteJob = sessionScope.launch {
                for (rem in autoLimit downTo 1) {
                    localState.update { it.copy(autoMuteRemainingSec = rem) }
                    delay(1000L)
                }
                localState.update { it.copy(autoMuteRemainingSec = 0) }
                if (localState.value.mode == RadioMode.ALWAYS_ON) {
                    toggleAlwaysOn()
                }
            }
        } else {
            localState.update { it.copy(autoMuteRemainingSec = 0) }
        }

        audioEngine.startTransmitting(
            playTone = localState.value.rogerBeepEnabled,
            onChunkEncoded = { audioBase64 ->
                val active = localState.value.activeRoom ?: return@startTransmitting
                if (!isLocalOnlySession()) {
                    sessionScope.launch {
                        val packetId = repository?.sendVoicePacket(
                            roomId = active.id,
                            memberUids = active.memberUids,
                            audioBase64 = audioBase64,
                            speakerName = localState.value.settings.displayName,
                            channel = 1
                        )?.getOrNull()
                        if (!packetId.isNullOrBlank()) {
                            if (activePacketRoomId != active.id) {
                                sentPacketIds.clear()
                                activePacketRoomId = active.id
                            }
                            sentPacketIds.addLast(packetId)
                            if (sentPacketIds.size > 10) {
                                val oldest = sentPacketIds.removeFirst()
                                repository?.deleteVoicePacket(active.id, oldest)
                            }
                        }
                    }
                }
            }
        )
    }

    private fun stopAllTransmission(playTone: Boolean = false) {
        autoMuteJob?.cancel()
        autoMuteJob = null
        localState.update { it.copy(autoMuteRemainingSec = 0) }
        audioEngine.stopTransmitting(playTone = playTone)

        val room = localState.value.activeRoom
        if (txStartedAtMs > 0L) {
            val elapsedSec = ((System.currentTimeMillis() - txStartedAtMs) / 1000L).coerceAtLeast(1L)
            txStartedAtMs = 0L
            updateSettings {
                it.copy(
                    totalTxSeconds = it.totalTxSeconds + elapsedSec,
                    totalTxCount = it.totalTxCount + 1
                )
            }
            if (room != null) {
                sessionScope.launch {
                    if (isLocalOnlySession()) {
                        localRepository?.incrementTxCount(room.id)
                    } else {
                        repository?.incrementMemberTxCount(room)
                    }
                }
            }
        }
        if (room != null && !isLocalOnlySession()) {
            sessionScope.launch {
                repository?.updateActiveSpeaker(room.id, speaking = false)
            }
        }
    }

    private fun cancelAllJobs() {
        autoMuteJob?.cancel()
        roomsJob?.cancel()
        roomDetailJob?.cancel()
        packetsJob?.cancel()
        chatJob?.cancel()
        profileSyncJob?.cancel()
        autoMuteJob = null
        roomsJob = null
        roomDetailJob = null
        packetsJob = null
        chatJob = null
        profileSyncJob = null
    }

    fun shutdownCurrentSession(context: Context) {
        stopAllTransmission(playTone = false)
        cancelAllJobs()
        audioEngine.setMuted(true)
        HardwarePttBridge.isEnabled = false
        HardwarePttBridge.onVolumeDownPress = null
        HardwarePttBridge.onVolumeDownRelease = null
        HardwarePttBridge.onFloatingStart = null
        HardwarePttBridge.onFloatingStop = null
        RadioForegroundService.stop(context)
        FloatingPttService.stop(context)
        settingsStore = null
        recentlyActivatedRoomId = null
        recentlyActivatedAtMs = 0L
        sentPacketIds.clear()
        activePacketRoomId = ""
        localState.value = RadioSessionState()
    }
}
