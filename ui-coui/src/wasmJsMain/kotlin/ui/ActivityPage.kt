package ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import bridge.TauriBridge
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TextButton
import io.github.suqi8.coui.kmp.blur.MaterialBlurDefaults
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Close
import io.github.suqi8.coui.kmp.icon.extended.Delete
import io.github.suqi8.coui.kmp.icon.extended.Folder
import io.github.suqi8.coui.kmp.icon.extended.Refresh
import io.github.suqi8.coui.kmp.icon.extended.Search
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.layout.DialogDefaults
import io.github.suqi8.coui.kmp.overlay.OverlayDialog
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.theme.COUITheme
import model.DaemonStatusSnapshot

@Composable
internal fun ActivityPage(
    status: DaemonStatusSnapshot,
    busy: Boolean,
    escapeTick: Int,
    onOverlayOpenChanged: (Boolean) -> Unit,
    onSyncNow: () -> Unit,
    onClearLogs: () -> Unit,
    onOpenLogFolder: () -> Unit,
    onCopyText: (String, String) -> Unit,
) {
    var logLevelFilter by remember {
        val saved = TauriBridge.getPref("log_level_filter")
        val initial = when (saved) {
            "all", "warn_up", "error" -> saved
            else -> if (TauriBridge.getPref("errors_only") == "1") "warn_up" else "all"
        }
        mutableStateOf(initial)
    }
    var logSearchQuery by remember { mutableStateOf("") }
    var showClearConfirm by remember { mutableStateOf(false) }
    val colors = COUITheme.colorScheme

    LaunchedEffect(showClearConfirm) {
        onOverlayOpenChanged(showClearConfirm)
    }
    DisposableEffect(Unit) {
        onDispose { onOverlayOpenChanged(false) }
    }

    LaunchedEffect(escapeTick) {
        if (escapeTick > 0) {
            showClearConfirm = false
        }
    }

    val errorOrWarnLogs = remember(status.recentLogs) {
        status.recentLogs.filter { it.level == "error" || it.level == "warn" }
    }
    val filteredAll = remember(status.recentLogs, logLevelFilter, logSearchQuery) {
        val q = logSearchQuery.trim().lowercase()
        status.recentLogs.filter { log ->
            val levelOk = when (logLevelFilter) {
                "error" -> log.level == "error"
                "warn_up" -> log.level == "error" || log.level == "warn"
                else -> true
            }
            if (!levelOk) return@filter false
            if (q.isEmpty()) return@filter true
            log.message.lowercase().contains(q) || log.level.lowercase().contains(q)
        }
    }
    val totalFilteredCount = filteredAll.size
    val visibleLogs = remember(filteredAll) { filteredAll.take(120) }

    CouiPage(
        title = "动态与队列",
        topBarStyle = CouiTopBarStyle.SettingsHome,
        wide = isWideWindow(),
        actions = {
            IconButton(onClick = onOpenLogFolder) {
                Icon(COUIIcons.Folder, contentDescription = "打开日志目录", tint = colors.labelPrimary)
            }
            IconButton(
                onClick = { showClearConfirm = true },
                enabled = !busy,
            ) {
                Icon(
                    COUIIcons.Delete,
                    contentDescription = "清空日志",
                    tint = if (busy) colors.labelTertiary else colors.labelPrimary,
                )
            }
            IconButton(
                onClick = onSyncNow,
                enabled = !busy,
            ) {
                Icon(
                    COUIIcons.Refresh,
                    contentDescription = "刷新",
                    tint = if (busy) colors.labelTertiary else colors.primary,
                )
            }
        },
        overlays = {
            val blur = panelBlur(MaterialBlurDefaults::dialog)
            OverlayDialog(
                show = showClearConfirm,
                title = "确认清空本地同步日志？",
                summary = "将清空内存与 pixcake-sync.log 中的历史同步记录，不影响任何项目数据或备份。",
                backgroundModifier = blur?.backgroundModifier ?: Modifier,
                backgroundColor = blur?.backgroundColor ?: DialogDefaults.backgroundColor(),
                materialStroke = blur != null,
                onDismissRequest = { showClearConfirm = false },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction("取消", onClick = { showClearConfirm = false }),
                    positive = if (!busy) {
                        DialogButtonBarAction(
                            text = "确认清空",
                            recommended = true,
                            onClick = {
                                showClearConfirm = false
                                onClearLogs()
                            },
                        )
                    } else {
                        null
                    },
                )
            }
        },
    ) {
        item(key = "daemon_info") {
            PreferenceCategory(title = "后台守护状态")
            Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item {
                        BasicComponent(
                            title = "像素蛋糕进程状态",
                            summary = if (status.pixcakeRunning) "正在运行（入库更新将自动排队）" else "未运行（可随时安全读写）",
                            endActions = {
                                Text(
                                    text = if (status.pixcakeRunning) "运行中" else "已退出",
                                    style = COUITheme.textStyles.bodyM,
                                    color = if (status.pixcakeRunning) colors.orange else colors.success,
                                )
                            },
                        )
                    }
                    item {
                        BasicComponent(
                            title = "运行模式",
                            summary = status.appDir,
                            onClick = { onCopyText(status.appDir, "运行目录路径") },
                            endActions = {
                                Text(
                                    text = if (status.portableMode) "便携模式" else "标准模式",
                                    style = COUITheme.textStyles.bodyM,
                                    color = colors.primary,
                                )
                            },
                        )
                    }
                    item {
                        BasicComponent(
                            title = "上次扫描时间",
                            endActions = {
                                Text(
                                    text = status.lastScanUtc?.takeIf { it.isNotBlank() }?.let { formatLocalTime(it) } ?: "尚未扫描",
                                    style = COUITheme.textStyles.bodyM,
                                    color = colors.labelTertiary,
                                )
                            },
                        )
                    }
                }
            }
        }

        item(key = "pending_section") {
            PreferenceCategory(title = "待应用队列（像素蛋糕退出后自动入库）")
            Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                if (status.pendingQueue.isEmpty()) {
                    BasicComponent(
                        title = "当前无等待应用的项目",
                        summary = "当对端推送新版本且本机像素蛋糕正在运行时，会自动排队在此处",
                    )
                } else {
                    CardListGroup {
                        status.pendingQueue.forEach { item ->
                            item {
                                BasicComponent(
                                    title = "${item.name} (${item.projectId})",
                                    summary = item.reason,
                                )
                            }
                        }
                    }
                }
            }
        }

        item(key = "logs_section") {
            var searchFocused by remember { mutableStateOf(false) }
            val subtleBorder = colors.divider.copy(alpha = 0.28f)
            Row(
                modifier = Modifier.fillMaxWidth().padding(end = 16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    PreferenceCategory(title = "近期同步日志（点击条目可复制）")
                }
                TextButton(
                    text = "复制错误日志",
                    onClick = {
                        val content = errorOrWarnLogs.joinToString("\n") { log ->
                            "[${formatLocalTime(log.timestampUtc)}] [${log.level.uppercase()}] ${log.message}"
                        }
                        onCopyText(content, "错误日志（${errorOrWarnLogs.size} 条）")
                    },
                    enabled = errorOrWarnLogs.isNotEmpty(),
                    colors = ButtonDefaults.textButtonColors(),
                    minHeight = 30.dp,
                    insideMargin = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(38.dp)
                        .clip(CircleShape)
                        .background(colors.cardBackground)
                        .border(
                            width = if (searchFocused) 1.2.dp else 0.5.dp,
                            color = if (searchFocused) colors.primary.copy(alpha = 0.72f) else subtleBorder,
                            shape = CircleShape,
                        )
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = COUIIcons.Search,
                        contentDescription = null,
                        tint = if (searchFocused) colors.primary else colors.labelTertiary,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (logSearchQuery.isEmpty()) {
                            Text(
                                text = "搜索日志关键字或级别…",
                                style = COUITheme.textStyles.bodyM,
                                color = colors.labelTertiary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        BasicTextField(
                            value = logSearchQuery,
                            onValueChange = { logSearchQuery = it },
                            singleLine = true,
                            textStyle = COUITheme.textStyles.bodyM.copy(color = colors.labelPrimary),
                            cursorBrush = SolidColor(colors.primary),
                            modifier = Modifier
                                .fillMaxWidth()
                                .onFocusChanged { searchFocused = it.isFocused },
                        )
                    }
                    if (logSearchQuery.isNotEmpty()) {
                        Spacer(Modifier.width(6.dp))
                        Box(
                            modifier = Modifier
                                .size(20.dp)
                                .clip(CircleShape)
                                .background(subtleSurfaceColor(darkAlpha = 0.12f, lightAlpha = 0.08f))
                                .clickable { logSearchQuery = "" },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = COUIIcons.Close,
                                contentDescription = "清除搜索",
                                tint = colors.labelSecondary,
                                modifier = Modifier.size(12.dp),
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    listOf(
                        "all" to "全部",
                        "warn_up" to "警告及以上",
                        "error" to "仅错误",
                    ).forEach { (key, label) ->
                        val active = logLevelFilter == key
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (active) colors.primary else colors.cardBackground)
                                .border(
                                    width = if (active) 0.75.dp else 0.5.dp,
                                    color = if (active) colors.primary else subtleBorder,
                                    shape = CircleShape,
                                )
                                .clickable {
                                    logLevelFilter = key
                                    TauriBridge.setPref("log_level_filter", key)
                                }
                                .padding(horizontal = 12.dp, vertical = 5.dp),
                        ) {
                            Text(
                                text = label,
                                style = COUITheme.textStyles.bodyXS,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (active) colors.labelOnColor else colors.labelSecondary,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
            Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                if (visibleLogs.isEmpty()) {
                    val emptyTitle = when {
                        logSearchQuery.isNotBlank() -> "未找到匹配「${logSearchQuery.trim()}」的日志"
                        logLevelFilter == "error" -> "当前无错误日志"
                        logLevelFilter == "warn_up" -> "当前无错误或警告日志"
                        else -> "暂无日志"
                    }
                    BasicComponent(title = emptyTitle)
                } else {
                    CardListGroup {
                        visibleLogs.forEach { log ->
                            val dot = when (log.level) {
                                "success" -> colors.success
                                "error" -> colors.error
                                "warn" -> colors.orange
                                else -> colors.primary
                            }
                            val tsText = formatLocalTime(log.timestampUtc)
                            item {
                                BasicComponent(
                                    title = log.message,
                                    summary = tsText,
                                    onClick = {
                                        onCopyText("[$tsText] [${log.level.uppercase()}] ${log.message}", "日志内容")
                                    },
                                    startAction = {
                                        Box(
                                            modifier = Modifier
                                                .size(8.dp)
                                                .clip(CircleShape)
                                                .background(dot),
                                        )
                                    },
                                )
                            }
                        }
                        if (totalFilteredCount > 120) {
                            item {
                                BasicComponent(
                                    title = "仅展示最新 120 / 共 $totalFilteredCount 条，完整日志请打开日志目录查看",
                                    onClick = onOpenLogFolder,
                                    endActions = {
                                        TextButton(
                                            text = "打开目录",
                                            onClick = onOpenLogFolder,
                                            colors = ButtonDefaults.textButtonColors(),
                                            minHeight = 30.dp,
                                            insideMargin = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
