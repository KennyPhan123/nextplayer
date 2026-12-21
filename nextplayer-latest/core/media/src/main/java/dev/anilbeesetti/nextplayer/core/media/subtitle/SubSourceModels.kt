package dev.anilbeesetti.nextplayer.core.media.subtitle

import java.util.Locale

enum class SubSourceSort(val apiValue: String) {
    POPULAR("popular"),
    DOWNLOADS("downloads"),
    RATING("rating"),
    NEWEST("newest"),
}

data class SubSourceLanguageOption(
    val apiValue: String,
    val displayName: String,
)

object SubSourceLanguages {
    val ALL: List<SubSourceLanguageOption> = listOf(
        SubSourceLanguageOption(
            apiValue = "",
            displayName = "All languages",
        ),
        SubSourceLanguageOption(
            apiValue = "vietnamese",
            displayName = "Vietnamese",
        ),
        SubSourceLanguageOption(
            apiValue = "english",
            displayName = "English",
        ),
        SubSourceLanguageOption(
            apiValue = "chinese_bg_code",
            displayName = "Chinese",
        ),
        SubSourceLanguageOption(
            apiValue = "japanese",
            displayName = "Japanese",
        ),
        SubSourceLanguageOption(
            apiValue = "korean",
            displayName = "Korean",
        ),
        SubSourceLanguageOption(
            apiValue = "french",
            displayName = "French",
        ),
        SubSourceLanguageOption(
            apiValue = "spanish",
            displayName = "Spanish",
        ),
        SubSourceLanguageOption(
            apiValue = "german",
            displayName = "German",
        ),
        SubSourceLanguageOption(
            apiValue = "russian",
            displayName = "Russian",
        ),
        SubSourceLanguageOption(
            apiValue = "thai",
            displayName = "Thai",
        ),
        SubSourceLanguageOption(
            apiValue = "indonesian",
            displayName = "Indonesian",
        ),
        SubSourceLanguageOption(
            apiValue = "malay",
            displayName = "Malay",
        ),
        SubSourceLanguageOption(
            apiValue = "portuguese",
            displayName = "Portuguese",
        ),
        SubSourceLanguageOption(
            apiValue = "brazilian_portuguese",
            displayName = "Portuguese (Brazil)",
        ),
        SubSourceLanguageOption(
            apiValue = "italian",
            displayName = "Italian",
        ),
        SubSourceLanguageOption(
            apiValue = "arabic",
            displayName = "Arabic",
        ),
        SubSourceLanguageOption(
            apiValue = "hindi",
            displayName = "Hindi",
        ),
        SubSourceLanguageOption(
            apiValue = "dutch",
            displayName = "Dutch",
        ),
        SubSourceLanguageOption(
            apiValue = "polish",
            displayName = "Polish",
        ),
        SubSourceLanguageOption(
            apiValue = "turkish",
            displayName = "Turkish",
        ),
        SubSourceLanguageOption(
            apiValue = "ukrainian",
            displayName = "Ukrainian",
        ),
    )

    fun displayNameFor(apiValue: String): String = ALL
        .firstOrNull { it.apiValue.equals(other = apiValue, ignoreCase = true) }
        ?.displayName
        ?: apiValue.replace(
            oldChar = '_',
            newChar = ' ',
        ).replaceFirstChar { it.titlecase(Locale.ROOT) }

    fun fromIsoCode(isoCode: String): String? {
        val code = isoCode.trim().lowercase(Locale.ROOT).substringBefore('-')
        if (code.isEmpty()) return null
        return when (code) {
            "vi", "vie" -> "vietnamese"
            "en", "eng" -> "english"
            "zh", "zho", "chi" -> "chinese_bg_code"
            "ja", "jpn" -> "japanese"
            "ko", "kor" -> "korean"
            "fr", "fra", "fre" -> "french"
            "es", "spa" -> "spanish"
            "de", "deu", "ger" -> "german"
            "ru", "rus" -> "russian"
            "th", "tha" -> "thai"
            "id", "ind" -> "indonesian"
            "ms", "msa", "may" -> "malay"
            "pt", "por" -> "portuguese"
            "it", "ita" -> "italian"
            "ar", "ara" -> "arabic"
            "hi", "hin" -> "hindi"
            "nl", "nld", "dut" -> "dutch"
            "pl", "pol" -> "polish"
            "tr", "tur" -> "turkish"
            "uk", "ukr" -> "ukrainian"
            else -> null
        }
    }

