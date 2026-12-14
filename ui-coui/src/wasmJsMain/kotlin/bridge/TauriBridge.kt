@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package bridge

import kotlinx.coroutines.await
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import model.DaemonStatusSnapshot
import model.FullConfigPayload
import model.HubConfig
import model.LocalConfig
import model.MappingCheckResult
import model.MountedVolumeInfo
import model.ProjectDetailInfo
import model.SyncProgressEvent
import kotlin.js.Promise

@JsFun("(cmd, argsJson) => window.__pixcakeBridge.invokeJson(cmd, argsJson)")
private external fun jsInvokeJson(cmd: String, argsJson: String): Promise<JsString>

@JsFun("() => window.__pixcakeBridge.prepareOppoSansBytes()")
private external fun jsPrepareOppoSansBytes(): Promise<JsNumber>

@JsFun("(writeWord8, writeByte) => window.__pixcakeBridge.copyPreparedFontBytes(writeWord8, writeByte)")
private external fun jsCopyPreparedFontBytes(
    writeWord8: (Int, Int, Int, Int, Int, Int, Int, Int, Int) -> Unit,
    writeByte: (Int, Int) -> Unit,
)

@JsFun("(path) => window.__pixcakeBridge.prepareCoverBytes(path)")
private external fun jsPrepareCoverBytes(path: String): Promise<JsString>

@JsFun("(id, writeWord8, writeByte) => window.__pixcakeBridge.copyPreparedBuffer(id, writeWord8, writeByte)")
private external fun jsCopyPreparedBuffer(
    id: Int,
    writeWord8: (Int, Int, Int, Int, Int, Int, Int, Int, Int) -> Unit,
    writeByte: (Int, Int) -> Unit,
)

@JsFun("(cb) => window.__pixcakeBridge.listenSyncProgress(cb)")
private external fun jsListenSyncProgress(cb: (JsString) -> Unit): Int

@JsFun("(id) => window.__pixcakeBridge.unlistenSyncProgress(id)")
private external fun jsUnlistenSyncProgress(id: Int)

@JsFun("(cb) => window.__pixcakeBridge.listenStateChanged(cb)")
private external fun jsListenStateChanged(cb: (JsString) -> Unit): Int

@JsFun("(id) => window.__pixcakeBridge.unlistenStateChanged(id)")
private external fun jsUnlistenStateChanged(id: Int)

@JsFun("(cb) => window.__pixcakeBridge.listenVisibility(cb)")
private external fun jsListenVisibility(cb: (Boolean) -> Unit): Int

@JsFun("(id) => window.__pixcakeBridge.unlistenVisibility(id)")
private external fun jsUnlistenVisibility(id: Int)

@JsFun("() => window.__pixcakeBridge.isDocumentVisible()")
private external fun jsIsDocumentVisible(): Boolean

@JsFun("(text) => window.__pixcakeBridge.copyText(text)")
private external fun jsCopyText(text: String): Promise<JsBoolean>

@JsFun("(key) => window.__pixcakeBridge.getPref(key)")
private external fun jsGetPref(key: String): JsString

@JsFun("(key, value) => window.__pixcakeBridge.setPref(key, value)")
private external fun jsSetPref(key: String, value: String)

@JsFun("(utc) => window.__pixcakeBridge.formatUtcLocal(utc)")
private external fun jsFormatUtcLocal(utc: String): JsString

@JsFun("(ms) => window.__pixcakeBridge.formatEpochMsLocal(ms)")
private external fun jsFormatEpochMsLocal(ms: String): JsString

@JsFun("(utcOrMs) => window.__pixcakeBridge.formatRelativeTime(utcOrMs)")
private external fun jsFormatRelativeTime(utcOrMs: String): JsString

@JsFun("(cb) => window.__pixcakeBridge.listenShortcuts(cb)")
private external fun jsListenShortcuts(cb: (JsString) -> Unit): Int

@JsFun("(id) => window.__pixcakeBridge.unlistenShortcuts(id)")
private external fun jsUnlistenShortcuts(id: Int)

@JsFun("() => window.__pixcakeBridge.hideSplash()")
external fun hideSplashScreen()

private fun putInt32Le(dst: ByteArray, pos: Int, value: Int) {
    dst[pos] = value.toByte()
    dst[pos + 1] = (value ushr 8).toByte()
    dst[pos + 2] = (value ushr 16).toByte()
    dst[pos + 3] = (value ushr 24).toByte()
}

object TauriBridge {
    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private suspend inline fun <reified T> call(cmd: String, args: JsonObject = buildJsonObject {}): Result<T> {
        return runCatching {
            val raw: JsString = jsInvokeJson(cmd, json.encodeToString(args)).await()
            val text = raw.toString()
            val obj = json.parseToJsonElement(text).jsonObject
            obj["__error"]?.let { err ->
                error(err.jsonPrimitive.content)
            }
            val ok = obj["ok"] ?: error("空响应：$cmd")
            json.decodeFromJsonElement<T>(ok)
        }
    }

