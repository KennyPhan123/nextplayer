package dev.anilbeesetti.nextplayer.core.media.network.cinema

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.koin.core.annotation.Single

data class TmdbArtwork(
    val tmdbId: Int? = null,
    val title: String,
    val originalTitle: String = "",
    val year: Int? = null,
    val overview: String = "",
    val voteAverage: Double? = null,
    val posterUrl: String = "",
    val backdropUrl: String = "",
)

sealed interface TmdbLookupResult {
    data class Found(val artwork: TmdbArtwork) : TmdbLookupResult
    data object NotFound : TmdbLookupResult
    data object Unauthorized : TmdbLookupResult
    data object NetworkError : TmdbLookupResult
}

interface TmdbArtworkProvider {
    suspend fun loadDiskCache(): Map<String, TmdbArtwork>
    fun getCached(posterKey: String): TmdbArtwork?
    suspend fun resolve(metadata: CinemaMediaMetadata, apiKey: String): TmdbLookupResult
    fun clearNegativeCache()
}

@Single
class DefaultTmdbArtworkProvider(context: Context) : TmdbArtworkProvider {
    private val delegate = TmdbArtworkClient(
        cacheFile = File(
            context.filesDir,
            "tmdb_artwork_cache.json",
        ),
    )

    override suspend fun loadDiskCache(): Map<String, TmdbArtwork> = delegate.loadDiskCache()

    override fun getCached(posterKey: String): TmdbArtwork? = delegate.getCached(posterKey)

    override suspend fun resolve(metadata: CinemaMediaMetadata, apiKey: String): TmdbLookupResult =
        delegate.resolve(
            metadata = metadata,
            apiKey = apiKey,
        )

    override fun clearNegativeCache() = delegate.clearNegativeCache()
}

