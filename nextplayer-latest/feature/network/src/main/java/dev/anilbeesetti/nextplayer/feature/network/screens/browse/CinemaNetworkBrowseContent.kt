package dev.anilbeesetti.nextplayer.feature.network.screens.browse

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import dev.anilbeesetti.nextplayer.core.common.Utils
import dev.anilbeesetti.nextplayer.core.media.network.cinema.CinemaMediaMetadata
import dev.anilbeesetti.nextplayer.core.media.network.cinema.CinemaMediaParser
import dev.anilbeesetti.nextplayer.core.media.network.cinema.TmdbArtwork
import dev.anilbeesetti.nextplayer.core.model.MediaLayoutMode
import dev.anilbeesetti.nextplayer.core.model.NetworkFile
import dev.anilbeesetti.nextplayer.core.model.NetworkLogoStyle
import dev.anilbeesetti.nextplayer.core.model.Sort
import dev.anilbeesetti.nextplayer.core.ui.R
import dev.anilbeesetti.nextplayer.core.ui.designsystem.NextIcons
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.glass.ContinuousRoundedCornerShape
import dev.chrisbanes.haze.glass.hazeGlass
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import java.util.Date
import java.util.Locale

internal data class CinemaVideoEntry(
    val file: NetworkFile,
    val metadata: CinemaMediaMetadata,
    val artwork: TmdbArtwork?,
    val playedPercentage: Float?,
    val lastPlayedAtMillis: Long?,
) {
    val displayTitle: String
        get() = when {
            metadata.isSeries -> artwork?.title?.takeIf { it.isNotBlank() }
                ?: metadata.seriesName.ifEmpty { metadata.title }

            else -> artwork?.title?.takeIf { it.isNotBlank() } ?: metadata.title
        }

    val displayYear: Int?
        get() = artwork?.year ?: metadata.year
}

internal fun matchesCinemaQuery(entry: CinemaVideoEntry, query: String): Boolean {
    val q = query.trim().lowercase(Locale.ROOT)
    if (q.isEmpty()) return true
    val parts = buildList {
        add(entry.displayTitle)
        add(entry.metadata.title)
        add(entry.metadata.seriesName)
        add(entry.metadata.episodeCode)
        add(entry.metadata.episodeTitle)
        entry.artwork?.originalTitle?.let(::add)
        entry.displayYear?.toString()?.let(::add)
        add(entry.metadata.resolution)
        add(entry.metadata.audio)
        add(entry.metadata.group)
        add(entry.metadata.source)
        add(entry.metadata.codec)
        addAll(entry.metadata.hdr)
        addAll(entry.metadata.editions)
        add(entry.file.name)
    }
    return parts.any { it.lowercase(Locale.ROOT).contains(q) }
}

