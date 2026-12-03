package com.pietro.musicplayer.domain.metadata

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GenreNormalizerTest {

    @Test
    fun `compound electronic and rock tags collapse into canonical macro-genres`() {
        assertEquals(GenreNormalizer.ELETTRONICA, GenreNormalizer.normalize("electric/techno"))
        assertEquals(GenreNormalizer.ELETTRONICA, GenreNormalizer.normalize("Electronic / House"))
        assertEquals(GenreNormalizer.ELETTRONICA, GenreNormalizer.normalize("Deep House; EDM"))
        assertEquals(GenreNormalizer.ROCK, GenreNormalizer.normalize("electric/rock"))
        assertEquals(GenreNormalizer.ROCK, GenreNormalizer.normalize("electronic/rock"))
        assertEquals(GenreNormalizer.HIP_HOP_RAP, GenreNormalizer.normalize("Hip-Hop/Rap"))
        assertEquals(GenreNormalizer.INDIE_ALT, GenreNormalizer.normalize("Indie Pop"))
    }

    @Test
    fun `id3v1 numeric genre codes resolve properly`() {
        assertEquals(GenreNormalizer.ROCK, GenreNormalizer.normalize("(17)"))
        assertEquals(GenreNormalizer.ELETTRONICA, GenreNormalizer.normalize("52"))
        assertEquals(GenreNormalizer.ELETTRONICA, GenreNormalizer.normalize("(18)Techno"))
        assertEquals(GenreNormalizer.HIP_HOP_RAP, GenreNormalizer.normalize("(7)"))
    }

    @Test
    fun `garbage and non-genre tags return null`() {
        assertNull(GenreNormalizer.normalize(null))
        assertNull(GenreNormalizer.normalize(""))
        assertNull(GenreNormalizer.normalize("Unknown"))
        assertNull(GenreNormalizer.normalize("<unknown>"))
        assertNull(GenreNormalizer.normalize("Other"))
        assertNull(GenreNormalizer.normalize("www.freemp3.com"))
        assertNull(GenreNormalizer.normalize("A"))
    }

    @Test
    fun `pickBestGenre ignores non-genre folksonomy tags and picks weighted winner`() {
        val tags = listOf(
            "italian" to 100,
            "seen live" to 50,
            "2010s" to 40,
            "techno" to 12,
            "house" to 8,
            "pop" to 5
        )
        assertEquals(GenreNormalizer.ELETTRONICA, GenreNormalizer.pickBestGenre(tags))
    }
}
