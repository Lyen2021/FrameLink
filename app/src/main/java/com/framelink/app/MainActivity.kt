package com.framelink.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewmodel.compose.viewModel
import com.framelink.app.service.ScreenShareController
import com.framelink.app.ui.HomeScreen
import com.framelink.app.ui.LogScreen
import com.framelink.app.ui.SenderScreen
import com.framelink.app.ui.ViewerScreen
import com.framelink.app.ui.ViewerViewModel
import com.framelink.app.ui.theme.FrameLinkTheme

private enum class AppScreen {
    HOME,
    SENDER,
    VIEWER,
    LOGS
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        setContent {
            FrameLinkTheme {
                var screen by rememberSaveable { mutableStateOf(AppScreen.HOME) }
                var logReturnScreen by rememberSaveable { mutableStateOf(AppScreen.HOME) }
                val senderState by ScreenShareController.state.collectAsState()
                val viewerViewModel: ViewerViewModel = viewModel()

                fun openLogsFrom(origin: AppScreen) {
                    logReturnScreen = origin
                    screen = AppScreen.LOGS
                }

                when (screen) {
                    AppScreen.HOME -> HomeScreen(
                        senderState = senderState,
                        onOpenSender = { screen = AppScreen.SENDER },
                        onOpenViewer = { screen = AppScreen.VIEWER },
                        onOpenLogs = { openLogsFrom(AppScreen.HOME) }
                    )
                    AppScreen.SENDER -> SenderScreen(
                        state = senderState,
                        onBack = { screen = AppScreen.HOME },
                        onMinimizeToBackground = { moveTaskToBack(true) },
                        onOpenLogs = { openLogsFrom(AppScreen.SENDER) }
                    )
                    AppScreen.VIEWER -> ViewerScreen(
                        viewModel = viewerViewModel,
                        onBack = { screen = AppScreen.HOME },
                        onOpenLogs = { openLogsFrom(AppScreen.VIEWER) }
                    )
                    AppScreen.LOGS -> LogScreen(
                        onBack = { screen = logReturnScreen }
                    )
                }
            }
        }
    }
}
