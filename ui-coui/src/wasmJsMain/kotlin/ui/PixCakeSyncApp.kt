package ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import bridge.TauriBridge
import io.github.suqi8.coui.kmp.basic.FloatingEditToolbar
import io.github.suqi8.coui.kmp.basic.FloatingEditToolbarItem
import io.github.suqi8.coui.kmp.basic.FloatingNavigationBar
import io.github.suqi8.coui.kmp.basic.FloatingNavigationBarItem
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.Scaffold
import io.github.suqi8.coui.kmp.basic.SnackbarHost
import io.github.suqi8.coui.kmp.basic.SnackbarHostState
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.blur.MaterialBlurDefaults
import io.github.suqi8.coui.kmp.blur.layerBackdrop
import io.github.suqi8.coui.kmp.effect.LocalMaterialBackdrop
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Backup
import io.github.suqi8.coui.kmp.icon.extended.Download
import io.github.suqi8.coui.kmp.icon.extended.Ok
import io.github.suqi8.coui.kmp.icon.extended.Pause
import io.github.suqi8.coui.kmp.icon.extended.Photos
import io.github.suqi8.coui.kmp.icon.extended.Recent
import io.github.suqi8.coui.kmp.icon.extended.Refresh
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.icon.extended.UploadCloud
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.layout.DialogDefaults
import io.github.suqi8.coui.kmp.overlay.OverlayDialog
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.theme.ColorSchemeMode
import io.github.suqi8.coui.kmp.theme.TextStyles
import io.github.suqi8.coui.kmp.theme.ThemeController
import io.github.suqi8.coui.kmp.theme.defaultTextStyles
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import model.DaemonStatusSnapshot
import model.HubConfig
import model.LocalConfig
import model.MappingCheckResult
import model.MountedVolumeInfo
import model.SyncProgressEvent
import model.SyncStatusCode

private enum class AppTab(val label: String, val icon: ImageVector) {
    Projects("项目", COUIIcons.Photos),
    Activity("动态", COUIIcons.Recent),
    Backups("回滚", COUIIcons.Backup),
    Settings("设置", COUIIcons.Settings),
}

private enum class BatchConfirmAction {
    Push,
    Pull,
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
    val initialThemeMode = remember {
        TauriBridge.getPref("theme_mode")
            .takeIf { it == "light" || it == "dark" || it == "system" }
            ?: "system"
    }
    var status by remember { mutableStateOf(DaemonStatusSnapshot()) }
    var localCfg by remember { mutableStateOf(LocalConfig(themeMode = initialThemeMode)) }
    var hubCfg by remember { mutableStateOf(HubConfig()) }
    var mappingChecks by remember { mutableStateOf<Map<String, MappingCheckResult>>(emptyMap()) }
    var mountedVolumes by remember { mutableStateOf<List<MountedVolumeInfo>>(emptyList()) }
    var reduceBlur by remember { mutableStateOf(TauriBridge.getPref("reduce_blur") == "1") }
    var busy by remember { mutableStateOf(false) }
    var errorBanner by remember { mutableStateOf<String?>(null) }
    var selectionMode by remember { mutableStateOf(false) }
    var selectedKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    var syncProgress by remember { mutableStateOf<SyncProgressEvent?>(null) }
    var pendingQuickMapPrefix by remember { mutableStateOf<String?>(null) }
    var searchFocusTick by remember { mutableStateOf(0) }
    var escapeTick by remember { mutableStateOf(0) }
    var selectAllTick by remember { mutableStateOf(0) }
    var documentVisible by remember { mutableStateOf(TauriBridge.isDocumentVisible()) }
    var projectsOverlayOpen by remember { mutableStateOf(false) }
    var settingsOverlayOpen by remember { mutableStateOf(false) }
    var activityOverlayOpen by remember { mutableStateOf(false) }
    var backupsOverlayOpen by remember { mutableStateOf(false) }
    var batchConfirmAction by remember { mutableStateOf<BatchConfirmAction?>(null) }

    fun isAnyPageOverlayOpen(): Boolean =
        projectsOverlayOpen || settingsOverlayOpen || activityOverlayOpen || backupsOverlayOpen

    fun isAnyOverlayOpen(): Boolean = isAnyPageOverlayOpen() || batchConfirmAction != null

    LaunchedEffect(localCfg.themeMode) {
        TauriBridge.setPref("theme_mode", localCfg.themeMode)
    }

