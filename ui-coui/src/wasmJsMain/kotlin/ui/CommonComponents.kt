package ui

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import bridge.TauriBridge
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardDefaults
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TextButton
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import model.SyncProgressEvent
import model.SyncStatusCode
import model.SyncedProjectView
import org.jetbrains.skia.Image as SkiaImage
import kotlin.math.abs
import kotlin.math.round

internal enum class ProjectFilter(val label: String) {
    All("全部"),
    Pending("待同步"),
    Issues("冲突/失败"),
    Synced("已同步"),
}

internal enum class ProjectSort(val label: String) {
    Priority("异常优先"),
    Recent("最近修改"),
    Photos("照片数量"),
}

internal fun projectSelectionKey(proj: SyncedProjectView): String = "${proj.account}:${proj.projectId}"

internal fun formatOsLabel(os: String): String = when (os.lowercase()) {
    "macos" -> "macOS"
    "windows" -> "Windows"
    "linux" -> "Linux"
    else -> os
}

internal val PENDING_STATUSES = setOf(
    SyncStatusCode.LOCAL_AHEAD,
    SyncStatusCode.REMOTE_AHEAD,
    SyncStatusCode.LOCAL_ONLY,
    SyncStatusCode.REMOTE_ONLY,
    SyncStatusCode.PENDING_APPLY,
)

internal val ACTIONABLE_SYNC_STATUSES = setOf(
    SyncStatusCode.LOCAL_AHEAD,
    SyncStatusCode.REMOTE_AHEAD,
    SyncStatusCode.REMOTE_ONLY,
)

internal val PRIORITY_MID_STATUSES = setOf(
    SyncStatusCode.LOCAL_AHEAD,
    SyncStatusCode.REMOTE_AHEAD,
    SyncStatusCode.REMOTE_ONLY,
    SyncStatusCode.PENDING_APPLY,
)

internal val ACTIONABLE_CARD_STATUSES = setOf(
    SyncStatusCode.CONFLICT,
    SyncStatusCode.LOCAL_AHEAD,
    SyncStatusCode.REMOTE_AHEAD,
    SyncStatusCode.REMOTE_ONLY,
    SyncStatusCode.PENDING_APPLY,
    SyncStatusCode.LOCAL_DELETED,
    SyncStatusCode.MISSING_LOCAL_DB,
)

private const val MAX_COVER_CACHE_SIZE = 240
private val coverBitmapCache = LinkedHashMap<String, ImageBitmap>()
private val coverFailedPaths = HashSet<String>()
private val coverLoadSemaphore = Semaphore(3)

private fun getCoverFromCache(key: String): ImageBitmap? {
    val hit = coverBitmapCache.remove(key) ?: return null
    coverBitmapCache[key] = hit
    return hit
}

private fun putCoverInCache(key: String, bitmap: ImageBitmap) {
    coverBitmapCache.remove(key)
    while (coverBitmapCache.size >= MAX_COVER_CACHE_SIZE) {
        val oldest = coverBitmapCache.keys.firstOrNull() ?: break
        coverBitmapCache.remove(oldest)
    }
    coverBitmapCache[key] = bitmap
}

internal fun clearCoverFailedCache() {
    coverFailedPaths.clear()
}

