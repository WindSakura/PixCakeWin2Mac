@file:OptIn(ExperimentalScrollBarApi::class)

package ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.sp
import io.github.suqi8.coui.kmp.basic.COUIScrollBehavior
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.Scaffold
import io.github.suqi8.coui.kmp.basic.ScrollBehavior
import io.github.suqi8.coui.kmp.basic.SmallTopAppBar
import io.github.suqi8.coui.kmp.basic.SnackbarHost
import io.github.suqi8.coui.kmp.basic.SnackbarHostState
import io.github.suqi8.coui.kmp.basic.TopAppBar
import io.github.suqi8.coui.kmp.basic.TopAppBarDefaults
import io.github.suqi8.coui.kmp.basic.VerticalScrollBar
import io.github.suqi8.coui.kmp.basic.glowScrollOffsetPx
import io.github.suqi8.coui.kmp.basic.rememberScrollBarAdapter
import io.github.suqi8.coui.kmp.blur.LayerBackdrop
import io.github.suqi8.coui.kmp.blur.TopAppBarGlow
import io.github.suqi8.coui.kmp.blur.layerBackdrop
import io.github.suqi8.coui.kmp.effect.LocalMaterialBackdrop
import io.github.suqi8.coui.kmp.effect.LocalPopupMaterialBlur
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Back
import io.github.suqi8.coui.kmp.interfaces.ExperimentalScrollBarApi
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.utils.overScrollVertical
import io.github.suqi8.coui.kmp.utils.rememberCOUIFlingBehavior
import io.github.suqi8.coui.kmp.utils.scrollEndHaptic

/** Bottom clearance reserved by the outer shell's floating navigation bar. */
val LocalHostBottomPadding = compositionLocalOf { 0.dp }

/** True when running on macOS with Overlay titlebar (reserves top clearance for traffic lights + drag bar). */
val LocalIsMacOs = compositionLocalOf { false }

enum class CouiTopBarStyle {
    Large,
    Small,
    SettingsHome,
}

@Stable
class CouiPageContentScope(
    val contentPadding: PaddingValues,
    val scrollBehavior: ScrollBehavior,
    val backdrop: LayerBackdrop?,
    val attachTopBarScroll: Boolean,
)

fun Modifier.couiPageScroll(scope: CouiPageContentScope): Modifier = this
    .then(
        if (scope.attachTopBarScroll) {
            Modifier.nestedScroll(scope.scrollBehavior.nestedScrollConnection)
        } else {
            Modifier
        },
    )
    .fillMaxHeight()

@Composable
fun isWideWindow(): Boolean {
    val size = LocalWindowInfo.current.containerSize
    return with(LocalDensity.current) {
        val width = size.width.toDp()
        val height = size.height.toDp()
        width >= 840.dp || (width >= 600.dp && height < width)
    }
}

@Composable
fun CouiPageScaffold(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String = "",
    onBack: (() -> Unit)? = null,
    navigationIcon: (@Composable () -> Unit)? = null,
    topBarStyle: CouiTopBarStyle = CouiTopBarStyle.Large,
    wide: Boolean = false,
    actions: @Composable RowScope.() -> Unit = {},
    snackbarHostState: SnackbarHostState? = null,
    bottomBar: @Composable () -> Unit = {},
    content: @Composable (CouiPageContentScope) -> Unit,
) {
    // Reuse outer shell backdrop (if any) instead of nesting a second full-screen
    // offscreen GraphicsLayer FBO + TopAppBarGlow blur shader on every scroll frame.
    val inheritedBackdrop = LocalPageBackdrop.current
    val scrollBehavior = COUIScrollBehavior()
    val materialBackdrop = rememberMaterialBackdropProvider(inheritedBackdrop)
    val popupBlur = rememberPopupMaterialBlur(inheritedBackdrop)
    val hostBottom = LocalHostBottomPadding.current
    val isMacOs = LocalIsMacOs.current
    val attachTopBarScroll = topBarStyle != CouiTopBarStyle.Small && !(wide && topBarStyle == CouiTopBarStyle.Large)
    Scaffold(
        modifier = modifier,
        topBar = {
            CouiPageTopBar(
                title = title,
                scrollBehavior = scrollBehavior,
                backdrop = null,
                modifier = if (isMacOs) Modifier.padding(top = 28.dp) else Modifier,
                subtitle = subtitle,
                onBack = onBack,
                navigationIcon = navigationIcon,
                style = topBarStyle,
                wide = wide,
                actions = actions,
            )
        },
        bottomBar = {
            CompositionLocalProvider(
                LocalPageBackdrop provides inheritedBackdrop,
                LocalMaterialBackdrop provides materialBackdrop,
            ) { bottomBar() }
        },
        snackbarHost = { if (snackbarHostState != null) SnackbarHost(state = snackbarHostState) },
    ) { innerPadding ->
        val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val padding = remember(innerPadding, navBottom, hostBottom) {
            PageContentPadding(innerPadding, max(navBottom, hostBottom))
        }
        val scope = remember(padding, scrollBehavior, inheritedBackdrop, attachTopBarScroll) {
            CouiPageContentScope(padding, scrollBehavior, inheritedBackdrop, attachTopBarScroll)
        }
        Box(Modifier.fillMaxSize()) {
            CompositionLocalProvider(
                LocalPageBackdrop provides inheritedBackdrop,
                LocalPopupMaterialBlur provides popupBlur,
            ) {
                content(scope)
            }
        }
    }
}