@Composable
internal fun CinemaNetworkBrowseContent(
    state: NetworkBrowseUiState,
    onAction: (NetworkBrowseAction) -> Unit,
    onShowQuickSettings: () -> Unit,
) {
    val hazeState = rememberHazeState()
    var showTmdbDialog by rememberSaveable { mutableStateOf(false) }
    var bannerDismissed by rememberSaveable { mutableStateOf(false) }
    var heroOffset by rememberSaveable { mutableIntStateOf(0) }
    var activeDetailPath by rememberSaveable { mutableStateOf<String?>(null) }

    val folders = remember(state.files) { state.files.filter { it.isDirectory } }
    val allVideoEntries = remember(
        state.files,
        state.parsedMetadata,
        state.artworkByPosterKey,
        state.playbackHistory,
        state.preferences.showPlayedProgress,
    ) {
        state.files.filter { !it.isDirectory }.map { file ->
            val meta = state.parsedMetadata[file.path] ?: CinemaMediaParser.parse(file.name)
            val artwork = state.artworkByPosterKey[meta.posterKey]
            val history = state.playbackHistory[file.path]
            CinemaVideoEntry(
                file = file,
                metadata = meta,
                artwork = artwork,
                playedPercentage = history?.playedPercentage?.takeIf {
                    state.preferences.showPlayedProgress
                },
                lastPlayedAtMillis = history?.lastPlayedAt?.time,
            )
        }
    }

    val filteredVideos = remember(
        allVideoEntries,
        state.searchQuery,
    ) {
        if (state.searchQuery.isBlank()) {
            allVideoEntries
        } else {
            allVideoEntries.filter {
                matchesCinemaQuery(
                    entry = it,
                    query = state.searchQuery,
                )
            }
        }
    }

    val spotlightPool = remember(allVideoEntries) {
        val withBackdrop = allVideoEntries.filter {
            !it.artwork?.backdropUrl.isNullOrEmpty() && !it.metadata.isSeries
        }
        val uhdRemux = withBackdrop.filter {
            it.metadata.resolution == "4K" && it.metadata.isRemux
        }
        val base = when {
            uhdRemux.isNotEmpty() -> uhdRemux
            withBackdrop.isNotEmpty() -> withBackdrop
            else -> allVideoEntries
        }
        base.sortedByDescending { it.file.modified ?: 0L }
    }

    val spotlightEntry = remember(
        spotlightPool,
        allVideoEntries,
        state.recentlyPlayedPath,
        heroOffset,
    ) {
        if (spotlightPool.isEmpty()) {
            null
        } else if (heroOffset == 0 && state.recentlyPlayedPath != null) {
            allVideoEntries.firstOrNull { it.file.path == state.recentlyPlayedPath }
                ?: spotlightPool.first()
        } else {
            val idx = ((heroOffset % spotlightPool.size) + spotlightPool.size) % spotlightPool.size
            spotlightPool[idx]
        }
    }

    val recentEntries = remember(
        allVideoEntries,
        spotlightEntry,
    ) {
        allVideoEntries
            .filter { it.lastPlayedAtMillis != null && it.file.path != spotlightEntry?.file?.path }
            .sortedByDescending { it.lastPlayedAtMillis ?: 0L }
            .take(12)
    }

    val totalVideoBytes = remember(allVideoEntries) {
        allVideoEntries.sumOf { it.file.size.coerceAtLeast(0L) }
    }

    val activeDetailEntry = remember(
        activeDetailPath,
        allVideoEntries,
    ) {
        activeDetailPath?.let { path -> allVideoEntries.firstOrNull { it.file.path == path } }
    }

    val isSearching = state.searchQuery.isNotBlank()
    val isGrid = state.preferences.networkCinemaLayoutMode == MediaLayoutMode.GRID

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(CinemaColors.ObsidianBg),
    ) {
        when {
            state.isLoading -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .hazeSource(state = hazeState),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(color = CinemaColors.TextPrimary)
                }
            }

            state.error != null -> {
                CinemaErrorState(
                    error = state.error,
                    onRetry = { onAction(NetworkBrowseAction.Retry) },
                    modifier = Modifier
                        .fillMaxSize()
                        .hazeSource(state = hazeState),
                )
            }

            else -> {
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        .hazeSource(state = hazeState),
                ) {
                    val gridColumns = if (isGrid) {
                        ((maxWidth - 24.dp) / 168.dp).toInt().coerceIn(
                            2,
                            5,
                        )
                    } else {
                        1
                    }

                    val topBarOffset = WindowInsets.statusBars
                        .asPaddingValues()
                        .calculateTopPadding() + 68.dp

                    LazyVerticalGrid(
                        columns = GridCells.Fixed(gridColumns),
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = 14.dp,
                            end = 14.dp,
                            top = topBarOffset,
                            bottom = 32.dp,
                        ),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        if (state.tmdbAuthError ||
                            (state.preferences.tmdbApiKey.isBlank() && !bannerDismissed)
                        ) {
                            item(
                                key = "tmdb_banner",
                                span = { GridItemSpan(maxLineSpan) },
                            ) {
                                TmdbSetupBanner(
                                    isAuthError = state.tmdbAuthError,
                                    onConfigure = { showTmdbDialog = true },
                                    onDismiss = { bannerDismissed = true },
                                )
                            }
                        }

                        if (!isSearching && spotlightEntry != null) {
                            item(
                                key = "spotlight_hero",
                                span = { GridItemSpan(maxLineSpan) },
                            ) {
                                CinemaSpotlightHero(
                                    entry = spotlightEntry,
                                    logoStyle = state.preferences.networkLogoStyle,
                                    canShuffle = spotlightPool.size > 1,
                                    onShuffle = { heroOffset++ },
                                    onPlay = {
                                        onAction(
                                            NetworkBrowseAction.PlayVideo(
                                                file = spotlightEntry.file,
                                            ),
                                        )
                                    },
                                    onOpenDetails = { activeDetailPath = spotlightEntry.file.path },
                                )
                            }
                        }

                        if (!isSearching && recentEntries.isNotEmpty()) {
                            item(
                                key = "recent_strip",
                                span = { GridItemSpan(maxLineSpan) },
                            ) {
                                CinemaRecentStrip(
                                    entries = recentEntries,
                                    onOpenEntry = { activeDetailPath = it.file.path },
                                )
                            }
                        }

                        if (folders.isNotEmpty()) {
                            item(
                                key = "folders_strip",
                                span = { GridItemSpan(maxLineSpan) },
                            ) {
                                CinemaFoldersStrip(
                                    folders = folders,
                                    onOpenFolder = {
                                        onAction(NetworkBrowseAction.OpenFolder(file = it))
                                    },
                                )
                            }
                        }

                        if (allVideoEntries.isNotEmpty()) {
                            item(
                                key = "controls_bar",
                                span = { GridItemSpan(maxLineSpan) },
                            ) {
                                CinemaControlsBar(
                                    searchQuery = state.searchQuery,
                                    logoStyle = state.preferences.networkLogoStyle,
                                    sortBy = state.preferences.networkSortBy,
                                    sortOrder = state.preferences.networkSortOrder,
                                    isGrid = isGrid,
                                    onSearchChange = {
                                        onAction(NetworkBrowseAction.UpdateSearchQuery(it))
                                    },
                                    onLogoStyleChange = {
                                        onAction(NetworkBrowseAction.UpdateLogoStyle(it))
                                    },
                                    onToggleSort = {
                                        onAction(NetworkBrowseAction.ToggleSort(it))
                                    },
                                    onToggleLayout = {
                                        onAction(
                                            NetworkBrowseAction.UpdateLayoutMode(
                                                if (isGrid) {
                                                    MediaLayoutMode.LIST
                                                } else {
                                                    MediaLayoutMode.GRID
                                                },
                                            ),
                                        )
                                    },
                                )
                            }
                        }

                        when {
                            state.files.isEmpty() -> {
                                item(
                                    key = "empty_folder",
                                    span = { GridItemSpan(maxLineSpan) },
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 64.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = stringResource(id = R.string.empty_folder),
                                            color = CinemaColors.TextSecondary,
                                            fontSize = 14.sp,
                                        )
                                    }
                                }
                            }

                            allVideoEntries.isNotEmpty() && filteredVideos.isEmpty() -> {
                                item(
                                    key = "empty_search",
                                    span = { GridItemSpan(maxLineSpan) },
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 48.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = stringResource(id = R.string.cinema_no_results),
                                            color = CinemaColors.TextSecondary,
                                            fontSize = 14.sp,
                                        )
                                    }
                                }
                            }

                            filteredVideos.isNotEmpty() -> {
                                items(
                                    items = filteredVideos,
                                    key = { it.file.path },
                                ) { entry ->
                                    if (isGrid) {
                                        CinemaPosterCard(
                                            entry = entry,
                                            logoStyle = state.preferences.networkLogoStyle,
                                            onClick = { activeDetailPath = entry.file.path },
                                        )
                                    } else {
                                        CinemaListRow(
                                            entry = entry,
                                            logoStyle = state.preferences.networkLogoStyle,
                                            onOpenDetails = { activeDetailPath = entry.file.path },
                                            onPlay = {
                                                onAction(
                                                    NetworkBrowseAction.PlayVideo(
                                                        file = entry.file,
                                                    ),
                                                )
                                            },
                                        )
                                    }
                                }
                            }
                        }

                        item(
                            key = "nav_spacer",
                            span = { GridItemSpan(maxLineSpan) },
                        ) {
                            Spacer(modifier = Modifier.navigationBarsPadding())
                        }
                    }
                }
            }
        }

        CinemaFloatingTopBar(
            title = state.title,
            videoCount = allVideoEntries.size,
            totalBytes = totalVideoBytes,
            hasTmdbKey = state.preferences.tmdbApiKey.isNotBlank(),
            tmdbAuthError = state.tmdbAuthError,
            hazeState = hazeState,
            onNavigateUp = { onAction(NetworkBrowseAction.NavigateUp) },
            onSwitchToClassic = { onAction(NetworkBrowseAction.ToggleCinemaUi) },
            onOpenTmdbKey = { showTmdbDialog = true },
            onOpenQuickSettings = onShowQuickSettings,
            modifier = Modifier.align(Alignment.TopCenter),
        )

        if (activeDetailEntry != null) {
            CinemaMovieDetailModal(
                entry = activeDetailEntry,
                logoStyle = state.preferences.networkLogoStyle,
                hazeState = hazeState,
                onDismiss = { activeDetailPath = null },
                onPlay = {
                    activeDetailPath = null
                    onAction(NetworkBrowseAction.PlayVideo(file = activeDetailEntry.file))
                },
            )
        }
    }

    if (showTmdbDialog) {
        TmdbApiKeyDialog(
            currentKey = state.preferences.tmdbApiKey,
            onDismiss = { showTmdbDialog = false },
            onSave = { key -> onAction(NetworkBrowseAction.UpdateTmdbApiKey(apiKey = key)) },
        )
    }
}