internal fun formatBytes(bytes: Long): String {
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

internal fun coverFallbackLabel(name: String, projectId: Long): String {
    val letters = name.filter { it.isLetter() || it.code in 0x4E00..0x9FFF }
    return when {
        letters.length >= 2 -> letters.take(2)
        letters.isNotEmpty() -> letters
        else -> (projectId % 100).toString().padStart(2, '0')
    }
}

internal fun isWindowsUncPrefix(raw: String): Boolean {
    val trimmed = raw.trim()
    if (!trimmed.startsWith("\\\\") && !trimmed.startsWith("//")) return false
    val normalized = trimmed.replace('\\', '/')
    if (normalized.startsWith("///")) return false
    val parts = normalized.substring(2).trimEnd('/').split('/')
    return parts.size >= 2 && parts[0].isNotBlank() && parts[1].isNotBlank()
}

internal fun isValidWindowsPrefix(raw: String): Boolean {
    if (isWindowsUncPrefix(raw)) return true
    val s = raw.trim().replace('\\', '/')
    return s.length >= 2 && s[0].isLetter() && s[1] == ':' && (s.length == 2 || s[2] == '/')
}

internal fun looksLikeWindowsPrefix(raw: String): Boolean {
    val s = raw.trim()
    if (s.length >= 2 && s[0].isLetter() && s[1] == ':') return true
    if (isWindowsUncPrefix(s)) return true
    return s.startsWith("\\\\")
}

internal fun isValidMacPrefix(raw: String): Boolean {
    val s = raw.trim()
    return s.startsWith("/") && s.length > 1
}

internal fun formatLocalTime(utc: String?): String {
    val raw = utc?.trim().orEmpty()
    if (raw.isEmpty()) return ""
    return TauriBridge.formatUtcLocal(raw)
}

internal fun formatLocalTimeMs(ms: Long): String {
    if (ms <= 0L) return ""
    return TauriBridge.formatEpochMsLocal(ms)
}

internal fun formatRelativeLocalTime(utc: String?): String {
    val raw = utc?.trim().orEmpty()
    if (raw.isEmpty()) return ""
    return TauriBridge.formatRelativeTime(raw)
}

@Composable
internal fun isUltraWideWindow(): Boolean {
    val size = LocalWindowInfo.current.containerSize
    return with(LocalDensity.current) {
        size.width.toDp() >= 960.dp
    }
}

@Composable
internal fun ProjectCoverThumb(
    coverPath: String?,
    name: String,
    projectId: Long,
    size: Dp,
    cacheVersion: String = "",
    isScrolling: () -> Boolean = { false },
) {
    val colors = COUITheme.colorScheme
    val cacheKey = remember(coverPath, cacheVersion) {
        if (coverPath.isNullOrBlank()) {
            null
        } else if (cacheVersion.isEmpty()) {
            coverPath
        } else {
            "$coverPath|$cacheVersion"
        }
    }
    var bitmap by remember(cacheKey) { mutableStateOf(cacheKey?.let { getCoverFromCache(it) }) }

    LaunchedEffect(cacheKey) {
        if (coverPath.isNullOrBlank() || cacheKey == null || bitmap != null || cacheKey in coverFailedPaths) {
            return@LaunchedEffect
        }
        if (isScrolling()) {
            snapshotFlow { isScrolling() }.first { !it }
            delay(32)
        }
        getCoverFromCache(cacheKey)?.let {
            bitmap = it
            return@LaunchedEffect
        }
        coverLoadSemaphore.withPermit {
            getCoverFromCache(cacheKey)?.let {
                bitmap = it
                return@withPermit
            }
            if (isScrolling()) {
                snapshotFlow { isScrolling() }.first { !it }
            }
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
                putCoverInCache(cacheKey, decoded)
                bitmap = decoded
            } else {
                coverFailedPaths.add(cacheKey)
            }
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
internal fun SyncProgressBanner(progress: SyncProgressEvent) {
    val colors = COUITheme.colorScheme
    val rawRatio = (progress.current.toFloat() / progress.total.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
    val animatedRatio by animateFloatAsState(targetValue = rawRatio)
    val percent = (rawRatio * 100f).toInt().coerceIn(0, 100)
    val actionLabel = when (progress.operation) {
        "batch_push" -> "正在批量推送"
        "batch_pull" -> "正在批量拉取"
        "push_project" -> "正在推送项目"
        "pull_project" -> "正在拉取项目"
        "resolve_conflict" -> "正在解决冲突"
        "restore_revision" -> "正在恢复历史版本"
        "rollback" -> "正在回滚备份"
        else -> when (progress.phase) {
            "pushing" -> "正在自动推送"
            "pulling" -> "正在自动拉取"
            "resolving" -> "正在解决冲突"
            "restoring" -> "正在恢复历史版本"
            "rolling_back" -> "正在回滚备份"
            else -> "正在同步"
        }
    }
    val progressLabel = if (progress.total > 1) {
        "${progress.current} / ${progress.total} · $percent%"
    } else {
        "处理中…"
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
                    text = progressLabel,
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
internal fun UnmappedDriveCard(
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
internal fun subtleSurfaceColor(
    darkAlpha: Float = 0.065f,
    lightAlpha: Float = 0.045f,
): Color {
    val colors = COUITheme.colorScheme
    return colors.labelPrimary.copy(alpha = if (colors.isDark) darkAlpha else lightAlpha)
}

@Composable
internal fun StatusDotPill(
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
internal fun StatDivider() {
    Box(
        modifier = Modifier
            .width(0.5.dp)
            .height(28.dp)
            .background(COUITheme.colorScheme.divider.copy(alpha = 0.65f)),
    )
}

@Composable
internal fun StatColumn(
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
