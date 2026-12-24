package dev.anilbeesetti.nextplayer.feature.network.screens.browse

import android.net.Uri
import androidx.core.net.toUri
import androidx.lifecycle.viewModelScope
import dev.anilbeesetti.nextplayer.core.data.repository.MediaRepository
import dev.anilbeesetti.nextplayer.core.data.repository.NetworkConnectionRepository
import dev.anilbeesetti.nextplayer.core.data.repository.PreferencesRepository
import dev.anilbeesetti.nextplayer.core.media.network.NetworkClient
import dev.anilbeesetti.nextplayer.core.media.network.NetworkClientFactory
import dev.anilbeesetti.nextplayer.core.media.network.NetworkUri
import dev.anilbeesetti.nextplayer.core.media.network.cinema.CinemaMediaMetadata
import dev.anilbeesetti.nextplayer.core.media.network.cinema.CinemaMediaParser
import dev.anilbeesetti.nextplayer.core.media.network.cinema.TmdbArtwork
import dev.anilbeesetti.nextplayer.core.media.network.cinema.TmdbArtworkProvider
import dev.anilbeesetti.nextplayer.core.media.network.cinema.TmdbLookupResult
import dev.anilbeesetti.nextplayer.core.media.network.isNetworkVideoFile
import dev.anilbeesetti.nextplayer.core.media.network.sftp.HostKeyMismatch
import dev.anilbeesetti.nextplayer.core.model.ApplicationPreferences
import dev.anilbeesetti.nextplayer.core.model.MediaLayoutMode
import dev.anilbeesetti.nextplayer.core.model.NetworkConnection
import dev.anilbeesetti.nextplayer.core.model.NetworkFile
import dev.anilbeesetti.nextplayer.core.model.NetworkLogoStyle
import dev.anilbeesetti.nextplayer.core.model.Sort
import dev.anilbeesetti.nextplayer.core.model.Video
import dev.anilbeesetti.nextplayer.core.ui.base.MviViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.koin.core.annotation.InjectedParam
import org.koin.core.annotation.KoinViewModel

data class NetworkBrowseUiState(
    val title: String = "",
    val files: List<NetworkFile> = emptyList(),
    val parsedMetadata: Map<String, CinemaMediaMetadata> = emptyMap(),
    val artworkByPosterKey: Map<String, TmdbArtwork> = emptyMap(),
    val searchQuery: String = "",
    val tmdbAuthError: Boolean = false,
    val playbackHistory: Map<String, Video> = emptyMap(),
    val recentlyPlayedPath: String? = null,
    val preferences: ApplicationPreferences = ApplicationPreferences(),
    val isLoading: Boolean = true,
    val error: NetworkBrowseError? = null,
)

data class NetworkBrowseHostKeyMismatch(
    val trustedFingerprint: String,
    val presentedFingerprint: String,
)

data class NetworkBrowseError(
    val message: String?,
    val hostKeyMismatch: NetworkBrowseHostKeyMismatch? = null,
)

/**
 * Browses a single folder on a network connection. Each folder is its own navigation destination
 * (like the media picker), so back navigation returns to the already-loaded parent instantly.
 */