    fun resolveDefault(subSourceLanguage: String, preferredSubtitleLanguage: String): String {
        if (subSourceLanguage.isNotBlank()) return subSourceLanguage
        return fromIsoCode(isoCode = preferredSubtitleLanguage).orEmpty()
    }
}

data class SubSourceMedia(
    val movieId: Int,
    val title: String,
    val alternateTitle: String?,
    val type: String,
    val releaseYear: Int?,
    val imdbId: String?,
    val season: Int?,
    val subtitleCount: Int,
) {
    val isTvSeries: Boolean
        get() = type.equals(
            other = "tvseries",
            ignoreCase = true,
        ) || season != null
}

data class SubSourcePreviewLine(
    val timestamp: String,
    val text: String,
)

data class SubSourceSubtitle(
    val subtitleId: Long,
    val movieId: Int,
    val language: String,
    val releaseInfo: List<String>,
    val commentary: String?,
    val files: Int?,
    val sizeBytes: Long?,
    val hearingImpaired: Boolean,
    val foreignParts: Boolean,
    val framerate: String?,
    val productionType: String?,
    val releaseType: String?,
    val downloads: Int,
    val ratingGood: Int,
    val ratingBad: Int,
    val uploaderName: String?,
    val createdAt: String?,
    val previewLines: List<SubSourcePreviewLine> = emptyList(),
) {
    val displayTitle: String
        get() = releaseInfo.firstOrNull { it.isNotBlank() }
            ?: commentary?.lineSequence()?.firstOrNull { it.isNotBlank() }
            ?: "Subtitle #$subtitleId"
}

data class ExtractedSubtitleFile(
    val fileName: String,
    val content: ByteArray,
)

sealed interface SubSourceError {
    data object MissingApiKey : SubSourceError
    data object InvalidApiKey : SubSourceError
    data object Forbidden : SubSourceError
    data object RateLimited : SubSourceError
    data object NotFound : SubSourceError
    data object RarUnsupported : SubSourceError
    data object NoSupportedFiles : SubSourceError
    data class Message(val detail: String) : SubSourceError
}

class SubSourceException(val error: SubSourceError) : Exception(error.toString())

data class ParsedMediaQuery(
    val query: String,
    val year: Int? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val imdbId: String? = null,
    val releaseTokens: Set<String> = emptySet(),
) {
    val episodeTag: String?
        get() = if (season != null && episode != null) {
            String.format(
                Locale.ROOT,
                "S%02dE%02d",
                season,
                episode,
            )
        } else {
            null
        }
}

object SubSourceQueryParser {
    private val videoExtensions = setOf(
        "mkv",
        "mp4",
        "avi",
        "mov",
        "m4v",
        "wmv",
        "flv",
        "webm",
        "ts",
        "m2ts",
        "mpg",
        "mpeg",
        "iso",
        "vob",
    )

    private val imdbRegex = Regex(
        pattern = """\b(tt\d{6,10})\b""",
        option = RegexOption.IGNORE_CASE,
    )

    private val seasonEpisodeRegex = Regex(
        pattern = "(?i)(?:^|[\\s._\\-\\[\\(])" +
            "(?:s(\\d{1,2})[\\s._\\-]*e(\\d{1,3})|(\\d{1,2})x(\\d{1,3}))" +
            "(?:$|[\\s._\\-\\]\\)])",
    )

    private val seasonEpisodeWordsRegex = Regex(
        pattern = "(?i)\\bseason[\\s._\\-]*(\\d{1,2})[\\s._\\-]*episode[\\s._\\-]*(\\d{1,3})\\b",
    )

    private val seasonOnlyRegex = Regex(
        pattern = "(?i)(?:^|[\\s._\\-\\[\\(])" +
            "(?:s(\\d{1,2})|season[\\s._\\-]*(\\d{1,2}))" +
            "(?:$|[\\s._\\-\\]\\)])",
    )

    private val yearRegex = Regex(
        pattern = "(?:^|(?<=[\\s._\\-\\[\\(]))((?:19|20)\\d{2})(?=$|[\\s._\\-\\]\\)])",
    )

