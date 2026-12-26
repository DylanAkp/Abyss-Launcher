package dev.dylanakp.abysstvlauncher.player

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem as ExoMediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import dev.dylanakp.abysstvlauncher.R
import dev.dylanakp.abysstvlauncher.data.LauncherPreferences
import dev.dylanakp.abysstvlauncher.model.SkipSegment
import dev.dylanakp.abysstvlauncher.model.TRACK_LANGUAGE_CODES
import dev.dylanakp.abysstvlauncher.model.TrackPreference
import dev.dylanakp.abysstvlauncher.ui.player.PlayerSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

private val LANG_ALIASES = mapOf(
    "eng" to "en", "fre" to "fr", "fra" to "fr", "ger" to "de", "deu" to "de",
    "spa" to "es", "ita" to "it", "por" to "pt", "jpn" to "ja", "kor" to "ko",
    "rus" to "ru", "zho" to "zh", "chi" to "zh", "nld" to "nl", "dut" to "nl",
    "ara" to "ar", "hin" to "hi"
)

data class TrackOption(
    val label: String,
    val subLabel: String,
    val group: Tracks.Group?,
    val trackIndex: Int,
    val isSelected: Boolean,
    val isOffOption: Boolean = false
)

data class PlayerPositionState(
    val currentPositionMs: Long = 0L,
    val bufferedPositionMs: Long = 0L
)

data class PlayerPlaybackState(
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val durationMs: Long = 0L,
    val audioTracks: List<TrackOption> = emptyList(),
    val subtitleTracks: List<TrackOption> = emptyList(),
    val videoResolutionBadge: String = "",
    val error: String? = null,
    val isEnded: Boolean = false
)

interface PlayerManager {
    val player: ExoPlayer
    val state: StateFlow<PlayerPlaybackState>
    val positionState: StateFlow<PlayerPositionState>
    val currentSession: StateFlow<PlayerSession?>

    fun setPositionPollingEnabled(enabled: Boolean)
    fun updateSkipSegments(streamUrl: String, segments: List<SkipSegment>)
    fun currentPositionMs(): Long
    fun currentDurationMs(): Long

    fun prepare(context: Context, session: PlayerSession)
    fun play()
    fun pause()
    fun togglePlayPause()
    fun seekTo(positionMs: Long)
    fun seekBy(deltaMs: Long)
    fun selectAudioTrack(group: Tracks.Group, trackIndex: Int)
    fun selectSubtitleTrack(group: Tracks.Group?, trackIndex: Int, isOff: Boolean)
    fun selectAudioTrackByListIndex(index: Int): Boolean
    fun selectSubtitleTrackByListIndex(index: Int): Boolean
    fun retry(context: Context, session: PlayerSession)
    fun release()
    fun attachPlayerView(playerView: PlayerView)
    fun detachPlayerView(playerView: PlayerView)
}

