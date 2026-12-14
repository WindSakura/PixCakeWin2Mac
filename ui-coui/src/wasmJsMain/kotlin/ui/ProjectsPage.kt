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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import bridge.TauriBridge
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardDefaults
import io.github.suqi8.coui.kmp.basic.Checkbox
import io.github.suqi8.coui.kmp.basic.EmptyState
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.Switch
import io.github.suqi8.coui.kmp.basic.TagView
import io.github.suqi8.coui.kmp.basic.TagViewDefaults
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TextButton
import io.github.suqi8.coui.kmp.basic.ToolbarTextButton
import io.github.suqi8.coui.kmp.basic.TopTips
import io.github.suqi8.coui.kmp.blur.MaterialBlurDefaults
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Close
import io.github.suqi8.coui.kmp.icon.extended.GridView
import io.github.suqi8.coui.kmp.icon.extended.ListView
import io.github.suqi8.coui.kmp.icon.extended.Pause
import io.github.suqi8.coui.kmp.icon.extended.Play
import io.github.suqi8.coui.kmp.icon.extended.Search
import io.github.suqi8.coui.kmp.icon.extended.SelectAll
import io.github.suqi8.coui.kmp.icon.extended.Sort
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.layout.DialogDefaults
import io.github.suqi8.coui.kmp.overlay.OverlayDialog
import io.github.suqi8.coui.kmp.theme.COUITheme
import model.DaemonStatusSnapshot
import model.HistoryRevView
import model.ProjectDetailInfo
import model.SyncProgressEvent
import model.SyncStatusCode
import model.SyncedProjectView

private data class PendingRestoreRevision(
    val project: SyncedProjectView,
    val rev: HistoryRevView,
)

