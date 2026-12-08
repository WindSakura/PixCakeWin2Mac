package ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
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
    onRollback: (BackupSummary) -> Unit,
    onPruneBackups: () -> Unit,
) {
    var rollbackTarget by remember { mutableStateOf<BackupSummary?>(null) }
    var showPruneConfirm by remember { mutableStateOf(false) }
    val colors = COUITheme.colorScheme

    CouiPage(
        title = "备份与回滚",
        topBarStyle = CouiTopBarStyle.SettingsHome,
        wide = isWideWindow(),
        actions = {
            if (backups.isNotEmpty()) {
                ToolbarTextButton(
                    text = "清理旧备份",
                    onClick = { showPruneConfirm = true },
                )
            }
        },
        overlays = {
            val target = rollbackTarget
            val blur = panelBlur(MaterialBlurDefaults::dialog)
            OverlayDialog(
                show = showPruneConfirm,
                title = "清理旧备份释放空间？",
                summary = "将为每个项目保留最新 3 份安全回滚备份，并删除更早的备份与已回滚记录。",
                backgroundModifier = blur?.backgroundModifier ?: Modifier,
                backgroundColor = blur?.backgroundColor ?: DialogDefaults.backgroundColor(),
                materialStroke = blur != null,
                onDismissRequest = { showPruneConfirm = false },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction("取消", onClick = { showPruneConfirm = false }),
                    positive = DialogButtonBarAction(
                        text = "确认清理",
                        recommended = true,
                        onClick = {
                            showPruneConfirm = false
                            onPruneBackups()
                        },
                    ),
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
                    neutral = DialogButtonBarAction(
                        text = "确认回滚",
                        onClick = {
                            target?.let(onRollback)
                            rollbackTarget = null
                        },
                    ),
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
                            val canRollback = st.status != "rolled_back" && !pixcakeRunning
                            item {
                                BasicComponent(
                                    title = "${st.projectName} (${st.projectId})",
                                    summary = "${st.createdUtc.take(19).replace('T', ' ')} · ${if (st.mode == "update") "更新覆盖" else "新建导入"} · ${st.status}",
                                    startAction = {
                                        Icon(
                                            imageVector = COUIIcons.Undo,
                                            contentDescription = null,
                                            modifier = Modifier.size(24.dp),
                                            tint = if (st.status == "rolled_back") colors.labelTertiary else colors.primary,
                                        )
                                    },
                                    endActions = {
                                        if (st.status == "rolled_back") {
                                            Text(
                                                text = "已回滚",
                                                style = COUITheme.textStyles.bodyS,
                                                color = colors.labelTertiary,
                                            )
                                        } else {
                                            TextButton(
                                                text = "回滚",
                                                onClick = { rollbackTarget = bak },
                                                enabled = canRollback,
                                                colors = ButtonDefaults.textButtonColors(),
                                                minHeight = 32.dp,
                                                insideMargin = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                            )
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