@KoinViewModel
class NetworkBrowseViewModel(
    @InjectedParam private val input: Input,
    @InjectedParam internal var output: Output,
    private val repository: NetworkConnectionRepository,
    private val clientFactory: NetworkClientFactory,
    mediaRepository: MediaRepository,
    private val preferencesRepository: PreferencesRepository,
    private val tmdbArtworkProvider: TmdbArtworkProvider,
) : MviViewModel<NetworkBrowseUiState, NetworkBrowseAction>() {

    data class Input(val connectionId: Long, val path: String?)
    data class Output(
        val navigateUp: () -> Unit,
        val playVideos: (List<Uri>, Uri) -> Unit,
        val openFolder: (Long, String) -> Unit,
    )

    private val connectionId = input.connectionId
    private val path = input.path

    private val connection = MutableStateFlow<NetworkConnection?>(value = null)
    private var client: NetworkClient? = null
    private var currentPath: String? = path
    private var artworkJob: Job? = null
    private var lastApiKey: String = ""

    private val stateInternal = MutableStateFlow(value = NetworkBrowseUiState())
    override val state: StateFlow<NetworkBrowseUiState> = stateInternal.asStateFlow()

    init {
        viewModelScope.launch {
            val cached = tmdbArtworkProvider.loadDiskCache()
            if (cached.isNotEmpty()) {
                stateInternal.update {
                    it.copy(artworkByPosterKey = it.artworkByPosterKey + cached)
                }
            }
        }
        viewModelScope.launch {
            combine(
                flow = connection,
                mediaRepository.observePlaybackHistory(),
            ) { conn, history ->
                val folderPrefix = currentPath?.trimEnd('/').orEmpty()
                if (conn == null) {
                    emptyMap()
                } else {
                    history.mapNotNull { video ->
                        val uri = video.uriString.toUri()
                        if (!NetworkUri.isNetworkUri(uri = uri) ||
                            NetworkUri.connectionIdOf(uri = uri) != connectionId
                        ) {
                            return@mapNotNull null
                        }
                        val filePath = NetworkUri.filePathOf(
                            uri = uri,
                            conn.protocol,
                        )
                        if (uri != NetworkUri.build(
                                connection = conn,
                                filePath = filePath,
                            )
                        ) {
                            return@mapNotNull null
                        }
                        if (folderPrefix.isNotEmpty() &&
                            !filePath.startsWith(prefix = "$folderPrefix/")
                        ) {
                            return@mapNotNull null
                        }
                        filePath to video
                    }.toMap()
                }
            }.collect { playbackHistory ->
                stateInternal.update {
                    it.copy(
                        playbackHistory = playbackHistory,
                        recentlyPlayedPath = playbackHistory.maxByOrNull {
                            it.value.lastPlayedAt?.time
                                ?: Long.MIN_VALUE
                        }?.key,
                    )
                }
            }
        }
        viewModelScope.launch {
            preferencesRepository.applicationPreferences.collect { preferences ->
                val apiKeyChanged = preferences.tmdbApiKey != lastApiKey
                lastApiKey = preferences.tmdbApiKey
                if (apiKeyChanged) {
                    tmdbArtworkProvider.clearNegativeCache()
                }
                stateInternal.update {
                    it.copy(
                        preferences = preferences,
                        tmdbAuthError = if (apiKeyChanged) false else it.tmdbAuthError,
                        files = it.files.sortedWith(
                            Sort(
                                preferences.networkSortBy,
                                preferences.networkSortOrder,
                            ).networkFileComparator(),
                        ),
                    )
                }
                if (preferences.networkCinemaUiEnabled &&
                    preferences.tmdbApiKey.isNotBlank() &&
                    stateInternal.value.parsedMetadata.isNotEmpty()
                ) {
                    resolveMissingArtwork()
                }
            }
        }
        connectAndLoad()
    }

    /** Loads the connection, (re)establishes the client, then lists the current folder. */
    private fun connectAndLoad() {
        stateInternal.update {
            it.copy(
                isLoading = true,
                error = null,
            )
        }
        viewModelScope.launch {
            val conn = connection.value ?: repository.getConnection(id = connectionId)
            if (conn == null) {
                stateInternal.update {
                    it.copy(
                        isLoading = false,
                        error = NetworkBrowseError(message = "Connection not found"),
                    )
                }
                return@launch
            }
            val activeClient =
                client ?: clientFactory.create(connection = conn).also { client = it }
            if (currentPath == null) currentPath = activeClient.rootPath
            connection.value = conn
            if (!activeClient.isConnected()) {
                val connected = activeClient.connect()
                if (connected.isFailure) {
                    stateInternal.update {
                        it.copy(
                            title = title(conn = conn),
                            isLoading = false,
                            error = connected.exceptionOrNull()?.toNetworkBrowseError(),
                        )
                    }
                    return@launch
                }
            }
            loadCurrent()
        }
    }

    private fun loadCurrent() {
        val client = client ?: return
        val conn = connection.value ?: return
        val path = currentPath ?: return
        stateInternal.update {
            it.copy(
                isLoading = true,
                error = null,
            )
        }
        viewModelScope.launch {
            client.listFiles(path = path).fold(
                onSuccess = { files ->
                    val visible = files
                        .filter { it.isDirectory || isNetworkVideoFile(it.name) }
                    val parsed = visible
                        .filter { !it.isDirectory }
                        .associate { it.path to CinemaMediaParser.parse(it.name) }
                    val cachedHits = parsed.values
                        .mapNotNull { meta ->
                            tmdbArtworkProvider.getCached(meta.posterKey)?.let {
                                meta.posterKey to it
                            }
                        }
                        .toMap()

                    stateInternal.update {
                        it.copy(
                            title = title(conn = conn),
                            files = visible.sortedWith(
                                Sort(
                                    it.preferences.networkSortBy,
                                    it.preferences.networkSortOrder,
                                ).networkFileComparator(),
                            ),
                            parsedMetadata = parsed,
                            artworkByPosterKey = it.artworkByPosterKey + cachedHits,
                            isLoading = false,
                        )
                    }
                    if (stateInternal.value.preferences.networkCinemaUiEnabled &&
                        stateInternal.value.preferences.tmdbApiKey.isNotBlank()
                    ) {
                        resolveMissingArtwork()
                    }
                },
                onFailure = { e ->
                    stateInternal.update {
                        it.copy(
                            isLoading = false,
                            error = e.toNetworkBrowseError(),
                        )
                    }
                },
            )
        }
    }

    /** Root folder shows the connection name; nested folders show the last path segment. */
    private fun title(conn: NetworkConnection): String =
        path?.trimEnd('/')?.substringAfterLast(delimiter = '/')?.takeIf { it.isNotEmpty() }
            ?: conn.name

    override fun onAction(action: NetworkBrowseAction) {
        when (action) {
            is NetworkBrowseAction.NavigateUp -> output.navigateUp()

            is NetworkBrowseAction.OpenFolder -> output.openFolder(
                connectionId,
                action.file.path,
            )

            is NetworkBrowseAction.UpdateQuickSettings -> viewModelScope.launch {
                preferencesRepository.updateApplicationPreferences {
                    it.copy(
                        networkMediaLayoutMode = action.layoutMode,
                        networkCinemaLayoutMode = action.layoutMode,
                        networkSortBy = action.sort.by,
                        networkSortOrder = action.sort.order,
                    )
                }
            }

            is NetworkBrowseAction.UpdateSearchQuery -> stateInternal.update {
                it.copy(searchQuery = action.query)
            }

            is NetworkBrowseAction.ToggleCinemaUi -> viewModelScope.launch {
                preferencesRepository.updateApplicationPreferences {
                    it.copy(networkCinemaUiEnabled = !it.networkCinemaUiEnabled)
                }
            }

            is NetworkBrowseAction.UpdateLogoStyle -> viewModelScope.launch {
                preferencesRepository.updateApplicationPreferences {
                    it.copy(networkLogoStyle = action.style)
                }
            }

            is NetworkBrowseAction.UpdateTmdbApiKey -> viewModelScope.launch {
                tmdbArtworkProvider.clearNegativeCache()
                stateInternal.update { it.copy(tmdbAuthError = false) }
                preferencesRepository.updateApplicationPreferences {
                    it.copy(tmdbApiKey = action.apiKey.trim())
                }
            }

            is NetworkBrowseAction.ToggleSort -> viewModelScope.launch {
                preferencesRepository.updateApplicationPreferences { prefs ->
                    val nextOrder = if (prefs.networkSortBy == action.sortBy) {
                        if (prefs.networkSortOrder == Sort.Order.ASCENDING) {
                            Sort.Order.DESCENDING
                        } else {
                            Sort.Order.ASCENDING
                        }
                    } else if (action.sortBy == Sort.By.TITLE) {
                        Sort.Order.ASCENDING
                    } else {
                        Sort.Order.DESCENDING
                    }
                    prefs.copy(
                        networkSortBy = action.sortBy,
                        networkSortOrder = nextOrder,
                    )
                }
            }

            is NetworkBrowseAction.UpdateLayoutMode -> viewModelScope.launch {
                preferencesRepository.updateApplicationPreferences {
                    it.copy(networkCinemaLayoutMode = action.layoutMode)
                }
            }

            is NetworkBrowseAction.Retry -> retry()

            is NetworkBrowseAction.PlayVideo -> playVideo(action.file)

            is NetworkBrowseAction.PlayAll -> stateInternal.value.files.firstOrNull {
                !it.isDirectory
            }?.let(block = ::playVideo)
        }
    }

    private fun resolveMissingArtwork() {
        val current = stateInternal.value
        val apiKey = current.preferences.tmdbApiKey.trim()
        if (apiKey.isEmpty() || current.tmdbAuthError) return

        val missing = current.parsedMetadata.values
            .distinctBy { it.posterKey }
            .filter { it.posterKey !in current.artworkByPosterKey }
        if (missing.isEmpty()) return

        artworkJob?.cancel()
        artworkJob = viewModelScope.launch {
            for (meta in missing) {
                launch {
                    if (stateInternal.value.tmdbAuthError) return@launch
                    when (
                        val result = tmdbArtworkProvider.resolve(
                            metadata = meta,
                            apiKey = apiKey,
                        )
                    ) {
                        is TmdbLookupResult.Found -> {
                            stateInternal.update {
                                it.copy(
                                    artworkByPosterKey =
                                        it.artworkByPosterKey + (meta.posterKey to result.artwork),
                                )
                            }
                        }

                        TmdbLookupResult.Unauthorized -> {
                            stateInternal.update { it.copy(tmdbAuthError = true) }
                        }

                        TmdbLookupResult.NotFound, TmdbLookupResult.NetworkError -> Unit
                    }
                }
            }
        }
    }

    private fun retry() {
        if (currentPath == null || client?.isConnected() != true) {
            connectAndLoad()
        } else {
            loadCurrent()
        }
    }

    private fun playVideo(file: NetworkFile) {
        val conn = connection.value ?: return
        val videos = stateInternal.value.files.filter { !it.isDirectory }
        if (file !in videos) return
        output.playVideos(
            videos.map {
                NetworkUri.build(
                    connection = conn,
                    it.path,
                )
            },
            NetworkUri.build(
                connection = conn,
                file.path,
            ),
        )
    }

    override fun onCleared() {
        val client = client ?: return
        // Best-effort disconnect on a detached IO scope, since viewModelScope is already cancelled.
        CoroutineScope(Dispatchers.IO).launch { runCatching { client.disconnect() } }
    }
}

