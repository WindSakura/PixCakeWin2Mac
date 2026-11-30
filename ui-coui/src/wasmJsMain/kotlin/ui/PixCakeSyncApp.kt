package ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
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
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import bridge.TauriBridge
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardDefaults
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.Checkbox
import io.github.suqi8.coui.kmp.basic.EmptyState
import io.github.suqi8.coui.kmp.basic.FloatingEditToolbar
import io.github.suqi8.coui.kmp.basic.FloatingEditToolbarItem
import io.github.suqi8.coui.kmp.basic.FloatingNavigationBar
import io.github.suqi8.coui.kmp.basic.FloatingNavigationBarItem
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.Scaffold
import io.github.suqi8.coui.kmp.basic.SnackbarHost
import io.github.suqi8.coui.kmp.basic.SnackbarHostState
import io.github.suqi8.coui.kmp.basic.Switch
import io.github.suqi8.coui.kmp.basic.TagView
import io.github.suqi8.coui.kmp.basic.TagViewDefaults
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TextButton
import io.github.suqi8.coui.kmp.basic.TextField
import io.github.suqi8.coui.kmp.basic.TopTips
import io.github.suqi8.coui.kmp.blur.MaterialBlurDefaults
import io.github.suqi8.coui.kmp.blur.layerBackdrop
import io.github.suqi8.coui.kmp.effect.LocalMaterialBackdrop
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Add
import io.github.suqi8.coui.kmp.icon.extended.Backup
import io.github.suqi8.coui.kmp.icon.extended.Close
import io.github.suqi8.coui.kmp.icon.extended.Delete
import io.github.suqi8.coui.kmp.icon.extended.Download
import io.github.suqi8.coui.kmp.icon.extended.Folder
import io.github.suqi8.coui.kmp.icon.extended.Ok
import io.github.suqi8.coui.kmp.icon.extended.Pause
import io.github.suqi8.coui.kmp.icon.extended.Photos
import io.github.suqi8.coui.kmp.icon.extended.Play
import io.github.suqi8.coui.kmp.icon.extended.Recent
import io.github.suqi8.coui.kmp.icon.extended.Refresh
import io.github.suqi8.coui.kmp.icon.extended.SelectAll
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.icon.extended.Undo
import io.github.suqi8.coui.kmp.icon.extended.UploadCloud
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

