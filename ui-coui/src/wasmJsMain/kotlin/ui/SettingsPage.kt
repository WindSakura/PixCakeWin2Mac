package ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.TagView
import io.github.suqi8.coui.kmp.basic.TagViewDefaults
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TextButton
import io.github.suqi8.coui.kmp.basic.TextField
import io.github.suqi8.coui.kmp.blur.MaterialBlurDefaults
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Add
import io.github.suqi8.coui.kmp.icon.extended.Delete
import io.github.suqi8.coui.kmp.icon.extended.Folder
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.layout.DialogDefaults
import io.github.suqi8.coui.kmp.overlay.OverlayDialog
import io.github.suqi8.coui.kmp.preference.OverlayDropdownPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.preference.SwitchPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import model.DaemonStatusSnapshot
import model.HubConfig
import model.LocalConfig
import model.MappingCheckResult
import model.MountedVolumeInfo
import model.PathMappingRule

@Composable
internal fun SettingsPage(
    status: DaemonStatusSnapshot,
    localCfg: LocalConfig,
    hubCfg: HubConfig,
    mappingChecks: Map<String, MappingCheckResult>,
    mountedVolumes: List<MountedVolumeInfo>,
    reduceBlur: Boolean,
    busy: Boolean,
    escapeTick: Int,
    pendingQuickMapPrefix: String?,
    onConsumeQuickMapPrefix: () -> Unit,
    onOverlayOpenChanged: (Boolean) -> Unit,
    onToggleReduceBlur: (Boolean) -> Unit,
    onPickFolder: (title: String, defaultPath: String?, onPicked: (String) -> Unit) -> Unit,
    onSave: (LocalConfig, HubConfig) -> Unit,
    onAutoDetectMappings: () -> Unit,
    onShowMessage: (String) -> Unit,
) {
    var editingPathKind by remember { mutableStateOf<String?>(null) }
    var editingPathText by remember { mutableStateOf("") }
    var showMappingDialog by remember { mutableStateOf(false) }
    var editingRuleId by remember { mutableStateOf<String?>(null) }
    var newMapLabel by remember { mutableStateOf("") }
    var newMapWin by remember { mutableStateOf("") }
    var newMapMac by remember { mutableStateOf("") }
    var mappingError by remember { mutableStateOf<String?>(null) }
    var pendingDeleteRule by remember { mutableStateOf<PathMappingRule?>(null) }

    LaunchedEffect(editingPathKind, showMappingDialog, pendingDeleteRule) {
        onOverlayOpenChanged(editingPathKind != null || showMappingDialog || pendingDeleteRule != null)
    }
    DisposableEffect(Unit) {
        onDispose { onOverlayOpenChanged(false) }
    }

    LaunchedEffect(escapeTick) {
        if (escapeTick > 0) {
            when {
                pendingDeleteRule != null -> pendingDeleteRule = null
                showMappingDialog -> showMappingDialog = false
                editingPathKind != null -> editingPathKind = null
            }
        }
    }

    fun openAddMappingDialog(pref: String? = null) {
        editingRuleId = null
        mappingError = null
        if (pref.isNullOrBlank()) {
            newMapLabel = ""
            newMapWin = ""
            newMapMac = ""
        } else {
            val trimmed = pref.trim()
            if (looksLikeWindowsPrefix(trimmed)) {
                val normalized = trimmed.replace('\\', '/').trimEnd('/')
                newMapLabel = if (normalized.startsWith("//")) {
                    normalized.substringAfterLast('/').ifBlank { "网络共享" }
                } else {
                    "磁盘 $normalized"
                }
                newMapWin = trimmed
                newMapMac = ""
            } else {
                val volName = trimmed.trimEnd('/').substringAfterLast('/').ifBlank { "共享卷" }
                newMapLabel = volName
                newMapWin = ""
                newMapMac = trimmed
            }
        }
        showMappingDialog = true
    }

    fun openEditMappingDialog(rule: PathMappingRule) {
        editingRuleId = rule.id
        mappingError = null
        newMapLabel = rule.label
        newMapWin = rule.windowsPrefix
        newMapMac = rule.macPrefix
        showMappingDialog = true
    }

    LaunchedEffect(pendingQuickMapPrefix) {
        val pref = pendingQuickMapPrefix ?: return@LaunchedEffect
        openAddMappingDialog(pref)
        onConsumeQuickMapPrefix()
    }

    val colors = COUITheme.colorScheme
    val isWindowsHost = status.currentOs == "windows"
    val syncPolicyItems = listOf("退出像素蛋糕 + 定时轮询", "仅像素蛋糕退出时", "仅手动同步")
    val syncPolicyValues = listOf("poll_and_exit", "auto_on_exit", "manual_only")
    val selectedPolicyIdx = syncPolicyValues.indexOf(localCfg.syncPolicy).coerceAtLeast(0)

    val pollIntervalItems = listOf("10 秒", "20 秒（推荐）", "30 秒", "60 秒", "5 分钟")
    val pollIntervalValues = listOf(10L, 20L, 30L, 60L, 300L)
    val selectedPollIdx = pollIntervalValues
        .indices
        .minByOrNull { kotlin.math.abs(pollIntervalValues[it] - localCfg.pollIntervalSecs) }
        ?: 1

    val maxSnapsItems = listOf("3 份", "5 份（推荐）", "10 份", "20 份")
    val maxSnapsValues = listOf(3, 5, 10, 20)
    val selectedMaxSnapsIdx = maxSnapsValues
        .indices
        .minByOrNull { kotlin.math.abs(maxSnapsValues[it] - hubCfg.maxSnapshotsPerProject) }
        ?: 1

    val selectionModeItems = listOf("仅同步已勾选的项目", "同步全部本地项目")
    val selectionModeValues = listOf("selected_only", "all_local")
    val selectedModeIdx = selectionModeValues.indexOf(hubCfg.selectionMode).coerceAtLeast(0)

    val themeItems = listOf("跟随系统", "浅色", "深色")
    val themeValues = listOf("system", "light", "dark")
    val selectedThemeIdx = themeValues.indexOf(localCfg.themeMode).coerceAtLeast(0)

    CouiPage(
        title = "双系统设置",
        topBarStyle = CouiTopBarStyle.SettingsHome,
        wide = isWideWindow(),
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
                        enabled = !busy,
                    ) {
                        Icon(COUIIcons.Folder, contentDescription = "选择文件夹", tint = if (busy) colors.labelTertiary else colors.primary)
                    }
                }
                DialogButtonBar(
                    negative = DialogButtonBarAction("取消", onClick = { editingPathKind = null }),
                    positive = if (!busy) {
                        DialogButtonBarAction(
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
                        )
                    } else {
                        null
                    },
                )
            }

            OverlayDialog(
                show = showMappingDialog,
                title = if (editingRuleId != null) "编辑双向路径映射" else "新增双向路径映射",
                summary = "例如：Windows 前缀 V:/ 或 //NAS/Photos 对应 macOS 前缀 /Volumes/Photos",
                backgroundModifier = blur?.backgroundModifier ?: Modifier,
                backgroundColor = blur?.backgroundColor ?: DialogDefaults.backgroundColor(),
                materialStroke = blur != null,
                onDismissRequest = { showMappingDialog = false },
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(bottom = 16.dp)) {
                    TextField(
                        value = newMapLabel,
                        onValueChange = { newMapLabel = it },
                        label = "名称（如：原图盘 Photos）",
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextField(
                            value = newMapWin,
                            onValueChange = {
                                newMapWin = it
                                mappingError = null
                            },
                            label = "Windows 路径前缀（如 V:/ 或 //NAS/Photos）",
                            modifier = Modifier.weight(1f),
                        )
                        if (isWindowsHost) {
                            Spacer(Modifier.width(8.dp))
                            IconButton(
                                onClick = {
                                    onPickFolder("选择 Windows 盘符、目录或网络共享", newMapWin.ifBlank { null }) { picked ->
                                        newMapWin = picked.replace('\\', '/')
                                        mappingError = null
                                    }
                                },
                                enabled = !busy,
                            ) {
                                Icon(COUIIcons.Folder, contentDescription = "选择文件夹", tint = if (busy) colors.labelTertiary else colors.primary)
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextField(
                            value = newMapMac,
                            onValueChange = {
                                newMapMac = it
                                mappingError = null
                            },
                            label = "macOS 路径前缀（如 /Volumes/Photos）",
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
                                        mappingError = null
                                    }
                                },
                                enabled = !busy,
                            ) {
                                Icon(COUIIcons.Folder, contentDescription = "选择文件夹", tint = if (busy) colors.labelTertiary else colors.primary)
                            }
                        }
                    }
                    if (mountedVolumes.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = if (isWindowsHost) "快速选择本机已挂载盘符：" else "快速选择本机已挂载卷（/Volumes）：",
                                style = COUITheme.textStyles.bodyXS,
                                color = colors.labelSecondary,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                mountedVolumes.forEach { vol ->
                                    TextButton(
                                        text = vol.name,
                                        onClick = {
                                            if (isWindowsHost) {
                                                newMapWin = vol.path
                                            } else {
                                                newMapMac = vol.path
                                            }
                                            if (newMapLabel.isBlank()) {
                                                newMapLabel = vol.name
                                            }
                                            mappingError = null
                                        },
                                        colors = ButtonDefaults.textButtonColors(),
                                        minHeight = 28.dp,
                                        insideMargin = PaddingValues(horizontal = 10.dp, vertical = 3.dp),
                                    )
                                }
                            }
                        }
                    }
                    mappingError?.let { err ->
                        Text(
                            text = err,
                            style = COUITheme.textStyles.bodyXS,
                            color = colors.error,
                        )
                    }
                }
                DialogButtonBar(
                    negative = DialogButtonBarAction("取消", onClick = { showMappingDialog = false }),
                    positive = if (!busy) {
                        DialogButtonBarAction(
                            text = if (editingRuleId != null) "保存修改" else "添加并保存",
                            recommended = true,
                            onClick = {
                                val winTrim = newMapWin.trim()
                                val macTrim = newMapMac.trim()
                                when {
                                    !isValidWindowsPrefix(winTrim) -> {
                                        mappingError = "Windows 前缀格式无效，需以盘符或 UNC 路径开头（例如 V:/、D:/Photos 或 //NAS/Photos）"
                                    }
                                    !isValidMacPrefix(macTrim) -> {
                                        mappingError = "macOS 前缀格式无效，需以 / 开头（例如 /Volumes/Photos）"
                                    }
                                    else -> {
                                        val labelFinal = newMapLabel.trim().ifBlank { "$winTrim ⇄ $macTrim" }
                                        val updatedMappings = if (editingRuleId != null) {
                                            hubCfg.mappings.map { r ->
                                                if (r.id == editingRuleId) {
                                                    r.copy(
                                                        label = labelFinal,
                                                        windowsPrefix = winTrim,
                                                        macPrefix = macTrim,
                                                    )
                                                } else {
                                                    r
                                                }
                                            }
                                        } else {
                                            val rule = PathMappingRule(
                                                id = "map-${hubCfg.mappings.size + 1}-${winTrim.hashCode()}",
                                                label = labelFinal,
                                                windowsPrefix = winTrim,
                                                macPrefix = macTrim,
                                            )
                                            hubCfg.mappings + rule
                                        }
                                        onSave(localCfg, hubCfg.copy(mappings = updatedMappings))
                                        showMappingDialog = false
                                    }
                                }
                            },
                        )
                    } else {
                        null
                    },
                )
            }

            val deleteTarget = pendingDeleteRule
            OverlayDialog(
                show = deleteTarget != null,
                title = "确认删除路径映射？",
                summary = deleteTarget?.let { rule ->
                    "将删除映射规则「${rule.label}」（Windows：${rule.windowsPrefix} ⇄ macOS：${rule.macPrefix}），并同步更新双端共享的 hub-config.json。"
                } ?: "",
                backgroundModifier = blur?.backgroundModifier ?: Modifier,
                backgroundColor = blur?.backgroundColor ?: DialogDefaults.backgroundColor(),
                materialStroke = blur != null,
                onDismissRequest = { pendingDeleteRule = null },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction("取消", onClick = { pendingDeleteRule = null }),
                    positive = if (!busy) {
                        DialogButtonBarAction(
                            text = "确认删除",
                            recommended = true,
                            onClick = {
                                val target = pendingDeleteRule
                                pendingDeleteRule = null
                                if (target != null) {
                                    val next = hubCfg.mappings.filterNot { it.id == target.id }
                                    onSave(localCfg, hubCfg.copy(mappings = next))
                                }
                            },
                        )
                    } else {
                        null
                    },
                )
            }
        },
    ) {
        if (status.unmappedPrefixes.isNotEmpty()) {
            item(key = "settings_unmapped_drives") {
                UnmappedDriveCard(
                    prefixes = status.unmappedPrefixes,
                    onQuickAddMapping = { pref -> if (!busy) openAddMappingDialog(pref) },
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
                            enabled = !busy,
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
                                    enabled = !busy,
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
                            enabled = !busy,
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
                                    enabled = !busy,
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
                            enabled = !busy,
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
                                    enabled = !busy,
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
            PreferenceCategory(title = "双系统路径映射（点击规则可编辑，双端共享）")
            Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    hubCfg.mappings.forEach { rule ->
                        val check = mappingChecks[rule.id]
                        item {
                            BasicComponent(
                                title = rule.label,
                                summary = "${rule.windowsPrefix}  ⇄  ${rule.macPrefix}",
                                enabled = !busy,
                                onClick = { openEditMappingDialog(rule) },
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
                                            onClick = { pendingDeleteRule = rule },
                                            enabled = !busy,
                                        ) {
                                            Icon(
                                                COUIIcons.Delete,
                                                contentDescription = "删除映射规则",
                                                tint = if (busy) colors.labelTertiary else colors.error,
                                            )
                                        }
                                    }
                                },
                            )
                        }
                    }
                    item {
                        BasicComponent(
                            title = "添加映射规则",
                            summary = "配置 Windows 盘符 / UNC 共享与 macOS 挂载卷的对应关系",
                            enabled = !busy,
                            startAction = {
                                Icon(COUIIcons.Add, null, Modifier.size(24.dp), tint = if (busy) colors.labelTertiary else colors.primary)
                            },
                            onClick = { openAddMappingDialog(null) },
                        )
                    }
                    item {
                        BasicComponent(
                            title = "自动探测本机外置盘与共享卷",
                            summary = if (isWindowsHost) {
                                "按当前系统已挂载磁盘卷标自动推测 Win ⇄ Mac 路径映射"
                            } else {
                                "扫描 /Volumes 外置卷并打开快速配对弹窗（当前已检测到 ${mountedVolumes.size} 个卷）"
                            },
                            enabled = !busy,
                            onClick = {
                                if (isWindowsHost) {
                                    onAutoDetectMappings()
                                } else {
                                    val mappedMacs = hubCfg.mappings.map { it.macPrefix }.toSet()
                                    val candidate = mountedVolumes.firstOrNull { it.path !in mappedMacs }
                                        ?: mountedVolumes.firstOrNull()
                                    if (candidate != null) {
                                        openAddMappingDialog(candidate.path)
                                    } else {
                                        onShowMessage("当前未在 /Volumes 下检测到外置或共享挂载卷")
                                    }
                                }
                            },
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
                            enabled = !busy,
                            onSelectedIndexChange = { idx ->
                                onSave(localCfg.copy(syncPolicy = syncPolicyValues[idx]), hubCfg)
                            },
                        )
                    }
                    item {
                        OverlayDropdownPreference(
                            title = "后台轮询间隔",
                            items = pollIntervalItems,
                            selectedIndex = selectedPollIdx,
                            enabled = !busy,
                            onSelectedIndexChange = { idx ->
                                onSave(localCfg.copy(pollIntervalSecs = pollIntervalValues[idx]), hubCfg)
                            },
                        )
                    }
                    item {
                        OverlayDropdownPreference(
                            title = "默认同步范围（双端共享）",
                            items = selectionModeItems,
                            selectedIndex = selectedModeIdx,
                            enabled = !busy,
                            onSelectedIndexChange = { idx ->
                                onSave(localCfg, hubCfg.copy(selectionMode = selectionModeValues[idx]))
                            },
                        )
                    }
                    item {
                        OverlayDropdownPreference(
                            title = "单项目历史快照保留数（双端共享）",
                            items = maxSnapsItems,
                            selectedIndex = selectedMaxSnapsIdx,
                            enabled = !busy,
                            onSelectedIndexChange = { idx ->
                                onSave(localCfg, hubCfg.copy(maxSnapshotsPerProject = maxSnapsValues[idx]))
                            },
                        )
                    }
                    item {
                        SwitchPreference(
                            title = "打包原图到快照",
                            summary = "双系统共用同一块原图盘时请保持关闭，仅同步数据库与编辑记录",
                            checked = hubCfg.includeOriginals,
                            enabled = !busy,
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
                            summary = if (status.portableMode) {
                                "便携模式为保证零系统残留，不支持写入系统开机自启动项"
                            } else {
                                "登录系统时静默启动至菜单栏 / 托盘，持续后台监听并自动同步"
                            },
                            checked = !status.portableMode && localCfg.launchAtLogin,
                            enabled = !busy,
                            onCheckedChange = { checked ->
                                if (status.portableMode && checked) {
                                    onShowMessage("便携模式不支持系统开机自启动，如需此功能请使用标准安装版")
                                } else {
                                    onSave(localCfg.copy(launchAtLogin = checked), hubCfg)
                                }
                            },
                        )
                    }
                    item {
                        SwitchPreference(
                            title = "关闭窗口时最小化到后台常驻",
                            summary = "关闭主窗口后保持后台同步运行，点击菜单栏 / 托盘图标可随时恢复",
                            checked = localCfg.closeToTray,
                            enabled = !busy,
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
                            enabled = !busy,
                            onSelectedIndexChange = { idx ->
                                onSave(localCfg.copy(themeMode = themeValues[idx]), hubCfg)
                            },
                        )
                    }
                    item {
                        SwitchPreference(
                            title = "减弱动态毛玻璃（Retina / 省电模式）",
                            summary = "关闭悬浮底栏与弹窗的实时背景模糊着色器，降低 macOS Retina / 4K 屏 GPU 占用",
                            checked = reduceBlur,
                            onCheckedChange = onToggleReduceBlur,
                        )
                    }
                    item {
                        SwitchPreference(
                            title = "系统通知提醒",
                            summary = "同步完成、冲突拦截或待退出入库时推送系统通知",
                            checked = localCfg.notificationsEnabled,
                            enabled = !busy,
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
