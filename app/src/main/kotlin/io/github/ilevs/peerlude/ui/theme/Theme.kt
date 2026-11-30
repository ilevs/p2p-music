package io.github.ilevs.peerlude.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RippleConfiguration
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color

// The logo's two colours (res/drawable/ic_launcher_background.xml), as they are, for the vibe button's glow.
val LogoViolet = Color(color = 0xFF6A3DF5)
val LogoTeal = Color(color = 0xFF12C9B0)

// Roles come from Material's tonal palettes of these two hues; primary is pushed towards the logo's violet
// instead of Material's pale lavender, keeping text contrast of 4.5:1 or more.
private val DarkColors =
    darkColorScheme(
        primary = Color(color = 0xFF967CFF),
        onPrimary = Color(color = 0xFF1D0061),
        primaryContainer = Color(color = 0xFF6A3DF5),
        onPrimaryContainer = Color(color = 0xFFE7DFFF),
        inversePrimary = Color(color = 0xFF6334EE),
        secondary = Color(color = 0xFF45E3C9),
        onSecondary = Color(color = 0xFF00382F),
        // Also the slider's unplayed track: a dim teal, or it reads as already played.
        secondaryContainer = Color(color = 0xFF005045),
        onSecondaryContainer = Color(color = 0xFF62FADF),
        tertiary = Color(color = 0xFF3CDDC3),
        onTertiary = Color(color = 0xFF00382F),
        tertiaryContainer = Color(color = 0xFF007263),
        onTertiaryContainer = Color(color = 0xFF63FADF),
        background = Color(color = 0xFF14121C),
        onBackground = Color(color = 0xFFE6E0EF),
        surface = Color(color = 0xFF14121C),
        onSurface = Color(color = 0xFFE6E0EF),
        surfaceVariant = Color(color = 0xFF484456),
        onSurfaceVariant = Color(color = 0xFFCAC3D9),
        surfaceTint = Color(color = 0xFF967CFF),
        inverseSurface = Color(color = 0xFFE6E0EF),
        inverseOnSurface = Color(color = 0xFF312F3A),
        outline = Color(color = 0xFF938EA2),
        outlineVariant = Color(color = 0xFF484456),
        surfaceBright = Color(color = 0xFF3A3843),
        surfaceDim = Color(color = 0xFF14121C),
        surfaceContainer = Color(color = 0xFF201E29),
        surfaceContainerHigh = Color(color = 0xFF2B2833),
        surfaceContainerHighest = Color(color = 0xFF36333E),
        surfaceContainerLow = Color(color = 0xFF1C1A24),
        surfaceContainerLowest = Color(color = 0xFF0F0D17),
    )

// Material's 10 % focus tint is invisible from a sofa: a TV remote needs to see which row or button it is on.
// Touch never focuses these, so phones and head units look as before.
@OptIn(ExperimentalMaterial3Api::class)
private val RemoteFriendlyRipple =
    RippleConfiguration(
        rippleAlpha =
            RippleAlpha(
                draggedAlpha = 0.16f,
                focusedAlpha = 0.4f,
                hoveredAlpha = 0.08f,
                pressedAlpha = 0.1f,
            ),
    )

private val LightColors =
    lightColorScheme(
        primary = Color(color = 0xFF6A3DF5),
        onPrimary = Color(color = 0xFFFFFFFF),
        primaryContainer = Color(color = 0xFFE7DEFF),
        onPrimaryContainer = Color(color = 0xFF1D0061),
        inversePrimary = Color(color = 0xFFCBBEFF),
        secondary = Color(color = 0xFF006B5D),
        onSecondary = Color(color = 0xFFFFFFFF),
        secondaryContainer = Color(color = 0xFFB6FFEE),
        onSecondaryContainer = Color(color = 0xFF00201B),
        tertiary = Color(color = 0xFF00574B),
        onTertiary = Color(color = 0xFFFFFFFF),
        tertiaryContainer = Color(color = 0xFF007263),
        onTertiaryContainer = Color(color = 0xFF63FADF),
        background = Color(color = 0xFFFDF8FF),
        onBackground = Color(color = 0xFF1C1A24),
        surface = Color(color = 0xFFFDF8FF),
        onSurface = Color(color = 0xFF1C1A24),
        surfaceVariant = Color(color = 0xFFE6DFF5),
        onSurfaceVariant = Color(color = 0xFF484456),
        surfaceTint = Color(color = 0xFF6A3DF5),
        inverseSurface = Color(color = 0xFF312F3A),
        inverseOnSurface = Color(color = 0xFFF4EEFD),
        outline = Color(color = 0xFF797487),
        outlineVariant = Color(color = 0xFFCAC3D9),
        surfaceBright = Color(color = 0xFFFDF8FF),
        surfaceDim = Color(color = 0xFFDDD7E6),
        surfaceContainer = Color(color = 0xFFF1EBFA),
        surfaceContainerHigh = Color(color = 0xFFECE6F4),
        surfaceContainerHighest = Color(color = 0xFFE6E0EF),
        surfaceContainerLow = Color(color = 0xFFF7F1FF),
        surfaceContainerLowest = Color(color = 0xFFFFFFFF),
    )

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PeerludeTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    // Brand colours on every device: wallpaper-based dynamic colour would replace the logo's palette.
    MaterialTheme(colorScheme = if (darkTheme) DarkColors else LightColors) {
        CompositionLocalProvider(LocalRippleConfiguration provides RemoteFriendlyRipple, content = content)
    }
}