class TmdbArtworkClient(
    private val cacheFile: File? = null,
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val imageBaseUrl: String = DEFAULT_IMAGE_BASE_URL,
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
) : TmdbArtworkProvider {

    private val json = Json { ignoreUnknownKeys = true }
    private val memoryCache = ConcurrentHashMap<String, TmdbArtwork>()
    private val negativeCache = ConcurrentHashMap.newKeySet<String>()
    private val inFlightMutex = Mutex()
    private val inFlight = HashMap<String, CompletableDeferred<TmdbLookupResult>>()
    private val diskMutex = Mutex()
    private val diskLoaded = AtomicBoolean(false)
    private val networkSemaphore = Semaphore(permits = MAX_CONCURRENT_REQUESTS)

    private val normalizedBaseUrl = baseUrl.trimEnd('/')
    private val normalizedImageBaseUrl = imageBaseUrl.trimEnd('/')

    override suspend fun loadDiskCache(): Map<String, TmdbArtwork> {
        ensureDiskCacheLoaded()
        return memoryCache.toMap()
    }

    override fun getCached(posterKey: String): TmdbArtwork? = memoryCache[posterKey]

    override fun clearNegativeCache() {
        negativeCache.clear()
    }

    override suspend fun resolve(metadata: CinemaMediaMetadata, apiKey: String): TmdbLookupResult {
        val trimmedKey = apiKey.trim()
        if (trimmedKey.isEmpty()) return TmdbLookupResult.NotFound

        ensureDiskCacheLoaded()
        val key = metadata.posterKey
        memoryCache[key]?.let { return TmdbLookupResult.Found(it) }
        if (key in negativeCache) return TmdbLookupResult.NotFound

        var createdDeferred: CompletableDeferred<TmdbLookupResult>? = null
        val existingDeferred = inFlightMutex.withLock {
            inFlight[key] ?: CompletableDeferred<TmdbLookupResult>().also {
                inFlight[key] = it
                createdDeferred = it
            }
        }
        val deferred = createdDeferred ?: return existingDeferred.await()

        return try {
            val result = networkSemaphore.withPermit {
                fetchFromApi(
                    metadata = metadata,
                    apiKey = trimmedKey,
                )
            }
            when (result) {
                is TmdbLookupResult.Found -> {
                    memoryCache[key] = result.artwork
                    negativeCache.remove(key)
                    persistDiskCache()
                }

                TmdbLookupResult.NotFound -> {
                    negativeCache.add(key)
                }

                TmdbLookupResult.Unauthorized, TmdbLookupResult.NetworkError -> Unit
            }
            deferred.complete(result)
            result
        } catch (t: Throwable) {
            deferred.complete(TmdbLookupResult.NetworkError)
            throw t
        } finally {
            inFlightMutex.withLock { inFlight.remove(key) }
        }
    }

    private suspend fun fetchFromApi(
        metadata: CinemaMediaMetadata,
        apiKey: String,
    ): TmdbLookupResult = withContext(Dispatchers.IO) {
        val queryTitle = if (metadata.isSeries && metadata.seriesName.isNotEmpty()) {
            metadata.seriesName
        } else {
            metadata.title
        }
        val candidates = CinemaMediaParser.tmdbQueryCandidates(queryTitle)
        if (candidates.isEmpty()) return@withContext TmdbLookupResult.NotFound

        val endpoint = if (metadata.isSeries) "tv" else "movie"
        val yearParam = if (metadata.isSeries) "first_air_date_year" else "year"
        val isBearerToken = apiKey.contains('.') && apiKey.length > 60

        var sawNetworkError = false
        for (query in candidates) {
            val yearAttempts = if (metadata.year != null) {
                listOf(
                    metadata.year,
                    null,
                )
            } else {
                listOf(null)
            }
            for (attemptYear in yearAttempts) {
                val url = buildSearchUrl(
                    endpoint = endpoint,
                    query = query,
                    yearParam = yearParam,
                    year = attemptYear,
                    apiKey = if (isBearerToken) null else apiKey,
                )
                val response = executeGet(
                    url = url,
                    bearerToken = if (isBearerToken) apiKey else null,
                )
                when (response) {
                    is HttpResult.Unauthorized -> return@withContext TmdbLookupResult.Unauthorized

                    is HttpResult.Error -> {
                        sawNetworkError = true
                        continue
                    }

                    is HttpResult.Success -> {
                        val artwork = pickBestCandidate(
                            body = response.body,
                            query = query,
                            fallbackTitle = queryTitle,
                            expectedYear = metadata.year,
                            isSeries = metadata.isSeries,
                        )
                        if (artwork != null) {
                            return@withContext TmdbLookupResult.Found(artwork)
                        }
                    }
                }
            }
        }
        if (sawNetworkError) TmdbLookupResult.NetworkError else TmdbLookupResult.NotFound
    }

    private fun buildSearchUrl(
        endpoint: String,
        query: String,
        yearParam: String,
        year: Int?,
        apiKey: String?,
    ): String {
        val params = buildList {
            if (!apiKey.isNullOrEmpty()) {
                add("api_key=${encodeParam(apiKey)}")
            }
            add("language=$TMDB_LANG")
            add("query=${encodeParam(query)}")
            add("include_adult=false")
            if (year != null) {
                add("$yearParam=$year")
            }
        }.joinToString(separator = "&")
        return "$normalizedBaseUrl/search/$endpoint?$params"
    }

    private fun executeGet(url: String, bearerToken: String?): HttpResult {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                setRequestProperty(
                    "Accept",
                    "application/json",
                )
                setRequestProperty(
                    "User-Agent",
                    "NextPlayer-Cinema/1.0",
                )
                if (!bearerToken.isNullOrEmpty()) {
                    setRequestProperty(
                        "Authorization",
                        "Bearer $bearerToken",
                    )
                }
            }
            val code = conn.responseCode
            when {
                code == 401 -> HttpResult.Unauthorized

                code in 200..299 -> {
                    val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use {
                        it.readText()
                    }
                    HttpResult.Success(body)
                }

                else -> HttpResult.Error
            }
        } catch (_: Exception) {
            HttpResult.Error
        } finally {
            conn?.disconnect()
        }
    }

    private fun pickBestCandidate(
        body: String,
        query: String,
        fallbackTitle: String,
        expectedYear: Int?,
        isSeries: Boolean,
    ): TmdbArtwork? {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: return null
        val results = (root["results"] as? JsonArray)?.mapNotNull { it as? JsonObject }
            ?: return null
        if (results.isEmpty()) return null

        var best = results.first()
        var bestScore = Double.NEGATIVE_INFINITY
        for (cand in results.take(8)) {
            var score = 0.0
            if (!cand.stringOrEmpty("poster_path").isEmpty()) score += 20.0
            if (!cand.stringOrEmpty("backdrop_path").isEmpty()) score += 5.0

            val releaseDate = cand.stringOrEmpty(
                if (isSeries) "first_air_date" else "release_date",
            )
            val releaseYear = extractYear(releaseDate)
            if (expectedYear != null && releaseYear != null) {
                score += when {
                    releaseYear == expectedYear -> 50.0
                    kotlin.math.abs(releaseYear - expectedYear) == 1 -> 25.0
                    else -> -20.0
                }
            }

            val candName = cand.stringOrEmpty(if (isSeries) "name" else "title")
            if (candName.equals(
                    query,
                    ignoreCase = true,
                )
            ) {
                score += 30.0
            }

            val popularity = cand.doubleOrNull("popularity") ?: 0.0
            score += minOf(
                10.0,
                popularity / 10.0,
            )
            if (score > bestScore) {
                bestScore = score
                best = cand
            }
        }

        val releaseDate = best.stringOrEmpty(if (isSeries) "first_air_date" else "release_date")
        val resolvedYear = extractYear(releaseDate) ?: expectedYear
        val posterPath = best.stringOrEmpty("poster_path")
        val backdropPath = best.stringOrEmpty("backdrop_path")
        val voteAverage = best.doubleOrNull("vote_average")?.takeIf { it > 0.0 }

        return TmdbArtwork(
            tmdbId = best.intOrNull("id"),
            title = best.stringOrEmpty(if (isSeries) "name" else "title").ifEmpty { fallbackTitle },
            originalTitle = best.stringOrEmpty(
                if (isSeries) "original_name" else "original_title",
            ),
            year = resolvedYear,
            overview = best.stringOrEmpty("overview"),
            voteAverage = voteAverage,
            posterUrl = if (posterPath.isNotEmpty()) {
                "$normalizedImageBaseUrl/$TMDB_POSTER_SIZE$posterPath"
            } else {
                ""
            },
            backdropUrl = if (backdropPath.isNotEmpty()) {
                "$normalizedImageBaseUrl/$TMDB_BACKDROP_SIZE$backdropPath"
            } else {
                ""
            },
        )
    }

    private suspend fun ensureDiskCacheLoaded() {
        val file = cacheFile ?: return
        if (diskLoaded.get()) return
        diskMutex.withLock {
            if (diskLoaded.get()) return
            withContext(Dispatchers.IO) {
                runCatching {
                    if (!file.exists()) return@runCatching
                    val raw = file.readText(Charsets.UTF_8)
                    val obj = json.parseToJsonElement(raw) as? JsonObject ?: return@runCatching
                    obj.forEach { (key, value) ->
                        val entry = value as? JsonObject ?: return@forEach
                        val title = entry.stringOrEmpty("title")
                        if (title.isEmpty()) return@forEach
                        memoryCache.putIfAbsent(
                            key,
                            TmdbArtwork(
                                tmdbId = entry.intOrNull("tmdbId"),
                                title = title,
                                originalTitle = entry.stringOrEmpty("originalTitle"),
                                year = entry.intOrNull("year"),
                                overview = entry.stringOrEmpty("overview"),
                                voteAverage = entry.doubleOrNull("voteAverage"),
                                posterUrl = entry.stringOrEmpty("posterUrl"),
                                backdropUrl = entry.stringOrEmpty("backdropUrl"),
                            ),
                        )
                    }
                }
            }
            diskLoaded.set(true)
        }
    }

    private suspend fun persistDiskCache() {
        val file = cacheFile ?: return
        diskMutex.withLock {
            withContext(Dispatchers.IO) {
                runCatching {
                    val snapshot = memoryCache.toMap()
                    val encoded = buildJsonObject {
                        snapshot.forEach { (key, artwork) ->
                            put(
                                key,
                                buildJsonObject {
                                    artwork.tmdbId?.let {
                                        put(
                                            "tmdbId",
                                            it,
                                        )
                                    }
                                    put(
                                        "title",
                                        artwork.title,
                                    )
                                    put(
                                        "originalTitle",
                                        artwork.originalTitle,
                                    )
                                    artwork.year?.let {
                                        put(
                                            "year",
                                            it,
                                        )
                                    }
                                    put(
                                        "overview",
                                        artwork.overview,
                                    )
                                    artwork.voteAverage?.let {
                                        put(
                                            "voteAverage",
                                            it,
                                        )
                                    }
                                    put(
                                        "posterUrl",
                                        artwork.posterUrl,
                                    )
                                    put(
                                        "backdropUrl",
                                        artwork.backdropUrl,
                                    )
                                },
                            )
                        }
                    }
                    file.parentFile?.mkdirs()
                    val tmp = File(
                        file.parentFile,
                        "${file.name}.tmp",
                    )
                    tmp.writeText(
                        json.encodeToString(
                            JsonObject.serializer(),
                            encoded,
                        ),
                        Charsets.UTF_8,
                    )
                    if (!tmp.renameTo(file)) {
                        tmp.copyTo(
                            file,
                            overwrite = true,
                        )
                        tmp.delete()
                    }
                }
            }
        }
    }

    private fun extractYear(dateStr: String): Int? =
        if (dateStr.length >= 4 && dateStr.take(4).all(Char::isDigit)) {
            dateStr.take(4).toIntOrNull()
        } else {
            null
        }

    private fun encodeParam(value: String): String = URLEncoder.encode(
        value,
        Charsets.UTF_8.name(),
    )

    private fun JsonObject.stringOrEmpty(key: String): String =
        (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()

    private fun JsonObject.intOrNull(key: String): Int? =
        (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull

    private fun JsonObject.doubleOrNull(key: String): Double? =
        (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull

    private sealed interface HttpResult {
        data class Success(val body: String) : HttpResult
        data object Unauthorized : HttpResult
        data object Error : HttpResult
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://api.themoviedb.org/3"
        const val DEFAULT_IMAGE_BASE_URL = "https://image.tmdb.org/t/p"
        private const val TMDB_LANG = "en-US"
        private const val TMDB_POSTER_SIZE = "w500"
        private const val TMDB_BACKDROP_SIZE = "w1280"
        private const val DEFAULT_CONNECT_TIMEOUT_MS = 10_000
        private const val DEFAULT_READ_TIMEOUT_MS = 15_000
        private const val MAX_CONCURRENT_REQUESTS = 4
    }
}