private enum class AppTab(val label: String, val icon: ImageVector) {
    Projects("项目", COUIIcons.Photos),
    Activity("动态", COUIIcons.Recent),
    Backups("回滚", COUIIcons.Backup),
    Settings("设置", COUIIcons.Settings),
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

private fun projectSelectionKey(proj: SyncedProjectView): String = "${proj.account}:${proj.projectId}"

@Composable
fun PixCakeSyncApp(fontFamily: FontFamily? = null) {
    var status by remember { mutableStateOf(DaemonStatusSnapshot()) }
    var localCfg by remember { mutableStateOf(LocalConfig()) }
    var hubCfg by remember { mutableStateOf(HubConfig()) }
    var mappingChecks by remember { mutableStateOf<Map<String, MappingCheckResult>>(emptyMap()) }
    var busy by remember { mutableStateOf(false) }
    var errorBanner by remember { mutableStateOf<String?>(null) }
    var selectionMode by remember { mutableStateOf(false) }
    var selectedKeys by remember { mutableStateOf<Set<String>>(emptySet()) }

    val pagerState = rememberPagerState(pageCount = { AppTab.entries.size })
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    fun exitSelectionMode() {
        selectionMode = false
        selectedKeys = emptySet()
    }

    LaunchedEffect(pagerState.currentPage) {
        if (pagerState.currentPage != AppTab.Projects.ordinal && selectionMode) {
            exitSelectionMode()
        }
    }

    LaunchedEffect(status.projects) {
        if (selectedKeys.isNotEmpty()) {
            val valid = status.projects.mapTo(HashSet()) { projectSelectionKey(it) }
            val pruned = selectedKeys.intersect(valid)
            if (pruned.size != selectedKeys.size) {
                selectedKeys = pruned
            }
        }
        if (status.projects.isEmpty() && selectionMode) {
            exitSelectionMode()
        }
    }

    val selectedProjects = remember(status.projects, selectedKeys) {
        status.projects.filter { projectSelectionKey(it) in selectedKeys }
    }
    val pushableSelected = remember(selectedProjects) {
        selectedProjects.filter { it.hasLocal && it.status != "missing_local_db" && it.status != "conflict" }
    }
    val pullableSelected = remember(selectedProjects) {
        selectedProjects.filter { it.hasRemote && it.status != "conflict" }
    }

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

    fun triggerSync() {
        if (busy) return
        scope.launch {
            busy = true
            TauriBridge.triggerSyncNow()
                .onSuccess {
                    status = it
                    snackbarHostState.showSnackbar("同步扫描已完成")
                }
                .onFailure { snackbarHostState.showSnackbar("同步失败：${it.message}") }
            busy = false
        }
    }

    LaunchedEffect(Unit) {
        refreshAll()
        while (true) {
            delay(6000)
            if (!busy) {
                TauriBridge.getStatus().onSuccess { status = it }
            }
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
        // Record the pager into a page backdrop so the COUI 17 floating capsule bottom bar blurs it.
        val shellBackdrop = rememberPageBackdrop()
        val barMaterialBackdrop = rememberMaterialBackdropProvider(shellBackdrop)

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            snackbarHost = { SnackbarHost(state = snackbarHostState) },
            bottomBar = {
                CompositionLocalProvider(LocalMaterialBackdrop provides barMaterialBackdrop) {
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.BottomCenter,
                    ) {
                        FloatingNavigationBar(
                            visible = !selectionMode,
                            expansionVisible = !selectionMode,
                            expansion = {
                                Box(
                                    modifier = Modifier.size(56.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    IconButton(
                                        onClick = { triggerSync() },
                                        enabled = !busy,
                                        backgroundColor = COUITheme.colorScheme.primary,
                                        cornerRadius = 28.dp,
                                        minWidth = 56.dp,
                                        minHeight = 56.dp,
                                    ) {
                                        Icon(
                                            imageVector = COUIIcons.Refresh,
                                            contentDescription = "立即同步",
                                            tint = COUITheme.colorScheme.labelOnColor,
                                        )
                                    }
                                }
                            },
                        ) {
                            AppTab.entries.forEachIndexed { index, tab ->
                                val badge = when (tab) {
                                    AppTab.Projects -> (status.conflictCount + status.failedCount).takeIf { it > 0 }
                                    AppTab.Activity -> status.pendingQueue.size.takeIf { it > 0 }
                                    else -> null
                                }
                                FloatingNavigationBarItem(
                                    selected = pagerState.currentPage == index,
                                    onClick = {
                                        scope.launch { pagerState.animateScrollToPage(index) }
                                    },
                                    icon = tab.icon,
                                    label = tab.label,
                                    badge = badge,
                                )
                            }
                        }

                        FloatingEditToolbar(visible = selectionMode) {
                            FloatingEditToolbarItem(
                                onClick = {
                                    val ids = selectedProjects.map { it.projectId }
                                    if (ids.isEmpty() || busy) return@FloatingEditToolbarItem
                                    scope.launch {
                                        busy = true
                                        TauriBridge.batchSetProjectAutoSync(ids, true)
                                            .onSuccess {
                                                status = it
                                                exitSelectionMode()
                                                snackbarHostState.showSnackbar("已批量开启 ${ids.size} 个项目的自动同步")
                                            }
                                            .onFailure { snackbarHostState.showSnackbar("批量设置失败：${it.message}") }
                                        busy = false
                                    }
                                },
                                icon = COUIIcons.Ok,
                                label = "开启自动",
                                enabled = !busy && selectedProjects.isNotEmpty(),
                            )
                            FloatingEditToolbarItem(
                                onClick = {
                                    val ids = selectedProjects.map { it.projectId }
                                    if (ids.isEmpty() || busy) return@FloatingEditToolbarItem
                                    scope.launch {
                                        busy = true
                                        TauriBridge.batchSetProjectAutoSync(ids, false)
                                            .onSuccess {
                                                status = it
                                                exitSelectionMode()
                                                snackbarHostState.showSnackbar("已批量关闭 ${ids.size} 个项目的自动同步")
                                            }
                                            .onFailure { snackbarHostState.showSnackbar("批量设置失败：${it.message}") }
                                        busy = false
                                    }
                                },
                                icon = COUIIcons.Pause,
                                label = "关闭自动",
                                enabled = !busy && selectedProjects.isNotEmpty(),
                            )
                            FloatingEditToolbarItem(
                                onClick = {
                                    val refs = pushableSelected.map { it.account to it.projectId }
                                    if (refs.isEmpty() || busy) return@FloatingEditToolbarItem
                                    scope.launch {
                                        busy = true
                                        TauriBridge.batchPushProjects(refs)
                                            .onSuccess { msg ->
                                                exitSelectionMode()
                                                snackbarHostState.showSnackbar(msg)
                                                refreshAll()
                                            }
                                            .onFailure { snackbarHostState.showSnackbar("批量推送失败：${it.message}") }
                                        busy = false
                                    }
                                },
                                icon = COUIIcons.UploadCloud,
                                label = "批量推送",
                                enabled = !busy && !status.pixcakeRunning && pushableSelected.isNotEmpty(),
                            )
                            FloatingEditToolbarItem(
                                onClick = {
                                    val refs = pullableSelected.map { it.account to it.projectId }
                                    if (refs.isEmpty() || busy) return@FloatingEditToolbarItem
                                    scope.launch {
                                        busy = true
                                        TauriBridge.batchPullProjects(refs)
                                            .onSuccess { msg ->
                                                exitSelectionMode()
                                                snackbarHostState.showSnackbar(msg)
                                                refreshAll()
                                            }
                                            .onFailure { snackbarHostState.showSnackbar("批量拉取失败：${it.message}") }
                                        busy = false
                                    }
                                },
                                icon = COUIIcons.Download,
                                label = "批量拉取",
                                enabled = !busy && !status.pixcakeRunning && pullableSelected.isNotEmpty(),
                            )
                        }
                    }
                }
            },
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(COUITheme.colorScheme.backgroundWithCard)
                    .then(if (shellBackdrop != null) Modifier.layerBackdrop(shellBackdrop) else Modifier),
            ) {
                CompositionLocalProvider(
                    LocalHostBottomPadding provides (innerPadding.calculateBottomPadding() + 12.dp),
                ) {
                    HorizontalPager(
                        state = pagerState,
                        modifier = Modifier.fillMaxSize(),
                        userScrollEnabled = false,
                    ) { page ->
                        when (AppTab.entries[page]) {
                            AppTab.Projects -> ProjectsPage(
                                status = status,
                                busy = busy,
                                errorBanner = errorBanner,
                                selectionMode = selectionMode,
                                selectedKeys = selectedKeys,
                                onEnterSelection = { initialKey ->
                                    selectionMode = true
                                    selectedKeys = if (initialKey != null) setOf(initialKey) else emptySet()
                                },
                                onExitSelection = { exitSelectionMode() },
                                onToggleSelect = { key ->
                                    selectedKeys = if (key in selectedKeys) selectedKeys - key else selectedKeys + key
                                },
                                onToggleSelectAll = { visibleKeys ->
                                    selectedKeys = if (visibleKeys.isNotEmpty() && visibleKeys.all { it in selectedKeys }) {
                                        selectedKeys - visibleKeys
                                    } else {
                                        selectedKeys + visibleKeys
                                    }
                                },
                                onSyncNow = { triggerSync() },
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
                                onPull = { proj, allowMissing ->
                                    scope.launch {
                                        busy = true
                                        TauriBridge.pullProject(proj.account, proj.projectId, false, allowMissing)
                                            .onSuccess { msg ->
                                                snackbarHostState.showSnackbar(msg)
                                                refreshAll()
                                            }
                                            .onFailure {
                                                snackbarHostState.showSnackbar("拉取失败：${it.message}")
                                                refreshAll()
                                            }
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
                                onSyncNow = { triggerSync() },
                                onClearLogs = {
                                    scope.launch {
                                        TauriBridge.clearLogs()
                                            .onSuccess {
                                                status = it
                                                snackbarHostState.showSnackbar("已清空本地同步日志")
                                            }
                                    }
                                },
                                onOpenLogFolder = {
                                    scope.launch {
                                        TauriBridge.openLogFolder()
                                            .onFailure { snackbarHostState.showSnackbar("打开日志目录失败：${it.message}") }
                                    }
                                },
                            )

                            AppTab.Backups -> BackupsPage(
                                backups = status.backups,
                                pixcakeRunning = status.pixcakeRunning,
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
                                onPruneBackups = {
                                    scope.launch {
                                        busy = true
                                        TauriBridge.pruneBackups(3)
                                            .onSuccess { removed ->
                                                snackbarHostState.showSnackbar("已清理 $removed 份旧备份")
                                                refreshAll()
                                            }
                                            .onFailure { snackbarHostState.showSnackbar("清理备份失败：${it.message}") }
                                        busy = false
                                    }
                                },
                            )

                            AppTab.Settings -> SettingsPage(
                                status = status,
                                localCfg = localCfg,
                                hubCfg = hubCfg,
                                mappingChecks = mappingChecks,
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
    }
}

private enum class ProjectFilter(val label: String) {
    All("全部"),
    Pending("待同步"),
    Failed("失败"),
    Conflict("冲突"),
    Synced("已同步"),
}

@Composable
private fun ProjectsPage(
    status: DaemonStatusSnapshot,
    busy: Boolean,
    errorBanner: String?,
    selectionMode: Boolean,
    selectedKeys: Set<String>,
    onEnterSelection: (String?) -> Unit,
    onExitSelection: () -> Unit,
    onToggleSelect: (String) -> Unit,
    onToggleSelectAll: (Set<String>) -> Unit,
    onSyncNow: () -> Unit,
    onTogglePause: () -> Unit,
    onToggleAutoSync: (Long, Boolean) -> Unit,
    onPush: (SyncedProjectView) -> Unit,
    onPull: (SyncedProjectView, Boolean) -> Unit,
    onResolveConflict: (SyncedProjectView, String) -> Unit,
) {
    var conflictTarget by remember { mutableStateOf<SyncedProjectView?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    var activeFilter by remember { mutableStateOf(ProjectFilter.All) }
    val colors = COUITheme.colorScheme

    val filteredProjects = remember(status.projects, searchQuery, activeFilter) {
        val q = searchQuery.trim().lowercase()
        status.projects.filter { proj ->
            val matchesFilter = when (activeFilter) {
                ProjectFilter.All -> true
                ProjectFilter.Pending -> proj.status in setOf("local_ahead", "remote_ahead", "local_only", "remote_only", "pending_apply")
                ProjectFilter.Failed -> !proj.lastError.isNullOrBlank() || proj.status == "missing_local_db"
                ProjectFilter.Conflict -> proj.status == "conflict"
                ProjectFilter.Synced -> proj.status == "synced"
            }
            val matchesSearch = q.isEmpty() ||
                proj.name.lowercase().contains(q) ||
                proj.projectId.toString().contains(q)
            matchesFilter && matchesSearch
        }
    }
    val visibleKeys = remember(filteredProjects) {
        filteredProjects.mapTo(HashSet()) { projectSelectionKey(it) }
    }
    val allVisibleSelected = visibleKeys.isNotEmpty() && visibleKeys.all { it in selectedKeys }

    CouiPage(
        title = if (selectionMode) {
            if (selectedKeys.isEmpty()) "选择项目" else "已选 ${selectedKeys.size} 项"
        } else {
            "PixCake Sync"
        },
        topBarStyle = CouiTopBarStyle.SettingsHome,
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
                TextButton(
                    text = if (allVisibleSelected) "取消全选" else "全选",
                    onClick = { onToggleSelectAll(visibleKeys) },
                    colors = ButtonDefaults.textButtonColorsBorderless(),
                    minHeight = 36.dp,
                    insideMargin = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                )
            } else {
                TagView(
                    text = if (status.portableMode) "便携版 · ${status.currentOs}" else "标准版 · ${status.currentOs}",
                    colors = TagViewDefaults.tagViewColors(
                        containerColor = colors.container4,
                        contentColor = colors.labelSecondary,
                    ),
                )
                if (status.projects.isNotEmpty()) {
                    Spacer(Modifier.width(4.dp))
                    IconButton(onClick = { onEnterSelection(null) }) {
                        Icon(
                            imageVector = COUIIcons.SelectAll,
                            contentDescription = "多选项目",
                            tint = colors.labelPrimary,
                        )
                    }
                }
                Spacer(Modifier.width(2.dp))
                IconButton(onClick = onTogglePause) {
                    Icon(
                        imageVector = if (status.autoSyncPaused) COUIIcons.Play else COUIIcons.Pause,
                        contentDescription = if (status.autoSyncPaused) "恢复同步" else "暂停同步",
                        tint = colors.labelPrimary,
                    )
                }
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
                    text = "像素蛋糕正在运行：为保护 SQLite 数据库安全，入库更新已自动排队，退出客户端后将立即应用。",
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }
        }

        item(key = "overview_card") {
            Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp)) {
                    val (dotColor, statusTitle) = when {
                        status.conflictCount > 0 -> colors.error to "存在 ${status.conflictCount} 个双端冲突待处理"
                        status.failedCount > 0 -> colors.error to "存在 ${status.failedCount} 个同步失败项目"
                        status.pixcakeRunning -> colors.orange to "像素蛋糕运行中 · 写库操作自动排队"
                        status.autoSyncPaused -> colors.labelTertiary to "后台自动同步已暂停"
                        busy -> colors.primary to "正在扫描并同步项目…"
                        else -> colors.success to "后台守护运行中 · 安全就绪"
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(dotColor),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = statusTitle,
                                style = COUITheme.textStyles.bodyM,
                                fontWeight = FontWeight.Medium,
                                color = colors.labelPrimary,
                            )
                        }
                        if (status.lastScanUtc != null) {
                            Text(
                                text = status.lastScanUtc.take(19).replace('T', ' '),
                                style = COUITheme.textStyles.bodyXS,
                                color = colors.labelTertiary,
                            )
                        }
                    }

                    Spacer(Modifier.height(14.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(0.5.dp)
                            .background(colors.divider),
                    )
                    Spacer(Modifier.height(14.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        StatColumn("本地/仓项目", status.projects.size.toString(), colors.labelPrimary)
                        StatDivider()
                        StatColumn(
                            "自动同步",
                            status.projects.count { it.autoSync }.toString(),
                            colors.primary,
                        )
                        StatDivider()
                        StatColumn(
                            "待退出应用",
                            status.pendingQueue.size.toString(),
                            if (status.pendingQueue.isNotEmpty()) colors.orange else colors.labelSecondary,
                        )
                        StatDivider()
                        val issueTotal = status.conflictCount + status.failedCount
                        StatColumn(
                            "异常/冲突",
                            issueTotal.toString(),
                            if (issueTotal > 0) colors.error else colors.success,
                        )
                    }
                }
            }
        }

        if (status.projects.isNotEmpty()) {
            item(key = "search_and_filter") {
                Column(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp)) {
                    TextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        label = "搜索项目名称或 ID…",
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ProjectFilter.entries.forEach { filter ->
                            val count = when (filter) {
                                ProjectFilter.All -> status.projects.size
                                ProjectFilter.Pending -> status.projects.count {
                                    it.status in setOf("local_ahead", "remote_ahead", "local_only", "remote_only", "pending_apply")
                                }
                                ProjectFilter.Failed -> status.projects.count {
                                    !it.lastError.isNullOrBlank() || it.status == "missing_local_db"
                                }
                                ProjectFilter.Conflict -> status.projects.count { it.status == "conflict" }
                                ProjectFilter.Synced -> status.projects.count { it.status == "synced" }
                            }
                            val selected = activeFilter == filter
                            TextButton(
                                text = "${filter.label} ($count)",
                                onClick = { activeFilter = filter },
                                colors = if (selected) {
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

        item(key = "projects_header") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(end = 16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    val headerText = if (filteredProjects.size == status.projects.size) {
                        "项目列表（${status.projects.size}）"
                    } else {
                        "筛选结果（${filteredProjects.size} / ${status.projects.size}）"
                    }
                    PreferenceCategory(title = headerText)
                }
                if (filteredProjects.isNotEmpty() && !selectionMode) {
                    TextButton(
                        text = "多选",
                        onClick = { onEnterSelection(null) },
                        colors = ButtonDefaults.textButtonColorsBorderless(),
                        minHeight = 32.dp,
                        insideMargin = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
        }

        if (status.projects.isEmpty()) {
            item(key = "empty_projects") {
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
        } else {
            items(
                count = filteredProjects.size,
                key = { "${filteredProjects[it].account}_${filteredProjects[it].projectId}" },
            ) { idx ->
                val proj = filteredProjects[idx]
                val key = projectSelectionKey(proj)
                ProjectCard(
                    proj = proj,
                    pixcakeRunning = status.pixcakeRunning,
                    busy = busy,
                    selectionMode = selectionMode,
                    selected = key in selectedKeys,
                    onToggleSelect = { onToggleSelect(key) },
                    onLongPressSelect = { onEnterSelection(key) },
                    onToggleAutoSync = { onToggleAutoSync(proj.projectId, it) },
                    onPush = { onPush(proj) },
                    onPull = { onPull(proj, false) },
                    onPullAllowMissing = { onPull(proj, true) },
                    onOpenConflict = { conflictTarget = proj },
                )
            }
        }
    }
}

@Composable
private fun StatDivider() {
    Box(
        modifier = Modifier
            .width(0.5.dp)
            .height(28.dp)
            .background(COUITheme.colorScheme.divider),
    )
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
            style = COUITheme.textStyles.bodyXS,
            color = COUITheme.colorScheme.labelSecondary,
        )
    }
}

@Composable
private fun ProjectCard(
    proj: SyncedProjectView,
    pixcakeRunning: Boolean,
    busy: Boolean,
    selectionMode: Boolean,
    selected: Boolean,
    onToggleSelect: () -> Unit,
    onLongPressSelect: () -> Unit,
    onToggleAutoSync: (Boolean) -> Unit,
    onPush: () -> Unit,
    onPull: () -> Unit,
    onPullAllowMissing: () -> Unit,
    onOpenConflict: () -> Unit,
) {
    val colors = COUITheme.colorScheme
    val (badgeText, badgeBg, badgeFg) = when (proj.status) {
        "synced" -> Triple("已同步", colors.success.copy(alpha = 0.14f), colors.success)
        "local_ahead" -> Triple("本机较新", colors.primary.copy(alpha = 0.14f), colors.primary)
        "remote_ahead" -> Triple("对端较新", colors.orange.copy(alpha = 0.14f), colors.orange)
        "pending_apply" -> Triple("待退出应用", colors.orange.copy(alpha = 0.14f), colors.orange)
        "local_only" -> Triple("仅本机", colors.container4, colors.labelSecondary)
        "remote_only" -> Triple("同步仓新项目", colors.primary.copy(alpha = 0.14f), colors.primary)
        "conflict" -> Triple("双端冲突", colors.error.copy(alpha = 0.14f), colors.error)
        else -> Triple("库缺失", colors.error.copy(alpha = 0.14f), colors.error)
    }

    val cardBg = if (selectionMode && selected) {
        lerp(colors.cardBackground, colors.primary, 0.08f)
    } else {
        colors.cardBackground
    }

    Card(
        modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp),
        colors = CardDefaults.defaultColors(color = cardBg),
        onClick = if (selectionMode) onToggleSelect else null,
        onLongPress = if (!selectionMode) onLongPressSelect else onToggleSelect,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AnimatedVisibility(visible = selectionMode) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            state = if (selected) ToggleableState.On else ToggleableState.Off,
                            onClick = null,
                        )
                        Spacer(Modifier.width(12.dp))
                    }
                }

                Column(modifier = Modifier.weight(1f).padding(end = if (selectionMode) 0.dp else 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = proj.name.ifBlank { "项目 ${proj.projectId}" },
                            style = COUITheme.textStyles.bodyL,
                            fontWeight = FontWeight.Medium,
                            color = colors.labelPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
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
                                text = "同步失败",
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
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "ID ${proj.projectId} · ${proj.thumbnailCount} 张照片 · 已修 ${proj.editedCount} · 标星 ${proj.starCount}",
                        style = COUITheme.textStyles.bodyS,
                        color = colors.labelSecondary,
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
                        )
                    }
                }
            }

            if (!proj.lastError.isNullOrBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "失败原因：${proj.lastError}",
                    style = COUITheme.textStyles.bodyXS,
                    color = colors.error,
                )
            } else if (proj.statusDetail.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = proj.statusDetail,
                    style = COUITheme.textStyles.bodyXS,
                    color = colors.labelTertiary,
                )
            }

            val showActions = !selectionMode && (proj.status == "conflict" || proj.hasLocal || proj.hasRemote)
            if (showActions) {
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (proj.status == "conflict") {
                        TextButton(
                            text = "处理冲突",
                            onClick = onOpenConflict,
                            enabled = !busy,
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                            minHeight = 34.dp,
                            insideMargin = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                        )
                    } else {
                        val isMissingFileErr = !proj.lastError.isNullOrBlank() &&
                            (proj.lastError.contains("未在本机找到") || proj.lastError.contains("缺失"))
                        if (proj.hasRemote && isMissingFileErr) {
                            TextButton(
                                text = "忽略缺失导入",
                                onClick = onPullAllowMissing,
                                enabled = !busy && !pixcakeRunning,
                                colors = ButtonDefaults.textButtonColors(),
                                minHeight = 34.dp,
                                insideMargin = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                        }
                        if (proj.hasLocal && proj.status != "missing_local_db") {
                            TextButton(
                                text = if (proj.status == "local_ahead") "推送更新" else "推送到同步仓",
                                onClick = onPush,
                                enabled = !busy && !pixcakeRunning,
                                colors = if (proj.status == "local_ahead") {
                                    ButtonDefaults.textButtonColorsPrimary()
                                } else {
                                    ButtonDefaults.textButtonColors()
                                },
                                minHeight = 34.dp,
                                insideMargin = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                            )
                        }
                        if (proj.hasRemote) {
                            Spacer(Modifier.width(8.dp))
                            TextButton(
                                text = if (proj.hasLocal) "拉取更新" else "导入本机",
                                onClick = onPull,
                                enabled = !busy && !pixcakeRunning,
                                colors = if (proj.status == "remote_ahead" || proj.status == "remote_only") {
                                    ButtonDefaults.textButtonColorsPrimary()
                                } else {
                                    ButtonDefaults.textButtonColors()
                                },
                                minHeight = 34.dp,
                                insideMargin = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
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
    onSyncNow: () -> Unit,
    onClearLogs: () -> Unit,
    onOpenLogFolder: () -> Unit,
) {
    var errorsOnly by remember { mutableStateOf(false) }
    val colors = COUITheme.colorScheme
    val visibleLogs = remember(status.recentLogs, errorsOnly) {
        val base = if (errorsOnly) {
            status.recentLogs.filter { it.level == "error" || it.level == "warn" }
        } else {
            status.recentLogs
        }
        base.take(80)
    }

    CouiPage(
        title = "动态与队列",
        topBarStyle = CouiTopBarStyle.SettingsHome,
        actions = {
            IconButton(onClick = onOpenLogFolder) {
                Icon(COUIIcons.Folder, contentDescription = "打开日志目录", tint = colors.labelPrimary)
            }
            IconButton(onClick = onClearLogs) {
                Icon(COUIIcons.Delete, contentDescription = "清空日志", tint = colors.labelPrimary)
            }
            IconButton(onClick = onSyncNow) {
                Icon(COUIIcons.Refresh, contentDescription = "刷新", tint = colors.primary)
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
            Row(
                modifier = Modifier.fillMaxWidth().padding(end = 16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    PreferenceCategory(title = "近期同步日志（已自动落盘 pixcake-sync.log）")
                }
                TextButton(
                    text = if (errorsOnly) "显示全部" else "仅看错误",
                    onClick = { errorsOnly = !errorsOnly },
                    colors = if (errorsOnly) {
                        ButtonDefaults.textButtonColorsPrimary()
                    } else {
                        ButtonDefaults.textButtonColorsBorderless()
                    },
                    minHeight = 30.dp,
                    insideMargin = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                )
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
                            item {
                                BasicComponent(
                                    title = log.message,
                                    summary = log.timestampUtc.take(19).replace('T', ' '),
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

@Composable
private fun BackupsPage(
    backups: List<BackupSummary>,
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
        actions = {
            if (backups.isNotEmpty()) {
                TextButton(
                    text = "清理旧备份",
                    onClick = { showPruneConfirm = true },
                    colors = ButtonDefaults.textButtonColorsBorderless(),
                    minHeight = 36.dp,
                    insideMargin = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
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

@Composable
private fun SettingsPage(
    status: DaemonStatusSnapshot,
    localCfg: LocalConfig,
    hubCfg: HubConfig,
    mappingChecks: Map<String, MappingCheckResult>,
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
        title = "双系统设置",
        topBarStyle = CouiTopBarStyle.SettingsHome,
        overlays = {
            val blur = panelBlur(MaterialBlurDefaults::dialog)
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
                                    label = newMapLabel.ifBlank { "${newMapWin.trim()} ⇄ ${newMapMac.trim()}" },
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
            PreferenceCategory(title = "双系统路径映射（Win ⇄ Mac，同步仓共享）")
            Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    hubCfg.mappings.forEach { rule ->
                        val check = mappingChecks[rule.id]
                        item {
                            BasicComponent(
                                title = rule.label,
                                summary = "${rule.windowsPrefix}  ⇄  ${rule.macPrefix}",
                                endActions = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (check != null) {
                                            TagView(
                                                text = if (check.reachable) "可达" else "未挂载",
                                                colors = TagViewDefaults.tagViewColors(
                                                    containerColor = if (check.reachable) {
                                                        colors.success.copy(alpha = 0.14f)
                                                    } else {
                                                        colors.orange.copy(alpha = 0.14f)
                                                    },
                                                    contentColor = if (check.reachable) colors.success else colors.orange,
                                                ),
                                            )
                                            Spacer(Modifier.width(6.dp))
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
            PreferenceCategory(title = "后台常驻与外观")
            Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item {
                        SwitchPreference(
                            title = "开机自启动",
                            summary = "登录系统时静默启动至菜单栏 / 托盘，持续后台监听并自动同步",
                            checked = localCfg.launchAtLogin,
                            onCheckedChange = { checked ->
                                onSave(localCfg.copy(launchAtLogin = checked), hubCfg)
                            },
                        )
                    }
                    item {
                        SwitchPreference(
                            title = "关闭窗口时最小化到后台常驻",
                            summary = "关闭主窗口后保持后台同步运行，点击菜单栏 / 托盘图标可随时恢复",
                            checked = localCfg.closeToTray,
                            onCheckedChange = { checked ->
                                onSave(localCfg.copy(closeToTray = checked), hubCfg)
                            },
                        )
                    }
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
                                "便携模式：配置和回滚记录均保存在 ${status.appDir}"
                            } else {
                                "标准模式：在程序同级新建 portable 文件夹即可切换为便携版"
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
