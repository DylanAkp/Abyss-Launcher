package dev.dylanakp.abysstvlauncher.data

import android.content.Context
import dev.dylanakp.abysstvlauncher.model.MediaCategory
import dev.dylanakp.abysstvlauncher.model.MediaItem
import dev.dylanakp.abysstvlauncher.model.SeerMediaStatus
import dev.dylanakp.abysstvlauncher.model.TrackPreference
import dev.dylanakp.abysstvlauncher.ui.components.settings.withSubtitleChoice
import dev.dylanakp.abysstvlauncher.ui.viewmodels.LauncherSearchDelegate
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class SeerAndSearchTest {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    private fun dummyContext(): Context {
        val ctor = android.content.ContextWrapper::class.java.getDeclaredConstructor(Context::class.java)
        return ctor.newInstance(null)
    }

    private fun createSeerRepo(): SeerRepository =
        SeerRepository(OkHttpClient(), json, dummyContext())

    @Test
    fun cleanUrl_prependsHttpWhenSchemeMissing() {
        val repo = createSeerRepo()
        assertEquals("http://192.168.1.50:5055", repo.cleanUrl(" 192.168.1.50:5055/ "))
        assertEquals("https://seer.example.com", repo.cleanUrl("https://seer.example.com///"))
        assertEquals("", repo.cleanUrl("   "))
    }

    @Test
    fun parseSeerResults_filtersOutPersonAndDeduplicates() {
        val repo = createSeerRepo()
        val raw = """
            {
              "results": [
                { "id": 10, "mediaType": "person", "name": "Christopher Nolan" },
                { "id": 27205, "mediaType": "movie", "title": "Inception", "releaseDate": "2010-07-16", "voteAverage": 8.4 },
                { "id": 27205, "mediaType": "movie", "title": "Inception", "releaseDate": "2010-07-16", "voteAverage": 8.4 },
                { "id": 1399, "mediaType": "tv", "name": "Game of Thrones", "firstAirDate": "2011-04-17", "voteAverage": 8.5 }
              ]
            }
        """.trimIndent()

        val parsed = repo.parseSeerResults(raw)
        assertEquals(2, parsed.size)
        assertEquals("seer_movie_27205", parsed[0].id)
        assertEquals("seer_tv_1399", parsed[1].id)
    }

    @Test
    fun dedupeSeerRequests_removesDuplicateIds() {
        val repo = createSeerRepo()
        val items = listOf(
            MediaItem(id = "seer_req_tv_1399", title = "GoT", category = MediaCategory.SEER_REQUEST, tmdbId = 1399),
            MediaItem(id = "seer_req_tv_1399", title = "GoT", category = MediaCategory.SEER_REQUEST, tmdbId = 1399),
            MediaItem(id = "seer_req_movie_27205", title = "Inception", category = MediaCategory.SEER_REQUEST, tmdbId = 27205)
        )
        val deduped = repo.dedupeSeerRequests(items)
        assertEquals(2, deduped.size)
        assertEquals(listOf("seer_req_tv_1399", "seer_req_movie_27205"), deduped.map { it.id })
    }

    @Test
    fun parseTvSeasons_excludesSpecialsSortsAndMapsStatus() {
        val repo = createSeerRepo()
        val raw = """
            {
              "id": 1399,
              "name": "Test Show",
              "seasons": [
                { "seasonNumber": 0, "name": "Specials", "episodeCount": 5 },
                { "seasonNumber": 3, "name": "Season 3", "episodeCount": 10 },
                { "seasonNumber": 1, "name": "Season 1", "episodeCount": 10 },
                { "seasonNumber": 2, "name": "Season 2", "episodeCount": 10 }
              ],
              "mediaInfo": {
                "status": 4,
                "seasons": [
                  { "seasonNumber": 1, "status": 5 },
                  { "seasonNumber": 2, "status": 3 }
                ]
              }
            }
        """.trimIndent()

        val seasons = repo.parseTvSeasons(raw)
        assertEquals(listOf(1, 2, 3), seasons.map { it.seasonNumber })
        assertEquals(SeerMediaStatus.AVAILABLE, seasons[0].status)
        assertFalse(seasons[0].isRequestable)
        assertEquals(SeerMediaStatus.PROCESSING, seasons[1].status)
        assertFalse(seasons[1].isRequestable)
        assertEquals(SeerMediaStatus.UNKNOWN, seasons[2].status)
        assertTrue(seasons[2].isRequestable)
    }

    @Test
    fun buildRequestPayloadJson_serializesAllOrSelectedSeasonsArray() {
        val repo = createSeerRepo()

        val allPayload = repo.buildRequestPayloadJson(tmdbId = 1399, isTv = true, seasons = null)
        assertTrue(allPayload.contains("\"mediaType\":\"tv\""))
        assertTrue(allPayload.contains("\"seasons\":\"all\""))

        val subsetPayload = repo.buildRequestPayloadJson(tmdbId = 1399, isTv = true, seasons = listOf(3, 1, 3))
        assertTrue(subsetPayload.contains("\"seasons\":[1,3]"))

        val moviePayload = repo.buildRequestPayloadJson(tmdbId = 27205, isTv = false, seasons = listOf(1))
        assertTrue(moviePayload.contains("\"mediaType\":\"movie\""))
        assertTrue(moviePayload.contains("\"seasons\":null"))
    }

    @Test
    fun mergeAndDedupeSearchResults_dedupesOwnedByTmdbIdAndKeepsUnownedSeer() {
        val jfMovie = MediaItem(
            id = "jf_inception",
            jellyfinId = "jf_inception",
            title = "Inception",
            year = "2010",
            category = MediaCategory.MOVIE,
            tmdbId = 27205,
            streamUrl = "http://jf/stream"
        )
        val libraryShow = MediaItem(
            id = "jf_dark",
            jellyfinId = "jf_dark",
            title = "Dark",
            year = "2017",
            category = MediaCategory.SERIES,
            tmdbId = 70523
        )
        val seerDupMovie = MediaItem(
            id = "seer_movie_27205",
            title = "Inception",
            year = "2010",
            category = MediaCategory.MOVIE,
            tmdbId = 27205
        )
        val seerOwnedInLib = MediaItem(
            id = "seer_tv_70523",
            title = "Dark",
            year = "2017",
            category = MediaCategory.SERIES,
            tmdbId = 70523
        )
        val seerUnowned = MediaItem(
            id = "seer_movie_99999",
            title = "Dune: Messiah",
            year = "2026",
            category = MediaCategory.MOVIE,
            tmdbId = 99999
        )

        val merged = LauncherSearchDelegate.mergeAndDedupeSearchResults(
            jfResults = listOf(jfMovie),
            seerResults = listOf(seerDupMovie, seerOwnedInLib, seerUnowned),
            libraryMovies = listOf(jfMovie),
            librarySeries = listOf(libraryShow)
        )

        assertEquals(listOf("jf_inception", "jf_dark", "seer_movie_99999"), merged.map { it.id })
    }

    @Test
    fun weatherIconType_mapsFreezingRainAndDrizzleToRain() {
        for (code in listOf(56, 57, 66, 67)) {
            assertEquals(WeatherIconType.RAIN, WeatherInfo(temperatureC = 1.0, weatherCode = code).weatherIconType)
        }
    }

    @Test
    fun trackPreference_subtitleOffClearsForcedFlag() {
        val forcedFr = TrackPreference(subtitleLanguage = "fr", subtitleOff = false, subtitleForced = true)
        val turnedOff = forcedFr.withSubtitleChoice("off")
        assertNull(turnedOff.subtitleLanguage)
        assertEquals(true, turnedOff.subtitleOff)
        assertNull(turnedOff.subtitleForced)
    }
}