    private val technicalCutRegex = Regex(
        pattern = "(?i)(?:^|[\\s._\\-\\[\\(])(?:" +
            "2160p|1440p|1080p|720p|576p|480p|4k|uhd|hdr10\\+?|hdr|dv|dovi|sdr|" +
            "blu[\\s._\\-]?ray|brrip|bdrip|bdremux|remux|" +
            "web[\\s._\\-]?dl|web[\\s._\\-]?rip|web|hdrip|dvdrip|hdtv|" +
            "hevc|avc|x265|x264|h\\.?265|h\\.?264|av1|10bit|8bit|" +
            "truehd|atmos|dts[\\s._\\-]?hd|dts|eac3|e-ac-3|ddp?|ac3|flac|aac|" +
            "proper|repack|hybrid|extended|unrated|remastered|imax|multi|dual|subbed|dubbed" +
            ")(?:$|[\\s._\\-\\]\\)])",
    )

    private val knownReleaseTokens = setOf(
        "2160p",
        "1080p",
        "720p",
        "480p",
        "4k",
        "uhd",
        "bluray",
        "bdrip",
        "brrip",
        "remux",
        "webdl",
        "web-dl",
        "webrip",
        "hdtv",
        "dvdrip",
        "hdrip",
        "proper",
        "repack",
        "extended",
        "unrated",
        "hybrid",
        "imax",
        "remastered",
        "framestor",
        "cinephiles",
        "ctrlhd",
        "playhd",
        "rarbg",
        "yts",
        "yify",
        "ntb",
        "flux",
        "epsilon",
        "silence",
        "skgtv",
        "sparks",
        "geckos",
        "evo",
        "fgt",
        "tigole",
        "qxr",
    )

    fun parse(rawTitle: String): ParsedMediaQuery {
        val trimmed = rawTitle.trim()
        if (trimmed.isEmpty()) return ParsedMediaQuery(query = "")

        val imdbMatch = imdbRegex.find(trimmed)
        if (imdbMatch != null && trimmed.matches(imdbRegex)) {
            return ParsedMediaQuery(
                query = imdbMatch.groupValues[1].lowercase(Locale.ROOT),
                imdbId = imdbMatch.groupValues[1].lowercase(Locale.ROOT),
            )
        }

        val withoutExt = stripVideoExtension(trimmed)
        val releaseTokens = extractReleaseTokens(withoutExt)

        val seMatch = seasonEpisodeRegex.find(withoutExt)
            ?: seasonEpisodeWordsRegex.find(withoutExt)
        val seasonOnlyMatch = if (seMatch == null) seasonOnlyRegex.find(withoutExt) else null

        val season = when {
            seMatch != null -> {
                seMatch.groupValues[1].ifEmpty { seMatch.groupValues[3] }.toIntOrNull()
            }

            seasonOnlyMatch != null -> {
                seasonOnlyMatch.groupValues[1].ifEmpty {
                    seasonOnlyMatch.groupValues[2]
                }.toIntOrNull()
            }

            else -> null
        }
        val episode = seMatch?.let {
            it.groupValues[2].ifEmpty { it.groupValues[4] }.toIntOrNull()
        }

        val beforeSeason = when {
            seMatch != null && seMatch.range.first > 0 -> {
                withoutExt.substring(
                    startIndex = 0,
                    endIndex = seMatch.range.first,
                )
            }

            seasonOnlyMatch != null && seasonOnlyMatch.range.first > 0 -> {
                withoutExt.substring(
                    startIndex = 0,
                    endIndex = seasonOnlyMatch.range.first,
                )
            }

            else -> withoutExt
        }

        val yearMatches = yearRegex.findAll(beforeSeason).toList()
        val yearMatch = yearMatches.lastOrNull { it.range.first > 0 }
        val year = yearMatch?.groupValues?.get(1)?.toIntOrNull()

        var titlePart = if (yearMatch != null) {
            beforeSeason.substring(
                startIndex = 0,
                endIndex = yearMatch.range.first,
            )
        } else {
            beforeSeason
        }

        val techMatch = technicalCutRegex.find(titlePart)
        if (techMatch != null && techMatch.range.first > 0) {
            titlePart = titlePart.substring(
                startIndex = 0,
                endIndex = techMatch.range.first,
            )
        }

        val cleanedTitle = titlePart
            .replace(
                regex = Regex("""[._]+"""),
                replacement = " ",
            )
            .replace(
                regex = Regex("""[\[\]\(\)]+"""),
                replacement = " ",
            )
            .replace(
                regex = Regex("""\s*-\s*$"""),
                replacement = "",
            )
            .replace(
                regex = Regex("""\s+"""),
                replacement = " ",
            )
            .trim()
            .ifEmpty {
                withoutExt.replace(
                    regex = Regex("""[._]+"""),
                    replacement = " ",
                ).trim()
            }

        return ParsedMediaQuery(
            query = cleanedTitle,
            year = year,
            season = season,
            episode = episode,
            imdbId = imdbMatch?.groupValues?.get(1)?.lowercase(Locale.ROOT),
            releaseTokens = releaseTokens,
        )
    }

