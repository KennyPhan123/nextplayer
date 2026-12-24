package dev.anilbeesetti.nextplayer.feature.network.screens.browse

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import dev.anilbeesetti.nextplayer.core.common.Utils
import dev.anilbeesetti.nextplayer.core.model.NetworkLogoStyle
import dev.anilbeesetti.nextplayer.core.ui.R
import dev.anilbeesetti.nextplayer.core.ui.designsystem.NextIcons
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.glass.ContinuousRoundedCornerShape
import dev.chrisbanes.haze.glass.hazeGlass
import java.util.Date
import java.util.Locale

@Composable
internal fun CinemaMovieDetailModal(
    entry: CinemaVideoEntry,
    logoStyle: NetworkLogoStyle,
    hazeState: HazeState,
    onDismiss: () -> Unit,
    onPlay: () -> Unit,
) {
    BackHandler(onBack = onDismiss)

    val modalShape = remember { ContinuousRoundedCornerShape(22.dp) }
    val displayTitle = entry.displayTitle
    val originalTitle = entry.artwork?.originalTitle?.takeIf {
        it.isNotBlank() && !it.equals(
            displayTitle,
            ignoreCase = true,
        )
    }
    val ratingText = entry.artwork?.voteAverage?.let {
        String.format(
            Locale.ROOT,
            "%.1f",
            it,
        )
    }
    val displayYear = entry.displayYear
    val context = LocalContext.current
    val modifiedText = remember(entry.file.modified) {
        entry.file.modified?.let { DateFormat.getMediumDateFormat(context).format(Date(it)) }
    }
    val sizeText = remember(entry.file.size) {
        if (entry.file.size > 0) Utils.formatFileSize(entry.file.size) else ""
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .hazeBlur(
                input = HazeInput.Sources(state = hazeState),
                style = CinemaGlassStyles.ModalBackdropBlur,
            )
            .background(Color.Black.copy(alpha = 0.42f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            )
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(
                horizontal = 16.dp,
                vertical = 20.dp,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .clip(modalShape)
                .hazeGlass(
                    input = HazeInput.Sources(state = hazeState),
                    style = CinemaGlassStyles.SurfaceGlass,
                )
                .background(CinemaColors.ElevatedSurface.copy(alpha = 0.88f))
                .border(
                    width = 1.dp,
                    brush = CinemaColors.GlassCardBorderBrush,
                    shape = modalShape,
                )
                .pointerInput(Unit) {
                    detectTapGestures { }
                }
                .verticalScroll(rememberScrollState()),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(200.dp)
                    .background(CinemaColors.PosterFallbackTop),
            ) {
                val heroImage = entry.artwork?.backdropUrl?.takeIf { it.isNotEmpty() }
                    ?: entry.artwork?.posterUrl?.takeIf { it.isNotEmpty() }
                if (heroImage != null) {
                    AsyncImage(
                        model = heroImage,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            brush = Brush.verticalGradient(
                                colors = listOf(
                                    Color.Black.copy(alpha = 0.25f),
                                    CinemaColors.ElevatedSurface.copy(alpha = 0.55f),
                                    CinemaColors.ElevatedSurface,
                                ),
                            ),
                        ),
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(12.dp)
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.55f))
                        .border(
                            width = 0.75.dp,
                            color = CinemaColors.BorderHighlight,
                            shape = CircleShape,
                        )
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = NextIcons.Close,
                        contentDescription = stringResource(id = R.string.cancel),
                        tint = CinemaColors.TextPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    CinemaPosterImage(
                        title = displayTitle,
                        year = displayYear,
                        posterUrl = entry.artwork?.posterUrl.orEmpty(),
                        modifier = Modifier
                            .width(96.dp)
                            .aspectRatio(2f / 3f)
                            .clip(RoundedCornerShape(12.dp))
                            .border(
                                width = 1.dp,
                                color = CinemaColors.BorderHighlight,
                                shape = RoundedCornerShape(12.dp),
                            ),
                    )

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (entry.metadata.isSeries && entry.metadata.episodeCode.isNotEmpty()) {
                            Text(
                                text = listOf(
                                    entry.metadata.episodeCode,
                                    entry.metadata.episodeTitle,
                                ).filter { it.isNotEmpty() }.joinToString(separator = " · "),
                                color = CinemaColors.TextSilver,
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        Text(
                            text = displayTitle,
                            color = CinemaColors.TextPrimary,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            lineHeight = 25.sp,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )

                        if (originalTitle != null) {
                            Text(
                                text = originalTitle,
                                color = CinemaColors.TextSecondary,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (ratingText != null) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Icon(
                                        imageVector = NextIcons.Star,
                                        contentDescription = null,
                                        tint = CinemaColors.TextSilver,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Text(
                                        text = ratingText,
                                        color = CinemaColors.TextPrimary,
                                        fontSize = 12.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                            val metaLine = buildList {
                                displayYear?.let { add(it.toString()) }
                                if (entry.metadata.codec.isNotEmpty()) add(entry.metadata.codec)
                                addAll(entry.metadata.editions)
                            }.joinToString(separator = " · ")
                            if (metaLine.isNotEmpty()) {
                                Text(
                                    text = metaLine,
                                    color = CinemaColors.TextSecondary,
                                    fontSize = 12.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }

                MediaFlagRow(
                    metadata = entry.metadata,
                    logoStyle = logoStyle,
                    size = MediaFlagSize.HERO,
                    modifier = Modifier.fillMaxWidth(),
                )

                val overview = entry.artwork?.overview?.takeIf { it.isNotBlank() }
                if (overview != null) {
                    Text(
                        text = overview,
                        color = CinemaColors.TextSecondary,
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(percent = 50))
                        .background(CinemaColors.PlayPrimaryBg)
                        .clickable(onClick = onPlay)
                        .padding(vertical = 13.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = NextIcons.Play,
                        contentDescription = null,
                        tint = CinemaColors.PlayPrimaryContent,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(id = R.string.cinema_play_now),
                        color = CinemaColors.PlayPrimaryContent,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.White.copy(alpha = 0.04f))
                        .border(
                            width = 0.75.dp,
                            color = CinemaColors.BorderHairline,
                            shape = RoundedCornerShape(14.dp),
                        )
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(id = R.string.cinema_file_info),
                        color = CinemaColors.TextMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.8.sp,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (sizeText.isNotEmpty()) {
                            DetailMetaChip(
                                label = stringResource(id = R.string.cinema_file_size),
                                value = sizeText,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        if (modifiedText != null) {
                            DetailMetaChip(
                                label = stringResource(id = R.string.cinema_modified_date),
                                value = modifiedText,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        if (entry.metadata.group.isNotEmpty()) {
                            DetailMetaChip(
                                label = "GROUP",
                                value = entry.metadata.group,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    Text(
                        text = stringResource(id = R.string.cinema_file_name),
                        color = CinemaColors.TextMuted,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    SelectionContainer {
                        Text(
                            text = entry.file.name,
                            color = CinemaColors.TextSecondary,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            lineHeight = 16.sp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailMetaChip(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = label,
            color = CinemaColors.TextMuted,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
        )
        Text(
            text = value,
            color = CinemaColors.TextPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
