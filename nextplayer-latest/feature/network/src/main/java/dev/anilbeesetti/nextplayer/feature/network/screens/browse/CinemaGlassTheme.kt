package dev.anilbeesetti.nextplayer.feature.network.screens.browse

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.glass.ContinuousRoundedCornerShape
import dev.chrisbanes.haze.glass.GlassStyle

internal object CinemaColors {
    val ObsidianBg = Color(0xFF09090B)
    val ElevatedSurface = Color(0xFF121216)
    val CardSurface = Color(0xFF16161C)
    val PosterFallbackTop = Color(0xFF1E1E28)
    val PosterFallbackBottom = Color(0xFF0E0E13)
    val BorderHairline = Color.White.copy(alpha = 0.10f)
    val BorderHighlight = Color.White.copy(alpha = 0.22f)
    val GlassFill = Color.White.copy(alpha = 0.06f)
    val GlassFillActive = Color.White.copy(alpha = 0.16f)
    val TextPrimary = Color(0xFFF5F5F7)
    val TextSecondary = Color(0xFFA1A1AA)
    val TextMuted = Color(0xFF71717A)
    val AccentGold = Color(0xFFE5C478)
    val AccentCyan = Color(0xFF7DD3FC)
    val AccentLavender = Color(0xFFD4B5FF)
    val AccentAmber = Color(0xFFF59E0B)
    val AccentError = Color(0xFFFCA5A5)
    val MonoLogoTint = Color(0xFFEBEBF0)
    val PlayPrimaryBg = Color(0xFFF5F5F7)
    val PlayPrimaryContent = Color(0xFF09090B)

    val GlassCardBorderBrush = Brush.verticalGradient(
        colors = listOf(
            Color.White.copy(alpha = 0.22f),
            Color.White.copy(alpha = 0.06f),
            Color.White.copy(alpha = 0.10f),
        ),
    )

    val PillRimBrush = Brush.verticalGradient(
        colors = listOf(
            Color.White.copy(alpha = 0.26f),
            Color.White.copy(alpha = 0.07f),
        ),
    )
}

internal object CinemaGlassStyles {
    val TopBarBlur: HazeBlurStyle = HazeBlurStyle {
        blurRadius(22.dp)
        noiseFactor(0.06f)
        backgroundColor(CinemaColors.ObsidianBg.copy(alpha = 0.72f))
        colorEffects(
            listOf(
                HazeColorEffect.tint(Color(0xFF0B0B10).copy(alpha = 0.56f)),
            ),
        )
        fallbackColorEffect(
            HazeColorEffect.tint(CinemaColors.ObsidianBg.copy(alpha = 0.92f)),
        )
    }

    val ModalBackdropBlur: HazeBlurStyle = HazeBlurStyle {
        blurRadius(28.dp)
        noiseFactor(0.08f)
        backgroundColor(Color.Black.copy(alpha = 0.55f))
        colorEffects(
            listOf(
                HazeColorEffect.tint(Color(0xFF06060A).copy(alpha = 0.62f)),
            ),
        )
        fallbackColorEffect(
            HazeColorEffect.tint(Color.Black.copy(alpha = 0.84f)),
        )
    }

    val PillGlass: GlassStyle = GlassStyle.regular.then {
        shape(RoundedCornerShape(percent = 50))
        backgroundColor(Color(0xFF171720).copy(alpha = 0.42f))
        tint(Color.White.copy(alpha = 0.08f))
        fallbackColor(Color(0xFF171720).copy(alpha = 0.86f))
        rimHighlight(
            0.35f,
            1.dp,
            0.2f,
        )
        edgeOutline(
            Color.White.copy(alpha = 0.14f),
            0.8.dp,
            topAndBottomStrength = 0.6f,
        )
    }

    val SurfaceGlass: GlassStyle = GlassStyle.regular.then {
        shape(ContinuousRoundedCornerShape(22.dp))
        backgroundColor(Color(0xFF13131A).copy(alpha = 0.58f))
        tint(Color.White.copy(alpha = 0.05f))
        fallbackColor(Color(0xFF14141B).copy(alpha = 0.94f))
        rimHighlight(
            0.30f,
            1.dp,
            0.15f,
        )
        edgeOutline(
            Color.White.copy(alpha = 0.14f),
            0.8.dp,
            topAndBottomStrength = 0.5f,
        )
    }

    val HeroActionGlass: GlassStyle = GlassStyle.clear.then {
        shape(RoundedCornerShape(percent = 50))
        tint(Color.Black.copy(alpha = 0.34f))
        fallbackColor(Color(0xFF1B1B24).copy(alpha = 0.84f))
        rimHighlight(
            0.48f,
            1.dp,
            0.2f,
        )
        edgeOutline(
            Color.White.copy(alpha = 0.18f),
            0.8.dp,
            topAndBottomStrength = 0.7f,
        )
    }
}
