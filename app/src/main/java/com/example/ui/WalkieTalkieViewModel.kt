package com.example.ui

import android.app.Application
import android.content.Context
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.audio.AudioOutputRoute
import com.example.data.ApkInstallOutcome
import com.example.data.AppUpdateChecker
import com.example.data.AppUpdateInfo
import com.example.data.CloudRoom
import com.example.data.RoomChatMessage
import com.example.data.UserSettings
import com.example.service.RadioSessionManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

enum class RadioMode {
    PUSH_TO_TALK,
    ALWAYS_ON,
    ALWAYS_OFF
}

private data class UiLocalOverlayState(
    val refreshRateHz: Int = 120,
    val availableUpdate: AppUpdateInfo? = null,
    val showUpdateDialog: Boolean = false,
    val isCheckingUpdate: Boolean = false,
    val updateCheckMessage: String? = null,
    val isDownloadingUpdate: Boolean = false,
    val updateDownloadProgress: Int = 0,
    val updateDownloadDetail: String = "",
    val downloadedUpdateFilePath: String? = null,
    val pendingInstallAfterPermission: Boolean = false,
    val updateDownloadError: String? = null
)

data class WalkieTalkieUiState(
    val mode: RadioMode = RadioMode.PUSH_TO_TALK,
    val isPttPressed: Boolean = false,
    val isTransmitting: Boolean = false,
    val isReceiving: Boolean = false,
    val micLevel: Float = 0f,
    val myRooms: List<CloudRoom> = emptyList(),
    val activeRoom: CloudRoom? = null,
    val rogerBeepEnabled: Boolean = true,
    val refreshRateHz: Int = 120,
    val hasMicPermission: Boolean = false,
    val isBusy: Boolean = false,
    val errorMessage: String? = null,
    val settings: UserSettings = UserSettings(),
    val currentUserId: String = "",
    val currentUserEmail: String = "",
    val isGuest: Boolean = false,
    val availableUpdate: AppUpdateInfo? = null,
    val showUpdateDialog: Boolean = false,
    val isCheckingUpdate: Boolean = false,
    val updateCheckMessage: String? = null,
    val isDownloadingUpdate: Boolean = false,
    val updateDownloadProgress: Int = 0,
    val updateDownloadDetail: String = "",
    val downloadedUpdateFilePath: String? = null,
    val pendingInstallAfterPermission: Boolean = false,
    val updateDownloadError: String? = null,
    val lastVoiceSenderName: String = "",
    val canReplayVoice: Boolean = false,
    val pingBannerMessage: String? = null,
    val chatMessages: List<RoomChatMessage> = emptyList(),
    val audioRoute: AudioOutputRoute = AudioOutputRoute.SPEAKER,
    val autoMuteRemainingSec: Int = 0
)