@OptIn(UnstableApi::class)
class PlayerManagerImpl(
    private val appContext: Context,
    private val preferences: LauncherPreferences
) : PlayerManager {

    private val httpDataSourceFactory: DefaultHttpDataSource.Factory by lazy {
        DefaultHttpDataSource.Factory()
            .setUserAgent("AbyssTVLauncher/1.0.0 (Android TV; Jellyfin)")
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(12_000)
            .setReadTimeoutMs(20_000)
    }

    private val sanitizingDataSourceFactory: ResolvingDataSource.Factory by lazy {
        ResolvingDataSource.Factory(httpDataSourceFactory) { spec ->
            val clean = spec.uri.toString()
                .replace(Regex("([?&])api_key=[^&]*&?"), "$1")
                .trimEnd('&', '?')
            spec.withUri(android.net.Uri.parse(clean))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var progressPollJob: Job? = null
    private var isPositionPollingEnabled = true
    private var mediaSession: android.media.session.MediaSession? = null

    private val _state = MutableStateFlow(PlayerPlaybackState())
    override val state: StateFlow<PlayerPlaybackState> = _state.asStateFlow()

    private val _positionState = MutableStateFlow(PlayerPositionState())
    override val positionState: StateFlow<PlayerPositionState> = _positionState.asStateFlow()

    private val _currentSession = MutableStateFlow<PlayerSession?>(null)
    override val currentSession: StateFlow<PlayerSession?> = _currentSession.asStateFlow()

    private var currentTrackPreference: TrackPreference? = null
    private var userSelectedAudio = false
    private var userSelectedSubtitle = false

    override fun setPositionPollingEnabled(enabled: Boolean) {
        isPositionPollingEnabled = enabled
        if (enabled && isPlayerCreated && player.isPlaying) {
            val pos = player.currentPosition.coerceAtLeast(0L)
            val buf = player.bufferedPosition.coerceAtLeast(0L)
            _positionState.value = PlayerPositionState(pos, buf)
            startProgressPolling()
        } else if (!enabled) {
            stopProgressPolling()
        }
    }

    override fun updateSkipSegments(streamUrl: String, segments: List<SkipSegment>) {
        _currentSession.update { current ->
            if (current != null && current.streamUrl == streamUrl && current.skipSegments != segments) {
                current.copy(skipSegments = segments)
            } else {
                current
            }
        }
    }

    override fun currentPositionMs(): Long {
        if (!isPlayerCreated) return _positionState.value.currentPositionMs
        return runCatching {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                player.currentPosition.coerceAtLeast(0L)
            } else {
                _positionState.value.currentPositionMs
            }
        }.getOrDefault(_positionState.value.currentPositionMs)
    }

    override fun currentDurationMs(): Long {
        if (!isPlayerCreated) return _state.value.durationMs
        return runCatching {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                player.duration.coerceAtLeast(0L).takeIf { it > 0L } ?: _state.value.durationMs
            } else {
                _state.value.durationMs
            }
        }.getOrDefault(_state.value.durationMs)
    }

    @Volatile
    private var isBluetoothOrHeadsetConnected: Boolean = false

    private fun queryBluetoothOrHeadsetConnected(): Boolean {
        val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        val devices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        return devices.any { device ->
            when (device.type) {
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_USB_HEADSET -> true
                else -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        device.type == AudioDeviceInfo.TYPE_BLE_BROADCAST
                    ) {
                        true
                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        (device.type == AudioDeviceInfo.TYPE_BLE_HEADSET || device.type == AudioDeviceInfo.TYPE_BLE_SPEAKER)
                    ) {
                        true
                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                        device.type == AudioDeviceInfo.TYPE_HEARING_AID
                    ) {
                        true
                    } else false
                }
            }
        }
    }

    private var isPlayerCreated = false
    private var audioDeviceCallback: AudioDeviceCallback? = null
    private var registeredAudioManager: AudioManager? = null

    init {
        isBluetoothOrHeadsetConnected = queryBluetoothOrHeadsetConnected()
        android.util.Log.w("AbyssAudio", "init btOrHeadset=$isBluetoothOrHeadsetConnected")
        registerAudioDeviceCallback()
    }

    private fun registerAudioDeviceCallback() {
        if (audioDeviceCallback != null) return
        val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                isBluetoothOrHeadsetConnected = queryBluetoothOrHeadsetConnected()
                if (isPlayerCreated) scope.launch(Dispatchers.Main) { updateAudioRouting() }
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                isBluetoothOrHeadsetConnected = queryBluetoothOrHeadsetConnected()
                if (isPlayerCreated) scope.launch(Dispatchers.Main) { updateAudioRouting() }
            }
        }
        audioManager.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))
        audioDeviceCallback = callback
        registeredAudioManager = audioManager
    }

    private fun stereoDownmixMatrix(inCh: Int): ChannelMixingMatrix {
        val c = 0.70710677f
        val coeffs = when (inCh) {
            1, 2 -> return ChannelMixingMatrix.create(inCh, 2)
            3 -> floatArrayOf(1f, 0f, 0f, 1f, c, c)
            4 -> floatArrayOf(1f, 0f, 0f, 1f, c, 0f, 0f, c)
            5 -> floatArrayOf(1f, 0f, 0f, 1f, c, c, c, 0f, 0f, c)
            6 -> floatArrayOf(1f, 0f, 0f, 1f, c, c, 0f, 0f, c, 0f, 0f, c)
            7 -> floatArrayOf(1f, 0f, 0f, 1f, c, c, 0f, 0f, 0.5f, 0.5f, c, 0f, 0f, c)
            8 -> floatArrayOf(1f, 0f, 0f, 1f, c, c, 0f, 0f, c, 0f, 0f, c, c, 0f, 0f, c)
            else -> FloatArray(inCh * 2) { i -> if (i < 2) 1f else 0f }
        }
        return ChannelMixingMatrix(inCh, 2, coeffs).scaleBy(0.5f)
    }

    private fun updateAudioRouting() {
        if (!isPlayerCreated) return
        // Re-trigger track selection so AudioSink re-evaluates passthrough vs PCM stereo downmix
        val maxCh = if (isBluetoothOrHeadsetConnected) 2 else Int.MAX_VALUE
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setMaxAudioChannelCount(maxCh)
            .build()
    }

    override val player: ExoPlayer by lazy {
        isPlayerCreated = true
        val renderersFactory = object : DefaultRenderersFactory(appContext) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink? {
                val stereoDownmixer = ChannelMixingAudioProcessor().apply {
                    for (inCh in 1..8) {
                        putChannelMixingMatrix(stereoDownmixMatrix(inCh))
                    }
                }
                val sink = DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioProcessors(arrayOf(stereoDownmixer))
                    .build()
                return object : ForwardingAudioSink(sink) {
                    override fun getFormatSupport(format: Format): Int {
                        if (isBluetoothOrHeadsetConnected && format.sampleMimeType != MimeTypes.AUDIO_RAW) {
                            android.util.Log.w("AbyssAudio", "getFormatSupport UNSUPPORTED mime=${format.sampleMimeType} ch=${format.channelCount}")
                            return AudioSink.SINK_FORMAT_UNSUPPORTED
                        }
                        val res = super.getFormatSupport(format)
                        android.util.Log.w("AbyssAudio", "getFormatSupport res=$res mime=${format.sampleMimeType} ch=${format.channelCount} pcm=${format.pcmEncoding} bt=$isBluetoothOrHeadsetConnected")
                        return res
                    }

                    override fun supportsFormat(format: Format): Boolean {
                        if (isBluetoothOrHeadsetConnected && format.sampleMimeType != MimeTypes.AUDIO_RAW) {
                            return false
                        }
                        return super.supportsFormat(format)
                    }

                    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
                        android.util.Log.w("AbyssAudio", "configure mime=${inputFormat.sampleMimeType} ch=${inputFormat.channelCount} rate=${inputFormat.sampleRate} pcm=${inputFormat.pcmEncoding} bt=$isBluetoothOrHeadsetConnected")
                        super.configure(inputFormat, specifiedBufferSize, outputChannels)
                    }
                }
            }
        }.setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(15_000, 50_000, 2_000, 4_000)
            .build()

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        ExoPlayer.Builder(appContext, renderersFactory)
            .setMediaSourceFactory(DefaultMediaSourceFactory(appContext).setDataSourceFactory(sanitizingDataSourceFactory))
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .build()
            .apply {
                trackSelectionParameters = trackSelectionParameters
                    .buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                    .build()
                playWhenReady = true
                addListener(playerListener)
            }
    }

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            val buffering = playbackState == Player.STATE_BUFFERING
            val ended = playbackState == Player.STATE_ENDED
            val dur = player.duration.coerceAtLeast(0L)
            val pos = player.currentPosition.coerceAtLeast(0L)

            _state.update {
                it.copy(
                    isBuffering = buffering,
                    isEnded = ended,
                    durationMs = if (dur > 0L) dur else it.durationMs
                )
            }
            _positionState.update { it.copy(currentPositionMs = pos) }
            if (dur > 0L) {
                _currentSession.value?.let { updateMediaSessionMetadata(it, dur) }
            }
            updateMediaSessionPlaybackState(player.isPlaying)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _state.update { it.copy(isPlaying = isPlaying) }
            updateMediaSessionPlaybackState(isPlaying)
            if (isPlaying && isPositionPollingEnabled) {
                startProgressPolling()
            } else {
                stopProgressPolling()
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            for (g in tracks.groups) {
                if (g.type == C.TRACK_TYPE_AUDIO) {
                    for (i in 0 until g.length) {
                        val f = g.getTrackFormat(i)
                        android.util.Log.w("AbyssAudio", "track[$i] selected=${g.isTrackSelected(i)} supported=${g.isTrackSupported(i)} mime=${f.sampleMimeType} ch=${f.channelCount} lang=${f.language}")
                    }
                }
            }
            applyTrackPreferences(tracks)
            refreshTracks(tracks)
        }

        override fun onPlayerError(error: PlaybackException) {
            _state.update {
                it.copy(
                    error = "Playback error (${error.errorCodeName})",
                    isBuffering = false
                )
            }
        }
    }

    private fun startProgressPolling() {
        progressPollJob?.cancel()
        if (!isPositionPollingEnabled) return
        progressPollJob = scope.launch {
            while (isActive) {
                val pos = player.currentPosition.coerceAtLeast(0L)
                val dur = player.duration.coerceAtLeast(0L)
                val buf = player.bufferedPosition.coerceAtLeast(0L)
                _positionState.value = PlayerPositionState(pos, buf)
                if (dur > 0L && _state.value.durationMs != dur) {
                    _state.update { it.copy(durationMs = dur) }
                }
                delay(500L)
            }
        }
    }

    private fun stopProgressPolling() {
        progressPollJob?.cancel()
        progressPollJob = null
    }

    override fun prepare(context: Context, session: PlayerSession) {
        prepareInternal(context, session, preserveManualTracks = false)
    }

    private fun prepareInternal(context: Context, session: PlayerSession, preserveManualTracks: Boolean) {
        registerAudioDeviceCallback()
        _currentSession.value = session
        if (!preserveManualTracks) {
            userSelectedAudio = false
            userSelectedSubtitle = false
        }
        val seriesPref = session.seriesId.takeIf { it.isNotBlank() }
            ?.let { preferences.seriesTrackPreference(it) }
            ?: TrackPreference()
        currentTrackPreference = seriesPref.resolveWith(preferences.trackPreference)
        val initialPos = when {
            session.startPositionMs > 0L -> session.startPositionMs
            session.savedResumePositionMs > 15_000L -> session.savedResumePositionMs
            else -> 0L
        }
        _positionState.value = PlayerPositionState(currentPositionMs = initialPos, bufferedPositionMs = 0L)
        _state.update {
            it.copy(
                error = null,
                isBuffering = true,
                isEnded = false,
                durationMs = if (preserveManualTracks) it.durationMs else 0L
            )
        }

        val trackBuilder = player.trackSelectionParameters
            .buildUpon()
            .setSelectUndeterminedTextLanguage(false)
            .setMaxAudioChannelCount(if (isBluetoothOrHeadsetConnected) 2 else Int.MAX_VALUE)
        if (!preserveManualTracks) {
            trackBuilder
                .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, currentTrackPreference?.subtitleOff == true)
        }
        player.trackSelectionParameters = trackBuilder.build()

        ensureMediaSession(context, session)

        val token = preferences.jellyfinConfig.accessToken
        httpDataSourceFactory.setDefaultRequestProperties(
            if (token.isNotBlank()) mapOf("X-Emby-Token" to token) else emptyMap()
        )
        val streamUri = session.streamUrl.ifBlank { session.rawStreamUrl }
        val item = ExoMediaItem.fromUri(streamUri)
        player.setMediaItem(item)

        if (initialPos > 0L) {
            player.seekTo(initialPos)
        }

        player.prepare()
        player.playWhenReady = true
    }

    override fun play() {
        player.play()
    }

    override fun pause() {
        player.pause()
    }

    override fun togglePlayPause() {
        if (player.isPlaying) {
            player.pause()
        } else {
            player.play()
        }
    }

    override fun seekTo(positionMs: Long) {
        player.seekTo(positionMs)
        _positionState.update { it.copy(currentPositionMs = positionMs) }
        updateMediaSessionPlaybackState(player.isPlaying)
    }

    override fun seekBy(deltaMs: Long) {
        val cur = player.currentPosition.coerceAtLeast(0L)
        val dur = player.duration.coerceAtLeast(0L)
        val target = if (dur > 0L) (cur + deltaMs).coerceIn(0L, dur) else (cur + deltaMs).coerceAtLeast(0L)
        seekTo(target)
    }

    override fun selectAudioTrack(group: Tracks.Group, trackIndex: Int) {
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, listOf(trackIndex)))
            .build()
        userSelectedAudio = true
        val language = formatLanguageCode(group.getTrackFormat(trackIndex))
        saveSeriesTrackPreference { it.copy(audioLanguage = language) }
    }

    override fun selectSubtitleTrack(group: Tracks.Group?, trackIndex: Int, isOff: Boolean) {
        if (isOff || group == null) {
            player.trackSelectionParameters = player.trackSelectionParameters
                .buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .build()
            saveSeriesTrackPreference { it.copy(subtitleLanguage = null, subtitleOff = true) }
        } else {
            val format = group.getTrackFormat(trackIndex)
            player.trackSelectionParameters = player.trackSelectionParameters
                .buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, listOf(trackIndex)))
                .build()
            saveSeriesTrackPreference {
                it.copy(
                    subtitleLanguage = formatLanguageCode(format),
                    subtitleOff = false,
                    subtitleForced = isForcedSubtitle(format)
                )
            }
        }
        userSelectedSubtitle = true
    }

    override fun selectAudioTrackByListIndex(index: Int): Boolean {
        val option = _state.value.audioTracks.getOrNull(index) ?: return false
        val group = option.group ?: return false
        selectAudioTrack(group, option.trackIndex)
        return true
    }

    override fun selectSubtitleTrackByListIndex(index: Int): Boolean {
        val option = _state.value.subtitleTracks.getOrNull(index) ?: return false
        selectSubtitleTrack(option.group, option.trackIndex, option.isOffOption)
        return true
    }

    private fun saveSeriesTrackPreference(block: (TrackPreference) -> TrackPreference) {
        val seriesId = _currentSession.value?.seriesId?.takeIf { it.isNotBlank() } ?: return
        preferences.setSeriesTrackPreference(seriesId, block(preferences.seriesTrackPreference(seriesId)))
    }

    override fun retry(context: Context, session: PlayerSession) {
        val resumePos = currentPositionMs()
        prepareInternal(context, session.copy(startPositionMs = resumePos), preserveManualTracks = true)
    }

    override fun attachPlayerView(playerView: PlayerView) {
        playerView.player = player
    }

    override fun detachPlayerView(playerView: PlayerView) {
        if (playerView.player == player) {
            playerView.player = null
        }
    }

    private fun ensureMediaSession(context: Context, session: PlayerSession) {
        val ms = mediaSession ?: android.media.session.MediaSession(context.applicationContext, "AbyssPlayerSession").also {
            it.setCallback(object : android.media.session.MediaSession.Callback() {
                override fun onPlay() { play() }
                override fun onPause() { pause() }
                override fun onFastForward() { seekBy(10_000L) }
                override fun onRewind() { seekBy(-10_000L) }
                override fun onSeekTo(pos: Long) { seekTo(pos) }
            })
            mediaSession = it
        }
        updateMediaSessionMetadata(session, _state.value.durationMs)
        ms.isActive = true
        updateMediaSessionPlaybackState(player.isPlaying)
    }

    private fun updateMediaSessionMetadata(session: PlayerSession, durationMs: Long) {
        val ms = mediaSession ?: return
        val builder = android.media.MediaMetadata.Builder()
            .putString(android.media.MediaMetadata.METADATA_KEY_TITLE, session.title)
            .putString(android.media.MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, session.subtitle)
        if (durationMs > 0L) {
            builder.putLong(android.media.MediaMetadata.METADATA_KEY_DURATION, durationMs)
        }
        ms.setMetadata(builder.build())
    }

    private fun updateMediaSessionPlaybackState(isPlaying: Boolean) {
        val ms = mediaSession ?: return
        val pbState = if (isPlaying) {
            android.media.session.PlaybackState.STATE_PLAYING
        } else {
            android.media.session.PlaybackState.STATE_PAUSED
        }
        val actions = android.media.session.PlaybackState.ACTION_PLAY or
            android.media.session.PlaybackState.ACTION_PAUSE or
            android.media.session.PlaybackState.ACTION_PLAY_PAUSE or
            android.media.session.PlaybackState.ACTION_SEEK_TO or
            android.media.session.PlaybackState.ACTION_FAST_FORWARD or
            android.media.session.PlaybackState.ACTION_REWIND
        ms.setPlaybackState(
            android.media.session.PlaybackState.Builder()
                .setActions(actions)
                .setState(pbState, player.currentPosition.coerceAtLeast(0L), if (isPlaying) 1f else 0f)
                .build()
        )
    }

    override fun release() {
        stopProgressPolling()
        val manager = registeredAudioManager
        val callback = audioDeviceCallback
        if (manager != null && callback != null) {
            runCatching { manager.unregisterAudioDeviceCallback(callback) }
        }
        audioDeviceCallback = null
        registeredAudioManager = null
        mediaSession?.let {
            it.isActive = false
            it.release()
        }
        mediaSession = null
        if (isPlayerCreated) {
            player.stop()
            player.clearMediaItems()
            player.trackSelectionParameters = player.trackSelectionParameters
                .buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .build()
        }
        _positionState.value = PlayerPositionState()
        _state.update { PlayerPlaybackState() }
        _currentSession.value = null
    }

    private fun String?.normalizeCode(): String? {
        val raw = this?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (raw.isBlank() || raw == "und") return null
        val mapped = LANG_ALIASES[raw] ?: raw
        return Locale.forLanguageTag(mapped).language.ifBlank { mapped }.lowercase(Locale.ROOT)
    }

    private fun formatLanguageCode(format: Format): String? {
        format.language.normalizeCode()?.let { return it }
        val label = format.label?.lowercase(Locale.ROOT).orEmpty()
        if (label.isBlank()) return null
        return TRACK_LANGUAGE_CODES.firstOrNull { code ->
            val locale = Locale.forLanguageTag(code)
            listOf(locale.getDisplayLanguage(Locale.getDefault()), locale.getDisplayLanguage(Locale.ENGLISH), code)
                .any { it.isNotBlank() && label.contains(it.lowercase(Locale.ROOT)) }
        }
    }

    private fun languageMatches(format: Format, target: String?): Boolean =
        target.normalizeCode()?.let { it == formatLanguageCode(format) } ?: false

    private fun isForcedSubtitle(format: Format): Boolean {
        if (format.selectionFlags and C.SELECTION_FLAG_FORCED != 0) return true
        val label = format.label.orEmpty().lowercase(Locale.ROOT)
        return label.contains("forced") || label.contains("forc")
    }

    private fun findAudioChoice(tracks: Tracks, language: String?): Pair<Tracks.Group, Int>? {
        if (language.normalizeCode() == null) return null
        for (group in tracks.groups) {
            if (group.type != C.TRACK_TYPE_AUDIO) continue
            for (i in 0 until group.length) {
                if (group.isTrackSupported(i) && languageMatches(group.getTrackFormat(i), language)) {
                    return group to i
                }
            }
        }
        return null
    }

    private fun findSubtitleChoice(tracks: Tracks, pref: TrackPreference): Pair<Tracks.Group, Int>? {
        if (pref.subtitleOff == true) return null
        val wantForced = pref.subtitleForced == true
        if (!wantForced && pref.subtitleLanguage.normalizeCode() == null) return null
        for (group in tracks.groups) {
            if (group.type != C.TRACK_TYPE_TEXT) continue
            for (i in 0 until group.length) {
                if (!group.isTrackSupported(i)) continue
                val format = group.getTrackFormat(i)
                if (wantForced && !isForcedSubtitle(format)) continue
                if (!pref.subtitleLanguage.isNullOrBlank() && !languageMatches(format, pref.subtitleLanguage)) continue
                return group to i
            }
        }
        return null
    }

    private fun applyTrackPreferences(tracks: Tracks) {
        val pref = currentTrackPreference ?: return
        val params = player.trackSelectionParameters
        val builder = params.buildUpon()
        var changed = false

        if (!userSelectedAudio) {
            findAudioChoice(tracks, pref.audioLanguage)?.let { (group, index) ->
                val override = TrackSelectionOverride(group.mediaTrackGroup, listOf(index))
                if (params.overrides.values.none { it.type == C.TRACK_TYPE_AUDIO && it == override }) {
                    builder.setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false).setOverrideForType(override)
                    changed = true
                }
            }
        }
        if (!userSelectedSubtitle) {
            if (pref.subtitleOff == true) {
                if (!params.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)) {
                    builder.clearOverridesOfType(C.TRACK_TYPE_TEXT).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                    changed = true
                }
            } else {
                findSubtitleChoice(tracks, pref)?.let { (group, index) ->
                    val override = TrackSelectionOverride(group.mediaTrackGroup, listOf(index))
                    if (params.overrides.values.none { it.type == C.TRACK_TYPE_TEXT && it == override }) {
                        builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).setOverrideForType(override)
                        changed = true
                    }
                }
            }
        }
        if (changed) player.trackSelectionParameters = builder.build()
    }

    private fun refreshTracks(tracks: Tracks) {
        val audioList = mutableListOf<TrackOption>()
        val textList = mutableListOf<TrackOption>()

        val isTextDisabled = player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
        val anyTextSelected = !isTextDisabled && tracks.groups.any { it.type == C.TRACK_TYPE_TEXT && it.isSelected }

        textList.add(
            TrackOption(
                label = appContext.getString(R.string.subtitles_off),
                subLabel = "",
                group = null,
                trackIndex = -1,
                isSelected = !anyTextSelected,
                isOffOption = true
            )
        )

        var resBadge = ""

        for (group in tracks.groups) {
            when (group.type) {
                C.TRACK_TYPE_VIDEO -> {
                    for (i in 0 until group.length) {
                        if (group.isTrackSelected(i)) {
                            val fmt = group.getTrackFormat(i)
                            if (fmt.height > 0) {
                                resBadge = when {
                                    fmt.height >= 2160 || fmt.width >= 3840 -> "4K UHD"
                                    fmt.height >= 1080 -> "1080p FHD"
                                    fmt.height >= 720 -> "720p HD"
                                    else -> "${fmt.height}p"
                                }
                            }
                        }
                    }
                }
                C.TRACK_TYPE_AUDIO -> {
                    for (i in 0 until group.length) {
                        val fmt = group.getTrackFormat(i)
                        val selected = group.isTrackSelected(i)
                        val defaultAudio = appContext.getString(R.string.default_audio_track, i + 1)
                        val langName = formatLanguage(fmt.language, fmt.label, defaultAudio)
                        val codec = formatCodec(fmt.sampleMimeType, fmt.codecs)
                        val channels = formatChannels(fmt.channelCount)
                        val meta = listOf(codec, channels).filter { it.isNotBlank() }.joinToString(" • ")
                        audioList.add(
                            TrackOption(
                                label = langName,
                                subLabel = meta,
                                group = group,
                                trackIndex = i,
                                isSelected = selected
                            )
                        )
                    }
                }
                C.TRACK_TYPE_TEXT -> {
                    for (i in 0 until group.length) {
                        val fmt = group.getTrackFormat(i)
                        val selected = !isTextDisabled && group.isTrackSelected(i)
                        val defaultSub = appContext.getString(R.string.default_subtitle_track, i + 1)
                        val langName = formatLanguage(fmt.language, fmt.label, defaultSub)
                        val subType = formatSubtitleFormat(fmt.sampleMimeType, fmt.selectionFlags)
                        textList.add(
                            TrackOption(
                                label = langName,
                                subLabel = subType,
                                group = group,
                                trackIndex = i,
                                isSelected = selected
                            )
                        )
                    }
                }
            }
        }

        _state.update {
            it.copy(
                audioTracks = audioList,
                subtitleTracks = textList,
                videoResolutionBadge = resBadge
            )
        }
    }

    private fun formatLanguage(langCode: String?, trackLabel: String?, defaultLabel: String): String {
        val cleanLabel = trackLabel?.trim().orEmpty()
        val code = langCode?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val langDisplay = if (code.isNotBlank() && code != "und") {
            Locale.forLanguageTag(code).getDisplayLanguage(Locale.getDefault()).replaceFirstChar { it.uppercase() }
        } else ""

        return when {
            langDisplay.isNotBlank() -> langDisplay
            cleanLabel.isNotBlank() -> cleanLabel
            else -> defaultLabel
        }
    }

    private fun formatCodec(mimeType: String?, codecs: String?): String {
        val m = mimeType?.lowercase(Locale.ROOT).orEmpty()
        val c = codecs?.lowercase(Locale.ROOT).orEmpty()
        return when {
            m.contains("eac3") || c.contains("ec-3") -> "Dolby Digital+ (EAC3)"
            m.contains("ac3") || c.contains("ac-3") -> "Dolby Digital (AC3)"
            m.contains("truehd") -> "Dolby TrueHD"
            m.contains("dts-hd") || m.contains("dtshd") -> "DTS-HD MA"
            m.contains("dts") -> "DTS"
            m.contains("aac") -> "AAC"
            m.contains("opus") -> "Opus"
            m.contains("flac") -> "FLAC"
            m.contains("mp4a") -> "AAC"
            else -> if (c.isNotBlank()) c.uppercase() else ""
        }
    }

    private fun formatChannels(channelCount: Int): String = when (channelCount) {
        8 -> "7.1"
        6 -> "5.1"
        2 -> "2.0 Stereo"
        1 -> "Mono"
        else -> if (channelCount > 0) "${channelCount}.0" else ""
    }

    private fun formatSubtitleFormat(mimeType: String?, selectionFlags: Int): String {
        val m = mimeType?.lowercase(Locale.ROOT).orEmpty()
        val isForced = (selectionFlags and C.SELECTION_FLAG_FORCED) != 0
        val base = when {
            m.contains("subrip") || m.contains("srt") -> "SRT"
            m.contains("pgs") -> "PGS"
            m.contains("vtt") -> "VTT"
            m.contains("ass") || m.contains("ssa") -> "ASS"
            m.contains("dvb") -> "DVB"
            else -> ""
        }
        return if (isForced) {
            if (base.isNotBlank()) appContext.getString(R.string.subtitle_forced_format, base)
            else appContext.getString(R.string.subtitle_forced)
        } else base
    }
}
