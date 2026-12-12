package dev.dylanakp.abysstvlauncher.data

import android.util.Log
import dev.dylanakp.abysstvlauncher.model.JellyfinConfig
import dev.dylanakp.abysstvlauncher.model.SkipSegment
import dev.dylanakp.abysstvlauncher.model.SkipSegmentType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

@Serializable
internal data class JfMediaSegmentsResponse(
    @SerialName("Items") val items: List<JfMediaSegmentDto> = emptyList()
)

@Serializable
internal data class JfMediaSegmentDto(
    @SerialName("Type") val type: String = "",
    @SerialName("StartTicks") val startTicks: Long = 0L,
    @SerialName("EndTicks") val endTicks: Long = 0L
)

@Serializable
internal data class JfSegmentItemMetaDto(
    @SerialName("RunTimeTicks") val runTimeTicks: Long? = null,
    @SerialName("ProviderIds") val providerIds: Map<String, String>? = null,
    @SerialName("Chapters") val chapters: List<JfChapterDto> = emptyList()
)

@Serializable
internal data class JfChapterDto(
    @SerialName("Name") val name: String? = null,
    @SerialName("StartPositionTicks") val startPositionTicks: Long = 0L
)

@Serializable
internal data class TheIntroDbResponse(
    val kind: String = "",
    val intro: List<TheIntroDbInterval> = emptyList(),
    val recap: List<TheIntroDbInterval> = emptyList(),
    val credits: List<TheIntroDbInterval> = emptyList(),
    val preview: List<TheIntroDbInterval> = emptyList()
)

@Serializable
internal data class TheIntroDbInterval(
    @SerialName("start_ms") val startMs: Long? = null,
    @SerialName("end_ms") val endMs: Long? = null
)