    fun isEpisodeMatch(text: String, season: Int?, episode: Int?): Boolean {
        if (episode == null) return false
        val normalized = text.lowercase(Locale.ROOT)
        val s = season
        val patterns = buildList {
            if (s != null) {
                add(
                    Regex(
                        String.format(
                            Locale.ROOT,
                            """(?:^|[^a-z0-9])s0*%de0*%d(?:[^0-9]|$)""",
                            s,
                            episode,
                        ),
                    ),
                )
                add(
                    Regex(
                        String.format(
                            Locale.ROOT,
                            """(?:^|[^a-z0-9])%dx0*%d(?:[^0-9]|$)""",
                            s,
                            episode,
                        ),
                    ),
                )
            } else {
                add(
                    Regex(
                        String.format(
                            Locale.ROOT,
                            """(?:^|[^a-z0-9])e0*%d(?:[^0-9]|$)""",
                            episode,
                        ),
                    ),
                )
            }
        }
        return patterns.any { it.containsMatchIn(normalized) }
    }

    fun scoreSubtitleMatch(subtitle: SubSourceSubtitle, parsed: ParsedMediaQuery): Int {
        val combined = buildString {
            subtitle.releaseInfo.forEach {
                append(it)
                append(' ')
            }
            subtitle.commentary?.let { append(it) }
        }.lowercase(Locale.ROOT)
            .replace(
                oldValue = "web-dl",
                newValue = "webdl",
            )
            .replace(
                oldValue = "blu-ray",
                newValue = "bluray",
            )

        var score = 0
        if (parsed.episode != null) {
            if (isEpisodeMatch(
                    text = combined,
                    season = parsed.season,
                    episode = parsed.episode,
                )
            ) {
                score += 100
            } else if (seasonEpisodeRegex.containsMatchIn(combined)) {
                score -= 50
            } else if (containsSeasonPackHint(combined)) {
                score += 30
            }
        }
        for (token in parsed.releaseTokens) {
            val normalizedToken = token
                .replace(
                    oldValue = "web-dl",
                    newValue = "webdl",
                )
                .replace(
                    oldValue = "blu-ray",
                    newValue = "bluray",
                )
            if (combined.contains(normalizedToken)) {
                score += 10
            }
        }
        return score
    }

    fun isStrongMatch(subtitle: SubSourceSubtitle, parsed: ParsedMediaQuery): Boolean {
        val score = scoreSubtitleMatch(
            subtitle = subtitle,
            parsed = parsed,
        )
        return if (parsed.episode != null) {
            score >= 100
        } else {
            parsed.releaseTokens.isNotEmpty() && score >= 20
        }
    }

    fun sortMovies(
        movies: List<SubSourceMedia>,
        parsed: ParsedMediaQuery,
    ): List<SubSourceMedia> {
        val queryLower = parsed.query.lowercase(Locale.ROOT)
        return movies.sortedByDescending { movie ->
            var score = 0
            if (movie.title.equals(
                    other = parsed.query,
                    ignoreCase = true,
                )
            ) {
                score += 100
            } else if (queryLower.isNotEmpty() &&
                movie.title.lowercase(Locale.ROOT).contains(queryLower)
            ) {
                score += 40
            }
            if (parsed.season != null) {
                if (movie.isTvSeries) score += 25
                if (movie.season == parsed.season) score += 120
            } else if (parsed.year != null) {
                if (!movie.isTvSeries) score += 20
                if (movie.releaseYear == parsed.year) score += 80
            }
            score * 1000 + movie.subtitleCount.coerceAtMost(999)
        }
    }

    fun sortSubtitles(
        subtitles: List<SubSourceSubtitle>,
        parsed: ParsedMediaQuery,
    ): List<SubSourceSubtitle> {
        if (parsed.episode == null && parsed.releaseTokens.isEmpty()) return subtitles
        return subtitles.sortedWith(
            compareByDescending<SubSourceSubtitle> {
                scoreSubtitleMatch(
                    subtitle = it,
                    parsed = parsed,
                )
            }.thenByDescending { it.downloads },
        )
    }