@Composable
private fun CinemaFloatingTopBar(
    title: String,
    videoCount: Int,
    totalBytes: Long,
    hasTmdbKey: Boolean,
    tmdbAuthError: Boolean,
    hazeState: HazeState,
    onNavigateUp: () -> Unit,
    onSwitchToClassic: () -> Unit,
    onOpenTmdbKey: () -> Unit,
    onOpenQuickSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val sizeText = remember(totalBytes) {
        formatTotalLibrarySize(totalBytes)
    }
    val subtitle = if (videoCount > 0) {
        val countText = pluralStringResource(
            R.plurals.cinema_titles_count,
            videoCount,
            videoCount,
        )
        listOf(
            countText,
            sizeText,
        ).filter { it.isNotEmpty() }.joinToString(separator = " · ")
    } else {
        ""
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .hazeBlur(
                input = HazeInput.Sources(state = hazeState),
                style = CinemaGlassStyles.TopBarBlur,
            )
            .background(CinemaColors.ObsidianBg.copy(alpha = 0.45f))
            .statusBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = 12.dp,
                    vertical = 10.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            GlassCircleIconButton(
                icon = NextIcons.ArrowBack,
                contentDescription = stringResource(id = R.string.navigate_up),
                hazeState = hazeState,
                onClick = onNavigateUp,
            )

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = CinemaColors.TextPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle.isNotEmpty()) {
                    Text(
                        text = subtitle,
                        color = CinemaColors.TextSecondary,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Box {
                GlassCircleIconButton(
                    icon = NextIcons.Key,
                    contentDescription = stringResource(id = R.string.tmdb_api_key),
                    hazeState = hazeState,
                    onClick = onOpenTmdbKey,
                )
                if (!hasTmdbKey || tmdbAuthError) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(5.dp)
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(
                                if (tmdbAuthError) {
                                    CinemaColors.AccentError
                                } else {
                                    CinemaColors.AccentWarning
                                },
                            ),
                    )
                }
            }

            GlassCircleIconButton(
                icon = NextIcons.Folder,
                contentDescription = stringResource(id = R.string.network_switch_to_classic),
                hazeState = hazeState,
                onClick = onSwitchToClassic,
            )

            GlassCircleIconButton(
                icon = NextIcons.Sensitivity,
                contentDescription = stringResource(id = R.string.quick_settings),
                hazeState = hazeState,
                onClick = onOpenQuickSettings,
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(0.75.dp)
                .background(CinemaColors.BorderHairline),
        )
    }
}

