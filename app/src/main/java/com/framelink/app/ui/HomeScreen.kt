package com.framelink.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.framelink.app.logging.FrameLinkLog
import com.framelink.app.model.ConnectionMode
import com.framelink.app.model.SenderState
import com.framelink.app.ui.theme.AccentCyan
import com.framelink.app.ui.theme.AppIcons
import com.framelink.app.ui.theme.FrameLinkBrandBadge
import com.framelink.app.ui.theme.LiquidGlassBackdrop
import com.framelink.app.ui.theme.StatusGreen
import com.framelink.app.ui.theme.TextPrimary
import com.framelink.app.ui.theme.TextSecondary
import com.framelink.app.ui.theme.glass.HomeLiquidGlassCard
import com.framelink.app.ui.theme.glass.HomeLiquidGlassPill

@Composable
fun HomeScreen(
    senderState: SenderState,
    onOpenSender: () -> Unit,
    onOpenViewer: () -> Unit,
    onOpenLogs: () -> Unit
) {
    val logEnabled by FrameLinkLog.enabledFlow.collectAsState()
    var showSettingsSheet by remember { mutableStateOf(false) }

    if (showSettingsSheet) {
        KeepAliveGuideSheet(onDismiss = { showSettingsSheet = false })
    }

    LiquidGlassBackdrop(
        animateAllowed = true,
        enableSharedGlassSource = true
    ) {
        Scaffold(
            containerColor = Color.Transparent
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(horizontal = 20.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            FrameLinkBrandBadge(size = 48.dp)
                            Spacer(modifier = Modifier.width(13.dp))
                            Column {
                                Text(
                                    text = "FrameLink",
                                    style = MaterialTheme.typography.headlineMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = TextPrimary
                                )
                                Text(
                                    text = "1080p60 纯 P2P 高清屏幕共享",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = TextSecondary
                                )
                            }
                        }

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            HomeLiquidGlassPill(
                                onClick = { showSettingsSheet = true }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Settings,
                                        contentDescription = "设置",
                                        tint = AccentCyan,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Spacer(modifier = Modifier.width(5.dp))
                                    Text(
                                        text = "设置",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = TextPrimary,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }

                            HomeLiquidGlassPill(
                                onClick = onOpenLogs
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(7.dp)
                                            .clip(CircleShape)
                                            .background(if (logEnabled) StatusGreen else TextSecondary.copy(alpha = 0.65f))
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Icon(
                                        imageVector = AppIcons.Terminal,
                                        contentDescription = "诊断日志",
                                        tint = AccentCyan,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Spacer(modifier = Modifier.width(5.dp))
                                    Text(
                                        text = "日志",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = TextPrimary,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }
                        }
                    }

                    if (senderState.isSharing) {
                        Spacer(modifier = Modifier.height(20.dp))
                        val endpoint = if (senderState.config.connectionMode == ConnectionMode.PUBLIC_ROOM) {
                            "房间 ${senderState.formattedRoomCode}"
                        } else {
                            senderState.serverAddress
                        }
                        HomeLiquidGlassCard(
                            modifier = Modifier.fillMaxWidth(),
                            cornerRadius = 26.dp,
                            accentBorderColor = StatusGreen,
                            onClick = onOpenSender
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 18.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .clip(CircleShape)
                                        .background(StatusGreen)
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "正在后台共享屏幕",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = TextPrimary,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = "$endpoint · ${senderState.statusText}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = TextSecondary
                                    )
                                }
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                    contentDescription = null,
                                    tint = StatusGreen
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(28.dp))

                    ModeEntryCard(
                        title = "我要共享（发送端）",
                        subtitle = "生成 6 位房间号跨网直连或局域网共享，支持内录与麦克风混音",
                        icon = AppIcons.Cast,
                        accent = AccentCyan,
                        onClick = onOpenSender
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    ModeEntryCard(
                        title = "我要观看（观看端）",
                        subtitle = "输入 6 位房间号或局域网一键连入，沉浸全屏与实时状态胶囊",
                        icon = AppIcons.LiveTv,
                        accent = StatusGreen,
                        onClick = onOpenViewer
                    )
                }

                Text(
                    text = "纯 P2P 安卓互推（IPv6 + 多组 STUN 无中转）· 支持 H.265 主力硬编与局域网直连",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary.copy(alpha = 0.78f)
                )
            }
        }
    }
}

@Composable
private fun ModeEntryCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    accent: Color,
    onClick: () -> Unit
) {
    HomeLiquidGlassCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 26.dp,
        onClick = onClick
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val wellShape = RoundedCornerShape(16.dp)
            Box(
                modifier = Modifier
                    .size(54.dp)
                    .clip(wellShape)
                    .background(
                        Brush.linearGradient(
                            colors = listOf(
                                accent.copy(alpha = 0.28f),
                                accent.copy(alpha = 0.10f)
                            )
                        )
                    )
                    .border(
                        1.dp,
                        Brush.linearGradient(
                            colors = listOf(accent.copy(alpha = 0.55f), Color.White.copy(alpha = 0.10f))
                        ),
                        wellShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(28.dp)
                )
            }
            Spacer(modifier = Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = TextPrimary
                )
                Spacer(modifier = Modifier.height(5.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = TextSecondary
            )
        }
    }
}
