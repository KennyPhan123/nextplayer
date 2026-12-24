package dev.anilbeesetti.nextplayer.core.media.network.cinema

import java.security.MessageDigest
import java.util.Locale

data class CinemaMediaMetadata(
    val title: String,
    val year: Int?,
    val isSeries: Boolean,
    val seriesName: String,
    val season: Int?,
    val episode: Int?,
    val episodeCode: String,
    val episodeTitle: String,
    val resolution: String,
    val hdr: List<String>,
    val hasDV: Boolean,
    val hasHDR10P: Boolean,
    val hasHDR: Boolean,
    val audio: String,
    val audioLogo: String,
    val audioSub: String,
    val audioChannels: String,
    val hasObjectAudio: Boolean,
    val codec: String,
    val source: String,
    val discLogo: String,
    val isRemux: Boolean,
    val editions: List<String>,
    val group: String,
    val posterKey: String,
)

object CinemaMediaParser {

    private const val DOT_SENTINEL = "\u0001"

    private val NON_GROUPS = setOf(
        "DL",
        "RAY",
        "MA",
        "HD",
        "X",
        "264",
        "265",
    )

    private val EXT_REGEX = Regex("\\.[^.]+$")
    private val GROUP_REGEX = Regex("-([A-Za-z0-9]{2,20})$")
    private val EPISODE_REGEX = Regex(
        "\\bS(\\d{1,2})E(\\d{1,2})\\b",
        RegexOption.IGNORE_CASE,
    )
    private val TECH_BOUNDARY_REGEX = Regex(
        "\\b(2160p|1080p|720p|UHD|Blu-?Ray|REMUX|WEB-?DL|WEBRip|PROPER|REPACK|HYBRID|" +
            "Final\\.Cut|Extended|Director.?s\\.Cut|Theatrical|Remastered|" +
            "Criterion\\.Collection|4K\\.Remaster|IMAX|HEVC|AVC|H\\.?26[45])\\b",
        RegexOption.IGNORE_CASE,
    )
    private val YEAR_REGEX = Regex("\\b(19\\d{2}|20[0-3]\\d)\\b")
    private val RES_4K_REGEX = Regex(
        "\\b(2160p|4K|UHD)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val RES_2160P_REGEX = Regex(
        "\\b2160p\\b",
        RegexOption.IGNORE_CASE,
    )
    private val RES_1080P_REGEX = Regex(
        "\\b1080p\\b",
        RegexOption.IGNORE_CASE,
    )
    private val RES_720P_REGEX = Regex(
        "\\b720p\\b",
        RegexOption.IGNORE_CASE,
    )
    private val DV_REGEX = Regex(
        "(?:^|[^A-Za-z0-9])(DV|DoVi|Dolby\\.?Vision)(?:$|[^A-Za-z0-9])",
        RegexOption.IGNORE_CASE,
    )
    private val HDR10_PLUS_REGEX = Regex(
        "(?:^|[^A-Za-z0-9])(HDR10\\+|HDR10P)(?:$|[^A-Za-z0-9])",
        RegexOption.IGNORE_CASE,
    )
    private val HDR10_REGEX = Regex(
        "(?:^|[^A-Za-z0-9])HDR(10)?(?:$|[^A-Za-z0-9+P])",
        RegexOption.IGNORE_CASE,
    )
    private val SDR_REGEX = Regex(
        "(?:^|[^A-Za-z0-9])SDR(?:$|[^A-Za-z0-9])",
        RegexOption.IGNORE_CASE,
    )

