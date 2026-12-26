package dev.dylanakp.abysstvlauncher.data

import dev.dylanakp.abysstvlauncher.model.MediaCategory
import dev.dylanakp.abysstvlauncher.model.MediaItem
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TmdbRepositoryMatchingTest {

    private fun series(
        id: String,
        title: String,
        year: String = "",
        rating: String = "8.0",
        jellyfinId: String = id,
        tmdbId: Int? = null
    ) = MediaItem(
        id = id,
        title = title,
        category = MediaCategory.SERIES,
        year = year,
        rating = rating,
        jellyfinId = jellyfinId,
        tmdbId = tmdbId
    )

    @Test
    fun findMatchingLibraryItem_prioritizesExactIdOverEarlierSameTitleSeries() {
        val drWho1963 = series("jf_1963", "Doctor Who", year = "1963", tmdbId = 121)
        val drWho2005 = series("jf_2005", "Doctor Who", year = "2005", tmdbId = 57243)
        val drWho2023 = series("jf_2023", "Doctor Who", year = "2023", tmdbId = 239770)
        val library = listOf(drWho1963, drWho2005, drWho2023)

        assertEquals(drWho2005, TmdbRepository.findMatchingLibraryItem(drWho2005, library))
        assertEquals(drWho2023, TmdbRepository.findMatchingLibraryItem(drWho2023, library))
        assertEquals(drWho1963, TmdbRepository.findMatchingLibraryItem(drWho1963, library))
    }

    @Test
    fun findMatchingLibraryItem_prioritizesExactIdOverEarlierPrefixTitle() {
        val naruto = series("jf_naruto", "Naruto", year = "2002", tmdbId = 46260)
        val shippuden = series("jf_shippuden", "Naruto Shippuden", year = "2007", tmdbId = 31910)
        val library = listOf(naruto, shippuden)

        assertEquals(shippuden, TmdbRepository.findMatchingLibraryItem(shippuden, library))
    }

    @Test
    fun findMatchingLibraryItem_doesNotFuzzyRemapAuthoritativeJellyfinItem() {
        val drWho2005 = series("jf_2005", "Doctor Who", year = "2005", tmdbId = 57243)
        val searchHit1963 = series("jf_1963", "Doctor Who", year = "1963", jellyfinId = "jf_1963", tmdbId = 121)

        assertNull(TmdbRepository.findMatchingLibraryItem(searchHit1963, listOf(drWho2005)))
    }

    @Test
    fun findMatchingLibraryItem_matchesExternalItemByTmdbIdAndRejectsConflictingTmdbId() {
        val drWho1963 = series("jf_1963", "Doctor Who", year = "1963", rating = "8.4", tmdbId = 121)
        val drWho2005 = series("jf_2005", "Doctor Who", year = "2005", rating = "8.6", tmdbId = 57243)
        val library = listOf(drWho1963, drWho2005)

        val seer2005 = series(
            id = "seer_tv_57243",
            title = "Doctor Who",
            year = "2005",
            rating = "6.5",
            jellyfinId = "",
            tmdbId = 57243
        )
        assertEquals(drWho2005, TmdbRepository.findMatchingLibraryItem(seer2005, library))

        val seer2023 = series(
            id = "seer_tv_239770",
            title = "Doctor Who",
            year = "2023",
            rating = "8.5",
            jellyfinId = "",
            tmdbId = 239770
        )
        assertNull(TmdbRepository.findMatchingLibraryItem(seer2023, library))
    }

    @Test
    fun enrichWithJellyfinStreams_matchesCorrectDoctorWhoByTmdbIdOrYear() {
        val repo = TmdbRepository(OkHttpClient(), Json { ignoreUnknownKeys = true })
        val drWho1963 = series("jf_1963", "Doctor Who", year = "1963", rating = "7.9", tmdbId = null)
        val drWho2005 = series("jf_2005", "Doctor Who", year = "2005", rating = "8.6", tmdbId = null)
        val seer2005 = series("seer_tv_57243", "Doctor Who", year = "2005", rating = "8.4", jellyfinId = "", tmdbId = 57243)
        val seer2023 = series("seer_tv_239770", "Doctor Who", year = "2023", rating = "8.1", jellyfinId = "", tmdbId = 239770)

        val enriched = repo.enrichWithJellyfinStreams(
            items = listOf(seer2005, seer2023),
            jellyfinMovies = emptyList(),
            jellyfinSeries = listOf(drWho1963, drWho2005)
        )

        assertEquals(2, enriched.size)
        assertEquals("jf_2005", enriched[0].id)
        assertEquals("jf_2005", enriched[0].jellyfinId)
        assertEquals("seer_tv_239770", enriched[1].id)
        assertEquals("", enriched[1].jellyfinId)
    }
}
