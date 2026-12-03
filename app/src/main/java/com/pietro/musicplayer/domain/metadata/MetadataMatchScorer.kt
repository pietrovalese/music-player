package com.pietro.musicplayer.domain.metadata

import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

data class RemoteMetadataCandidate(
    val title: String,
    val artist: String,
    val album: String?,
    val genre: String?,
    val year: Int?,
    val durationMs: Long?,
    val artworkUrl: String?,
    val source: String
)

data class ScoredMatch(
    val candidate: RemoteMetadataCandidate,
    val confidence: Double
)

data class MergedMetadata(
    val title: String,
    val artist: String,
    val album: String,
    val genre: String?,
    val year: Int?,
    val remoteArtworkUrl: String?,
    val source: String
)

/**
 * Computes conservative similarity scores between a local track and candidates returned by
 * public music catalogs (iTunes / MusicBrainz) and merges metadata without overwriting
 * trustworthy local tags with low-confidence results.
 */
object MetadataMatchScorer {

    const val MIN_ACCEPT_CONFIDENCE = 0.72
    private const val STRONG_TITLE_RENAME_CONFIDENCE = 0.85

    private val featParenRegex =
        Regex("""[\[(]\s*(feat\.?|ft\.?|featuring)\b[^)\]]*[\])]""", RegexOption.IGNORE_CASE)
    private val featTailRegex =
        Regex("""\s+(feat\.?|ft\.?|featuring)\b.*$""", RegexOption.IGNORE_CASE)
    private val diacriticsRegex = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val nonAlphaNumRegex = Regex("[^a-z0-9\\s]")

    fun normalizeForMatch(text: String): String {
        var working = text.trim()
        working = featParenRegex.replace(working, " ")
        working = featTailRegex.replace(working, " ")
        val decomposed = Normalizer.normalize(working, Normalizer.Form.NFD)
        val ascii = diacriticsRegex.replace(decomposed, "").lowercase(Locale.ROOT)
        return nonAlphaNumRegex.replace(ascii, " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    fun tokenSimilarity(a: String, b: String): Double {
        val normA = normalizeForMatch(a)
        val normB = normalizeForMatch(b)
        if (normA.isEmpty() || normB.isEmpty()) return 0.0
        if (normA == normB) return 1.0

        val tokensA = normA.split(' ').filter { it.isNotEmpty() }.toSet()
        val tokensB = normB.split(' ').filter { it.isNotEmpty() }.toSet()
        if (tokensA.isEmpty() || tokensB.isEmpty()) return 0.0

        // Single-token titles/artists: combine exact/containment check with character bigram Dice
        if (tokensA.size == 1 && tokensB.size == 1) {
            return diceSimilarity(normA, normB)
        }

        val intersection = tokensA.intersect(tokensB).size.toDouble()
        val union = tokensA.union(tokensB).size.toDouble()
        val minSize = minOf(tokensA.size, tokensB.size).toDouble()
        val jaccard = intersection / union
        val containment = intersection / minSize
        return (jaccard * 0.6) + (containment * 0.4)
    }

    fun scoreCandidate(
        localTitle: String,
        localArtist: String,
        localDurationMs: Long,
        candidate: RemoteMetadataCandidate
    ): Double {
        val titleSim = tokenSimilarity(localTitle, candidate.title)
        if (titleSim < 0.55) return 0.0

        val artistUnknown = localArtist.isBlank() ||
            localArtist.equals(LocalMetadataCleaner.UNKNOWN_ARTIST, ignoreCase = true)

        var score = if (artistUnknown) {
            if (titleSim < 0.78) return 0.0
            titleSim * 0.85
        } else {
            val artistSim = tokenSimilarity(localArtist, candidate.artist)
            if (artistSim < 0.45) return 0.0
            (titleSim * 0.55) + (artistSim * 0.45)
        }

        val remoteDuration = candidate.durationMs ?: 0L
        if (localDurationMs > 0L && remoteDuration > 0L) {
            val diff = abs(localDurationMs - remoteDuration)
            score += when {
                diff <= 5_000L -> 0.15
                diff <= 15_000L -> 0.08
                diff > 45_000L -> -0.35
                else -> 0.0
            }
        }

        return score.coerceIn(0.0, 1.0)
    }

    fun selectBestMatch(
        localTitle: String,
        localArtist: String,
        localDurationMs: Long,
        candidates: List<RemoteMetadataCandidate>
    ): ScoredMatch? {
        var best: ScoredMatch? = null
        for (candidate in candidates) {
            val confidence = scoreCandidate(localTitle, localArtist, localDurationMs, candidate)
            if (confidence >= MIN_ACCEPT_CONFIDENCE && (best == null || confidence > best.confidence)) {
                best = ScoredMatch(candidate, confidence)
            }
        }
        return best
    }

    fun mergeSafe(
        local: CleanedLocalMetadata,
        match: ScoredMatch,
        hasLocalArtwork: Boolean
    ): MergedMetadata {
        val candidate = match.candidate
        val strongMatch = match.confidence >= STRONG_TITLE_RENAME_CONFIDENCE

        val resolvedTitle = when {
            candidate.title.isBlank() -> local.title
            local.title == LocalMetadataCleaner.UNKNOWN_TITLE || strongMatch -> candidate.title.trim()
            else -> local.title
        }

        val resolvedArtist = when {
            candidate.artist.isBlank() -> local.artist
            local.artist == LocalMetadataCleaner.UNKNOWN_ARTIST || strongMatch -> candidate.artist.trim()
            else -> local.artist
        }

        val remoteAlbum = candidate.album?.trim()?.takeIf { it.isNotBlank() }
        val resolvedAlbum = when {
            local.album != LocalMetadataCleaner.UNKNOWN_ALBUM && !strongMatch -> local.album
            remoteAlbum != null -> remoteAlbum
            else -> local.album
        }

        val normalizedRemoteGenre = GenreNormalizer.normalize(candidate.genre)
        val resolvedGenre = normalizedRemoteGenre ?: local.genre

        val remoteYear = candidate.year?.takeIf { it in 1900..2100 }
        val resolvedYear = local.year ?: remoteYear

        val remoteArt = if (!hasLocalArtwork) {
            candidate.artworkUrl?.takeIf { it.isNotBlank() }
        } else null

        return MergedMetadata(
            title = resolvedTitle,
            artist = resolvedArtist,
            album = resolvedAlbum,
            genre = resolvedGenre,
            year = resolvedYear,
            remoteArtworkUrl = remoteArt,
            source = candidate.source
        )
    }

    private fun diceSimilarity(a: String, b: String): Double {
        if (a == b) return 1.0
        if (a.length < 2 || b.length < 2) return 0.0
        val bigramsA = (0 until a.length - 1).mapTo(HashSet()) { a.substring(it, it + 2) }
        val bigramsB = (0 until b.length - 1).mapTo(HashSet()) { b.substring(it, it + 2) }
        val intersection = bigramsA.intersect(bigramsB).size
        return (2.0 * intersection) / (bigramsA.size + bigramsB.size)
    }
}
