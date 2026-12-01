package ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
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
import io.github.suqi8.coui.kmp.basic.ToolbarTextButton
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
import io.github.suqi8.coui.kmp.icon.extended.GridView
import io.github.suqi8.coui.kmp.icon.extended.ListView
import io.github.suqi8.coui.kmp.icon.extended.Ok
import io.github.suqi8.coui.kmp.icon.extended.Pause
import io.github.suqi8.coui.kmp.icon.extended.Photos
import io.github.suqi8.coui.kmp.icon.extended.Play
import io.github.suqi8.coui.kmp.icon.extended.Recent
import io.github.suqi8.coui.kmp.icon.extended.Refresh
import io.github.suqi8.coui.kmp.icon.extended.Search
import io.github.suqi8.coui.kmp.icon.extended.SelectAll
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.icon.extended.Sort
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import model.BackupSummary
import model.DaemonStatusSnapshot
import model.HubConfig
import model.LocalConfig
import model.MappingCheckResult
import model.PathMappingRule
import model.ProjectDetailInfo
import model.StorageStats
import model.SyncProgressEvent
import model.SyncedProjectView
import org.jetbrains.skia.Image as SkiaImage
import kotlin.math.abs
import kotlin.math.round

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
    var syncProgress by remember { mutableStateOf<SyncProgressEvent?>(null) }
    var pendingQuickMapPrefix by remember { mutableStateOf<String?>(null) }
    var searchFocusTick by remember { mutableStateOf(0) }
    var escapeTick by remember { mutableStateOf(0) }

    val pagerState = rememberPagerState(pageCount = { AppTab.entries.size })
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    DisposableEffect(Unit) {
        val listenerId = TauriBridge.listenSyncProgress { ev ->
            syncProgress = if (ev.active && ev.total > 0) ev else null
        }
        onDispose {
            TauriBridge.unlistenSyncProgress(listenerId)
        }
    }

    fun openQuickAddMapping(prefix: String) {
        pendingQuickMapPrefix = prefix
        scope.launch {
            pagerState.animateScrollToPage(AppTab.Settings.ordinal)
        }
    }

    fun pickFolder(title: String, defaultPath: String?, onPicked: (String) -> Unit) {
        scope.launch {
            TauriBridge.pickFolder(title = title, defaultPath = defaultPath)
                .onSuccess { picked ->
                    if (!picked.isNullOrBlank()) {
                        onPicked(picked)
                    }
                }
                .onFailure {
                    snackbarHostState.showSnackbar("打开文件夹选择器失败：${it.message}")
                }
        }
    }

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
            syncProgress = null
            busy = false
        }
    }

    DisposableEffect(Unit) {
        val shortcutId = TauriBridge.listenShortcuts { action ->
            when (action) {
                "focus_search" -> {
                    scope.launch { pagerState.animateScrollToPage(AppTab.Projects.ordinal) }
                    searchFocusTick += 1
                }
                "sync_now" -> triggerSync()
                "escape" -> {
                    if (selectionMode) {
                        exitSelectionMode()
                    }
                    escapeTick += 1
                }
            }
        }
        onDispose {
            TauriBridge.unlistenShortcuts(shortcutId)
        }
    }

    val projectsListState = rememberLazyListState()

    LaunchedEffect(Unit) {
        refreshAll()
        while (true) {
            delay(8000)
            if (!busy && !projectsListState.isScrollInProgress) {
                TauriBridge.getStatus().onSuccess { next ->
                    if (next != status) {
                        status = next
                    }
                }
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
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    val activeProgress = syncProgress?.takeIf { it.active && it.total > 0 }
                    AnimatedVisibility(visible = activeProgress != null) {
                        activeProgress?.let { p ->
                            SyncProgressBanner(progress = p)
                        }
                    }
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
                                    val refs = pushableSelected.map { Triple(it.account, it.projectId, it.name) }
                                    if (refs.isEmpty() || busy) return@FloatingEditToolbarItem
                                    scope.launch {
                                        busy = true
                                        TauriBridge.batchPushProjects(refs)
                                            .onSuccess { msg ->
                                                exitSelectionMode()
                                                snackbarHostState.showSnackbar(msg)
                                                refreshAll()
                                            }
                                            .onFailure {
                                                snackbarHostState.showSnackbar("批量推送失败：${it.message}")
                                                refreshAll()
                                            }
                                        syncProgress = null
                                        busy = false
                                    }
                                },
                                icon = COUIIcons.UploadCloud,
                                label = "批量推送",
                                enabled = !busy && !status.pixcakeRunning && pushableSelected.isNotEmpty(),
                            )
                            FloatingEditToolbarItem(
                                onClick = {
                                    val refs = pullableSelected.map { Triple(it.account, it.projectId, it.name) }
                                    if (refs.isEmpty() || busy) return@FloatingEditToolbarItem
                                    scope.launch {
                                        busy = true
                                        TauriBridge.batchPullProjects(refs)
                                            .onSuccess { msg ->
                                                exitSelectionMode()
                                                snackbarHostState.showSnackbar(msg)
                                                refreshAll()
                                            }
                                            .onFailure {
                                                snackbarHostState.showSnackbar("批量拉取失败：${it.message}")
                                                refreshAll()
                                            }
                                        syncProgress = null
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
                                syncProgress = syncProgress,
                                errorBanner = errorBanner,
                                selectionMode = selectionMode,
                                selectedKeys = selectedKeys,
                                searchFocusTick = searchFocusTick,
                                escapeTick = escapeTick,
                                listState = projectsListState,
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
                                onPush = { proj, force ->
                                    scope.launch {
                                        busy = true
                                        TauriBridge.pushProject(proj.account, proj.projectId, force)
                                            .onSuccess { msg ->
                                                snackbarHostState.showSnackbar(msg)
                                                refreshAll()
                                            }
                                            .onFailure {
                                                snackbarHostState.showSnackbar("推送失败：${it.message}")
                                                refreshAll()
                                            }
                                        busy = false
                                    }
                                },
                                onPull = { proj, force, allowMissing ->
                                    scope.launch {
                                        busy = true
                                        TauriBridge.pullProject(proj.account, proj.projectId, force, allowMissing)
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
                                onRestoreRevision = { account, projectId, revId, allowMissing ->
                                    scope.launch {
                                        busy = true
                                        TauriBridge.restoreProjectRevision(account, projectId, revId, allowMissing)
                                            .onSuccess { msg ->
                                                snackbarHostState.showSnackbar(msg)
                                                refreshAll()
                                            }
                                            .onFailure {
                                                snackbarHostState.showSnackbar("恢复历史版本失败：${it.message}")
                                                refreshAll()
                                            }
                                        busy = false
                                    }
                                },
                                onOpenFolder = { path ->
                                    scope.launch {
                                        TauriBridge.openPathInFinder(path)
                                            .onFailure { snackbarHostState.showSnackbar("打开目录失败：${it.message}") }
                                    }
                                },
                                onQuickAddMapping = { prefix -> openQuickAddMapping(prefix) },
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
                                storageStats = status.storageStats,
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
                                pendingQuickMapPrefix = pendingQuickMapPrefix,
                                onConsumeQuickMapPrefix = { pendingQuickMapPrefix = null },
                                onPickFolder = { title, defaultPath, onPicked ->
                                    pickFolder(title, defaultPath, onPicked)
                                },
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
    Issues("冲突/失败"),
    Synced("已同步"),
}

private enum class ProjectSort(val label: String) {
    Priority("异常优先"),
    Recent("最近修改"),
    Photos("照片数量"),
}

private fun formatOsLabel(os: String): String = when (os.lowercase()) {
    "macos" -> "macOS"
    "windows" -> "Windows"
    "linux" -> "Linux"
    else -> os
}

private val PENDING_STATUSES = setOf("local_ahead", "remote_ahead", "local_only", "remote_only", "pending_apply")
private val ACTIONABLE_SYNC_STATUSES = setOf("local_ahead", "remote_ahead", "remote_only")
private val PRIORITY_MID_STATUSES = setOf("local_ahead", "remote_ahead", "remote_only", "pending_apply")
private val ACTIONABLE_CARD_STATUSES = setOf(
    "conflict",
    "local_ahead",
    "remote_ahead",
    "remote_only",
    "pending_apply",
    "missing_local_db",
)

private val coverBitmapCache = LinkedHashMap<String, ImageBitmap>()
private val coverFailedPaths = HashSet<String>()
private var activeCoverLoads = 0
private const val MAX_CONCURRENT_COVER_LOADS = 3

private fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = 1024.0
    val mb = kb * 1024.0
    val gb = mb * 1024.0
    fun oneDecimal(v: Double): String {
        val tenths = round(v * 10.0).toLong()
        return "${tenths / 10}.${tenths % 10}"
    }
    return when {
        bytes >= gb -> "${oneDecimal(bytes / gb)} GB"
        bytes >= mb -> "${oneDecimal(bytes / mb)} MB"
        bytes >= kb -> "${oneDecimal(bytes / kb)} KB"
        else -> "$bytes B"
    }
}

private fun coverFallbackLabel(name: String, projectId: Long): String {
    val letters = name.filter { it.isLetter() || it.code in 0x4E00..0x9FFF }
    return when {
        letters.length >= 2 -> letters.take(2)
        letters.isNotEmpty() -> letters
        else -> (projectId % 100).toString().padStart(2, '0')
    }
}

@Composable
private fun ProjectCoverThumb(
    coverPath: String?,
    name: String,
    projectId: Long,
    size: Dp,
    isScrolling: () -> Boolean = { false },
) {
    val colors = COUITheme.colorScheme
    var bitmap by remember(coverPath) { mutableStateOf(coverPath?.let { coverBitmapCache[it] }) }

    LaunchedEffect(coverPath) {
        if (coverPath.isNullOrBlank() || bitmap != null || coverPath in coverFailedPaths) {
            return@LaunchedEffect
        }
        // Pause all cover IPC & decode while actively scrolling so scroll frames stay locked at 60fps.
        if (isScrolling()) {
            snapshotFlow { isScrolling() }.first { !it }
            delay(32)
        }
        coverBitmapCache[coverPath]?.let {
            bitmap = it
            return@LaunchedEffect
        }
        while (activeCoverLoads >= MAX_CONCURRENT_COVER_LOADS) {
            delay(16)
        }
        if (isScrolling()) {
            snapshotFlow { isScrolling() }.first { !it }
        }
        activeCoverLoads += 1
        try {
            val bytes = TauriBridge.loadProjectCoverBytes(coverPath)
            if (isScrolling()) {
                snapshotFlow { isScrolling() }.first { !it }
            }
            withFrameNanos {}
            val decoded = if (bytes != null && bytes.isNotEmpty()) {
                runCatching { SkiaImage.makeFromEncoded(bytes).toComposeImageBitmap() }.getOrNull()
            } else {
                null
            }
            if (decoded != null) {
                if (coverBitmapCache.size >= 240) {
                    val oldest = coverBitmapCache.keys.firstOrNull()
                    if (oldest != null) coverBitmapCache.remove(oldest)
                }
                coverBitmapCache[coverPath] = decoded
                bitmap = decoded
            } else {
                coverFailedPaths.add(coverPath)
            }
        } finally {
            activeCoverLoads = (activeCoverLoads - 1).coerceAtLeast(0)
        }
    }

    val tintIndex = remember(projectId, name) { abs(name.hashCode() + projectId.hashCode()) % 3 }
    val tint = when (tintIndex) {
        0 -> colors.primary
        1 -> colors.success
        else -> colors.orange
    }
    val fallbackText = remember(projectId, name) { coverFallbackLabel(name, projectId) }
    val corner = if (size <= 40.dp) 10.dp else 12.dp

    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(corner))
            .background(tint.copy(alpha = 0.16f)),
        contentAlignment = Alignment.Center,
    ) {
        val bmp = bitmap
        if (bmp != null) {
            Image(
                bitmap = bmp,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(
                text = fallbackText,
                style = if (size <= 40.dp) COUITheme.textStyles.bodyXS else COUITheme.textStyles.bodyS,
                fontWeight = FontWeight.SemiBold,
                color = tint,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun SyncProgressBanner(progress: SyncProgressEvent) {
    val colors = COUITheme.colorScheme
    val rawRatio = (progress.current.toFloat() / progress.total.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
    val animatedRatio by animateFloatAsState(targetValue = rawRatio)
    val percent = (rawRatio * 100f).toInt().coerceIn(0, 100)
    val actionLabel = when (progress.operation) {
        "batch_push" -> "正在批量推送"
        "batch_pull" -> "正在批量拉取"
        else -> if (progress.phase == "pushing") "正在自动推送" else "正在自动拉取"
    }

    Card(
        modifier = Modifier
            .widthIn(max = 560.dp)
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 8.dp),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (progress.projectName.isNotBlank()) {
                        "$actionLabel · ${progress.projectName}"
                    } else {
                        actionLabel
                    },
                    style = COUITheme.textStyles.bodyS,
                    fontWeight = FontWeight.Medium,
                    color = colors.labelPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(end = 10.dp),
                )
                Text(
                    text = "${progress.current} / ${progress.total} · $percent%",
                    style = COUITheme.textStyles.bodyXS,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.primary,
                )
            }
            Spacer(Modifier.height(8.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(subtleSurfaceColor(darkAlpha = 0.12f, lightAlpha = 0.08f)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(animatedRatio.coerceAtLeast(0.04f))
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(colors.primary),
                )
            }
        }
    }
}

@Composable
private fun UnmappedDriveCard(
    prefixes: List<String>,
    onQuickAddMapping: (String) -> Unit,
) {
    val colors = COUITheme.colorScheme
    Card(
        modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp),
        colors = CardDefaults.defaultColors(
            color = lerp(colors.cardBackground, colors.orange, 0.08f),
        ),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp)) {
            Text(
                text = "检测到未映射盘符：${prefixes.joinToString("、")}",
                style = COUITheme.textStyles.bodyM,
                fontWeight = FontWeight.SemiBold,
                color = colors.orange,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "部分待导入项目的原图位于尚未配置的磁盘前缀，点击下方按钮一键补齐路径映射：",
                style = COUITheme.textStyles.bodyXS,
                color = colors.labelSecondary,
            )
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                prefixes.forEach { pref ->
                    TextButton(
                        text = "添加映射 $pref",
                        onClick = { onQuickAddMapping(pref) },
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        minHeight = 32.dp,
                        insideMargin = PaddingValues(horizontal = 14.dp, vertical = 5.dp),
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
    syncProgress: SyncProgressEvent?,
    errorBanner: String?,
    selectionMode: Boolean,
    selectedKeys: Set<String>,
    searchFocusTick: Int,
    escapeTick: Int,
    listState: androidx.compose.foundation.lazy.LazyListState,
    onEnterSelection: (String?) -> Unit,
    onExitSelection: () -> Unit,
    onToggleSelect: (String) -> Unit,
    onToggleSelectAll: (Set<String>) -> Unit,
    onSyncNow: () -> Unit,
    onTogglePause: () -> Unit,
    onToggleAutoSync: (Long, Boolean) -> Unit,
    onPush: (SyncedProjectView, Boolean) -> Unit,
    onPull: (SyncedProjectView, Boolean, Boolean) -> Unit,
    onResolveConflict: (SyncedProjectView, String) -> Unit,
    onRestoreRevision: (String, Long, String, Boolean) -> Unit,
    onOpenFolder: (String) -> Unit,
    onQuickAddMapping: (String) -> Unit,
) {
    var conflictTarget by remember { mutableStateOf<SyncedProjectView?>(null) }
    var detailTarget by remember { mutableStateOf<SyncedProjectView?>(null) }
    var detailInfo by remember { mutableStateOf<ProjectDetailInfo?>(null) }
    var detailLoading by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var activeFilter by remember { mutableStateOf(ProjectFilter.All) }
    var activeSort by remember { mutableStateOf(ProjectSort.Priority) }
    var compactMode by remember { mutableStateOf(false) }
    val searchFocusRequester = remember { FocusRequester() }
    val colors = COUITheme.colorScheme

    LaunchedEffect(searchFocusTick) {
        if (searchFocusTick > 0) {
            runCatching { searchFocusRequester.requestFocus() }
        }
    }

    LaunchedEffect(escapeTick) {
        if (escapeTick > 0) {
            conflictTarget = null
            detailTarget = null
        }
    }

    LaunchedEffect(detailTarget) {
        val t = detailTarget
        if (t == null) {
            detailInfo = null
            detailLoading = false
        } else {
            detailLoading = true
            detailInfo = null
            TauriBridge.getProjectDetail(t.account, t.projectId)
                .onSuccess { detailInfo = it }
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
            it.status == "conflict" || it.status == "missing_local_db" || !it.lastError.isNullOrBlank()
        }
    }
    val syncedCount = remember(status.projects) {
        status.projects.count { it.status == "synced" }
    }

    val filteredProjects = remember(status.projects, searchQuery, activeFilter, activeSort) {
        val q = searchQuery.trim().lowercase()
        val matched = status.projects.filter { proj ->
            val matchesFilter = when (activeFilter) {
                ProjectFilter.All -> true
                ProjectFilter.Pending -> proj.status in PENDING_STATUSES
                ProjectFilter.Issues -> proj.status == "conflict" || proj.status == "missing_local_db" || !proj.lastError.isNullOrBlank()
                ProjectFilter.Synced -> proj.status == "synced"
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
                        p.status == "conflict" -> 0
                        !p.lastError.isNullOrBlank() || p.status == "missing_local_db" -> 1
                        p.status in PRIORITY_MID_STATUSES -> 2
                        p.status == "local_only" -> 3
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

    val isListScrolling = remember(listState) { { listState.isScrollInProgress } }

    CouiPage(
        title = if (selectionMode) {
            if (selectedKeys.isEmpty()) "选择项目" else "已选 ${selectedKeys.size} 项"
        } else {
            "PixCake Sync"
        },
        topBarStyle = CouiTopBarStyle.Small,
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
                    "项目「${it.name}」(${it.projectId}) 在本机与同步仓均有修改。覆盖前会自动生成可回滚事务备份。"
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

            val detProj = detailTarget
            OverlayDialog(
                show = detProj != null,
                title = detProj?.name?.ifBlank { "项目 ${detProj.projectId}" } ?: "项目详情",
                backgroundModifier = blur?.backgroundModifier ?: Modifier,
                backgroundColor = blur?.backgroundColor ?: DialogDefaults.backgroundColor(),
                materialStroke = blur != null,
                onDismissRequest = { detailTarget = null },
            ) {
                if (detProj != null) {
                    ProjectDetailDialogBody(
                        proj = detProj,
                        detail = detailInfo,
                        loading = detailLoading,
                        currentOs = status.currentOs,
                        pixcakeRunning = status.pixcakeRunning,
                        busy = busy,
                        onOpenFolder = onOpenFolder,
                        onQuickAddMapping = { pref ->
                            detailTarget = null
                            onQuickAddMapping(pref)
                        },
                        onPullAllowMissing = {
                            detailTarget = null
                            onPull(detProj, false, true)
                        },
                        onForcePush = {
                            detailTarget = null
                            onPush(detProj, true)
                        },
                        onPullLatest = {
                            detailTarget = null
                            onPull(detProj, false, false)
                        },
                        onRestoreRevision = { revId ->
                            detailTarget = null
                            onRestoreRevision(detProj.account, detProj.projectId, revId, false)
                        },
                        onClose = { detailTarget = null },
                    )
                }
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
                            val timeLabel = status.lastScanUtc?.take(19)?.replace('T', ' ')?.takeLast(8)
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
                            .clickable { compactMode = !compactMode }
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
                    onToggleSelect = { onToggleSelect(key) },
                    onLongPressSelect = { onEnterSelection(key) },
                    onOpenDetail = { detailTarget = proj },
                    onToggleAutoSync = { onToggleAutoSync(proj.projectId, it) },
                    onPush = { onPush(proj, false) },
                    onPull = { onPull(proj, false, false) },
                    onPullAllowMissing = { onPull(proj, false, true) },
                    onOpenConflict = { conflictTarget = proj },
                    onQuickAddMapping = onQuickAddMapping,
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
    val localOsLabel = if (currentOs == "windows") "Windows" else "macOS"
    val remoteOsLabel = proj.remoteSourceOs ?: "对端"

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
            )
            Text(
                text = "照片：${proj.thumbnailCount} 张${diffTag(proj.thumbnailCount, proj.remoteThumbnailCount)}",
                style = COUITheme.textStyles.bodyXS,
                color = colors.labelPrimary,
            )
            Text(
                text = "已修：${proj.editedCount} 张${diffTag(proj.editedCount, proj.remoteEditedCount)}",
                style = COUITheme.textStyles.bodyXS,
                color = colors.labelPrimary,
            )
            Text(
                text = "标星：${proj.starCount} 张${diffTag(proj.starCount, proj.remoteStarCount)}",
                style = COUITheme.textStyles.bodyXS,
                color = colors.labelPrimary,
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
            )
            Text(
                text = "照片：${proj.remoteThumbnailCount} 张${diffTag(proj.remoteThumbnailCount, proj.thumbnailCount)}",
                style = COUITheme.textStyles.bodyXS,
                color = colors.labelPrimary,
            )
            Text(
                text = "已修：${proj.remoteEditedCount} 张${diffTag(proj.remoteEditedCount, proj.editedCount)}",
                style = COUITheme.textStyles.bodyXS,
                color = colors.labelPrimary,
            )
            Text(
                text = "标星：${proj.remoteStarCount} 张${diffTag(proj.remoteStarCount, proj.starCount)}",
                style = COUITheme.textStyles.bodyXS,
                color = colors.labelPrimary,
            )
            proj.remoteUpdatedUtc?.let { ts ->
                Text(
                    text = ts.take(19).replace('T', ' '),
                    style = COUITheme.textStyles.bodyXS,
                    color = colors.labelTertiary,
                )
            }
        }
    }
}

@Composable
private fun ProjectDetailDialogBody(
    proj: SyncedProjectView,
    detail: ProjectDetailInfo?,
    loading: Boolean,
    currentOs: String,
    pixcakeRunning: Boolean,
    busy: Boolean,
    onOpenFolder: (String) -> Unit,
    onQuickAddMapping: (String) -> Unit,
    onPullAllowMissing: () -> Unit,
    onForcePush: () -> Unit,
    onPullLatest: () -> Unit,
    onRestoreRevision: (String) -> Unit,
    onClose: () -> Unit,
) {
    val colors = COUITheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 380.dp)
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
                val remoteTs = detail?.remoteUpdatedUtc ?: proj.remoteUpdatedUtc
                if (remoteTs != null) {
                    Text(
                        text = "同步仓最新：${remoteTs.take(16).replace('T', ' ')}（${proj.remoteSourceOs ?: "对端"}）",
                        style = COUITheme.textStyles.bodyXS,
                        color = colors.labelSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        if (loading) {
            Text(
                text = "正在读取项目路径映射与历史快照…",
                style = COUITheme.textStyles.bodyXS,
                color = colors.labelTertiary,
            )
        } else if (detail != null) {
            val winPath = detail.windowsRootPath
            val macPath = detail.macRootPath
            if (!winPath.isNullOrBlank() || !macPath.isNullOrBlank()) {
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
                        if (detail.localRootExists && !detail.localRootPath.isNullOrBlank()) {
                            TextButton(
                                text = if (currentOs == "windows") "打开目录" else "在访达中显示",
                                onClick = { onOpenFolder(detail.localRootPath) },
                                colors = ButtonDefaults.textButtonColorsBorderless(),
                                minHeight = 26.dp,
                                insideMargin = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                    Text(
                        text = "${winPath ?: "未映射"}  ⇄  ${macPath ?: "未映射"}",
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
                    Text(
                        text = "本机缺失原图清单（共 ${detail.missingOriginalsTotal} 项）",
                        style = COUITheme.textStyles.bodyXS,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.error,
                    )
                    Text(
                        text = detail.missingOriginals.take(12).joinToString(" · ") +
                            if (detail.missingOriginalsTotal > 12) " 等…" else "",
                        style = COUITheme.textStyles.bodyXS,
                        color = colors.labelSecondary,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        detail.unmappedPrefixes.firstOrNull()?.let { pref ->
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
                        text = "同步仓历史快照（${detail.history.size} 个版本）",
                        style = COUITheme.textStyles.bodyXS,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.labelSecondary,
                    )
                    detail.history.take(6).forEach { rev ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(subtleSurfaceColor(darkAlpha = 0.065f, lightAlpha = 0.045f))
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 6.dp)) {
                                Text(
                                    text = "${rev.revId.take(12)} · ${rev.sourceOs}${if (rev.isCurrentHead) "（最新）" else ""}",
                                    style = COUITheme.textStyles.bodyXS,
                                    fontWeight = FontWeight.Medium,
                                    color = colors.labelPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "${rev.createdUtc.take(16).replace('T', ' ')} · ${rev.sourceDeviceName}",
                                    style = COUITheme.textStyles.bodyXS,
                                    color = colors.labelTertiary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (rev.snapshotAvailable && !rev.isCurrentHead) {
                                TextButton(
                                    text = "恢复",
                                    onClick = { onRestoreRevision(rev.revId) },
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
        neutral = if (proj.hasLocal && proj.status != "missing_local_db" && !busy && !pixcakeRunning) {
            DialogButtonBarAction("强制推送", onClick = onForcePush)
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
private fun subtleSurfaceColor(
    darkAlpha: Float = 0.065f,
    lightAlpha: Float = 0.045f,
): Color {
    val colors = COUITheme.colorScheme
    return colors.labelPrimary.copy(alpha = if (colors.isDark) darkAlpha else lightAlpha)
}

@Composable
private fun StatusDotPill(
    text: String,
    dotColor: Color,
    containerColor: Color,
    textColor: Color,
) {
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(containerColor)
            .padding(horizontal = 10.dp, vertical = 4.5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(dotColor),
        )
        Text(
            text = text,
            style = COUITheme.textStyles.bodyXS,
            color = textColor,
            maxLines = 1,
        )
    }
}

@Composable
private fun StatDivider() {
    Box(
        modifier = Modifier
            .width(0.5.dp)
            .height(28.dp)
            .background(COUITheme.colorScheme.divider.copy(alpha = 0.65f)),
    )
}

@Composable
private fun StatColumn(
    label: String,
    value: String,
    valueColor: Color,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = COUITheme.colorScheme
    val shape = RoundedCornerShape(14.dp)
    val tileBg = if (selected) {
        colors.primary.copy(alpha = if (colors.isDark) 0.16f else 0.10f)
    } else {
        subtleSurfaceColor(darkAlpha = 0.048f, lightAlpha = 0.036f)
    }
    Column(
        modifier = modifier
            .clip(shape)
            .background(tileBg)
            .then(
                if (selected) {
                    Modifier.border(
                        width = 1.dp,
                        color = colors.primary.copy(alpha = if (colors.isDark) 0.38f else 0.30f),
                        shape = shape,
                    )
                } else {
                    Modifier
                },
            )
            .clickable(onClick = onClick)
            .padding(top = 11.dp, bottom = 9.dp, start = 8.dp, end = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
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
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            color = if (selected) colors.primary else colors.labelSecondary,
            maxLines = 1,
        )
        Spacer(Modifier.height(5.dp))
        Box(
            modifier = Modifier
                .width(18.dp)
                .height(2.5.dp)
                .clip(CircleShape)
                .background(if (selected) colors.primary else Color.Transparent),
        )
    }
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
) {
    val colors = COUITheme.colorScheme
    val (badgeText, badgeBg, badgeFg) = when (proj.status) {
        "synced" -> Triple("已同步", colors.success.copy(alpha = 0.14f), colors.success)
        "local_ahead" -> Triple("本机较新", colors.primary.copy(alpha = 0.14f), colors.primary)
        "remote_ahead" -> Triple("对端较新", colors.orange.copy(alpha = 0.14f), colors.orange)
        "pending_apply" -> Triple("待退出应用", colors.orange.copy(alpha = 0.14f), colors.orange)
        "local_only" -> Triple("仅本机", subtleSurfaceColor(darkAlpha = 0.10f, lightAlpha = 0.065f), colors.labelSecondary)
        "remote_only" -> Triple("同步仓新项目", colors.primary.copy(alpha = 0.14f), colors.primary)
        "conflict" -> Triple("双端冲突", colors.error.copy(alpha = 0.14f), colors.error)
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
        modifier = Modifier
            .padding(horizontal = 16.dp)
            .padding(bottom = if (compactMode) 6.dp else 10.dp),
        colors = CardDefaults.defaultColors(color = cardBg),
        onClick = {
            when {
                selectionMode -> onToggleSelect()
                proj.status == "conflict" -> onOpenConflict()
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
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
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
                    if (proj.status == "conflict") {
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
                        if (proj.hasLocal && proj.status == "local_ahead") {
                            TextButton(
                                text = "推送更新",
                                onClick = onPush,
                                enabled = !busy && !pixcakeRunning,
                                colors = ButtonDefaults.textButtonColorsPrimary(),
                                minHeight = 32.dp,
                                insideMargin = PaddingValues(horizontal = 14.dp, vertical = 5.dp),
                            )
                        }
                        if (proj.hasRemote && (proj.status == "remote_ahead" || proj.status == "remote_only" || !proj.lastError.isNullOrBlank())) {
                            if (proj.hasLocal && proj.status == "local_ahead") Spacer(Modifier.width(8.dp))
                            TextButton(
                                text = if (proj.hasLocal) "拉取更新" else "导入本机",
                                onClick = onPull,
                                enabled = !busy && !pixcakeRunning,
                                colors = if (proj.status == "remote_ahead" || proj.status == "remote_only") {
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
                        .clickable { errorsOnly = !errorsOnly }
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

@Composable
private fun SettingsPage(
    status: DaemonStatusSnapshot,
    localCfg: LocalConfig,
    hubCfg: HubConfig,
    mappingChecks: Map<String, MappingCheckResult>,
    pendingQuickMapPrefix: String?,
    onConsumeQuickMapPrefix: () -> Unit,
    onPickFolder: (title: String, defaultPath: String?, onPicked: (String) -> Unit) -> Unit,
    onSave: (LocalConfig, HubConfig) -> Unit,
    onAutoDetectMappings: () -> Unit,
) {
    var editingPathKind by remember { mutableStateOf<String?>(null) }
    var editingPathText by remember { mutableStateOf("") }
    var showAddMapping by remember { mutableStateOf(false) }
    var newMapLabel by remember { mutableStateOf("") }
    var newMapWin by remember { mutableStateOf("") }
    var newMapMac by remember { mutableStateOf("") }

    fun openQuickMapDialog(pref: String) {
        val trimmed = pref.trim()
        val isWin = trimmed.length >= 2 && trimmed[1] == ':'
        if (isWin) {
            val drive = trimmed.trimEnd('/', '\\')
            newMapLabel = "磁盘 $drive"
            newMapWin = trimmed
            newMapMac = ""
        } else {
            val volName = trimmed.trimEnd('/').substringAfterLast('/').ifBlank { "共享卷" }
            newMapLabel = volName
            newMapWin = ""
            newMapMac = trimmed
        }
        showAddMapping = true
    }

    LaunchedEffect(pendingQuickMapPrefix) {
        val pref = pendingQuickMapPrefix ?: return@LaunchedEffect
        openQuickMapDialog(pref)
        onConsumeQuickMapPrefix()
    }

    val colors = COUITheme.colorScheme
    val isWindowsHost = status.currentOs == "windows"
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
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextField(
                        value = editingPathText,
                        onValueChange = { editingPathText = it },
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    IconButton(
                        onClick = {
                            val title = when (editingPathKind) {
                                "hub" -> "选择 Sync Hub 同步仓目录"
                                "data" -> "选择像素蛋糕数据目录"
                                "workspace" -> "选择像素蛋糕自定义工作区"
                                else -> "选择文件夹"
                            }
                            onPickFolder(title, editingPathText.ifBlank { null }) { picked ->
                                editingPathText = picked
                            }
                        },
                    ) {
                        Icon(COUIIcons.Folder, contentDescription = "选择文件夹", tint = colors.primary)
                    }
                }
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
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextField(
                            value = newMapWin,
                            onValueChange = { newMapWin = it },
                            label = "Windows 路径前缀（如 V:/）",
                            modifier = Modifier.weight(1f),
                        )
                        if (isWindowsHost) {
                            Spacer(Modifier.width(8.dp))
                            IconButton(
                                onClick = {
                                    onPickFolder("选择 Windows 盘符或目录", newMapWin.ifBlank { null }) { picked ->
                                        newMapWin = picked.replace('\\', '/')
                                    }
                                },
                            ) {
                                Icon(COUIIcons.Folder, contentDescription = "选择文件夹", tint = colors.primary)
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextField(
                            value = newMapMac,
                            onValueChange = { newMapMac = it },
                            label = "macOS 路径前缀（如 /Volumes/3T-1）",
                            modifier = Modifier.weight(1f),
                        )
                        if (!isWindowsHost) {
                            Spacer(Modifier.width(8.dp))
                            IconButton(
                                onClick = {
                                    onPickFolder(
                                        "选择 macOS 挂载卷或目录",
                                        newMapMac.ifBlank { "/Volumes" },
                                    ) { picked ->
                                        newMapMac = picked
                                    }
                                },
                            ) {
                                Icon(COUIIcons.Folder, contentDescription = "选择文件夹", tint = colors.primary)
                            }
                        }
                    }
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
        if (status.unmappedPrefixes.isNotEmpty()) {
            item(key = "settings_unmapped_drives") {
                UnmappedDriveCard(
                    prefixes = status.unmappedPrefixes,
                    onQuickAddMapping = { pref -> openQuickMapDialog(pref) },
                )
            }
        }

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
                            endActions = {
                                TextButton(
                                    text = "选择文件夹",
                                    onClick = {
                                        onPickFolder(
                                            "选择 Sync Hub 同步仓目录",
                                            localCfg.syncHubDir.ifBlank { null },
                                        ) { picked ->
                                            onSave(localCfg.copy(syncHubDir = picked), hubCfg)
                                        }
                                    },
                                    colors = ButtonDefaults.textButtonColors(),
                                    minHeight = 32.dp,
                                    insideMargin = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                )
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
                            endActions = {
                                TextButton(
                                    text = "选择文件夹",
                                    onClick = {
                                        onPickFolder(
                                            "选择像素蛋糕数据目录",
                                            localCfg.pixcakeDataDir.ifBlank { null },
                                        ) { picked ->
                                            onSave(localCfg.copy(pixcakeDataDir = picked), hubCfg)
                                        }
                                    },
                                    colors = ButtonDefaults.textButtonColors(),
                                    minHeight = 32.dp,
                                    insideMargin = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                )
                            },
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
                            endActions = {
                                TextButton(
                                    text = "选择文件夹",
                                    onClick = {
                                        onPickFolder(
                                            "选择像素蛋糕自定义工作区",
                                            localCfg.pixcakeWorkspaceDir ?: localCfg.pixcakeDataDir.ifBlank { null },
                                        ) { picked ->
                                            onSave(localCfg.copy(pixcakeWorkspaceDir = picked), hubCfg)
                                        }
                                    },
                                    colors = ButtonDefaults.textButtonColors(),
                                    minHeight = 32.dp,
                                    insideMargin = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                )
                            },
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
                            title = "同步仓与回滚空间占用",
                            summary = "Sync Hub：${formatBytes(status.storageStats.hubBytes)} · 本地备份：${formatBytes(status.storageStats.backupBytes)}（${status.storageStats.backupCount} 份）",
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