    private fun containsSeasonPackHint(text: String): Boolean =
        text.contains("all episode") ||
            text.contains("complete") ||
            text.contains("season pack") ||
            Regex("""\bs\d{1,2}\b(?!\s*e\d)""").containsMatchIn(text)

    private fun stripVideoExtension(raw: String): String {
        val dot = raw.lastIndexOf('.')
        if (dot <= 0) return raw
        val ext = raw.substring(dot + 1).lowercase(Locale.ROOT)
        return if (ext in videoExtensions) {
            raw.substring(
                startIndex = 0,
                endIndex = dot,
            )
        } else {
            raw
        }
    }

    private fun extractReleaseTokens(text: String): Set<String> {
        val lower = text.lowercase(Locale.ROOT)
        val tokens = linkedSetOf<String>()
        lower.split(Regex("""[\s._\-\[\]\(\)]+"""))
            .filter { it.isNotBlank() }
            .forEach { word ->
                if (word in knownReleaseTokens) {
                    tokens.add(word)
                }
            }
        if (lower.contains("web-dl") || lower.contains("web.dl")) tokens.add("webdl")
        if (lower.contains("blu-ray") || lower.contains("blu.ray")) tokens.add("bluray")
        return tokens
    }
}

fun maskSubSourceApiKey(apiKey: String): String {
    val trimmed = apiKey.trim()
    if (trimmed.isEmpty()) return ""
    if (trimmed.length <= 8) return "****"
    val prefix = trimmed.take(3)
    val suffix = trimmed.takeLast(4)
    return "$prefix...$suffix"
}

object SubSourcePreviewParser {
    private const val DEFAULT_MAX_LINES = 6

    private val srtTimeLineRegex = Regex(
        pattern = "^\\s*(\\d{1,2}:\\d{2}:\\d{2}[.,]\\d{1,3}|\\d{2}:\\d{2}[.,]\\d{1,3})" +
            "\\s*-->\\s*(?:\\d{1,2}:\\d{2}:\\d{2}[.,]\\d{1,3}|\\d{2}:\\d{2}[.,]\\d{1,3})",
    )
    private val assOverrideTagRegex = Regex(pattern = "\\{[^}]*\\}")
    private val htmlTagRegex = Regex(pattern = "<[^>]+>")
    private val whitespaceRegex = Regex(pattern = "\\s+")
    private val cueNumberRegex = Regex(pattern = "^\\d+$")
    private val controlCharsRegex = Regex(pattern = "[\\u0001-\\u0008\\u000B\\u000C\\u000E-\\u001F]")

    fun parse(
        rawPreview: String?,
        maxLines: Int = DEFAULT_MAX_LINES,
    ): List<SubSourcePreviewLine> {
        if (rawPreview.isNullOrBlank() || maxLines <= 0) return emptyList()
        val hadNulBytes = rawPreview.contains('\u0000')
        val recovered = if (hadNulBytes) {
            rawPreview
                .replace(
                    oldValue = "\u0010\u0001",
                    newValue = "Đ",
                )
                .replace(
                    oldValue = "\u0011\u0001",
                    newValue = "đ",
                )
                .replace(
                    oldValue = "\u0000",
                    newValue = "",
                )
        } else {
            rawPreview
        }
        val normalized = recovered
            .trimStart(
                '\uFEFF',
                '\uFFFD',
            )
            .replace(
                regex = controlCharsRegex,
                replacement = "",
            )
            .replace(
                oldValue = "\r\n",
                newValue = "\n",
            )
            .replace(
                oldChar = '\r',
                newChar = '\n',
            )
        val lines = normalized.lines()
        val hasAssDialogue = lines.any {
            it.trimStart().startsWith(
                prefix = "Dialogue:",
                ignoreCase = true,
            )
        }
        return if (hasAssDialogue) {
            parseAss(
                lines = lines,
                maxLines = maxLines,
            )
        } else {
            parseSrtOrVtt(
                lines = lines,
                maxLines = maxLines,
            )
        }
    }

