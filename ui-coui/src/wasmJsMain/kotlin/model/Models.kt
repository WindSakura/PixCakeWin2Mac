package model

import kotlinx.serialization.Serializable

@Serializable
data class PathMappingRule(
    val id: String,
    val label: String,
    val windowsPrefix: String,
    val macPrefix: String,
)

@Serializable
data class HubConfig(
    val version: Int = 1,
    val mappings: List<PathMappingRule> = emptyList(),
    val selectionMode: String = "selected_only",
    val enabledProjects: List<Long> = emptyList(),
    val ignoredProjects: List<Long> = emptyList(),
    val includeOriginals: Boolean = false,
    val maxSnapshotsPerProject: Int = 5,
    val updatedUtc: String = "",
    val updatedBy: String = "",
)

@Serializable
data class LocalConfig(
    val deviceId: String = "",
    val deviceName: String = "",
    val pixcakeDataDir: String = "",
    val pixcakeWorkspaceDir: String? = null,
    val syncHubDir: String = "",
    val syncPolicy: String = "poll_and_exit",
    val pollIntervalSecs: Long = 20,
    val autoSyncPaused: Boolean = false,
    val notificationsEnabled: Boolean = true,
    val launchAtLogin: Boolean = false,
    val closeToTray: Boolean = true,
    val themeMode: String = "system",
)

@Serializable
data class FullConfigPayload(
    val local: LocalConfig,
    val hub: HubConfig,
)

@Serializable
data class SyncedProjectView(
    val projectId: Long,
    val account: String,
    val name: String,
    val status: String,
    val autoSync: Boolean,
    val hasLocal: Boolean,
    val hasRemote: Boolean,
    val thumbnailCount: Long = 0,
    val editedCount: Long = 0,
    val starCount: Long = 0,
    val localUpdatedMs: Long = 0,
    val remoteUpdatedUtc: String? = null,
    val remoteSourceOs: String? = null,
    val remoteSourceDevice: String? = null,
    val remoteRevId: String? = null,
    val localRevId: String? = null,
    val appVersion: String? = null,
    val statusDetail: String = "",
    val lastError: String? = null,
)

@Serializable
data class PendingApplyItem(
    val projectId: Long,
    val account: String,
    val name: String,
    val reason: String,
)

@Serializable
data class LogEntry(
    val timestampUtc: String,
    val level: String,
    val message: String,
)

@Serializable
data class ImportJournalState(
    val status: String,
    val mode: String,
    val createdUtc: String,
    val committedUtc: String? = null,
    val rolledBackUtc: String? = null,
    val snapshot: String = "",
    val projectId: Long,
    val projectName: String,
    val account: String,
    val indexDb: String = "",
    val indexBackup: String = "",
    val projectDbDir: String = "",
    val workspaceProjectDir: String = "",
    val error: String? = null,
)

@Serializable
data class BackupSummary(
    val journalDir: String,
    val state: ImportJournalState,
)

@Serializable
data class DaemonStatusSnapshot(
    val portableMode: Boolean = false,
    val appDir: String = "",
    val currentOs: String = "macos",
    val pixcakeRunning: Boolean = false,
    val autoSyncPaused: Boolean = false,
    val syncState: String = "idle",
    val lastScanUtc: String? = null,
    val conflictCount: Int = 0,
    val failedCount: Int = 0,
    val pendingQueue: List<PendingApplyItem> = emptyList(),
    val projects: List<SyncedProjectView> = emptyList(),
    val recentLogs: List<LogEntry> = emptyList(),
    val backups: List<BackupSummary> = emptyList(),
)

@Serializable
data class MappingCheckResult(
    val id: String,
    val reachable: Boolean,
    val checkedPath: String,
)
