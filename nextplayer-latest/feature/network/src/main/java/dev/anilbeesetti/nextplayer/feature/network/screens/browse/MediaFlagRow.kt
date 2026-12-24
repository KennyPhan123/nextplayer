package dev.anilbeesetti.nextplayer.feature.network.screens.browse

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.svg.SvgDecoder
import dev.anilbeesetti.nextplayer.core.media.network.cinema.CinemaMediaMetadata
import dev.anilbeesetti.nextplayer.core.model.NetworkLogoStyle

internal enum class MediaFlagSize {
    CARD,
    HERO,
}

private enum class FlagTone {
    DEFAULT,
    UHD,
    BLURAY,
    DV,
    HDR,
    ATMOS,
    CHANNEL,
}

private data class MediaFlagSpec(
    val logoKey: String?,
    val label: String,
    val suffix: String = "",
    val tone: FlagTone = FlagTone.DEFAULT,
)

private val SVG_ASPECT_RATIOS: Map<String, Float> = mapOf(
    "bluray" to 1.865f,
    "ch_10" to 1.429f,
    "ch_20" to 1.429f,
    "ch_51" to 1.429f,
    "ch_61" to 1.429f,
    "ch_71" to 1.429f,
    "dd" to 4.043f,
    "ddp" to 4.247f,
    "dolby_atmos" to 7.081f,
    "dolby_truehd" to 4.087f,
    "dolby_vision" to 6.743f,
    "dts_2020" to 2.55f,
    "dts_hd_ma" to 2.895f,
    "dts_x" to 3.367f,
    "flac_trans" to 2.015f,
    "hdr10" to 2.804f,
    "hdr10plus" to 2.804f,
    "hdr10plus_alt" to 4.521f,
    "lpcm" to 2.0f,
    "uhd_bluray" to 2.894f,
    "web_dl" to 2.773f,
)

private val HERO_HEIGHTS: Map<String, Dp> = mapOf(
    "uhd_bluray" to 21.dp,
    "bluray" to 20.dp,
    "web_dl" to 19.dp,
    "dolby_vision" to 12.5.dp,
    "hdr10" to 17.5.dp,
    "hdr10plus" to 17.5.dp,
    "hdr10plus_alt" to 15.5.dp,
    "dolby_atmos" to 12.5.dp,
    "dolby_truehd" to 17.5.dp,
    "dts_hd_ma" to 18.5.dp,
    "dts_x" to 17.5.dp,
    "dts_2020" to 16.5.dp,
    "ddp" to 17.5.dp,
    "dd" to 17.5.dp,
    "flac_trans" to 18.5.dp,
    "lpcm" to 18.5.dp,
    "ch_10" to 18.5.dp,
    "ch_20" to 18.5.dp,
    "ch_51" to 18.5.dp,
    "ch_61" to 18.5.dp,
    "ch_71" to 18.5.dp,
)

private val CARD_HEIGHTS: Map<String, Dp> = mapOf(
    "uhd_bluray" to 14.5.dp,
    "bluray" to 14.5.dp,
    "web_dl" to 14.dp,
    "dolby_vision" to 9.dp,
    "hdr10" to 12.5.dp,
    "hdr10plus" to 12.5.dp,
    "hdr10plus_alt" to 11.5.dp,
    "dolby_atmos" to 9.dp,
    "dolby_truehd" to 12.5.dp,
    "dts_hd_ma" to 13.5.dp,
    "dts_x" to 13.dp,
    "dts_2020" to 12.dp,
    "ddp" to 12.5.dp,
    "dd" to 12.5.dp,
    "flac_trans" to 13.5.dp,
    "lpcm" to 13.5.dp,
    "ch_10" to 13.5.dp,
    "ch_20" to 13.5.dp,
    "ch_51" to 13.5.dp,
    "ch_61" to 13.5.dp,
    "ch_71" to 13.5.dp,
)