@Composable
private fun GlassCircleIconButton(
    icon: ImageVector,
    contentDescription: String,
    hazeState: HazeState,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(38.dp)
            .clip(CircleShape)
            .hazeGlass(
                input = HazeInput.Sources(state = hazeState),
                style = CinemaGlassStyles.PillGlass,
            )
            .background(Color.White.copy(alpha = 0.08f))
            .border(
                width = 0.75.dp,
                brush = CinemaColors.PillRimBrush,
                shape = CircleShape,
            )
            .clickable(onClick = onClick)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = CinemaColors.TextPrimary,
            modifier = Modifier.size(19.dp),
        )
    }
}

@Composable
private fun TmdbSetupBanner(
    isAuthError: Boolean,
    onConfigure: () -> Unit,
    onDismiss: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    val accent = if (isAuthError) CinemaColors.AccentError else CinemaColors.TextPrimary
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                if (isAuthError) {
                    CinemaColors.AccentError.copy(alpha = 0.14f)
                } else {
                    CinemaColors.GlassFillMid
                },
            )
            .border(
                width = 0.85.dp,
                color = if (isAuthError) {
                    CinemaColors.AccentError.copy(alpha = 0.36f)
                } else {
                    CinemaColors.BorderHighlight
                },
                shape = shape,
            )
            .padding(
                horizontal = 12.dp,
                vertical = 10.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = NextIcons.Key,
            contentDescription = null,
            tint = accent,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = stringResource(
                id = if (isAuthError) R.string.tmdb_api_key_invalid else R.string.tmdb_setup_prompt,
            ),
            color = CinemaColors.TextPrimary,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = stringResource(id = R.string.tmdb_setup_action),
            color = CinemaColors.ObsidianBg,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .clip(CircleShape)
                .background(accent)
                .clickable(onClick = onConfigure)
                .padding(
                    horizontal = 10.dp,
                    vertical = 5.dp,
                ),
        )
        if (!isAuthError) {
            Icon(
                imageVector = NextIcons.Close,
                contentDescription = stringResource(id = R.string.cancel),
                tint = CinemaColors.TextSecondary,
                modifier = Modifier
                    .size(18.dp)
                    .clickable(onClick = onDismiss),
            )
        }
    }
}