    suspend fun loadOppoSansBytes(): ByteArray? {
        return runCatching {
            val len = jsPrepareOppoSansBytes().await<JsNumber>().toInt()
            if (len <= 0) return@runCatching null
            val out = ByteArray(len)
            jsCopyPreparedFontBytes(
                writeWord8 = { off, w0, w1, w2, w3, w4, w5, w6, w7 ->
                    putInt32Le(out, off, w0)
                    putInt32Le(out, off + 4, w1)
                    putInt32Le(out, off + 8, w2)
                    putInt32Le(out, off + 12, w3)
                    putInt32Le(out, off + 16, w4)
                    putInt32Le(out, off + 20, w5)
                    putInt32Le(out, off + 24, w6)
                    putInt32Le(out, off + 28, w7)
                },
                writeByte = { off, b ->
                    out[off] = b.toByte()
                },
            )
            out
        }.getOrNull()
    }

    fun listenSyncProgress(onEvent: (SyncProgressEvent) -> Unit): Int {
        return jsListenSyncProgress { raw ->
            runCatching {
                json.decodeFromString(SyncProgressEvent.serializer(), raw.toString())
            }.onSuccess(onEvent)
        }
    }

    fun unlistenSyncProgress(id: Int) {
        jsUnlistenSyncProgress(id)
    }

    fun listenShortcuts(onAction: (String) -> Unit): Int {
        return jsListenShortcuts { raw ->
            onAction(raw.toString())
        }
    }

    fun unlistenShortcuts(id: Int) {
        jsUnlistenShortcuts(id)
    }

    fun listenStateChanged(onReason: (String) -> Unit): Int =
        jsListenStateChanged { raw -> onReason(raw.toString()) }

    fun unlistenStateChanged(id: Int) {
        jsUnlistenStateChanged(id)
    }

    fun listenVisibility(onVisible: (Boolean) -> Unit): Int =
        jsListenVisibility(onVisible)

    fun unlistenVisibility(id: Int) {
        jsUnlistenVisibility(id)
    }

    fun isDocumentVisible(): Boolean = jsIsDocumentVisible()

    suspend fun copyText(text: String): Boolean =
        runCatching { jsCopyText(text).await<JsBoolean>().toBoolean() }.getOrDefault(false)

    fun getPref(key: String): String = runCatching { jsGetPref(key).toString() }.getOrDefault("")

    fun setPref(key: String, value: String) {
        runCatching { jsSetPref(key, value) }
    }

    fun formatUtcLocal(utc: String): String {
        if (utc.isBlank()) return ""
        return runCatching { jsFormatUtcLocal(utc).toString() }
            .getOrElse { utc.take(19).replace('T', ' ') }
    }

    fun formatEpochMsLocal(ms: Double): String {
        if (!ms.isFinite() || ms <= 0.0) return ""
        return runCatching { jsFormatEpochMsLocal(ms.toLong().toString()).toString() }
            .getOrDefault("")
    }

    fun formatEpochMsLocal(ms: Long): String {
        if (ms <= 0L) return ""
        return runCatching { jsFormatEpochMsLocal(ms.toString()).toString() }
            .getOrDefault("")
    }

    fun formatRelativeTime(utcOrMs: String): String {
        if (utcOrMs.isBlank()) return ""
        return runCatching { jsFormatRelativeTime(utcOrMs).toString() }
            .getOrElse { utcOrMs.take(19).replace('T', ' ') }
    }

    suspend fun loadProjectCoverBytes(path: String): ByteArray? {
        return runCatching {
            val token = jsPrepareCoverBytes(path).await<JsString>().toString()
            val sep = token.indexOf(':')
            if (sep <= 0) return@runCatching null
            val bufId = token.substring(0, sep).toIntOrNull() ?: return@runCatching null
            val len = token.substring(sep + 1).toIntOrNull() ?: return@runCatching null
            if (bufId <= 0 || len <= 0) return@runCatching null
            val out = ByteArray(len)
            jsCopyPreparedBuffer(
                id = bufId,
                writeWord8 = { off, w0, w1, w2, w3, w4, w5, w6, w7 ->
                    putInt32Le(out, off, w0)
                    putInt32Le(out, off + 4, w1)
                    putInt32Le(out, off + 8, w2)
                    putInt32Le(out, off + 12, w3)
                    putInt32Le(out, off + 16, w4)
                    putInt32Le(out, off + 20, w5)
                    putInt32Le(out, off + 24, w6)
                    putInt32Le(out, off + 28, w7)
                },
                writeByte = { off, b ->
                    out[off] = b.toByte()
                },
            )
            out
        }.getOrNull()
    }

    suspend fun getStatus(): Result<DaemonStatusSnapshot> = call("get_status")

    suspend fun getConfigs(): Result<FullConfigPayload> = call("get_configs")

    suspend fun saveConfigs(local: LocalConfig, hub: HubConfig): Result<FullConfigPayload> = call(
        "save_configs",
        buildJsonObject {
            put("local", json.encodeToJsonElement(LocalConfig.serializer(), local))
            put("hub", json.encodeToJsonElement(HubConfig.serializer(), hub))
        },
    )