    private val TRUEHD_ATMOS_REGEX = Regex(
        "TrueHD.*Atmos|Atmos.*TrueHD",
        RegexOption.IGNORE_CASE,
    )
    private val TRUEHD_ATMOS_CH_REGEX = Regex(
        "(?:Atmos|TrueHD)[.\\s]*([57]\\.1)",
        RegexOption.IGNORE_CASE,
    )
    private val DDP_ATMOS_REGEX = Regex(
        "DD[+P].*Atmos|Atmos.*DD[+P]|EAC3.*Atmos",
        RegexOption.IGNORE_CASE,
    )
    private val DDP_ATMOS_CH_REGEX = Regex(
        "(?:DD[+P]|EAC3|Atmos)[.\\s]*([57]\\.1)",
        RegexOption.IGNORE_CASE,
    )
    private val DTS_X_REGEX = Regex(
        "DTS[-.]?X",
        RegexOption.IGNORE_CASE,
    )
    private val DTS_X_CH_REGEX = Regex(
        "DTS[-.]?X[.\\s]*([57]\\.1)",
        RegexOption.IGNORE_CASE,
    )
    private val DTS_HD_MA_REGEX = Regex(
        "DTS[-.]?HD[-.]?MA",
        RegexOption.IGNORE_CASE,
    )
    private val DTS_HD_MA_CH_REGEX = Regex(
        "MA\\.?([1257]\\.[01])",
        RegexOption.IGNORE_CASE,
    )
    private val TRUEHD_REGEX = Regex(
        "TrueHD",
        RegexOption.IGNORE_CASE,
    )
    private val TRUEHD_CH_REGEX = Regex(
        "TrueHD\\.?([1257]\\.[01])",
        RegexOption.IGNORE_CASE,
    )
    private val FLAC_REGEX = Regex(
        "FLAC",
        RegexOption.IGNORE_CASE,
    )
    private val FLAC_CH_REGEX = Regex(
        "FLAC\\.?([1257]\\.[01])",
        RegexOption.IGNORE_CASE,
    )
    private val LPCM_REGEX = Regex(
        "LPCM",
        RegexOption.IGNORE_CASE,
    )
    private val LPCM_CH_REGEX = Regex(
        "LPCM\\.?([1257]\\.[01])",
        RegexOption.IGNORE_CASE,
    )
    private val DDP_REGEX = Regex(
        "DD[+P]\\.?([25]\\.[01])|EAC3",
        RegexOption.IGNORE_CASE,
    )
    private val DDP_CH_REGEX = Regex(
        "(?:DD[+P]|EAC3)\\.?([25]\\.[01])",
        RegexOption.IGNORE_CASE,
    )
    private val DD_REGEX = Regex(
        "\\b(?:AC3|DD)\\.?([125]\\.[01])\\b",
        RegexOption.IGNORE_CASE,
    )
    private val DTS_REGEX = Regex(
        "\\bDTS\\b",
        RegexOption.IGNORE_CASE,
    )
    private val DTS_CH_REGEX = Regex(
        "\\bDTS\\.?([1257]\\.[01])\\b",
        RegexOption.IGNORE_CASE,
    )

    private val HEVC_REGEX = Regex(
        "\\b(HEVC|x265|H\\.?265)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val AVC_REGEX = Regex(
        "\\b(AVC|x264|H\\.?264)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val VC1_REGEX = Regex(
        "\\bVC-?1\\b",
        RegexOption.IGNORE_CASE,
    )
    private val REMUX_REGEX = Regex(
        "\\bREMUX\\b",
        RegexOption.IGNORE_CASE,
    )
    private val WEBDL_REGEX = Regex(
        "WEB-?DL|WEBRip",
        RegexOption.IGNORE_CASE,
    )
    private val BLURAY_OR_REMUX_REGEX = Regex(
        "\\bBlu-?Ray\\b|\\bREMUX\\b",
        RegexOption.IGNORE_CASE,
    )

