package ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.EmptyState
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TextButton
import io.github.suqi8.coui.kmp.basic.ToolbarTextButton
import io.github.suqi8.coui.kmp.blur.MaterialBlurDefaults
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Undo
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.layout.DialogDefaults
import io.github.suqi8.coui.kmp.overlay.OverlayDialog
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.theme.COUITheme
import model.BackupSummary
import model.StorageStats

@Composable
internal fun BackupsPage(
    backups: List<BackupSummary>,
    storageStats: StorageStats,
    pixcakeRunning: Boolean,
    busy: Boolean,
    escapeTick: Int,
    onOverlayOpenChanged: (Boolean) -> Unit,
    onRollback: (BackupSummary) -> Unit,
    onPruneBackups: (keepPerProject: Int) -> Unit,
    onCopyText: (String, String) -> Unit,
) {
    var rollbackTarget by remember { mutableStateOf<BackupSummary?>(null) }
    var showPruneConfirm by remember { mutableStateOf(false) }
    var selectedKeepCount by remember { mutableStateOf(3) }
    val colors = COUITheme.colorScheme

    LaunchedEffect(rollbackTarget, showPruneConfirm) {
        onOverlayOpenChanged(rollbackTarget != null || showPruneConfirm)
    }
    DisposableEffect(Unit) {
        onDispose { onOverlayOpenChanged(false) }
    }

    LaunchedEffect(escapeTick) {
        if (escapeTick > 0) {
            rollbackTarget = null
            showPruneConfirm = false
        }
    }

    CouiPage(
        title = "备份与回滚",
        topBarStyle = CouiTopBarStyle.SettingsHome,
        wide = isWideWindow(),
        actions = {
            if (backups.isNotEmpty()) {
                ToolbarTextButton(
                    text = "清理旧备份",
                    onClick = { showPruneConfirm = true },
                    enabled = !busy,
                )
            }
        },
        overlays = {
            val target = rollbackTarget
            val blur = panelBlur(MaterialBlurDefaults::dialog)
            OverlayDialog(
                show = showPruneConfirm,
                title = "清理旧备份释放空间？",
                summary = "将为每个项目保留最新 $selectedKeepCount 份安全回滚备份，并删除更早的备份与已回滚记录。",
                backgroundModifier = blur?.backgroundModifier ?: Modifier,
                backgroundColor = blur?.backgroundColor ?: DialogDefaults.backgroundColor(),
                materialStroke = blur != null,
                onDismissRequest = { showPruneConfirm = false },
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
                ) {
                    Text(
                        text = "每项目保留份数",
                        style = COUITheme.textStyles.bodyXS,
                        color = colors.labelSecondary,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(3, 5, 10).forEach { count ->
                            val selected = selectedKeepCount == count
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(CircleShape)
                                    .background(if (selected) colors.primary else subtleSurfaceColor())
                                    .border(
                                        width = if (selected) 0.75.dp else 0.5.dp,
                                        color = if (selected) colors.primary else colors.divider.copy(alpha = 0.28f),
                                        shape = CircleShape,
                                    )
                                    .clickable(enabled = !busy) { selectedKeepCount = count }
                                    .padding(horizontal = 12.dp, vertical = 7.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "保留 $count 份",
                                    style = COUITheme.textStyles.bodyXS,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (selected) colors.labelOnColor else colors.labelPrimary,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
                DialogButtonBar(
                    negative = DialogButtonBarAction("取消", onClick = { showPruneConfirm = false }),
                    positive = if (!busy) {
                        DialogButtonBarAction(
                            text = "确认清理",
                            recommended = true,
                            onClick = {
                                val keep = selectedKeepCount
                                showPruneConfirm = false
                                onPruneBackups(keep)
                            },
                        )
                    } else {
                        null
                    },
                )
            }
            OverlayDialog(
                show = target != null,
                title = "确认回滚此操作？",
                summary = target?.let {
                    if (it.state.mode == "update") {
                        "将恢复项目「${it.state.projectName}」(${it.state.projectId}) 在本次更新前的数据库与工作区版本，并自动关闭该项目的后台自动同步（防止被远端新版重新覆盖）。"
                    } else {
                        "将安全撤销导入项目「${it.state.projectName}」(${it.state.projectId})，删除由该次导入创建的目录和索引行，并自动关闭该项目的后台自动同步。"
                    }
                } ?: "",
                backgroundModifier = blur?.backgroundModifier ?: Modifier,
                backgroundColor = blur?.backgroundColor ?: DialogDefaults.backgroundColor(),
                materialStroke = blur != null,
                onDismissRequest = { rollbackTarget = null },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction("取消", onClick = { rollbackTarget = null }),
                    positive = null,
                    neutral = if (!busy && !pixcakeRunning) {
                        DialogButtonBarAction(
                            text = "确认回滚",
                            onClick = {
                                target?.let(onRollback)
                                rollbackTarget = null
                            },
                        )
                    } else {
                        null
                    },
                )
            }
        },
    ) {
        item(key = "storage_overview") {
            Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = formatBytes(storageStats.hubBytes),
                            style = COUITheme.textStyles.headlineXS,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.primary,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "Sync Hub 占用",
                            style = COUITheme.textStyles.bodyXS,
                            color = colors.labelSecondary,
                        )
                    }
                    StatDivider()
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = formatBytes(storageStats.backupBytes),
                            style = COUITheme.textStyles.headlineXS,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.labelPrimary,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "回滚备份（${storageStats.backupCount} 份）",
                            style = COUITheme.textStyles.bodyXS,
                            color = colors.labelSecondary,
                        )
                    }
                }
            }
        }

        if (backups.isEmpty()) {
            item(key = "empty_backups") {
                Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    EmptyState(
                        title = "暂无导入或更新备份记录",
                        subtitle = "执行任意一次同步导入后，一致性 SQLite 备份会自动保存在此处",
                        modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp),
                    )
                }
            }
        } else {
            item(key = "backups_list") {
                PreferenceCategory(title = "操作历史（${backups.size} 条）")
                Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    CardListGroup {
                        backups.forEach { bak ->
                            val st = bak.state
                            val canRollback = st.status != "rolled_back" && !pixcakeRunning && !busy
                            val (statusLabel, statusColor) = when (st.status) {
                                "committed" -> "已完成" to colors.success
                                "rolled_back" -> "已回滚" to colors.labelTertiary
                                "publishing", "registering" -> "执行中断" to colors.orange
                                "failed" -> "失败" to colors.error
                                else -> st.status to colors.labelSecondary
                            }
                            val errText = st.error?.takeIf { it.isNotBlank() }
                            item {
                                BasicComponent(
                                    title = "${st.projectName} (${st.projectId})",
                                    summary = "${formatLocalTime(st.createdUtc)} · ${if (st.mode == "update") "更新覆盖" else "新建导入"}",
                                    startAction = {
                                        Icon(
                                            imageVector = COUIIcons.Undo,
                                            contentDescription = null,
                                            modifier = Modifier.size(24.dp),
                                            tint = when (st.status) {
                                                "rolled_back" -> colors.labelTertiary
                                                "failed" -> colors.error
                                                "publishing", "registering" -> colors.orange
                                                else -> colors.primary
                                            },
                                        )
                                    },
                                    endActions = {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            StatusDotPill(
                                                text = statusLabel,
                                                dotColor = statusColor,
                                                containerColor = statusColor.copy(alpha = if (colors.isDark) 0.16f else 0.12f),
                                                textColor = statusColor,
                                            )
                                            if (st.status != "rolled_back") {
                                                TextButton(
                                                    text = "回滚",
                                                    onClick = { rollbackTarget = bak },
                                                    enabled = canRollback,
                                                    colors = ButtonDefaults.textButtonColors(),
                                                    minHeight = 32.dp,
                                                    insideMargin = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                                )
                                            }
                                        }
                                    },
                                    bottomAction = errText?.let { errMsg ->
                                        {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(top = 6.dp)
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .background(colors.error.copy(alpha = if (colors.isDark) 0.14f else 0.08f))
                                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                Text(
                                                    text = errMsg,
                                                    style = COUITheme.textStyles.bodyXS,
                                                    color = colors.error,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f),
                                                )
                                                TextButton(
                                                    text = "复制错误",
                                                    onClick = { onCopyText(errMsg, "错误信息") },
                                                    colors = ButtonDefaults.textButtonColors(),
                                                    minHeight = 26.dp,
                                                    insideMargin = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                                )
                                            }
                                        }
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
