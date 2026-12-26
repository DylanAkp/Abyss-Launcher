package dev.dylanakp.abysstvlauncher.remote

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inspector.WindowInspector
import androidx.core.content.ContextCompat
import dev.dylanakp.abysstvlauncher.MainActivity
import dev.dylanakp.abysstvlauncher.data.LauncherPreferences
import dev.dylanakp.abysstvlauncher.data.SystemAppHelper
import dev.dylanakp.abysstvlauncher.domain.repository.JellyfinRepository
import dev.dylanakp.abysstvlauncher.domain.repository.MediaLibraryCache
import dev.dylanakp.abysstvlauncher.domain.repository.PlaybackHistoryRepository
import dev.dylanakp.abysstvlauncher.model.MediaCategory
import dev.dylanakp.abysstvlauncher.model.MediaItem
import dev.dylanakp.abysstvlauncher.model.SeriesDetails
import dev.dylanakp.abysstvlauncher.model.SeriesEpisode
import dev.dylanakp.abysstvlauncher.model.activeAt
import dev.dylanakp.abysstvlauncher.player.PlayerManager
import dev.dylanakp.abysstvlauncher.ui.components.resolveEpisodeProgress
import dev.dylanakp.abysstvlauncher.ui.components.resolveEpisodeSavedPosition
import dev.dylanakp.abysstvlauncher.ui.components.resolveSeriesResumeTarget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.lang.ref.WeakReference
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class TvCommandController(
    private val context: Context,
    private val preferences: LauncherPreferences,
    private val playerManager: PlayerManager,
    private val jellyfinRepo: JellyfinRepository,
    private val mediaCache: MediaLibraryCache,
    private val historyRepo: PlaybackHistoryRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    private val activeSseClients = AtomicInteger(0)
    private var pinIssuedAtMs = System.currentTimeMillis()
    private var pairLockedUntilMs = 0L
    private var pairFailures = 0
    private val iconCache = android.util.LruCache<String, ByteArray>(64)
    private val mediaById = android.util.LruCache<String, MediaItem>(500)
    private val seriesDetailsById = android.util.LruCache<String, SeriesDetails>(32)
    private val keyChannel = kotlinx.coroutines.channels.Channel<Pair<String, Boolean>>(32)

    private val pendingPlaybackRequest = AtomicReference<RemotePlaybackRequest?>(null)
    private val _playbackRequests = MutableSharedFlow<RemotePlaybackRequest>(extraBufferCapacity = 4)
    val playbackRequests: kotlinx.coroutines.flow.Flow<RemotePlaybackRequest> = flow {
        pendingPlaybackRequest.getAndSet(null)?.let { emit(it) }
        emitAll(_playbackRequests.asSharedFlow())
    }

    private val _nextEpisodeRequests = MutableSharedFlow<SeriesEpisode>(extraBufferCapacity = 2)
    val nextEpisodeRequests: SharedFlow<SeriesEpisode> = _nextEpisodeRequests.asSharedFlow()

    @Volatile
    private var foregroundActivity: WeakReference<Activity>? = null

    @Volatile
    private var isActivityWindowFocused: Boolean = false

    @Volatile
    private var cachedApps: List<RemoteAppInfo>? = null

    @Volatile
    private var cachedCanRingRemote: Boolean? = null

    @Volatile
    private var isDreamingState: Boolean = false

    @Volatile
    private var lastSnapshotPositionMs: Long = -1L

    @Volatile
    private var lastSnapshotClockMs: Long = 0L

    @Volatile
    private var lastSnapshotStreamUrl: String? = null

    @Volatile
    private var lastNextEpisodeStreamUrl: String? = null

    @Volatile
    private var lastNextEpisodeRequestMs: Long = 0L

    private val _tvStateFlow = MutableStateFlow(TvRemoteState())
    val tvStateFlow: StateFlow<TvRemoteState> = _tvStateFlow.asStateFlow()

    init {
        pinIssuedAtMs = preferences.remotePinIssuedAt.takeIf { it > 0L } ?: System.currentTimeMillis()
        val pkgFilter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        context.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                invalidateAppsCache()
            }
        }, pkgFilter)

        val powerFilter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_DREAMING_STARTED)
            addAction(Intent.ACTION_DREAMING_STOPPED)
        }
        context.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_DREAMING_STARTED -> isDreamingState = true
                    Intent.ACTION_DREAMING_STOPPED,
                    Intent.ACTION_SCREEN_ON,
                    Intent.ACTION_SCREEN_OFF -> isDreamingState = false
                }
                refreshState()
            }
        }, powerFilter)

        val volumeFilter = IntentFilter().apply {
            addAction(ACTION_VOLUME_CHANGED)
            addAction(ACTION_STREAM_MUTE_CHANGED)
        }
        runCatching {
            ContextCompat.registerReceiver(
                context,
                object : BroadcastReceiver() {
                    override fun onReceive(ctx: Context?, intent: Intent?) {
                        refreshState()
                    }
                },
                volumeFilter,
                ContextCompat.RECEIVER_EXPORTED
            )
        }

        scope.launch {
            for ((key, longPress) in keyChannel) {
                dispatchKeyInternal(key, longPress)
            }
        }
        scope.launch {
            refreshStateInternal()
            combine(
                playerManager.state,
                playerManager.currentSession,
                RemoteMediaListenerService.externalMedia,
                RemoteAccessibilityService.isConnected,
                RemoteMediaListenerService.isConnected
            ) { _, _, _, _, _ -> Unit }
                .collect {
                    refreshStateInternal()
                }
        }
        scope.launch {
            preferences.languageFlow.collect {
                refreshStateInternal()
            }
        }
        scope.launch {
            playerManager.positionState.collect { posState ->
                val session = playerManager.currentSession.value ?: return@collect
                val pState = playerManager.state.value
                val currentSkip = session.skipSegments
                    .activeAt(posState.currentPositionMs, pState.durationMs)
                    ?.let(RemotePairingAndKeyHelper::toRemoteSkipSegment)
                val publishedSkip = _tvStateFlow.value.nowPlaying?.activeSkipSegment
                val now = SystemClock.elapsedRealtime()
                val streamChanged = session.streamUrl != lastSnapshotStreamUrl
                val skipChanged = currentSkip != publishedSkip
                val elapsed = if (lastSnapshotClockMs > 0L) (now - lastSnapshotClockMs).coerceAtLeast(0L) else 0L
                val expectedPos = if (pState.isPlaying && lastSnapshotPositionMs >= 0L) {
                    lastSnapshotPositionMs + elapsed
                } else {
                    lastSnapshotPositionMs
                }
                val seekDetected = lastSnapshotPositionMs >= 0L &&
                    kotlin.math.abs(posState.currentPositionMs - expectedPos) > POSITION_JUMP_THRESHOLD_MS
                val periodicSync = activeSseClients.get() > 0 && elapsed >= PROGRESS_SYNC_INTERVAL_MS

                if (streamChanged || skipChanged || seekDetected || periodicSync) {
                    refreshStateInternal()
                }
            }
        }
    }

    fun invalidateAppsCache() {
        cachedApps = null
        cachedCanRingRemote = null
        refreshState()
    }

    fun attachActivity(activity: Activity) {
        foregroundActivity = WeakReference(activity)
        isActivityWindowFocused = true
        refreshState()
    }

    fun onActivityFocusChanged(activity: Activity, hasFocus: Boolean) {
        if (foregroundActivity?.get() === activity) {
            isActivityWindowFocused = hasFocus
        }
    }

    fun detachActivity(activity: Activity) {
        if (foregroundActivity?.get() === activity) {
            foregroundActivity = null
            isActivityWindowFocused = false
        }
    }

    suspend fun awaitReady() {
        preferences.awaitLoaded()
    }

    fun getPairingPin(): String {
        if (isPinExpired()) regeneratePin()
        return preferences.remotePairingPin
    }

    fun providePinIssuedAt(epochMs: Long) {
        pinIssuedAtMs = epochMs
    }

    private fun isPinExpired(): Boolean =
        System.currentTimeMillis() - pinIssuedAtMs > RemotePairingAndKeyHelper.PIN_TTL_MS

    fun regeneratePin(): String {
        val next = RemotePairingAndKeyHelper.generatePin()
        preferences.remotePairingPin = next
        pinIssuedAtMs = System.currentTimeMillis()
        preferences.remotePinIssuedAt = pinIssuedAtMs
        pairFailures = 0
        pairLockedUntilMs = 0L
        return next
    }

    fun getPairedDeviceCount(): Int = preferences.remotePairedTokens.size

    fun revokeAllDevices() {
        preferences.remotePairedTokens = emptySet()
        regeneratePin()
        refreshState()
    }

    fun pair(pin: String?, token: String?, deviceName: String?): PairResult {
        val now = System.currentTimeMillis()
        if (now < pairLockedUntilMs) {
            return PairResult.Failure(PairResult.Reason.RATE_LIMITED, pairLockedUntilMs - now)
        }
        val rePairing = RemotePairingAndKeyHelper.isTokenValid(preferences.remotePairedTokens, token)
        if (!rePairing && isPinExpired()) {
            regeneratePin()
            refreshState()
            return PairResult.Failure(PairResult.Reason.PIN_EXPIRED)
        }
        val outcome = RemotePairingAndKeyHelper.pair(
            expectedPin = preferences.remotePairingPin,
            pairedTokens = preferences.remotePairedTokens,
            pin = pin,
            token = token,
            deviceName = deviceName
        )
        if (outcome == null) {
            pairFailures++
            if (pairFailures >= RemotePairingAndKeyHelper.MAX_PAIR_FAILURES) {
                regeneratePin()
                pairLockedUntilMs = Long.MAX_VALUE
                refreshState()
            }
            return PairResult.Failure(PairResult.Reason.INVALID_PIN)
        }
        pairFailures = 0
        if (outcome.updatedTokens != preferences.remotePairedTokens) {
            preferences.remotePairedTokens = outcome.updatedTokens
        }
        refreshState()
        return PairResult.Success(outcome.response)
    }

    fun isTokenValid(token: String?): Boolean =
        RemotePairingAndKeyHelper.isTokenValid(preferences.remotePairedTokens, token)

    fun onSseClientConnected() {
        activeSseClients.incrementAndGet()
        refreshState()
    }

    fun onSseClientDisconnected() {
        activeSseClients.updateAndGet { (it - 1).coerceAtLeast(0) }
        refreshState()
    }

    fun refreshState() {
        scope.launch {
            refreshStateInternal()
        }
    }

    private fun refreshStateInternal() {
        _tvStateFlow.value = buildSnapshot()
    }

    private fun buildSnapshot(): TvRemoteState {
        val session = playerManager.currentSession.value
        val pState = playerManager.state.value
        val ext = RemoteMediaListenerService.externalMedia.value

        val nowPlaying = when {
            session != null -> {
                val posMs = playerManager.positionState.value.currentPositionMs
                val durMs = pState.durationMs
                val activeSkip = session.skipSegments
                    .activeAt(posMs, durMs)
                    ?.let(RemotePairingAndKeyHelper::toRemoteSkipSegment)
                lastSnapshotPositionMs = posMs
                lastSnapshotClockMs = SystemClock.elapsedRealtime()
                lastSnapshotStreamUrl = session.streamUrl
                NowPlayingState(
                    isPlaying = pState.isPlaying,
                    title = session.title,
                    subtitle = session.subtitle,
                    sourceApp = "Abyss Player",
                    artworkUrl = session.mediaItem.posterUrl.ifBlank { session.mediaItem.backdropUrl }.ifBlank { null },
                    positionMs = posMs,
                    durationMs = durMs,
                    isInternalPlayer = true,
                    videoResolutionBadge = pState.videoResolutionBadge,
                    activeSkipSegment = activeSkip,
                    skipSegments = session.skipSegments.map(RemotePairingAndKeyHelper::toRemoteSkipSegment),
                    audioTracks = pState.audioTracks.mapIndexed { idx, opt ->
                        RemoteTrackOption(
                            index = idx,
                            label = opt.label,
                            subLabel = opt.subLabel,
                            isSelected = opt.isSelected,
                            isOff = opt.isOffOption
                        )
                    },
                    subtitleTracks = pState.subtitleTracks.mapIndexed { idx, opt ->
                        RemoteTrackOption(
                            index = idx,
                            label = opt.label,
                            subLabel = opt.subLabel,
                            isSelected = opt.isSelected,
                            isOff = opt.isOffOption
                        )
                    }
                )
            }
            ext != null -> {
                lastSnapshotPositionMs = -1L
                lastSnapshotClockMs = 0L
                lastSnapshotStreamUrl = null
                val liveExternalPos = RemotePairingAndKeyHelper.extrapolatePlaybackPositionMs(
                    basePositionMs = ext.positionMs,
                    lastPositionUpdateTimeMs = ext.lastPositionUpdateTimeMs,
                    nowElapsedMs = SystemClock.elapsedRealtime(),
                    playbackSpeed = ext.playbackSpeed,
                    isPlaying = ext.isPlaying,
                    durationMs = ext.durationMs
                )
                NowPlayingState(
                    isPlaying = ext.isPlaying,
                    title = ext.title,
                    subtitle = ext.subtitle,
                    sourceApp = ext.sourceApp,
                    artworkUrl = null,
                    positionMs = liveExternalPos,
                    durationMs = ext.durationMs,
                    isInternalPlayer = false
                )
            }
            else -> {
                lastSnapshotPositionMs = -1L
                lastSnapshotClockMs = 0L
                lastSnapshotStreamUrl = null
                null
            }
        }

        val vol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val muted = audioManager.isStreamMute(AudioManager.STREAM_MUSIC)
        val canRing = cachedCanRingRemote ?: SystemAppHelper.isPackageInstalled(
            context.packageManager,
            REMOTE_LOCATOR_PKG
        ).also { cachedCanRingRemote = it }
        val apps = cachedApps ?: loadInstalledApps().also { cachedApps = it }

        val screenOn = runCatching { powerManager.isInteractive }.getOrDefault(true)
        if (!screenOn) isDreamingState = false

        return TvRemoteState(
            nowPlaying = nowPlaying,
            volume = vol,
            maxVolume = maxVol,
            isMuted = muted,
            isScreenOn = screenOn,
            isDreaming = screenOn && isDreamingState,
            language = preferences.language.code,
            canRingRemote = canRing,
            accessibilityEnabled = RemoteAccessibilityService.instance != null,
            notificationAccessEnabled = RemoteMediaListenerService.instance != null,
            connectedClients = activeSseClients.get(),
            apps = apps
        )
    }

    fun sendKey(key: String, longPress: Boolean = false) {
        keyChannel.trySend(key to longPress)
    }

    private fun dispatchKeyInternal(key: String, longPress: Boolean) {
        when (key.uppercase()) {
            "PLAY_PAUSE" -> handleMediaPlayPause()
            "NEXT" -> handleMediaNext()
            "PREVIOUS" -> handleMediaPrevious()
            "REWIND" -> handleSeekDelta(-10_000L)
            "FAST_FORWARD" -> handleSeekDelta(10_000L)
            "SKIP", "SKIP_SEGMENT" -> scope.launch { skipActiveSegment() }
            "POWER" -> handlePower(if (longPress) "DIALOG" else "TOGGLE")
            "WAKE" -> handlePower("WAKE")
            "SLEEP" -> handlePower("SLEEP")
            "HOME" -> {
                val acc = RemoteAccessibilityService.instance
                if (acc != null && acc.performGlobalKey("HOME")) {
                    return
                }
                launchHome()
            }
            else -> {
                val keyName = key.uppercase()
                val activeAbyss = activeForegroundActivity()
                val keyCode = RemotePairingAndKeyHelper.resolveKeyCode(key)
                if (activeAbyss != null && keyCode != null) {
                    activeAbyss.runOnUiThread { dispatchKeyToView(activeAbyss, keyCode, longPress) }
                    return
                }
                if (RemoteAccessibilityService.instance?.performGlobalKey(keyName, longPress) == true) return
                val fallbackActivity = foregroundActivity?.get() ?: return
                if (fallbackActivity.isFinishing || keyCode == null) return
                fallbackActivity.runOnUiThread { dispatchKeyToView(fallbackActivity, keyCode, longPress) }
            }
        }
    }

    private fun activeForegroundActivity(): Activity? {
        if (!isActivityWindowFocused) return null
        val activity = foregroundActivity?.get() ?: return null
        return activity.takeIf { !it.isFinishing }
    }

    private fun dispatchKeyToView(activity: Activity, keyCode: Int, longPress: Boolean) {
        val targetView = resolveTargetRootView(activity) ?: return
        if (!targetView.hasFocus()) runCatching { targetView.requestFocus() }
        val now = SystemClock.uptimeMillis()
        if (longPress) {
            targetView.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
            targetView.postDelayed({
                targetView.dispatchKeyEvent(KeyEvent(now, now + 120L, KeyEvent.ACTION_DOWN, keyCode, 1))
            }, 120L)
            targetView.postDelayed({
                targetView.dispatchKeyEvent(KeyEvent(now, now + 640L, KeyEvent.ACTION_UP, keyCode, 0))
            }, 640L)
        } else {
            targetView.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
            targetView.dispatchKeyEvent(KeyEvent(now + 15, now + 15, KeyEvent.ACTION_UP, keyCode, 0))
        }
    }

    private fun resolveTargetRootView(activity: Activity): View? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val focusedWindowView = runCatching {
                WindowInspector.getGlobalWindowViews()
                    .lastOrNull { it.isShown && it.hasWindowFocus() }
            }.getOrNull()
            if (focusedWindowView != null) return focusedWindowView
        }
        return activity.window?.decorView
    }

    fun sendText(text: String) {
        val safeText = text.take(256)
        if (safeText.isEmpty()) return
        val activeAbyss = activeForegroundActivity()
        if (activeAbyss != null) {
            activeAbyss.runOnUiThread {
                val targetView = resolveTargetRootView(activeAbyss) ?: return@runOnUiThread
                dispatchUtf8TextToView(targetView, safeText)
            }
            return
        }
        if (RemoteAccessibilityService.instance?.injectText(safeText) == true) return
        val fallbackActivity = foregroundActivity?.get()?.takeIf { !it.isFinishing } ?: return
        fallbackActivity.runOnUiThread {
            val targetView = resolveTargetRootView(fallbackActivity) ?: return@runOnUiThread
            dispatchUtf8TextToView(targetView, safeText)
        }
    }

    private fun dispatchUtf8TextToView(targetView: View, text: String) {
        val focused = targetView.findFocus() ?: targetView
        val committed = runCatching {
            val ic = focused.onCreateInputConnection(EditorInfo())
            ic != null && ic.commitText(text, 1)
        }.getOrDefault(false)
        if (committed) return

        val kcm = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD)
        val events = kcm.getEvents(text.toCharArray())
        if (events != null) {
            events.forEach { targetView.dispatchKeyEvent(it) }
            return
        }

        if (RemoteAccessibilityService.instance?.injectText(text) == true) return

        val now = SystemClock.uptimeMillis()
        text.forEach { ch ->
            val charEvents = kcm.getEvents(charArrayOf(ch))
            if (charEvents != null) {
                charEvents.forEach { targetView.dispatchKeyEvent(it) }
            } else {
                @Suppress("DEPRECATION")
                targetView.dispatchKeyEvent(KeyEvent(now, ch.toString(), KeyCharacterMap.VIRTUAL_KEYBOARD, 0))
            }
        }
    }

    fun adjustVolume(action: String, level: Int? = null) {
        when (action.uppercase()) {
            "UP" -> audioManager.adjustStreamVolume(
                AudioManager.STREAM_MUSIC,
                AudioManager.ADJUST_RAISE,
                AudioManager.FLAG_SHOW_UI
            )
            "DOWN" -> audioManager.adjustStreamVolume(
                AudioManager.STREAM_MUSIC,
                AudioManager.ADJUST_LOWER,
                AudioManager.FLAG_SHOW_UI
            )
            "MUTE" -> audioManager.adjustStreamVolume(
                AudioManager.STREAM_MUSIC,
                AudioManager.ADJUST_TOGGLE_MUTE,
                AudioManager.FLAG_SHOW_UI
            )
            "SET" -> if (level != null) {
                val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                val clamped = level.coerceIn(0, maxVol)
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, clamped, AudioManager.FLAG_SHOW_UI)
            }
        }
        refreshState()
    }

    suspend fun selectAudioTrack(index: Int): Boolean {
        val ok = withContext(Dispatchers.Main) {
            if (playerManager.currentSession.value == null) return@withContext false
            playerManager.selectAudioTrackByListIndex(index)
        }
        if (ok) refreshState()
        return ok
    }

    suspend fun selectSubtitleTrack(index: Int): Boolean {
        val ok = withContext(Dispatchers.Main) {
            if (playerManager.currentSession.value == null) return@withContext false
            playerManager.selectSubtitleTrackByListIndex(index)
        }
        if (ok) refreshState()
        return ok
    }

    fun seek(positionMs: Long?, deltaMs: Long?) {
        if (playerManager.currentSession.value != null) {
            scope.launch(Dispatchers.Main) {
                if (positionMs != null) {
                    playerManager.seekTo(positionMs.coerceAtLeast(0L))
                } else if (deltaMs != null) {
                    playerManager.seekBy(deltaMs)
                }
            }
            return
        }
        val preferredPkg = RemoteAccessibilityService.instance?.activePackageName()
        val controller = RemoteMediaListenerService.instance?.getActiveController(preferredPkg)
        if (controller == null) {
            val direction = deltaMs ?: (positionMs?.let { it - (RemoteMediaListenerService.externalMedia.value?.positionMs ?: 0L) })
            if (direction != null && direction != 0L) {
                dispatchMediaKey(
                    if (direction > 0L) KeyEvent.KEYCODE_MEDIA_FAST_FORWARD else KeyEvent.KEYCODE_MEDIA_REWIND
                )
            }
            return
        }
        val pb = controller.playbackState
        val livePos = if (pb != null) {
            val dur = controller.metadata?.getLong(android.media.MediaMetadata.METADATA_KEY_DURATION)?.coerceAtLeast(0L) ?: 0L
            RemotePairingAndKeyHelper.extrapolatePlaybackPositionMs(
                basePositionMs = pb.position,
                lastPositionUpdateTimeMs = pb.lastPositionUpdateTime,
                nowElapsedMs = SystemClock.elapsedRealtime(),
                playbackSpeed = pb.playbackSpeed,
                isPlaying = pb.state == android.media.session.PlaybackState.STATE_PLAYING,
                durationMs = dur
            )
        } else {
            0L
        }
        val target = when {
            positionMs != null -> positionMs.coerceAtLeast(0L)
            deltaMs != null -> (livePos + deltaMs).coerceAtLeast(0L)
            else -> return
        }
        val actions = pb?.actions ?: 0L
        if (actions and android.media.session.PlaybackState.ACTION_SEEK_TO != 0L) {
            controller.transportControls.seekTo(target)
        } else {
            val direction = deltaMs ?: (target - livePos)
            if (direction > 0L) {
                if (actions and android.media.session.PlaybackState.ACTION_FAST_FORWARD != 0L) {
                    controller.transportControls.fastForward()
                } else {
                    dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
                }
            } else if (direction < 0L) {
                if (actions and android.media.session.PlaybackState.ACTION_REWIND != 0L) {
                    controller.transportControls.rewind()
                } else {
                    dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_REWIND)
                }
            }
        }
    }

    suspend fun skipActiveSegment(expectedType: String? = null, expectedStartMs: Long? = null): Boolean {
        val handled = withContext(Dispatchers.Main) {
            val session = playerManager.currentSession.value ?: return@withContext false
            val pState = playerManager.state.value
            val posMs = runCatching { playerManager.player.currentPosition.coerceAtLeast(0L) }
                .getOrElse { playerManager.positionState.value.currentPositionMs }
            val durMs = runCatching { playerManager.player.duration.coerceAtLeast(0L) }
                .getOrDefault(0L)
                .takeIf { it > 0L } ?: pState.durationMs

            when (
                val action = RemotePairingAndKeyHelper.resolveSkipAction(
                    session = session,
                    positionMs = posMs,
                    durationMs = durMs,
                    expectedType = expectedType,
                    expectedStartMs = expectedStartMs
                )
            ) {
                is RemotePairingAndKeyHelper.SkipAction.PlayNextEpisode -> {
                    val now = SystemClock.elapsedRealtime()
                    if (lastNextEpisodeStreamUrl == session.streamUrl &&
                        now - lastNextEpisodeRequestMs < NEXT_EPISODE_DEDUPE_MS
                    ) {
                        return@withContext true
                    }
                    lastNextEpisodeStreamUrl = session.streamUrl
                    lastNextEpisodeRequestMs = now
                    _nextEpisodeRequests.tryEmit(action.episode)
                    true
                }
                is RemotePairingAndKeyHelper.SkipAction.SeekTo -> {
                    playerManager.seekTo(action.positionMs)
                    true
                }
                null -> false
            }
        }
        if (handled) {
            refreshState()
        }
        return handled
    }

    fun handlePower(action: String = "TOGGLE"): Boolean {
        val screenOn = runCatching { powerManager.isInteractive }.getOrDefault(true)
        return when (RemotePairingAndKeyHelper.resolvePowerAction(action, screenOn, isDreamingState)) {
            RemotePairingAndKeyHelper.PowerAction.WAKE -> wakeDevice()
            RemotePairingAndKeyHelper.PowerAction.SLEEP -> sleepDevice()
            RemotePairingAndKeyHelper.PowerAction.DIALOG -> openPowerDialog()
        }
    }

    @Suppress("DEPRECATION")
    private fun wakeDevice(): Boolean {
        return runCatching {
            val wakeLock = powerManager.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                    PowerManager.ACQUIRE_CAUSES_WAKEUP or
                    PowerManager.ON_AFTER_RELEASE,
                "AbyssTVLauncher:RemoteWake"
            )
            wakeLock.acquire(3_000L)
            isDreamingState = false
            scope.launch {
                delay(300L)
                runCatching { if (wakeLock.isHeld) wakeLock.release() }
                refreshStateInternal()
            }
            true
        }.getOrDefault(false)
    }

    private fun sleepDevice(): Boolean {
        val acc = RemoteAccessibilityService.instance ?: return false
        if (playerManager.currentSession.value != null) {
            scope.launch(Dispatchers.Main) { playerManager.pause() }
        }
        val slept = acc.performGlobalKey("LOCK_SCREEN") || acc.performGlobalKey("POWER")
        if (slept) {
            scope.launch {
                delay(350L)
                refreshStateInternal()
            }
        }
        return slept
    }

    private fun openPowerDialog(): Boolean {
        if (!runCatching { powerManager.isInteractive }.getOrDefault(true)) {
            wakeDevice()
        }
        return RemoteAccessibilityService.instance?.performGlobalKey("POWER") == true
    }

    fun launchTarget(packageName: String): Boolean {
        if (packageName.isBlank()) return false
        if (!runCatching { powerManager.isInteractive }.getOrDefault(true) || isDreamingState) {
            wakeDevice()
        }
        return SystemAppHelper.launchApp(context, packageName)
    }

    fun ringPhysicalRemote(): Boolean {
        return SystemAppHelper.launchApp(context, REMOTE_LOCATOR_PKG)
    }

    suspend fun getMediaHome(): RemoteMediaHomeResponse {
        historyRepo.ensureLoaded(context)
        val cfg = preferences.jellyfinConfig
        val cached = mediaCache.load(context)
        val allCached = (cached?.movies.orEmpty() + cached?.series.orEmpty())

        val resumeList = if (cfg.isConfigured && cfg.accessToken.isNotBlank()) {
            runCatching { jellyfinRepo.fetchResumeAndNextUp(cfg) }.getOrDefault(emptyList())
        } else emptyList()

        val cwById = linkedMapOf<String, MediaItem>()
        resumeList.forEach { item -> cwById[item.id] = item }
        if (cwById.isEmpty()) {
            val entries = historyRepo.getAllEntries(context)
            allCached.filter { entries.containsKey(it.id) || (it.jellyfinId.isNotBlank() && entries.containsKey(it.jellyfinId)) }
                .take(20)
                .forEach { cwById[it.id] = it }
        }

        val watchlistIds = preferences.watchlistIds
        val watchlist = allCached.filter { watchlistIds.contains(it.id) || watchlistIds.contains(it.jellyfinId) }.take(25)
        val recentMovies = cached?.movies.orEmpty().take(18)
        val recentSeries = cached?.series.orEmpty().take(18)

        return RemoteMediaHomeResponse(
            continueWatching = cwById.values.map { it.toRemoteMedia() },
            watchlist = watchlist.map { it.toRemoteMedia() },
            recentMovies = recentMovies.map { it.toRemoteMedia() },
            recentSeries = recentSeries.map { it.toRemoteMedia() }
        )
    }

    suspend fun searchMedia(query: String): List<RemoteMediaItem> {
        val q = query.trim()
        if (q.length < 2) return emptyList()
        val cfg = preferences.jellyfinConfig
        val results = if (cfg.isConfigured && cfg.accessToken.isNotBlank()) {
            runCatching { jellyfinRepo.search(cfg, q) }.getOrDefault(emptyList())
        } else {
            val cached = mediaCache.load(context)
            val all = cached?.movies.orEmpty() + cached?.series.orEmpty()
            all.filter { it.title.contains(q, ignoreCase = true) }.take(25)
        }
        return results.map { it.toRemoteMedia() }
    }

    private suspend fun resolveMediaItem(id: String): MediaItem? {
        mediaById.get(id)?.let { return it }
        val cached = mediaCache.load(context) ?: return null
        val all = cached.movies + cached.series
        return all.firstOrNull { it.id == id || it.jellyfinId == id }?.also { mediaById.put(id, it) }
    }

    suspend fun getMediaDetails(id: String): RemoteMediaDetailsResponse? {
        val item = resolveMediaItem(id) ?: return null
        historyRepo.ensureLoaded(context)
        val history = historyRepo.getAllEntries(context)
        val cfg = preferences.jellyfinConfig

        if (item.category == MediaCategory.SERIES) {
            val details = if (cfg.isConfigured && cfg.accessToken.isNotBlank()) {
                runCatching { jellyfinRepo.fetchSeriesDetails(cfg, item) }.getOrNull()
            } else null
            if (details != null) {
                seriesDetailsById.put(item.id, details)
            }
            val seasons = details?.seasons.orEmpty()
            val resumeTarget = resolveSeriesResumeTarget(seasons, history[item.id], history)
            val remoteSeasons = seasons.map { season ->
                RemoteSeasonGroup(
                    seasonNumber = season.seasonNumber,
                    name = season.name,
                    episodes = season.episodes.map { ep ->
                        val prog = resolveEpisodeProgress(ep, history)
                        val savedPos = resolveEpisodeSavedPosition(ep, history)
                        RemoteEpisodeItem(
                            id = ep.id,
                            seasonNumber = ep.seasonNumber,
                            episodeNumber = ep.episodeNumber,
                            title = ep.title,
                            overview = ep.plot,
                            duration = ep.duration,
                            posterUrl = ep.posterUrl.ifBlank { item.backdropUrl.ifBlank { item.posterUrl } },
                            progressPct = (prog * 100f).toInt().coerceIn(0, 100),
                            savedPositionMs = savedPos,
                            isWatched = prog >= 0.95f
                        )
                    }
                )
            }
            return RemoteMediaDetailsResponse(
                id = item.id,
                title = item.title,
                category = item.category.name,
                year = item.year,
                rating = item.rating,
                duration = item.durationOrSeasons,
                synopsis = item.synopsis,
                posterUrl = item.posterUrl.ifBlank { item.backdropUrl },
                backdropUrl = item.backdropUrl.ifBlank { item.posterUrl },
                seasons = remoteSeasons,
                resumeEpisodeId = resumeTarget?.first?.id,
                resumeSeasonNumber = resumeTarget?.first?.seasonNumber,
                resumePositionMs = resumeTarget?.second ?: 0L
            )
        }

        val movieDetails = if (cfg.isConfigured && cfg.accessToken.isNotBlank()) {
            runCatching { jellyfinRepo.fetchMovieDetails(cfg, item) }.getOrNull()
        } else null
        val entry = history[item.id]
        val savedPos = if (entry != null && entry.progressPercent < 0.95f && entry.positionMs > 15_000L) {
            entry.positionMs
        } else 0L
        val progressPct = ((entry?.progressPercent ?: item.progressPercent) * 100f).toInt().coerceIn(0, 100)

        return RemoteMediaDetailsResponse(
            id = item.id,
            title = item.title,
            category = item.category.name,
            year = item.year,
            rating = item.rating,
            duration = item.durationOrSeasons,
            synopsis = item.synopsis,
            posterUrl = item.posterUrl.ifBlank { item.backdropUrl },
            backdropUrl = item.backdropUrl.ifBlank { item.posterUrl },
            savedPositionMs = savedPos,
            progressPct = progressPct,
            versions = movieDetails?.versions.orEmpty().map { v ->
                RemoteMediaVersion(
                    id = v.id,
                    name = v.name,
                    meta = listOf(v.resolution, v.videoCodec, v.audioCodec).filter { it.isNotBlank() }.joinToString(" • "),
                    size = v.displaySize
                )
            },
            selectedVersionId = movieDetails?.selectedVersionId?.ifBlank { null }
        )
    }

    private fun wakeAndBringAppToForeground() {
        if (!runCatching { powerManager.isInteractive }.getOrDefault(true) || isDreamingState) {
            wakeDevice()
        }
        if (foregroundActivity?.get() == null) {
            val intent = Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            runCatching { context.startActivity(intent) }
        }
    }

    private fun emitPlaybackRequest(req: RemotePlaybackRequest) {
        wakeAndBringAppToForeground()
        val emitted = _playbackRequests.tryEmit(req)
        if (!emitted || _playbackRequests.subscriptionCount.value == 0) {
            pendingPlaybackRequest.set(req)
        }
    }

    suspend fun playMedia(cmd: PlayMediaCommand): Boolean {
        val item = resolveMediaItem(cmd.id) ?: return false
        if (cmd.openDetails) {
            emitPlaybackRequest(RemotePlaybackRequest.OpenDetails(item))
            return true
        }

        if (item.category == MediaCategory.SERIES || !cmd.episodeId.isNullOrBlank()) {
            val cfg = preferences.jellyfinConfig
            val details = seriesDetailsById.get(item.id)
                ?: if (cfg.isConfigured && cfg.accessToken.isNotBlank()) {
                    runCatching { jellyfinRepo.fetchSeriesDetails(cfg, item) }.getOrNull()?.also {
                        seriesDetailsById.put(item.id, it)
                    }
                } else null
            val allEps = details?.seasons?.flatMap { it.episodes }.orEmpty()
            if (allEps.isEmpty()) {
                emitPlaybackRequest(RemotePlaybackRequest.OpenDetails(item))
                return true
            }
            historyRepo.ensureLoaded(context)
            val history = historyRepo.getAllEntries(context)
            val targetEp = cmd.episodeId?.let { epId -> allEps.firstOrNull { it.id == epId } }
                ?: resolveSeriesResumeTarget(details!!.seasons, history[item.id], history)?.first
                ?: allEps.first()
            val idx = allEps.indexOfFirst { it.id == targetEp.id }
            val nextEp = if (idx != -1 && idx + 1 < allEps.size) allEps[idx + 1] else null
            val startPos = cmd.startPositionMs?.coerceAtLeast(0L)
                ?: resolveEpisodeSavedPosition(targetEp, history)
            emitPlaybackRequest(
                RemotePlaybackRequest.PlayEpisode(
                    seriesItem = item,
                    episode = targetEp,
                    nextEpisode = nextEp,
                    startPositionMs = startPos,
                    versionId = cmd.versionId
                )
            )
            return true
        }

        if (item.category == MediaCategory.MOVIE) {
            val startPos = cmd.startPositionMs?.coerceAtLeast(0L) ?: run {
                historyRepo.ensureLoaded(context)
                val entry = historyRepo.getEntry(context, item.id)
                if (entry != null && entry.progressPercent < 0.95f && entry.positionMs > 15_000L) {
                    entry.positionMs
                } else 0L
            }
            emitPlaybackRequest(
                RemotePlaybackRequest.PlayMovie(
                    item = item,
                    versionId = cmd.versionId,
                    startPositionMs = startPos
                )
            )
            return true
        }

        emitPlaybackRequest(RemotePlaybackRequest.OpenDetails(item))
        return true
    }

    private suspend fun MediaItem.toRemoteMedia(): RemoteMediaItem {
        mediaById.put(id, this)
        val pct = (historyRepo.getProgressPercent(id) * 100f).toInt().coerceIn(0, 100)
        return RemoteMediaItem(
            id = id,
            jellyfinId = jellyfinId,
            title = title,
            subtitle = subtitle.ifBlank { durationOrSeasons },
            category = category.name,
            posterUrl = posterUrl.ifBlank { backdropUrl },
            progressPct = pct,
            year = year
        )
    }

    private fun handleMediaPlayPause() {
        if (playerManager.currentSession.value != null) {
            scope.launch(Dispatchers.Main) { playerManager.togglePlayPause() }
            return
        }
        val preferredPkg = RemoteAccessibilityService.instance?.activePackageName()
        val controller = RemoteMediaListenerService.instance?.getActiveController(preferredPkg)
        val pb = controller?.playbackState
        val actions = pb?.actions ?: 0L
        if (controller != null && pb != null) {
            val playing = pb.state == android.media.session.PlaybackState.STATE_PLAYING
            val canPause = actions and (
                android.media.session.PlaybackState.ACTION_PAUSE or
                    android.media.session.PlaybackState.ACTION_PLAY_PAUSE
                ) != 0L
            val canPlay = actions and (
                android.media.session.PlaybackState.ACTION_PLAY or
                    android.media.session.PlaybackState.ACTION_PLAY_PAUSE
                ) != 0L
            if (playing && canPause) {
                controller.transportControls.pause()
                return
            } else if (!playing && canPlay) {
                controller.transportControls.play()
                return
            }
        }
        if (RemoteAccessibilityService.instance?.performGlobalKey("PLAY_PAUSE") == true) return
        dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
    }

    private fun handleMediaNext() {
        val session = playerManager.currentSession.value
        if (session != null) {
            session.nextEpisode?.let { _nextEpisodeRequests.tryEmit(it) }
            return
        }
        val preferredPkg = RemoteAccessibilityService.instance?.activePackageName()
        val controller = RemoteMediaListenerService.instance?.getActiveController(preferredPkg)
        val actions = controller?.playbackState?.actions ?: 0L
        if (controller != null && (actions and android.media.session.PlaybackState.ACTION_SKIP_TO_NEXT) != 0L) {
            controller.transportControls.skipToNext()
        } else {
            dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
        }
    }

    private fun handleMediaPrevious() {
        val session = playerManager.currentSession.value
        if (session != null) {
            scope.launch(Dispatchers.Main) {
                if (playerManager.positionState.value.currentPositionMs > 5_000L) {
                    playerManager.seekTo(0L)
                } else {
                    playerManager.seekBy(-30_000L)
                }
            }
            return
        }
        val preferredPkg = RemoteAccessibilityService.instance?.activePackageName()
        val controller = RemoteMediaListenerService.instance?.getActiveController(preferredPkg)
        val actions = controller?.playbackState?.actions ?: 0L
        if (controller != null && (actions and android.media.session.PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0L) {
            controller.transportControls.skipToPrevious()
        } else {
            dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        }
    }

    private fun handleSeekDelta(deltaMs: Long) {
        seek(positionMs = null, deltaMs = deltaMs)
    }

    private fun dispatchMediaKey(keyCode: Int) {
        val now = SystemClock.uptimeMillis()
        audioManager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
        audioManager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
    }

    private fun launchHome() {
        val intent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }

    fun getLocalIpAddress(): String? {
        return runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }
                .firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
                ?.hostAddress
        }.getOrNull()
    }

    fun getAppIconPng(packageName: String): ByteArray? {
        iconCache.get(packageName)?.let { return it }
        return runCatching {
            val drawable = context.packageManager.getApplicationIcon(packageName)
            val size = 96
            val bitmap = if (drawable is BitmapDrawable && drawable.bitmap != null) {
                Bitmap.createScaledBitmap(drawable.bitmap, size, size, true)
            } else {
                Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also { bmp ->
                    val canvas = Canvas(bmp)
                    drawable.setBounds(0, 0, size, size)
                    drawable.draw(canvas)
                }
            }
            ByteArrayOutputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 90, out)
                out.toByteArray()
            }.also { bytes ->
                iconCache.put(packageName, bytes)
            }
        }.getOrNull()
    }

    private fun loadInstalledApps(): List<RemoteAppInfo> {
        val pm = context.packageManager
        val selfPkg = context.packageName
        val hidden = if (preferences.showHiddenApps) emptySet() else preferences.hiddenPackages
        val seen = linkedMapOf<String, RemoteAppInfo>()
        listOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER).forEach { cat ->
            val intent = Intent(Intent.ACTION_MAIN).addCategory(cat)
            pm.queryIntentActivities(intent, 0).forEach { ri ->
                val pkg = ri.activityInfo?.packageName ?: return@forEach
                if (pkg != selfPkg && pkg !in hidden && !seen.containsKey(pkg)) {
                    val label = ri.loadLabel(pm).toString().ifBlank { pkg }
                    seen[pkg] = RemoteAppInfo(pkg, label)
                }
            }
        }
        return seen.values.sortedBy { it.label.lowercase() }
    }

    companion object {
        const val DEFAULT_PORT = 5400
        const val REMOTE_LOCATOR_PKG = "com.nvidia.remotelocator"
        private const val ACTION_VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"
        private const val ACTION_STREAM_MUTE_CHANGED = "android.media.STREAM_MUTE_CHANGED_ACTION"
        private const val POSITION_JUMP_THRESHOLD_MS = 2_500L
        private const val PROGRESS_SYNC_INTERVAL_MS = 10_000L
        private const val NEXT_EPISODE_DEDUPE_MS = 3_000L
    }
}