    private val EDITION_RULES: List<Pair<Regex, String>> = listOf(
        Regex(
            "\\bCriterion\\.?Collection\\b",
            RegexOption.IGNORE_CASE,
        ) to "Criterion",
        Regex(
            "\\bFinal\\.?Cut\\b",
            RegexOption.IGNORE_CASE,
        ) to "Final Cut",
        Regex(
            "\\bDirector.?s\\.?Cut\\b",
            RegexOption.IGNORE_CASE,
        ) to "Director's Cut",
        Regex(
            "\\bExtended\\b",
            RegexOption.IGNORE_CASE,
        ) to "Extended",
        Regex(
            "\\bTheatrical\\b",
            RegexOption.IGNORE_CASE,
        ) to "Theatrical",
        Regex(
            "\\bIMAX\\b",
            RegexOption.IGNORE_CASE,
        ) to "IMAX",
        Regex(
            "\\b4K\\.?Remaster\\b",
            RegexOption.IGNORE_CASE,
        ) to "4K Remaster",
        Regex(
            "\\bRemastered\\b",
            RegexOption.IGNORE_CASE,
        ) to "Remastered",
        Regex(
            "\\bHYBRID\\b",
            RegexOption.IGNORE_CASE,
        ) to "Hybrid",
    )

    private val ABBREV_SPACE_REGEX = Regex(
        "\\b(A\\.I\\.|Dr\\.|Mr\\.|Mrs\\.|Ms\\.|St\\.)(?=[A-Za-z])",
    )
    private val AKA_REGEX = Regex(
        "\\.aka\\.",
        RegexOption.IGNORE_CASE,
    )
    private val MULTI_SPACE_REGEX = Regex("\\s+")
    private val TRIM_PUNCT_REGEX = Regex("^[\\s\\-._]+|[\\s\\-._]+$")
    private val SPACE_BEFORE_PAREN_REGEX = Regex("\\s+\\)")
    private val PAREN_CONTENT_REGEX = Regex("\\(([^)]+)\\)")
    private val PAREN_STRIP_REGEX = Regex("\\s*\\([^)]*\\)")
    private val MOVIE_NUM_REGEX = Regex(
        "\\bMovie\\s+\\d+\\b",
        RegexOption.IGNORE_CASE,
    )
    private val OR_SPLIT_REGEX = Regex(
        "\\bor\\b",
        RegexOption.IGNORE_CASE,
    )
    private val TRIM_QUERY_REGEX = Regex("^[\\s\\-.:]+|[\\s\\-.:]+$")

