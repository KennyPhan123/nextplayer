package dev.anilbeesetti.nextplayer.core.media.subtitle

import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubSourceClientTest {

    @Test
    fun parse_movieRemuxFilename_extractsTitleYearAndReleaseTokens() {
        val parsed = SubSourceQueryParser.parse(
            "The.Avengers.2012.UHD.BluRay.2160p.TrueHD.Atmos.7.1.DV.HEVC.HYBRID.REMUX-FraMeSToR.mkv",
        )
        assertEquals(
            "The Avengers",
            parsed.query,
        )
        assertEquals(
            2012,
            parsed.year,
        )
        assertNull(parsed.season)
        assertNull(parsed.episode)
        assertTrue("2160p" in parsed.releaseTokens)
        assertTrue("bluray" in parsed.releaseTokens)
        assertTrue("remux" in parsed.releaseTokens)
        assertTrue("framestor" in parsed.releaseTokens)
    }

    @Test
    fun parse_tvEpisodeFilename_extractsShowSeasonAndEpisode() {
        val parsed = SubSourceQueryParser.parse(
            "Stranger.Things.S01E02.Chapter.Two.2160p.DV.HEVC.REMUX-FraMeSToR.mkv",
        )
        assertEquals(
            "Stranger Things",
            parsed.query,
        )
        assertEquals(
            1,
            parsed.season,
        )
        assertEquals(
            2,
            parsed.episode,
        )
        assertEquals(
            "S01E02",
            parsed.episodeTag,
        )
    }

    @Test
    fun parse_yearTitledMovieAndImdbId_preserveTitle() {
        val odyssey = SubSourceQueryParser.parse("2001.A.Space.Odyssey.1968.2160p.BluRay.mkv")
        assertEquals(
            "2001 A Space Odyssey",
            odyssey.query,
        )
        assertEquals(
            1968,
            odyssey.year,
        )

        val movie1917 = SubSourceQueryParser.parse("1917.2019.2160p.UHD.BluRay.mkv")
        assertEquals(
            "1917",
            movie1917.query,
        )
        assertEquals(
            2019,
            movie1917.year,
        )

        val imdb = SubSourceQueryParser.parse("tt1375666")
        assertEquals(
            "tt1375666",
            imdb.imdbId,
        )
        assertEquals(
            "tt1375666",
            imdb.query,
        )
    }

    @Test
    fun decodeHtmlEntities_decodesNumericHexAndNamedEntities() {
        assertEquals(
            "Vui lòng không xóa & \"rate\"",
            SubSourceClient.decodeHtmlEntities(
                "Vui l&#242;ng kh&#xF4;ng x&#243;a &amp; &quot;rate&quot;",
            ),
        )
    }

    @Test
    fun sortMoviesAndSubtitles_rankSeasonAndEpisodeMatchesFirst() {
        val parsed = SubSourceQueryParser.parse(
            "Stranger.Things.S01E02.1080p.WEBRip.mkv",
        )
        val movies = listOf(
            SubSourceMedia(
                movieId = 2,
                title = "Stranger Things",
                alternateTitle = null,
                type = "tvseries",
                releaseYear = 2016,
                imdbId = "tt4574334",
                season = 2,
                subtitleCount = 200,
            ),
            SubSourceMedia(
                movieId = 1,
                title = "Stranger Things",
                alternateTitle = null,
                type = "tvseries",
                releaseYear = 2016,
                imdbId = "tt4574334",
                season = 1,
                subtitleCount = 150,
            ),
        )
        assertEquals(
            1,
            SubSourceQueryParser.sortMovies(
                movies = movies,
                parsed = parsed,
            ).first().movieId,
        )

        val subs = listOf(
            SubSourceSubtitle(
                subtitleId = 10L,
                movieId = 1,
                language = "vietnamese",
                releaseInfo = listOf("Stranger.Things.S01E01.1080p.WEBRip"),
                commentary = null,
                files = 1,
                sizeBytes = 1000L,
                hearingImpaired = false,
                foreignParts = false,
                framerate = null,
                productionType = null,
                releaseType = null,
                downloads = 500,
                ratingGood = 1,
                ratingBad = 0,
                uploaderName = null,
                createdAt = null,
            ),
            SubSourceSubtitle(
                subtitleId = 20L,
                movieId = 1,
                language = "vietnamese",
                releaseInfo = listOf("Stranger.Things.S01E02.1080p.WEBRip"),
                commentary = null,
                files = 1,
                sizeBytes = 1000L,
                hearingImpaired = false,
                foreignParts = false,
                framerate = null,
                productionType = null,
                releaseType = null,
                downloads = 10,
                ratingGood = 0,
                ratingBad = 0,
                uploaderName = null,
                createdAt = null,
            ),
        )
        val sortedSubs = SubSourceQueryParser.sortSubtitles(
            subtitles = subs,
            parsed = parsed,
        )
        assertEquals(
            20L,
            sortedSubs.first().subtitleId,
        )
        assertTrue(
            SubSourceQueryParser.isStrongMatch(
                subtitle = sortedSubs.first(),
                parsed = parsed,
            ),
        )
        assertFalse(
            SubSourceQueryParser.isStrongMatch(
                subtitle = sortedSubs.last(),
                parsed = parsed,
            ),
        )
    }

    @Test
    fun extractSubtitleFiles_handlesSeasonPackFiltersMacOsxAndSanitizesTraversal() {
        val client = SubSourceClient()
        val zipBytes = createZip(
            "__MACOSX/._hidden.srt" to "ignore",
            "notes/readme.txt" to "ignore",
            "nested/../../Stranger.Things.S01E02.srt" to "1\n00:00:01,000 --> 00:00:02,000\nHi\n",
            "Stranger.Things.S01E01.ass" to "[Script Info]\n",
        )
        val files = client.extractSubtitleFiles(
            archiveBytes = zipBytes,
            fallbackFileName = "fallback.srt",
        )
        assertEquals(
            2,
            files.size,
        )
        assertEquals(
            "Stranger.Things.S01E01.ass",
            files[0].fileName,
        )
        assertEquals(
            "Stranger.Things.S01E02.srt",
            files[1].fileName,
        )
    }

    @Test
    fun extractSubtitleFiles_rejectsRarArchive() {
        val client = SubSourceClient()
        val rarHeader = byteArrayOf(
            0x52,
            0x61,
            0x72,
            0x21,
            0x1A,
            0x07,
            0x00,
        )
        val result = runCatching {
            client.extractSubtitleFiles(
                archiveBytes = rarHeader,
                fallbackFileName = "movie.srt",
            )
        }
        val error = (result.exceptionOrNull() as? SubSourceException)?.error
        assertEquals(
            SubSourceError.RarUnsupported,
            error,
        )
    }

    @Test
    fun httpClient_searchListDownloadAndErrors_matchSubSourceV1Contract() = runBlocking {
        val zipPayload = createZip(
            "Inception.2010.1080p.BluRay.srt" to "1\n00:01:00,000 --> 00:01:02,000\nHello\n",
        )
        var lastApiKey: String? = null
        var lastSearchQuery: String? = null
        val server = HttpServer.create(
            InetSocketAddress(
                "127.0.0.1",
                0,
            ),
            0,
        )
        server.createContext("/api/v1/movies/search") { exchange ->
            lastApiKey = exchange.requestHeaders.getFirst("X-API-Key")
            lastSearchQuery = exchange.requestURI.rawQuery
            val (code, body) = when (lastApiKey) {
                "bad-key" -> 401 to """{"success":false,"error":"Unauthorized"}"""
                "rate-limit" -> 429 to """{"success":false,"error":"Too many requests"}"""
                else -> 200 to """{"success":true,"data":[{"movieId":46839,"title":"Inception",""" +
                    """"alternateTitle":"","type":"movie","releaseYear":2010,""" +
                    """"imdbId":"tt1375666","season":null,"subtitleCount":456}]}"""
            }
            val bytes = body.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add(
                "Content-Type",
                "application/json",
            )
            exchange.sendResponseHeaders(
                code,
                bytes.size.toLong(),
            )
            exchange.responseBody.use { it.write(bytes) }
        }
        server.createContext("/api/v1/subtitles") { exchange ->
            val path = exchange.requestURI.path
            if (path.endsWith("/download")) {
                exchange.responseHeaders.add(
                    "Content-Type",
                    "application/zip",
                )
                exchange.sendResponseHeaders(
                    200,
                    zipPayload.size.toLong(),
                )
                exchange.responseBody.use { it.write(zipPayload) }
            } else {
                val body = """{"success":true,"data":[{"subtitleId":10195707,"movieId":46839,""" +
                    """"language":"vietnamese",""" +
                    """"releaseInfo":["Inception.2010.1080p.BluRay.x264-playHD"],""" +
                    """"commentary":"Vui l&#242;ng test","files":1,"size":143535,""" +
                    """"hearingImpaired":false,"foreignParts":false,"framerate":"23.976",""" +
                    """"productionType":"retail","releaseType":"bluray","downloads":124,""" +
                    """"rating":{"good":2,"bad":0,"total":2},""" +
                    """"preview":"1\n00:01:25,041 --> 00:01:26,708\n""" +
                    """N&#224;y, l&#7841;i &#273;&#226;y.\n\n""" +
                    """2\n00:01:26,793 --> 00:01:29,044\n""" +
                    """<i>C&#243; ng&#432;&#7901;i</i>\n\n3\n",""" +
                    """"contributors":[{"id":1,"displayname":"uploader"}],""" +
                    """"createdAt":"2026-01-01"}]}"""
                val bytes = body.toByteArray(Charsets.UTF_8)
                exchange.responseHeaders.add(
                    "Content-Type",
                    "application/json",
                )
                exchange.sendResponseHeaders(
                    200,
                    bytes.size.toLong(),
                )
                exchange.responseBody.use { it.write(bytes) }
            }
        }
        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}/api/v1"
            val client = SubSourceClient(baseUrl = baseUrl)

            val movies = client.searchMovies(
                query = "Inception",
                apiKey = "sk_fake_test_key",
            ).getOrThrow()
            assertEquals(
                "sk_fake_test_key",
                lastApiKey,
            )
            assertEquals(
                "q=Inception&searchType=text",
                lastSearchQuery,
            )
            assertEquals(
                46839,
                movies.single().movieId,
            )

            client.searchMovies(
                query = "tt1375666",
                apiKey = "sk_fake_test_key",
            ).getOrThrow()
            assertEquals(
                "imdb=tt1375666&searchType=imdb",
                lastSearchQuery,
            )

            val unauthorized = client.searchMovies(
                query = "Inception",
                apiKey = "bad-key",
            ).exceptionOrNull() as SubSourceException
            assertEquals(
                SubSourceError.InvalidApiKey,
                unauthorized.error,
            )

            val limited = client.searchMovies(
                query = "Inception",
                apiKey = "rate-limit",
            ).exceptionOrNull() as SubSourceException
            assertEquals(
                SubSourceError.RateLimited,
                limited.error,
            )

            val subs = client.listSubtitles(
                movieId = 46839,
                language = "vietnamese",
                sort = SubSourceSort.POPULAR,
                apiKey = "sk_fake_test_key",
            ).getOrThrow()
            val sub = subs.single()
            assertEquals(
                "Vui lòng test",
                sub.commentary,
            )
            assertEquals(
                "uploader",
                sub.uploaderName,
            )
            assertEquals(
                listOf(
                    SubSourcePreviewLine(
                        timestamp = "00:01:25.0",
                        text = "Này, lại đây.",
                    ),
                    SubSourcePreviewLine(
                        timestamp = "00:01:26.7",
                        text = "Có người",
                    ),
                ),
                sub.previewLines,
            )

            val extracted = client.downloadSubtitleFiles(
                subtitle = sub,
                apiKey = "sk_fake_test_key",
            ).getOrThrow()
            assertEquals(
                "Inception.2010.1080p.BluRay.srt",
                extracted.single().fileName,
            )

            val tempDir = Files.createTempDirectory("subsource-test").toFile()
            try {
                val saved = client.persistSubtitleFile(
                    filesDir = tempDir,
                    subtitleId = sub.subtitleId,
                    extracted = extracted.single(),
                )
                assertTrue(saved.exists())
                assertTrue(saved.readText().contains("Hello"))
            } finally {
                tempDir.deleteRecursively()
            }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun resolveDefaultLanguageAndMaskKey_behaveSafely() {
        assertEquals(
            "vietnamese",
            SubSourceLanguages.resolveDefault(
                subSourceLanguage = "",
                preferredSubtitleLanguage = "vi",
            ),
        )
        assertEquals(
            "english",
            SubSourceLanguages.resolveDefault(
                subSourceLanguage = "english",
                preferredSubtitleLanguage = "vi",
            ),
        )
        assertEquals(
            "sk_...9999",
            maskSubSourceApiKey("sk_fake12345678909999"),
        )
        assertEquals(
            "****",
            maskSubSourceApiKey("short"),
        )
        assertEquals(
            "",
            maskSubSourceApiKey(""),
        )
    }

    @Test
    fun previewParser_handlesSrtAssAndTruncatedHeaders() {
        val srt = "\uFEFF1\r\n00:02:09,752 --> 00:02:12,296\r\n" +
            "{\\an8}<i>First line\r\nsecond line</i>\r\n\r\n2\r\n"
        val srtLines = SubSourcePreviewParser.parse(rawPreview = srt)
        assertEquals(
            listOf(
                SubSourcePreviewLine(
                    timestamp = "00:02:09.7",
                    text = "First line second line",
                ),
            ),
            srtLines,
        )

        val ass = "[Script Info]\nTitle: Demo\n\n[Events]\n" +
            "Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n" +
            "Dialogue: 0,0:00:08.63,0:00:15.36,Default,,0,0,0,,<FONT COLOR=\"#FFF\">" +
            "Line one\\NLine two\n"
        val assLines = SubSourcePreviewParser.parse(rawPreview = ass)
        assertEquals(
            listOf(
                SubSourcePreviewLine(
                    timestamp = "00:00:08.6",
                    text = "Line one Line two",
                ),
            ),
            assLines,
        )

        val headerOnly = "[Script Info]\nScriptType: v4.00+\n[V4+ Styles]\nStyle: Default"
        assertTrue(SubSourcePreviewParser.parse(rawPreview = headerOnly).isEmpty())

        val utf16DecodedAsUtf8 = "\uFFFD\uFFFD1\u0000\r\u0000\n\u0000" +
            "0\u00000\u0000:\u00000\u00000\u0000:\u00005\u00004\u0000,\u0000" +
            "1\u00003\u00007\u0000 \u0000-\u0000-\u0000>\u0000 \u0000" +
            "0\u00000\u0000:\u00000\u00000\u0000:\u00005\u00008\u0000,\u0000" +
            "2\u00009\u00007\u0000\r\u0000\n\u0000" +
            "\u0010\u0001\uFFFD\u0000y\u0000 \u0000l\u0000\uFFFD\u0000"
        val recovered = SubSourcePreviewParser.parse(rawPreview = utf16DecodedAsUtf8)
        assertEquals(
            listOf(
                SubSourcePreviewLine(
                    timestamp = "00:00:54.1",
                    text = "Đ\uFFFDy l\uFFFD",
                ),
            ),
            recovered,
        )
    }

    private fun createZip(vararg entries: Pair<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            entries.forEach { (name, content) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }
}
