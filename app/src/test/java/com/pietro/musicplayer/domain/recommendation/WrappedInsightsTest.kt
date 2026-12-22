package com.pietro.musicplayer.domain.recommendation

import com.pietro.musicplayer.domain.metadata.GenreNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class WrappedInsightsTest {

    private fun timestampAt(year: Int, month: Int, day: Int, hour: Int = 14): Long =
        Calendar.getInstance().apply {
            set(year, month, day, hour, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    @Test
    fun `computeLongestStreakDays handles month boundaries and duplicate days`() {
        val timestamps = listOf(
            timestampAt(2026, Calendar.NOVEMBER, 29, 10),
            timestampAt(2026, Calendar.NOVEMBER, 29, 22), // stesso giorno
            timestampAt(2026, Calendar.NOVEMBER, 30, 15),
            timestampAt(2026, Calendar.DECEMBER, 1, 9),
            timestampAt(2026, Calendar.DECEMBER, 2, 20),
            // buco di 2 giorni
            timestampAt(2026, Calendar.DECEMBER, 5, 11),
            timestampAt(2026, Calendar.DECEMBER, 6, 12)
        )
        assertEquals(4, RecommendationEngine.computeLongestStreakDays(timestamps))
        assertEquals(0, RecommendationEngine.computeLongestStreakDays(emptyList()))
    }

    @Test
    fun `computeWeekdayDistribution finds dominant weekday and normalizes ratios`() {
        // 2026-12-04 è Venerdì, 2026-12-05 è Sabato
        val timestamps = listOf(
            timestampAt(2026, Calendar.DECEMBER, 4, 10),
            timestampAt(2026, Calendar.DECEMBER, 4, 18),
            timestampAt(2026, Calendar.DECEMBER, 4, 21),
            timestampAt(2026, Calendar.DECEMBER, 5, 15)
        )
        val (favDay, distribution) = RecommendationEngine.computeWeekdayDistribution(timestamps)
        assertEquals("Venerdì", favDay)
        assertEquals(7, distribution.size)
        val friday = distribution.first { it.shortLabel == "Ven" }
        val saturday = distribution.first { it.shortLabel == "Sab" }
        assertEquals(3, friday.playCount)
        assertEquals(1.0f, friday.ratio, 0.001f)
        assertEquals(1, saturday.playCount)
        assertEquals(1f / 3f, saturday.ratio, 0.01f)
    }

    @Test
    fun `computeTimeOfDayDistribution identifies night owls and peak hour`() {
        val timestamps = listOf(
            timestampAt(2026, Calendar.DECEMBER, 1, 23),
            timestampAt(2026, Calendar.DECEMBER, 2, 23),
            timestampAt(2026, Calendar.DECEMBER, 3, 1),
            timestampAt(2026, Calendar.DECEMBER, 3, 15)
        )
        val (slots, peakHour, peakPair) = RecommendationEngine.computeTimeOfDayDistribution(timestamps)
        assertEquals(4, slots.size)
        assertEquals(23, peakHour)
        assertEquals("Nottambulo della Musica", peakPair.first)
        val nightSlot = slots.first { it.label == "Notte" }
        assertEquals(0.75f, nightSlot.percentage, 0.01f)
    }

    @Test
    fun `computeDiversityScore rewards varied artists and genres over single-track loops`() {
        val lowDiversity = RecommendationEngine.computeDiversityScore(
            totalPlays = 20,
            uniqueSongs = 1,
            uniqueArtists = 1,
            genrePercentages = listOf(1.0f)
        )
        val highDiversity = RecommendationEngine.computeDiversityScore(
            totalPlays = 20,
            uniqueSongs = 18,
            uniqueArtists = 14,
            genrePercentages = listOf(0.25f, 0.25f, 0.25f, 0.25f)
        )
        assertTrue("Expected highDiversity ($highDiversity) > lowDiversity ($lowDiversity)", highDiversity > lowDiversity)
        assertTrue(highDiversity >= 75)
        assertEquals(0, RecommendationEngine.computeDiversityScore(0, 0, 0, emptyList()))
    }

    @Test
    fun `computeMusicAura and computeMusicalEra and funTimeComparison produce cohesive insights`() {
        val (auraLabel, auraColors) = RecommendationEngine.computeMusicAura(
            topGenres = listOf(GenreNormalizer.ELETTRONICA),
            peakHour = 23
        )
        assertEquals("Neon Sintetico", auraLabel)
        assertTrue(auraColors.size >= 2)

        val (avgYear, decade, eraBadge) = RecommendationEngine.computeMusicalEra(
            listOf(1994, 1995, 1998, 2002)
        )
        assertEquals(1997, avgYear)
        assertEquals("Anni 1990", decade)
        assertEquals("Nostalgico '90", eraBadge)

        val (emptyYear, emptyDecade, emptyBadge) = RecommendationEngine.computeMusicalEra(emptyList())
        assertNull(emptyYear)
        assertNull(emptyDecade)
        assertEquals("Esploratore Senza Tempo", emptyBadge)

        assertTrue(RecommendationEngine.computeFunTimeComparison(250L).contains("film"))
        assertTrue(RecommendationEngine.computeFunTimeComparison(1_600L).contains("giorni"))
    }

    @Test
    fun `buildLivePreviewAvailability computes expected month year and all-time bounds`() {
        val nowMs = timestampAt(2026, Calendar.DECEMBER, 22, 18)

        val monthPreview = RecommendationEngine.buildLivePreviewAvailability(
            range = StatsPreviewRange.CURRENT_MONTH,
            nowMs = nowMs
        )
        assertEquals(StatsPreviewRange.CURRENT_MONTH, monthPreview.range)
        assertEquals(timestampAt(2026, Calendar.DECEMBER, 1, 0), monthPreview.fromTimestamp)
        assertEquals(nowMs, monthPreview.toTimestamp)
        assertTrue(monthPreview.title.contains("Dicembre"))

        val yearPreview = RecommendationEngine.buildLivePreviewAvailability(
            range = StatsPreviewRange.CURRENT_YEAR,
            nowMs = nowMs
        )
        assertEquals(StatsPreviewRange.CURRENT_YEAR, yearPreview.range)
        assertEquals(timestampAt(2026, Calendar.JANUARY, 1, 0), yearPreview.fromTimestamp)
        assertEquals(nowMs, yearPreview.toTimestamp)
        assertTrue(yearPreview.title.contains("2026"))

        val allTimePreview = RecommendationEngine.buildLivePreviewAvailability(
            range = StatsPreviewRange.ALL_TIME,
            nowMs = nowMs
        )
        assertEquals(StatsPreviewRange.ALL_TIME, allTimePreview.range)
        assertEquals(0L, allTimePreview.fromTimestamp)
        assertEquals(nowMs, allTimePreview.toTimestamp)
    }
}
