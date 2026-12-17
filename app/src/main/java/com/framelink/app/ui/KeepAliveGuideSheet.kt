package com.framelink.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.framelink.app.ui.theme.AccentCyan
import com.framelink.app.ui.theme.LiquidGlassCard
import com.framelink.app.ui.theme.LiquidGlassChip
import com.framelink.app.ui.theme.SilkBackdropCapabilities
import com.framelink.app.ui.theme.SilkBackdropMode
import com.framelink.app.ui.theme.SilkBackdropSettings
import com.framelink.app.ui.theme.StatusAmber
import com.framelink.app.ui.theme.StatusGreen
import com.framelink.app.ui.theme.SurfaceCard
import com.framelink.app.ui.theme.TextPrimary
import com.framelink.app.ui.theme.TextSecondary
import com.framelink.app.ui.theme.glass.LiquidGlassTier
import com.framelink.app.ui.theme.glass.LiquidGlassTierResolver

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KeepAliveGuideSheet(
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var batteryIgnored by remember { mutableStateOf(isIgnoringBatteryOptimization(context)) }
    var notificationsGranted by remember { mutableStateOf(hasNotificationPermission(context)) }
    val silkMode by SilkBackdropSettings.modeFlow.collectAsState()
    var activeGlassTier by remember(silkMode) {
        mutableStateOf(
            LiquidGlassTierResolver.resolveTier(
                userMode = silkMode,
                isPowerSaveMode = SilkBackdropCapabilities.isPowerSaveMode(context),
                animatorDurationScale = SilkBackdropCapabilities.readAnimatorDurationScale(context),
                thermalStatus = SilkBackdropCapabilities.readThermalStatus(context)
            )
        )
    }

    DisposableEffect(lifecycleOwner, silkMode) {
        SilkBackdropSettings.ensureInitialized(context)
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                batteryIgnored = isIgnoringBatteryOptimization(context)
                notificationsGranted = hasNotificationPermission(context)
                activeGlassTier = LiquidGlassTierResolver.resolveTier(
                    userMode = silkMode,
                    isPowerSaveMode = SilkBackdropCapabilities.isPowerSaveMode(context),
                    animatorDurationScale = SilkBackdropCapabilities.readAnimatorDurationScale(context),
                    thermalStatus = SilkBackdropCapabilities.readThermalStatus(context)
                )
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = Color(0xF20F1728),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = "防断流与后台保活设置",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = TextPrimary
            )
            Text(
                text = "长时间打游戏时，系统省电策略可能会把后台共享进程强杀。完成下面三步可大幅提升持续共享稳定性：",
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
            )

            GuideItemCard(
                title = "1. 忽略电池优化（无限制）",
                statusText = if (batteryIgnored) "已开启" else "建议开启",
                isDone = batteryIgnored,
                description = "允许 FrameLink 在退入后台运行游戏时保持网络与硬编不休眠。",
                actionLabel = if (batteryIgnored) "去系统查看" else "一键前往开启",
                onAction = { openBatteryOptimizationSettings(context) }
            )

            GuideItemCard(
                title = "2. 通知权限（前台服务保活）",
                statusText = if (notificationsGranted) "已开启" else "未开启",
                isDone = notificationsGranted,
                description = "安卓 13+ 需要常驻通知维持录屏前台优先级，也方便随时在通知栏一键停止。",
                actionLabel = if (notificationsGranted) "查看通知设置" else "去开启通知",
                onAction = { openAppNotificationSettings(context) }
            )

            LiquidGlassCard(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 24.dp
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "3. 国产系统后台加锁（澎湃 OS / ZUI / 鸿蒙 / ColorOS）",
                        style = MaterialTheme.typography.labelLarge,
                        color = TextPrimary,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "上滑进入最近任务界面，长按或下拉 FrameLink 卡片点一下「锁定」小锁图标（或在系统管家把 FrameLink 加入加速白名单）。共享期间请勿对未加锁的 FrameLink 点“一键清理”。",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                }
            }

            LiquidGlassCard(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 24.dp
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "首页背景动效与磨砂玻璃",
                            style = MaterialTheme.typography.labelLarge,
                            color = TextPrimary,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (silkMode != SilkBackdropMode.OFF &&
                            (activeGlassTier == LiquidGlassTier.TIER_3_SIMULATED_FROZEN ||
                                activeGlassTier == LiquidGlassTier.TIER_4_DARK_POWER_SAVE)
                        ) {
                            Text(
                                text = if (activeGlassTier == LiquidGlassTier.TIER_4_DARK_POWER_SAVE) {
                                    "高温已自动降为深色省电"
                                } else {
                                    "省电/温控已自动冻结"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = StatusAmber
                            )
                        }
                    }
                    Text(
                        text = when (silkMode) {
                            SilkBackdropMode.FULL -> "丝绸柔和流动 + 轻盈触控波纹 + 首页共享磨砂玻璃；推流与直播全屏零模糊。"
                            SilkBackdropMode.STATIC -> "单帧静态丝绸与缓存磨砂玻璃，静置零帧率重算；推流与直播全屏零模糊。"
                            SilkBackdropMode.OFF -> "纯深海幽蓝底色与高对比纯色卡片，零模糊零动画，最低功耗。"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SilkBackdropMode.entries.forEach { mode ->
                            LiquidGlassChip(
                                label = mode.label,
                                selected = silkMode == mode,
                                height = 38.dp,
                                modifier = Modifier.weight(1f),
                                onClick = { SilkBackdropSettings.setMode(context, mode) }
                            )
                        }
                    }
                }
            }

            OutlinedButton(
                onClick = onDismiss,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f))
            ) {
                Text("我知道了", color = TextPrimary)
            }
        }
    }
}

@Composable
private fun GuideItemCard(
    title: String,
    statusText: String,
    isDone: Boolean,
    description: String,
    actionLabel: String,
    onAction: () -> Unit
) {
    LiquidGlassCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 24.dp,
        accentBorderColor = if (isDone) StatusGreen else null
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    color = TextPrimary,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (isDone) StatusGreen else StatusAmber,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
            )
            Spacer(modifier = Modifier.height(10.dp))
            Button(
                onClick = onAction,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isDone) SurfaceCard else AccentCyan
                )
            ) {
                Text(
                    text = actionLabel,
                    color = if (isDone) TextPrimary else MaterialTheme.colorScheme.onPrimary,
                    style = MaterialTheme.typography.labelLarge
                )
            }
        }
    }
}

private fun isIgnoringBatteryOptimization(context: Context): Boolean {
    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
    return pm.isIgnoringBatteryOptimizations(context.packageName)
}

private fun hasNotificationPermission(context: Context): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    } else {
        true
    }
}

@SuppressLint("BatteryLife")
private fun openBatteryOptimizationSettings(context: Context) {
    val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
        data = Uri.parse("package:${context.packageName}")
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(direct) }.onFailure {
        val fallback = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(fallback) }
    }
}

private fun openAppNotificationSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }
}
