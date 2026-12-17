package com.framelink.app.ui

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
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
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.framelink.app.logging.FrameLinkLog
import com.framelink.app.logging.LogEntry
import com.framelink.app.logging.LogLevel
import com.framelink.app.ui.theme.AccentCyan
import com.framelink.app.ui.theme.AppIcons
import com.framelink.app.ui.theme.LiquidGlassBackdrop
import com.framelink.app.ui.theme.LiquidGlassCard
import com.framelink.app.ui.theme.LiquidGlassChip
import com.framelink.app.ui.theme.LiquidGlassInset
import com.framelink.app.ui.theme.StatusAmber
import com.framelink.app.ui.theme.StatusGreen
import com.framelink.app.ui.theme.StatusRed
import com.framelink.app.ui.theme.TextPrimary
import com.framelink.app.ui.theme.TextSecondary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class LogFilter(val label: String) {
    ALL("全部"),
    SIG("信令"),
    ICE("ICE"),
    CONN("连接"),
    STATS("统计"),
    WARN_ERR("告警/崩溃")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogScreen(
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val enabled by FrameLinkLog.enabledFlow.collectAsState()
    val entries by FrameLinkLog.entriesFlow.collectAsState()
    val diskUsage by FrameLinkLog.diskUsageFlow.collectAsState()

    var filter by remember { mutableStateOf(LogFilter.ALL) }
    var exporting by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        FrameLinkLog.refreshDiskUsage()
    }

    val filtered = remember(entries, filter) {
        when (filter) {
            LogFilter.ALL -> entries
            LogFilter.SIG -> entries.filter { it.tag == FrameLinkLog.TAG_SIG }
            LogFilter.ICE -> entries.filter { it.tag == FrameLinkLog.TAG_ICE }
            LogFilter.CONN -> entries.filter {
                it.tag == FrameLinkLog.TAG_CONN || it.tag == FrameLinkLog.TAG_AUDIO
            }
            LogFilter.STATS -> entries.filter {
                it.tag == FrameLinkLog.TAG_STATS || it.tag == FrameLinkLog.TAG_BASELINE
            }
            LogFilter.WARN_ERR -> entries.filter {
                it.level == LogLevel.WARN ||
                    it.level == LogLevel.ERROR ||
                    it.tag == FrameLinkLog.TAG_THERMAL ||
                    it.tag == FrameLinkLog.TAG_CRASH
            }
        }
    }

    val listState = rememberLazyListState()
    LaunchedEffect(filtered.size) {
        if (filtered.isNotEmpty()) {
            listState.scrollToItem(filtered.lastIndex)
        }
    }

    fun shareExportLogs() {
        if (exporting) return
        exporting = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { FrameLinkLog.exportLogFile(context) }
            }
            exporting = false
            result.onSuccess { file ->
                val uri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    file
                )
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, "FrameLink 诊断日志 (${file.name})")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val chooser = Intent.createChooser(shareIntent, "分享诊断日志")
                runCatching { context.startActivity(chooser) }
                    .onFailure {
                        Toast.makeText(context, "未找到可分享的应用", Toast.LENGTH_SHORT).show()
                    }
            }.onFailure { err ->
                Toast.makeText(context, "导出失败：${err.message ?: "未知错误"}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    LiquidGlassBackdrop(animateAllowed = false) {
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                TopAppBar(
                    title = { Text("诊断日志", color = TextPrimary, fontWeight = FontWeight.SemiBold) },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "返回",
                                tint = TextPrimary
                            )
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
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Switch + Capacity Summary Glass Card
                LiquidGlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 26.dp,
                    accentBorderColor = if (enabled) AccentCyan else null
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "开启本地诊断日志",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = TextPrimary
                                )
                                Spacer(modifier = Modifier.height(3.dp))
                                Text(
                                    text = if (enabled) {
                                        "记录信令、脱敏 ICE、连接状态、每秒统计、温控与崩溃"
                                    } else {
                                        "默认关闭（零开销）；排查连接/画质问题时可随时打开"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = TextSecondary
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Switch(
                                checked = enabled,
                                onCheckedChange = { FrameLinkLog.setEnabled(it) }
                            )
                        }

                        LiquidGlassInset(
                            modifier = Modifier.fillMaxWidth(),
                            cornerRadius = 14.dp
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "内存 ${entries.size}/${FrameLinkLog.MAX_RING_ENTRIES} 条",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = TextSecondary
                                )
                                Text(
                                    text = "文件 ${diskUsage.fileCount}/3 · ${formatByteSize(diskUsage.totalBytes)} / 6 MB",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = TextSecondary
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Button(
                                onClick = { shareExportLogs() },
                                enabled = !exporting && (entries.isNotEmpty() || diskUsage.totalBytes > 0L),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp),
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = AccentCyan)
                            ) {
                                Icon(
                                    imageVector = AppIcons.Share,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (exporting) "打包中..." else "一键分享导出",
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            OutlinedButton(
                                onClick = {
                                    FrameLinkLog.clear()
                                    Toast.makeText(context, "日志已清空", Toast.LENGTH_SHORT).show()
                                },
                                enabled = entries.isNotEmpty() || diskUsage.totalBytes > 0L,
                                modifier = Modifier.height(44.dp),
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f))
                            ) {
                                Icon(
                                    imageVector = AppIcons.Delete,
                                    contentDescription = null,
                                    tint = StatusRed,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("清空", color = TextPrimary)
                            }
                        }
                    }
                }

                // Filter Chips
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    LogFilter.entries.forEach { item ->
                        LiquidGlassChip(
                            label = item.label,
                            selected = filter == item,
                            height = 34.dp,
                            onClick = { filter = item }
                        )
                    }
                }

                // Live Log Viewer Glass Card
                LiquidGlassCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    cornerRadius = 24.dp
                ) {
                    LiquidGlassInset(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(8.dp),
                        cornerRadius = 18.dp
                    ) {
                        if (filtered.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(24.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = if (enabled) {
                                        "暂无匹配的日志记录，开始共享或观看后会实时显示在这里"
                                    } else {
                                        "日志记录当前为关闭状态，打开上方开关即可开始采集"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = TextSecondary
                                )
                            }
                        } else {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                items(filtered, key = { it.id }) { entry ->
                                    LogEntryRow(entry = entry)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LogEntryRow(entry: LogEntry) {
    val levelColor = when (entry.level) {
        LogLevel.ERROR -> StatusRed
        LogLevel.WARN -> StatusAmber
        LogLevel.INFO -> when (entry.tag) {
            FrameLinkLog.TAG_STATS,
            FrameLinkLog.TAG_BASELINE -> StatusGreen
            FrameLinkLog.TAG_CONN -> AccentCyan
            else -> TextPrimary
        }
        LogLevel.DEBUG -> TextSecondary
    }

    Text(
        text = entry.formatShort(),
        fontSize = 11.sp,
        lineHeight = 15.sp,
        fontFamily = FontFamily.Monospace,
        color = levelColor
    )
}

private fun formatByteSize(bytes: Long): String {
    return when {
        bytes < 1024L -> "${bytes} B"
        bytes < 1024L * 1024L -> String.format("%.1f KB", bytes / 1024.0)
        else -> String.format("%.2f MB", bytes / (1024.0 * 1024.0))
    }
}
