package com.framelink.app.ui

import android.app.Activity
import android.content.pm.ActivityInfo
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.framelink.app.model.ConnectionMode
import com.framelink.app.model.DisplayScaleMode
import com.framelink.app.model.OrientationLockMode
import com.framelink.app.model.ViewerState
import com.framelink.app.model.ViewerStats
import com.framelink.app.signaling.NetworkUtils
import com.framelink.app.signaling.RoomTopicBuilder
import com.framelink.app.ui.theme.AccentCyan
import com.framelink.app.ui.theme.AccentCyanDim
import com.framelink.app.ui.theme.AppIcons
import com.framelink.app.ui.theme.BorderSubtle
import com.framelink.app.ui.theme.LiquidGlassBackdrop
import com.framelink.app.ui.theme.LiquidGlassCard
import com.framelink.app.ui.theme.LiquidGlassChip
import com.framelink.app.ui.theme.LiquidGlassInset
import com.framelink.app.ui.theme.StatusAmber
import com.framelink.app.ui.theme.StatusGreen
import com.framelink.app.ui.theme.StatusRed
import com.framelink.app.ui.theme.SurfaceElevated
import com.framelink.app.ui.theme.TextPrimary
import com.framelink.app.ui.theme.TextSecondary
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import org.webrtc.EglBase
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun ViewerScreen(
    viewModel: ViewerViewModel,
    onBack: () -> Unit,
    onOpenLogs: () -> Unit = {}
) {
    val state by viewModel.state.collectAsState()
    val inFullscreen = state.isConnecting || state.isConnected

    DisposableEffect(Unit) {
        viewModel.startDiscovery()
        onDispose {
            viewModel.stopDiscovery()
        }
    }

    LaunchedEffect(state.connectionMode, inFullscreen) {
        if (!inFullscreen && state.connectionMode == ConnectionMode.PUBLIC_ROOM) {
            viewModel.prewarmPublicSignaling()
        }
    }

    if (inFullscreen) {
        ViewerFullscreenStage(
            state = state,
            statsFlow = viewModel.statsFlow,
            eglContext = viewModel.eglContext,
            onAttachSink = { viewModel.attachVideoSink(it) },
            onDetachSink = { viewModel.detachVideoSink(it) },
            onFirstFrame = { viewModel.notifyFirstFrameRendered() },
            onSetScaleMode = { viewModel.setScaleMode(it) },
            onSetOrientation = { viewModel.setOrientationLock(it) },
            onToggleFloatingHud = { viewModel.toggleFloatingHud() },
            onGameVolumeChange = { pct, immediate -> viewModel.updateGameVolume(pct, immediate) },
            onMicVolumeChange = { pct, immediate -> viewModel.updateMicVolume(pct, immediate) },
            onResetVolumes = { viewModel.resetVolumes() },
            onDisconnect = { viewModel.disconnect(resetStatus = true) }
        )
    } else {
        ViewerConnectScreen(
            state = state,
            onModeChange = { viewModel.setConnectionMode(it) },
            onBack = {
                viewModel.disconnect(resetStatus = true)
                onBack()
            },
            onOpenLogs = onOpenLogs,
            onConnectRoom = { code -> viewModel.connectByRoomCode(code) },
            onConnectLan = { addr -> viewModel.connectByLanAddress(addr) }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ViewerConnectScreen(
    state: ViewerState,
    onModeChange: (ConnectionMode) -> Unit,
    onBack: () -> Unit,
    onOpenLogs: () -> Unit,
    onConnectRoom: (String) -> Unit,
    onConnectLan: (String) -> Unit
) {
    val defaultSubnet = remember { NetworkUtils.subnetPrefixOf(NetworkUtils.findLocalLanIpv4()) }
    var roomInput by remember { mutableStateOf(state.roomCode) }
    var addressInput by remember { mutableStateOf(state.targetAddress.ifBlank { defaultSubnet }) }

    LiquidGlassBackdrop(animateAllowed = false) {
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                TopAppBar(
                    title = { Text("观看端（P2P 直连）", color = TextPrimary, fontWeight = FontWeight.SemiBold) },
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
                            Text("日志", color = AccentCyan, style = MaterialTheme.typography.labelLarge)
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
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ConnectionMode.entries.forEach { mode ->
                        LiquidGlassChip(
                            label = mode.label,
                            selected = state.connectionMode == mode,
                            height = 42.dp,
                            modifier = Modifier.weight(1f),
                            onClick = { onModeChange(mode) }
                        )
                    }
                }

                state.errorMessage?.let { title ->
                    LiquidGlassCard(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 24.dp,
                        accentBorderColor = StatusRed
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Rounded.Warning,
                                    contentDescription = null,
                                    tint = StatusRed,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = title,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = TextPrimary,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            state.diagnosticDetail?.let { detail ->
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = detail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = TextPrimary.copy(alpha = 0.9f)
                                )
                            }
                        }
                    }
                }

                if (state.connectionMode == ConnectionMode.PUBLIC_ROOM) {
                    LiquidGlassCard(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 26.dp
                    ) {
                        Column(modifier = Modifier.padding(20.dp)) {
                            Text(
                                text = "输入 6 位数字房间号",
                                style = MaterialTheme.typography.titleSmall,
                                color = TextPrimary,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "支持同城异网（Wi-Fi ↔ 5G）纯 P2P 直连，优先 IPv6 并搭配多组国内 STUN 打洞。",
                                style = MaterialTheme.typography.bodySmall,
                                color = TextSecondary
                            )
                            Spacer(modifier = Modifier.height(14.dp))
                            OutlinedTextField(
                                value = roomInput,
                                onValueChange = { roomInput = RoomTopicBuilder.normalizeRoomCode(it) },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                shape = RoundedCornerShape(16.dp),
                                label = { Text("6 位房间号") },
                                placeholder = { Text("例如 482917") },
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Number,
                                    imeAction = ImeAction.Go
                                ),
                                keyboardActions = KeyboardActions(onGo = { onConnectRoom(roomInput) })
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            Button(
                                onClick = { onConnectRoom(roomInput) },
                                enabled = roomInput.length == 6,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(52.dp),
                                shape = RoundedCornerShape(16.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = StatusGreen)
                            ) {
                                Text(
                                    text = "加入房间并直连",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }

                    Text(
                        text = if (state.localSupportsH265Decode) {
                            "本机支持硬件 H.265 / H.264 解码，优先协商 H.265，断线 10 秒内自动恢复。"
                        } else {
                            "本机暂不支持硬件 H.265 解码，连接时将自动回退 H.264，断线 10 秒内自动恢复。"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                } else {
                    LiquidGlassCard(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 26.dp
                    ) {
                        Column(modifier = Modifier.padding(20.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = AppIcons.Wifi,
                                    contentDescription = null,
                                    tint = StatusGreen,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "同局域网附近共享",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = TextPrimary,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            Spacer(modifier = Modifier.height(12.dp))

                            if (state.discoveredPeers.isEmpty()) {
                                Text(
                                    text = "正在扫描同一 Wi-Fi 下开启局域网共享的设备…\n若路由器隔离广播，可直接用下方手动地址连接。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = TextSecondary
                                )
                            } else {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    state.discoveredPeers.forEach { peer ->
                                        LiquidGlassInset(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable {
                                                    addressInput = peer.address
                                                    onConnectLan(peer.address)
                                                },
                                            cornerRadius = 16.dp,
                                            accentBorderColor = StatusGreen
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(
                                                        text = peer.deviceName,
                                                        style = MaterialTheme.typography.titleSmall,
                                                        color = TextPrimary,
                                                        fontWeight = FontWeight.SemiBold
                                                    )
                                                    Text(
                                                        text = "${peer.address} · ${peer.resolutionLabel} ${peer.fps}fps · ${peer.bitrateMbps}Mbps",
                                                        style = MaterialTheme.typography.bodySmall,
                                                        fontFamily = FontFamily.Monospace,
                                                        color = TextSecondary
                                                    )
                                                }
                                                Icon(
                                                    imageVector = Icons.Rounded.PlayArrow,
                                                    contentDescription = "连接",
                                                    tint = StatusGreen
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    LiquidGlassCard(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 26.dp
                    ) {
                        Column(modifier = Modifier.padding(20.dp)) {
                            Text(
                                text = "手动输入发送端局域网地址",
                                style = MaterialTheme.typography.titleSmall,
                                color = TextPrimary,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            OutlinedTextField(
                                value = addressInput,
                                onValueChange = { addressInput = it },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                shape = RoundedCornerShape(16.dp),
                                label = { Text("IP 或 IP:端口（默认端口 9876）") },
                                placeholder = { Text("例如 192.168.1.25:9876") },
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                                keyboardActions = KeyboardActions(onGo = { onConnectLan(addressInput) })
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            Button(
                                onClick = { onConnectLan(addressInput) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(52.dp),
                                shape = RoundedCornerShape(16.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = StatusGreen)
                            ) {
                                Text(
                                    text = "立即连接观看",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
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
private fun ViewerFullscreenStage(
    state: ViewerState,
    statsFlow: StateFlow<ViewerStats>,
    eglContext: EglBase.Context?,
    onAttachSink: (SurfaceViewRenderer) -> Unit,
    onDetachSink: (SurfaceViewRenderer) -> Unit,
    onFirstFrame: () -> Unit,
    onSetScaleMode: (DisplayScaleMode) -> Unit,
    onSetOrientation: (OrientationLockMode) -> Unit,
    onToggleFloatingHud: () -> Unit,
    onGameVolumeChange: (Int, Boolean) -> Unit,
    onMicVolumeChange: (Int, Boolean) -> Unit,
    onResetVolumes: () -> Unit,
    onDisconnect: () -> Unit
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val view = LocalView.current
    val density = LocalDensity.current

    var sidebarOpen by remember { mutableStateOf(false) }
    var lastSidebarActivityMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var panX by remember { mutableFloatStateOf(0f) }
    var panY by remember { mutableFloatStateOf(0f) }
    var containerSize by remember { mutableStateOf(IntSize.Zero) }

    fun touchSidebar() {
        lastSidebarActivityMs = System.currentTimeMillis()
    }

    BackHandler {
        if (sidebarOpen) {
            sidebarOpen = false
        } else {
            onDisconnect()
        }
    }

    DisposableEffect(activity, view) {
        val window = activity?.window
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        controller?.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(WindowInsetsCompat.Type.systemBars())

        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            controller?.show(WindowInsetsCompat.Type.systemBars())
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    LaunchedEffect(state.orientationLock) {
        activity?.requestedOrientation = when (state.orientationLock) {
            OrientationLockMode.AUTO -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            OrientationLockMode.LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            OrientationLockMode.PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }

    // Auto-hide sidebar after 3 seconds of inactivity so gameplay stays 100% unobstructed
    LaunchedEffect(sidebarOpen, lastSidebarActivityMs) {
        if (sidebarOpen) {
            delay(3000)
            sidebarOpen = false
        }
    }

    LaunchedEffect(state.scaleMode) {
        zoom = 1f
        panX = 0f
        panY = 0f
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onSizeChanged { containerSize = it }
    ) {
        // 100% clean fullscreen SurfaceViewRenderer (zero permanent overlays)
        if (eglContext != null && state.sessionId != 0L) {
            key(state.sessionId) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        FrameLayout(ctx).apply {
                            clipChildren = true
                            val renderer = SurfaceViewRenderer(ctx).apply {
                                layoutParams = rendererLayoutParamsFor(state.scaleMode)
                                init(eglContext, object : RendererCommon.RendererEvents {
                                    override fun onFirstFrameRendered() {
                                        onFirstFrame()
                                    }

                                    override fun onFrameResolutionChanged(
                                        videoWidth: Int,
                                        videoHeight: Int,
                                        rotation: Int
                                    ) = Unit
                                })
                                setEnableHardwareScaler(false)
                                setMirror(false)
                                setScalingType(scalingTypeFor(state.scaleMode))
                                tag = state.scaleMode
                            }
                            addView(renderer)
                            tag = renderer
                            onAttachSink(renderer)
                        }
                    },
                    update = { container ->
                        val renderer = container.tag as? SurfaceViewRenderer ?: return@AndroidView
                        val appliedMode = renderer.tag as? DisplayScaleMode
                        if (appliedMode != state.scaleMode) {
                            renderer.tag = state.scaleMode
                            renderer.layoutParams = rendererLayoutParamsFor(state.scaleMode)
                            renderer.setScalingType(scalingTypeFor(state.scaleMode))
                            renderer.requestLayout()
                        }
                        if (renderer.scaleX != zoom) renderer.scaleX = zoom
                        if (renderer.scaleY != zoom) renderer.scaleY = zoom
                        if (renderer.translationX != panX) renderer.translationX = panX
                        if (renderer.translationY != panY) renderer.translationY = panY
                    },
                    onRelease = { container ->
                        val renderer = container.tag as? SurfaceViewRenderer
                        if (renderer != null) {
                            onDetachSink(renderer)
                            runCatching { renderer.release() }
                        }
                    }
                )
            }
        }

        // Combined gesture layer:
        // - Single tap anywhere (or swipe left from right edge) opens the auto-hiding sidebar
        // - Double tap zooms 2x / resets to 1x
        // - Two-finger pinch zooms 1x..4x; one-finger drags when zoomed
        val edgeSwipePx = with(density) { 56.dp.toPx() }
        val swipeThresholdPx = with(density) { 36.dp.toPx() }
        var lastTapTime by remember { mutableLongStateOf(0L) }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(containerSize) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val downPos = down.position
                        val startedAtRightEdge = containerSize.width > 0 &&
                            downPos.x >= containerSize.width - edgeSwipePx
                        var moved = false
                        var multiTouch = false
                        var edgeSwipedOpen = false

                        while (true) {
                            val event = awaitPointerEvent()
                            val pressedCount = event.changes.count { it.pressed }
                            if (pressedCount == 0) break

                            if (pressedCount >= 2) {
                                multiTouch = true
                                val zoomChange = event.calculateZoom()
                                val panChange = event.calculatePan()
                                if (abs(zoomChange - 1f) > 0.002f || panChange.getDistance() > 0.5f) {
                                    moved = true
                                    val newZoom = (zoom * zoomChange).coerceIn(1f, 4f)
                                    zoom = newZoom
                                    val maxX = ((newZoom - 1f) * containerSize.width / 2f).coerceAtLeast(0f)
                                    val maxY = ((newZoom - 1f) * containerSize.height / 2f).coerceAtLeast(0f)
                                    panX = (panX + panChange.x).coerceIn(-maxX, maxX)
                                    panY = (panY + panChange.y).coerceIn(-maxY, maxY)
                                    event.changes.forEach { it.consume() }
                                }
                            } else if (startedAtRightEdge && !sidebarOpen && zoom <= 1.01f) {
                                val currX = event.changes.first().position.x
                                if (downPos.x - currX > swipeThresholdPx) {
                                    moved = true
                                    edgeSwipedOpen = true
                                    sidebarOpen = true
                                    touchSidebar()
                                    event.changes.forEach { it.consume() }
                                }
                            } else if (zoom > 1.01f) {
                                val panChange = event.calculatePan()
                                if (panChange.getDistance() > 1f) {
                                    moved = true
                                    val maxX = ((zoom - 1f) * containerSize.width / 2f).coerceAtLeast(0f)
                                    val maxY = ((zoom - 1f) * containerSize.height / 2f).coerceAtLeast(0f)
                                    panX = (panX + panChange.x).coerceIn(-maxX, maxX)
                                    panY = (panY + panChange.y).coerceIn(-maxY, maxY)
                                    event.changes.forEach { it.consume() }
                                }
                            } else {
                                val dist = (event.changes.first().position - downPos).getDistance()
                                if (dist > 20f) moved = true
                            }
                        }

                        if (!moved && !multiTouch && !edgeSwipedOpen) {
                            val now = System.currentTimeMillis()
                            if (now - lastTapTime < 280L) {
                                if (zoom > 1.05f) {
                                    zoom = 1f
                                    panX = 0f
                                    panY = 0f
                                } else {
                                    zoom = 2f
                                }
                                lastTapTime = 0L
                            } else {
                                lastTapTime = now
                                sidebarOpen = !sidebarOpen
                                if (sidebarOpen) touchSidebar()
                            }
                        }
                    }
                }
        )

        // Translucent HUD Capsule over live video (strictly ZERO live blur, isolated 1Hz recomposition!)
        if (state.hasFirstFrame && state.showFloatingHud && !sidebarOpen) {
            ViewerFloatingHudCapsule(
                statsFlow = statsFlow,
                isReconnecting = state.isReconnecting,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .safeDrawingPadding()
                    .padding(start = 12.dp, top = 10.dp)
            )
        }

        // Non-blocking translucent capsule banner during 10-second ICE auto-recovery (no blur!)
        if (state.hasFirstFrame && state.isReconnecting && !state.showFloatingHud) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .safeDrawingPadding()
                    .padding(top = 10.dp)
                    .clip(CircleShape)
                    .background(Color(0xB8181207))
                    .border(1.dp, StatusAmber.copy(alpha = 0.55f), CircleShape)
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            ) {
                Text(
                    text = "网络波动，正在 10 秒内自动恢复连接...",
                    style = MaterialTheme.typography.labelSmall,
                    color = StatusAmber,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        // Connecting spinner before first frame arrives
        if (!state.hasFirstFrame) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                CircularProgressIndicator(color = AccentCyan, strokeWidth = 3.dp)
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = state.statusText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextPrimary
                )
                Spacer(modifier = Modifier.height(16.dp))
                OutlinedButton(
                    onClick = onDisconnect,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, BorderSubtle)
                ) {
                    Text("取消连接", color = TextPrimary)
                }
            }
        }

        // Tap outside open sidebar to close immediately
        AnimatedVisibility(
            visible = sidebarOpen,
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.25f))
                    .clickable(
                        indication = null,
                        interactionSource = remember { MutableInteractionSource() }
                    ) { sidebarOpen = false }
            )
        }

        // All-in-one right sidebar (stats + volume sliders + display/orientation + disconnect),
        // automatically hides after 3 seconds of inactivity
        AnimatedVisibility(
            visible = sidebarOpen,
            enter = slideInHorizontally(initialOffsetX = { it }),
            exit = slideOutHorizontally(targetOffsetX = { it }),
            modifier = Modifier.align(Alignment.CenterEnd)
        ) {
            ViewerSidebarDrawer(
                state = state,
                statsFlow = statsFlow,
                zoom = zoom,
                onInteract = { touchSidebar() },
                onClose = { sidebarOpen = false },
                onSetScaleMode = {
                    touchSidebar()
                    onSetScaleMode(it)
                },
                onSetOrientation = {
                    touchSidebar()
                    onSetOrientation(it)
                },
                onToggleFloatingHud = {
                    touchSidebar()
                    onToggleFloatingHud()
                },
                onResetZoom = {
                    touchSidebar()
                    zoom = 1f
                    panX = 0f
                    panY = 0f
                },
                onGameVolumeChange = { pct, immediate ->
                    touchSidebar()
                    onGameVolumeChange(pct, immediate)
                },
                onMicVolumeChange = { pct, immediate ->
                    touchSidebar()
                    onMicVolumeChange(pct, immediate)
                },
                onResetVolumes = {
                    touchSidebar()
                    onResetVolumes()
                },
                onDisconnect = {
                    sidebarOpen = false
                    onDisconnect()
                }
            )
        }
    }
}

@Composable
private fun ViewerFloatingHudCapsule(
    statsFlow: StateFlow<ViewerStats>,
    isReconnecting: Boolean,
    modifier: Modifier = Modifier
) {
    val stats by statsFlow.collectAsState()
    val lossHigh = stats.packetLossPercent > 4.0
    val dotColor = when {
        isReconnecting || lossHigh -> StatusAmber
        stats.fps > 1.0 -> StatusGreen
        else -> AccentCyan
    }
    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(Color(0xA3090D16))
            .border(
                width = 1.dp,
                brush = Brush.linearGradient(
                    colors = listOf(Color.White.copy(alpha = 0.24f), Color.White.copy(alpha = 0.08f))
                ),
                shape = CircleShape
            )
            .padding(horizontal = 11.dp, vertical = 5.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Spacer(modifier = Modifier.width(7.dp))
            Text(
                text = if (isReconnecting) "网络波动 · 10秒内自动重连" else stats.shortSummary,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = TextPrimary.copy(alpha = 0.94f)
            )
        }
    }
}

@Composable
private fun ViewerSidebarDrawer(
    state: ViewerState,
    statsFlow: StateFlow<ViewerStats>,
    zoom: Float,
    onInteract: () -> Unit,
    onClose: () -> Unit,
    onSetScaleMode: (DisplayScaleMode) -> Unit,
    onSetOrientation: (OrientationLockMode) -> Unit,
    onToggleFloatingHud: () -> Unit,
    onResetZoom: () -> Unit,
    onGameVolumeChange: (Int, Boolean) -> Unit,
    onMicVolumeChange: (Int, Boolean) -> Unit,
    onResetVolumes: () -> Unit,
    onDisconnect: () -> Unit
) {
    var lastNonZeroGame by remember { mutableIntStateOf(if (state.gameVolumePercent > 0) state.gameVolumePercent else 100) }
    var lastNonZeroMic by remember { mutableIntStateOf(if (state.micVolumePercent > 0) state.micVolumePercent else 100) }

    val sessionLabel = if (state.connectionMode == ConnectionMode.PUBLIC_ROOM && state.roomCode.isNotBlank()) {
        "房间 ${state.roomCode}"
    } else {
        state.targetAddress.ifBlank { "局域网直连" }
    }

    Surface(
        modifier = Modifier
            .fillMaxHeight()
            .width(284.dp)
            // Any touch/drag inside the sidebar resets the 3-second auto-hide timer
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    onInteract()
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        onInteract()
                        if (event.changes.none { it.pressed }) break
                    }
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures { _, dragAmount ->
                    if (dragAmount > 22f) onClose()
                }
            },
        color = Color(0xE80C1220),
        border = BorderStroke(
            1.dp,
            Brush.linearGradient(
                colors = listOf(Color.White.copy(alpha = 0.28f), Color.White.copy(alpha = 0.08f))
            )
        ),
        shape = RoundedCornerShape(topStart = 26.dp, bottomStart = 26.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(horizontal = 16.dp, vertical = 14.dp)
        ) {
            // Drawer Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "观看控制栏",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary
                    )
                    Text(
                        text = "$sessionLabel · 3秒无操作自动隐藏",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary
                    )
                }
                IconButton(onClick = onClose, modifier = Modifier.size(32.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "收起侧边栏",
                        tint = TextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            HorizontalDivider(
                modifier = Modifier.padding(vertical = 10.dp),
                color = BorderSubtle.copy(alpha = 0.7f)
            )

            // Scrollable All-in-One Body: Stats + Dual Volume + Display/Orientation
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // 1. Live Diagnostic Telemetry Card (isolated 1Hz collection only while drawer is open)
                SidebarStatsCard(statsFlow = statsFlow)

                // 2. Dual Audio Mixer Sliders (0-150%)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "声音调节（0–150%）",
                            style = MaterialTheme.typography.labelLarge,
                            color = TextPrimary,
                            fontWeight = FontWeight.SemiBold
                        )
                        TextButton(
                            onClick = onResetVolumes,
                            modifier = Modifier.height(26.dp),
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                        ) {
                            Text("重置", style = MaterialTheme.typography.labelSmall, color = AccentCyan)
                        }
                    }

                    VolumeSliderRow(
                        label = "应用 / 游戏",
                        hint = if (state.senderInternalAudioActive == false) "未开内录" else null,
                        percent = state.gameVolumePercent,
                        icon = if (state.gameVolumePercent == 0) AppIcons.VolumeOff else AppIcons.VolumeUp,
                        accentColor = AccentCyan,
                        onToggleMute = {
                            if (state.gameVolumePercent > 0) {
                                lastNonZeroGame = state.gameVolumePercent
                                onGameVolumeChange(0, true)
                            } else {
                                onGameVolumeChange(lastNonZeroGame, true)
                            }
                        },
                        onValueChange = { pct ->
                            if (pct > 0) lastNonZeroGame = pct
                            onGameVolumeChange(pct, false)
                        },
                        onValueChangeFinished = {
                            onGameVolumeChange(state.gameVolumePercent, true)
                        }
                    )

                    VolumeSliderRow(
                        label = "麦克风",
                        hint = if (state.senderMicActive == false) "发送端未开麦" else null,
                        percent = state.micVolumePercent,
                        icon = if (state.micVolumePercent == 0) AppIcons.VolumeOff else AppIcons.Mic,
                        accentColor = StatusGreen,
                        onToggleMute = {
                            if (state.micVolumePercent > 0) {
                                lastNonZeroMic = state.micVolumePercent
                                onMicVolumeChange(0, true)
                            } else {
                                onMicVolumeChange(lastNonZeroMic, true)
                            }
                        },
                        onValueChange = { pct ->
                            if (pct > 0) lastNonZeroMic = pct
                            onMicVolumeChange(pct, false)
                        },
                        onValueChangeFinished = {
                            onMicVolumeChange(state.micVolumePercent, true)
                        }
                    )
                }

                HorizontalDivider(color = BorderSubtle.copy(alpha = 0.55f))

                // 3. Display Scaling, Orientation & Zoom Reset
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "画面比例",
                        style = MaterialTheme.typography.labelLarge,
                        color = TextPrimary,
                        fontWeight = FontWeight.SemiBold
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DisplayScaleMode.entries.forEach { mode ->
                            SidebarChip(
                                label = mode.label,
                                selected = state.scaleMode == mode,
                                modifier = Modifier.weight(1f),
                                onClick = { onSetScaleMode(mode) }
                            )
                        }
                    }

                    Text(
                        text = "屏幕方向",
                        style = MaterialTheme.typography.labelLarge,
                        color = TextPrimary,
                        fontWeight = FontWeight.SemiBold
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        SidebarChip(
                            label = "自动",
                            selected = state.orientationLock == OrientationLockMode.AUTO,
                            modifier = Modifier.weight(1f),
                            onClick = { onSetOrientation(OrientationLockMode.AUTO) }
                        )
                        SidebarChip(
                            label = "横屏",
                            selected = state.orientationLock == OrientationLockMode.LANDSCAPE,
                            modifier = Modifier.weight(1f),
                            onClick = { onSetOrientation(OrientationLockMode.LANDSCAPE) }
                        )
                        SidebarChip(
                            label = "竖屏",
                            selected = state.orientationLock == OrientationLockMode.PORTRAIT,
                            modifier = Modifier.weight(1f),
                            onClick = { onSetOrientation(OrientationLockMode.PORTRAIT) }
                        )
                    }

                    SidebarChip(
                        label = if (state.showFloatingHud) "顶部状态胶囊：开" else "顶部状态胶囊：关",
                        selected = state.showFloatingHud,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = onToggleFloatingHud
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "画面缩放（双指 / 双击）",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                        if (zoom > 1.05f) {
                            TextButton(
                                onClick = onResetZoom,
                                modifier = Modifier.height(28.dp),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                            ) {
                                Text(
                                    text = String.format("%.1fx 复位", zoom),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = AccentCyan
                                )
                            }
                        } else {
                            Text(
                                text = "1.0x",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = TextSecondary
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Disconnect button pinned at bottom
            Button(
                onClick = onDisconnect,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = StatusRed)
            ) {
                Text("断开并退出观看", fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun SidebarStatsCard(statsFlow: StateFlow<ViewerStats>) {
    val stats by statsFlow.collectAsState()
    val lossHigh = stats.packetLossPercent > 4.0
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = SurfaceElevated.copy(alpha = 0.85f),
        border = BorderStroke(
            1.dp,
            if (lossHigh) StatusAmber.copy(alpha = 0.65f) else BorderSubtle
        ),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    lossHigh -> StatusAmber
                                    stats.fps > 1.0 -> StatusGreen
                                    else -> AccentCyan
                                }
                            )
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "实时传输状态",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = AccentCyan
                    )
                }
                Text(
                    text = stats.codecName,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = TextPrimary
                )
            }

            StatRow("连接路径", stats.iceConnectionType)
            StatRow("分辨率", stats.resolutionText)
            StatRow("实时帧率", if (stats.fps > 0.1) String.format("%.1f fps", stats.fps) else "-")
            StatRow("当前码率", if (stats.bitrateMbps > 0.01) String.format("%.2f Mbps", stats.bitrateMbps) else "-")
            StatRow("往返延迟", if (stats.rttMs >= 0.0) String.format("%.1f ms", stats.rttMs) else "-")
            StatRow(
                label = "丢包率",
                value = String.format("%.1f%%", stats.packetLossPercent),
                valueColor = if (lossHigh) StatusAmber else TextPrimary
            )
            if (stats.jitterBufferMs >= 0.0 || stats.decodeTimeMs >= 0.0) {
                val jb = if (stats.jitterBufferMs >= 0.0) String.format("%.1f", stats.jitterBufferMs) else "-"
                val dec = if (stats.decodeTimeMs >= 0.0) String.format("%.1f", stats.decodeTimeMs) else "-"
                StatRow("缓冲 / 解码", "$jb / $dec ms")
            }

            stats.networkWarning?.let { warn ->
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = warn,
                    style = MaterialTheme.typography.labelSmall,
                    color = StatusAmber
                )
            }
        }
    }
}

@Composable
private fun SidebarChip(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        modifier = modifier
            .height(36.dp)
            .clip(RoundedCornerShape(9.dp))
            .clickable(onClick = onClick),
        color = if (selected) AccentCyanDim else SurfaceElevated,
        border = BorderStroke(1.dp, if (selected) AccentCyan else BorderSubtle),
        shape = RoundedCornerShape(9.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = if (selected) AccentCyan else TextPrimary,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
            )
        }
    }
}

@Composable
private fun StatRow(label: String, value: String, valueColor: Color = TextPrimary) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = TextSecondary
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = valueColor
        )
    }
}