private val CHANNEL_LOGOS: Map<String, String> = mapOf(
    "1.0" to "ch_10",
    "2.0" to "ch_20",
    "5.1" to "ch_51",
    "6.1" to "ch_61",
    "7.1" to "ch_71",
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MediaFlagRow(
    metadata: CinemaMediaMetadata,
    logoStyle: NetworkLogoStyle,
    size: MediaFlagSize,
    modifier: Modifier = Modifier,
) {
    val flags = remember(
        metadata,
        logoStyle,
        size,
    ) {
        buildFlagSpecs(
            metadata = metadata,
            logoStyle = logoStyle,
            size = size,
        )
    }
    if (flags.isEmpty()) return

    val hGap = if (size == MediaFlagSize.HERO) 8.dp else 5.dp
    val vGap = if (size == MediaFlagSize.HERO) 6.dp else 4.dp

    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(hGap),
        verticalArrangement = Arrangement.spacedBy(vGap),
    ) {
        flags.forEach { flag ->
            if (flag.logoKey != null) {
                MediaFlagLogoChip(
                    logoKey = flag.logoKey,
                    label = flag.label,
                    suffix = flag.suffix,
                    tone = flag.tone,
                    logoStyle = logoStyle,
                    size = size,
                )
            } else {
                TextSpecBadge(
                    label = flag.label,
                    size = size,
                )
            }
        }
    }
}

