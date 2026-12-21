package dev.anilbeesetti.nextplayer.feature.player.ui

import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import dev.anilbeesetti.nextplayer.core.media.subtitle.ExtractedSubtitleFile
import dev.anilbeesetti.nextplayer.core.media.subtitle.ParsedMediaQuery
import dev.anilbeesetti.nextplayer.core.media.subtitle.SubSourceClient
import dev.anilbeesetti.nextplayer.core.media.subtitle.SubSourceError
import dev.anilbeesetti.nextplayer.core.media.subtitle.SubSourceException
import dev.anilbeesetti.nextplayer.core.media.subtitle.SubSourceLanguages
import dev.anilbeesetti.nextplayer.core.media.subtitle.SubSourceMedia
import dev.anilbeesetti.nextplayer.core.media.subtitle.SubSourcePreviewLine
import dev.anilbeesetti.nextplayer.core.media.subtitle.SubSourceQueryParser
import dev.anilbeesetti.nextplayer.core.media.subtitle.SubSourceSort
import dev.anilbeesetti.nextplayer.core.media.subtitle.SubSourceSubtitle
import dev.anilbeesetti.nextplayer.core.ui.R
import dev.anilbeesetti.nextplayer.core.ui.components.NextOutlinedTextField
import dev.anilbeesetti.nextplayer.core.ui.designsystem.NextIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun BoxScope.SubSourceSubtitleSearchView(
    modifier: Modifier = Modifier,
    show: Boolean,
    videoTitle: String,
    apiKey: String,
    defaultLanguage: String,
    onSaveApiKey: (String) -> Unit,
    onSubtitleReady: (Uri, String) -> Unit,
    onBack: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val client = remember { SubSourceClient() }

    val parsedInitial = remember(videoTitle) {
        SubSourceQueryParser.parse(videoTitle)
    }

    var searchQuery by remember(videoTitle) { mutableStateOf(value = parsedInitial.query) }
    var selectedLanguage by remember(defaultLanguage) { mutableStateOf(value = defaultLanguage) }
    var selectedSort by remember { mutableStateOf(value = SubSourceSort.POPULAR) }
    var showLanguageMenu by remember { mutableStateOf(value = false) }
    var showSortMenu by remember { mutableStateOf(value = false) }

    var movies by remember { mutableStateOf<List<SubSourceMedia>>(value = emptyList()) }
    var selectedMovie by remember { mutableStateOf<SubSourceMedia?>(value = null) }
    var subtitles by remember { mutableStateOf<List<SubSourceSubtitle>>(value = emptyList()) }
    var activeSubtitleForFiles by remember { mutableStateOf<SubSourceSubtitle?>(value = null) }
    var archiveFiles by remember {
        mutableStateOf<List<ExtractedSubtitleFile>>(value = emptyList())
    }

    var isLoadingMovies by remember { mutableStateOf(value = false) }
    var isLoadingSubtitles by remember { mutableStateOf(value = false) }
    var isDownloading by remember { mutableStateOf(value = false) }
    var errorMessage by remember { mutableStateOf<String?>(value = null) }
    var hasSearched by remember { mutableStateOf(value = false) }
    var autoSearchedForTitle by remember { mutableStateOf<String?>(value = null) }
    var expandedPreviewId by remember { mutableStateOf<Long?>(value = null) }

    var keyInput by remember { mutableStateOf(value = "") }

    fun loadSubtitlesFor(
        movie: SubSourceMedia,
        language: String = selectedLanguage,
        sort: SubSourceSort = selectedSort,
    ) {
        scope.launch {
            isLoadingSubtitles = true
            errorMessage = null
            expandedPreviewId = null
            val result = client.listSubtitles(
                movieId = movie.movieId,
                language = language.ifBlank { null },
                sort = sort,
                apiKey = apiKey,
            )
            isLoadingSubtitles = false
            result.onSuccess { list ->
                subtitles = SubSourceQueryParser.sortSubtitles(
                    subtitles = list,
                    parsed = parsedInitial,
                )
            }.onFailure { throwable ->
                errorMessage = throwable.toSubSourceMessage(context)
            }
        }
    }

    fun runSearch(query: String = searchQuery) {
        val trimmed = query.trim()
        if (trimmed.isEmpty() || apiKey.isBlank()) return
        scope.launch {
            isLoadingMovies = true
            errorMessage = null
            hasSearched = true
            selectedMovie = null
            subtitles = emptyList()
            expandedPreviewId = null
            activeSubtitleForFiles = null
            archiveFiles = emptyList()

            val effectiveParsed = if (trimmed == parsedInitial.query) {
                parsedInitial
            } else {
                SubSourceQueryParser.parse(trimmed)
            }
            val result = client.searchMovies(
                query = trimmed,
                apiKey = apiKey,
            )
            isLoadingMovies = false
            result.onSuccess { rawMovies ->
                val sorted = SubSourceQueryParser.sortMovies(
                    movies = rawMovies,
                    parsed = effectiveParsed,
                )
                movies = sorted
                val autoTarget = pickAutoSelectedMovie(
                    movies = sorted,
                    parsed = effectiveParsed,
                )
                if (autoTarget != null) {
                    selectedMovie = autoTarget
                    loadSubtitlesFor(movie = autoTarget)
                }
            }.onFailure { throwable ->
                errorMessage = throwable.toSubSourceMessage(context)
            }
        }
    }

    fun applyExtractedSubtitle(
        subtitle: SubSourceSubtitle,
        extracted: ExtractedSubtitleFile,
    ) {
        scope.launch {
            isDownloading = true
            errorMessage = null
            val savedResult = withContext(Dispatchers.IO) {
                runCatching {
                    client.persistSubtitleFile(
                        filesDir = context.filesDir,
                        subtitleId = subtitle.subtitleId,
                        extracted = extracted,
                    )
                }
            }
            isDownloading = false
            savedResult.onSuccess { file ->
                onSubtitleReady(
                    file.toUri(),
                    extracted.fileName,
                )
                Toast.makeText(
                    context,
                    context.getString(
                        R.string.subsource_loaded,
                        extracted.fileName,
                    ),
                    Toast.LENGTH_SHORT,
                ).show()
                onDismiss()
            }.onFailure { throwable ->
                errorMessage = throwable.toSubSourceMessage(context)
            }
        }
    }

    fun downloadSubtitle(subtitle: SubSourceSubtitle) {
        scope.launch {
            isDownloading = true
            errorMessage = null
            val result = client.downloadSubtitleFiles(
                subtitle = subtitle,
                apiKey = apiKey,
            )
            isDownloading = false
            result.onSuccess { files ->
                if (files.size == 1) {
                    applyExtractedSubtitle(
                        subtitle = subtitle,
                        extracted = files.first(),
                    )
                } else {
                    val sortedFiles = sortArchiveFilesForEpisode(
                        files = files,
                        parsed = parsedInitial,
                    )
                    activeSubtitleForFiles = subtitle
                    archiveFiles = sortedFiles
                }
            }.onFailure { throwable ->
                errorMessage = throwable.toSubSourceMessage(context)
            }
        }
    }

    LaunchedEffect(
        show,
        apiKey,
        videoTitle,
    ) {
        if (show && apiKey.isNotBlank() && searchQuery.isNotBlank() &&
            autoSearchedForTitle != videoTitle
        ) {
            autoSearchedForTitle = videoTitle
            runSearch(query = searchQuery)
        }
    }

    val headerTitle = when {
        activeSubtitleForFiles != null -> stringResource(R.string.subsource_choose_file_title)
        selectedMovie != null -> selectedMovie!!.title
        else -> stringResource(R.string.subsource_search_title)
    }

    val handleBack: () -> Unit = {
        when {
            activeSubtitleForFiles != null -> {
                activeSubtitleForFiles = null
                archiveFiles = emptyList()
            }

            selectedMovie != null && movies.size > 1 -> {
                selectedMovie = null
                subtitles = emptyList()
            }

            else -> onBack()
        }
    }

    OverlayView(
        modifier = modifier,
        show = show,
        title = null,
    ) {
        OverlayTitle(
            title = headerTitle,
            onBack = handleBack,
        )

        if (apiKey.isBlank()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.subsource_missing_key_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = stringResource(R.string.subsource_missing_key_message),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                NextOutlinedTextField(
                    value = keyInput,
                    onValueChange = { keyInput = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = {
                        Text(text = stringResource(R.string.subsource_api_key_hint))
                    },
                    visualTransformation = PasswordVisualTransformation(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TextButton(
                        onClick = {
                            val clipboard = context.getSystemService(
                                Context.CLIPBOARD_SERVICE,
                            ) as? ClipboardManager
                            val pasted = clipboard?.primaryClip
                                ?.getItemAt(0)
                                ?.coerceToText(context)
                                ?.toString()
                                ?.trim()
                            if (!pasted.isNullOrEmpty()) {
                                keyInput = pasted
                            }
                        },
                    ) { Text(text = stringResource(R.string.paste)) }
                    Spacer(modifier = Modifier.weight(weight = 1f))
                    FilledTonalButton(
                        enabled = keyInput.isNotBlank(),
                        onClick = {
                            val trimmed = keyInput.trim()
                            onSaveApiKey(trimmed)
                            keyInput = ""
                        },
                    ) { Text(text = stringResource(R.string.subsource_save_key)) }
                }
            }
            return@OverlayView
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(weight = 1f),
        ) {
            if (activeSubtitleForFiles == null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    NextOutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        modifier = Modifier.weight(weight = 1f),
                        singleLine = true,
                        placeholder = {
                            Text(text = stringResource(R.string.subsource_search_hint))
                        },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(
                            onSearch = { runSearch(query = searchQuery) },
                        ),
                    )
                    FilledTonalIconButton(
                        enabled = searchQuery.isNotBlank() && !isLoadingMovies,
                        onClick = { runSearch(query = searchQuery) },
                    ) {
                        Icon(
                            imageVector = NextIcons.Search,
                            contentDescription = stringResource(R.string.subsource_search_action),
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(state = rememberScrollState())
                        .padding(
                            horizontal = 16.dp,
                            vertical = 4.dp,
                        ),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box {
                        val langLabel = if (selectedLanguage.isBlank()) {
                            stringResource(R.string.subsource_language_all)
                        } else {
                            SubSourceLanguages.displayNameFor(selectedLanguage)
                        }
                        FilterChip(
                            selected = selectedLanguage.isNotBlank(),
                            onClick = { showLanguageMenu = true },
                            label = { Text(text = langLabel) },
                        )
                        DropdownMenu(
                            expanded = showLanguageMenu,
                            onDismissRequest = { showLanguageMenu = false },
                        ) {
                            SubSourceLanguages.ALL.forEach { option ->
                                val label = if (option.apiValue.isEmpty()) {
                                    stringResource(R.string.subsource_language_all)
                                } else {
                                    option.displayName
                                }
                                DropdownMenuItem(
                                    text = { Text(text = label) },
                                    onClick = {
                                        showLanguageMenu = false
                                        selectedLanguage = option.apiValue
                                        selectedMovie?.let { movie ->
                                            loadSubtitlesFor(
                                                movie = movie,
                                                language = option.apiValue,
                                            )
                                        }
                                    },
                                )
                            }
                        }
                    }

                    Box {
                        FilterChip(
                            selected = false,
                            onClick = { showSortMenu = true },
                            label = { Text(text = sortLabel(selectedSort)) },
                        )
                        DropdownMenu(
                            expanded = showSortMenu,
                            onDismissRequest = { showSortMenu = false },
                        ) {
                            SubSourceSort.entries.forEach { sort ->
                                DropdownMenuItem(
                                    text = { Text(text = sortLabel(sort)) },
                                    onClick = {
                                        showSortMenu = false
                                        selectedSort = sort
                                        selectedMovie?.let { movie ->
                                            loadSubtitlesFor(
                                                movie = movie,
                                                sort = sort,
                                            )
                                        }
                                    },
                                )
                            }
                        }
                    }

                    parsedInitial.episodeTag?.let { tag ->
                        FilterChip(
                            selected = true,
                            onClick = {},
                            label = { Text(text = tag) },
                        )
                    }
                }
            }

            if (isDownloading) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                )
                Text(
                    text = stringResource(R.string.subsource_downloading),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(
                        horizontal = 16.dp,
                        vertical = 4.dp,
                    ),
                )
            }

            errorMessage?.let { message ->
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            horizontal = 16.dp,
                            vertical = 6.dp,
                        ),
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                ) {
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }

            when {
                isLoadingMovies || isLoadingSubtitles -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(28.dp))
                        Text(
                            text = if (isLoadingMovies) {
                                stringResource(R.string.subsource_searching)
                            } else {
                                stringResource(R.string.subsource_loading_subtitles)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                activeSubtitleForFiles != null -> {
                    val subtitle = activeSubtitleForFiles!!
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(weight = 1f),
                    ) {
                        items(items = archiveFiles) { file ->
                            val isEpisodeMatch = SubSourceQueryParser.isEpisodeMatch(
                                text = file.fileName,
                                season = parsedInitial.season,
                                episode = parsedInitial.episode,
                            )
                            ArchiveSubtitleFileRow(
                                fileName = file.fileName,
                                isMatch = isEpisodeMatch,
                                enabled = !isDownloading,
                                onClick = {
                                    applyExtractedSubtitle(
                                        subtitle = subtitle,
                                        extracted = file,
                                    )
                                },
                            )
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 16.dp),
                            )
                        }
                    }
                }

                selectedMovie != null -> {
                    if (subtitles.isEmpty()) {
                        EmptyStateMessage(
                            text = stringResource(R.string.subsource_no_subtitles),
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(weight = 1f),
                        ) {
                            items(
                                items = subtitles,
                                key = { it.subtitleId },
                            ) { subtitle ->
                                val isMatch = SubSourceQueryParser.isStrongMatch(
                                    subtitle = subtitle,
                                    parsed = parsedInitial,
                                )
                                SubtitleResultRow(
                                    subtitle = subtitle,
                                    isMatch = isMatch,
                                    isPreviewExpanded = expandedPreviewId == subtitle.subtitleId,
                                    enabled = !isDownloading,
                                    onTogglePreview = {
                                        expandedPreviewId =
                                            if (expandedPreviewId == subtitle.subtitleId) {
                                                null
                                            } else {
                                                subtitle.subtitleId
                                            }
                                    },
                                    onClick = { downloadSubtitle(subtitle) },
                                )
                                HorizontalDivider(
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                )
                            }
                        }
                    }
                }

                movies.isNotEmpty() -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(weight = 1f),
                    ) {
                        items(
                            items = movies,
                            key = { it.movieId },
                        ) { movie ->
                            MovieResultRow(
                                movie = movie,
                                onClick = {
                                    selectedMovie = movie
                                    loadSubtitlesFor(movie = movie)
                                },
                            )
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 16.dp),
                            )
                        }
                    }
                }

                hasSearched && errorMessage == null -> {
                    EmptyStateMessage(
                        text = stringResource(R.string.subsource_no_movies),
                    )
                }
            }
        }
    }
}

