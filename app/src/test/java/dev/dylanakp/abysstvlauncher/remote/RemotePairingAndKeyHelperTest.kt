package dev.dylanakp.abysstvlauncher.remote

import android.view.KeyEvent
import dev.dylanakp.abysstvlauncher.model.MediaCategory
import dev.dylanakp.abysstvlauncher.model.MediaItem
import dev.dylanakp.abysstvlauncher.model.SeriesEpisode
import dev.dylanakp.abysstvlauncher.model.SkipSegment
import dev.dylanakp.abysstvlauncher.model.SkipSegmentType
import dev.dylanakp.abysstvlauncher.model.activeAt
import dev.dylanakp.abysstvlauncher.ui.player.PlayerSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemotePairingAndKeyHelperTest {

    @Test
    fun pair_withValidPin_issuesTokenAndTruncatesDeviceName() {
        val longName = "A".repeat(48)
        val outcome = RemotePairingAndKeyHelper.pair(
            expectedPin = "123456",
            pairedTokens = emptySet(),
            pin = " 123456 ",
            token = null,
            deviceName = longName,
            tokenGenerator = { "tok123" }
        )

        assertNotNull(outcome)
        assertEquals("tok123", outcome!!.response.token)
        assertEquals(32, outcome.response.deviceName.length)
        assertTrue(outcome.updatedTokens.contains("tok123|${"A".repeat(32)}"))
    }

    @Test
    fun pair_withInvalidPinAndInvalidToken_returnsNull() {
        val outcome = RemotePairingAndKeyHelper.pair(
            expectedPin = "123456",
            pairedTokens = setOf("existing|Pixel"),
            pin = "000000",
            token = "wrong",
            deviceName = "Phone"
        )
        assertNull(outcome)
    }

    @Test
    fun pair_withValidExistingToken_reusesTokenWithoutMutatingSet() {
        val existing = setOf("existing|Pixel")
        val outcome = RemotePairingAndKeyHelper.pair(
            expectedPin = "123456",
            pairedTokens = existing,
            pin = null,
            token = "existing",
            deviceName = "  "
        )

        assertNotNull(outcome)
        assertEquals("existing", outcome!!.response.token)
        assertEquals("Phone", outcome.response.deviceName)
        assertEquals(existing, outcome.updatedTokens)
    }

    @Test
    fun isTokenValid_matchesTokenPrefixBeforePipe() {
        val tokens = setOf("abc123|LivingRoomPhone", "def456|Tablet")
        assertTrue(RemotePairingAndKeyHelper.isTokenValid(tokens, "abc123"))
        assertFalse(RemotePairingAndKeyHelper.isTokenValid(tokens, "LivingRoomPhone"))
        assertFalse(RemotePairingAndKeyHelper.isTokenValid(tokens, ""))
        assertFalse(RemotePairingAndKeyHelper.isTokenValid(tokens, null))
    }

    @Test
    fun resolveKeyCode_mapsKnownKeysCaseInsensitively() {
        assertEquals(KeyEvent.KEYCODE_DPAD_UP, RemotePairingAndKeyHelper.resolveKeyCode("dpad_up"))
        assertEquals(KeyEvent.KEYCODE_DPAD_CENTER, RemotePairingAndKeyHelper.resolveKeyCode("OK"))
        assertEquals(KeyEvent.KEYCODE_BACK, RemotePairingAndKeyHelper.resolveKeyCode("BACK"))
        assertNull(RemotePairingAndKeyHelper.resolveKeyCode("UNKNOWN_KEY"))
    }

    @Test
    fun activeAt_matchesHalfOpenBoundsAndOpenEndedSegments() {
        val segments = listOf(
            SkipSegment(SkipSegmentType.RECAP, startMs = 0L, endMs = 30_000L),
            SkipSegment(SkipSegmentType.INTRO, startMs = 30_000L, endMs = 90_000L),
            SkipSegment(SkipSegmentType.CREDITS, startMs = 1_200_000L, endMs = null)
        )

        assertEquals(SkipSegmentType.RECAP, segments.activeAt(0L, 1_300_000L)?.type)
        assertEquals(SkipSegmentType.INTRO, segments.activeAt(30_000L, 1_300_000L)?.type)
        assertNull(segments.activeAt(90_000L, 1_300_000L))
        assertEquals(SkipSegmentType.CREDITS, segments.activeAt(1_250_000L, 1_300_000L)?.type)
        assertNull(segments.activeAt(1_300_000L, 1_300_000L))
        assertEquals(SkipSegmentType.CREDITS, segments.activeAt(1_250_000L, 0L)?.type)
    }

    @Test
    fun resolveSkipAction_seeksToSegmentEndForIntroRecapPreview() {
        val session = testSession(
            segments = listOf(
                SkipSegment(SkipSegmentType.RECAP, startMs = 0L, endMs = 45_000L),
                SkipSegment(SkipSegmentType.INTRO, startMs = 45_000L, endMs = 135_000L),
                SkipSegment(SkipSegmentType.PREVIEW, startMs = 2_300_000L, endMs = 2_400_000L)
            )
        )

        assertEquals(
            RemotePairingAndKeyHelper.SkipAction.SeekTo(45_000L),
            RemotePairingAndKeyHelper.resolveSkipAction(session, positionMs = 12_000L, durationMs = 2_400_000L)
        )
        assertEquals(
            RemotePairingAndKeyHelper.SkipAction.SeekTo(135_000L),
            RemotePairingAndKeyHelper.resolveSkipAction(
                session = session,
                positionMs = 60_000L,
                durationMs = 2_400_000L,
                expectedType = "intro",
                expectedStartMs = 45_000L
            )
        )
        assertEquals(
            RemotePairingAndKeyHelper.SkipAction.SeekTo(2_400_000L),
            RemotePairingAndKeyHelper.resolveSkipAction(session, positionMs = 2_350_000L, durationMs = 2_400_000L)
        )
    }

    @Test
    fun resolveSkipAction_handlesCreditsWithAndWithoutNextEpisode() {
        val nextEp = SeriesEpisode(
            id = "ep2",
            seriesId = "s1",
            seasonNumber = 1,
            episodeNumber = 2,
            title = "Episode 2",
            streamUrl = "http://example/ep2.mkv"
        )

        val openCreditsWithNext = testSession(
            segments = listOf(SkipSegment(SkipSegmentType.CREDITS, startMs = 2_100_000L, endMs = null)),
            nextEpisode = nextEp
        )
        assertEquals(
            RemotePairingAndKeyHelper.SkipAction.PlayNextEpisode(nextEp),
            RemotePairingAndKeyHelper.resolveSkipAction(openCreditsWithNext, positionMs = 2_150_000L, durationMs = 2_400_000L)
        )

        val boundedCreditsAtEndWithNext = testSession(
            segments = listOf(SkipSegment(SkipSegmentType.CREDITS, startMs = 2_100_000L, endMs = 2_398_000L)),
            nextEpisode = nextEp
        )
        assertEquals(
            RemotePairingAndKeyHelper.SkipAction.PlayNextEpisode(nextEp),
            RemotePairingAndKeyHelper.resolveSkipAction(boundedCreditsAtEndWithNext, positionMs = 2_150_000L, durationMs = 2_400_000L)
        )

        val boundedCreditsWithPostCreditScene = testSession(
            segments = listOf(SkipSegment(SkipSegmentType.CREDITS, startMs = 2_100_000L, endMs = 2_320_000L)),
            nextEpisode = nextEp
        )
        assertEquals(
            RemotePairingAndKeyHelper.SkipAction.SeekTo(2_320_000L),
            RemotePairingAndKeyHelper.resolveSkipAction(boundedCreditsWithPostCreditScene, positionMs = 2_150_000L, durationMs = 2_400_000L)
        )

        val openCreditsNoNext = testSession(
            segments = listOf(SkipSegment(SkipSegmentType.CREDITS, startMs = 2_100_000L, endMs = null)),
            nextEpisode = null
        )
        assertEquals(
            RemotePairingAndKeyHelper.SkipAction.SeekTo(2_400_000L),
            RemotePairingAndKeyHelper.resolveSkipAction(openCreditsNoNext, positionMs = 2_150_000L, durationMs = 2_400_000L)
        )
        assertNull(
            RemotePairingAndKeyHelper.resolveSkipAction(openCreditsNoNext, positionMs = 2_150_000L, durationMs = 0L)
        )
    }

    @Test
    fun resolveSkipAction_rejectsMismatchedExpectedSegmentOrInactivePosition() {
        val session = testSession(
            segments = listOf(
                SkipSegment(SkipSegmentType.RECAP, startMs = 0L, endMs = 45_000L),
                SkipSegment(SkipSegmentType.INTRO, startMs = 45_000L, endMs = 135_000L)
            )
        )

        assertNull(RemotePairingAndKeyHelper.resolveSkipAction(null, 50_000L, 2_400_000L))
        assertNull(RemotePairingAndKeyHelper.resolveSkipAction(session, 200_000L, 2_400_000L))
        assertNull(
            RemotePairingAndKeyHelper.resolveSkipAction(
                session = session,
                positionMs = 50_000L,
                durationMs = 2_400_000L,
                expectedType = "RECAP",
                expectedStartMs = 0L
            )
        )
        assertNull(
            RemotePairingAndKeyHelper.resolveSkipAction(
                session = session,
                positionMs = 50_000L,
                durationMs = 2_400_000L,
                expectedType = "INTRO",
                expectedStartMs = 10_000L
            )
        )
    }

    @Test
    fun rankFocusCandidates_prefersAlignedRowOrColumnAndSkipsEnclosingParent() {
        val current = RemotePairingAndKeyHelper.FocusRect(0, 100, 200, 220)
        val candidates = listOf(
            RemotePairingAndKeyHelper.FocusRect(0, 0, 1920, 1080), // 0: enclosing root container
            RemotePairingAndKeyHelper.FocusRect(220, 100, 420, 220), // 1: same row right
            RemotePairingAndKeyHelper.FocusRect(440, 100, 640, 220), // 2: same row farther right
            RemotePairingAndKeyHelper.FocusRect(120, 260, 320, 380), // 3: row below, slightly right
            RemotePairingAndKeyHelper.FocusRect(10, 260, 210, 380) // 4: row below, directly aligned
        )

        val right = RemotePairingAndKeyHelper.rankFocusCandidates(
            current = current,
            candidates = candidates,
            direction = RemotePairingAndKeyHelper.NavDirection.RIGHT
        )
        assertEquals(listOf(1, 2), right.aligned)
        assertEquals(listOf(3), right.unaligned)

        val down = RemotePairingAndKeyHelper.rankFocusCandidates(
            current = current,
            candidates = candidates,
            direction = RemotePairingAndKeyHelper.NavDirection.DOWN
        )
        assertEquals(listOf(4, 3), down.aligned)
        assertTrue(down.unaligned.isEmpty())
    }

    @Test
    fun extrapolatePlaybackPositionMs_advancesOnlyWhilePlayingAndClampsToDuration() {
        assertEquals(
            75_000L,
            RemotePairingAndKeyHelper.extrapolatePlaybackPositionMs(
                basePositionMs = 60_000L,
                lastPositionUpdateTimeMs = 10_000L,
                nowElapsedMs = 25_000L,
                playbackSpeed = 1f,
                isPlaying = true,
                durationMs = 300_000L
            )
        )
        assertEquals(
            90_000L,
            RemotePairingAndKeyHelper.extrapolatePlaybackPositionMs(
                basePositionMs = 60_000L,
                lastPositionUpdateTimeMs = 10_000L,
                nowElapsedMs = 25_000L,
                playbackSpeed = 2f,
                isPlaying = true,
                durationMs = 300_000L
            )
        )
        assertEquals(
            60_000L,
            RemotePairingAndKeyHelper.extrapolatePlaybackPositionMs(
                basePositionMs = 60_000L,
                lastPositionUpdateTimeMs = 10_000L,
                nowElapsedMs = 25_000L,
                playbackSpeed = 1f,
                isPlaying = false,
                durationMs = 300_000L
            )
        )
        assertEquals(
            120_000L,
            RemotePairingAndKeyHelper.extrapolatePlaybackPositionMs(
                basePositionMs = 100_000L,
                lastPositionUpdateTimeMs = 10_000L,
                nowElapsedMs = 50_000L,
                playbackSpeed = 1f,
                isPlaying = true,
                durationMs = 120_000L
            )
        )
    }

    @Test
    fun resolvePowerAction_handlesToggleWakeSleepAndDialog() {
        assertEquals(
            RemotePairingAndKeyHelper.PowerAction.SLEEP,
            RemotePairingAndKeyHelper.resolvePowerAction("TOGGLE", isScreenOn = true, isDreaming = false)
        )
        assertEquals(
            RemotePairingAndKeyHelper.PowerAction.WAKE,
            RemotePairingAndKeyHelper.resolvePowerAction("TOGGLE", isScreenOn = false, isDreaming = false)
        )
        assertEquals(
            RemotePairingAndKeyHelper.PowerAction.WAKE,
            RemotePairingAndKeyHelper.resolvePowerAction("TOGGLE", isScreenOn = true, isDreaming = true)
        )
        assertEquals(
            RemotePairingAndKeyHelper.PowerAction.WAKE,
            RemotePairingAndKeyHelper.resolvePowerAction("wake", isScreenOn = true, isDreaming = false)
        )
        assertEquals(
            RemotePairingAndKeyHelper.PowerAction.SLEEP,
            RemotePairingAndKeyHelper.resolvePowerAction("off", isScreenOn = false, isDreaming = false)
        )
        assertEquals(
            RemotePairingAndKeyHelper.PowerAction.DIALOG,
            RemotePairingAndKeyHelper.resolvePowerAction("DIALOG", isScreenOn = true, isDreaming = false)
        )
    }

    private fun testSession(
        segments: List<SkipSegment>,
        nextEpisode: SeriesEpisode? = null
    ): PlayerSession = PlayerSession(
        mediaItem = MediaItem(
            id = "ep1",
            title = "Test Show",
            category = MediaCategory.SERIES,
            streamUrl = "http://example/ep1.mkv"
        ),
        streamUrl = "http://example/ep1.mkv",
        title = "Test Show — S01E01",
        nextEpisode = nextEpisode,
        skipSegments = segments
    )
}
