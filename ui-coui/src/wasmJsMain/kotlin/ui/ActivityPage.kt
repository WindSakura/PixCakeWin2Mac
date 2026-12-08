package ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import bridge.TauriBridge
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.blur.MaterialBlurDefaults
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Delete
import io.github.suqi8.coui.kmp.icon.extended.Folder
import io.github.suqi8.coui.kmp.icon.extended.Refresh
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
    onSyncNow: () -> Unit,
    onClearLogs: () -> Unit,
    onOpenLogFolder: () -> Unit,
    onCopyText: (String, String) -> Unit,
) {
    var errorsOnly by remember { mutableStateOf(TauriBridge.getPref("errors_only") == "1") }
    var showClearConfirm by remember { mutableStateOf(false) }
    val colors = COUITheme.colorScheme
    val visibleLogs = remember(status.recentLogs, errorsOnly) {
        val base = if (errorsOnly) {
            status.recentLogs.filter { it.level == "error" || it.level == "warn" }
        } else {
            status.recentLogs
        }
        base.take(120)
    }

    CouiPage(
        title = "动态与队列",
        topBarStyle = CouiTopBarStyle.SettingsHome,
        wide = isWideWindow(),
        actions = {
            IconButton(onClick = onOpenLogFolder) {
                Icon(COUIIcons.Folder, contentDescription = "打开日志目录", tint = colors.labelPrimary)
            }
            IconButton(onClick = { showClearConfirm = true }) {
                Icon(COUIIcons.Delete, contentDescription = "清空日志", tint = colors.labelPrimary)
            }
            IconButton(onClick = onSyncNow) {
                Icon(COUIIcons.Refresh, contentDescription = "刷新", tint = colors.primary)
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
                    positive = DialogButtonBarAction(
                        text = "确认清空",
                        recommended = true,
                        onClick = {
                            showClearConfirm = false
                            onClearLogs()
                        },
                    ),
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
                                    text = status.lastScanUtc?.take(19)?.replace('T', ' ') ?: "尚未扫描",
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
            Row(
                modifier = Modifier.fillMaxWidth().padding(end = 16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    PreferenceCategory(title = "近期同步日志（点击条目可复制）")
                }
                val filterShape = CircleShape
                Box(
                    modifier = Modifier
                        .clip(filterShape)
                        .background(if (errorsOnly) colors.primary else colors.cardBackground)
                        .border(
                            width = if (errorsOnly) 0.75.dp else 0.5.dp,
                            color = if (errorsOnly) colors.primary else colors.divider.copy(alpha = 0.28f),
                            shape = filterShape,
                        )
                        .clickable {
                            errorsOnly = !errorsOnly
                            TauriBridge.setPref("errors_only", if (errorsOnly) "1" else "0")
                        }
                        .padding(horizontal = 12.dp, vertical = 5.dp),
                ) {
                    Text(
                        text = if (errorsOnly) "显示全部" else "仅看错误",
                        style = COUITheme.textStyles.bodyXS,
                        fontWeight = FontWeight.Medium,
                        color = if (errorsOnly) colors.labelOnColor else colors.labelSecondary,
                    )
                }
            }
            Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                if (visibleLogs.isEmpty()) {
                    BasicComponent(title = if (errorsOnly) "当前无错误或警告日志" else "暂无日志")
                } else {
                    CardListGroup {
                        visibleLogs.forEach { log ->
                            val dot = when (log.level) {
                                "success" -> colors.success
                                "error" -> colors.error
                                "warn" -> colors.orange
                                else -> colors.primary
                            }
                            val tsText = log.timestampUtc.take(19).replace('T', ' ')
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
                    }
                }
            }
        }
    }
}