@Composable
private fun MovieResultRow(
    movie: SubSourceMedia,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(
                horizontal = 16.dp,
                vertical = 10.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = if (movie.releaseYear != null) {
                "${movie.title} (${movie.releaseYear})"
            } else {
                movie.title
            },
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val typeText = if (movie.season != null) {
                stringResource(
                    R.string.subsource_season_label,
                    movie.season!!,
                )
            } else {
                stringResource(R.string.subsource_movie_label)
            }
            Text(
                text = typeText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = stringResource(
                    R.string.subsource_sub_count,
                    movie.subtitleCount,
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            movie.imdbId?.let { imdb ->
                Text(
                    text = imdb,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SubtitleResultRow(
    subtitle: SubSourceSubtitle,
    isMatch: Boolean,
    isPreviewExpanded: Boolean,
    enabled: Boolean,
    onTogglePreview: () -> Unit,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                enabled = enabled,
                onClick = onClick,
            )
            .padding(
                horizontal = 16.dp,
                vertical = 10.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = subtitle.displayTitle,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (isMatch) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(weight = 1f),
            )
            if (isMatch) {
                SmallTag(
                    text = stringResource(R.string.subsource_match_badge),
                    highlighted = true,
                )
            }
            if (subtitle.previewLines.isNotEmpty()) {
                IconButton(
                    onClick = onTogglePreview,
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(
                        imageVector = if (isPreviewExpanded) {
                            NextIcons.VisibilityOff
                        } else {
                            NextIcons.Visibility
                        },
                        contentDescription = stringResource(
                            if (isPreviewExpanded) {
                                R.string.subsource_preview_hide
                            } else {
                                R.string.subsource_preview_show
                            },
                        ),
                        tint = if (isPreviewExpanded) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
        Row(
            modifier = Modifier.horizontalScroll(state = rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = SubSourceLanguages.displayNameFor(subtitle.language),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            subtitle.productionType?.let { SmallTag(text = it) }
            subtitle.releaseType?.let { SmallTag(text = it) }
            if (subtitle.hearingImpaired) SmallTag(text = "HI")
            if (subtitle.foreignParts) SmallTag(text = "FP")
            Text(
                text = stringResource(
                    R.string.subsource_downloads_count,
                    subtitle.downloads,
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (subtitle.ratingGood > 0 || subtitle.ratingBad > 0) {
                Text(
                    text = "+${subtitle.ratingGood}/-${subtitle.ratingBad}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            subtitle.uploaderName?.let { uploader ->
                Text(
                    text = uploader,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        subtitle.commentary?.let { note ->
            Text(
                text = note,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        AnimatedVisibility(
            visible = isPreviewExpanded && subtitle.previewLines.isNotEmpty(),
        ) {
            SubtitlePreviewBox(
                lines = subtitle.previewLines,
            )
        }
    }
}

@Composable
private fun SubtitlePreviewBox(
    lines: List<SubSourcePreviewLine>,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp),
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(
            modifier = Modifier.padding(
                horizontal = 10.dp,
                vertical = 8.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            lines.forEach { cue ->
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Text(
                        text = cue.timestamp,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFeatureSettings = "tnum",
                        ),
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = cue.text,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(weight = 1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun ArchiveSubtitleFileRow(
    fileName: String,
    isMatch: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                enabled = enabled,
                onClick = onClick,
            )
            .padding(
                horizontal = 16.dp,
                vertical = 12.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = fileName,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (isMatch) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(weight = 1f),
        )
        if (isMatch) {
            SmallTag(
                text = stringResource(R.string.subsource_match_badge),
                highlighted = true,
            )
        }
    }
}

@Composable
private fun SmallTag(
    text: String,
    highlighted: Boolean = false,
) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = if (highlighted) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.secondaryContainer
        },
        modifier = Modifier.clip(RoundedCornerShape(6.dp)),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = if (highlighted) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSecondaryContainer
            },
            modifier = Modifier.padding(
                horizontal = 6.dp,
                vertical = 2.dp,
            ),
        )
    }
}

@Composable
private fun EmptyStateMessage(text: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun sortLabel(sort: SubSourceSort): String = when (sort) {
    SubSourceSort.POPULAR -> stringResource(R.string.subsource_sort_popular)
    SubSourceSort.DOWNLOADS -> stringResource(R.string.subsource_sort_downloads)
    SubSourceSort.RATING -> stringResource(R.string.subsource_sort_rating)
    SubSourceSort.NEWEST -> stringResource(R.string.subsource_sort_newest)
}

private fun pickAutoSelectedMovie(
    movies: List<SubSourceMedia>,
    parsed: ParsedMediaQuery,
): SubSourceMedia? {
    if (movies.isEmpty()) return null
    if (movies.size == 1) return movies.first()
    val exactTitleMatches = movies.filter {
        it.title.equals(
            other = parsed.query,
            ignoreCase = true,
        )
    }
    if (parsed.season != null) {
        val seasonMatches = exactTitleMatches.filter {
            it.isTvSeries && it.season == parsed.season
        }
        return seasonMatches.singleOrNull()
    }
    if (parsed.year != null) {
        val yearMatches = exactTitleMatches.filter {
            !it.isTvSeries && it.releaseYear == parsed.year
        }
        return yearMatches.singleOrNull()
    }
    return null
}

private fun sortArchiveFilesForEpisode(
    files: List<ExtractedSubtitleFile>,
    parsed: ParsedMediaQuery,
): List<ExtractedSubtitleFile> {
    if (parsed.episode == null) return files
    return files.sortedByDescending { file ->
        if (SubSourceQueryParser.isEpisodeMatch(
                text = file.fileName,
                season = parsed.season,
                episode = parsed.episode,
            )
        ) {
            1
        } else {
            0
        }
    }
}

private fun Throwable.toSubSourceMessage(context: Context): String = when (this) {
    is SubSourceException -> when (val subError = error) {
        SubSourceError.MissingApiKey -> context.getString(R.string.subsource_missing_key_title)
        SubSourceError.InvalidApiKey -> context.getString(R.string.subsource_error_invalid_key)
        SubSourceError.Forbidden -> context.getString(R.string.subsource_error_forbidden)
        SubSourceError.RateLimited -> context.getString(R.string.subsource_error_rate_limit)
        SubSourceError.NotFound -> context.getString(R.string.subsource_error_not_found)
        SubSourceError.RarUnsupported -> context.getString(R.string.subsource_error_rar_unsupported)
        SubSourceError.NoSupportedFiles -> context.getString(R.string.subsource_error_no_files)
        is SubSourceError.Message -> context.getString(
            R.string.subsource_error_generic,
            subError.detail,
        )
    }

    else -> context.getString(
        R.string.subsource_error_generic,
        message?.takeIf { it.isNotBlank() } ?: javaClass.simpleName,
    )
}
