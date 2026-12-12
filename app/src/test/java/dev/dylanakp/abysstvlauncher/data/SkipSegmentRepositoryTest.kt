package dev.dylanakp.abysstvlauncher.data

import dev.dylanakp.abysstvlauncher.model.SkipSegmentType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SkipSegmentRepositoryTest {

    @Test
    fun `parseTheIntroDbResponse parses sorted segments and handles null bounds`() {
        val response = TheIntroDbResponse(
            kind = "media",
            intro = listOf(TheIntroDbInterval(startMs = 15_000L, endMs = 95_000L)),
            recap = listOf(TheIntroDbInterval(startMs = null, endMs = 14_000L)),
            credits = listOf(TheIntroDbInterval(startMs = 1_380_000L, endMs = null)),
            preview = listOf(TheIntroDbInterval(startMs = 1_400_000L, endMs = 1_390_000L))
        )

        val segments = SkipSegmentRepository.parseTheIntroDbResponse(response)

        assertEquals(3, segments.size)
        assertEquals(SkipSegmentType.RECAP, segments[0].type)
        assertEquals(0L, segments[0].startMs)
        assertEquals(14_000L, segments[0].endMs)

        assertEquals(SkipSegmentType.INTRO, segments[1].type)
        assertEquals(15_000L, segments[1].startMs)
        assertEquals(95_000L, segments[1].endMs)

        assertEquals(SkipSegmentType.CREDITS, segments[2].type)
        assertEquals(1_380_000L, segments[2].startMs)
        assertNull(segments[2].endMs)
    }

    @Test
    fun `parseTheIntroDbResponse ignores non-media kind`() {
        val response = TheIntroDbResponse(
            kind = "versions",
            intro = listOf(TheIntroDbInterval(startMs = 1_000L, endMs = 10_000L))
        )

        val segments = SkipSegmentRepository.parseTheIntroDbResponse(response)
        assertEquals(0, segments.size)
    }

    @Test
    fun `parseChapterSegments maps intro and credits chapters to ms`() {
        val chapters = listOf(
            JfChapterDto(name = "Cold Open", startPositionTicks = 0L),
            JfChapterDto(name = "Intro", startPositionTicks = 600_000_000L),
            JfChapterDto(name = "Part 1", startPositionTicks = 1_500_000_000L),
            JfChapterDto(name = "End Credits", startPositionTicks = 13_000_000_000L)
        )

        val segments = SkipSegmentRepository.parseChapterSegments(chapters, runTimeTicks = 14_000_000_000L)

        assertEquals(2, segments.size)
        assertEquals(SkipSegmentType.INTRO, segments[0].type)
        assertEquals(60_000L, segments[0].startMs)
        assertEquals(150_000L, segments[0].endMs)

        assertEquals(SkipSegmentType.CREDITS, segments[1].type)
        assertEquals(1_300_000L, segments[1].startMs)
        assertEquals(1_400_000L, segments[1].endMs)
    }
}