    fun parse(filename: String): CinemaMediaMetadata {
        val stem = EXT_REGEX.replace(
            filename,
            "",
        )

        val groupMatch = GROUP_REGEX.find(stem)
        val group = groupMatch?.groupValues?.getOrNull(1)?.takeUnless {
            it.uppercase(Locale.ROOT) in NON_GROUPS
        }.orEmpty()

        val epMatch = EPISODE_REGEX.find(stem)
        val isSeries = epMatch != null
        val season = epMatch?.groupValues?.getOrNull(1)?.toIntOrNull()
        val episode = epMatch?.groupValues?.getOrNull(2)?.toIntOrNull()

        val techMatch = TECH_BOUNDARY_REGEX.find(stem)
        val head = if (techMatch != null) {
            stem.substring(
                0,
                techMatch.range.first,
            )
        } else {
            stem
        }
        val tail = if (techMatch != null) stem.substring(techMatch.range.first) else ""

        var year: Int? = null
        var seriesName = ""
        var episodeTitle = ""
        val title: String
        val techRegion: String

        if (isSeries && epMatch != null) {
            seriesName = cleanTitleText(
                stem.substring(
                    0,
                    epMatch.range.first,
                ),
            )
            val afterEp = stem.substring(epMatch.range.last + 1)
            val techEpMatch = TECH_BOUNDARY_REGEX.find(afterEp)
            val epRaw = if (techEpMatch != null) {
                afterEp.substring(
                    0,
                    techEpMatch.range.first,
                )
            } else {
                ""
            }
            episodeTitle = cleanTitleText(epRaw)
            year = YEAR_REGEX.find(seriesName)?.groupValues?.getOrNull(1)?.toIntOrNull()
            title = seriesName.ifEmpty { stem }
            techRegion = if (techEpMatch != null) {
                afterEp.substring(techEpMatch.range.first)
            } else {
                tail
            }
        } else {
            val yearMatches = YEAR_REGEX.findAll(head).toList()
            if (yearMatches.isNotEmpty()) {
                val lastYear = yearMatches.last()
                year = lastYear.groupValues[1].toIntOrNull()
                val titleRaw = head.substring(
                    0,
                    lastYear.range.first,
                )
                val between = head.substring(lastYear.range.last + 1)
                techRegion = "$between $tail"
                title = cleanTitleText(titleRaw).ifEmpty { stem }
            } else {
                techRegion = tail
                title = cleanTitleText(head).ifEmpty { stem }
            }
        }

        val resolution = when {
            RES_4K_REGEX.containsMatchIn(stem) -> {
                if (RES_1080P_REGEX.containsMatchIn(stem) &&
                    !RES_2160P_REGEX.containsMatchIn(stem)
                ) {
                    "1080p"
                } else {
                    "4K"
                }
            }

            RES_1080P_REGEX.containsMatchIn(stem) -> "1080p"

            RES_720P_REGEX.containsMatchIn(stem) -> "720p"

            else -> ""
        }

        val hdr = buildList {
            if (DV_REGEX.containsMatchIn(techRegion)) add("Dolby Vision")
            when {
                HDR10_PLUS_REGEX.containsMatchIn(techRegion) -> add("HDR10+")
                HDR10_REGEX.containsMatchIn(techRegion) -> add("HDR10")
                SDR_REGEX.containsMatchIn(techRegion) -> add("SDR")
            }
        }

        val audioInfo = parseAudio(techRegion = techRegion)

        val codec = when {
            HEVC_REGEX.containsMatchIn(techRegion) -> "HEVC"
            AVC_REGEX.containsMatchIn(techRegion) -> "AVC"
            VC1_REGEX.containsMatchIn(techRegion) -> "VC-1"
            else -> ""
        }

        val isRemux = REMUX_REGEX.containsMatchIn(techRegion)
        val isWebdl = WEBDL_REGEX.containsMatchIn(techRegion)
        val source = when {
            isRemux -> "REMUX"
            isWebdl -> "WEB-DL"
            else -> "Blu-ray"
        }
        val discLogo = when {
            isWebdl && !isRemux -> ""
            resolution == "4K" -> "uhd_bluray"
            resolution == "1080p" || BLURAY_OR_REMUX_REGEX.containsMatchIn(techRegion) -> "bluray"
            else -> ""
        }

        val editions = EDITION_RULES.mapNotNull { (pattern, label) ->
            label.takeIf { pattern.containsMatchIn(techRegion) }
        }

        val keyTitle = if (isSeries) seriesName.ifEmpty { title } else title
        val keyPrefix = if (isSeries) "tv" else "mv"
        val normalizedKeyTitle = keyTitle.lowercase(Locale.ROOT).trim()
        val posterKey = md5Hex12("$keyPrefix|$normalizedKeyTitle|${year ?: ""}")
        val episodeCode = if (isSeries && season != null && episode != null) {
            String.format(
                Locale.ROOT,
                "S%02dE%02d",
                season,
                episode,
            )
        } else {
            ""
        }

        return CinemaMediaMetadata(
            title = title,
            year = year,
            isSeries = isSeries,
            seriesName = seriesName,
            season = season,
            episode = episode,
            episodeCode = episodeCode,
            episodeTitle = episodeTitle,
            resolution = resolution,
            hdr = hdr,
            hasDV = "Dolby Vision" in hdr,
            hasHDR10P = "HDR10+" in hdr,
            hasHDR = hdr.any { it in HDR_FORMATS },
            audio = audioInfo.audio,
            audioLogo = audioInfo.audioLogo,
            audioSub = audioInfo.audioSub,
            audioChannels = audioInfo.audioChannels,
            hasObjectAudio = audioInfo.hasObjectAudio,
            codec = codec,
            source = source,
            discLogo = discLogo,
            isRemux = isRemux,
            editions = editions,
            group = group,
            posterKey = posterKey,
        )
    }