class WalkieTalkieViewModel(
    application: Application,
    currentUserId: String
) : AndroidViewModel(application) {

    private val overlayState = MutableStateFlow(UiLocalOverlayState())
    private var updateDownloadJob: Job? = null

    init {
        RadioSessionManager.ensureInitialized(application, currentUserId)
        if (RadioSessionManager.state.value.settings.autoCheckUpdatesEnabled) {
            checkForUpdates(manual = false)
        }
    }

    val uiState: StateFlow<WalkieTalkieUiState> = combine(
        RadioSessionManager.state,
        overlayState
    ) { session, overlay ->
        WalkieTalkieUiState(
            mode = session.mode,
            isPttPressed = session.isPttPressed,
            isTransmitting = session.isTransmitting,
            isReceiving = session.isReceiving,
            micLevel = session.micLevel,
            myRooms = session.myRooms,
            activeRoom = session.activeRoom,
            rogerBeepEnabled = session.rogerBeepEnabled,
            refreshRateHz = overlay.refreshRateHz,
            hasMicPermission = session.hasMicPermission,
            isBusy = session.isBusy,
            errorMessage = session.errorMessage,
            settings = session.settings,
            currentUserId = session.currentUserId,
            currentUserEmail = session.currentUserEmail,
            isGuest = session.isGuest,
            availableUpdate = overlay.availableUpdate,
            showUpdateDialog = overlay.showUpdateDialog,
            isCheckingUpdate = overlay.isCheckingUpdate,
            updateCheckMessage = overlay.updateCheckMessage,
            isDownloadingUpdate = overlay.isDownloadingUpdate,
            updateDownloadProgress = overlay.updateDownloadProgress,
            updateDownloadDetail = overlay.updateDownloadDetail,
            downloadedUpdateFilePath = overlay.downloadedUpdateFilePath,
            pendingInstallAfterPermission = overlay.pendingInstallAfterPermission,
            updateDownloadError = overlay.updateDownloadError,
            lastVoiceSenderName = session.lastVoiceSenderName,
            canReplayVoice = session.canReplayVoice,
            pingBannerMessage = session.pingBannerMessage,
            chatMessages = session.chatMessages,
            audioRoute = session.audioRoute,
            autoMuteRemainingSec = session.autoMuteRemainingSec
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000L),
        initialValue = WalkieTalkieUiState(
            mode = RadioSessionManager.state.value.mode,
            settings = RadioSessionManager.state.value.settings,
            currentUserId = RadioSessionManager.state.value.currentUserId,
            currentUserEmail = RadioSessionManager.state.value.currentUserEmail,
            isGuest = RadioSessionManager.state.value.isGuest
        )
    )

    fun checkForUpdates(manual: Boolean) {
        viewModelScope.launch {
            overlayState.update {
                it.copy(
                    isCheckingUpdate = true,
                    updateCheckMessage = if (manual) "جاري التحقق من التحديثات…" else it.updateCheckMessage
                )
            }
            AppUpdateChecker.checkForUpdate()
                .onSuccess { info ->
                    val previousVersion = overlayState.value.availableUpdate?.latestVersion
                    overlayState.update {
                        val versionChanged = previousVersion != null && previousVersion != info.latestVersion
                        it.copy(
                            isCheckingUpdate = false,
                            availableUpdate = if (info.isUpdateAvailable) info else null,
                            showUpdateDialog = info.isUpdateAvailable,
                            downloadedUpdateFilePath = if (versionChanged) null else it.downloadedUpdateFilePath,
                            updateDownloadError = null,
                            updateCheckMessage = when {
                                info.isUpdateAvailable -> "يتوفر تحديث جديد (v${info.latestVersion})!"
                                manual -> "أنت تستخدم أحدث إصدار (v${info.latestVersion})"
                                else -> null
                            }
                        )
                    }
                }
                .onFailure {
                    overlayState.update {
                        it.copy(
                            isCheckingUpdate = false,
                            updateCheckMessage = if (manual) "تعذر التحقق من التحديثات حالياً" else null
                        )
                    }
                }
        }
    }

    fun dismissUpdateDialog() {
        if (!overlayState.value.isDownloadingUpdate) {
            overlayState.update { it.copy(showUpdateDialog = false) }
        }
    }

    fun openUpdateModalIfAvailable() {
        if (overlayState.value.availableUpdate != null) {
            overlayState.update { it.copy(showUpdateDialog = true) }
        }
    }

    fun startInAppUpdateDownload() {
        val update = overlayState.value.availableUpdate ?: return
        if (overlayState.value.isDownloadingUpdate) return

        val existingPath = overlayState.value.downloadedUpdateFilePath
        if (existingPath != null && File(existingPath).exists()) {
            installDownloadedUpdate()
            return
        }

        updateDownloadJob?.cancel()
        updateDownloadJob = viewModelScope.launch {
            val totalHintText = if (update.apkSizeMb > 0.0) {
                String.format(Locale.US, "تم تنزيل 0.0 MB | الحجم الكلي: %.1f MB", update.apkSizeMb)
            } else {
                "جاري تهيئة التنزيل…"
            }
            overlayState.update {
                it.copy(
                    isDownloadingUpdate = true,
                    updateDownloadProgress = 0,
                    updateDownloadDetail = totalHintText,
                    updateDownloadError = null,
                    pendingInstallAfterPermission = false
                )
            }
            AppUpdateChecker.downloadUpdateApk(
                context = getApplication(),
                url = update.downloadUrl,
                onProgress = { progress ->
                    val downloadedMb = progress.downloadedBytes / (1024.0 * 1024.0)
                    val totalMb = when {
                        progress.totalBytes > 0 -> progress.totalBytes / (1024.0 * 1024.0)
                        update.apkSizeMb > 0.0 -> update.apkSizeMb
                        else -> 0.0
                    }
                    val detail = if (totalMb > 0.0) {
                        String.format(Locale.US, "تم تنزيل %.1f MB | الحجم الكلي: %.1f MB", downloadedMb, totalMb)
                    } else {
                        String.format(Locale.US, "تم تنزيل %.1f MB", downloadedMb)
                    }
                    overlayState.update {
                        it.copy(
                            updateDownloadProgress = progress.percent,
                            updateDownloadDetail = detail
                        )
                    }
                }
            )
                .onSuccess { file ->
                    val sizeMb = file.length() / (1024.0 * 1024.0)
                    overlayState.update {
                        it.copy(
                            isDownloadingUpdate = false,
                            updateDownloadProgress = 100,
                            updateDownloadDetail = String.format(Locale.US, "تم تنزيل %.1f MB | الحجم الكلي: %.1f MB", sizeMb, sizeMb),
                            downloadedUpdateFilePath = file.absolutePath,
                            updateDownloadError = null
                        )
                    }
                    installDownloadedUpdate()
                }
                .onFailure { err ->
                    if (err is CancellationException) throw err
                    overlayState.update {
                        it.copy(
                            isDownloadingUpdate = false,
                            updateDownloadError = err.localizedMessage ?: "فشل تنزيل التحديث"
                        )
                    }
                }
        }
    }

    fun cancelUpdateDownload() {
        updateDownloadJob?.cancel()
        updateDownloadJob = null
        overlayState.update {
            it.copy(
                isDownloadingUpdate = false,
                updateDownloadProgress = 0,
                updateDownloadDetail = "",
                updateDownloadError = null
            )
        }
    }

    fun onAppResumed() {
        val state = overlayState.value
        if (state.pendingInstallAfterPermission && state.downloadedUpdateFilePath != null) {
            val ctx = getApplication<Application>()
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
                ctx.packageManager.canRequestPackageInstalls()
            ) {
                overlayState.update { it.copy(pendingInstallAfterPermission = false) }
                installDownloadedUpdate()
            }
        }
    }

    fun installDownloadedUpdate() {
        val path = overlayState.value.downloadedUpdateFilePath ?: return
        val file = File(path)
        when (val outcome = AppUpdateChecker.installApk(getApplication(), file)) {
            is ApkInstallOutcome.LaunchedInstaller -> {
                overlayState.update {
                    it.copy(
                        pendingInstallAfterPermission = false,
                        updateDownloadError = null
                    )
                }
            }
            is ApkInstallOutcome.NeedsUnknownSourcesPermission -> {
                overlayState.update {
                    it.copy(
                        pendingInstallAfterPermission = true,
                        updateDownloadError = "قم بتفعيل «السماح من هذا المصدر» وسيبدأ التثبيت تلقائياً عند العودة"
                    )
                }
            }
            is ApkInstallOutcome.Failed -> {
                overlayState.update {
                    it.copy(
                        downloadedUpdateFilePath = null,
                        pendingInstallAfterPermission = false,
                        updateDownloadError = outcome.reason
                    )
                }
            }
        }
    }

    fun linkGuestToGoogleAccount(context: Context, googleUid: String, onDone: () -> Unit = {}) {
        viewModelScope.launch {
            RadioSessionManager.migrateGuestToGoogleAccount(context, googleUid)
            onDone()
        }
    }

    fun updateRefreshRate(hz: Int) {
        overlayState.update { it.copy(refreshRateHz = hz.coerceAtLeast(60)) }
    }

    fun selectRoom(room: CloudRoom) = RadioSessionManager.selectRoom(room)
    fun replayLastVoiceMessage() = RadioSessionManager.replayLastVoiceMessage()
    fun sendPing() = RadioSessionManager.sendPing()
    fun toggleMuteMember(targetUid: String) = RadioSessionManager.toggleMuteMember(targetUid)
    fun kickMember(targetUid: String) = RadioSessionManager.kickMember(targetUid)
    fun updateRoomPasscode(newPasscode: String) = RadioSessionManager.updateRoomPasscode(newPasscode)
    fun sendChatMessage(text: String) = RadioSessionManager.sendChatMessage(text)
    fun cycleAudioRoute() = RadioSessionManager.cycleAudioRoute()
    fun setMemberStatus(status: String) = RadioSessionManager.setMemberStatus(status)
    fun toggleChannelLock() = RadioSessionManager.toggleChannelLock()
    fun sendQuickLocation(onResult: (Boolean, String) -> Unit) = RadioSessionManager.sendQuickLocation(onResult)
    fun clearErrorMessage() = RadioSessionManager.clearErrorMessage()
    fun saveProfileAvatar(avatarFilePath: String, thumbBase64: String) =
        RadioSessionManager.saveProfileAvatar(avatarFilePath, thumbBase64)
    fun createRoom(roomName: String, passcode: String) = RadioSessionManager.createRoom(roomName, passcode)
    fun joinRoomByCode(code: String, passcode: String) = RadioSessionManager.joinRoomByCode(code, passcode)
    fun leaveActiveRoom() = RadioSessionManager.leaveActiveRoom()
    fun deleteActiveRoom() = RadioSessionManager.deleteActiveRoom()
    fun updateSettings(transform: (UserSettings) -> UserSettings) = RadioSessionManager.updateSettings(transform)
    fun onMicPermissionChanged(granted: Boolean) = RadioSessionManager.onMicPermissionChanged(granted)
    fun onPttPressStart() = RadioSessionManager.onPttPressStart()
    fun onPttPressEnd() = RadioSessionManager.onPttPressEnd()
    fun toggleAlwaysOn() = RadioSessionManager.toggleAlwaysOn()
    fun toggleAlwaysOff() = RadioSessionManager.toggleAlwaysOff()
    fun toggleRogerBeep() = RadioSessionManager.toggleRogerBeep()

    // Note: Do NOT stop RadioSessionManager or RadioForegroundService here!
    // Background session persists across Activity close / Recent Apps swipe-away until ALWAYS_OFF.

    class Factory(
        private val application: Application,
        private val currentUserId: String
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return WalkieTalkieViewModel(application, currentUserId) as T
        }
    }
}