class SkipSegmentRepository(
    private val client: OkHttpClient,
    private val json: Json
) {
    suspend fun fetchSegments(
        config: JellyfinConfig,
        itemId: String,
        tmdbId: Int? = null,
        seriesId: String = "",
        seasonNumber: Int = 0,
        episodeNumber: Int = 0
    ): List<SkipSegment> = withContext(Dispatchers.IO) {
        val cleanItemId = itemId.trim()
        Log.i(
            "SkipSegmentRepo",
            "fetchSegments itemId=$cleanItemId tmdbId=$tmdbId seriesId=$seriesId S${seasonNumber}E$episodeNumber"
        )
        if (config.isConfigured && cleanItemId.isNotBlank()) {
            val native = fetchJellyfinMediaSegments(config, cleanItemId)
            if (native.isNotEmpty()) {
                Log.i("SkipSegmentRepo", "Using ${native.size} Jellyfin MediaSegments for $cleanItemId")
                return@withContext native
            }
        }

        val itemMeta = if (config.isConfigured && cleanItemId.isNotBlank()) {
            fetchJellyfinItemMeta(config, cleanItemId)
        } else null

        var resolvedTmdbId = tmdbId ?: itemMeta?.providerIds?.get("Tmdb")?.toIntOrNull()
        var resolvedImdbId = itemMeta?.providerIds?.get("Imdb")?.takeIf { it.isNotBlank() }
        var resolvedTvdbId = itemMeta?.providerIds?.get("Tvdb")?.toIntOrNull()

        if (resolvedTmdbId == null && resolvedImdbId == null && resolvedTvdbId == null &&
            config.isConfigured && seriesId.isNotBlank() && seriesId != cleanItemId
        ) {
            val seriesMeta = fetchJellyfinItemMeta(config, seriesId)
            resolvedTmdbId = seriesMeta?.providerIds?.get("Tmdb")?.toIntOrNull()
            resolvedImdbId = seriesMeta?.providerIds?.get("Imdb")?.takeIf { it.isNotBlank() }
            resolvedTvdbId = seriesMeta?.providerIds?.get("Tvdb")?.toIntOrNull()
        }

        val introDbSegments = fetchFromTheIntroDb(
            tmdbId = resolvedTmdbId,
            imdbId = resolvedImdbId,
            tvdbId = resolvedTvdbId,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber
        )
        if (introDbSegments.isNotEmpty()) return@withContext introDbSegments

        if (itemMeta != null && itemMeta.chapters.isNotEmpty()) {
            return@withContext parseChapterSegments(itemMeta.chapters, itemMeta.runTimeTicks)
        }

        emptyList()
    }

    private fun fetchJellyfinMediaSegments(config: JellyfinConfig, itemId: String): List<SkipSegment> {
        val server = config.serverUrl.trimEnd('/')
        if (server.isBlank()) return emptyList()
        val resp = getJson<JfMediaSegmentsResponse>("$server/MediaSegments/$itemId", config.accessToken)
            ?: return emptyList()
        return resp.items.mapNotNull { dto ->
            val type = when (dto.type.lowercase()) {
                "intro" -> SkipSegmentType.INTRO
                "recap" -> SkipSegmentType.RECAP
                "outro", "credits" -> SkipSegmentType.CREDITS
                "preview" -> SkipSegmentType.PREVIEW
                else -> return@mapNotNull null
            }
            val startMs = (dto.startTicks / 10_000L).coerceAtLeast(0L)
            val endMs = (dto.endTicks / 10_000L).takeIf { it > startMs } ?: return@mapNotNull null
            SkipSegment(type = type, startMs = startMs, endMs = endMs)
        }.sortedBy { it.startMs }
    }

    private fun fetchJellyfinItemMeta(config: JellyfinConfig, itemId: String): JfSegmentItemMetaDto? {
        val server = config.serverUrl.trimEnd('/')
        if (server.isBlank() || config.userId.isBlank()) return null
        val url = "$server/Users/${config.userId}/Items/$itemId?fields=Chapters,ProviderIds"
        return getJson(url, config.accessToken)
    }

    private fun fetchFromTheIntroDb(
        tmdbId: Int?,
        imdbId: String?,
        tvdbId: Int?,
        seasonNumber: Int,
        episodeNumber: Int
    ): List<SkipSegment> {
        if (tmdbId == null && imdbId == null && tvdbId == null) return emptyList()
        val urlBuilder = "https://api.theintrodb.org/v4/media".toHttpUrlOrNull()?.newBuilder()
            ?: return emptyList()

        when {
            tmdbId != null -> urlBuilder.addQueryParameter("tmdb_id", tmdbId.toString())
            imdbId != null -> urlBuilder.addQueryParameter("imdb_id", imdbId)
            tvdbId != null -> urlBuilder.addQueryParameter("tvdb_id", tvdbId.toString())
        }
        if (seasonNumber > 0 && episodeNumber > 0) {
            urlBuilder.addQueryParameter("season", seasonNumber.toString())
            urlBuilder.addQueryParameter("episode", episodeNumber.toString())
        }

        val resp = getJson<TheIntroDbResponse>(urlBuilder.build().toString()) ?: return emptyList()
        val parsed = parseTheIntroDbResponse(resp)
        Log.i("SkipSegmentRepo", "TheIntroDB returned ${parsed.size} segments for tmdb=$tmdbId imdb=$imdbId tvdb=$tvdbId")
        return parsed
    }

    @OptIn(ExperimentalSerializationApi::class)
    private inline fun <reified T> getJson(url: String, jellyfinToken: String = ""): T? {
        return try {
            val req = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .apply {
                    if (jellyfinToken.isNotBlank()) {
                        val auth = "MediaBrowser Client=\"AbyssLauncher\", Device=\"Android TV\", DeviceId=\"abyss-skip\", Version=\"2.0.0\", Token=\"$jellyfinToken\""
                        header("X-Emby-Token", jellyfinToken)
                        header("Authorization", auth)
                        header("X-Emby-Authorization", auth)
                    }
                }
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Log.i("SkipSegmentRepo", "HTTP ${resp.code} for ${url.substringBefore("?")}")
                    return null
                }
                val body = resp.body ?: return null
                json.decodeFromStream<T>(body.byteStream())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.d("SkipSegmentRepo", "GET failed for ${url.substringBefore("?")}: ${e.message}")
            null
        } catch (e: SerializationException) {
            Log.w("SkipSegmentRepo", "JSON parse failed for ${url.substringBefore("?")}: ${e.message}")
            null
        } catch (e: IllegalArgumentException) {
            Log.w("SkipSegmentRepo", "Invalid URL: ${url.substringBefore("?")}", e)
            null
        }
    }

    companion object {
        private val INTRO_REGEX = Regex("""\b(intro|opening|theme\s*song|op)\b""", RegexOption.IGNORE_CASE)
        private val RECAP_REGEX = Regex("""\b(recap|previously)\b""", RegexOption.IGNORE_CASE)
        private val CREDITS_REGEX = Regex("""\b(credits|outro|ending|end\s*credits|ed)\b""", RegexOption.IGNORE_CASE)
        private val PREVIEW_REGEX = Regex("""\b(preview|next\s*episode|teaser)\b""", RegexOption.IGNORE_CASE)

        internal fun parseTheIntroDbResponse(resp: TheIntroDbResponse): List<SkipSegment> {
            if (resp.kind.isNotBlank() && resp.kind != "media") return emptyList()
            val out = mutableListOf<SkipSegment>()
            fun addAll(type: SkipSegmentType, intervals: List<TheIntroDbInterval>) {
                for (interval in intervals) {
                    val start = (interval.startMs ?: 0L).coerceAtLeast(0L)
                    val end = interval.endMs
                    if (end != null && end <= start) continue
                    out.add(SkipSegment(type = type, startMs = start, endMs = end))
                }
            }
            addAll(SkipSegmentType.INTRO, resp.intro)
            addAll(SkipSegmentType.RECAP, resp.recap)
            addAll(SkipSegmentType.CREDITS, resp.credits)
            addAll(SkipSegmentType.PREVIEW, resp.preview)
            return out.sortedBy { it.startMs }
        }

        internal fun parseChapterSegments(
            chapters: List<JfChapterDto>,
            runTimeTicks: Long?
        ): List<SkipSegment> {
            if (chapters.isEmpty()) return emptyList()
            val sorted = chapters.sortedBy { it.startPositionTicks }
            val totalMs = runTimeTicks?.div(10_000L)?.takeIf { it > 0L }
            val out = mutableListOf<SkipSegment>()

            for (i in sorted.indices) {
                val name = sorted[i].name?.trim().orEmpty()
                if (name.isBlank()) continue
                val type = when {
                    INTRO_REGEX.containsMatchIn(name) -> SkipSegmentType.INTRO
                    RECAP_REGEX.containsMatchIn(name) -> SkipSegmentType.RECAP
                    CREDITS_REGEX.containsMatchIn(name) -> SkipSegmentType.CREDITS
                    PREVIEW_REGEX.containsMatchIn(name) -> SkipSegmentType.PREVIEW
                    else -> continue
                }
                val startMs = (sorted[i].startPositionTicks / 10_000L).coerceAtLeast(0L)
                val endMs = sorted.getOrNull(i + 1)?.startPositionTicks?.div(10_000L) ?: totalMs
                if (endMs != null && endMs <= startMs) continue
                out.add(SkipSegment(type = type, startMs = startMs, endMs = endMs))
            }
            return out
        }
    }
}
