package ui

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import bridge.TauriBridge
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.EmptyState
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.NavigationRail
import io.github.suqi8.coui.kmp.basic.NavigationRailItem
import io.github.suqi8.coui.kmp.basic.SnackbarHostState
import io.github.suqi8.coui.kmp.basic.TagView
import io.github.suqi8.coui.kmp.basic.TagViewDefaults
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TextButton
import io.github.suqi8.coui.kmp.basic.TextField
import io.github.suqi8.coui.kmp.basic.TopTips
import io.github.suqi8.coui.kmp.blur.MaterialBlurDefaults
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Add
import io.github.suqi8.coui.kmp.icon.extended.Backup
import io.github.suqi8.coui.kmp.icon.extended.Delete
import io.github.suqi8.coui.kmp.icon.extended.Folder
import io.github.suqi8.coui.kmp.icon.extended.Pause
import io.github.suqi8.coui.kmp.icon.extended.Photos
import io.github.suqi8.coui.kmp.icon.extended.Play
import io.github.suqi8.coui.kmp.icon.extended.Recent
import io.github.suqi8.coui.kmp.icon.extended.Refresh
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.icon.extended.Undo
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.layout.DialogDefaults
import io.github.suqi8.coui.kmp.overlay.OverlayDialog
import io.github.suqi8.coui.kmp.preference.OverlayDropdownPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.preference.SwitchPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.theme.ColorSchemeMode
import io.github.suqi8.coui.kmp.theme.TextStyles
import io.github.suqi8.coui.kmp.theme.ThemeController
import io.github.suqi8.coui.kmp.theme.defaultTextStyles
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import model.BackupSummary
import model.DaemonStatusSnapshot
import model.HubConfig
import model.LocalConfig
import model.MappingCheckResult
import model.PathMappingRule
import model.SyncedProjectView

private enum class AppTab(val label: String) {
    Projects("项目"),
    Activity("动态"),
    Backups("回滚"),
    Settings("设置"),
}

private fun textStylesWithFont(fontFamily: FontFamily?): TextStyles {
    val base = defaultTextStyles()
    if (fontFamily == null) return base
    return TextStyles(
        displayL = base.displayL.copy(fontFamily = fontFamily),
        display = base.display.copy(fontFamily = fontFamily),
        displayM = base.displayM.copy(fontFamily = fontFamily),
        displayS = base.displayS.copy(fontFamily = fontFamily),
        displayXS = base.displayXS.copy(fontFamily = fontFamily),
        headlineL = base.headlineL.copy(fontFamily = fontFamily),
        headlineM = base.headlineM.copy(fontFamily = fontFamily),
        headlineS = base.headlineS.copy(fontFamily = fontFamily),
        headlineXS = base.headlineXS.copy(fontFamily = fontFamily),
        bodyXL = base.bodyXL.copy(fontFamily = fontFamily),
        bodyL = base.bodyL.copy(fontFamily = fontFamily),
        bodyM = base.bodyM.copy(fontFamily = fontFamily),
        bodyS = base.bodyS.copy(fontFamily = fontFamily),
        bodyXS = base.bodyXS.copy(fontFamily = fontFamily),
        buttonL = base.buttonL.copy(fontFamily = fontFamily),
        buttonM = base.buttonM.copy(fontFamily = fontFamily),
        buttonS = base.buttonS.copy(fontFamily = fontFamily),
        description = base.description.copy(fontFamily = fontFamily),
        caption = base.caption.copy(fontFamily = fontFamily),
        tag = base.tag.copy(fontFamily = fontFamily),
    )
}

