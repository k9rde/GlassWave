package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CalendarToday
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.NewReleases
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.BuildConfig
import com.example.data.AppUpdateInfo
import com.example.ui.theme.ElectricSapphire
import com.example.ui.theme.GlassWhite
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.LiquidCyan
import com.example.ui.theme.LuminousEmerald
import com.example.ui.theme.ObsidianDeep
import com.example.ui.theme.RubyCrimson
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InAppUpdateModal(
    update: AppUpdateInfo,
    isDownloading: Boolean,
    downloadProgress: Int,
    downloadDetail: String,
    downloadedFilePath: String?,
    downloadError: String?,
    onStartDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onInstallNow: () -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = {
            if (!isDownloading) onDismiss()
        },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = !isDownloading,
            dismissOnClickOutside = !isDownloading
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF030712).copy(alpha = 0.72f))
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp, vertical = 16.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    enabled = !isDownloading,
                    onClick = onDismiss
                ),
            contentAlignment = Alignment.Center
        ) {
            LiquidGlassSurface(
                modifier = Modifier
                    .widthIn(max = 480.dp)
                    .fillMaxWidth()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {}
                    ),
                shape = RoundedCornerShape(28.dp),
                accentColor = if (downloadedFilePath != null) LuminousEmerald else LiquidCyan,
                tintAlpha = 0.16f,
                borderAlpha = 0.45f
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 640.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    // Header Card
                    LiquidGlassSurface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp),
                        accentColor = LiquidCyan,
                        tintAlpha = 0.14f,
                        borderAlpha = 0.36f
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            LuxuryGlassIconBadge(
                                icon = if (isDownloading) Icons.Rounded.CloudDownload else Icons.Rounded.SystemUpdate,
                                contentDescription = "تحديث التطبيق",
                                accentColor = if (downloadedFilePath != null) LuminousEmerald else LiquidCyan,
                                isActive = true,
                                size = 54.dp,
                                iconSize = 28.dp
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = when {
                                        isDownloading -> "جاري تنزيل التحديث..."
                                        downloadedFilePath != null -> "التحديث جاهز للتثبيت"
                                        else -> "يتوفر تحديث جديد للتطبيق"
                                    },
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = GlassWhite
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = "الإصدار المثبت حالياً: v${BuildConfig.VERSION_NAME}",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    color = TextSecondary
                                )
                            }
                        }
                    }

                    // Metadata Chips Row (Release Date, Size in MB, Version Transition)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        UpdateMetaChip(
                            icon = Icons.Rounded.SwapHoriz,
                            label = "v${BuildConfig.VERSION_NAME} ← v${update.latestVersion}",
                            accentColor = LiquidCyan
                        )
                        if (update.apkSizeMb > 0.0) {
                            UpdateMetaChip(
                                icon = Icons.Rounded.Storage,
                                label = String.format(Locale.US, "%.1f MB", update.apkSizeMb),
                                accentColor = LuminousEmerald
                            )
                        }
                        if (update.releaseDate.isNotBlank()) {
                            UpdateMetaChip(
                                icon = Icons.Rounded.CalendarToday,
                                label = update.releaseDate,
                                accentColor = ElectricSapphire
                            )
                        }
                    }

                    // Live Progress Indicator Card
                    if (isDownloading || downloadedFilePath != null) {
                        LiquidGlassSurface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(18.dp),
                            accentColor = LuminousEmerald,
                            tintAlpha = 0.12f,
                            borderAlpha = 0.34f
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = if (isDownloading) "جاري التنزيل داخل التطبيق..." else "اكتمل التنزيل بنجاح",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold,
                                        color = if (isDownloading) LiquidCyan else LuminousEmerald
                                    )
                                    Text(
                                        text = if (isDownloading) "$downloadProgress%" else "100%",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontWeight = FontWeight.Bold,
                                        color = GlassWhite
                                    )
                                }

                                LinearProgressIndicator(
                                    progress = {
                                        if (downloadedFilePath != null) 1f
                                        else (downloadProgress / 100f).coerceIn(0f, 1f)
                                    },
                                    color = LuminousEmerald,
                                    trackColor = GlassWhite.copy(alpha = 0.14f),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(8.dp)
                                        .clip(RoundedCornerShape(99.dp))
                                )

                                if (downloadDetail.isNotBlank()) {
                                    Text(
                                        text = downloadDetail,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        color = TextSecondary
                                    )
                                }
                            }
                        }
                    }

                    // Changelog Section
                    LiquidGlassSurface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(18.dp),
                        accentColor = ElectricSapphire,
                        tintAlpha = 0.10f,
                        borderAlpha = 0.28f
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.NewReleases,
                                    contentDescription = null,
                                    tint = LiquidCyan,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "ما تم إضافته أو تحديثه",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = LiquidCyan
                                )
                            }

                            val items = update.changelog.ifEmpty {
                                listOf(update.updateMessage.ifBlank { "تحسينات عامة في الأداء والاستقرار والأمان." })
                            }
                            items.forEach { bullet ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .padding(top = 7.dp)
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(LuminousEmerald)
                                    )
                                    Text(
                                        text = bullet,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = TextPrimary,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }

                    downloadError?.let { errMsg ->
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(RubyCrimson.copy(alpha = 0.16f))
                                .border(1.dp, RubyCrimson.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                                .padding(12.dp)
                        ) {
                            Text(
                                text = errMsg,
                                style = MaterialTheme.typography.bodySmall,
                                color = GlassWhite
                            )
                        }
                    }

                    // Action Buttons
                    if (isDownloading) {
                        OutlinedButton(
                            onClick = onCancelDownload,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp)
                                .testTag("cancel_update_download_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = null,
                                tint = RubyCrimson,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.size(6.dp))
                            Text(
                                text = "إلغاء التنزيل",
                                color = RubyCrimson,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    if (downloadedFilePath != null) onInstallNow() else onStartDownload()
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (downloadedFilePath != null) LuminousEmerald else LiquidCyan,
                                    contentColor = ObsidianDeep
                                ),
                                shape = RoundedCornerShape(16.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(52.dp)
                                    .testTag("confirm_in_app_update_button")
                            ) {
                                Text(
                                    text = if (downloadedFilePath != null) {
                                        "تثبيت التحديث الآن (v${update.latestVersion})"
                                    } else {
                                        "تنزيل وتثبيت التحديث"
                                    },
                                    fontWeight = FontWeight.Bold,
                                    style = MaterialTheme.typography.titleSmall
                                )
                            }
                            OutlinedButton(
                                onClick = onDismiss,
                                shape = RoundedCornerShape(16.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("dismiss_in_app_update_button")
                            ) {
                                Text(
                                    text = if (downloadedFilePath != null) "إغلاق" else "لاحقاً",
                                    color = TextSecondary,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdateMetaChip(
    icon: ImageVector,
    label: String,
    accentColor: Color
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(
                Brush.linearGradient(
                    listOf(accentColor.copy(alpha = 0.22f), accentColor.copy(alpha = 0.08f))
                )
            )
            .border(1.dp, accentColor.copy(alpha = 0.42f), RoundedCornerShape(50))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = accentColor,
            modifier = Modifier.size(13.dp)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = JetBrainsMonoFontFamily,
            fontWeight = FontWeight.SemiBold,
            color = GlassWhite
        )
    }
}
