package com.framelink.app.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.framelink.app.model.ConnectionMode
import com.framelink.app.model.FpsPreset
import com.framelink.app.model.ResolutionPreset
import com.framelink.app.model.SenderState
import com.framelink.app.model.StreamConfig
import com.framelink.app.model.VideoCodecPreference
import com.framelink.app.service.ScreenShareController
import com.framelink.app.service.ScreenShareService
import com.framelink.app.signaling.MqttWarmConnectionPool
import com.framelink.app.ui.theme.AccentCyan
import com.framelink.app.ui.theme.AppIcons
import com.framelink.app.ui.theme.LiquidGlassBackdrop
import com.framelink.app.ui.theme.LiquidGlassCard
import com.framelink.app.ui.theme.LiquidGlassChip
import com.framelink.app.ui.theme.LiquidGlassInset
import com.framelink.app.ui.theme.LiquidGlassWarningBanner
import com.framelink.app.ui.theme.StatusAmber
import com.framelink.app.ui.theme.StatusGreen
import com.framelink.app.ui.theme.StatusRed
import com.framelink.app.ui.theme.TextPrimary
import com.framelink.app.ui.theme.TextSecondary

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SenderScreen(
    state: SenderState,
    onBack: () -> Unit,
    onMinimizeToBackground: () -> Unit,
    onOpenLogs: () -> Unit = {}
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var autoMinimizedForCurrentSession by remember { mutableStateOf(false) }
    var showKeepAliveSheet by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        ScreenShareController.refreshLocalEnvironment()
    }

    LaunchedEffect(state.isSharing) {
        if (!state.isSharing) {
            autoMinimizedForCurrentSession = false
        }
    }

    LaunchedEffect(state.config.connectionMode, state.isSharing, state.isStarting) {
        if (!state.isSharing && !state.isStarting && state.config.connectionMode == ConnectionMode.PUBLIC_ROOM) {
            MqttWarmConnectionPool.prewarm()
        }
    }

    // Auto-minimize once viewer P2P connects so game touch has zero interference
    LaunchedEffect(state.isSharing, state.p2pConnected) {
        if (state.isSharing && state.p2pConnected && !autoMinimizedForCurrentSession) {
            autoMinimizedForCurrentSession = true
            onMinimizeToBackground()
        }
    }

    val mediaProjectionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            ScreenShareService.start(
                context = context,
                resultCode = result.resultCode,
                data = data,
                config = state.config,
                roomCode = state.roomCode
            )
        } else {
            Toast.makeText(context, "已取消录屏授权", Toast.LENGTH_SHORT).show()
        }
    }

    fun launchFreshScreenCaptureConsent() {
        val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjectionLauncher.launch(manager.createScreenCaptureIntent())
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            ScreenShareController.updateCaptureMicrophone(true)
        } else {
            Toast.makeText(context, "未授予录音权限，无法开启麦克风混音", Toast.LENGTH_SHORT).show()
        }
    }

    val permissionsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val needsAudio = state.config.captureInternalAudio || state.config.captureMicrophone
        val audioDenied = needsAudio &&
            results[Manifest.permission.RECORD_AUDIO] == false &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        if (audioDenied) {
            Toast.makeText(context, "未授予录音权限，本次仅共享画面不含声音", Toast.LENGTH_LONG).show()
        }
        launchFreshScreenCaptureConsent()
    }

    fun requestStartSharing() {
        ScreenShareController.clearError()
        val missing = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            missing.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if ((state.config.captureInternalAudio || state.config.captureMicrophone) &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) {
            missing.add(Manifest.permission.RECORD_AUDIO)
        }
        if (missing.isNotEmpty()) {
            permissionsLauncher.launch(missing.toTypedArray())
        } else {
            launchFreshScreenCaptureConsent()
        }
    }

    if (showKeepAliveSheet) {
        KeepAliveGuideSheet(onDismiss = { showKeepAliveSheet = false })
    }

    LiquidGlassBackdrop(animateAllowed = false) {
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                TopAppBar(
                    title = { Text("发送端（共享本机）", color = TextPrimary, fontWeight = FontWeight.SemiBold) },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "返回",
                                tint = TextPrimary
                            )
                        }
                    },
                    actions = {
                        TextButton(onClick = onOpenLogs) {
                            Text("日志", color = TextSecondary, style = MaterialTheme.typography.labelLarge)
                        }
                        TextButton(onClick = { showKeepAliveSheet = true }) {
                            Text("防断流设置", color = AccentCyan, style = MaterialTheme.typography.labelLarge)
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
                )
            }
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Connection Mode Switch (Public 6-digit room vs LAN direct)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ConnectionMode.entries.forEach { mode ->
                        LiquidGlassChip(
                            label = mode.label,
                            selected = state.config.connectionMode == mode,
                            enabled = !state.isSharing && !state.isStarting,
                            modifier = Modifier.weight(1f),
                            onClick = { ScreenShareController.updateConnectionMode(mode) }
                        )
                    }
                }

                // Room Code / LAN Address Status Card
                LiquidGlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 26.dp,
                    accentBorderColor = when {
                        state.p2pConnected -> StatusGreen
                        state.isSharing -> AccentCyan
                        else -> null
                    }
                ) {
                    Column(modifier = Modifier.padding(18.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                val dotColor = when {
                                    state.p2pConnected -> StatusGreen
                                    state.isSharing -> AccentCyan
                                    else -> TextSecondary
                                }
                                Box(
                                    modifier = Modifier
                                        .size(9.dp)
                                        .clip(CircleShape)
                                        .background(dotColor)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = state.statusText,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = TextPrimary,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            if (!state.isSharing && !state.isStarting) {
                                IconButton(
                                    onClick = {
                                        if (state.config.connectionMode == ConnectionMode.PUBLIC_ROOM) {
                                            ScreenShareController.regenerateRoomCode()
                                        } else {
                                            ScreenShareController.refreshLocalEnvironment()
                                        }
                                    },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Refresh,
                                        contentDescription = "刷新",
                                        tint = TextSecondary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        if (state.config.connectionMode == ConnectionMode.PUBLIC_ROOM) {
                            val copyRoomCode: () -> Unit = {
                                clipboard.setText(AnnotatedString(state.roomCode))
                                Toast.makeText(context, "已复制房间号 ${state.roomCode}", Toast.LENGTH_SHORT).show()
                            }
                            Text(
                                text = "公网 6 位房间号（安卓跨网直连 · 点击一键复制给对方）",
                                style = MaterialTheme.typography.bodySmall,
                                color = TextSecondary
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            LiquidGlassInset(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(onClick = copyRoomCode),
                                cornerRadius = 18.dp,
                                accentBorderColor = AccentCyan
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 18.dp, vertical = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = state.formattedRoomCode,
                                        fontSize = 30.sp,
                                        letterSpacing = 4.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        color = AccentCyan
                                    )
                                    OutlinedButton(
                                        onClick = copyRoomCode,
                                        modifier = Modifier.height(38.dp),
                                        shape = RoundedCornerShape(12.dp),
                                        border = BorderStroke(1.dp, AccentCyan.copy(alpha = 0.7f)),
                                        contentPadding = PaddingValues(
                                            horizontal = 12.dp,
                                            vertical = 0.dp
                                        )
                                    ) {
                                        Icon(
                                            imageVector = AppIcons.Copy,
                                            contentDescription = "复制房间号",
                                            tint = AccentCyan,
                                            modifier = Modifier.size(15.dp)
                                        )
                                        Spacer(modifier = Modifier.width(5.dp))
                                        Text(
                                            text = "一键复制",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = AccentCyan,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                }
                            }
                        } else {
                            Text(
                                text = "局域网直连地址（同 Wi-Fi 自动发现或手动输入）",
                                style = MaterialTheme.typography.bodySmall,
                                color = TextSecondary
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            LiquidGlassInset(
                                modifier = Modifier.fillMaxWidth(),
                                cornerRadius = 16.dp
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = state.serverAddress.ifBlank { "未检测到局域网 Wi-Fi" },
                                        style = MaterialTheme.typography.titleMedium,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        color = if (state.serverAddress.isNotBlank()) AccentCyan else StatusAmber
                                    )
                                    if (state.serverAddress.isNotBlank()) {
                                        IconButton(
                                            onClick = {
                                                clipboard.setText(AnnotatedString(state.serverAddress))
                                                Toast.makeText(context, "已复制 ${state.serverAddress}", Toast.LENGTH_SHORT).show()
                                            },
                                            modifier = Modifier.size(32.dp)
                                        ) {
                                            Icon(
                                                imageVector = AppIcons.Copy,
                                                contentDescription = "复制地址",
                                                tint = TextPrimary,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (state.activeResolution.isNotBlank()) {
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = "当前输出：${state.activeResolution} · ${state.config.fps.label} · ${state.activeCodecLabel} ${state.config.bitrateMbps} Mbps",
                                style = MaterialTheme.typography.bodySmall,
                                color = TextSecondary
                            )
                        }
                    }
                }

                // Dynamic Warnings (only displayed when triggered)
                state.errorMessage?.let { LiquidGlassWarningBanner(text = it, color = StatusRed) }
                state.thermalWarning?.let { LiquidGlassWarningBanner(text = it, color = StatusAmber) }
                state.codecFallbackNotice?.let { LiquidGlassWarningBanner(text = it, color = StatusAmber) }
                state.singleAppWarning?.let { LiquidGlassWarningBanner(text = it, color = StatusAmber) }
                state.audioWarning?.let { LiquidGlassWarningBanner(text = it, color = StatusAmber) }

                // Stream Parameters Glass Card
                LiquidGlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 26.dp
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Column {
                            Text("画面分辨率与帧率", style = MaterialTheme.typography.labelLarge, color = TextPrimary)
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                ResolutionPreset.entries.forEach { preset ->
                                    LiquidGlassChip(
                                        label = preset.label,
                                        selected = state.config.resolution == preset,
                                        enabled = !state.isSharing,
                                        modifier = Modifier.weight(1f),
                                        onClick = { ScreenShareController.updateResolution(preset) }
                                    )
                                }
                                FpsPreset.entries.forEach { preset ->
                                    LiquidGlassChip(
                                        label = preset.label,
                                        selected = state.config.fps == preset,
                                        enabled = !state.isSharing,
                                        modifier = Modifier.weight(1f),
                                        onClick = { ScreenShareController.updateFps(preset) }
                                    )
                                }
                            }
                        }

                        // Hardware Codec Selection: H.265 primary with automatic fallback to H.264
                        Column {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("硬件编码格式", style = MaterialTheme.typography.labelLarge, color = TextPrimary)
                                Text(
                                    text = if (state.localSupportsH265Encode) "H.265 主力 · 对端不支持自动回退" else "本机不支持 H.265 · 已自动回退 H.264",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = TextSecondary
                                )
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                LiquidGlassChip(
                                    label = "H.265（默认 6M）",
                                    selected = state.config.codec == VideoCodecPreference.H265,
                                    enabled = !state.isSharing && !state.isStarting && state.localSupportsH265Encode,
                                    modifier = Modifier.weight(1f),
                                    onClick = { ScreenShareController.updateCodec(VideoCodecPreference.H265) }
                                )
                                LiquidGlassChip(
                                    label = "H.264（默认 8M）",
                                    selected = state.config.codec == VideoCodecPreference.H264,
                                    enabled = !state.isSharing && !state.isStarting,
                                    modifier = Modifier.weight(1f),
                                    onClick = { ScreenShareController.updateCodec(VideoCodecPreference.H264) }
                                )
                            }
                        }

                        Column {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("游戏画质码率", style = MaterialTheme.typography.labelLarge, color = TextPrimary)
                                Text(
                                    text = if (state.isSharing) {
                                        "可实时调节 · 锁分辨率不降糊"
                                    } else {
                                        "默认 ${state.config.codec.defaultBitrateMbps}M · 锁分辨率不降糊"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (state.isSharing) AccentCyan else TextSecondary
                                )
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                StreamConfig.BITRATE_OPTIONS_MBPS.forEach { mbps ->
                                    LiquidGlassChip(
                                        label = "${mbps}M",
                                        selected = state.config.bitrateMbps == mbps,
                                        enabled = true,
                                        modifier = Modifier.weight(1f),
                                        onClick = { ScreenShareController.updateBitrate(mbps) }
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("共享应用内声音", style = MaterialTheme.typography.labelLarge, color = TextPrimary)
                                Text(
                                    text = "内录游戏和应用内的立体声画面音频",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = TextSecondary
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Switch(
                                checked = state.config.captureInternalAudio,
                                enabled = !state.isSharing,
                                onCheckedChange = { ScreenShareController.updateCaptureInternalAudio(it) }
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("同时混入麦克风声音", style = MaterialTheme.typography.labelLarge, color = TextPrimary)
                                    if (state.isSharing) {
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = "可实时开关",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = AccentCyan
                                        )
                                    }
                                }
                                Text(
                                    text = if (state.config.captureMicrophone) {
                                        "观看端可同时听到游戏声和你的说话声；外放易有回声，建议戴耳机"
                                    } else {
                                        "关闭时不占用麦克风，不影响 QQ/微信语音"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (state.config.captureMicrophone) StatusAmber else TextSecondary
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Switch(
                                checked = state.config.captureMicrophone,
                                onCheckedChange = { wantEnable ->
                                    if (wantEnable &&
                                        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
                                    ) {
                                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    } else {
                                        ScreenShareController.updateCaptureMicrophone(wantEnable)
                                    }
                                }
                            )
                        }
                    }
                }

                // Primary Action Buttons
                if (!state.isSharing) {
                    Button(
                        onClick = { requestStartSharing() },
                        enabled = !state.isStarting,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(54.dp),
                        shape = RoundedCornerShape(18.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = AccentCyan)
                    ) {
                        Text(
                            text = if (state.isStarting) "正在启动..." else "开始共享屏幕",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        text = "系统录屏弹窗请选择“整个屏幕”；开播后无悬浮窗遮挡，随时可在通知栏一键停止。",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        OutlinedButton(
                            onClick = onMinimizeToBackground,
                            modifier = Modifier
                                .weight(1f)
                                .height(52.dp),
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(1.dp, AccentCyan)
                        ) {
                            Text("切回后台打游戏", color = AccentCyan, fontWeight = FontWeight.SemiBold)
                        }
                        Button(
                            onClick = { ScreenShareService.stop(context) },
                            modifier = Modifier
                                .weight(1f)
                                .height(52.dp),
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = StatusRed)
                        ) {
                            Icon(AppIcons.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("停止共享", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}