@Composable
fun PixCakeSyncApp(fontFamily: FontFamily? = null) {
    var status by remember { mutableStateOf(DaemonStatusSnapshot()) }
    var localCfg by remember { mutableStateOf(LocalConfig()) }
    var hubCfg by remember { mutableStateOf(HubConfig()) }
    var mappingChecks by remember { mutableStateOf<Map<String, MappingCheckResult>>(emptyMap()) }
    var currentTab by remember { mutableStateOf(AppTab.Projects) }
    var busy by remember { mutableStateOf(false) }
    var errorBanner by remember { mutableStateOf<String?>(null) }

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    suspend fun refreshAll() {
        TauriBridge.getStatus()
            .onSuccess {
                status = it
                errorBanner = null
            }
            .onFailure { errorBanner = it.message }
        TauriBridge.getConfigs()
            .onSuccess {
                localCfg = it.local
                hubCfg = it.hub
            }
        TauriBridge.checkMappings()
            .onSuccess { list -> mappingChecks = list.associateBy { it.id } }
    }

    LaunchedEffect(Unit) {
        refreshAll()
        while (true) {
            delay(4000)
            TauriBridge.getStatus().onSuccess { status = it }
        }
    }

    val colorMode = when (localCfg.themeMode) {
        "light" -> ColorSchemeMode.MonetLight
        "dark" -> ColorSchemeMode.MonetDark
        else -> ColorSchemeMode.MonetSystem
    }
    val controller = remember(colorMode) {
        ThemeController(colorMode, keyColor = Color(0xFF3482FF))
    }
    val textStyles = remember(fontFamily) { textStylesWithFont(fontFamily) }

    COUITheme(controller = controller, textStyles = textStyles) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .background(COUITheme.colorScheme.backgroundWithCard),
        ) {
            NavigationRail(
                header = {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(top = 18.dp, bottom = 12.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(COUITheme.colorScheme.primary),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "PC",
                                style = COUITheme.textStyles.bodyS,
                                fontWeight = FontWeight.Bold,
                                color = COUITheme.colorScheme.labelOnColor,
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = if (status.portableMode) "便携版" else "标准版",
                            style = COUITheme.textStyles.bodyXS,
                            color = COUITheme.colorScheme.labelTertiary,
                        )
                    }
                },
            ) {
                NavigationRailItem(
                    selected = currentTab == AppTab.Projects,
                    onClick = { currentTab = AppTab.Projects },
                    icon = COUIIcons.Photos,
                    label = AppTab.Projects.label,
                    badge = status.conflictCount.takeIf { it > 0 },
                )
                NavigationRailItem(
                    selected = currentTab == AppTab.Activity,
                    onClick = { currentTab = AppTab.Activity },
                    icon = COUIIcons.Recent,
                    label = AppTab.Activity.label,
                    badge = status.pendingQueue.size.takeIf { it > 0 },
                )
                NavigationRailItem(
                    selected = currentTab == AppTab.Backups,
                    onClick = { currentTab = AppTab.Backups },
                    icon = COUIIcons.Backup,
                    label = AppTab.Backups.label,
                )
                NavigationRailItem(
                    selected = currentTab == AppTab.Settings,
                    onClick = { currentTab = AppTab.Settings },
                    icon = COUIIcons.Settings,
                    label = AppTab.Settings.label,
                )
            }

            Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                when (currentTab) {
                    AppTab.Projects -> ProjectsPage(
                        status = status,
                        busy = busy,
                        errorBanner = errorBanner,
                        snackbarHostState = snackbarHostState,
                        onSyncNow = {
                            scope.launch {
                                busy = true
                                TauriBridge.triggerSyncNow()
                                    .onSuccess {
                                        status = it
                                        snackbarHostState.showSnackbar("同步检查已完成")
                                    }
                                    .onFailure { snackbarHostState.showSnackbar("同步失败：${it.message}") }
                                busy = false
                            }
                        },
                        onTogglePause = {
                            scope.launch {
                                TauriBridge.setAutoSyncPaused(!status.autoSyncPaused)
                                    .onSuccess {
                                        status = it
                                        localCfg = localCfg.copy(autoSyncPaused = it.autoSyncPaused)
                                        snackbarHostState.showSnackbar(
                                            if (it.autoSyncPaused) "已暂停后台自动同步" else "已恢复后台自动同步",
                                        )
                                    }
                            }
                        },
                        onToggleAutoSync = { pid, enabled ->
                            scope.launch {
                                TauriBridge.setProjectAutoSync(pid, enabled)
                                    .onSuccess { status = it }
                                    .onFailure { snackbarHostState.showSnackbar("保存失败：${it.message}") }
                            }
                        },
                        onPush = { proj ->
                            scope.launch {
                                busy = true
                                TauriBridge.pushProject(proj.account, proj.projectId, false)
                                    .onSuccess { msg ->
                                        snackbarHostState.showSnackbar(msg)
                                        refreshAll()
                                    }
                                    .onFailure { snackbarHostState.showSnackbar("推送失败：${it.message}") }
                                busy = false
                            }
                        },
                        onPull = { proj ->
                            scope.launch {
                                busy = true
                                TauriBridge.pullProject(proj.account, proj.projectId, false)
                                    .onSuccess { msg ->
                                        snackbarHostState.showSnackbar(msg)
                                        refreshAll()
                                    }
                                    .onFailure { snackbarHostState.showSnackbar("拉取失败：${it.message}") }
                                busy = false
                            }
                        },
                        onResolveConflict = { proj, resolution ->
                            scope.launch {
                                busy = true
                                TauriBridge.resolveConflict(proj.account, proj.projectId, resolution)
                                    .onSuccess { msg ->
                                        snackbarHostState.showSnackbar(msg)
                                        refreshAll()
                                    }
                                    .onFailure { snackbarHostState.showSnackbar("处理冲突失败：${it.message}") }
                                busy = false
                            }
                        },
                    )

                    AppTab.Activity -> ActivityPage(
                        status = status,
                        snackbarHostState = snackbarHostState,
                        onSyncNow = {
                            scope.launch {
                                busy = true
                                TauriBridge.triggerSyncNow().onSuccess { status = it }
                                busy = false
                            }
                        },
                    )

                    AppTab.Backups -> BackupsPage(
                        backups = status.backups,
                        pixcakeRunning = status.pixcakeRunning,
                        snackbarHostState = snackbarHostState,
                        onRollback = { item ->
                            scope.launch {
                                busy = true
                                TauriBridge.rollbackBackup(item.journalDir)
                                    .onSuccess { msg ->
                                        snackbarHostState.showSnackbar(msg)
                                        refreshAll()
                                    }
                                    .onFailure { snackbarHostState.showSnackbar("回滚失败：${it.message}") }
                                busy = false
                            }
                        },
                    )

                    AppTab.Settings -> SettingsPage(
                        status = status,
                        localCfg = localCfg,
                        hubCfg = hubCfg,
                        mappingChecks = mappingChecks,
                        snackbarHostState = snackbarHostState,
                        onSave = { newLocal, newHub ->
                            scope.launch {
                                TauriBridge.saveConfigs(newLocal, newHub)
                                    .onSuccess { saved ->
                                        localCfg = saved.local
                                        hubCfg = saved.hub
                                        refreshAll()
                                        snackbarHostState.showSnackbar("配置已保存并同步到 Sync Hub")
                                    }
                                    .onFailure { snackbarHostState.showSnackbar("保存失败：${it.message}") }
                            }
                        },
                        onAutoDetectMappings = {
                            scope.launch {
                                TauriBridge.autoDetectDefaultMappings()
                                    .onSuccess { saved ->
                                        localCfg = saved.local
                                        hubCfg = saved.hub
                                        refreshAll()
                                        snackbarHostState.showSnackbar("已自动探测本机路径与卷映射")
                                    }
                                    .onFailure { snackbarHostState.showSnackbar("自动探测失败：${it.message}") }
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ProjectsPage(
    status: DaemonStatusSnapshot,
    busy: Boolean,
    errorBanner: String?,
    snackbarHostState: SnackbarHostState,
    onSyncNow: () -> Unit,
    onTogglePause: () -> Unit,
    onToggleAutoSync: (Long, Boolean) -> Unit,
    onPush: (SyncedProjectView) -> Unit,
    onPull: (SyncedProjectView) -> Unit,
    onResolveConflict: (SyncedProjectView, String) -> Unit,
) {
    var conflictTarget by remember { mutableStateOf<SyncedProjectView?>(null) }
    val colors = COUITheme.colorScheme

    CouiPage(
        title = "PixCake Sync",
        subtitle = if (status.pixcakeRunning) {
            "像素蛋糕运行中 · 写库操作自动排队"
        } else if (status.autoSyncPaused) {
            "后台同步已暂停"
        } else {
            "后台守护就绪 · ${status.currentOs}"
        },
        wide = isWideWindow(),
        snackbarHostState = snackbarHostState,
        actions = {
            IconButton(onClick = onTogglePause) {
                Icon(
                    imageVector = if (status.autoSyncPaused) COUIIcons.Play else COUIIcons.Pause,
                    contentDescription = null,
                    tint = colors.labelPrimary,
                )
            }
            IconButton(onClick = onSyncNow, enabled = !busy) {
                Icon(
                    imageVector = COUIIcons.Refresh,
                    contentDescription = null,
                    tint = colors.primary,
                )
            }
        },
        overlays = {
            val target = conflictTarget
            val blur = panelBlur(MaterialBlurDefaults::dialog)
            OverlayDialog(
                show = target != null,
                title = "检测到双端修改冲突",
                summary = target?.let {
                    "项目「${it.name}」(${it.projectId}) 在本机与同步仓（${it.remoteSourceOs ?: "对端"}）均有修改。覆盖前会自动生成可回滚备份，请选择保留哪一端："
                } ?: "",
                backgroundModifier = blur?.backgroundModifier ?: Modifier,
                backgroundColor = blur?.backgroundColor ?: DialogDefaults.backgroundColor(),
                materialStroke = blur != null,
                onDismissRequest = { conflictTarget = null },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction("取消", onClick = { conflictTarget = null }),
                    positive = DialogButtonBarAction(
                        text = "保留本机并推送",
                        recommended = true,
                        onClick = {
                            target?.let { onResolveConflict(it, "keep_local") }
                            conflictTarget = null
                        },
                    ),
                    neutral = DialogButtonBarAction(
                        text = "采用对端（备份本机）",
                        onClick = {
                            target?.let { onResolveConflict(it, "use_remote") }
                            conflictTarget = null
                        },
                    ),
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
                    text = "检测到像素蛋糕正在运行：为保护 SQLite 数据库安全，所有入库更新将自动暂存并在像素蛋糕退出后执行。",
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }
        }

        item(key = "overview_card") {
            PreferenceCategory(title = "同步概览")
            Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatColumn("项目总数", status.projects.size.toString(), colors.labelPrimary)
                    StatColumn(
                        "已开启自动同步",
                        status.projects.count { it.autoSync }.toString(),
                        colors.primary,
                    )
                    StatColumn(
                        "待退出应用",
                        status.pendingQueue.size.toString(),
                        if (status.pendingQueue.isNotEmpty()) colors.orange else colors.labelSecondary,
                    )
                    StatColumn(
                        "冲突待决",
                        status.conflictCount.toString(),
                        if (status.conflictCount > 0) colors.error else colors.success,
                    )
                }
            }
        }

        item(key = "projects_header") {
            PreferenceCategory(title = "本地与同步仓项目")
        }

        if (status.projects.isEmpty()) {
            item(key = "empty_projects") {
                Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    EmptyState(
                        title = "暂无可同步的本地项目",
                        subtitle = "请检查「设置」中的像素蛋糕数据目录与 Sync Hub 同步仓路径",
                        actionText = "立即刷新",
                        onActionClick = onSyncNow,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                    )
                }
            }
        } else {
            items(count = status.projects.size, key = { "${status.projects[it].account}_${status.projects[it].projectId}" }) { idx ->
                val proj = status.projects[idx]
                ProjectCard(
                    proj = proj,
                    pixcakeRunning = status.pixcakeRunning,
                    busy = busy,
                    onToggleAutoSync = { onToggleAutoSync(proj.projectId, it) },
                    onPush = { onPush(proj) },
                    onPull = { onPull(proj) },
                    onOpenConflict = { conflictTarget = proj },
                )
            }
        }
    }
}

@Composable
private fun StatColumn(label: String, value: String, valueColor: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = value,
            style = COUITheme.textStyles.headlineXS,
            fontWeight = FontWeight.SemiBold,
            color = valueColor,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = label,
            style = COUITheme.textStyles.bodyS,
            color = COUITheme.colorScheme.labelSecondary,
        )
    }
}

