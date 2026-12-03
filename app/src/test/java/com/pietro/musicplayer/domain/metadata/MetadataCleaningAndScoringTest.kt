package com.pietro.musicplayer.domain.metadata

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MetadataCleaningAndScoringTest {

    @Test
    fun `clean strips youtube downloader noise and splits artist from title`() {
        val cleaned = LocalMetadataCleaner.clean(
            title = "01 - Daft Punk - Harder Better Faster Stronger (Official Video) [320kbps].mp3",
            artist = "<unknown>",
            album = "Downloads",
            genre = "electric/techno",
            year = 2001
        )

        assertEquals("Daft Punk", cleaned.artist)
        assertEquals("Harder Better Faster Stronger", cleaned.title)
        assertEquals(LocalMetadataCleaner.UNKNOWN_ALBUM, cleaned.album)
        assertEquals(GenreNormalizer.ELETTRONICA, cleaned.genre)
        assertEquals(2001, cleaned.year)
        assertTrue(cleaned.needsRemoteLookup)
    }

    @Test
    fun `clean flags complete canonical track as not needing remote lookup`() {
        val cleaned = LocalMetadataCleaner.clean(
            title = "Instant Crush",
            artist = "Daft Punk",
            album = "Random Access Memories",
            genre = "Electronic",
            year = 2013
        )

        assertEquals("Instant Crush", cleaned.title)
        assertEquals("Daft Punk", cleaned.artist)
        assertEquals(GenreNormalizer.ELETTRONICA, cleaned.genre)
        assertFalse(cleaned.needsRemoteLookup)
    }

    @Test
    fun `scorer accepts matching candidate with close duration and rejects mismatched artist or duration`() {
        val goodCandidate = RemoteMetadataCandidate(
            title = "Instant Crush (feat. Julian Casablancas)",
            artist = "Daft Punk",
            album = "Random Access Memories",
            genre = "Electronic",
            year = 2013,
            durationMs = 337_000L,
            artworkUrl = "https://example.com/art.jpg",
            source = "itunes"
        )
        val wrongArtist = goodCandidate.copy(artist = "Tame Impala")
        val wrongDuration = goodCandidate.copy(durationMs = 120_000L)

        val match = MetadataMatchScorer.selectBestMatch(
            localTitle = "Instant Crush",
            localArtist = "Daft Punk",
            localDurationMs = 338_000L,
            candidates = listOf(wrongArtist, wrongDuration, goodCandidate)
        )

        assertNotNull(match)
        assertEquals("itunes", match!!.candidate.source)
        assertEquals(0.0, MetadataMatchScorer.scoreCandidate("Instant Crush", "Daft Punk", 338_000L, wrongArtist), 0.001)
    }

    @Test
    fun `scorer rejects wrong duration even when title matches`() {
        val shortPreview = RemoteMetadataCandidate(
            title = "Around the World",
            artist = "Daft Punk",
            album = "Homework",
            genre = "House",
            year = 1997,
            durationMs = 45_000L,
            artworkUrl = null,
            source = "itunes"
        )
        val match = MetadataMatchScorer.selectBestMatch(
            localTitle = "Around the World",
            localArtist = "Daft Punk",
            localDurationMs = 429_000L,
            candidates = listOf(shortPreview)
        )
        assertNull(match)
    }

    @Test
    fun `mergeSafe preserves valid local tags and enriches missing fields cleanly`() {
        val local = CleanedLocalMetadata(
            title = "Instant Crush",
            artist = "Daft Punk",
            album = LocalMetadataCleaner.UNKNOWN_ALBUM,
            genre = null,
            year = null,
            needsRemoteLookup = true
        )
        val candidate = RemoteMetadataCandidate(
            title = "Instant Crush",
            artist = "Daft Punk",
            album = "Random Access Memories",
            genre = "Electronic / Synthpop",
            year = 2013,
            durationMs = 337_000L,
            artworkUrl = "https://example.com/600x600.jpg",
            source = "itunes+musicbrainz"
        )
        val merged = MetadataMatchScorer.mergeSafe(
            local = local,
            match = ScoredMatch(candidate, confidence = 0.96),
            hasLocalArtwork = false
        )

        assertEquals("Random Access Memories", merged.album)
        assertEquals(GenreNormalizer.ELETTRONICA, merged.genre)
        assertEquals(2013, merged.year)
        assertEquals("https://example.com/600x600.jpg", merged.remoteArtworkUrl)
        assertEquals("itunes+musicbrainz", merged.source)
    }
}
