package dev.dylanakp.abysstvlauncher.remote

import android.view.KeyEvent
import dev.dylanakp.abysstvlauncher.model.SeriesEpisode
import dev.dylanakp.abysstvlauncher.model.SkipSegment
import dev.dylanakp.abysstvlauncher.model.SkipSegmentType
import dev.dylanakp.abysstvlauncher.model.activeAt
import dev.dylanakp.abysstvlauncher.ui.player.PlayerSession
import java.security.MessageDigest
import java.security.SecureRandom

internal object RemotePairingAndKeyHelper {

    sealed interface SkipAction {
        data class SeekTo(val positionMs: Long) : SkipAction
        data class PlayNextEpisode(val episode: SeriesEpisode) : SkipAction
    }

    data class FocusRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width: Int get() = (right - left).coerceAtLeast(0)
        val height: Int get() = (bottom - top).coerceAtLeast(0)
        val centerX: Int get() = left + width / 2
        val centerY: Int get() = top + height / 2
        val isEmpty: Boolean get() = width <= 0 || height <= 0
    }

    enum class NavDirection { UP, DOWN, LEFT, RIGHT }

    enum class PowerAction { WAKE, SLEEP, DIALOG }

    data class RankedFocusCandidates(
        val aligned: List<Int>,
        val unaligned: List<Int>
    )

    private val secureRandom = SecureRandom()

    const val PIN_TTL_MS = 15 * 60 * 1000L
    const val MAX_PAIR_FAILURES = 5

    fun generatePin(): String = (100000 + secureRandom.nextInt(900000)).toString()

    fun generateToken(): String = ByteArray(32)
        .also { secureRandom.nextBytes(it) }
        .joinToString("") { "%02x".format(it) }

    private fun constantTimeEquals(a: String, b: String): Boolean =
        MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

    val KEY_MAP: Map<String, Int> = mapOf(
        "DPAD_UP" to KeyEvent.KEYCODE_DPAD_UP,
        "DPAD_DOWN" to KeyEvent.KEYCODE_DPAD_DOWN,
        "DPAD_LEFT" to KeyEvent.KEYCODE_DPAD_LEFT,
        "DPAD_RIGHT" to KeyEvent.KEYCODE_DPAD_RIGHT,
        "DPAD_CENTER" to KeyEvent.KEYCODE_DPAD_CENTER,
        "OK" to KeyEvent.KEYCODE_DPAD_CENTER,
        "ENTER" to KeyEvent.KEYCODE_ENTER,
        "BACK" to KeyEvent.KEYCODE_BACK,
        "MENU" to KeyEvent.KEYCODE_MENU,
        "DEL" to KeyEvent.KEYCODE_DEL
    )

    fun resolveKeyCode(key: String): Int? = KEY_MAP[key.uppercase()]

    fun toRemoteSkipSegment(segment: SkipSegment): RemoteSkipSegment = RemoteSkipSegment(
        type = segment.type.name,
        startMs = segment.startMs,
        endMs = segment.endMs
    )

    fun resolveSkipAction(
        session: PlayerSession?,
        positionMs: Long,
        durationMs: Long,
        expectedType: String? = null,
        expectedStartMs: Long? = null
    ): SkipAction? {
        if (session == null) return null
        val active = session.skipSegments.activeAt(positionMs, durationMs) ?: return null
        if (!expectedType.isNullOrBlank() && !active.type.name.equals(expectedType.trim(), ignoreCase = true)) {
            return null
        }
        if (expectedStartMs != null && active.startMs != expectedStartMs) {
            return null
        }
        val endMs = active.endMs
        val isEndOfEpisodeCredits = active.type == SkipSegmentType.CREDITS &&
            session.nextEpisode != null &&
            (endMs == null || (durationMs > 0L && endMs >= durationMs - 5_000L))
        if (isEndOfEpisodeCredits) {
            return SkipAction.PlayNextEpisode(session.nextEpisode)
        }
        val target = when {
            endMs != null && durationMs > 0L -> endMs.coerceIn(0L, durationMs)
            endMs != null -> endMs.coerceAtLeast(0L)
            durationMs > 0L -> durationMs
            else -> return null
        }
        return SkipAction.SeekTo(target)
    }

    fun rankFocusCandidates(
        current: FocusRect,
        candidates: List<FocusRect>,
        direction: NavDirection
    ): RankedFocusCandidates {
        if (current.isEmpty || candidates.isEmpty()) {
            return RankedFocusCandidates(emptyList(), emptyList())
        }
        val alignedScored = mutableListOf<Pair<Int, Long>>()
        val unalignedScored = mutableListOf<Pair<Int, Long>>()

        candidates.forEachIndexed { idx, cand ->
            if (cand.isEmpty || cand == current) return@forEachIndexed
            val enclosesCurrent = cand.left <= current.left &&
                cand.top <= current.top &&
                cand.right >= current.right &&
                cand.bottom >= current.bottom
            if (enclosesCurrent) return@forEachIndexed

            val inDirection = when (direction) {
                NavDirection.LEFT -> cand.centerX < current.centerX && cand.left < current.left
                NavDirection.RIGHT -> cand.centerX > current.centerX && cand.right > current.right
                NavDirection.UP -> cand.centerY < current.centerY && cand.top < current.top
                NavDirection.DOWN -> cand.centerY > current.centerY && cand.bottom > current.bottom
            }
            if (!inDirection) return@forEachIndexed

            val major: Long
            val minor: Long
            val aligned: Boolean
            val pastCenterEdge: Boolean
            when (direction) {
                NavDirection.LEFT -> {
                    val gap = (current.left - cand.right).coerceAtLeast(0)
                    major = (if (gap > 0) gap else (current.centerX - cand.centerX).coerceAtLeast(1)).toLong()
                    minor = kotlin.math.abs(cand.centerY - current.centerY).toLong()
                    aligned = cand.bottom > current.top && cand.top < current.bottom
                    pastCenterEdge = cand.right <= current.centerX
                }
                NavDirection.RIGHT -> {
                    val gap = (cand.left - current.right).coerceAtLeast(0)
                    major = (if (gap > 0) gap else (cand.centerX - current.centerX).coerceAtLeast(1)).toLong()
                    minor = kotlin.math.abs(cand.centerY - current.centerY).toLong()
                    aligned = cand.bottom > current.top && cand.top < current.bottom
                    pastCenterEdge = cand.left >= current.centerX
                }
                NavDirection.UP -> {
                    val gap = (current.top - cand.bottom).coerceAtLeast(0)
                    major = (if (gap > 0) gap else (current.centerY - cand.centerY).coerceAtLeast(1)).toLong()
                    minor = kotlin.math.abs(cand.centerX - current.centerX).toLong()
                    aligned = cand.right > current.left && cand.left < current.right
                    pastCenterEdge = cand.bottom <= current.centerY
                }
                NavDirection.DOWN -> {
                    val gap = (cand.top - current.bottom).coerceAtLeast(0)
                    major = (if (gap > 0) gap else (cand.centerY - current.centerY).coerceAtLeast(1)).toLong()
                    minor = kotlin.math.abs(cand.centerX - current.centerX).toLong()
                    aligned = cand.right > current.left && cand.left < current.right
                    pastCenterEdge = cand.top >= current.centerY
                }
            }

            if (!aligned && !pastCenterEdge) return@forEachIndexed

            val score = major * major + 4L * minor * minor
            if (aligned) alignedScored.add(idx to score) else unalignedScored.add(idx to score)
        }

        return RankedFocusCandidates(
            aligned = alignedScored.sortedBy { it.second }.map { it.first },
            unaligned = unalignedScored.sortedBy { it.second }.map { it.first }
        )
    }

    fun extrapolatePlaybackPositionMs(
        basePositionMs: Long,
        lastPositionUpdateTimeMs: Long,
        nowElapsedMs: Long,
        playbackSpeed: Float,
        isPlaying: Boolean,
        durationMs: Long = 0L
    ): Long {
        val base = basePositionMs.coerceAtLeast(0L)
        val computed = if (isPlaying && lastPositionUpdateTimeMs > 0L) {
            val elapsed = (nowElapsedMs - lastPositionUpdateTimeMs).coerceAtLeast(0L)
            val speed = if (playbackSpeed.isFinite() && playbackSpeed > 0f) playbackSpeed else 1f
            (base + (elapsed * speed).toLong()).coerceAtLeast(0L)
        } else {
            base
        }
        return if (durationMs > 0L) computed.coerceAtMost(durationMs) else computed
    }

    fun resolvePowerAction(
        requestedAction: String?,
        isScreenOn: Boolean,
        isDreaming: Boolean
    ): PowerAction = when (requestedAction?.trim()?.uppercase().orEmpty()) {
        "WAKE", "ON" -> PowerAction.WAKE
        "SLEEP", "OFF" -> PowerAction.SLEEP
        "DIALOG", "MENU" -> PowerAction.DIALOG
        else -> if (!isScreenOn || isDreaming) PowerAction.WAKE else PowerAction.SLEEP
    }

    fun isTokenValid(pairedTokens: Set<String>, token: String?): Boolean {
        if (token.isNullOrBlank()) return false
        var matched = false
        for (entry in pairedTokens) {
            if (constantTimeEquals(entry.substringBefore("|"), token)) {
                matched = true
            }
        }
        return matched
    }

    data class PairingOutcome(
        val response: PairResponse,
        val updatedTokens: Set<String>
    )

    fun pair(
        expectedPin: String,
        pairedTokens: Set<String>,
        pin: String?,
        token: String?,
        deviceName: String?,
        tokenGenerator: () -> String = ::generateToken
    ): PairingOutcome? {
        val cleanPin = pin?.trim().orEmpty()
        val validPin = cleanPin.isNotEmpty() && constantTimeEquals(cleanPin, expectedPin)
        val validExisting = !token.isNullOrBlank() && isTokenValid(pairedTokens, token)
        if (!validPin && !validExisting) return null

        val issued = if (validExisting) token else tokenGenerator()
        val label = deviceName?.trim()?.take(32)?.ifBlank { "Phone" } ?: "Phone"
        val updated = if (!validExisting) {
            pairedTokens.toMutableSet().apply { add("$issued|$label") }
        } else {
            pairedTokens
        }
        return PairingOutcome(
            response = PairResponse(token = issued, deviceName = label),
            updatedTokens = updated
        )
    }
}