@Composable
private fun ProjectCard(
    proj: SyncedProjectView,
    pixcakeRunning: Boolean,
    busy: Boolean,
    onToggleAutoSync: (Boolean) -> Unit,
    onPush: () -> Unit,
    onPull: () -> Unit,
    onOpenConflict: () -> Unit,
) {
    val colors = COUITheme.colorScheme
    val (badgeText, badgeBg, badgeFg) = when (proj.status) {
        "synced" -> Triple("已同步", colors.success.copy(alpha = 0.14f), colors.success)
        "local_ahead" -> Triple("本机较新", colors.primary.copy(alpha = 0.14f), colors.primary)
        "remote_ahead" -> Triple("对端较新", colors.orange.copy(alpha = 0.14f), colors.orange)
        "pending_apply" -> Triple("待退出应用", colors.orange.copy(alpha = 0.14f), colors.orange)
        "local_only" -> Triple("仅本机", colors.containerSolid, colors.labelSecondary)
        "remote_only" -> Triple("仅同步仓", colors.primary.copy(alpha = 0.14f), colors.primary)
        "conflict" -> Triple("双端冲突", colors.error.copy(alpha = 0.14f), colors.error)
        else -> Triple("库缺失", colors.error.copy(alpha = 0.14f), colors.error)
    }

    Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = proj.name.ifBlank { "项目 ${proj.projectId}" },
                            style = COUITheme.textStyles.bodyL,
                            fontWeight = FontWeight.Medium,
                            color = colors.labelPrimary,
                        )
                        Spacer(Modifier.width(8.dp))
                        TagView(
                            text = badgeText,
                            colors = TagViewDefaults.tagViewColors(
                                containerColor = badgeBg,
                                contentColor = badgeFg,
                            ),
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "ID ${proj.projectId} · ${proj.thumbnailCount} 张照片 · 已修 ${proj.editedCount} · 标星 ${proj.starCount}",
                        style = COUITheme.textStyles.bodyS,
                        color = colors.labelSecondary,
                    )
                    if (proj.statusDetail.isNotBlank()) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = proj.statusDetail,
                            style = COUITheme.textStyles.bodyXS,
                            color = colors.labelTertiary,
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    text = if (proj.autoSync) "自动同步：开" else "自动同步：关",
                    onClick = { onToggleAutoSync(!proj.autoSync) },
                    colors = if (proj.autoSync) {
                        ButtonDefaults.textButtonColorsPrimary()
                    } else {
                        ButtonDefaults.textButtonColors()
                    },
                    minHeight = 34.dp,
                    insideMargin = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (proj.status == "conflict") {
                        TextButton(
                            text = "处理冲突",
                            onClick = onOpenConflict,
                            enabled = !busy,
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                            minHeight = 34.dp,
                            insideMargin = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        )
                    } else {
                        if (proj.hasLocal && proj.status != "missing_local_db") {
                            TextButton(
                                text = "推送",
                                onClick = onPush,
                                enabled = !busy && !pixcakeRunning,
                                colors = ButtonDefaults.textButtonColors(),
                                minHeight = 34.dp,
                                insideMargin = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            )
                        }
                        if (proj.hasRemote) {
                            TextButton(
                                text = "拉取导入",
                                onClick = onPull,
                                enabled = !busy && !pixcakeRunning,
                                colors = if (proj.status == "remote_ahead" || proj.status == "remote_only") {
                                    ButtonDefaults.textButtonColorsPrimary()
                                } else {
                                    ButtonDefaults.textButtonColors()
                                },
                                minHeight = 34.dp,
                                insideMargin = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ActivityPage(
    status: DaemonStatusSnapshot,
    snackbarHostState: SnackbarHostState,
    onSyncNow: () -> Unit,
) {
    val colors = COUITheme.colorScheme
    CouiPage(
        title = "动态与队列",
        subtitle = "实时守护状态与同步日志",
        wide = isWideWindow(),
        snackbarHostState = snackbarHostState,
        actions = {
            IconButton(onClick = onSyncNow) {
                Icon(COUIIcons.Refresh, contentDescription = null, tint = colors.primary)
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
            PreferenceCategory(title = "近期同步日志")
            Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                if (status.recentLogs.isEmpty()) {
                    BasicComponent(title = "暂无日志")
                } else {
                    CardListGroup {
                        status.recentLogs.take(30).forEach { log ->
                            item {
                                BasicComponent(
                                    title = log.message,
                                    summary = "${log.timestampUtc.take(19).replace('T', ' ')} · ${log.level.uppercase()}",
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
private fun BackupsPage(
    backups: List<BackupSummary>,
    pixcakeRunning: Boolean,
    snackbarHostState: SnackbarHostState,
    onRollback: (BackupSummary) -> Unit,
) {
    var rollbackTarget by remember { mutableStateOf<BackupSummary?>(null) }
    val colors = COUITheme.colorScheme

    CouiPage(
        title = "备份与回滚",
        subtitle = "每次导入或更新前自动保留一致性 SQLite 备份",
        wide = isWideWindow(),
        snackbarHostState = snackbarHostState,
        overlays = {
            val target = rollbackTarget
            val blur = panelBlur(MaterialBlurDefaults::dialog)
            OverlayDialog(
                show = target != null,
                title = "确认回滚此操作？",
                summary = target?.let {
                    if (it.state.mode == "update") {
                        "将恢复项目「${it.state.projectName}」(${it.state.projectId}) 在本次更新前的数据库与工作区版本，不影响其他项目。"
                    } else {
                        "将安全撤销导入项目「${it.state.projectName}」(${it.state.projectId})，删除由该次导入创建的目录和索引行，不影响其他项目。"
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
        if (backups.isEmpty()) {
            item(key = "empty_backups") {
                Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    EmptyState(
                        title = "暂无导入或更新备份记录",
                        subtitle = "执行任意一次同步导入后，一致性备份会自动出现在这里",
                        modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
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
                                    summary = "${st.createdUtc.take(19).replace('T', ' ')} · 类型：${if (st.mode == "update") "更新覆盖" else "新建导入"} · 状态：${st.status}",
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

@Composable
private fun SettingsPage(
    status: DaemonStatusSnapshot,
    localCfg: LocalConfig,
    hubCfg: HubConfig,
    mappingChecks: Map<String, MappingCheckResult>,
    snackbarHostState: SnackbarHostState,
    onSave: (LocalConfig, HubConfig) -> Unit,
    onAutoDetectMappings: () -> Unit,
) {
    var editingPathKind by remember { mutableStateOf<String?>(null) }
    var editingPathText by remember { mutableStateOf("") }
    var showAddMapping by remember { mutableStateOf(false) }
    var newMapLabel by remember { mutableStateOf("") }
    var newMapWin by remember { mutableStateOf("") }
    var newMapMac by remember { mutableStateOf("") }

    val colors = COUITheme.colorScheme
    val syncPolicyItems = listOf("退出像素蛋糕 + 定时轮询", "仅像素蛋糕退出时", "仅手动同步")
    val syncPolicyValues = listOf("poll_and_exit", "auto_on_exit", "manual_only")
    val selectedPolicyIdx = syncPolicyValues.indexOf(localCfg.syncPolicy).coerceAtLeast(0)

    val selectionModeItems = listOf("仅同步已勾选的项目", "同步全部本地项目")
    val selectionModeValues = listOf("selected_only", "all_local")
    val selectedModeIdx = selectionModeValues.indexOf(hubCfg.selectionMode).coerceAtLeast(0)

    val themeItems = listOf("跟随系统", "浅色", "深色")
    val themeValues = listOf("system", "light", "dark")
    val selectedThemeIdx = themeValues.indexOf(localCfg.themeMode).coerceAtLeast(0)

    CouiPage(
        title = "双系统同步设置",
        subtitle = "同步仓与映射规则自动双端共享",
        wide = isWideWindow(),
        snackbarHostState = snackbarHostState,
        overlays = {
            val blur = panelBlur(MaterialBlurDefaults::dialog)
            // Edit path dialog
            OverlayDialog(
                show = editingPathKind != null,
                title = when (editingPathKind) {
                    "hub" -> "设置 Sync Hub 同步仓目录"
                    "data" -> "设置像素蛋糕数据目录"
                    "workspace" -> "设置像素蛋糕自定义工作区（留空自动）"
                    else -> "编辑路径"
                },
                backgroundModifier = blur?.backgroundModifier ?: Modifier,
                backgroundColor = blur?.backgroundColor ?: DialogDefaults.backgroundColor(),
                materialStroke = blur != null,
                onDismissRequest = { editingPathKind = null },
            ) {
                TextField(
                    value = editingPathText,
                    onValueChange = { editingPathText = it },
                    modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
                )
                DialogButtonBar(
                    negative = DialogButtonBarAction("取消", onClick = { editingPathKind = null }),
                    positive = DialogButtonBarAction(
                        text = "保存",
                        recommended = true,
                        onClick = {
                            val trimmed = editingPathText.trim()
                            val updatedLocal = when (editingPathKind) {
                                "hub" -> localCfg.copy(syncHubDir = trimmed)
                                "data" -> localCfg.copy(pixcakeDataDir = trimmed)
                                "workspace" -> localCfg.copy(pixcakeWorkspaceDir = trimmed.ifBlank { null })
                                else -> localCfg
                            }
                            onSave(updatedLocal, hubCfg)
                            editingPathKind = null
                        },
                    ),
                )
            }

            // Add mapping rule dialog
            OverlayDialog(
                show = showAddMapping,
                title = "新增双向路径映射",
                summary = "例如：Windows 前缀 V:/ 对应 macOS 前缀 /Volumes/3T-1",
                backgroundModifier = blur?.backgroundModifier ?: Modifier,
                backgroundColor = blur?.backgroundColor ?: DialogDefaults.backgroundColor(),
                materialStroke = blur != null,
                onDismissRequest = { showAddMapping = false },
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(bottom = 16.dp)) {
                    TextField(
                        value = newMapLabel,
                        onValueChange = { newMapLabel = it },
                        label = "名称（如：原图盘 3T）",
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TextField(
                        value = newMapWin,
                        onValueChange = { newMapWin = it },
                        label = "Windows 路径前缀（如 V:/）",
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TextField(
                        value = newMapMac,
                        onValueChange = { newMapMac = it },
                        label = "macOS 路径前缀（如 /Volumes/3T-1）",
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                DialogButtonBar(
                    negative = DialogButtonBarAction("取消", onClick = { showAddMapping = false }),
                    positive = DialogButtonBarAction(
                        text = "添加并保存",
                        recommended = true,
                        onClick = {
                            if (newMapWin.isNotBlank() && newMapMac.isNotBlank()) {
                                val rule = PathMappingRule(
                                    id = "map-${hubCfg.mappings.size + 1}-${newMapWin.hashCode()}",
                                    label = newMapLabel.ifBlank { "${newMapWin.trim()} ↔ ${newMapMac.trim()}" },
                                    windowsPrefix = newMapWin.trim(),
                                    macPrefix = newMapMac.trim(),
                                )
                                onSave(localCfg, hubCfg.copy(mappings = hubCfg.mappings + rule))
                                newMapLabel = ""
                                newMapWin = ""
                                newMapMac = ""
                                showAddMapping = false
                            }
                        },
                    ),
                )
            }
        },
    ) {
        item(key = "dirs_cat") {
            PreferenceCategory(title = "核心目录")
            Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item {
                        BasicComponent(
                            title = "Sync Hub 同步仓目录",
                            summary = localCfg.syncHubDir.ifBlank { "未设置" },
                            startAction = {
                                Icon(COUIIcons.Folder, null, Modifier.size(24.dp), tint = colors.primary)
                            },
                            onClick = {
                                editingPathText = localCfg.syncHubDir
                                editingPathKind = "hub"
                            },
                        )
                    }
                    item {
                        BasicComponent(
                            title = "像素蛋糕数据目录（PixCake-qt_pro）",
                            summary = localCfg.pixcakeDataDir,
                            onClick = {
                                editingPathText = localCfg.pixcakeDataDir
                                editingPathKind = "data"
                            },
                        )
                    }
                    item {
                        BasicComponent(
                            title = "像素蛋糕自定义工作区（可选）",
                            summary = localCfg.pixcakeWorkspaceDir ?: "自动探测（默认同数据目录）",
                            onClick = {
                                editingPathText = localCfg.pixcakeWorkspaceDir.orEmpty()
                                editingPathKind = "workspace"
                            },
                        )
                    }
                }
            }
        }

        item(key = "mappings_cat") {
            PreferenceCategory(title = "双系统路径映射（Win ↔ Mac，同步仓共享）")
            Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    hubCfg.mappings.forEach { rule ->
                        val check = mappingChecks[rule.id]
                        item {
                            BasicComponent(
                                title = rule.label,
                                summary = "${rule.windowsPrefix}  ↔  ${rule.macPrefix}",
                                endActions = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (check != null) {
                                            Text(
                                                text = if (check.reachable) "可达" else "未挂载",
                                                style = COUITheme.textStyles.bodyS,
                                                color = if (check.reachable) colors.success else colors.orange,
                                            )
                                            Spacer(Modifier.width(8.dp))
                                        }
                                        IconButton(
                                            onClick = {
                                                val next = hubCfg.mappings.filterNot { it.id == rule.id }
                                                onSave(localCfg, hubCfg.copy(mappings = next))
                                            },
                                        ) {
                                            Icon(COUIIcons.Delete, null, tint = colors.error)
                                        }
                                    }
                                },
                            )
                        }
                    }
                    item {
                        BasicComponent(
                            title = "添加映射规则",
                            summary = "配置 Windows 盘符与 macOS 挂载卷的对应关系",
                            startAction = {
                                Icon(COUIIcons.Add, null, Modifier.size(24.dp), tint = colors.primary)
                            },
                            onClick = { showAddMapping = true },
                        )
                    }
                    item {
                        BasicComponent(
                            title = "自动探测本机盘符与常用共享卷",
                            summary = "自动识别已挂载的共享磁盘与照片盘并写入映射",
                            onClick = onAutoDetectMappings,
                        )
                    }
                }
            }
        }

        item(key = "policy_cat") {
            PreferenceCategory(title = "同步策略")
            Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item {
                        OverlayDropdownPreference(
                            title = "后台触发方式",
                            items = syncPolicyItems,
                            selectedIndex = selectedPolicyIdx,
                            onSelectedIndexChange = { idx ->
                                onSave(localCfg.copy(syncPolicy = syncPolicyValues[idx]), hubCfg)
                            },
                        )
                    }
                    item {
                        OverlayDropdownPreference(
                            title = "默认同步范围（双端共享）",
                            items = selectionModeItems,
                            selectedIndex = selectedModeIdx,
                            onSelectedIndexChange = { idx ->
                                onSave(localCfg, hubCfg.copy(selectionMode = selectionModeValues[idx]))
                            },
                        )
                    }
                    item {
                        SwitchPreference(
                            title = "打包原图到快照",
                            summary = "双系统共用同一块原图盘时请保持关闭，仅同步数据库与编辑记录",
                            checked = hubCfg.includeOriginals,
                            onCheckedChange = { checked ->
                                onSave(localCfg, hubCfg.copy(includeOriginals = checked))
                            },
                        )
                    }
                }
            }
        }

        item(key = "app_cat") {
            PreferenceCategory(title = "客户端与外观")
            Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item {
                        OverlayDropdownPreference(
                            title = "界面主题（COUI 17）",
                            items = themeItems,
                            selectedIndex = selectedThemeIdx,
                            onSelectedIndexChange = { idx ->
                                onSave(localCfg.copy(themeMode = themeValues[idx]), hubCfg)
                            },
                        )
                    }
                    item {
                        SwitchPreference(
                            title = "系统通知提醒",
                            summary = "同步完成、冲突拦截或待退出入库时推送系统通知",
                            checked = localCfg.notificationsEnabled,
                            onCheckedChange = { checked ->
                                onSave(localCfg.copy(notificationsEnabled = checked), hubCfg)
                            },
                        )
                    }
                    item {
                        BasicComponent(
                            title = "当前运行模式",
                            summary = if (status.portableMode) {
                                "便携模式：配置和回滚记录均保存在 ${status.appDir}，可直接拷走随身使用"
                            } else {
                                "标准模式：如需便携版，在程序同级目录新建 portable 文件夹或 portable.flag 即可自动切换"
                            },
                            endActions = {
                                Text(
                                    text = if (status.portableMode) "便携" else "标准",
                                    style = COUITheme.textStyles.bodyM,
                                    color = colors.primary,
                                )
                            },
                        )
                    }
                }
            }
        }
    }
}