@Composable
private fun VolumeSliderRow(
    label: String,
    hint: String?,
    percent: Int,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    accentColor: Color,
    onToggleMute: () -> Unit,
    onValueChange: (Int) -> Unit,
    onValueChangeFinished: () -> Unit
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(onClick = onToggleMute)
                    .padding(end = 4.dp)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = "静音切换",
                    tint = if (percent == 0) TextSecondary else accentColor,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = TextPrimary
                )
                if (hint != null) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = hint,
                        style = MaterialTheme.typography.labelSmall,
                        color = StatusAmber
                    )
                }
            }
            Text(
                text = "$percent%",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                color = when {
                    percent == 0 -> TextSecondary
                    percent > 100 -> accentColor
                    else -> TextPrimary
                }
            )
        }
        Slider(
            value = percent.toFloat(),
            onValueChange = { raw ->
                val snapped = (raw / 5f).roundToInt() * 5
                onValueChange(snapped.coerceIn(0, 150))
            },
            onValueChangeFinished = onValueChangeFinished,
            valueRange = 0f..150f,
            modifier = Modifier
                .fillMaxWidth()
                .height(30.dp),
            colors = SliderDefaults.colors(
                thumbColor = accentColor,
                activeTrackColor = accentColor,
                inactiveTrackColor = Color.White.copy(alpha = 0.2f)
            )
        )
    }
}

internal fun rendererLayoutParamsFor(scaleMode: DisplayScaleMode): FrameLayout.LayoutParams {
    val size = if (scaleMode == DisplayScaleMode.FIT) {
        ViewGroup.LayoutParams.WRAP_CONTENT
    } else {
        ViewGroup.LayoutParams.MATCH_PARENT
    }
    return FrameLayout.LayoutParams(size, size, Gravity.CENTER)
}

internal fun scalingTypeFor(scaleMode: DisplayScaleMode): RendererCommon.ScalingType {
    return if (scaleMode == DisplayScaleMode.FIT) {
        RendererCommon.ScalingType.SCALE_ASPECT_FIT
    } else {
        RendererCommon.ScalingType.SCALE_ASPECT_FILL
    }
}