@Composable
private fun MediaFlagLogoChip(
    logoKey: String,
    label: String,
    suffix: String,
    tone: FlagTone,
    logoStyle: NetworkLogoStyle,
    size: MediaFlagSize,
) {
    val context = LocalContext.current
    val logoHeight = (if (size == MediaFlagSize.HERO) HERO_HEIGHTS else CARD_HEIGHTS)[logoKey]
        ?: if (size == MediaFlagSize.HERO) 16.dp else 13.dp
    val aspectRatio = SVG_ASPECT_RATIOS[logoKey] ?: 2.4f
    val logoWidth = logoHeight * aspectRatio

    val colorFilter = remember(logoStyle) {
        if (logoStyle == NetworkLogoStyle.MONO) {
            ColorFilter.tint(CinemaColors.MonoLogoTint)
        } else {
            null
        }
    }

    val request = remember(
        context,
        logoKey,
    ) {
        ImageRequest.Builder(context = context)
            .data("file:///android_asset/media_flags/$logoKey.svg")
            .decoderFactory(SvgDecoder.Factory())
            .build()
    }

    val chipModifier = if (logoStyle == NetworkLogoStyle.PILLS) {
        val accent = toneAccentColor(tone = tone)
        val shape = RoundedCornerShape(if (size == MediaFlagSize.HERO) 9.dp else 7.dp)
        Modifier
            .clip(shape)
            .background(
                brush = Brush.verticalGradient(
                    colors = listOf(
                        accent.copy(alpha = 0.22f),
                        Color.White.copy(alpha = 0.05f),
                    ),
                ),
            )
            .border(
                width = 0.75.dp,
                color = accent.copy(alpha = 0.34f),
                shape = shape,
            )
            .padding(
                horizontal = if (size == MediaFlagSize.HERO) 9.dp else 6.dp,
                vertical = if (size == MediaFlagSize.HERO) 5.dp else 3.dp,
            )
    } else {
        Modifier.padding(vertical = 1.dp)
    }

    val itemGap = if (size == MediaFlagSize.HERO) 5.dp else 3.dp
    Row(
        modifier = chipModifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(itemGap),
    ) {
        AsyncImage(
            model = request,
            contentDescription = label,
            contentScale = ContentScale.Fit,
            colorFilter = colorFilter,
            modifier = Modifier
                .height(logoHeight)
                .width(logoWidth),
        )
        if (suffix.isNotEmpty()) {
            Text(
                text = suffix,
                color = if (logoStyle == NetworkLogoStyle.MONO) {
                    CinemaColors.TextSecondary
                } else {
                    toneTextColor(tone = tone)
                },
                fontSize = if (size == MediaFlagSize.HERO) 10.sp else 8.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.6.sp,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun TextSpecBadge(
    label: String,
    size: MediaFlagSize,
) {
    val shape = RoundedCornerShape(6.dp)
    Text(
        text = label,
        color = CinemaColors.TextSecondary,
        fontSize = if (size == MediaFlagSize.HERO) 11.sp else 9.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.4.sp,
        modifier = Modifier
            .clip(shape)
            .background(Color.White.copy(alpha = 0.08f))
            .border(
                width = 0.75.dp,
                color = CinemaColors.BorderHairline,
                shape = shape,
            )
            .padding(
                horizontal = if (size == MediaFlagSize.HERO) 8.dp else 5.dp,
                vertical = if (size == MediaFlagSize.HERO) 3.dp else 2.dp,
            ),
    )
}

private fun buildFlagSpecs(
    metadata: CinemaMediaMetadata,
    logoStyle: NetworkLogoStyle,
    size: MediaFlagSize,
): List<MediaFlagSpec> = buildList {
    val isMono = logoStyle == NetworkLogoStyle.MONO
    val resLabel = if (metadata.resolution == "4K") "4K UHD" else metadata.resolution

    when {
        metadata.discLogo == "uhd_bluray" -> add(
            MediaFlagSpec(
                logoKey = "uhd_bluray",
                label = "4K Ultra HD Blu-ray",
                suffix = if (metadata.isRemux) "REMUX" else "",
                tone = FlagTone.UHD,
            ),
        )

        metadata.discLogo == "bluray" -> add(
            MediaFlagSpec(
                logoKey = "bluray",
                label = "Blu-ray Disc",
                suffix = if (metadata.isRemux) "REMUX" else "",
                tone = FlagTone.BLURAY,
            ),
        )

        metadata.source == "WEB-DL" -> add(
            MediaFlagSpec(
                logoKey = "web_dl",
                label = "WEB-DL",
                suffix = resLabel,
                tone = FlagTone.BLURAY,
            ),
        )

        resLabel.isNotEmpty() -> add(
            MediaFlagSpec(
                logoKey = null,
                label = resLabel,
            ),
        )
    }

    if (metadata.hasDV) {
        add(
            MediaFlagSpec(
                logoKey = "dolby_vision",
                label = "Dolby Vision",
                tone = FlagTone.DV,
            ),
        )
    }
    when {
        metadata.hasHDR10P -> add(
            MediaFlagSpec(
                logoKey = if (isMono) "hdr10plus" else "hdr10plus_alt",
                label = "HDR10+",
                tone = FlagTone.HDR,
            ),
        )

        "HDR10" in metadata.hdr || "HDR" in metadata.hdr -> add(
            MediaFlagSpec(
                logoKey = "hdr10",
                label = "HDR10",
                tone = FlagTone.HDR,
            ),
        )

        "SDR" in metadata.hdr -> add(
            MediaFlagSpec(
                logoKey = null,
                label = "SDR",
            ),
        )
    }

    if (metadata.audioLogo.isNotEmpty()) {
        var suffix = ""
        if (metadata.audioLogo == "dolby_atmos") {
            if (size == MediaFlagSize.HERO && metadata.audioSub.isNotEmpty()) {
                suffix = metadata.audioSub
            } else if (metadata.audioSub == "DD+") {
                suffix = "DD+"
            }
        }
        val channelLogo = CHANNEL_LOGOS[metadata.audioChannels].orEmpty()
        if (channelLogo.isEmpty() && metadata.audioChannels.isNotEmpty()) {
            suffix = listOf(
                suffix,
                metadata.audioChannels,
            ).filter { it.isNotEmpty() }.joinToString(separator = " ")
        }
        val tone = if (metadata.hasObjectAudio || metadata.audioLogo == "dolby_truehd") {
            FlagTone.ATMOS
        } else {
            FlagTone.DEFAULT
        }
        add(
            MediaFlagSpec(
                logoKey = metadata.audioLogo,
                label = metadata.audio.ifEmpty { metadata.audioLogo },
                suffix = suffix,
                tone = tone,
            ),
        )
        if (channelLogo.isNotEmpty()) {
            add(
                MediaFlagSpec(
                    logoKey = channelLogo,
                    label = "${metadata.audioChannels} Channels",
                    tone = FlagTone.CHANNEL,
                ),
            )
        }
    } else if (metadata.audio.isNotEmpty()) {
        add(
            MediaFlagSpec(
                logoKey = null,
                label = metadata.audio,
            ),
        )
    }
}

private fun toneAccentColor(tone: FlagTone): Color = when (tone) {
    FlagTone.UHD -> CinemaColors.AccentGold
    FlagTone.BLURAY -> Color(0xFF72C8FF)
    FlagTone.DV -> CinemaColors.AccentLavender
    FlagTone.HDR -> Color(0xFFFFC56E)
    FlagTone.ATMOS -> CinemaColors.AccentCyan
    FlagTone.CHANNEL -> Color.White
    FlagTone.DEFAULT -> Color.White
}

private fun toneTextColor(tone: FlagTone): Color = when (tone) {
    FlagTone.UHD -> CinemaColors.AccentGold
    FlagTone.BLURAY -> Color(0xFF9BD9FF)
    FlagTone.DV -> CinemaColors.AccentLavender
    FlagTone.HDR -> Color(0xFFFFD28A)
    FlagTone.ATMOS -> CinemaColors.AccentCyan
    FlagTone.CHANNEL -> CinemaColors.TextSecondary
    FlagTone.DEFAULT -> CinemaColors.TextSecondary
}
