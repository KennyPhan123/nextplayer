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
    val ElevatedSurface = Color(0xFF111114)
    val CardSurface = Color.White.copy(alpha = 0.045f)
    val PosterFallbackTop = Color(0xFF18181B)
    val PosterFallbackBottom = Color(0xFF111114)
    val BorderHairline = Color.White.copy(alpha = 0.10f)
    val BorderHighlight = Color.White.copy(alpha = 0.22f)
    val BorderDivider = Color.White.copy(alpha = 0.07f)
    val GlassFill = Color.White.copy(alpha = 0.045f)
    val GlassFillMid = Color.White.copy(alpha = 0.085f)
    val GlassFillActive = Color.White.copy(alpha = 0.14f)
    val GlassOverlay = Color(0xFF101014).copy(alpha = 0.56f)
    val TextPrimary = Color(0xFFF5F5F7)
    val TextSilver = Color(0xFFE4E4E7)
    val TextSecondary = Color(0xFFA1A1AA)
    val TextMuted = Color(0xFF71717A)
    val AccentWhite = Color(0xFFFFFFFF)
    val AccentLiveDot = Color.White.copy(alpha = 0.78f)
    val AccentWarning = Color(0xFFE4E4E7)
    val AccentError = Color(0xFFFF453A)
    val MonoLogoTint = Color(0xFFF2F2F2)
    val PlayPrimaryBg = Color.White.copy(alpha = 0.94f)
    val PlayPrimaryContent = Color(0xFF09090B)

    val GlassCardBorderBrush = Brush.verticalGradient(
        colors = listOf(
            Color.White.copy(alpha = 0.18f),
            Color.White.copy(alpha = 0.08f),
            Color.White.copy(alpha = 0.10f),
        ),
    )

    val PillRimBrush = Brush.verticalGradient(
        colors = listOf(
            Color.White.copy(alpha = 0.22f),
            Color.White.copy(alpha = 0.08f),
        ),
    )
}

internal object CinemaGlassStyles {
    val TopBarBlur: HazeBlurStyle = HazeBlurStyle {
        blurRadius(26.dp)
        noiseFactor(0.05f)
        backgroundColor(Color(0xFF0E0E11).copy(alpha = 0.68f))
        colorEffects(
            listOf(
                HazeColorEffect.tint(Color(0xFF0E0E11).copy(alpha = 0.54f)),
            ),
        )
        fallbackColorEffect(
            HazeColorEffect.tint(Color(0xFF0E0E11).copy(alpha = 0.92f)),
        )
    }

    val ModalBackdropBlur: HazeBlurStyle = HazeBlurStyle {
        blurRadius(28.dp)
        noiseFactor(0.06f)
        backgroundColor(Color.Black.copy(alpha = 0.55f))
        colorEffects(
            listOf(
                HazeColorEffect.tint(Color(0xFF09090B).copy(alpha = 0.62f)),
            ),
        )
        fallbackColorEffect(
            HazeColorEffect.tint(Color.Black.copy(alpha = 0.84f)),
        )
    }

    val PillGlass: GlassStyle = GlassStyle.regular.then {
        shape(RoundedCornerShape(percent = 50))
        backgroundColor(Color(0xFF141418).copy(alpha = 0.42f))
        tint(Color.White.copy(alpha = 0.06f))
        fallbackColor(Color(0xFF141418).copy(alpha = 0.86f))
        rimHighlight(
            0.30f,
            1.dp,
            0.18f,
        )
        edgeOutline(
            Color.White.copy(alpha = 0.14f),
            0.8.dp,
            topAndBottomStrength = 0.55f,
        )
    }

    val SurfaceGlass: GlassStyle = GlassStyle.regular.then {
        shape(ContinuousRoundedCornerShape(22.dp))
        backgroundColor(Color(0xFF111114).copy(alpha = 0.60f))
        tint(Color.White.copy(alpha = 0.045f))
        fallbackColor(Color(0xFF111114).copy(alpha = 0.94f))
        rimHighlight(
            0.26f,
            1.dp,
            0.14f,
        )
        edgeOutline(
            Color.White.copy(alpha = 0.13f),
            0.8.dp,
            topAndBottomStrength = 0.5f,
        )
    }

    val HeroActionGlass: GlassStyle = GlassStyle.clear.then {
        shape(RoundedCornerShape(percent = 50))
        tint(Color.White.copy(alpha = 0.08f))
        fallbackColor(Color(0xFF1A1A20).copy(alpha = 0.84f))
        rimHighlight(
            0.42f,
            1.dp,
            0.2f,
        )
        edgeOutline(
            Color.White.copy(alpha = 0.18f),
            0.8.dp,
            topAndBottomStrength = 0.65f,
        )
    }
}