    val pagerState = rememberPagerState(pageCount = { AppTab.entries.size })
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val configWriteMutex = remember { Mutex() }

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

    fun copyToClipboard(text: String, label: String) {
        scope.launch {
            if (TauriBridge.copyText(text)) {
                snackbarHostState.showSnackbar("已复制$label")
            } else {
                snackbarHostState.showSnackbar("复制失败")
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
        selectedProjects.filter {
            it.hasLocal &&
                it.status != SyncStatusCode.MISSING_LOCAL_DB &&
                it.status != SyncStatusCode.CONFLICT
        }
    }
    val pullableSelected = remember(selectedProjects) {
        selectedProjects.filter { it.hasRemote && it.status != SyncStatusCode.CONFLICT }
    }

    suspend fun refreshAll(clearCoverFailures: Boolean = false) {
        if (clearCoverFailures) {
            clearCoverFailedCache()
        }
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
        TauriBridge.listMountedVolumes()
            .onSuccess { mountedVolumes = it }
    }

    fun triggerSync() {
        if (busy) return
        scope.launch {
            busy = true
            clearCoverFailedCache()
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

    // Listen to backend state-changed events (tray toggle_pause, background sync cycle, process flip)
    // so localCfg and status always stay in sync without waiting for polling.
    DisposableEffect(Unit) {
        val stateId = TauriBridge.listenStateChanged {
            if (!busy) {
                scope.launch { refreshAll() }
            }
        }
        val visId = TauriBridge.listenVisibility { visible ->
            documentVisible = visible
            if (visible && !busy) {
                scope.launch { refreshAll(clearCoverFailures = true) }
            }
        }
        onDispose {
            TauriBridge.unlistenStateChanged(stateId)
            TauriBridge.unlistenVisibility(visId)
        }
    }

    DisposableEffect(Unit) {
        val shortcutId = TauriBridge.listenShortcuts { action ->
            when (action) {
                "focus_search" -> {
                    if (!isAnyOverlayOpen()) {
                        scope.launch { pagerState.animateScrollToPage(AppTab.Projects.ordinal) }
                        searchFocusTick += 1
                    }
                }
                "select_all" -> {
                    if (pagerState.currentPage == AppTab.Projects.ordinal && !isAnyOverlayOpen()) {
                        selectAllTick += 1
                    }
                }
                "sync_now" -> triggerSync()
                "open_settings" -> {
                    scope.launch { pagerState.animateScrollToPage(AppTab.Settings.ordinal) }
                }
                "hide_window" -> {
                    scope.launch { TauriBridge.hideMainWindow() }
                }
                "escape" -> {
                    when {
                        batchConfirmAction != null -> {
                            batchConfirmAction = null
                        }
                        isAnyPageOverlayOpen() -> {
                            escapeTick += 1
                        }
                        selectionMode -> {
                            exitSelectionMode()
                        }
                        else -> {
                            escapeTick += 1
                        }
                    }
                }
            }
        }
        onDispose {
            TauriBridge.unlistenShortcuts(shortcutId)
        }
    }

    val projectsListState = rememberLazyListState()

    // Fallback polling runs ONLY while the window is visible (paused when minimized to tray).
    LaunchedEffect(Unit) {
        refreshAll()
        while (true) {
            delay(8000)
            if (documentVisible && !busy && !projectsListState.isScrollInProgress) {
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
        CompositionLocalProvider(
            LocalCouiBlurEnabled provides !reduceBlur,
            LocalIsMacOs provides (status.currentOs == "macos"),
        ) {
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
                    val selectionHint = when {
                        !selectionMode -> null
                        status.pixcakeRunning -> "像素蛋糕运行中，无法执行推送或拉取"
                        selectedProjects.isNotEmpty() && pushableSelected.isEmpty() && pullableSelected.isEmpty() ->
                            "已选 ${selectedProjects.size} 项均不可批量推送或拉取（冲突项需单独处理）"
                        selectedProjects.isNotEmpty() &&
                            (pushableSelected.size < selectedProjects.size || pullableSelected.size < selectedProjects.size) ->
                            "已选 ${selectedProjects.size} 项 · 可推送 ${pushableSelected.size} 项 · 可拉取 ${pullableSelected.size} 项"
                        else -> null
                    }
                    AnimatedVisibility(visible = selectionHint != null) {
                        selectionHint?.let { hint ->
                            val colors = COUITheme.colorScheme
                            val warnColor = if (status.pixcakeRunning) colors.orange else colors.labelSecondary
                            Box(
                                modifier = Modifier
                                    .padding(horizontal = 16.dp)
                                    .padding(bottom = 8.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (status.pixcakeRunning) {
                                            colors.orange.copy(alpha = if (colors.isDark) 0.18f else 0.12f)
                                        } else {
                                            colors.cardBackground.copy(alpha = 0.92f)
                                        },
                                    )
                                    .padding(horizontal = 14.dp, vertical = 6.dp),
                            ) {
                                Text(
                                    text = hint,
                                    style = COUITheme.textStyles.bodyXS,
                                    color = warnColor,
                                    maxLines = 1,
                                )
                            }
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
                                        val colors = COUITheme.colorScheme
                                        IconButton(
                                            onClick = { triggerSync() },
                                            enabled = !busy,
                                            backgroundColor = if (busy) {
                                                colors.primary.copy(alpha = 0.72f)
                                            } else {
                                                colors.primary
                                            },
                                            cornerRadius = 28.dp,
                                            minWidth = 56.dp,
                                            minHeight = 56.dp,
                                        ) {
                                            val iconModifier = if (busy) {
                                                val transition = rememberInfiniteTransition()
                                                val rotation by transition.animateFloat(
                                                    initialValue = 0f,
                                                    targetValue = 360f,
                                                    animationSpec = infiniteRepeatable(
                                                        animation = tween(durationMillis = 900, easing = LinearEasing),
                                                        repeatMode = RepeatMode.Restart,
                                                    ),
                                                )
                                                Modifier.graphicsLayer { rotationZ = rotation }
                                            } else {
                                                Modifier
                                            }
                                            Icon(
                                                imageVector = COUIIcons.Refresh,
                                                contentDescription = if (busy) "正在同步" else "立即同步",
                                                tint = colors.labelOnColor,
                                                modifier = iconModifier,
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
                                        val refs = selectedProjects.map { it.account to it.projectId }
                                        if (refs.isEmpty() || busy) return@FloatingEditToolbarItem
                                        scope.launch {
                                            busy = true
                                            configWriteMutex.withLock {
                                                TauriBridge.batchSetProjectAutoSync(refs, true)
                                                    .onSuccess {
                                                        status = it
                                                        exitSelectionMode()
                                                        snackbarHostState.showSnackbar("已批量开启 ${refs.size} 个项目的自动同步")
                                                    }
                                                    .onFailure { snackbarHostState.showSnackbar("批量设置失败：${it.message}") }
                                            }
                                            busy = false
                                        }
                                    },
                                    icon = COUIIcons.Ok,
                                    label = "开启自动",
                                    enabled = !busy && selectedProjects.isNotEmpty(),
                                )
                                FloatingEditToolbarItem(
                                    onClick = {
                                        val refs = selectedProjects.map { it.account to it.projectId }
                                        if (refs.isEmpty() || busy) return@FloatingEditToolbarItem
                                        scope.launch {
                                            busy = true
                                            configWriteMutex.withLock {
                                                TauriBridge.batchSetProjectAutoSync(refs, false)
                                                    .onSuccess {
                                                        status = it
                                                        exitSelectionMode()
                                                        snackbarHostState.showSnackbar("已批量关闭 ${refs.size} 个项目的自动同步")
                                                    }
                                                    .onFailure { snackbarHostState.showSnackbar("批量设置失败：${it.message}") }
                                            }
                                            busy = false
                                        }
                                    },
                                    icon = COUIIcons.Pause,
                                    label = "关闭自动",
                                    enabled = !busy && selectedProjects.isNotEmpty(),
                                )
                                FloatingEditToolbarItem(
                                    onClick = {
                                        if (busy || status.pixcakeRunning || pushableSelected.isEmpty()) {
                                            return@FloatingEditToolbarItem
                                        }
                                        batchConfirmAction = BatchConfirmAction.Push
                                    },
                                    icon = COUIIcons.UploadCloud,
                                    label = if (pushableSelected.isNotEmpty()) {
                                        "推送 (${pushableSelected.size})"
                                    } else {
                                        "批量推送"
                                    },
                                    enabled = !busy && !status.pixcakeRunning && pushableSelected.isNotEmpty(),
                                )
                                FloatingEditToolbarItem(
                                    onClick = {
                                        if (busy || status.pixcakeRunning || pullableSelected.isEmpty()) {
                                            return@FloatingEditToolbarItem
                                        }
                                        batchConfirmAction = BatchConfirmAction.Pull
                                    },
                                    icon = COUIIcons.Download,
                                    label = if (pullableSelected.isNotEmpty()) {
                                        "拉取 (${pullableSelected.size})"
                                    } else {
                                        "批量拉取"
                                    },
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
                    LocalPageBackdrop provides shellBackdrop,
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
                                syncHubDir = localCfg.syncHubDir,
                                mappingsCount = hubCfg.mappings.size,
                                selectionMode = selectionMode,
                                selectedKeys = selectedKeys,
                                searchFocusTick = searchFocusTick,
                                escapeTick = escapeTick,
                                selectAllTick = selectAllTick,
                                listState = projectsListState,
                                onOverlayOpenChanged = { projectsOverlayOpen = it },
                                onEnterSelection = { initialKey ->
                                    selectionMode = true
                                    selectedKeys = if (initialKey != null) setOf(initialKey) else emptySet()
                                },
                                onExitSelection = { exitSelectionMode() },
                                onToggleSelect = { key ->
                                    selectedKeys = if (key in selectedKeys) selectedKeys - key else selectedKeys + key
                                },
                                onSelectKeys = { keys ->
                                    selectedKeys = keys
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
                                        configWriteMutex.withLock {
                                            TauriBridge.setAutoSyncPaused(!status.autoSyncPaused)
                                                .onSuccess {
                                                    status = it
                                                    localCfg = localCfg.copy(autoSyncPaused = it.autoSyncPaused)
                                                    snackbarHostState.showSnackbar(
                                                        if (it.autoSyncPaused) "已暂停后台自动同步" else "已恢复后台自动同步",
                                                    )
                                                }
                                                .onFailure {
                                                    snackbarHostState.showSnackbar("切换暂停状态失败：${it.message}")
                                                }
                                        }
                                    }
                                },
                                onToggleAutoSync = { account, pid, enabled ->
                                    scope.launch {
                                        configWriteMutex.withLock {
                                            TauriBridge.setProjectAutoSync(account, pid, enabled)
                                                .onSuccess { status = it }
                                                .onFailure { snackbarHostState.showSnackbar("保存失败：${it.message}") }
                                        }
                                    }
                                },
                                onPush = { proj, force ->
                                    scope.launch {
                                        busy = true
                                        TauriBridge.pushProject(proj.account, proj.projectId, force)
                                            .onSuccess { msg ->
                                                snackbarHostState.showSnackbar(msg)
                                                refreshAll(clearCoverFailures = true)
                                            }
                                            .onFailure {
                                                snackbarHostState.showSnackbar("推送失败：${it.message}")
                                                refreshAll()
                                            }
                                        syncProgress = null
                                        busy = false
                                    }
                                },
                                onPull = { proj, force, allowMissing ->
                                    scope.launch {
                                        busy = true
                                        TauriBridge.pullProject(proj.account, proj.projectId, force, allowMissing)
                                            .onSuccess { msg ->
                                                snackbarHostState.showSnackbar(msg)
                                                refreshAll(clearCoverFailures = true)
                                            }
                                            .onFailure {
                                                snackbarHostState.showSnackbar("拉取失败：${it.message}")
                                                refreshAll()
                                            }
                                        syncProgress = null
                                        busy = false
                                    }
                                },
                                onResolveConflict = { proj, resolution ->
                                    scope.launch {
                                        busy = true
                                        TauriBridge.resolveConflict(proj.account, proj.projectId, resolution)
                                            .onSuccess { msg ->
                                                snackbarHostState.showSnackbar(msg)
                                                refreshAll(clearCoverFailures = true)
                                            }
                                            .onFailure {
                                                snackbarHostState.showSnackbar("处理冲突失败：${it.message}")
                                                refreshAll()
                                            }
                                        syncProgress = null
                                        busy = false
                                    }
                                },
                                onRestoreRevision = { proj, revId, allowMissing ->
                                    scope.launch {
                                        busy = true
                                        TauriBridge.restoreProjectRevision(
                                            proj.account,
                                            proj.projectId,
                                            revId,
                                            allowMissing,
                                        )
                                            .onSuccess { msg ->
                                                snackbarHostState.showSnackbar(msg)
                                                refreshAll(clearCoverFailures = true)
                                            }
                                            .onFailure {
                                                snackbarHostState.showSnackbar("恢复历史版本失败：${it.message}")
                                                refreshAll()
                                            }
                                        syncProgress = null
                                        busy = false
                                    }
                                },
                                onQuickAddMapping = { prefix -> openQuickAddMapping(prefix) },
                                onNavigateSettings = {
                                    scope.launch { pagerState.animateScrollToPage(AppTab.Settings.ordinal) }
                                },
                                onOpenPath = { path ->
                                    scope.launch {
                                        TauriBridge.openPathInFinder(path)
                                            .onFailure { snackbarHostState.showSnackbar("打开目录失败：${it.message}") }
                                    }
                                },
                                onCopyText = { text, label -> copyToClipboard(text, label) },
                            )

                            AppTab.Activity -> ActivityPage(
                                status = status,
                                busy = busy,
                                escapeTick = escapeTick,
                                onOverlayOpenChanged = { activityOverlayOpen = it },
                                onSyncNow = { triggerSync() },
                                onClearLogs = {
                                    scope.launch {
                                        TauriBridge.clearLogs()
                                            .onSuccess {
                                                status = it
                                                snackbarHostState.showSnackbar("已清空本地同步日志")
                                            }
                                            .onFailure {
                                                snackbarHostState.showSnackbar("清空日志失败：${it.message}")
                                            }
                                    }
                                },
                                onOpenLogFolder = {
                                    scope.launch {
                                        TauriBridge.openLogFolder()
                                            .onFailure { snackbarHostState.showSnackbar("打开日志目录失败：${it.message}") }
                                    }
                                },
                                onCopyText = { text, label -> copyToClipboard(text, label) },
                            )

                            AppTab.Backups -> BackupsPage(
                                backups = status.backups,
                                storageStats = status.storageStats,
                                pixcakeRunning = status.pixcakeRunning,
                                busy = busy,
                                escapeTick = escapeTick,
                                onOverlayOpenChanged = { backupsOverlayOpen = it },
                                onRollback = { item ->
                                    scope.launch {
                                        busy = true
                                        TauriBridge.rollbackBackup(item.journalDir)
                                            .onSuccess { msg ->
                                                snackbarHostState.showSnackbar(msg)
                                                refreshAll(clearCoverFailures = true)
                                            }
                                            .onFailure { snackbarHostState.showSnackbar("回滚失败：${it.message}") }
                                        syncProgress = null
                                        busy = false
                                    }
                                },
                                onPruneBackups = { keepPerProject ->
                                    scope.launch {
                                        busy = true
                                        TauriBridge.pruneBackups(keepPerProject)
                                            .onSuccess { removed ->
                                                snackbarHostState.showSnackbar("已清理 $removed 份旧备份")
                                                refreshAll()
                                            }
                                            .onFailure { snackbarHostState.showSnackbar("清理备份失败：${it.message}") }
                                        busy = false
                                    }
                                },
                                onCopyText = { text, label -> copyToClipboard(text, label) },
                            )

                            AppTab.Settings -> SettingsPage(
                                status = status,
                                localCfg = localCfg,
                                hubCfg = hubCfg,
                                mappingChecks = mappingChecks,
                                mountedVolumes = mountedVolumes,
                                reduceBlur = reduceBlur,
                                busy = busy,
                                escapeTick = escapeTick,
                                pendingQuickMapPrefix = pendingQuickMapPrefix,
                                onConsumeQuickMapPrefix = { pendingQuickMapPrefix = null },
                                onOverlayOpenChanged = { settingsOverlayOpen = it },
                                onToggleReduceBlur = { enabled ->
                                    reduceBlur = enabled
                                    TauriBridge.setPref("reduce_blur", if (enabled) "1" else "0")
                                },
                                onPickFolder = { title, defaultPath, onPicked ->
                                    pickFolder(title, defaultPath, onPicked)
                                },
                                onSave = { newLocal, newHub ->
                                    scope.launch {
                                        configWriteMutex.withLock {
                                            TauriBridge.saveConfigs(newLocal, newHub)
                                                .onSuccess { saved ->
                                                    localCfg = saved.local
                                                    hubCfg = saved.hub
                                                    refreshAll(clearCoverFailures = true)
                                                    snackbarHostState.showSnackbar("配置已保存并同步到 Sync Hub")
                                                }
                                                .onFailure { snackbarHostState.showSnackbar("保存失败：${it.message}") }
                                        }
                                    }
                                },
                                onAutoDetectMappings = {
                                    scope.launch {
                                        configWriteMutex.withLock {
                                            TauriBridge.autoDetectDefaultMappings()
                                                .onSuccess { saved ->
                                                    localCfg = saved.local
                                                    hubCfg = saved.hub
                                                    refreshAll(clearCoverFailures = true)
                                                    snackbarHostState.showSnackbar("已完成共享卷路径探测")
                                                }
                                                .onFailure { snackbarHostState.showSnackbar("自动探测失败：${it.message}") }
                                        }
                                    }
                                },
                                onShowMessage = { msg ->
                                    scope.launch { snackbarHostState.showSnackbar(msg) }
                                },
                            )
                        }
                    }
                }
            }
        }

        CompositionLocalProvider(LocalPageBackdrop provides shellBackdrop) {
            val pendingBatch = batchConfirmAction
            val batchTargets = when (pendingBatch) {
                BatchConfirmAction.Push -> pushableSelected
                BatchConfirmAction.Pull -> pullableSelected
                null -> emptyList()
            }
            LaunchedEffect(pendingBatch, batchTargets.size) {
                if (pendingBatch != null && batchTargets.isEmpty()) {
                    batchConfirmAction = null
                }
            }
            val skippedCount = (selectedProjects.size - batchTargets.size).coerceAtLeast(0)
            val blur = panelBlur(MaterialBlurDefaults::dialog)
            val confirmTitle = when (pendingBatch) {
                BatchConfirmAction.Push -> "确认批量推送 ${batchTargets.size} 个项目？"
                BatchConfirmAction.Pull -> "确认批量拉取 ${batchTargets.size} 个项目？"
                null -> ""
            }
            val confirmSummary = when (pendingBatch) {
                BatchConfirmAction.Push -> buildString {
                    append("将把所选 ${batchTargets.size} 个本地项目推送到 Sync Hub 并更新远端最新版本。")
                    if (skippedCount > 0) {
                        append("已自动跳过 $skippedCount 个不可推送的项目（无本地数据或存在冲突）。")
                    }
                }
                BatchConfirmAction.Pull -> buildString {
                    append("将从 Sync Hub 拉取 ${batchTargets.size} 个项目的远端版本并覆盖本地项目数据库（入库前会自动创建可回滚备份）。")
                    if (skippedCount > 0) {
                        append("已自动跳过 $skippedCount 个不可拉取的项目（无远端版本或存在冲突）。")
                    }
                }
                null -> ""
            }
            OverlayDialog(
                show = pendingBatch != null && batchTargets.isNotEmpty(),
                title = confirmTitle,
                summary = confirmSummary,
                backgroundModifier = blur?.backgroundModifier ?: Modifier,
                backgroundColor = blur?.backgroundColor ?: DialogDefaults.backgroundColor(),
                materialStroke = blur != null,
                onDismissRequest = { batchConfirmAction = null },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction("取消", onClick = { batchConfirmAction = null }),
                    positive = DialogButtonBarAction(
                        text = if (pendingBatch == BatchConfirmAction.Push) "确认推送" else "确认拉取",
                        recommended = true,
                        onClick = {
                            val action = pendingBatch ?: return@DialogButtonBarAction
                            val refs = batchTargets.map { Triple(it.account, it.projectId, it.name) }
                            batchConfirmAction = null
                            if (refs.isEmpty() || busy) return@DialogButtonBarAction
                            scope.launch {
                                busy = true
                                if (action == BatchConfirmAction.Push) {
                                    TauriBridge.batchPushProjects(refs)
                                        .onSuccess { msg ->
                                            exitSelectionMode()
                                            snackbarHostState.showSnackbar(msg)
                                            refreshAll(clearCoverFailures = true)
                                        }
                                        .onFailure {
                                            snackbarHostState.showSnackbar("批量推送失败：${it.message}")
                                            refreshAll()
                                        }
                                } else {
                                    TauriBridge.batchPullProjects(refs)
                                        .onSuccess { msg ->
                                            exitSelectionMode()
                                            snackbarHostState.showSnackbar(msg)
                                            refreshAll(clearCoverFailures = true)
                                        }
                                        .onFailure {
                                            snackbarHostState.showSnackbar("批量拉取失败：${it.message}")
                                            refreshAll()
                                        }
                                }
                                syncProgress = null
                                busy = false
                            }
                        },
                    ),
                )
            }
        }
        }
    }
}
