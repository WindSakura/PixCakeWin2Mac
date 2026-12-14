import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.window.ComposeViewport
import bridge.TauriBridge
import bridge.hideSplashScreen
import ui.PixCakeSyncApp

@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    ComposeViewport(viewportContainerId = "composeApp") {
        val fontFamilyResolver = LocalFontFamilyResolver.current
        var oppoSansFamily by remember { mutableStateOf<FontFamily?>(null) }
        var ready by remember { mutableStateOf(false) }

        LaunchedEffect(fontFamilyResolver) {
            withFrameNanos {}
            val bytes = TauriBridge.loadOppoSansBytes()
            if (bytes != null && bytes.isNotEmpty()) {
                val family = runCatching {
                    FontFamily(
                        Font(
                            identity = "OPPOSans4-400",
                            getData = { bytes },
                            weight = FontWeight.Normal,
                            variationSettings = FontVariation.Settings(FontVariation.weight(FontWeight.Normal.weight)),
                        ),
                        Font(
                            identity = "OPPOSans4-500",
                            getData = { bytes },
                            weight = FontWeight.Medium,
                            variationSettings = FontVariation.Settings(FontVariation.weight(FontWeight.Medium.weight)),
                        ),
                        Font(
                            identity = "OPPOSans4-600",
                            getData = { bytes },
                            weight = FontWeight.SemiBold,
                            variationSettings = FontVariation.Settings(FontVariation.weight(FontWeight.SemiBold.weight)),
                        ),
                        Font(
                            identity = "OPPOSans4-700",
                            getData = { bytes },
                            weight = FontWeight.Bold,
                            variationSettings = FontVariation.Settings(FontVariation.weight(FontWeight.Bold.weight)),
                        ),
                    )
                }.getOrNull()
                if (family != null) {
                    runCatching { fontFamilyResolver.preload(family) }
                    oppoSansFamily = family
                }
            }
            ready = true
            withFrameNanos {}
            hideSplashScreen()
        }

        if (ready) {
            PixCakeSyncApp(fontFamily = oppoSansFamily)
        }
    }
}
