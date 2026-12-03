package com.pietro.musicplayer.domain.metadata

import java.util.Locale

data class CleanedLocalMetadata(
    val title: String,
    val artist: String,
    val album: String,
    val genre: String?,
    val year: Int?,
    val needsRemoteLookup: Boolean
)

/**
 * Cleans noisy local MediaStore tags (extensions, YouTube downloader suffixes, embedded
 * "Artist - Title" strings, generic folder albums, and raw compound genres) synchronously on
 * device without requiring network access.
 */
object LocalMetadataCleaner {

    const val UNKNOWN_ARTIST = "Artista sconosciuto"
    const val UNKNOWN_ALBUM = "Album sconosciuto"
    const val UNKNOWN_TITLE = "Sconosciuto"

    private val audioExtRegex =
        Regex("\\.(mp3|m4a|flac|wav|ogg|opus|aac|wma)$", RegexOption.IGNORE_CASE)

    private val leadingTrackNumRegex = Regex("^\\d{1,3}\\s*[-._)]\\s+")

    private val noiseBracketRegex = Regex(
        """[\[(]\s*(official(\s+music)?\s+(video|audio)|lyric(s)?(\s+video)?|audio(\s+only)?|hd|hq|4k|8k|320\s*kbps|visualizer|explicit|clean(\s+version)?|free\s+download|full\s+hd|music\s+video)\s*[\])]""",
        RegexOption.IGNORE_CASE
    )

    private val trailingNoisePhraseRegex = Regex(
        """\s+-\s*(official(\s+music)?\s+(video|audio)|lyric(s)?\s+video|audio)$""",
        RegexOption.IGNORE_CASE
    )

    private val siteSpamRegex =
        Regex("""(\[?\s*(?:https?://)?www\.[^\s\]]+\]?)""", RegexOption.IGNORE_CASE)

    private val topicSuffixRegex = Regex("""\s*-\s*Topic$""", RegexOption.IGNORE_CASE)

    private val artistSplitRegex = Regex("""\s+(?:-|–|—)\s+""")

    private val unknownArtistValues = setOf(
        "", "<unknown>", "unknown", "unknown artist", "artista sconosciuto", "various", "none"
    )

    private val genericAlbumNames = setOf(
        "", "<unknown>", "unknown", "unknown album", "album sconosciuto",
        "download", "downloads", "music", "musica", "whatsapp audio",
        "telegram", "telegram audio", "audio", "mp3", "recorded", "recordings", "snaptube"
    )

    fun clean(
        title: String,
        artist: String,
        album: String,
        genre: String?,
        year: Int?
    ): CleanedLocalMetadata {
        val rawTitle = title.trim()
        val rawArtist = artist.trim()
        val rawAlbum = album.trim()

        var cleanArtist = cleanArtistText(rawArtist)
        var cleanTitle = cleanTitleText(rawTitle)

        // If artist is unknown, try splitting "Artist - Title" from the title string
        if (cleanArtist == UNKNOWN_ARTIST) {
            val match = artistSplitRegex.find(cleanTitle)
            if (match != null) {
                val left = cleanArtistText(cleanTitle.substring(0, match.range.first))
                val right = cleanTitle.substring(match.range.last + 1).trim()
                if (left != UNKNOWN_ARTIST && left.isNotBlank() && right.isNotBlank()) {
                    cleanArtist = left
                    cleanTitle = cleanTitleText(right)
                }
            }
        } else {
            // Strip redundant "$artist - " prefix if already present in the title
            val prefixes = listOf("$cleanArtist - ", "$cleanArtist – ", "$cleanArtist — ")
            for (prefix in prefixes) {
                if (cleanTitle.startsWith(prefix, ignoreCase = true) && cleanTitle.length > prefix.length) {
                    cleanTitle = cleanTitle.substring(prefix.length).trim()
                    break
                }
            }
        }

        if (cleanTitle.isBlank()) {
            cleanTitle = UNKNOWN_TITLE
        }

        val cleanAlbum = cleanAlbumText(rawAlbum)
        val normalizedGenre = GenreNormalizer.normalize(genre)
        val validYear = year?.takeIf { it in 1900..2100 }

        val modifiedOrNoisy = cleanTitle != rawTitle || cleanArtist != rawArtist
        val hasAllCapsOrLower = isUniformCase(cleanTitle) ||
            (cleanArtist != UNKNOWN_ARTIST && isUniformCase(cleanArtist))

        val needsRemoteLookup = cleanArtist == UNKNOWN_ARTIST ||
            cleanAlbum == UNKNOWN_ALBUM ||
            normalizedGenre == null ||
            validYear == null ||
            modifiedOrNoisy ||
            hasAllCapsOrLower

        return CleanedLocalMetadata(
            title = cleanTitle,
            artist = cleanArtist,
            album = cleanAlbum,
            genre = normalizedGenre,
            year = validYear,
            needsRemoteLookup = needsRemoteLookup
        )
    }

    private fun cleanTitleText(raw: String): String {
        var text = raw.trim()
        text = audioExtRegex.replace(text, "")
        if (text.contains('_') && !text.contains(' ')) {
            text = text.replace('_', ' ')
        }
        text = siteSpamRegex.replace(text, "")
        text = noiseBracketRegex.replace(text, "")
        text = trailingNoisePhraseRegex.replace(text, "")
        text = leadingTrackNumRegex.replace(text, "")
        text = text.replace(Regex("\\s+"), " ").trim()
        return text
    }

    private fun cleanArtistText(raw: String): String {
        val stripped = topicSuffixRegex.replace(siteSpamRegex.replace(raw.trim(), ""), "").trim()
        val lower = stripped.lowercase(Locale.ROOT)
        return if (lower in unknownArtistValues) UNKNOWN_ARTIST else stripped
    }

    private fun cleanAlbumText(raw: String): String {
        val cleaned = siteSpamRegex.replace(raw.trim(), "").trim()
        val lower = cleaned.lowercase(Locale.ROOT)
        return if (lower in genericAlbumNames) UNKNOWN_ALBUM else cleaned
    }

    private fun isUniformCase(text: String): Boolean {
        val letters = text.filter { it.isLetter() }
        if (letters.length < 4) return false
        return letters.all { it.isUpperCase() } || letters.all { it.isLowerCase() }
    }
}