@Composable
private fun CinemaSpotlightHero(
    entry: CinemaVideoEntry,
    logoStyle: NetworkLogoStyle,
    canShuffle: Boolean,
    onShuffle: () -> Unit,
    onPlay: () -> Unit,
    onOpenDetails: () -> Unit,
) {
    val heroHazeState = rememberHazeState()
    val heroShape = remember { ContinuousRoundedCornerShape(24.dp) }
    val heroBg = entry.artwork?.backdropUrl?.takeIf { it.isNotEmpty() }
        ?: entry.artwork?.posterUrl?.takeIf { it.isNotEmpty() }
    val sizeText = remember(entry.file.size) {
        if (entry.file.size > 0L) Utils.formatFileSize(entry.file.size) else ""
    }
    val eyebrow = remember(
        entry.displayYear,
        entry.metadata,
    ) {
        buildList {
            entry.displayYear?.let { add(it.toString()) }
            if (entry.metadata.isSeries && entry.metadata.episodeCode.isNotEmpty()) {
                add(entry.metadata.episodeCode)
            }
            if (entry.metadata.codec.isNotEmpty()) add(entry.metadata.codec)
            addAll(entry.metadata.editions)
        }.joinToString(separator = " · ")
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(heroShape)
            .background(CinemaColors.CardSurface)
            .border(
                width = 1.dp,
                brush = CinemaColors.GlassCardBorderBrush,
                shape = heroShape,
            ),
    ) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .hazeSource(state = heroHazeState),
        ) {
            if (heroBg != null) {
                AsyncImage(
                    model = heroBg,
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
                                Color(0xFF09090B).copy(alpha = 0.42f),
                                Color(0xFF09090B).copy(alpha = 0.78f),
                                Color(0xFF09090B).copy(alpha = 0.96f),
                            ),
                        ),
                    ),
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CinemaPosterImage(
                    title = entry.displayTitle,
                    year = entry.displayYear,
                    posterUrl = entry.artwork?.posterUrl.orEmpty(),
                    modifier = Modifier
                        .width(92.dp)
                        .aspectRatio(2f / 3f)
                        .clip(RoundedCornerShape(12.dp))
                        .border(
                            width = 1.dp,
                            color = CinemaColors.BorderHighlight,
                            shape = RoundedCornerShape(12.dp),
                        )
                        .clickable(onClick = onOpenDetails),
                )

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (eyebrow.isNotEmpty()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(CinemaColors.AccentLiveDot),
                            )
                            Text(
                                text = eyebrow,
                                color = CinemaColors.TextSecondary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    Text(
                        text = entry.displayTitle,
                        color = CinemaColors.TextPrimary,
                        fontSize = 21.sp,
                        fontWeight = FontWeight.ExtraBold,
                        lineHeight = 25.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )

                    if (entry.metadata.isSeries && entry.metadata.episodeTitle.isNotEmpty()) {
                        Text(
                            text = entry.metadata.episodeTitle,
                            color = CinemaColors.TextSilver,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (entry.metadata.group.isNotEmpty()) {
                            Text(
                                text = entry.metadata.group,
                                color = CinemaColors.TextPrimary,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Color.White.copy(alpha = 0.12f))
                                    .border(
                                        width = 0.5.dp,
                                        color = CinemaColors.BorderHairline,
                                        shape = RoundedCornerShape(6.dp),
                                    )
                                    .padding(
                                        horizontal = 7.dp,
                                        vertical = 2.dp,
                                    ),
                            )
                        }
                        if (sizeText.isNotEmpty()) {
                            Text(
                                text = sizeText,
                                color = CinemaColors.TextSecondary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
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

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(CircleShape)
                        .background(CinemaColors.PlayPrimaryBg)
                        .clickable(onClick = onPlay)
                        .padding(vertical = 11.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = NextIcons.Play,
                        contentDescription = null,
                        tint = CinemaColors.PlayPrimaryContent,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = stringResource(id = R.string.cinema_play_now),
                        color = CinemaColors.PlayPrimaryContent,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }

                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .hazeGlass(
                            input = HazeInput.Sources(state = heroHazeState),
                            style = CinemaGlassStyles.HeroActionGlass,
                        )
                        .background(Color.White.copy(alpha = 0.10f))
                        .border(
                            width = 0.75.dp,
                            brush = CinemaColors.PillRimBrush,
                            shape = CircleShape,
                        )
                        .clickable(onClick = onOpenDetails)
                        .padding(
                            horizontal = 16.dp,
                            vertical = 11.dp,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = NextIcons.Info,
                        contentDescription = null,
                        tint = CinemaColors.TextPrimary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(id = R.string.cinema_details),
                        color = CinemaColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }

                if (canShuffle) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .hazeGlass(
                                input = HazeInput.Sources(state = heroHazeState),
                                style = CinemaGlassStyles.HeroActionGlass,
                            )
                            .background(Color.White.copy(alpha = 0.10f))
                            .border(
                                width = 0.75.dp,
                                brush = CinemaColors.PillRimBrush,
                                shape = CircleShape,
                            )
                            .clickable(onClick = onShuffle),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = NextIcons.Shuffle,
                            contentDescription = stringResource(
                                id = R.string.cinema_shuffle_spotlight,
                            ),
                            tint = CinemaColors.TextPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CinemaRecentStrip(
    entries: List<CinemaVideoEntry>,
    onOpenEntry: (CinemaVideoEntry) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = stringResource(id = R.string.cinema_recently_played),
            color = CinemaColors.TextSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.7.sp,
        )
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(
                items = entries,
                key = { "recent_${it.file.path}" },
            ) { entry ->
                Column(
                    modifier = Modifier
                        .width(104.dp)
                        .clickable { onOpenEntry(entry) },
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(2f / 3f)
                            .clip(RoundedCornerShape(12.dp))
                            .border(
                                width = 0.75.dp,
                                color = CinemaColors.BorderHairline,
                                shape = RoundedCornerShape(12.dp),
                            ),
                    ) {
                        CinemaPosterImage(
                            title = entry.displayTitle,
                            year = entry.displayYear,
                            posterUrl = entry.artwork?.posterUrl.orEmpty(),
                            modifier = Modifier.fillMaxSize(),
                        )
                        val badge = entry.metadata.episodeCode.ifEmpty {
                            if (entry.metadata.resolution == "4K") {
                                "4K UHD"
                            } else {
                                entry.metadata.resolution
                            }
                        }
                        if (badge.isNotEmpty()) {
                            CornerGlassBadge(
                                text = badge,
                                highlight = entry.metadata.resolution == "4K" ||
                                    entry.metadata.isSeries,
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(6.dp),
                            )
                        }
                        entry.playedPercentage?.let { pct ->
                            WatchedProgressBar(
                                progress = pct,
                                modifier = Modifier.align(Alignment.BottomCenter),
                            )
                        }
                    }
                    Text(
                        text = entry.displayTitle,
                        color = CinemaColors.TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun CinemaFoldersStrip(
    folders: List<NetworkFile>,
    onOpenFolder: (NetworkFile) -> Unit,
) {
    val context = LocalContext.current
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "${stringResource(id = R.string.cinema_folders)} (${folders.size})",
            color = CinemaColors.TextSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.7.sp,
        )
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(
                items = folders,
                key = { "folder_${it.path}" },
            ) { folder ->
                val shape = RoundedCornerShape(14.dp)
                Row(
                    modifier = Modifier
                        .clip(shape)
                        .background(CinemaColors.GlassFill)
                        .border(
                            width = 0.75.dp,
                            brush = CinemaColors.PillRimBrush,
                            shape = shape,
                        )
                        .clickable { onOpenFolder(folder) }
                        .padding(
                            horizontal = 12.dp,
                            vertical = 10.dp,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = NextIcons.Folder,
                        contentDescription = null,
                        tint = CinemaColors.TextSilver,
                        modifier = Modifier.size(18.dp),
                    )
                    Column {
                        Text(
                            text = folder.name,
                            color = CinemaColors.TextPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        folder.modified?.let { millis ->
                            val dateStr = remember(millis) {
                                DateFormat.getMediumDateFormat(context).format(Date(millis))
                            }
                            Text(
                                text = dateStr,
                                color = CinemaColors.TextMuted,
                                fontSize = 10.sp,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CinemaControlsBar(
    searchQuery: String,
    logoStyle: NetworkLogoStyle,
    sortBy: Sort.By,
    sortOrder: Sort.Order,
    isGrid: Boolean,
    onSearchChange: (String) -> Unit,
    onLogoStyleChange: (NetworkLogoStyle) -> Unit,
    onToggleSort: (Sort.By) -> Unit,
    onToggleLayout: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val searchShape = RoundedCornerShape(10.dp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(searchShape)
                .background(CinemaColors.GlassFill)
                .border(
                    width = 0.85.dp,
                    color = CinemaColors.BorderHairline,
                    shape = searchShape,
                )
                .padding(
                    horizontal = 12.dp,
                    vertical = 9.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = NextIcons.Search,
                contentDescription = null,
                tint = CinemaColors.TextMuted,
                modifier = Modifier.size(17.dp),
            )
            Box(modifier = Modifier.weight(1f)) {
                if (searchQuery.isEmpty()) {
                    Text(
                        text = stringResource(id = R.string.cinema_search_placeholder),
                        color = CinemaColors.TextMuted,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = searchQuery,
                    onValueChange = onSearchChange,
                    singleLine = true,
                    textStyle = TextStyle(
                        color = CinemaColors.TextPrimary,
                        fontSize = 13.sp,
                    ),
                    cursorBrush = SolidColor(CinemaColors.AccentWhite),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (searchQuery.isNotEmpty()) {
                Icon(
                    imageVector = NextIcons.Close,
                    contentDescription = stringResource(id = R.string.cinema_clear_search),
                    tint = CinemaColors.TextSecondary,
                    modifier = Modifier
                        .size(17.dp)
                        .clickable { onSearchChange("") },
                )
            }
        }

        val groupShape = RoundedCornerShape(10.dp)
        val itemShape = RoundedCornerShape(7.5.dp)
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            item(key = "logo_style_group") {
                Row(
                    modifier = Modifier
                        .clip(groupShape)
                        .background(CinemaColors.GlassFill)
                        .border(
                            width = 0.85.dp,
                            color = CinemaColors.BorderHairline,
                            shape = groupShape,
                        )
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    NetworkLogoStyle.entries.forEach { style ->
                        val selected = style == logoStyle
                        val labelRes = when (style) {
                            NetworkLogoStyle.BRAND -> R.string.network_logo_style_brand
                            NetworkLogoStyle.MONO -> R.string.network_logo_style_mono
                            NetworkLogoStyle.PILLS -> R.string.network_logo_style_pills
                        }
                        Text(
                            text = stringResource(id = labelRes),
                            color = if (selected) {
                                CinemaColors.TextPrimary
                            } else {
                                CinemaColors.TextMuted
                            },
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            modifier = Modifier
                                .clip(itemShape)
                                .background(
                                    if (selected) {
                                        CinemaColors.GlassFillActive
                                    } else {
                                        Color.Transparent
                                    },
                                )
                                .border(
                                    width = if (selected) 0.75.dp else 0.dp,
                                    color = if (selected) {
                                        Color.White.copy(alpha = 0.18f)
                                    } else {
                                        Color.Transparent
                                    },
                                    shape = itemShape,
                                )
                                .clickable { onLogoStyleChange(style) }
                                .padding(
                                    horizontal = 10.dp,
                                    vertical = 5.dp,
                                ),
                        )
                    }
                }
            }

            item(key = "sort_group") {
                Row(
                    modifier = Modifier
                        .clip(groupShape)
                        .background(CinemaColors.GlassFill)
                        .border(
                            width = 0.85.dp,
                            color = CinemaColors.BorderHairline,
                            shape = groupShape,
                        )
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    SortGlassPill(
                        label = stringResource(id = R.string.cinema_sort_name),
                        active = sortBy == Sort.By.TITLE,
                        ascending = sortOrder == Sort.Order.ASCENDING,
                        onClick = { onToggleSort(Sort.By.TITLE) },
                    )
                    SortGlassPill(
                        label = stringResource(id = R.string.cinema_sort_size),
                        active = sortBy == Sort.By.SIZE,
                        ascending = sortOrder == Sort.Order.ASCENDING,
                        onClick = { onToggleSort(Sort.By.SIZE) },
                    )
                    SortGlassPill(
                        label = stringResource(id = R.string.cinema_sort_date),
                        active = sortBy == Sort.By.DATE,
                        ascending = sortOrder == Sort.Order.ASCENDING,
                        onClick = { onToggleSort(Sort.By.DATE) },
                    )
                }
            }

            item(key = "layout_toggle") {
                Row(
                    modifier = Modifier
                        .clip(groupShape)
                        .background(CinemaColors.GlassFill)
                        .border(
                            width = 0.85.dp,
                            color = CinemaColors.BorderHairline,
                            shape = groupShape,
                        )
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(itemShape)
                            .background(
                                if (isGrid) CinemaColors.GlassFillActive else Color.Transparent,
                            )
                            .border(
                                width = if (isGrid) 0.75.dp else 0.dp,
                                color = if (isGrid) {
                                    Color.White.copy(alpha = 0.18f)
                                } else {
                                    Color.Transparent
                                },
                                shape = itemShape,
                            )
                            .clickable { if (!isGrid) onToggleLayout() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = NextIcons.GridView,
                            contentDescription = stringResource(id = R.string.cinema_view_grid),
                            tint = if (isGrid) CinemaColors.TextPrimary else CinemaColors.TextMuted,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(itemShape)
                            .background(
                                if (!isGrid) CinemaColors.GlassFillActive else Color.Transparent,
                            )
                            .border(
                                width = if (!isGrid) 0.75.dp else 0.dp,
                                color = if (!isGrid) {
                                    Color.White.copy(alpha = 0.18f)
                                } else {
                                    Color.Transparent
                                },
                                shape = itemShape,
                            )
                            .clickable { if (isGrid) onToggleLayout() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = NextIcons.ViewList,
                            contentDescription = stringResource(id = R.string.cinema_view_list),
                            tint = if (!isGrid) {
                                CinemaColors.TextPrimary
                            } else {
                                CinemaColors.TextMuted
                            },
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SortGlassPill(
    label: String,
    active: Boolean,
    ascending: Boolean,
    onClick: () -> Unit,
) {
    val itemShape = RoundedCornerShape(7.5.dp)
    Row(
        modifier = Modifier
            .clip(itemShape)
            .background(if (active) CinemaColors.GlassFillActive else Color.Transparent)
            .border(
                width = if (active) 0.75.dp else 0.dp,
                color = if (active) Color.White.copy(alpha = 0.18f) else Color.Transparent,
                shape = itemShape,
            )
            .clickable(onClick = onClick)
            .padding(
                horizontal = 10.dp,
                vertical = 5.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(
            text = label,
            color = if (active) CinemaColors.TextPrimary else CinemaColors.TextMuted,
            fontSize = 12.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
        )
        if (active) {
            Icon(
                imageVector = if (ascending) NextIcons.ArrowUpward else NextIcons.ArrowDownward,
                contentDescription = null,
                tint = CinemaColors.TextPrimary,
                modifier = Modifier.size(12.dp),
            )
        }
    }
}

@Composable
private fun CinemaPosterCard(
    entry: CinemaVideoEntry,
    logoStyle: NetworkLogoStyle,
    onClick: () -> Unit,
) {
    val cardShape = remember { ContinuousRoundedCornerShape(16.dp) }
    val sizeText = remember(entry.file.size) {
        if (entry.file.size > 0L) Utils.formatFileSize(entry.file.size) else ""
    }
    val topLeftBadge = remember(entry.metadata) {
        when {
            entry.metadata.isSeries && entry.metadata.episodeCode.isNotEmpty() ->
                entry.metadata.episodeCode

            entry.metadata.resolution == "4K" -> "4K UHD"

            else -> entry.metadata.resolution
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(CinemaColors.CardSurface)
            .border(
                width = 0.75.dp,
                brush = CinemaColors.GlassCardBorderBrush,
                shape = cardShape,
            )
            .clickable(onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f),
        ) {
            CinemaPosterImage(
                title = entry.displayTitle,
                year = entry.displayYear,
                posterUrl = entry.artwork?.posterUrl.orEmpty(),
                modifier = Modifier.fillMaxSize(),
            )

            if (topLeftBadge.isNotEmpty()) {
                CornerGlassBadge(
                    text = topLeftBadge,
                    highlight = entry.metadata.resolution == "4K" || entry.metadata.isSeries,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(7.dp),
                )
            }
            if (sizeText.isNotEmpty()) {
                CornerGlassBadge(
                    text = sizeText,
                    highlight = false,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(7.dp),
                )
            }
            entry.playedPercentage?.let { pct ->
                WatchedProgressBar(
                    progress = pct,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Text(
                    text = entry.displayTitle,
                    color = CinemaColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    lineHeight = 16.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                entry.displayYear?.let { year ->
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = year.toString(),
                        color = CinemaColors.TextMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            if (entry.metadata.isSeries && entry.metadata.episodeTitle.isNotEmpty()) {
                Text(
                    text = entry.metadata.episodeTitle,
                    color = CinemaColors.TextSecondary,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            MediaFlagRow(
                metadata = entry.metadata,
                logoStyle = logoStyle,
                size = MediaFlagSize.CARD,
                modifier = Modifier.fillMaxWidth(),
            )

            if (entry.metadata.group.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp)
                        .height(0.75.dp)
                        .background(CinemaColors.BorderDivider),
                )
                Text(
                    text = entry.metadata.group,
                    color = CinemaColors.TextMuted,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun CinemaListRow(
    entry: CinemaVideoEntry,
    logoStyle: NetworkLogoStyle,
    onOpenDetails: () -> Unit,
    onPlay: () -> Unit,
) {
    val rowShape = remember { ContinuousRoundedCornerShape(16.dp) }
    val sizeText = remember(entry.file.size) {
        if (entry.file.size > 0L) Utils.formatFileSize(entry.file.size) else ""
    }
    val subtitle = remember(
        entry.displayYear,
        entry.metadata,
    ) {
        buildList {
            if (entry.metadata.isSeries && entry.metadata.episodeCode.isNotEmpty()) {
                add(entry.metadata.episodeCode)
            }
            if (entry.metadata.isSeries && entry.metadata.episodeTitle.isNotEmpty()) {
                add(entry.metadata.episodeTitle)
            }
            entry.displayYear?.let { add(it.toString()) }
            if (entry.metadata.group.isNotEmpty()) add(entry.metadata.group)
            addAll(entry.metadata.editions)
        }.joinToString(separator = " · ")
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(rowShape)
            .background(CinemaColors.CardSurface)
            .border(
                width = 0.75.dp,
                brush = CinemaColors.GlassCardBorderBrush,
                shape = rowShape,
            )
            .clickable(onClick = onOpenDetails)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .width(50.dp)
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(8.dp)),
        ) {
            CinemaPosterImage(
                title = entry.displayTitle,
                year = entry.displayYear,
                posterUrl = entry.artwork?.posterUrl.orEmpty(),
                modifier = Modifier.fillMaxSize(),
            )
            entry.playedPercentage?.let { pct ->
                WatchedProgressBar(
                    progress = pct,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = entry.displayTitle,
                color = CinemaColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotEmpty()) {
                Text(
                    text = subtitle,
                    color = CinemaColors.TextSecondary,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            MediaFlagRow(
                metadata = entry.metadata,
                logoStyle = logoStyle,
                size = MediaFlagSize.CARD,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Column(
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (sizeText.isNotEmpty()) {
                Text(
                    text = sizeText,
                    color = CinemaColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.12f))
                    .border(
                        width = 0.75.dp,
                        color = CinemaColors.BorderHighlight,
                        shape = CircleShape,
                    )
                    .clickable(onClick = onPlay),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = NextIcons.Play,
                    contentDescription = stringResource(id = R.string.cinema_play_now),
                    tint = CinemaColors.TextPrimary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
internal fun CinemaPosterImage(
    title: String,
    year: Int?,
    posterUrl: String,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.background(
            brush = Brush.verticalGradient(
                colors = listOf(
                    CinemaColors.PosterFallbackTop,
                    CinemaColors.PosterFallbackBottom,
                ),
            ),
        ),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = title,
                color = CinemaColors.TextPrimary.copy(alpha = 0.85f),
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            year?.let {
                Text(
                    text = it.toString(),
                    color = CinemaColors.TextMuted,
                    fontSize = 10.sp,
                )
            }
        }
        if (posterUrl.isNotEmpty()) {
            AsyncImage(
                model = posterUrl,
                contentDescription = title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun CornerGlassBadge(
    text: String,
    highlight: Boolean,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(8.dp)
    Text(
        text = text,
        color = if (highlight) CinemaColors.AccentWhite else CinemaColors.TextSilver,
        fontSize = 10.sp,
        fontFamily = FontFamily.Monospace,
        fontWeight = if (highlight) FontWeight.SemiBold else FontWeight.Medium,
        letterSpacing = 0.3.sp,
        modifier = modifier
            .clip(shape)
            .background(CinemaColors.GlassOverlay)
            .border(
                width = 0.85.dp,
                color = if (highlight) {
                    Color.White.copy(alpha = 0.28f)
                } else {
                    Color.White.copy(alpha = 0.18f)
                },
                shape = shape,
            )
            .padding(
                horizontal = 7.dp,
                vertical = 3.dp,
            ),
    )
}

@Composable
private fun WatchedProgressBar(
    progress: Float,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(3.dp)
            .background(Color.Black.copy(alpha = 0.55f)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(
                    progress.coerceIn(
                        0f,
                        1f,
                    ),
                )
                .fillMaxHeight()
                .background(CinemaColors.AccentWhite),
        )
    }
}

private fun formatTotalLibrarySize(bytes: Long): String {
    if (bytes <= 0L) return ""
    val tb = bytes / (1024.0 * 1024.0 * 1024.0 * 1024.0)
    if (tb >= 1.0) {
        return String.format(
            Locale.ROOT,
            "%.2f TB",
            tb,
        )
    }
    val gb = bytes / (1024.0 * 1024.0 * 1024.0)
    return if (gb >= 1.0) {
        String.format(
            Locale.ROOT,
            "%.1f GB",
            gb,
        )
    } else {
        Utils.formatFileSize(bytes)
    }
}

@Composable
private fun CinemaErrorState(
    error: NetworkBrowseError,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(horizontal = 32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = stringResource(id = R.string.failed_to_load_folder),
            color = CinemaColors.TextPrimary,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = if (error.hostKeyMismatch != null) {
                stringResource(id = R.string.host_key_mismatch)
            } else {
                error.message ?: stringResource(id = R.string.connection_failed)
            },
            color = CinemaColors.TextSecondary,
            fontSize = 13.sp,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(16.dp))
        Button(onClick = onRetry) {
            Text(text = stringResource(id = R.string.retry))
        }
    }
}