@Stable
private class PageContentPadding(
    private val innerPadding: PaddingValues,
    private val extraBottom: Dp,
) : PaddingValues {
    override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp =
        innerPadding.calculateLeftPadding(layoutDirection)

    override fun calculateTopPadding(): Dp = innerPadding.calculateTopPadding() + 8.dp

    override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp =
        innerPadding.calculateRightPadding(layoutDirection)

    override fun calculateBottomPadding(): Dp = max(innerPadding.calculateBottomPadding(), extraBottom)
}

@Composable
fun CouiPage(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String = "",
    onBack: (() -> Unit)? = null,
    navigationIcon: (@Composable () -> Unit)? = null,
    topBarStyle: CouiTopBarStyle = CouiTopBarStyle.Large,
    wide: Boolean = false,
    maxContentWidth: Dp = 780.dp,
    actions: @Composable RowScope.() -> Unit = {},
    snackbarHostState: SnackbarHostState? = null,
    listState: LazyListState = rememberLazyListState(),
    overlays: @Composable () -> Unit = {},
    content: LazyListScope.() -> Unit,
) {
    CouiPageScaffold(
        title = title,
        modifier = modifier,
        subtitle = subtitle,
        onBack = onBack,
        navigationIcon = navigationIcon,
        topBarStyle = topBarStyle,
        wide = wide,
        actions = actions,
        snackbarHostState = snackbarHostState,
    ) { scope ->
        Box(Modifier.fillMaxSize()) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .widthIn(max = maxContentWidth)
                    .couiPageScroll(scope),
                contentPadding = scope.contentPadding,
                flingBehavior = rememberCOUIFlingBehavior(),
            ) {
                content()
                item(key = "coui_page_tail") { Spacer(Modifier.height(28.dp)) }
            }
            VerticalScrollBar(
                adapter = rememberScrollBarAdapter(listState),
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
                trackPadding = scope.contentPadding,
            )
            overlays()
        }
    }
}

@Composable
fun CouiPageTopBar(
    title: String,
    scrollBehavior: ScrollBehavior,
    backdrop: LayerBackdrop?,
    modifier: Modifier = Modifier,
    subtitle: String = "",
    onBack: (() -> Unit)? = null,
    navigationIcon: (@Composable () -> Unit)? = null,
    style: CouiTopBarStyle = CouiTopBarStyle.Large,
    wide: Boolean = false,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val colors = COUITheme.colorScheme
    val barColor = if (backdrop != null) Color.Transparent else colors.backgroundWithCard
    val glow: (@Composable BoxScope.() -> Unit)? = if (backdrop != null) {
        {
            TopAppBarGlow(
                backdrop = backdrop,
                scrollOffsetPx = scrollBehavior.glowScrollOffsetPx(),
                isDark = colors.isDark,
                baseColor = colors.backgroundWithCard,
                enabled = true,
            )
        }
    } else {
        null
    }
    val resolvedNavigationIcon: @Composable () -> Unit = navigationIcon ?: {
        if (onBack != null) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = COUIIcons.Back,
                    contentDescription = null,
                    tint = colors.labelPrimary,
                )
            }
        }
    }
    if (style == CouiTopBarStyle.Small || (wide && style == CouiTopBarStyle.Large)) {
        SmallTopAppBar(
            title = title,
            modifier = modifier,
            subtitle = subtitle,
            color = barColor,
            scrollBehavior = scrollBehavior,
            glow = glow,
            navigationIcon = resolvedNavigationIcon,
            actions = actions,
        )
    } else {
        val home = style == CouiTopBarStyle.SettingsHome
        TopAppBar(
            title = title,
            modifier = modifier,
            subtitle = subtitle,
            color = barColor,
            scrollBehavior = scrollBehavior,
            expandedHeight = if (home) 108.dp else TopAppBarDefaults.ExpandedHeight,
            largeTitleFontSize = if (home) 34.sp else TopAppBarDefaults.largeTitleFontSize(),
            titlePadding = if (home) 24.dp else Dp.Unspecified,
            largeTitleBottomMargin = if (home) 14.dp else Dp.Unspecified,
            glow = glow,
            navigationIcon = resolvedNavigationIcon,
            actions = actions,
        )
    }
}