    fun tmdbQueryCandidates(title: String): List<String> {
        val raw = mutableListOf<String>()
        PAREN_CONTENT_REGEX.find(title)?.groupValues?.getOrNull(1)?.trim()?.let {
            raw.add(it)
        }
        val clean = PAREN_STRIP_REGEX.replace(
            title,
            "",
        ).trim()
        raw.add(clean)
        if (MOVIE_NUM_REGEX.containsMatchIn(clean)) {
            raw.add(
                MOVIE_NUM_REGEX.replace(
                    clean,
                    "",
                ).trim(),
            )
            val parts = MOVIE_NUM_REGEX.split(clean)
            val after = parts.lastOrNull().orEmpty().trim()
            if (after.length > 4) raw.add(after)
        }
        if (" or " in clean.lowercase(Locale.ROOT) && clean.length > 30) {
            raw.add(OR_SPLIT_REGEX.split(clean).firstOrNull().orEmpty().trim())
        }

        val seen = HashSet<String>()
        val result = mutableListOf<String>()
        for (candidate in raw) {
            val normalized = TRIM_QUERY_REGEX.replace(
                MULTI_SPACE_REGEX.replace(
                    candidate,
                    " ",
                ),
                "",
            )
            if (normalized.isNotEmpty() && seen.add(normalized.lowercase(Locale.ROOT))) {
                result.add(normalized)
            }
        }
        return result
    }

    private fun cleanTitleText(raw: String): String {
        var t = raw
        t = t.replace(
            Regex("\\bA\\.I\\."),
            "A${DOT_SENTINEL}I$DOT_SENTINEL",
        )
        t = t.replace(
            Regex("\\bDr\\."),
            "Dr$DOT_SENTINEL",
        )
        t = t.replace(
            Regex("\\bMr\\."),
            "Mr$DOT_SENTINEL",
        )
        t = t.replace(
            Regex("\\bMrs\\."),
            "Mrs$DOT_SENTINEL",
        )
        t = t.replace(
            Regex("\\bMs\\."),
            "Ms$DOT_SENTINEL",
        )
        t = t.replace(
            Regex("\\bSt\\."),
            "St$DOT_SENTINEL",
        )
        t = t.replace(
            Regex("\\bBlvd\\b"),
            "Blvd$DOT_SENTINEL",
        )
        t = AKA_REGEX.replace(
            t,
            " (",
        )
        if ('(' in t && ')' !in t) t += ")"
        t = t.replace(
            '.',
            ' ',
        ).replace(
            '_',
            ' ',
        ).replace(
            DOT_SENTINEL,
            ".",
        )
        t = ABBREV_SPACE_REGEX.replace(
            t,
            "$1 ",
        )
        t = MULTI_SPACE_REGEX.replace(
            t,
            " ",
        )
        t = TRIM_PUNCT_REGEX.replace(
            t,
            "",
        )
        t = SPACE_BEFORE_PAREN_REGEX.replace(
            t,
            ")",
        )
        return t
    }

