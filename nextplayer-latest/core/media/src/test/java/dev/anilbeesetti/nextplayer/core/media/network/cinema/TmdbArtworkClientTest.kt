package dev.anilbeesetti.nextplayer.core.media.network.cinema

import java.io.File
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TmdbArtworkClientTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `resolves movie with exact year scoring and persists to disk cache`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "results": [
                        {
                          "id": 999,
                          "title": "The Avengers",
                          "original_title": "The Avengers",
                          "release_date": "1998-08-14",
                          "overview": "Older remake",
                          "vote_average": 4.2,
                          "popularity": 50.0,
                          "poster_path": "/old.jpg",
                          "backdrop_path": "/old_bg.jpg"
                        },
                        {
                          "id": 24428,
                          "title": "The Avengers",
                          "original_title": "The Avengers",
                          "release_date": "2012-04-25",
                          "overview": "Earth's mightiest heroes.",
                          "vote_average": 7.7,
                          "popularity": 120.0,
                          "poster_path": "/avengers.jpg",
                          "backdrop_path": "/avengers_bg.jpg"
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
        )

        val cacheFile = File(
            tempFolder.root,
            "tmdb_cache.json",
        )
        val client = TmdbArtworkClient(
            cacheFile = cacheFile,
            baseUrl = server.url("/3").toString(),
            imageBaseUrl = "https://img.example/t/p",
        )
        val meta = CinemaMediaParser.parse(
            "The.Avengers.2012.UHD.BluRay.2160p.REMUX-FraMeSToR.mkv",
        )

        val result = client.resolve(
            metadata = meta,
            apiKey = "test_v3_key_12345",
        )
        assertTrue(result is TmdbLookupResult.Found)
        val artwork = (result as TmdbLookupResult.Found).artwork
        assertEquals(
            24428,
            artwork.tmdbId,
        )
        assertEquals(
            "https://img.example/t/p/w500/avengers.jpg",
            artwork.posterUrl,
        )
        assertEquals(
            "https://img.example/t/p/w1280/avengers_bg.jpg",
            artwork.backdropUrl,
        )
        assertEquals(
            2012,
            artwork.year,
        )
        assertEquals(
            "Earth's mightiest heroes.",
            artwork.overview,
        )

        val recorded = server.takeRequest()
        assertTrue(recorded.path!!.startsWith("/3/search/movie?"))
        assertTrue("api_key=test_v3_key_12345" in recorded.path!!)
        assertTrue("year=2012" in recorded.path!!)

        // Second client reads directly from disk cache with zero network requests.
        val reloaded = TmdbArtworkClient(
            cacheFile = cacheFile,
            baseUrl = server.url("/3").toString(),
            imageBaseUrl = "https://img.example/t/p",
        )
        val cachedMap = reloaded.loadDiskCache()
        assertNotNull(cachedMap[meta.posterKey])
        val secondResult = reloaded.resolve(
            metadata = meta,
            apiKey = "test_v3_key_12345",
        )
        assertEquals(
            artwork,
            (secondResult as TmdbLookupResult.Found).artwork,
        )
        assertEquals(
            1,
            server.requestCount,
        )
    }

    @Test
    fun `uses tv endpoint and bearer header for v4 read access token`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "results": [
                        {
                          "id": 66732,
                          "name": "Stranger Things",
                          "original_name": "Stranger Things",
                          "first_air_date": "2016-07-15",
                          "overview": "Upside down.",
                          "vote_average": 8.6,
                          "popularity": 200.0,
                          "poster_path": "/st.jpg",
                          "backdrop_path": "/st_bg.jpg"
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
        )

        val client = TmdbArtworkClient(
            cacheFile = null,
            baseUrl = server.url("/3").toString(),
            imageBaseUrl = "https://img.example/t/p",
        )
        val meta = CinemaMediaParser.parse(
            "Stranger.Things.S01E02.Chapter.Two.2160p.REMUX-FraMeSToR.mkv",
        )
        val v4Jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJ0ZXN0In0.signature_payload_token_1234567890"

        val result = client.resolve(
            metadata = meta,
            apiKey = v4Jwt,
        )
        assertTrue(result is TmdbLookupResult.Found)
        val recorded = server.takeRequest()
        assertTrue(recorded.path!!.startsWith("/3/search/tv?"))
        assertTrue("api_key=" !in recorded.path!!)
        assertEquals(
            "Bearer $v4Jwt",
            recorded.getHeader("Authorization"),
        )
    }

    @Test
    fun `returns unauthorized on 401 and skips network when key is blank`() = runTest {
        val client = TmdbArtworkClient(
            cacheFile = null,
            baseUrl = server.url("/3").toString(),
        )
        val meta = CinemaMediaParser.parse("Dune.2021.2160p.REMUX.mkv")

        val blankResult = client.resolve(
            metadata = meta,
            apiKey = "   ",
        )
        assertEquals(
            TmdbLookupResult.NotFound,
            blankResult,
        )
        assertEquals(
            0,
            server.requestCount,
        )

        server.enqueue(MockResponse().setResponseCode(401))
        val unauthResult = client.resolve(
            metadata = meta,
            apiKey = "bad_key",
        )
        assertEquals(
            TmdbLookupResult.Unauthorized,
            unauthResult,
        )
    }
}
