package dev.dylanakp.abysstvlauncher.remote

import kotlinx.serialization.Serializable

@Serializable
data class PairRequest(
    val pin: String? = null,
    val token: String? = null,
    val deviceName: String? = null
)

@Serializable
data class PairResponse(
    val token: String,
    val deviceName: String
)

sealed interface PairResult {
    data class Success(val response: PairResponse) : PairResult
    data class Failure(val reason: Reason, val retryAfterMs: Long = 0L) : PairResult

    enum class Reason { INVALID_PIN, RATE_LIMITED, PIN_EXPIRED }
}

@Serializable
data class KeyCommand(
    val key: String,
    val longPress: Boolean = false
)

@Serializable
data class VolumeCommand(
    val action: String,
    val level: Int? = null
)

@Serializable
data class LaunchCommand(
    val packageName: String
)

@Serializable
data class TextCommand(
    val text: String
)

@Serializable
data class SeekCommand(
    val positionMs: Long? = null,
    val deltaMs: Long? = null
)

@Serializable
data class SkipCommand(
    val type: String? = null,
    val startMs: Long? = null
)

@Serializable
data class PowerCommand(
    val action: String = "TOGGLE"
)

@Serializable
data class RemoteSkipSegment(
    val type: String,
    val startMs: Long,
    val endMs: Long? = null
)

@Serializable
data class RemoteTrackOption(
    val index: Int,
    val label: String,
    val subLabel: String = "",
    val isSelected: Boolean = false,
    val isOff: Boolean = false
)

@Serializable
data class SelectTrackCommand(
    val index: Int
)

@Serializable
data class NowPlayingState(
    val isPlaying: Boolean,
    val title: String,
    val subtitle: String = "",
    val sourceApp: String = "",
    val artworkUrl: String? = null,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val isInternalPlayer: Boolean = false,
    val videoResolutionBadge: String = "",
    val activeSkipSegment: RemoteSkipSegment? = null,
    val skipSegments: List<RemoteSkipSegment> = emptyList(),
    val audioTracks: List<RemoteTrackOption> = emptyList(),
    val subtitleTracks: List<RemoteTrackOption> = emptyList()
)

@Serializable
data class RemoteAppInfo(
    val packageName: String,
    val label: String
)

@Serializable
data class TvRemoteState(
    val nowPlaying: NowPlayingState? = null,
    val volume: Int = 0,
    val maxVolume: Int = 100,
    val isMuted: Boolean = false,
    val isScreenOn: Boolean = true,
    val isDreaming: Boolean = false,
    val language: String = "auto",
    val canRingRemote: Boolean = false,
    val accessibilityEnabled: Boolean = false,
    val notificationAccessEnabled: Boolean = false,
    val connectedClients: Int = 0,
    val apps: List<RemoteAppInfo> = emptyList()
)

@Serializable
data class RemoteMediaItem(
    val id: String,
    val jellyfinId: String = "",
    val title: String,
    val subtitle: String = "",
    val category: String = "",
    val posterUrl: String = "",
    val progressPct: Int = 0,
    val year: String = ""
)

@Serializable
data class RemoteMediaHomeResponse(
    val continueWatching: List<RemoteMediaItem> = emptyList(),
    val watchlist: List<RemoteMediaItem> = emptyList(),
    val recentMovies: List<RemoteMediaItem> = emptyList(),
    val recentSeries: List<RemoteMediaItem> = emptyList()
)

@Serializable
data class RemoteMediaVersion(
    val id: String,
    val name: String,
    val meta: String = "",
    val size: String = ""
)

@Serializable
data class RemoteEpisodeItem(
    val id: String,
    val seasonNumber: Int,
    val episodeNumber: Int,
    val title: String,
    val overview: String = "",
    val duration: String = "",
    val posterUrl: String = "",
    val progressPct: Int = 0,
    val savedPositionMs: Long = 0L,
    val isWatched: Boolean = false
)

@Serializable
data class RemoteSeasonGroup(
    val seasonNumber: Int,
    val name: String,
    val episodes: List<RemoteEpisodeItem> = emptyList()
)

@Serializable
data class RemoteMediaDetailsResponse(
    val id: String,
    val title: String,
    val category: String,
    val year: String = "",
    val rating: String = "",
    val duration: String = "",
    val synopsis: String = "",
    val posterUrl: String = "",
    val backdropUrl: String = "",
    val savedPositionMs: Long = 0L,
    val progressPct: Int = 0,
    val versions: List<RemoteMediaVersion> = emptyList(),
    val selectedVersionId: String? = null,
    val seasons: List<RemoteSeasonGroup> = emptyList(),
    val resumeEpisodeId: String? = null,
    val resumeSeasonNumber: Int? = null,
    val resumePositionMs: Long = 0L
)

@Serializable
data class PlayMediaCommand(
    val id: String,
    val episodeId: String? = null,
    val versionId: String? = null,
    val startPositionMs: Long? = null,
    val openDetails: Boolean = false
)

sealed interface RemotePlaybackRequest {
    data class OpenDetails(val item: dev.dylanakp.abysstvlauncher.model.MediaItem) : RemotePlaybackRequest
    data class PlayMovie(
        val item: dev.dylanakp.abysstvlauncher.model.MediaItem,
        val versionId: String? = null,
        val startPositionMs: Long? = null
    ) : RemotePlaybackRequest
    data class PlayEpisode(
        val seriesItem: dev.dylanakp.abysstvlauncher.model.MediaItem,
        val episode: dev.dylanakp.abysstvlauncher.model.SeriesEpisode,
        val nextEpisode: dev.dylanakp.abysstvlauncher.model.SeriesEpisode?,
        val startPositionMs: Long,
        val versionId: String? = null
    ) : RemotePlaybackRequest
}