sealed interface NetworkBrowseAction {
    data object NavigateUp : NetworkBrowseAction
    data class OpenFolder(val file: NetworkFile) : NetworkBrowseAction

    data class UpdateQuickSettings(val layoutMode: MediaLayoutMode, val sort: Sort) :
        NetworkBrowseAction
    data class UpdateSearchQuery(val query: String) : NetworkBrowseAction
    data object ToggleCinemaUi : NetworkBrowseAction
    data class UpdateLogoStyle(val style: NetworkLogoStyle) : NetworkBrowseAction
    data class UpdateTmdbApiKey(val apiKey: String) : NetworkBrowseAction
    data class ToggleSort(val sortBy: Sort.By) : NetworkBrowseAction
    data class UpdateLayoutMode(val layoutMode: MediaLayoutMode) : NetworkBrowseAction
    data object Retry : NetworkBrowseAction
    data class PlayVideo(val file: NetworkFile) : NetworkBrowseAction
    data object PlayAll : NetworkBrowseAction
}

private fun Throwable.toNetworkBrowseError(): NetworkBrowseError {
    val mismatch = generateSequence(seed = this) { it.cause }
        .filterIsInstance<HostKeyMismatch>()
        .firstOrNull()
    return NetworkBrowseError(
        message = message,
        hostKeyMismatch = mismatch?.let {
            NetworkBrowseHostKeyMismatch(
                trustedFingerprint = it.expectedFingerprint,
                presentedFingerprint = it.presentedFingerprint,
            )
        },
    )
}