@Composable
internal fun ProjectsPage(
    status: DaemonStatusSnapshot,
    busy: Boolean,
    syncProgress: SyncProgressEvent?,
    errorBanner: String?,
    syncHubDir: String,
    mappingsCount: Int,
    selectionMode: Boolean,
    selectedKeys: Set<String>,
    searchFocusTick: Int,
    escapeTick: Int,
    selectAllTick: Int,
    listState: LazyListState,
    onOverlayOpenChanged: (Boolean) -> Unit,
    onEnterSelection: (initialKey: String?) -> Unit,
    onExitSelection: () -> Unit,
    onToggleSelect: (String) -> Unit,
    onSelectKeys: (Set<String>) -> Unit,
    onToggleSelectAll: (Set<String>) -> Unit,
    onSyncNow: () -> Unit,
    onTogglePause: () -> Unit,
    onToggleAutoSync: (String, Long, Boolean) -> Unit,
    onPush: (SyncedProjectView, Boolean) -> Unit,
    onPull: (SyncedProjectView, Boolean, Boolean) -> Unit,
    onResolveConflict: (SyncedProjectView, String) -> Unit,
    onRestoreRevision: (SyncedProjectView, String, Boolean) -> Unit,
    onQuickAddMapping: (String) -> Unit,
    onNavigateSettings: () -> Unit,
    onOpenPath: (String) -> Unit,
    onCopyText: (String, String) -> Unit,
) {
    var conflictTarget by remember { mutableStateOf<SyncedProjectView?>(null) }
    var detailTargetKey by remember { mutableStateOf<Pair<String, Long>?>(null) }
    var forcePushConfirmTarget by remember { mutableStateOf<SyncedProjectView?>(null) }
    var pendingRestoreRev by remember { mutableStateOf<PendingRestoreRevision?>(null) }
    var pendingForceMissingPull by remember { mutableStateOf<SyncedProjectView?>(null) }
    var detailInfo by remember { mutableStateOf<ProjectDetailInfo?>(null) }
    var detailLoading by remember { mutableStateOf(false) }
    var detailError by remember { mutableStateOf<String?>(null) }
    var detailRetryTick by remember { mutableStateOf(0) }
    var searchQuery by remember { mutableStateOf("") }
    var activeFilter by remember { mutableStateOf(ProjectFilter.All) }
    var activeSort by remember {
        mutableStateOf(
            ProjectSort.entries.firstOrNull { it.name == TauriBridge.getPref("project_sort") }
                ?: ProjectSort.Priority,
        )
    }
    var compactMode by remember { mutableStateOf(TauriBridge.getPref("compact_mode") == "1") }
    var lastSelectedKey by remember { mutableStateOf<String?>(null) }
    var shiftHeld by remember { mutableStateOf(false) }
    val searchFocusRequester = remember { FocusRequester() }
    val windowInfo = LocalWindowInfo.current
    val colors = COUITheme.colorScheme
    val ultraWide = isUltraWideWindow()

    val detailTarget = remember(detailTargetKey, status.projects) {
        detailTargetKey?.let { (acc, pid) ->
            status.projects.firstOrNull { it.account == acc && it.projectId == pid }
        }
    }

    LaunchedEffect(detailTargetKey, detailTarget) {
        if (detailTargetKey != null && detailTarget == null) {
            detailTargetKey = null
        }
    }

    LaunchedEffect(
        conflictTarget,
        detailTargetKey,
        forcePushConfirmTarget,
        pendingRestoreRev,
        pendingForceMissingPull,
    ) {
        onOverlayOpenChanged(
            conflictTarget != null ||
                detailTargetKey != null ||
                forcePushConfirmTarget != null ||
                pendingRestoreRev != null ||
                pendingForceMissingPull != null,
        )
    }

    LaunchedEffect(selectionMode) {
        if (!selectionMode) {
            lastSelectedKey = null
            shiftHeld = false
        }
    }

    LaunchedEffect(searchFocusTick) {
        if (searchFocusTick > 0) {
            runCatching { searchFocusRequester.requestFocus() }
        }
    }

    LaunchedEffect(escapeTick) {
        if (escapeTick > 0) {
            when {
                pendingRestoreRev != null -> pendingRestoreRev = null
                pendingForceMissingPull != null -> pendingForceMissingPull = null
                forcePushConfirmTarget != null -> forcePushConfirmTarget = null
                conflictTarget != null -> conflictTarget = null
                detailTargetKey != null -> detailTargetKey = null
            }
        }
    }

    LaunchedEffect(detailTargetKey, detailRetryTick) {
        val key = detailTargetKey
        if (key == null) {
            detailInfo = null
            detailError = null
            detailLoading = false
        } else {
            detailLoading = true
            detailError = null
            detailInfo = null
            TauriBridge.getProjectDetail(key.first, key.second)
                .onSuccess { detailInfo = it }
                .onFailure { detailError = it.message ?: "读取详情失败" }
            detailLoading = false
        }
    }

    val pendingSyncCount = remember(status.projects) {
        status.projects.count {
            it.autoSync && it.status in ACTIONABLE_SYNC_STATUSES && it.lastError.isNullOrBlank()
        }
    }
    val pendingCount = remember(status.projects) {
        status.projects.count { it.status in PENDING_STATUSES }
    }
    val issuesCount = remember(status.projects) {
        status.projects.count {
            it.status == SyncStatusCode.CONFLICT ||
                it.status == SyncStatusCode.MISSING_LOCAL_DB ||
                !it.lastError.isNullOrBlank()
        }
    }
    val syncedCount = remember(status.projects) {
        status.projects.count { it.status == SyncStatusCode.SYNCED }
    }

    val filteredProjects = remember(status.projects, searchQuery, activeFilter, activeSort) {
        val q = searchQuery.trim().lowercase()
        val matched = status.projects.filter { proj ->
            val matchesFilter = when (activeFilter) {
                ProjectFilter.All -> true
                ProjectFilter.Pending -> proj.status in PENDING_STATUSES
                ProjectFilter.Issues -> proj.status == SyncStatusCode.CONFLICT ||
                    proj.status == SyncStatusCode.MISSING_LOCAL_DB ||
                    !proj.lastError.isNullOrBlank()
                ProjectFilter.Synced -> proj.status == SyncStatusCode.SYNCED
            }
            val matchesSearch = q.isEmpty() ||
                proj.name.lowercase().contains(q) ||
                proj.projectId.toString().contains(q)
            matchesFilter && matchesSearch
        }
        when (activeSort) {
            ProjectSort.Priority -> matched.sortedWith(
                compareBy<SyncedProjectView> { p ->
                    when {
                        p.status == SyncStatusCode.CONFLICT -> 0
                        !p.lastError.isNullOrBlank() || p.status == SyncStatusCode.MISSING_LOCAL_DB -> 1
                        p.status in PRIORITY_MID_STATUSES -> 2
                        p.status == SyncStatusCode.LOCAL_ONLY -> 3
                        else -> 4
                    }
                }.thenByDescending { it.autoSync }.thenByDescending { it.localUpdatedMs },
            )
            ProjectSort.Recent -> matched.sortedByDescending { it.localUpdatedMs }
            ProjectSort.Photos -> matched.sortedByDescending { it.thumbnailCount }
        }
    }
    val visibleKeys = remember(filteredProjects) {
        filteredProjects.mapTo(HashSet()) { projectSelectionKey(it) }
    }
    val allVisibleSelected = visibleKeys.isNotEmpty() && visibleKeys.all { it in selectedKeys }
    val chunkedRows = remember(filteredProjects, ultraWide) {
        if (ultraWide) filteredProjects.chunked(2) else emptyList()
    }

    LaunchedEffect(selectAllTick) {
        if (selectAllTick > 0 && filteredProjects.isNotEmpty()) {
            if (!selectionMode) {
                onEnterSelection(null)
            }
            onSelectKeys(visibleKeys)
        }
    }

    fun handleSelectionClick(key: String) {
        val isShift = shiftHeld || windowInfo.keyboardModifiers.isShiftPressed
        val anchor = lastSelectedKey
        if (isShift && anchor != null) {
            val anchorIdx = filteredProjects.indexOfFirst { projectSelectionKey(it) == anchor }
            val targetIdx = filteredProjects.indexOfFirst { projectSelectionKey(it) == key }
            if (anchorIdx >= 0 && targetIdx >= 0) {
                val range = if (anchorIdx <= targetIdx) anchorIdx..targetIdx else targetIdx..anchorIdx
                val rangeKeys = buildSet {
                    for (i in range) {
                        add(projectSelectionKey(filteredProjects[i]))
                    }
                }
                onSelectKeys(selectedKeys + rangeKeys)
                lastSelectedKey = key
                return
            }
        }
        onToggleSelect(key)
        lastSelectedKey = key
    }

    val isListScrolling = remember(listState) { { listState.isScrollInProgress } }

    CouiPage(
        title = if (selectionMode) {
            if (selectedKeys.isEmpty()) "选择项目" else "已选 ${selectedKeys.size} 项"
        } else {
            "PixCake Sync"
        },
        modifier = Modifier.onPreviewKeyEvent { event ->
            if (event.key == Key.ShiftLeft || event.key == Key.ShiftRight) {
                when (event.type) {
                    KeyEventType.KeyDown -> shiftHeld = true
                    KeyEventType.KeyUp -> shiftHeld = false
                }
            }
            false
        },
        subtitle = if (selectionMode && status.pixcakeRunning) {
            "像素蛋糕运行中，批量推送与拉取已禁用"
        } else {
            ""
        },
        topBarStyle = CouiTopBarStyle.Small,
        wide = isWideWindow(),
        maxContentWidth = if (ultraWide) 1120.dp else 780.dp,
        listState = listState,
        navigationIcon = if (selectionMode) {
            {
                IconButton(onClick = onExitSelection) {
                    Icon(
                        imageVector = COUIIcons.Close,
                        contentDescription = "退出多选",
                        tint = colors.labelPrimary,
                    )
                }
            }
        } else {
            null
        },
        actions = {
            if (selectionMode) {
                ToolbarTextButton(
                    text = if (allVisibleSelected) "取消全选" else "全选",
                    onClick = { onToggleSelectAll(visibleKeys) },
                )
            } else {
                if (status.projects.isNotEmpty()) {
                    IconButton(onClick = { onEnterSelection(null) }) {
                        Icon(
                            imageVector = COUIIcons.SelectAll,
                            contentDescription = "多选项目",
                            tint = colors.labelPrimary,
                        )
                    }
                }
                IconButton(onClick = onTogglePause) {
                    Icon(
                        imageVector = if (status.autoSyncPaused) COUIIcons.Play else COUIIcons.Pause,
                        contentDescription = if (status.autoSyncPaused) "恢复同步" else "暂停同步",
                        tint = if (status.autoSyncPaused) colors.orange else colors.labelPrimary,
                    )
                }
            }
        },
        overlays = {
            val target = conflictTarget
            val blur = panelBlur(MaterialBlurDefaults::dialog)
            OverlayDialog(
                show = target != null,
                title = "双端修改冲突对比",
                summary = target?.let {
                    if (status.pixcakeRunning) {
                        "像素蛋糕正在运行：请先退出像素蛋糕客户端后再执行冲突解决，以确保数据库一致性。"
                    } else {
                        "项目「${it.name}」(${it.projectId}) 在本机与同步仓均有修改。覆盖前会自动生成可回滚事务备份。"
                    }
                } ?: "",
                backgroundModifier = blur?.backgroundModifier ?: Modifier,
                backgroundColor = blur?.backgroundColor ?: DialogDefaults.backgroundColor(),
                materialStroke = blur != null,
                onDismissRequest = { conflictTarget = null },
            ) {
                if (target != null) {
                    ConflictDiffPanel(
                        proj = target,
                        currentOs = status.currentOs,
                    )
                    Spacer(Modifier.height(14.dp))
                }
                DialogButtonBar(
                    negative = DialogButtonBarAction("取消", onClick = { conflictTarget = null }),
                    positive = if (!status.pixcakeRunning && !busy) {
                        DialogButtonBarAction(
                            text = "保留本机并推送",
                            recommended = true,
                            onClick = {
                                target?.let { onResolveConflict(it, "keep_local") }
                                conflictTarget = null
                            },
                        )
                    } else {
                        null
                    },
                    neutral = if (!status.pixcakeRunning && !busy) {
                        DialogButtonBarAction(
                            text = "采用对端（备份本机）",
                            onClick = {
                                target?.let { onResolveConflict(it, "use_remote") }
                                conflictTarget = null
                            },
                        )
                    } else {
                        null
                    },
                )
            }

            val detProj = detailTarget
            OverlayDialog(
                show = detProj != null,
                title = detProj?.name?.ifBlank { "项目 ${detProj.projectId}" } ?: "项目详情",
                backgroundModifier = blur?.backgroundModifier ?: Modifier,
                backgroundColor = blur?.backgroundColor ?: DialogDefaults.backgroundColor(),
                materialStroke = blur != null,
                onDismissRequest = { detailTargetKey = null },
            ) {
                if (detProj != null) {
                    ProjectDetailDialogBody(
                        proj = detProj,
                        detail = detailInfo,
                        loading = detailLoading,
                        detailError = detailError,
                        currentOs = status.currentOs,
                        pixcakeRunning = status.pixcakeRunning,
                        busy = busy,
                        onRetryDetail = { detailRetryTick += 1 },
                        onOpenPath = onOpenPath,
                        onCopyText = onCopyText,
                        onQuickAddMapping = { pref ->
                            detailTargetKey = null
                            onQuickAddMapping(pref)
                        },
                        onPullAllowMissing = {
                            pendingForceMissingPull = detProj
                        },
                        onRequestForcePush = {
                            forcePushConfirmTarget = detProj
                        },
                        onPullLatest = {
                            detailTargetKey = null
                            onPull(detProj, false, false)
                        },
                        onRestoreRevision = { rev ->
                            pendingRestoreRev = PendingRestoreRevision(detProj, rev)
                        },
                        onClose = { detailTargetKey = null },
                    )
                }
            }

            val fpTarget = forcePushConfirmTarget
            OverlayDialog(
                show = fpTarget != null,
                title = "确认强制推送本机版本？",
                summary = fpTarget?.let {
                    "将直接以本机项目「${it.name.ifBlank { "项目 ${it.projectId}" }}」(${it.projectId}) 覆盖同步仓最新版本（旧版本仍会保留在同步仓历史快照中）。"
                } ?: "",
                backgroundModifier = blur?.backgroundModifier ?: Modifier,
                backgroundColor = blur?.backgroundColor ?: DialogDefaults.backgroundColor(),
                materialStroke = blur != null,
                onDismissRequest = { forcePushConfirmTarget = null },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction("取消", onClick = { forcePushConfirmTarget = null }),
                    positive = if (!status.pixcakeRunning && !busy) {
                        DialogButtonBarAction(
                            text = "确认强制推送",
                            recommended = true,
                            onClick = {
                                fpTarget?.let { onPush(it, true) }
                                forcePushConfirmTarget = null
                                detailTargetKey = null
                            },
                        )
                    } else {
                        null
                    },
                )
            }

            val restoreReq = pendingRestoreRev
            OverlayDialog(
                show = restoreReq != null,
                title = "确认恢复历史快照？",
                summary = restoreReq?.let { pr ->
                    val projLabel = pr.project.name.ifBlank { "项目 ${pr.project.projectId}" }
                    val revTime = formatLocalTime(pr.rev.createdUtc)
                    val revOs = formatOsLabel(pr.rev.sourceOs)
                    "将把项目「$projLabel」(${pr.project.projectId}) 恢复至版本 ${pr.rev.revId.take(12)}（$revTime · $revOs）。\n操作前会自动创建事务备份并覆盖本机项目库与工作区；恢复历史版本后会自动暂停该项目的后台自动同步。"
                } ?: "",
                backgroundModifier = blur?.backgroundModifier ?: Modifier,
                backgroundColor = blur?.backgroundColor ?: DialogDefaults.backgroundColor(),
                materialStroke = blur != null,
                onDismissRequest = { pendingRestoreRev = null },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction("取消", onClick = { pendingRestoreRev = null }),
                    positive = if (!status.pixcakeRunning && !busy) {
                        DialogButtonBarAction(
                            text = "确认恢复",
                            recommended = true,
                            onClick = {
                                restoreReq?.let { pr ->
                                    onRestoreRevision(pr.project, pr.rev.revId, false)
                                }
                                pendingRestoreRev = null
                                detailTargetKey = null
                            },
                        )
                    } else {
                        null
                    },
                )
            }

            val forceMissingTarget = pendingForceMissingPull
            OverlayDialog(
                show = forceMissingTarget != null,
                title = "确认忽略缺失原图并导入？",
                summary = forceMissingTarget?.let { proj ->
                    val projLabel = proj.name.ifBlank { "项目 ${proj.projectId}" }
                    "项目「$projLabel」(${proj.projectId}) 存在本机未找到的原图文件。继续导入将跳过缺失原图，仅写入数据库与已就绪文件（写入前会自动生成可回滚事务备份）。"
                } ?: "",
                backgroundModifier = blur?.backgroundModifier ?: Modifier,
                backgroundColor = blur?.backgroundColor ?: DialogDefaults.backgroundColor(),
                materialStroke = blur != null,
                onDismissRequest = { pendingForceMissingPull = null },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction("取消", onClick = { pendingForceMissingPull = null }),
                    positive = if (!status.pixcakeRunning && !busy) {
                        DialogButtonBarAction(
                            text = "确认忽略缺失导入",
                            recommended = true,
                            onClick = {
                                forceMissingTarget?.let { onPull(it, false, true) }
                                pendingForceMissingPull = null
                                detailTargetKey = null
                            },
                        )
                    } else {
                        null
                    },
                )
            }
        },
    ) {
        if (errorBanner != null) {
            item(key = "err_tip") {
                TopTips(
                    text = errorBanner,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }
        }

        if (status.pixcakeRunning) {
            item(key = "running_tip") {
                TopTips(
                    text = if (selectionMode) {
                        "像素蛋糕运行中，批量推送与拉取已禁用；请先退出像素蛋糕客户端后再执行批量同步。"
                    } else {
                        "像素蛋糕正在运行：为保护 SQLite 数据库安全，入库更新已自动排队，退出客户端后将立即应用。"
                    },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }
        }

        if (status.unmappedPrefixes.isNotEmpty()) {
            item(key = "unmapped_drives_tip") {
                UnmappedDriveCard(
                    prefixes = status.unmappedPrefixes,
                    onQuickAddMapping = onQuickAddMapping,
                )
            }
        }

        item(key = "overview_card") {
            Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp)) {
                    val activeProg = syncProgress?.takeIf { it.active && it.total > 0 }
                    val (dotColor, statusTitle) = when {
                        activeProg != null -> colors.primary to "正在同步（${activeProg.current}/${activeProg.total}）${activeProg.projectName.ifBlank { "" }}"
                        status.conflictCount > 0 -> colors.error to "存在 ${status.conflictCount} 个双端冲突待处理"
                        status.failedCount > 0 -> colors.error to "存在 ${status.failedCount} 个同步失败项目"
                        status.pixcakeRunning -> colors.orange to "像素蛋糕运行中 · 写库操作自动排队"
                        status.autoSyncPaused -> colors.labelTertiary to "后台自动同步已暂停"
                        busy -> colors.primary to "正在扫描并同步项目…"
                        pendingSyncCount > 0 -> colors.primary to "发现 $pendingSyncCount 个自动同步项目待更新"
                        else -> colors.success to "后台守护运行中 · 安全就绪"
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            modifier = Modifier.weight(1f).padding(end = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(14.dp)
                                    .clip(CircleShape)
                                    .background(dotColor.copy(alpha = 0.18f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(dotColor),
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = statusTitle,
                                style = COUITheme.textStyles.bodyL,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.labelPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (pendingSyncCount > 0 && !status.pixcakeRunning && !busy) {
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(colors.primary)
                                    .clickable(onClick = onSyncNow)
                                    .padding(horizontal = 14.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "一键同步 $pendingSyncCount 项",
                                    style = COUITheme.textStyles.bodyXS,
                                    fontWeight = FontWeight.Medium,
                                    color = colors.labelOnColor,
                                )
                            }
                        } else {
                            val envLabel = if (status.portableMode) {
                                "便携 · ${formatOsLabel(status.currentOs)}"
                            } else {
                                formatOsLabel(status.currentOs)
                            }
                            val timeLabel = status.lastScanUtc?.takeIf { it.isNotBlank() }?.let { utc ->
                                val localFull = formatLocalTime(utc)
                                localFull.substringAfter(' ', localFull)
                            }
                            val metaText = if (!timeLabel.isNullOrBlank()) "$envLabel · $timeLabel" else envLabel
                            Text(
                                text = metaText,
                                style = COUITheme.textStyles.bodyXS,
                                color = colors.labelSecondary,
                            )
                        }
                    }

                    if (status.mounts.isNotEmpty() || status.pixcakeRunning) {
                        Spacer(Modifier.height(10.dp))
                        val neutralPillBg = subtleSurfaceColor(darkAlpha = 0.07f, lightAlpha = 0.048f)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            status.mounts.forEach { m ->
                                StatusDotPill(
                                    text = if (m.reachable) m.label else "${m.label} 未挂载",
                                    dotColor = if (m.reachable) colors.success else colors.orange,
                                    containerColor = if (m.reachable) {
                                        neutralPillBg
                                    } else {
                                        colors.orange.copy(alpha = 0.14f)
                                    },
                                    textColor = if (m.reachable) colors.labelSecondary else colors.orange,
                                )
                            }
                            StatusDotPill(
                                text = if (status.pixcakeRunning) "像素蛋糕运行中" else "像素蛋糕未运行 · 可写库",
                                dotColor = if (status.pixcakeRunning) colors.orange else colors.labelSecondary.copy(alpha = 0.6f),
                                containerColor = if (status.pixcakeRunning) {
                                    colors.orange.copy(alpha = 0.14f)
                                } else {
                                    subtleSurfaceColor(darkAlpha = 0.055f, lightAlpha = 0.04f)
                                },
                                textColor = if (status.pixcakeRunning) colors.orange else colors.labelSecondary,
                            )
                        }
                    }

                    Spacer(Modifier.height(14.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(0.5.dp)
                            .background(colors.divider.copy(alpha = 0.65f)),
                    )
                    Spacer(Modifier.height(12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        StatColumn(
                            label = "全部项目",
                            value = status.projects.size.toString(),
                            valueColor = if (activeFilter == ProjectFilter.All) colors.primary else colors.labelPrimary,
                            selected = activeFilter == ProjectFilter.All,
                            onClick = { activeFilter = ProjectFilter.All },
                            modifier = Modifier.weight(1f),
                        )
                        StatColumn(
                            label = "待同步",
                            value = pendingCount.toString(),
                            valueColor = when {
                                pendingCount > 0 -> colors.primary
                                activeFilter == ProjectFilter.Pending -> colors.primary
                                else -> colors.labelTertiary
                            },
                            selected = activeFilter == ProjectFilter.Pending,
                            onClick = { activeFilter = ProjectFilter.Pending },
                            modifier = Modifier.weight(1f),
                        )
                        StatColumn(
                            label = "冲突/失败",
                            value = issuesCount.toString(),
                            valueColor = when {
                                issuesCount > 0 -> colors.error
                                activeFilter == ProjectFilter.Issues -> colors.primary
                                else -> colors.labelTertiary
                            },
                            selected = activeFilter == ProjectFilter.Issues,
                            onClick = { activeFilter = ProjectFilter.Issues },
                            modifier = Modifier.weight(1f),
                        )
                        StatColumn(
                            label = "已同步",
                            value = syncedCount.toString(),
                            valueColor = when {
                                syncedCount > 0 -> colors.success
                                activeFilter == ProjectFilter.Synced -> colors.primary
                                else -> colors.labelTertiary
                            },
                            selected = activeFilter == ProjectFilter.Synced,
                            onClick = { activeFilter = ProjectFilter.Synced },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        if (status.projects.isNotEmpty()) {
            item(key = "search_and_filter") {
                var searchFocused by remember { mutableStateOf(false) }
                val controlShape = CircleShape
                val subtleBorder = colors.divider.copy(alpha = 0.28f)
                val sortActive = activeSort != ProjectSort.Priority
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .height(40.dp)
                            .clip(controlShape)
                            .background(colors.cardBackground)
                            .border(
                                width = if (searchFocused) 1.2.dp else 0.5.dp,
                                color = if (searchFocused) colors.primary.copy(alpha = 0.72f) else subtleBorder,
                                shape = controlShape,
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
                            if (searchQuery.isEmpty()) {
                                Text(
                                    text = "搜索项目名称或 ID…",
                                    style = COUITheme.textStyles.bodyM,
                                    color = colors.labelTertiary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            BasicTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                singleLine = true,
                                textStyle = COUITheme.textStyles.bodyM.copy(color = colors.labelPrimary),
                                cursorBrush = SolidColor(colors.primary),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(searchFocusRequester)
                                    .onFocusChanged { searchFocused = it.isFocused },
                            )
                        }
                        if (searchQuery.isNotEmpty()) {
                            Spacer(Modifier.width(6.dp))
                            Box(
                                modifier = Modifier
                                    .size(20.dp)
                                    .clip(CircleShape)
                                    .background(subtleSurfaceColor(darkAlpha = 0.12f, lightAlpha = 0.08f))
                                    .clickable { searchQuery = "" },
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
                            .height(40.dp)
                            .clip(controlShape)
                            .background(if (sortActive) colors.primary.copy(alpha = 0.14f) else colors.cardBackground)
                            .border(
                                width = if (sortActive) 1.dp else 0.5.dp,
                                color = if (sortActive) colors.primary.copy(alpha = 0.35f) else subtleBorder,
                                shape = controlShape,
                            )
                            .clickable {
                                val nextIdx = (activeSort.ordinal + 1) % ProjectSort.entries.size
                                activeSort = ProjectSort.entries[nextIdx]
                                TauriBridge.setPref("project_sort", activeSort.name)
                            }
                            .padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            imageVector = COUIIcons.Sort,
                            contentDescription = "切换排序",
                            tint = if (sortActive) colors.primary else colors.labelSecondary,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            text = activeSort.label,
                            style = COUITheme.textStyles.bodyS,
                            fontWeight = FontWeight.Medium,
                            color = if (sortActive) colors.primary else colors.labelPrimary,
                            maxLines = 1,
                        )
                    }

                    Row(
                        modifier = Modifier
                            .height(40.dp)
                            .clip(controlShape)
                            .background(if (compactMode) colors.primary.copy(alpha = 0.14f) else colors.cardBackground)
                            .border(
                                width = if (compactMode) 1.dp else 0.5.dp,
                                color = if (compactMode) colors.primary.copy(alpha = 0.35f) else subtleBorder,
                                shape = controlShape,
                            )
                            .clickable {
                                compactMode = !compactMode
                                TauriBridge.setPref("compact_mode", if (compactMode) "1" else "0")
                            }
                            .padding(horizontal = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            imageVector = if (compactMode) COUIIcons.ListView else COUIIcons.GridView,
                            contentDescription = if (compactMode) "切换为舒适视图" else "切换为紧凑视图",
                            tint = if (compactMode) colors.primary else colors.labelSecondary,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            text = if (compactMode) "紧凑" else "舒适",
                            style = COUITheme.textStyles.bodyS,
                            fontWeight = if (compactMode) FontWeight.Medium else FontWeight.Normal,
                            color = if (compactMode) colors.primary else colors.labelSecondary,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        item(key = "projects_header") {
            val isFiltered = activeFilter != ProjectFilter.All || searchQuery.isNotBlank()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (!isFiltered) {
                        "全部项目 · ${status.projects.size}"
                    } else {
                        "${activeFilter.label} · ${filteredProjects.size} / ${status.projects.size}"
                    },
                    style = COUITheme.textStyles.bodyS,
                    fontWeight = FontWeight.Medium,
                    color = colors.labelSecondary,
                )
                if (isFiltered) {
                    Text(
                        text = "重置筛选",
                        style = COUITheme.textStyles.bodyXS,
                        fontWeight = FontWeight.Medium,
                        color = colors.primary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable {
                                searchQuery = ""
                                activeFilter = ProjectFilter.All
                            }
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                } else if (status.projects.isNotEmpty()) {
                    Text(
                        text = "点击卡片查看详情",
                        style = COUITheme.textStyles.bodyXS,
                        color = colors.labelTertiary,
                    )
                }
            }
        }

        if (status.projects.isEmpty()) {
            item(key = "empty_projects") {
                val missingHub = syncHubDir.isBlank()
                val missingMappings = mappingsCount == 0
                if (missingHub || missingMappings) {
                    Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 20.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = "完成初始化配置后开始同步",
                                    style = COUITheme.textStyles.bodyL,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.labelPrimary,
                                )
                                Text(
                                    text = "检测到以下必需配置尚未就绪，完成后将自动发现并同步双端项目：",
                                    style = COUITheme.textStyles.bodyS,
                                    color = colors.labelSecondary,
                                )
                            }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(subtleSurfaceColor(darkAlpha = 0.065f, lightAlpha = 0.045f))
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (missingHub) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(7.dp)
                                                .clip(CircleShape)
                                                .background(colors.orange),
                                        )
                                        Text(
                                            text = "未配置同步中转目录（Sync Hub）：请指定 NAS、移动硬盘或共享目录",
                                            style = COUITheme.textStyles.bodyXS,
                                            color = colors.labelPrimary,
                                        )
                                    }
                                }
                                if (missingMappings) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(7.dp)
                                                .clip(CircleShape)
                                                .background(colors.orange),
                                        )
                                        Text(
                                            text = "未添加共享盘路径映射：请建立 Windows 盘符/UNC 路径与 macOS 挂载路径对应关系",
                                            style = COUITheme.textStyles.bodyXS,
                                            color = colors.labelPrimary,
                                        )
                                    }
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                TextButton(
                                    text = "前往设置配置",
                                    onClick = onNavigateSettings,
                                    colors = ButtonDefaults.textButtonColorsPrimary(),
                                    minHeight = 36.dp,
                                    insideMargin = PaddingValues(horizontal = 16.dp, vertical = 7.dp),
                                )
                                TextButton(
                                    text = "立即刷新",
                                    onClick = onSyncNow,
                                    enabled = !busy,
                                    colors = ButtonDefaults.textButtonColors(),
                                    minHeight = 36.dp,
                                    insideMargin = PaddingValues(horizontal = 14.dp, vertical = 7.dp),
                                )
                            }
                        }
                    }
                } else {
                    Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                        EmptyState(
                            title = "暂无可同步的本地项目",
                            subtitle = "请前往「设置」确认像素蛋糕数据目录与 Sync Hub 同步仓路径",
                            actionText = "立即刷新",
                            onActionClick = onSyncNow,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp),
                        )
                    }
                }
            }
        } else if (filteredProjects.isEmpty()) {
            item(key = "empty_filtered_projects") {
                Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    EmptyState(
                        title = "没有匹配的项目",
                        subtitle = "尝试清除搜索关键词或切换筛选状态",
                        actionText = "重置筛选",
                        onActionClick = {
                            searchQuery = ""
                            activeFilter = ProjectFilter.All
                        },
                        modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                    )
                }
            }
        } else if (ultraWide) {
            items(
                count = chunkedRows.size,
                key = { rowIdx ->
                    val row = chunkedRows[rowIdx]
                    if (row.size == 2) {
                        "${row[0].account}_${row[0].projectId}__${row[1].account}_${row[1].projectId}"
                    } else {
                        "${row[0].account}_${row[0].projectId}"
                    }
                },
                contentType = {
                    when {
                        selectionMode -> "row_select"
                        compactMode -> "row_compact"
                        else -> "row_normal"
                    }
                },
            ) { rowIdx ->
                val row = chunkedRows[rowIdx]
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = if (compactMode) 8.dp else 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    row.forEach { proj ->
                        val key = projectSelectionKey(proj)
                        Box(modifier = Modifier.weight(1f)) {
                            ProjectCard(
                                proj = proj,
                                pixcakeRunning = status.pixcakeRunning,
                                busy = busy,
                                compactMode = compactMode,
                                selectionMode = selectionMode,
                                selected = key in selectedKeys,
                                isScrolling = isListScrolling,
                                onToggleSelect = { handleSelectionClick(key) },
                                onLongPressSelect = {
                                    lastSelectedKey = key
                                    onEnterSelection(key)
                                },
                                onOpenDetail = { detailTargetKey = proj.account to proj.projectId },
                                onToggleAutoSync = { onToggleAutoSync(proj.account, proj.projectId, it) },
                                onPush = { onPush(proj, false) },
                                onPull = { onPull(proj, false, false) },
                                onPullAllowMissing = { pendingForceMissingPull = proj },
                                onOpenConflict = { conflictTarget = proj },
                                onQuickAddMapping = onQuickAddMapping,
                                onCopyError = { err -> onCopyText(err, "失败原因") },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                    if (row.size == 1) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        } else {
            items(
                count = filteredProjects.size,
                key = { "${filteredProjects[it].account}_${filteredProjects[it].projectId}" },
                contentType = { idx ->
                    val p = filteredProjects[idx]
                    val actionable = p.status in ACTIONABLE_CARD_STATUSES || !p.lastError.isNullOrBlank()
                    when {
                        selectionMode -> "select"
                        actionable -> "actionable"
                        compactMode -> "compact"
                        else -> "normal"
                    }
                },
            ) { idx ->
                val proj = filteredProjects[idx]
                val key = projectSelectionKey(proj)
                ProjectCard(
                    proj = proj,
                    pixcakeRunning = status.pixcakeRunning,
                    busy = busy,
                    compactMode = compactMode,
                    selectionMode = selectionMode,
                    selected = key in selectedKeys,
                    isScrolling = isListScrolling,
                    onToggleSelect = { handleSelectionClick(key) },
                    onLongPressSelect = {
                        lastSelectedKey = key
                        onEnterSelection(key)
                    },
                    onOpenDetail = { detailTargetKey = proj.account to proj.projectId },
                    onToggleAutoSync = { onToggleAutoSync(proj.account, proj.projectId, it) },
                    onPush = { onPush(proj, false) },
                    onPull = { onPull(proj, false, false) },
                    onPullAllowMissing = { pendingForceMissingPull = proj },
                    onOpenConflict = { conflictTarget = proj },
                    onQuickAddMapping = onQuickAddMapping,
                    onCopyError = { err -> onCopyText(err, "失败原因") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = if (compactMode) 6.dp else 10.dp),
                )
            }
        }
    }
}

@Composable
private fun ConflictDiffPanel(
    proj: SyncedProjectView,
    currentOs: String,
) {
    val colors = COUITheme.colorScheme
    val localOsLabel = formatOsLabel(currentOs)
    val remoteOsLabel = proj.remoteSourceOs?.takeIf { it.isNotBlank() }?.let(::formatOsLabel) ?: "对端"
    val localTimeLabel = if (proj.localUpdatedMs > 0L) formatLocalTimeMs(proj.localUpdatedMs) else "未知"
    val remoteTimeLabel = proj.remoteUpdatedUtc?.takeIf { it.isNotBlank() }?.let(::formatLocalTime) ?: "未知"
    val localRevLabel = proj.localRevId?.takeIf { it.isNotBlank() }?.take(12) ?: "未同步"
    val remoteRevLabel = proj.remoteRevId?.takeIf { it.isNotBlank() }?.take(12) ?: "未知"
    val remoteSourceLabel = proj.remoteSourceDevice?.takeIf { it.isNotBlank() }?.let { dev ->
        "$dev · $remoteOsLabel"
    } ?: remoteOsLabel

    fun diffTag(a: Long, b: Long): String {
        val d = a - b
        return when {
            d > 0 -> " (+$d)"
            d < 0 -> " ($d)"
            else -> ""
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(14.dp))
                .background(colors.primary.copy(alpha = 0.08f))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "本机（$localOsLabel）",
                style = COUITheme.textStyles.bodyS,
                fontWeight = FontWeight.SemiBold,
                color = colors.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "照片：${proj.thumbnailCount} 张${diffTag(proj.thumbnailCount, proj.remoteThumbnailCount)}",
                style = COUITheme.textStyles.bodyXS,
                color = colors.labelPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "已修：${proj.editedCount} 张${diffTag(proj.editedCount, proj.remoteEditedCount)}",
                style = COUITheme.textStyles.bodyXS,
                color = colors.labelPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "标星：${proj.starCount} 张${diffTag(proj.starCount, proj.remoteStarCount)}",
                style = COUITheme.textStyles.bodyXS,
                color = colors.labelPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp)
                    .height(0.5.dp)
                    .background(colors.divider.copy(alpha = 0.45f)),
            )
            Text(
                text = "修改：$localTimeLabel",
                style = COUITheme.textStyles.bodyXS,
                color = colors.labelSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "来源：本机 · $localOsLabel",
                style = COUITheme.textStyles.bodyXS,
                color = colors.labelTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "版本：$localRevLabel",
                style = COUITheme.textStyles.bodyXS,
                color = colors.labelTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(14.dp))
                .background(colors.orange.copy(alpha = 0.10f))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "同步仓（$remoteOsLabel）",
                style = COUITheme.textStyles.bodyS,
                fontWeight = FontWeight.SemiBold,
                color = colors.orange,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "照片：${proj.remoteThumbnailCount} 张${diffTag(proj.remoteThumbnailCount, proj.thumbnailCount)}",
                style = COUITheme.textStyles.bodyXS,
                color = colors.labelPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "已修：${proj.remoteEditedCount} 张${diffTag(proj.remoteEditedCount, proj.editedCount)}",
                style = COUITheme.textStyles.bodyXS,
                color = colors.labelPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "标星：${proj.remoteStarCount} 张${diffTag(proj.remoteStarCount, proj.starCount)}",
                style = COUITheme.textStyles.bodyXS,
                color = colors.labelPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp)
                    .height(0.5.dp)
                    .background(colors.divider.copy(alpha = 0.45f)),
            )
            Text(
                text = "修改：$remoteTimeLabel",
                style = COUITheme.textStyles.bodyXS,
                color = colors.labelSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "来源：$remoteSourceLabel",
                style = COUITheme.textStyles.bodyXS,
                color = colors.labelTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "版本：$remoteRevLabel",
                style = COUITheme.textStyles.bodyXS,
                color = colors.labelTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ProjectDetailDialogBody(
    proj: SyncedProjectView,
    detail: ProjectDetailInfo?,
    loading: Boolean,
    detailError: String?,
    currentOs: String,
    pixcakeRunning: Boolean,
    busy: Boolean,
    onRetryDetail: () -> Unit,
    onOpenPath: (String) -> Unit,
    onCopyText: (String, String) -> Unit,
    onQuickAddMapping: (String) -> Unit,
    onPullAllowMissing: () -> Unit,
    onRequestForcePush: () -> Unit,
    onPullLatest: () -> Unit,
    onRestoreRevision: (HistoryRevView) -> Unit,
    onClose: () -> Unit,
) {
    val colors = COUITheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 400.dp)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ProjectCoverThumb(
                coverPath = detail?.coverPath ?: proj.coverPath,
                name = proj.name,
                projectId = proj.projectId,
                size = 46.dp,
                cacheVersion = "${proj.localUpdatedMs}_${proj.remoteUpdatedUtc.orEmpty()}",
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "ID ${proj.projectId} · ${proj.account}",
                    style = COUITheme.textStyles.bodyXS,
                    color = colors.labelTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${proj.thumbnailCount} 张照片 · 已修 ${proj.editedCount} · 标星 ${proj.starCount}",
                    style = COUITheme.textStyles.bodyS,
                    color = colors.labelPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val localMs = detail?.localUpdatedMs?.takeIf { it > 0L } ?: proj.localUpdatedMs
                if (localMs > 0L) {
                    Text(
                        text = "本机修改：${formatLocalTimeMs(localMs)}",
                        style = COUITheme.textStyles.bodyXS,
                        color = colors.labelSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val remoteTs = detail?.remoteUpdatedUtc ?: proj.remoteUpdatedUtc
                if (!remoteTs.isNullOrBlank()) {
                    val remoteLocal = formatLocalTime(remoteTs)
                    val remoteRel = formatRelativeLocalTime(remoteTs)
                    val remoteOs = (detail?.remoteSourceOs ?: proj.remoteSourceOs)
                        ?.takeIf { it.isNotBlank() }
                        ?.let(::formatOsLabel)
                        ?: "对端"
                    val relSuffix = if (remoteRel.isNotBlank() && remoteRel != remoteLocal) " · $remoteRel" else ""
                    Text(
                        text = "同步仓最新：$remoteLocal$relSuffix（$remoteOs）",
                        style = COUITheme.textStyles.bodyXS,
                        color = colors.labelSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        if (!proj.lastError.isNullOrBlank()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.error.copy(alpha = 0.09f))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "最近失败原因",
                        style = COUITheme.textStyles.bodyXS,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.error,
                    )
                    TextButton(
                        text = "复制报错",
                        onClick = { onCopyText(proj.lastError, "失败原因") },
                        colors = ButtonDefaults.textButtonColorsBorderless(),
                        minHeight = 24.dp,
                        insideMargin = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
                Text(
                    text = proj.lastError,
                    style = COUITheme.textStyles.bodyXS,
                    color = colors.labelSecondary,
                )
            }
        }

        if (loading) {
            Text(
                text = "正在读取项目路径映射与历史快照…",
                style = COUITheme.textStyles.bodyXS,
                color = colors.labelTertiary,
            )
        } else if (detailError != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.error.copy(alpha = 0.09f))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "读取项目详情失败",
                        style = COUITheme.textStyles.bodyXS,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.error,
                    )
                    TextButton(
                        text = "重试",
                        onClick = onRetryDetail,
                        colors = ButtonDefaults.textButtonColorsBorderless(),
                        minHeight = 24.dp,
                        insideMargin = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
                Text(
                    text = detailError,
                    style = COUITheme.textStyles.bodyXS,
                    color = colors.labelSecondary,
                )
            }
        } else if (detail != null) {
            val winPath = detail.windowsRootPath
            val macPath = detail.macRootPath
            if (!winPath.isNullOrBlank() || !macPath.isNullOrBlank()) {
                val pathPairText = "${winPath ?: "未映射"}  ⇄  ${macPath ?: "未映射"}"
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(subtleSurfaceColor(darkAlpha = 0.065f, lightAlpha = 0.045f))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "原图路径映射",
                            style = COUITheme.textStyles.bodyXS,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.labelPrimary,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(
                                text = "复制路径",
                                onClick = {
                                    onCopyText(detail.localRootPath ?: pathPairText, "原图目录路径")
                                },
                                colors = ButtonDefaults.textButtonColorsBorderless(),
                                minHeight = 26.dp,
                                insideMargin = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            )
                            if (detail.localRootExists && !detail.localRootPath.isNullOrBlank()) {
                                TextButton(
                                    text = if (currentOs == "windows") "打开目录" else "在访达中显示",
                                    onClick = { onOpenPath(detail.localRootPath) },
                                    colors = ButtonDefaults.textButtonColorsBorderless(),
                                    minHeight = 26.dp,
                                    insideMargin = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                    Text(
                        text = pathPairText,
                        style = COUITheme.textStyles.bodyXS,
                        color = colors.labelSecondary,
                    )
                }
            }

            if (detail.missingOriginalsTotal > 0) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.error.copy(alpha = 0.10f))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "本机缺失原图清单（共 ${detail.missingOriginalsTotal} 项）",
                            style = COUITheme.textStyles.bodyXS,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.error,
                        )
                        TextButton(
                            text = "复制清单",
                            onClick = {
                                onCopyText(detail.missingOriginals.joinToString("\n"), "缺失原图清单")
                            },
                            colors = ButtonDefaults.textButtonColorsBorderless(),
                            minHeight = 24.dp,
                            insideMargin = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                    Text(
                        text = detail.missingOriginals.take(12).joinToString(" · ") +
                            if (detail.missingOriginalsTotal > 12) " 等…" else "",
                        style = COUITheme.textStyles.bodyXS,
                        color = colors.labelSecondary,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        detail.unmappedPrefixes.forEach { pref ->
                            TextButton(
                                text = "添加映射 $pref",
                                onClick = { onQuickAddMapping(pref) },
                                colors = ButtonDefaults.textButtonColorsPrimary(),
                                minHeight = 30.dp,
                                insideMargin = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            )
                        }
                        if (proj.hasRemote) {
                            TextButton(
                                text = "忽略缺失导入",
                                onClick = onPullAllowMissing,
                                enabled = !busy && !pixcakeRunning,
                                colors = ButtonDefaults.textButtonColors(),
                                minHeight = 30.dp,
                                insideMargin = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
            }

            if (detail.history.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "同步仓历史快照（共 ${detail.history.size} 个版本）",
                        style = COUITheme.textStyles.bodyXS,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.labelSecondary,
                    )
                    detail.history.forEach { rev ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(subtleSurfaceColor(darkAlpha = 0.065f, lightAlpha = 0.045f))
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val revLocalTime = formatLocalTime(rev.createdUtc)
                            val revRelTime = formatRelativeLocalTime(rev.createdUtc)
                            val revTimeLabel = if (revRelTime.isNotBlank() && revRelTime != revLocalTime) {
                                "$revLocalTime（$revRelTime）"
                            } else {
                                revLocalTime
                            }
                            val revOsLabel = rev.sourceOs.takeIf { it.isNotBlank() }?.let(::formatOsLabel) ?: "对端"
                            Column(modifier = Modifier.weight(1f).padding(end = 6.dp)) {
                                Text(
                                    text = "${rev.revId.take(12)} · $revOsLabel${if (rev.isCurrentHead) "（最新）" else ""}",
                                    style = COUITheme.textStyles.bodyXS,
                                    fontWeight = FontWeight.Medium,
                                    color = colors.labelPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "$revTimeLabel · ${rev.sourceDeviceName}",
                                    style = COUITheme.textStyles.bodyXS,
                                    color = colors.labelTertiary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (rev.snapshotAvailable && !rev.isCurrentHead) {
                                TextButton(
                                    text = "恢复",
                                    onClick = { onRestoreRevision(rev) },
                                    enabled = !busy && !pixcakeRunning,
                                    colors = ButtonDefaults.textButtonColorsBorderless(),
                                    minHeight = 28.dp,
                                    insideMargin = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                )
                            } else if (!rev.snapshotAvailable) {
                                Text(
                                    text = "已裁剪",
                                    style = COUITheme.textStyles.bodyXS,
                                    color = colors.labelTertiary,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    Spacer(Modifier.height(14.dp))
    DialogButtonBar(
        negative = DialogButtonBarAction("关闭", onClick = onClose),
        neutral = if (proj.hasLocal && proj.status != SyncStatusCode.MISSING_LOCAL_DB && !busy && !pixcakeRunning) {
            DialogButtonBarAction("强制推送", onClick = onRequestForcePush)
        } else {
            null
        },
        positive = if (proj.hasRemote && !busy && !pixcakeRunning) {
            DialogButtonBarAction("拉取最新", recommended = true, onClick = onPullLatest)
        } else {
            null
        },
    )
}

@Composable
private fun ProjectCard(
    proj: SyncedProjectView,
    pixcakeRunning: Boolean,
    busy: Boolean,
    compactMode: Boolean,
    selectionMode: Boolean,
    selected: Boolean,
    isScrolling: () -> Boolean,
    onToggleSelect: () -> Unit,
    onLongPressSelect: () -> Unit,
    onOpenDetail: () -> Unit,
    onToggleAutoSync: (Boolean) -> Unit,
    onPush: () -> Unit,
    onPull: () -> Unit,
    onPullAllowMissing: () -> Unit,
    onOpenConflict: () -> Unit,
    onQuickAddMapping: (String) -> Unit,
    onCopyError: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = COUITheme.colorScheme
    val (badgeText, badgeBg, badgeFg) = when (proj.status) {
        SyncStatusCode.SYNCED -> Triple("已同步", colors.success.copy(alpha = 0.14f), colors.success)
        SyncStatusCode.LOCAL_AHEAD -> Triple("本机较新", colors.primary.copy(alpha = 0.14f), colors.primary)
        SyncStatusCode.REMOTE_AHEAD -> Triple("对端较新", colors.orange.copy(alpha = 0.14f), colors.orange)
        SyncStatusCode.PENDING_APPLY -> Triple("待退出应用", colors.orange.copy(alpha = 0.14f), colors.orange)
        SyncStatusCode.LOCAL_ONLY -> Triple("仅本机", subtleSurfaceColor(darkAlpha = 0.10f, lightAlpha = 0.065f), colors.labelSecondary)
        SyncStatusCode.REMOTE_ONLY -> Triple("同步仓新项目", colors.primary.copy(alpha = 0.14f), colors.primary)
        SyncStatusCode.LOCAL_DELETED -> Triple("本机已删", subtleSurfaceColor(darkAlpha = 0.10f, lightAlpha = 0.065f), colors.orange)
        SyncStatusCode.CONFLICT -> Triple("双端冲突", colors.error.copy(alpha = 0.14f), colors.error)
        else -> Triple("库缺失", colors.error.copy(alpha = 0.14f), colors.error)
    }

    val isActionable = proj.status in ACTIONABLE_CARD_STATUSES || !proj.lastError.isNullOrBlank()
    val subtitleText = remember(proj.projectId, proj.thumbnailCount, proj.editedCount, proj.starCount) {
        "${proj.thumbnailCount} 张 · 已修 ${proj.editedCount} · 标星 ${proj.starCount} · ID ${proj.projectId}"
    }

    val cardBg = if (selectionMode && selected) {
        lerp(colors.cardBackground, colors.primary, 0.08f)
    } else {
        colors.cardBackground
    }

    Card(
        modifier = modifier,
        colors = CardDefaults.defaultColors(color = cardBg),
        onClick = {
            when {
                selectionMode -> onToggleSelect()
                proj.status == SyncStatusCode.CONFLICT -> onOpenConflict()
                else -> onOpenDetail()
            }
        },
        onLongPress = if (!selectionMode) onLongPressSelect else onToggleSelect,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = if (compactMode) 14.dp else 16.dp,
                    vertical = if (compactMode) 7.dp else 13.dp,
                ),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (selectionMode) {
                    Checkbox(
                        state = if (selected) ToggleableState.On else ToggleableState.Off,
                        onClick = null,
                    )
                    Spacer(Modifier.width(10.dp))
                }

                ProjectCoverThumb(
                    coverPath = proj.coverPath,
                    name = proj.name,
                    projectId = proj.projectId,
                    size = if (compactMode) 34.dp else 46.dp,
                    cacheVersion = "${proj.localUpdatedMs}_${proj.remoteUpdatedUtc.orEmpty()}",
                    isScrolling = isScrolling,
                )
                Spacer(Modifier.width(if (compactMode) 10.dp else 12.dp))

                Column(modifier = Modifier.weight(1f).padding(end = if (selectionMode) 0.dp else 10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = proj.name.ifBlank { "项目 ${proj.projectId}" },
                            style = if (compactMode) COUITheme.textStyles.bodyM else COUITheme.textStyles.bodyL,
                            fontWeight = FontWeight.Medium,
                            color = colors.labelPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Spacer(Modifier.width(8.dp))
                        TagView(
                            text = badgeText,
                            colors = TagViewDefaults.tagViewColors(
                                containerColor = badgeBg,
                                contentColor = badgeFg,
                            ),
                        )
                        if (!proj.lastError.isNullOrBlank()) {
                            Spacer(Modifier.width(6.dp))
                            TagView(
                                text = "失败",
                                colors = TagViewDefaults.tagViewColors(
                                    containerColor = colors.error.copy(alpha = 0.14f),
                                    contentColor = colors.error,
                                ),
                            )
                        }
                        if (selectionMode && proj.autoSync) {
                            Spacer(Modifier.width(6.dp))
                            TagView(
                                text = "自动",
                                colors = TagViewDefaults.tagViewColors(
                                    containerColor = colors.primary.copy(alpha = 0.12f),
                                    contentColor = colors.primary,
                                ),
                            )
                        }
                    }
                    Spacer(Modifier.height(if (compactMode) 2.dp else 3.dp))
                    Text(
                        text = subtitleText,
                        style = COUITheme.textStyles.bodyXS,
                        color = colors.labelSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (!selectionMode) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "自动",
                            style = COUITheme.textStyles.bodyXS,
                            color = colors.labelTertiary,
                        )
                        Spacer(Modifier.width(6.dp))
                        Switch(
                            checked = proj.autoSync,
                            onCheckedChange = onToggleAutoSync,
                            enabled = !busy,
                        )
                    }
                }
            }

            if (!proj.lastError.isNullOrBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "失败原因：${proj.lastError}（点击复制）",
                    style = COUITheme.textStyles.bodyXS,
                    color = colors.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clickable { onCopyError(proj.lastError) },
                )
            } else if (!compactMode && isActionable && proj.statusDetail.isNotBlank()) {
                Spacer(Modifier.height(5.dp))
                Text(
                    text = proj.statusDetail,
                    style = COUITheme.textStyles.bodyXS,
                    color = colors.labelTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            val showActions = !selectionMode && isActionable
            if (showActions) {
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (proj.status == SyncStatusCode.CONFLICT) {
                        TextButton(
                            text = "对比并解决",
                            onClick = onOpenConflict,
                            enabled = !busy,
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                            minHeight = 32.dp,
                            insideMargin = PaddingValues(horizontal = 14.dp, vertical = 5.dp),
                        )
                    } else {
                        val firstUnmapped = proj.unmappedPrefixes.firstOrNull()
                        if (firstUnmapped != null) {
                            TextButton(
                                text = "添加映射 $firstUnmapped",
                                onClick = { onQuickAddMapping(firstUnmapped) },
                                enabled = !busy,
                                colors = ButtonDefaults.textButtonColorsPrimary(),
                                minHeight = 32.dp,
                                insideMargin = PaddingValues(horizontal = 12.dp, vertical = 5.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                        }
                        val isMissingFileErr = !proj.lastError.isNullOrBlank() &&
                            (proj.lastError.contains("未在本机找到") || proj.lastError.contains("缺失"))
                        if (proj.hasRemote && isMissingFileErr) {
                            TextButton(
                                text = "缺失清单",
                                onClick = onOpenDetail,
                                enabled = !busy,
                                colors = ButtonDefaults.textButtonColors(),
                                minHeight = 32.dp,
                                insideMargin = PaddingValues(horizontal = 12.dp, vertical = 5.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            TextButton(
                                text = "忽略缺失导入",
                                onClick = onPullAllowMissing,
                                enabled = !busy && !pixcakeRunning,
                                colors = ButtonDefaults.textButtonColors(),
                                minHeight = 32.dp,
                                insideMargin = PaddingValues(horizontal = 12.dp, vertical = 5.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                        }
                        if (proj.hasLocal && proj.status == SyncStatusCode.LOCAL_AHEAD) {
                            TextButton(
                                text = "推送更新",
                                onClick = onPush,
                                enabled = !busy && !pixcakeRunning,
                                colors = ButtonDefaults.textButtonColorsPrimary(),
                                minHeight = 32.dp,
                                insideMargin = PaddingValues(horizontal = 14.dp, vertical = 5.dp),
                            )
                        }
                        if (proj.hasRemote && (
                                proj.status == SyncStatusCode.REMOTE_AHEAD ||
                                    proj.status == SyncStatusCode.REMOTE_ONLY ||
                                    proj.status == SyncStatusCode.LOCAL_DELETED ||
                                    !proj.lastError.isNullOrBlank()
                                )
                        ) {
                            if (proj.hasLocal && proj.status == SyncStatusCode.LOCAL_AHEAD) Spacer(Modifier.width(8.dp))
                            TextButton(
                                text = when {
                                    proj.status == SyncStatusCode.LOCAL_DELETED -> "从同步仓恢复"
                                    proj.hasLocal -> "拉取更新"
                                    else -> "导入本机"
                                },
                                onClick = onPull,
                                enabled = !busy && !pixcakeRunning,
                                colors = if (proj.status == SyncStatusCode.REMOTE_AHEAD || proj.status == SyncStatusCode.REMOTE_ONLY) {
                                    ButtonDefaults.textButtonColorsPrimary()
                                } else {
                                    ButtonDefaults.textButtonColors()
                                },
                                minHeight = 32.dp,
                                insideMargin = PaddingValues(horizontal = 14.dp, vertical = 5.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
