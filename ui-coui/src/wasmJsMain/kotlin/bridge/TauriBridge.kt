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
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.js.Promise

@JsFun("(cmd, argsJson) => window.__pixcakeBridge.invokeJson(cmd, argsJson)")
private external fun jsInvokeJson(cmd: String, argsJson: String): Promise<JsString>

@JsFun("() => window.__pixcakeBridge.loadOppoSansBase64()")
private external fun jsLoadOppoSansBase64(): Promise<JsString>

@JsFun("() => window.__pixcakeBridge.hideSplash()")
external fun hideSplashScreen()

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

    @OptIn(ExperimentalEncodingApi::class)
    suspend fun loadOppoSansBytes(): ByteArray? {
        return runCatching {
            val b64 = jsLoadOppoSansBase64().await<JsString>().toString()
            if (b64.isBlank()) null else Base64.decode(b64)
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

    suspend fun setProjectAutoSync(projectId: Long, enabled: Boolean): Result<DaemonStatusSnapshot> = call(
        "set_project_auto_sync",
        buildJsonObject {
            put("projectId", projectId)
            put("enabled", enabled)
        },
    )

    suspend fun batchSetProjectAutoSync(projectIds: List<Long>, enabled: Boolean): Result<DaemonStatusSnapshot> = call(
        "batch_set_project_auto_sync",
        buildJsonObject {
            put("projectIds", buildJsonArray { projectIds.forEach { add(it) } })
            put("enabled", enabled)
        },
    )

    suspend fun batchPushProjects(items: List<Pair<String, Long>>): Result<String> = call(
        "batch_push_projects",
        buildJsonObject {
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
        },
    )

    suspend fun batchPullProjects(
        items: List<Pair<String, Long>>,
        allowMissing: Boolean = false,
    ): Result<String> = call(
        "batch_pull_projects",
        buildJsonObject {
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
}
