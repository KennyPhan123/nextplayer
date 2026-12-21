package dev.anilbeesetti.nextplayer.core.media.subtitle

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

class SubSourceClient(
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
) {
    suspend fun searchMovies(
        query: String,
        apiKey: String,
    ): Result<List<SubSourceMedia>> = withContext(Dispatchers.IO) {
        val key = apiKey.trim()
        if (key.isEmpty()) return@withContext Result.failure(
            SubSourceException(SubSourceError.MissingApiKey),
        )
        val trimmedQuery = query.trim()
        if (trimmedQuery.isEmpty()) return@withContext Result.success(emptyList())

        val endpoint = if (IMDB_ID_REGEX.matches(trimmedQuery)) {
            val encoded = encodeParam(trimmedQuery.lowercase(Locale.ROOT))
            "$normalizedBaseUrl/movies/search?imdb=$encoded&searchType=imdb"
        } else {
            val encoded = encodeParam(trimmedQuery)
            "$normalizedBaseUrl/movies/search?q=$encoded&searchType=text"
        }

        runCatching {
            val responseBytes = executeGet(
                url = endpoint,
                apiKey = key,
                accept = "application/json",
            )
            parseMoviesResponse(responseBytes.toString(Charsets.UTF_8))
        }
    }

    suspend fun listSubtitles(
        movieId: Int,
        language: String?,
        sort: SubSourceSort = SubSourceSort.POPULAR,
        apiKey: String,
        limit: Int = DEFAULT_LIMIT,
    ): Result<List<SubSourceSubtitle>> = withContext(Dispatchers.IO) {
        val key = apiKey.trim()
        if (key.isEmpty()) return@withContext Result.failure(
            SubSourceException(SubSourceError.MissingApiKey),
        )

        val params = buildList {
            add("movieId=$movieId")
            add("limit=$limit")
            add("sort=${sort.apiValue}")
            language?.trim()?.takeIf { it.isNotEmpty() }?.let {
                add("language=${encodeParam(it)}")
            }
        }.joinToString(separator = "&")

        val endpoint = "$normalizedBaseUrl/subtitles?$params"
        runCatching {
            val responseBytes = executeGet(
                url = endpoint,
                apiKey = key,
                accept = "application/json",
            )
            parseSubtitlesResponse(responseBytes.toString(Charsets.UTF_8))
        }
    }

    suspend fun downloadSubtitleFiles(
        subtitle: SubSourceSubtitle,
        apiKey: String,
    ): Result<List<ExtractedSubtitleFile>> = withContext(Dispatchers.IO) {
        val key = apiKey.trim()
        if (key.isEmpty()) return@withContext Result.failure(
            SubSourceException(SubSourceError.MissingApiKey),
        )

        val endpoint = "$normalizedBaseUrl/subtitles/${subtitle.subtitleId}/download"
        runCatching {
            val response = executeGetWithHeaders(
                url = endpoint,
                apiKey = key,
                accept = "*/*",
            )
            val fallbackName = deriveFallbackSubtitleName(
                contentDisposition = response.contentDisposition,
                subtitle = subtitle,
            )
            extractSubtitleFiles(
                archiveBytes = response.bytes,
                fallbackFileName = fallbackName,
            )
        }
    }

    fun persistSubtitleFile(
        filesDir: File,
        subtitleId: Long,
        extracted: ExtractedSubtitleFile,
    ): File {
        val rootDir = File(
            filesDir,
            SUBTITLE_STORAGE_DIR,
        )
        val subDir = File(
            rootDir,
            subtitleId.toString(),
        )
        subDir.mkdirs()

        val safeName = sanitizeFileName(extracted.fileName)
        val target = File(
            subDir,
            safeName,
        )
        target.writeBytes(extracted.content)
        target.setLastModified(System.currentTimeMillis())
        subDir.setLastModified(System.currentTimeMillis())
        pruneOldSubtitleDirs(rootDir = rootDir)
        return target
    }

    private val normalizedBaseUrl: String
        get() = baseUrl.trimEnd('/')

    private fun executeGet(
        url: String,
        apiKey: String,
        accept: String,
    ): ByteArray = executeGetWithHeaders(
        url = url,
        apiKey = apiKey,
        accept = accept,
    ).bytes

    private fun executeGetWithHeaders(
        url: String,
        apiKey: String,
        accept: String,
    ): HttpResponseData {
        var connection: HttpURLConnection? = null
        try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                instanceFollowRedirects = true
                setRequestProperty(
                    "X-API-Key",
                    apiKey,
                )
                setRequestProperty(
                    "Accept",
                    accept,
                )
                setRequestProperty(
                    "User-Agent",
                    USER_AGENT,
                )
            }
            val statusCode = connection.responseCode
            val contentDisposition = connection.getHeaderField("Content-Disposition")
            if (statusCode in 200..299) {
                val bytes = connection.inputStream.use { input ->
                    readBytesWithLimit(
                        input = input,
                        maxBytes = MAX_ARCHIVE_BYTES,
                    )
                }
                return HttpResponseData(
                    bytes = bytes,
                    contentDisposition = contentDisposition,
                )
            }
            val errorText = runCatching {
                connection.errorStream?.use { input ->
                    readBytesWithLimit(
                        input = input,
                        maxBytes = MAX_ERROR_BYTES,
                    ).toString(Charsets.UTF_8)
                }
            }.getOrNull()
            throw mapHttpError(
                statusCode = statusCode,
                errorBody = errorText,
            )
        } finally {
            connection?.disconnect()
        }
    }

    private fun mapHttpError(statusCode: Int, errorBody: String?): SubSourceException {
        val error = when (statusCode) {
            HttpURLConnection.HTTP_UNAUTHORIZED -> SubSourceError.InvalidApiKey

            HttpURLConnection.HTTP_FORBIDDEN -> SubSourceError.Forbidden

            HttpURLConnection.HTTP_NOT_FOUND -> SubSourceError.NotFound

            429 -> SubSourceError.RateLimited

            else -> {
                val apiMessage = extractApiErrorMessage(errorBody)
                SubSourceError.Message(
                    detail = apiMessage ?: "HTTP $statusCode",
                )
            }
        }
        return SubSourceException(error)
    }

    private fun extractApiErrorMessage(errorBody: String?): String? {
        if (errorBody.isNullOrBlank()) return null
        val trimmed = errorBody.trim()
        if (!trimmed.startsWith("{")) return null
        return runCatching {
            val obj = json.parseToJsonElement(trimmed).jsonObject
            obj.stringOrNull("message") ?: obj.stringOrNull("error")
        }.getOrNull()
    }

    internal fun parseMoviesResponse(rawJson: String): List<SubSourceMedia> {
        val root = json.parseToJsonElement(rawJson).jsonObject
        val data = root["data"] as? JsonArray ?: return emptyList()
        return data.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val movieId = obj.intOrNull("movieId") ?: obj.intOrNull("id") ?: return@mapNotNull null
            val title = obj.stringOrNull("title")?.let(::decodeHtmlEntities) ?: return@mapNotNull null
            SubSourceMedia(
                movieId = movieId,
                title = title,
                alternateTitle = obj.stringOrNull("alternateTitle")
                    ?.takeIf { it.isNotBlank() }
                    ?.let(::decodeHtmlEntities),
                type = obj.stringOrNull("type").orEmpty(),
                releaseYear = obj.intOrNull("releaseYear"),
                imdbId = obj.stringOrNull("imdbId")?.takeIf { it.isNotBlank() },
                season = obj.intOrNull("season"),
                subtitleCount = obj.intOrNull("subtitleCount") ?: 0,
            )
        }
    }

    internal fun parseSubtitlesResponse(rawJson: String): List<SubSourceSubtitle> {
        val root = json.parseToJsonElement(rawJson).jsonObject
        val data = root["data"] as? JsonArray ?: return emptyList()
        return data.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val subtitleId = obj.longOrNull("subtitleId")
                ?: obj.longOrNull("id")
                ?: return@mapNotNull null
            val movieId = obj.intOrNull("movieId") ?: 0
            val releaseList = (obj["releaseInfo"] as? JsonArray)
                ?.mapNotNull { item ->
                    (item as? JsonPrimitive)
                        ?.takeIf { it.isString }
                        ?.content
                        ?.let(::decodeHtmlEntities)
                        ?.takeIf { it.isNotBlank() }
                }
                .orEmpty()
            val ratingObj = obj["rating"] as? JsonObject
            val uploader = (obj["contributors"] as? JsonArray)
                ?.firstOrNull()
                ?.let { it as? JsonObject }
                ?.stringOrNull("displayname")
                ?.let(::decodeHtmlEntities)
            SubSourceSubtitle(
                subtitleId = subtitleId,
                movieId = movieId,
                language = obj.stringOrNull("language").orEmpty(),
                releaseInfo = releaseList,
                commentary = obj.stringOrNull("commentary")
                    ?.let(::decodeHtmlEntities)
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() },
                files = obj.intOrNull("files"),
                sizeBytes = obj.longOrNull("size"),
                hearingImpaired = obj.booleanOrNull("hearingImpaired") ?: false,
                foreignParts = obj.booleanOrNull("foreignParts") ?: false,
                framerate = obj.stringOrNull("framerate")?.takeIf { it.isNotBlank() },
                productionType = obj.stringOrNull("productionType")?.takeIf { it.isNotBlank() },
                releaseType = obj.stringOrNull("releaseType")?.takeIf { it.isNotBlank() },
                downloads = obj.intOrNull("downloads") ?: 0,
                ratingGood = ratingObj?.intOrNull("good") ?: 0,
                ratingBad = ratingObj?.intOrNull("bad") ?: 0,
                uploaderName = uploader,
                createdAt = obj.stringOrNull("createdAt")?.takeIf { it.isNotBlank() },
                previewLines = SubSourcePreviewParser.parse(
                    rawPreview = obj.stringOrNull("preview")?.let(::decodeHtmlEntities),
                ),
            )
        }
    }

    internal fun extractSubtitleFiles(
        archiveBytes: ByteArray,
        fallbackFileName: String,
    ): List<ExtractedSubtitleFile> {
        if (archiveBytes.isEmpty()) {
            throw SubSourceException(SubSourceError.NoSupportedFiles)
        }
        if (isRarArchive(archiveBytes)) {
            throw SubSourceException(SubSourceError.RarUnsupported)
        }
        if (isZipArchive(archiveBytes)) {
            val extracted = extractZipEntries(archiveBytes)
            if (extracted.isEmpty()) {
                throw SubSourceException(SubSourceError.NoSupportedFiles)
            }
            return extracted.sortedBy { it.fileName.lowercase(Locale.ROOT) }
        }
        val safeName = ensureSubtitleExtension(sanitizeFileName(fallbackFileName))
        return listOf(
            ExtractedSubtitleFile(
                fileName = safeName,
                content = archiveBytes,
            ),
        )
    }

    private fun extractZipEntries(archiveBytes: ByteArray): List<ExtractedSubtitleFile> {
        val result = mutableListOf<ExtractedSubtitleFile>()
        var totalBytes = 0L
        var entryCount = 0
        ZipInputStream(ByteArrayInputStream(archiveBytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entryCount++
                if (entryCount > MAX_ZIP_ENTRIES) break
                try {
                    if (entry.isDirectory) continue
                    val rawName = entry.name.replace(
                        oldChar = '\\',
                        newChar = '/',
                    )
                    if (rawName.startsWith("__MACOSX/")) continue
                    val leafName = rawName.substringAfterLast('/')
                    if (!isSupportedSubtitleFile(leafName)) continue

                    val safeName = sanitizeFileName(leafName)
                    val entryBytes = readBytesWithLimit(
                        input = zip,
                        maxBytes = MAX_SINGLE_FILE_BYTES,
                    )
                    totalBytes += entryBytes.size
                    if (totalBytes > MAX_TOTAL_EXTRACTED_BYTES) {
                        throw SubSourceException(
                            SubSourceError.Message("Archive exceeds size limit"),
                        )
                    }
                    result.add(
                        ExtractedSubtitleFile(
                            fileName = safeName,
                            content = entryBytes,
                        ),
                    )
                } finally {
                    zip.closeEntry()
                }
            }
        }
        return result
    }

    private fun deriveFallbackSubtitleName(
        contentDisposition: String?,
        subtitle: SubSourceSubtitle,
    ): String {
        val release = subtitle.releaseInfo.firstOrNull { it.isNotBlank() }
        if (release != null) return ensureSubtitleExtension(release)
        val headerName = contentDisposition
            ?.substringAfter(
                delimiter = "filename=",
                missingDelimiterValue = "",
            )
            ?.substringBefore(';')
            ?.trim('"', ' ')
            ?.substringBeforeLast('.')
            ?.takeIf { it.isNotBlank() }
        return ensureSubtitleExtension(headerName ?: "subsource_${subtitle.subtitleId}")
    }

    private fun ensureSubtitleExtension(name: String): String {
        val lower = name.lowercase(Locale.ROOT)
        return if (SUPPORTED_EXTENSIONS.any { lower.endsWith(".$it") }) {
            name
        } else {
            "$name.srt"
        }
    }

    private fun isSupportedSubtitleFile(name: String): Boolean {
        if (name.isBlank() || name.startsWith(".")) return false
        val ext = name.substringAfterLast(
            delimiter = '.',
            missingDelimiterValue = "",
        ).lowercase(Locale.ROOT)
        return ext in SUPPORTED_EXTENSIONS
    }

    private fun sanitizeFileName(raw: String): String {
        val leaf = raw
            .replace(
                oldChar = '\\',
                newChar = '/',
            )
            .substringAfterLast('/')
            .replace(
                regex = Regex("""[<>:"/\\|?*\u0000-\u001F]"""),
                replacement = "_",
            )
            .trim('.', ' ')
        return leaf.take(180).ifEmpty { "subtitle.srt" }
    }

    private fun pruneOldSubtitleDirs(rootDir: File) {
        val dirs = rootDir.listFiles()?.filter { it.isDirectory }.orEmpty()
        if (dirs.isEmpty()) return
        val sortedOldestFirst = dirs.sortedBy { it.lastModified() }
        var totalSize = sortedOldestFirst.sumOf { directorySize(it) }
        var remaining = sortedOldestFirst.size
        for (dir in sortedOldestFirst) {
            if (remaining <= MAX_CACHED_DIRS && totalSize <= MAX_CACHE_BYTES) break
            totalSize -= directorySize(dir)
            dir.deleteRecursively()
            remaining--
        }
    }

    private fun directorySize(dir: File): Long =
        dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    private fun isZipArchive(bytes: ByteArray): Boolean =
        bytes.size >= 4 &&
            bytes[0] == 0x50.toByte() &&
            bytes[1] == 0x4B.toByte() &&
            (bytes[2] == 0x03.toByte() || bytes[2] == 0x05.toByte() || bytes[2] == 0x07.toByte())

    private fun isRarArchive(bytes: ByteArray): Boolean =
        bytes.size >= 4 &&
            bytes[0] == 0x52.toByte() &&
            bytes[1] == 0x61.toByte() &&
            bytes[2] == 0x72.toByte() &&
            bytes[3] == 0x21.toByte()

    private fun readBytesWithLimit(
        input: java.io.InputStream,
        maxBytes: Int,
    ): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            total += read
            if (total > maxBytes) {
                throw SubSourceException(SubSourceError.Message("Response exceeds size limit"))
            }
            output.write(
                buffer,
                0,
                read,
            )
        }
        return output.toByteArray()
    }

    private fun encodeParam(value: String): String = URLEncoder.encode(
        value,
        Charsets.UTF_8.name(),
    )

    private fun JsonObject.stringOrNull(key: String): String? =
        (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.intOrNull(key: String): Int? =
        (get(key) as? JsonPrimitive)?.intOrNull

    private fun JsonObject.longOrNull(key: String): Long? =
        (get(key) as? JsonPrimitive)?.longOrNull

    private fun JsonObject.booleanOrNull(key: String): Boolean? =
        (get(key) as? JsonPrimitive)?.booleanOrNull

    private class HttpResponseData(
        val bytes: ByteArray,
        val contentDisposition: String?,
    )

    companion object {
        const val DEFAULT_BASE_URL = "https://api.subsource.net/api/v1"
        const val DEFAULT_CONNECT_TIMEOUT_MS = 15_000
        const val DEFAULT_READ_TIMEOUT_MS = 25_000
        const val DEFAULT_LIMIT = 100
        const val SUBTITLE_STORAGE_DIR = "subtitles/subsource"
        private const val USER_AGENT = "NextPlayer/0.22.0"
        private const val MAX_ARCHIVE_BYTES = 25 * 1024 * 1024
        private const val MAX_SINGLE_FILE_BYTES = 30 * 1024 * 1024
        private const val MAX_TOTAL_EXTRACTED_BYTES = 60 * 1024 * 1024
        private const val MAX_ERROR_BYTES = 64 * 1024
        private const val MAX_ZIP_ENTRIES = 200
        private const val MAX_CACHED_DIRS = 100
        private const val MAX_CACHE_BYTES = 50L * 1024L * 1024L

        private val IMDB_ID_REGEX = Regex(
            pattern = """^tt\d{6,10}$""",
            option = RegexOption.IGNORE_CASE,
        )

        private val SUPPORTED_EXTENSIONS = setOf(
            "srt",
            "ass",
            "ssa",
            "vtt",
            "ttml",
            "dfxp",
        )

        private val json = Json {
            ignoreUnknownKeys = true
        }

        private val htmlEntityRegex = Regex("""&#x([0-9a-fA-F]+);|&#(\d+);|&([a-zA-Z]+);""")

        internal fun decodeHtmlEntities(input: String): String {
            if (!input.contains('&')) return input
            return htmlEntityRegex.replace(input) { match ->
                val hex = match.groupValues[1]
                val dec = match.groupValues[2]
                val named = match.groupValues[3]
                when {
                    hex.isNotEmpty() -> {
                        val codePoint = hex.toIntOrNull(16) ?: return@replace match.value
                        String(Character.toChars(codePoint))
                    }

                    dec.isNotEmpty() -> {
                        val codePoint = dec.toIntOrNull() ?: return@replace match.value
                        String(Character.toChars(codePoint))
                    }

                    else -> when (named.lowercase(Locale.ROOT)) {
                        "amp" -> "&"
                        "lt" -> "<"
                        "gt" -> ">"
                        "quot" -> "\""
                        "apos" -> "'"
                        "nbsp" -> " "
                        else -> match.value
                    }
                }
            }
        }
    }
}