    private fun parseSrtOrVtt(
        lines: List<String>,
        maxLines: Int,
    ): List<SubSourcePreviewLine> {
        val cues = mutableListOf<SubSourcePreviewLine>()
        var currentTimestamp: String? = null
        val textParts = mutableListOf<String>()

        fun flushCue() {
            val ts = currentTimestamp ?: return
            val cleaned = cleanDialogueText(
                raw = textParts.joinToString(separator = " "),
            )
            if (cleaned.isNotEmpty()) {
                cues.add(
                    SubSourcePreviewLine(
                        timestamp = formatShortTimestamp(ts),
                        text = cleaned,
                    ),
                )
            }
            currentTimestamp = null
            textParts.clear()
        }

        for (rawLine in lines) {
            val line = rawLine.trim()
            val timeMatch = srtTimeLineRegex.find(line)
            if (timeMatch != null) {
                flushCue()
                if (cues.size >= maxLines) break
                currentTimestamp = timeMatch.groupValues[1]
                continue
            }
            if (currentTimestamp == null) continue
            if (line.isEmpty()) {
                flushCue()
                if (cues.size >= maxLines) break
                continue
            }
            if (textParts.isEmpty() && cueNumberRegex.matches(line)) continue
            textParts.add(line)
        }
        if (cues.size < maxLines) {
            flushCue()
        }
        return cues
    }

    private fun parseAss(
        lines: List<String>,
        maxLines: Int,
    ): List<SubSourcePreviewLine> {
        var startIndex = 1
        var textIndex = 9
        var fieldCount = 10
        val cues = mutableListOf<SubSourcePreviewLine>()

        for (rawLine in lines) {
            val trimmed = rawLine.trimStart()
            if (trimmed.startsWith(
                    prefix = "Format:",
                    ignoreCase = true,
                ) && trimmed.contains(
                    other = "Text",
                    ignoreCase = true,
                )
            ) {
                val fields = trimmed
                    .substringAfter(':')
                    .split(',')
                    .map { it.trim().lowercase(Locale.ROOT) }
                val foundStart = fields.indexOf("start")
                val foundText = fields.indexOf("text")
                if (foundStart >= 0 && foundText > foundStart) {
                    startIndex = foundStart
                    textIndex = foundText
                    fieldCount = fields.size
                }
                continue
            }
            if (!trimmed.startsWith(
                    prefix = "Dialogue:",
                    ignoreCase = true,
                )
            ) {
                continue
            }
            val parts = trimmed
                .substringAfter(':')
                .split(
                    ',',
                    limit = fieldCount,
                )
            if (parts.size <= textIndex) continue
            val rawStart = parts[startIndex].trim()
            val rawText = parts[textIndex]
                .replace(
                    oldValue = "\\N",
                    newValue = " ",
                )
                .replace(
                    oldValue = "\\n",
                    newValue = " ",
                )
                .replace(
                    oldValue = "\\h",
                    newValue = " ",
                )
            val cleaned = cleanDialogueText(raw = rawText)
            if (cleaned.isNotEmpty()) {
                cues.add(
                    SubSourcePreviewLine(
                        timestamp = formatShortTimestamp(rawStart),
                        text = cleaned,
                    ),
                )
                if (cues.size >= maxLines) break
            }
        }
        return cues
    }

    private fun cleanDialogueText(raw: String): String = raw
        .replace(
            regex = assOverrideTagRegex,
            replacement = "",
        )
        .replace(
            regex = htmlTagRegex,
            replacement = "",
        )
        .replace(
            regex = whitespaceRegex,
            replacement = " ",
        )
        .trim()

    private fun formatShortTimestamp(raw: String): String {
        val normalized = raw
            .trim()
            .replace(
                oldChar = ',',
                newChar = '.',
            )
        val mainPart = normalized.substringBefore('.')
        val fracPart = normalized
            .substringAfter(
                delimiter = '.',
                missingDelimiterValue = "",
            )
        val segments = mainPart.split(':')
        val paddedMain = when (segments.size) {
            3 -> String.format(
                Locale.ROOT,
                "%02d:%02d:%02d",
                segments[0].toIntOrNull() ?: 0,
                segments[1].toIntOrNull() ?: 0,
                segments[2].toIntOrNull() ?: 0,
            )

            2 -> String.format(
                Locale.ROOT,
                "00:%02d:%02d",
                segments[0].toIntOrNull() ?: 0,
                segments[1].toIntOrNull() ?: 0,
            )

            else -> mainPart
        }
        return if (fracPart.isNotEmpty()) {
            "$paddedMain.${fracPart.first()}"
        } else {
            paddedMain
        }
    }
}
