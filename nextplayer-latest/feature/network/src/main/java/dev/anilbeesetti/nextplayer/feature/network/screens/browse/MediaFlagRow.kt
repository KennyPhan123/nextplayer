package dev.anilbeesetti.nextplayer.feature.network.screens.browse

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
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

private data class MediaFlagSpec(
    val logoKey: String?,
    val label: String,
    val suffix: String = "",
    val isUhd: Boolean = false,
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
    "uhd_bluray" to 15.dp,
    "bluray" to 15.dp,
    "web_dl" to 14.5.dp,
    "dolby_vision" to 9.5.dp,
    "hdr10" to 13.5.dp,
    "hdr10plus" to 13.5.dp,
    "hdr10plus_alt" to 12.dp,
    "dolby_atmos" to 9.5.dp,
    "dolby_truehd" to 13.5.dp,
    "dts_hd_ma" to 14.5.dp,
    "dts_x" to 14.dp,
    "dts_2020" to 13.dp,
    "ddp" to 13.5.dp,
    "dd" to 13.5.dp,
    "flac_trans" to 14.5.dp,
    "lpcm" to 14.5.dp,
    "ch_10" to 14.5.dp,
    "ch_20" to 14.5.dp,
    "ch_51" to 14.5.dp,
    "ch_61" to 14.5.dp,
    "ch_71" to 14.5.dp,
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

    val hGap = if (size == MediaFlagSize.HERO) 7.dp else 5.dp
    val vGap = if (size == MediaFlagSize.HERO) 6.dp else 4.dp

    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(hGap),
        verticalArrangement = Arrangement.spacedBy(vGap),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        flags.forEach { flag ->
            if (flag.logoKey != null) {
                MediaFlagLogoChip(
                    logoKey = flag.logoKey,
                    label = flag.label,
                    suffix = flag.suffix,
                    isUhd = flag.isUhd,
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
    isUhd: Boolean,
    logoStyle: NetworkLogoStyle,
    size: MediaFlagSize,
) {
    val context = LocalContext.current
    val logoHeight = (if (size == MediaFlagSize.HERO) HERO_HEIGHTS else CARD_HEIGHTS)[logoKey]
        ?: if (size == MediaFlagSize.HERO) 17.dp else 14.dp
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
        val shape = RoundedCornerShape(if (size == MediaFlagSize.HERO) 8.dp else 7.dp)
        val minHeight = if (size == MediaFlagSize.HERO) 31.dp else 23.dp
        val fillAlpha = if (size == MediaFlagSize.HERO) 0.09f else 0.075f
        val borderAlpha = if (size == MediaFlagSize.HERO) 0.18f else 0.15f
        Modifier
            .defaultMinSize(minHeight = minHeight)
            .clip(shape)
            .background(Color.White.copy(alpha = fillAlpha))
            .border(
                width = 0.85.dp,
                color = Color.White.copy(alpha = borderAlpha),
                shape = shape,
            )
            .padding(
                horizontal = if (size == MediaFlagSize.HERO) 9.dp else 7.dp,
                vertical = if (size == MediaFlagSize.HERO) 4.dp else 3.dp,
            )
    } else {
        val minHeight = if (size == MediaFlagSize.HERO) 24.dp else 18.dp
        Modifier
            .defaultMinSize(minHeight = minHeight)
            .padding(
                horizontal = if (size == MediaFlagSize.HERO) 4.dp else 2.dp,
                vertical = 1.dp,
            )
    }

    val itemGap = if (size == MediaFlagSize.HERO) 7.dp else 5.dp
    val suffixColor = when {
        size == MediaFlagSize.HERO -> Color(0xFFF4F4F5)
        isUhd && logoStyle != NetworkLogoStyle.MONO -> CinemaColors.TextPrimary
        else -> CinemaColors.TextSilver
    }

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
                color = suffixColor,
                fontSize = if (size == MediaFlagSize.HERO) 12.sp else 10.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.2.sp,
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
    val shape = RoundedCornerShape(if (size == MediaFlagSize.HERO) 8.dp else 6.dp)
    val minHeight = if (size == MediaFlagSize.HERO) 31.dp else 23.dp
    Row(
        modifier = Modifier
            .defaultMinSize(minHeight = minHeight)
            .clip(shape)
            .background(CinemaColors.GlassFillMid)
            .border(
                width = 0.85.dp,
                color = CinemaColors.BorderHairline,
                shape = shape,
            )
            .padding(
                horizontal = if (size == MediaFlagSize.HERO) 10.dp else 7.dp,
                vertical = if (size == MediaFlagSize.HERO) 5.dp else 3.5.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = CinemaColors.TextPrimary,
            fontSize = if (size == MediaFlagSize.HERO) 12.sp else 10.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Medium,
            letterSpacing = 0.2.sp,
            maxLines = 1,
        )
    }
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
                isUhd = true,
            ),
        )

        metadata.discLogo == "bluray" -> add(
            MediaFlagSpec(
                logoKey = "bluray",
                label = "Blu-ray Disc",
                suffix = if (metadata.isRemux) "REMUX" else "",
            ),
        )

        metadata.source == "WEB-DL" -> add(
            MediaFlagSpec(
                logoKey = "web_dl",
                label = "WEB-DL",
                suffix = resLabel,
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
            ),
        )
    }
    when {
        metadata.hasHDR10P -> add(
            MediaFlagSpec(
                logoKey = if (isMono) "hdr10plus" else "hdr10plus_alt",
                label = "HDR10+",
            ),
        )

        "HDR10" in metadata.hdr || "HDR" in metadata.hdr -> add(
            MediaFlagSpec(
                logoKey = "hdr10",
                label = "HDR10",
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
        add(
            MediaFlagSpec(
                logoKey = metadata.audioLogo,
                label = metadata.audio.ifEmpty { metadata.audioLogo },
                suffix = suffix,
            ),
        )
        if (channelLogo.isNotEmpty()) {
            add(
                MediaFlagSpec(
                    logoKey = channelLogo,
                    label = "${metadata.audioChannels} Channels",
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