    suspend fun triggerSyncNow(): Result<DaemonStatusSnapshot> = call("trigger_sync_now")

    suspend fun setAutoSyncPaused(paused: Boolean): Result<DaemonStatusSnapshot> = call(
        "set_auto_sync_paused",
        buildJsonObject { put("paused", paused) },
    )

    suspend fun setProjectAutoSync(
        account: String,
        projectId: Long,
        enabled: Boolean,
    ): Result<DaemonStatusSnapshot> = call(
        "set_project_auto_sync",
        buildJsonObject {
            put("account", account)
            put("projectId", projectId)
            put("enabled", enabled)
        },
    )

    suspend fun batchSetProjectAutoSync(
        items: List<Pair<String, Long>>,
        enabled: Boolean,
    ): Result<DaemonStatusSnapshot> = call(
        "batch_set_project_auto_sync",
        buildJsonObject {
            put("projectIds", buildJsonArray { items.forEach { add(it.second) } })
            put(
                "items",
                buildJsonArray {
                    items.forEach { (account, projectId) ->
                        addJsonObject {
                            put("account", account)
                            put("projectId", projectId)
                        }
                    }
                },
            )
            put("enabled", enabled)
        },
    )

    suspend fun batchPushProjects(items: List<Triple<String, Long, String>>): Result<String> = call(
        "batch_push_projects",
        buildJsonObject {
            put(
                "items",
                buildJsonArray {
                    items.forEach { (account, projectId, name) ->
                        addJsonObject {
                            put("account", account)
                            put("projectId", projectId)
                            put("name", name)
                        }
                    }
                },
            )
        },
    )

    suspend fun batchPullProjects(
        items: List<Triple<String, Long, String>>,
        allowMissing: Boolean = false,
    ): Result<String> = call(
        "batch_pull_projects",
        buildJsonObject {
            put(
                "items",
                buildJsonArray {
                    items.forEach { (account, projectId, name) ->
                        addJsonObject {
                            put("account", account)
                            put("projectId", projectId)
                            put("name", name)
                        }
                    }
                },
            )
            put("allowMissing", allowMissing)
        },
    )

    suspend fun pushProject(account: String, projectId: Long, force: Boolean = false): Result<String> = call(
        "push_project",
        buildJsonObject {
            put("account", account)
            put("projectId", projectId)
            put("force", force)
        },
    )

    suspend fun pullProject(
        account: String,
        projectId: Long,
        force: Boolean = false,
        allowMissing: Boolean = false,
    ): Result<String> = call(
        "pull_project",
        buildJsonObject {
            put("account", account)
            put("projectId", projectId)
            put("force", force)
            put("allowMissing", allowMissing)
        },
    )

    suspend fun resolveConflict(account: String, projectId: Long, resolution: String): Result<String> = call(
        "resolve_conflict",
        buildJsonObject {
            put("account", account)
            put("projectId", projectId)
            put("resolution", resolution)
        },
    )

    suspend fun rollbackBackup(journalDir: String): Result<String> = call(
        "rollback_backup",
        buildJsonObject { put("journalDir", journalDir) },
    )

    suspend fun pruneBackups(keepPerProject: Int = 3): Result<Int> = call(
        "prune_backups",
        buildJsonObject { put("keepPerProject", keepPerProject) },
    )

    suspend fun clearLogs(): Result<DaemonStatusSnapshot> = call("clear_logs")

    suspend fun openLogFolder(): Result<Unit> = call<JsonElement>("open_log_folder").map { }

    suspend fun checkMappings(): Result<List<MappingCheckResult>> = call("check_mappings")

    suspend fun autoDetectDefaultMappings(): Result<FullConfigPayload> = call("auto_detect_mappings")

    suspend fun listMountedVolumes(): Result<List<MountedVolumeInfo>> = call("list_mounted_volumes")

    suspend fun hideMainWindow(): Result<Unit> = call<JsonElement>("hide_main_window").map { }

    suspend fun pickFolder(title: String? = null, defaultPath: String? = null): Result<String?> = call(
        "pick_folder",
        buildJsonObject {
            if (!title.isNullOrBlank()) put("title", title)
            if (!defaultPath.isNullOrBlank()) put("defaultPath", defaultPath)
        },
    )

    suspend fun getProjectDetail(account: String, projectId: Long): Result<ProjectDetailInfo> = call(
        "get_project_detail",
        buildJsonObject {
            put("account", account)
            put("projectId", projectId)
        },
    )

    suspend fun restoreProjectRevision(
        account: String,
        projectId: Long,
        revId: String,
        allowMissing: Boolean = false,
    ): Result<String> = call(
        "restore_project_revision",
        buildJsonObject {
            put("account", account)
            put("projectId", projectId)
            put("revId", revId)
            put("allowMissing", allowMissing)
        },
    )

    suspend fun openPathInFinder(path: String): Result<Unit> = call<JsonElement>(
        "open_path_in_finder",
        buildJsonObject { put("path", path) },
    ).map { }
}