    private fun parseAudio(techRegion: String): ParsedAudio {
        if (TRUEHD_ATMOS_REGEX.containsMatchIn(techRegion)) {
            val ch = TRUEHD_ATMOS_CH_REGEX.find(techRegion)?.groupValues?.getOrNull(1).orEmpty()
            return ParsedAudio(
                audio = "TrueHD Atmos $ch".trim(),
                audioLogo = "dolby_atmos",
                audioSub = "TrueHD",
                audioChannels = ch,
                hasObjectAudio = true,
            )
        }
        if (DDP_ATMOS_REGEX.containsMatchIn(techRegion)) {
            val ch = DDP_ATMOS_CH_REGEX.find(techRegion)?.groupValues?.getOrNull(1).orEmpty()
            return ParsedAudio(
                audio = "DD+ Atmos $ch".trim(),
                audioLogo = "dolby_atmos",
                audioSub = "DD+",
                audioChannels = ch,
                hasObjectAudio = true,
            )
        }
        if (DTS_X_REGEX.containsMatchIn(techRegion)) {
            val ch = DTS_X_CH_REGEX.find(techRegion)?.groupValues?.getOrNull(1).orEmpty()
            return ParsedAudio(
                audio = "DTS:X $ch".trim(),
                audioLogo = "dts_x",
                audioSub = "",
                audioChannels = ch,
                hasObjectAudio = true,
            )
        }
        if (DTS_HD_MA_REGEX.containsMatchIn(techRegion)) {
            val ch = DTS_HD_MA_CH_REGEX.find(techRegion)?.groupValues?.getOrNull(1).orEmpty()
            return ParsedAudio(
                audio = "DTS-HD MA $ch".trim(),
                audioLogo = "dts_hd_ma",
                audioSub = "",
                audioChannels = ch,
                hasObjectAudio = false,
            )
        }
        if (TRUEHD_REGEX.containsMatchIn(techRegion)) {
            val ch = TRUEHD_CH_REGEX.find(techRegion)?.groupValues?.getOrNull(1).orEmpty()
            return ParsedAudio(
                audio = "TrueHD $ch".trim(),
                audioLogo = "dolby_truehd",
                audioSub = "",
                audioChannels = ch,
                hasObjectAudio = false,
            )
        }
        if (FLAC_REGEX.containsMatchIn(techRegion)) {
            val ch = FLAC_CH_REGEX.find(techRegion)?.groupValues?.getOrNull(1).orEmpty()
            return ParsedAudio(
                audio = "FLAC $ch".trim(),
                audioLogo = "flac_trans",
                audioSub = "",
                audioChannels = ch,
                hasObjectAudio = false,
            )
        }
        if (LPCM_REGEX.containsMatchIn(techRegion)) {
            val ch = LPCM_CH_REGEX.find(techRegion)?.groupValues?.getOrNull(1).orEmpty()
            return ParsedAudio(
                audio = "LPCM $ch".trim(),
                audioLogo = "lpcm",
                audioSub = "",
                audioChannels = ch,
                hasObjectAudio = false,
            )
        }
        if (DDP_REGEX.containsMatchIn(techRegion)) {
            val ch = DDP_CH_REGEX.find(techRegion)?.groupValues?.getOrNull(1) ?: "5.1"
            return ParsedAudio(
                audio = "DD+ $ch".trim(),
                audioLogo = "ddp",
                audioSub = "",
                audioChannels = ch,
                hasObjectAudio = false,
            )
        }
        val ddMatch = DD_REGEX.find(techRegion)
        if (ddMatch != null) {
            val ch = ddMatch.groupValues.getOrNull(1).orEmpty()
            return ParsedAudio(
                audio = "DD $ch".trim(),
                audioLogo = "dd",
                audioSub = "",
                audioChannels = ch,
                hasObjectAudio = false,
            )
        }
        if (DTS_REGEX.containsMatchIn(techRegion)) {
            val ch = DTS_CH_REGEX.find(techRegion)?.groupValues?.getOrNull(1).orEmpty()
            return ParsedAudio(
                audio = "DTS $ch".trim(),
                audioLogo = "dts_2020",
                audioSub = "",
                audioChannels = ch,
                hasObjectAudio = false,
            )
        }
        return ParsedAudio()
    }

    private fun md5Hex12(value: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(value.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(12)
        for (i in 0 until 6) {
            sb.append(
                String.format(
                    Locale.ROOT,
                    "%02x",
                    digest[i].toInt() and 0xFF,
                ),
            )
        }
        return sb.toString()
    }

    private data class ParsedAudio(
        val audio: String = "",
        val audioLogo: String = "",
        val audioSub: String = "",
        val audioChannels: String = "",
        val hasObjectAudio: Boolean = false,
    )

    private val HDR_FORMATS = setOf(
        "Dolby Vision",
        "HDR10+",
        "HDR10",
        "HDR",
    )
}

fun maskTmdbApiKey(rawKey: String): String {
    val key = rawKey.trim()
    if (key.isEmpty()) return ""
    return if (key.length <= 8) {
        "*".repeat(key.length)
    } else {
        "${key.take(4)}...${key.takeLast(4)}"
    }
}
