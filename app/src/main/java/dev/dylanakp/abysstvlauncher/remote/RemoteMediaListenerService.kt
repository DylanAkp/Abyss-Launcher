package dev.dylanakp.abysstvlauncher.remote

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ExternalMediaSnapshot(
    val isPlaying: Boolean,
    val title: String,
    val subtitle: String,
    val sourceApp: String,
    val positionMs: Long,
    val durationMs: Long,
    val lastPositionUpdateTimeMs: Long = 0L,
    val playbackSpeed: Float = 1f
)

class RemoteMediaListenerService : NotificationListenerService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var sessionManager: MediaSessionManager? = null
    private val trackedControllers = linkedMapOf<MediaSession.Token, Pair<MediaController, MediaController.Callback>>()
    private val appLabelCache = mutableMapOf<String, String>()

    @Volatile
    private var activeControllersSnapshot: List<MediaController> = emptyList()

    private val activeSessionsListener =
        MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
            updateFromControllers(controllers.orEmpty())
        }

    fun onForegroundPackageChanged() {
        mainHandler.post { publishBestController() }
    }

    fun getActiveController(preferredPackage: String? = null): MediaController? {
        val component = ComponentName(this, RemoteMediaListenerService::class.java)
        val live = runCatching { sessionManager?.getActiveSessions(component) }.getOrNull()
        val candidates = (live ?: activeControllersSnapshot).filter { it.packageName != packageName }
        return selectBestController(candidates, preferredPackage)
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        _isConnected.value = true
        sessionManager = getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
        val component = ComponentName(this, RemoteMediaListenerService::class.java)
        runCatching {
            sessionManager?.addOnActiveSessionsChangedListener(activeSessionsListener, component, mainHandler)
            updateFromControllers(sessionManager?.getActiveSessions(component).orEmpty())
        }
    }

    override fun onListenerDisconnected() {
        runCatching { sessionManager?.removeOnActiveSessionsChangedListener(activeSessionsListener) }
        clearTrackedControllers()
        _externalMedia.value = null
        if (instance === this) {
            instance = null
            _isConnected.value = false
        }
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        runCatching { sessionManager?.removeOnActiveSessionsChangedListener(activeSessionsListener) }
        clearTrackedControllers()
        if (instance === this) {
            instance = null
            _isConnected.value = false
        }
        super.onDestroy()
    }

    private fun clearTrackedControllers() {
        trackedControllers.values.forEach { (controller, cb) ->
            runCatching { controller.unregisterCallback(cb) }
        }
        trackedControllers.clear()
        activeControllersSnapshot = emptyList()
    }

    private fun updateFromControllers(controllers: List<MediaController>) {
        val nonSelf = controllers.filter { it.packageName != packageName }
        val activeTokens = nonSelf.map { it.sessionToken }.toSet()

        val iterator = trackedControllers.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key !in activeTokens) {
                runCatching { entry.value.first.unregisterCallback(entry.value.second) }
                iterator.remove()
            }
        }

        nonSelf.forEach { controller ->
            if (!trackedControllers.containsKey(controller.sessionToken)) {
                val cb = object : MediaController.Callback() {
                    override fun onPlaybackStateChanged(state: PlaybackState?) {
                        publishBestController()
                    }

                    override fun onMetadataChanged(metadata: MediaMetadata?) {
                        publishBestController()
                    }

                    override fun onSessionDestroyed() {
                        trackedControllers.remove(controller.sessionToken)
                        activeControllersSnapshot = trackedControllers.values.map { it.first }
                        publishBestController()
                    }
                }
                runCatching { controller.registerCallback(cb, mainHandler) }
                trackedControllers[controller.sessionToken] = controller to cb
            }
        }

        activeControllersSnapshot = nonSelf
        publishBestController()
    }

    private fun publishBestController() {
        val preferredPkg = RemoteAccessibilityService.instance?.activePackageName()
        val chosen = selectBestController(activeControllersSnapshot, preferredPkg)
        if (chosen == null) {
            _externalMedia.value = null
            return
        }
        publishSnapshot(chosen)
    }

    private fun selectBestController(
        controllers: List<MediaController>,
        preferredPackage: String?
    ): MediaController? {
        if (controllers.isEmpty()) return null
        val pkg = preferredPackage?.takeIf { it.isNotBlank() }
        return controllers.firstOrNull {
            pkg != null && it.packageName == pkg && it.playbackState?.state in PLAYING_STATES
        } ?: controllers.firstOrNull {
            it.playbackState?.state in PLAYING_STATES
        } ?: controllers.firstOrNull {
            pkg != null && it.packageName == pkg && it.playbackState?.state == PlaybackState.STATE_PAUSED
        } ?: controllers.firstOrNull {
            it.playbackState?.state == PlaybackState.STATE_PAUSED
        } ?: controllers.firstOrNull {
            pkg != null && it.packageName == pkg
        } ?: controllers.firstOrNull()
    }

    private fun publishSnapshot(chosen: MediaController) {
        val meta = chosen.metadata
        val pb = chosen.playbackState
        val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            ?: ""
        if (title.isBlank()) {
            _externalMedia.value = null
            return
        }
        val subtitle = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM)
            ?: ""
        val duration = meta?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.coerceAtLeast(0L) ?: 0L
        val pos = pb?.position?.coerceAtLeast(0L) ?: 0L
        val playing = pb?.state == PlaybackState.STATE_PLAYING
        val lastUpdate = pb?.lastPositionUpdateTime ?: 0L
        val speed = pb?.playbackSpeed ?: 1f
        val pkg = chosen.packageName
        val appLabel = appLabelCache.getOrPut(pkg) {
            runCatching {
                val info = packageManager.getApplicationInfo(pkg, 0)
                packageManager.getApplicationLabel(info).toString()
            }.getOrDefault(pkg)
        }

        _externalMedia.value = ExternalMediaSnapshot(
            isPlaying = playing,
            title = title,
            subtitle = subtitle,
            sourceApp = appLabel,
            positionMs = pos,
            durationMs = duration,
            lastPositionUpdateTimeMs = lastUpdate,
            playbackSpeed = speed
        )
    }

    companion object {
        private val PLAYING_STATES = setOf(
            PlaybackState.STATE_PLAYING,
            PlaybackState.STATE_BUFFERING
        )

        @Volatile
        var instance: RemoteMediaListenerService? = null
            private set

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        private val _externalMedia = MutableStateFlow<ExternalMediaSnapshot?>(null)
        val externalMedia: StateFlow<ExternalMediaSnapshot?> = _externalMedia.asStateFlow()
    }
}
