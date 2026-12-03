package com.pietro.musicplayer.data.metadata

import com.pietro.musicplayer.domain.metadata.CleanedLocalMetadata
import com.pietro.musicplayer.domain.metadata.GenreNormalizer
import com.pietro.musicplayer.domain.metadata.LocalMetadataCleaner
import com.pietro.musicplayer.domain.metadata.MetadataMatchScorer
import com.pietro.musicplayer.domain.metadata.RemoteMetadataCandidate
import com.pietro.musicplayer.domain.metadata.ScoredMatch
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import javax.inject.Inject
import javax.inject.Singleton

sealed interface MetadataLookupOutcome {
    data class Matched(val match: ScoredMatch) : MetadataLookupOutcome
    data object NoMatch : MetadataLookupOutcome
    data class NetworkFailure(val error: Throwable) : MetadataLookupOutcome
}

private sealed interface SourceLookupResult {
    data class Success(val candidates: List<RemoteMetadataCandidate>) : SourceLookupResult
    data object Empty : SourceLookupResult
    data class NetworkError(val cause: Throwable) : SourceLookupResult
}

/**
 * Queries public music catalogs (iTunes Search API and MusicBrainz WS/2) with polite rate
 * limiting to fix missing or incorrect track metadata, artwork, release year, and genres.
 */
@Singleton
class PublicMusicMetadataClient @Inject constructor() {

    private val itunesMutex = Mutex()
    private val mbMutex = Mutex()
    private var lastItunesRequestMs = 0L
    private var lastMbRequestMs = 0L

    suspend fun lookupBestMatch(
        local: CleanedLocalMetadata,
        durationMs: Long
    ): MetadataLookupOutcome {
        if (local.title == LocalMetadataCleaner.UNKNOWN_TITLE || local.title.isBlank()) {
            return MetadataLookupOutcome.NoMatch
        }

        val itunesResult = searchItunes(local.title, local.artist)
        var itunesMatch: ScoredMatch? = null
        var anyNetworkSuccess = false
        var lastError: Throwable? = null

        when (itunesResult) {
            is SourceLookupResult.Success -> {
                anyNetworkSuccess = true
                itunesMatch = MetadataMatchScorer.selectBestMatch(
                    localTitle = local.title,
                    localArtist = local.artist,
                    localDurationMs = durationMs,
                    candidates = itunesResult.candidates
                )
            }
            SourceLookupResult.Empty -> anyNetworkSuccess = true
            is SourceLookupResult.NetworkError -> lastError = itunesResult.cause
        }

        val itunesNeedsSupplement = itunesMatch == null ||
            GenreNormalizer.normalize(itunesMatch.candidate.genre) == null ||
            itunesMatch.candidate.year == null ||
            itunesMatch.candidate.album.isNullOrBlank()

        var mbMatch: ScoredMatch? = null
        if (itunesNeedsSupplement) {
            when (val mbResult = searchMusicBrainz(local.title, local.artist)) {
                is SourceLookupResult.Success -> {
                    anyNetworkSuccess = true
                    mbMatch = MetadataMatchScorer.selectBestMatch(
                        localTitle = local.title,
                        localArtist = local.artist,
                        localDurationMs = durationMs,
                        candidates = mbResult.candidates
                    )
                }
                SourceLookupResult.Empty -> anyNetworkSuccess = true
                is SourceLookupResult.NetworkError -> lastError = mbResult.cause
            }
        }

        val finalMatch = combineMatches(itunesMatch, mbMatch)
        return when {
            finalMatch != null -> MetadataLookupOutcome.Matched(finalMatch)
            !anyNetworkSuccess && lastError != null -> MetadataLookupOutcome.NetworkFailure(lastError)
            else -> MetadataLookupOutcome.NoMatch
        }
    }

    private fun combineMatches(primary: ScoredMatch?, secondary: ScoredMatch?): ScoredMatch? {
        if (primary == null) return secondary
        if (secondary == null) return primary

        val p = primary.candidate
        val s = secondary.candidate
        val primaryGenre = GenreNormalizer.normalize(p.genre)
        val secondaryGenre = GenreNormalizer.normalize(s.genre)

        val merged = p.copy(
            album = p.album?.takeIf { it.isNotBlank() } ?: s.album,
            genre = primaryGenre ?: secondaryGenre,
            year = p.year ?: s.year,
            artworkUrl = p.artworkUrl?.takeIf { it.isNotBlank() } ?: s.artworkUrl,
            source = if (primaryGenre == null && secondaryGenre != null || (p.year == null && s.year != null)) {
                "${p.source}+${s.source}"
            } else {
                p.source
            }
        )
        return ScoredMatch(
            candidate = merged,
            confidence = maxOf(primary.confidence, secondary.confidence)
        )
    }

    private suspend fun searchItunes(title: String, artist: String): SourceLookupResult {
        val term = if (artist != LocalMetadataCleaner.UNKNOWN_ARTIST && artist.isNotBlank()) {
            "$artist $title"
        } else {
            title
        }
        val encoded = URLEncoder.encode(term, StandardCharsets.UTF_8.name())
        val url = "https://itunes.apple.com/search?term=$encoded&media=music&entity=song&limit=5"

        val jsonBody = itunesMutex.withLock {
            val waitMs = ITUNES_MIN_INTERVAL_MS - (System.currentTimeMillis() - lastItunesRequestMs)
            if (waitMs > 0L) delay(waitMs)
            val result = executeGet(url, includeUserAgent = true)
            lastItunesRequestMs = System.currentTimeMillis()
            result
        }

        return jsonBody.fold(
            onSuccess = { body -> parseItunesResponse(body) },
            onFailure = { err -> SourceLookupResult.NetworkError(err) }
        )
    }

    private fun parseItunesResponse(body: String): SourceLookupResult {
        return try {
            val root = JSONObject(body)
            val results = root.optJSONArray("results") ?: return SourceLookupResult.Empty
            val candidates = ArrayList<RemoteMetadataCandidate>(results.length())
            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                val trackName = item.optString("trackName").trim()
                val artistName = item.optString("artistName").trim()
                if (trackName.isEmpty() || artistName.isEmpty()) continue

                val album = item.optString("collectionName").trim().takeIf { it.isNotEmpty() }
                val rawGenre = item.optString("primaryGenreName").trim().takeIf { it.isNotEmpty() }
                val genre = GenreNormalizer.normalize(rawGenre)
                val releaseDate = item.optString("releaseDate").trim()
                val year = releaseDate.take(4).toIntOrNull()?.takeIf { it in 1900..2100 }
                val durationMs = item.optLong("trackTimeMillis", 0L).takeIf { it > 0L }
                val rawArtwork = item.optString("artworkUrl100").trim()
                val artworkUrl = rawArtwork.takeIf { it.isNotEmpty() }
                    ?.replace("100x100bb", "600x600bb")
                    ?.replace("100x100", "600x600")

                candidates.add(
                    RemoteMetadataCandidate(
                        title = trackName,
                        artist = artistName,
                        album = album,
                        genre = genre,
                        year = year,
                        durationMs = durationMs,
                        artworkUrl = artworkUrl,
                        source = SOURCE_ITUNES
                    )
                )
            }
            if (candidates.isEmpty()) SourceLookupResult.Empty else SourceLookupResult.Success(candidates)
        } catch (e: Exception) {
            SourceLookupResult.NetworkError(e)
        }
    }

    private suspend fun searchMusicBrainz(title: String, artist: String): SourceLookupResult {
        val escapedTitle = escapeLucene(title)
        val luceneQuery = if (artist != LocalMetadataCleaner.UNKNOWN_ARTIST && artist.isNotBlank()) {
            val escapedArtist = escapeLucene(artist)
            """recording:"$escapedTitle" AND artist:"$escapedArtist""""
        } else {
            """recording:"$escapedTitle""""
        }
        val encoded = URLEncoder.encode(luceneQuery, StandardCharsets.UTF_8.name())
        val url = "https://musicbrainz.org/ws/2/recording?query=$encoded&fmt=json&limit=5"

        val jsonBody = mbMutex.withLock {
            val waitMs = MUSICBRAINZ_MIN_INTERVAL_MS - (System.currentTimeMillis() - lastMbRequestMs)
            if (waitMs > 0L) delay(waitMs)
            val result = executeGet(url, includeUserAgent = true)
            lastMbRequestMs = System.currentTimeMillis()
            result
        }

        return jsonBody.fold(
            onSuccess = { body -> parseMusicBrainzResponse(body) },
            onFailure = { err -> SourceLookupResult.NetworkError(err) }
        )
    }

    private fun parseMusicBrainzResponse(body: String): SourceLookupResult {
        return try {
            val root = JSONObject(body)
            val recordings = root.optJSONArray("recordings") ?: return SourceLookupResult.Empty
            val candidates = ArrayList<RemoteMetadataCandidate>(recordings.length())
            for (i in 0 until recordings.length()) {
                val rec = recordings.optJSONObject(i) ?: continue
                val title = rec.optString("title").trim()
                val artist = extractMbArtist(rec.optJSONArray("artist-credit"))
                if (title.isEmpty() || artist.isEmpty()) continue

                val (album, year) = extractMbReleaseInfo(rec.optJSONArray("releases"))
                val durationMs = rec.optLong("length", 0L).takeIf { it > 0L }
                val genre = extractMbGenre(rec.optJSONArray("tags"))

                candidates.add(
                    RemoteMetadataCandidate(
                        title = title,
                        artist = artist,
                        album = album,
                        genre = genre,
                        year = year,
                        durationMs = durationMs,
                        artworkUrl = null,
                        source = SOURCE_MUSICBRAINZ
                    )
                )
            }
            if (candidates.isEmpty()) SourceLookupResult.Empty else SourceLookupResult.Success(candidates)
        } catch (e: Exception) {
            SourceLookupResult.NetworkError(e)
        }
    }

    private fun extractMbArtist(credits: JSONArray?): String {
        if (credits == null) return ""
        val sb = StringBuilder()
        for (i in 0 until credits.length()) {
            val entry = credits.optJSONObject(i) ?: continue
            val name = entry.optString("name").takeIf { it.isNotBlank() }
                ?: entry.optJSONObject("artist")?.optString("name")?.takeIf { it.isNotBlank() }
            if (name != null) {
                sb.append(name)
                sb.append(entry.optString("joinphrase"))
            }
        }
        return sb.toString().trim()
    }

    private fun extractMbReleaseInfo(releases: JSONArray?): Pair<String?, Int?> {
        if (releases == null || releases.length() == 0) return null to null
        var bestTitle: String? = null
        var bestYear: Int? = null
        for (i in 0 until releases.length()) {
            val rel = releases.optJSONObject(i) ?: continue
            val status = rel.optString("status")
            val relTitle = rel.optString("title").trim().takeIf { it.isNotEmpty() }
            val relYear = rel.optString("date").trim().take(4).toIntOrNull()?.takeIf { it in 1900..2100 }
            val isOfficial = status.equals("Official", ignoreCase = true)

            if (bestTitle == null || (isOfficial && relTitle != null)) {
                bestTitle = relTitle ?: bestTitle
            }
            if (bestYear == null || (relYear != null && isOfficial && relYear < bestYear)) {
                bestYear = relYear ?: bestYear
            }
        }
        return bestTitle to bestYear
    }

    private fun extractMbGenre(tags: JSONArray?): String? {
        if (tags == null || tags.length() == 0) return null
        val weighted = ArrayList<Pair<String, Int>>(tags.length())
        for (i in 0 until tags.length()) {
            val tag = tags.optJSONObject(i) ?: continue
            val name = tag.optString("name").trim()
            val count = tag.optInt("count", 1)
            if (name.isNotEmpty()) {
                weighted.add(name to count.coerceAtLeast(1))
            }
        }
        return GenreNormalizer.pickBestGenre(weighted)
    }

    private fun escapeLucene(text: String): String {
        val sb = StringBuilder(text.length)
        for (ch in text) {
            if (ch in LUCENE_SPECIAL_CHARS) {
                sb.append('\\')
            }
            sb.append(ch)
        }
        return sb.toString()
    }

    private fun executeGet(urlString: String, includeUserAgent: Boolean): Result<String> {
        var connection: HttpURLConnection? = null
        return try {
            val url = URL(urlString)
            connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Accept", "application/json")
                if (includeUserAgent) {
                    setRequestProperty("User-Agent", USER_AGENT)
                }
            }
            val code = connection.responseCode
            if (code !in 200..299) {
                return Result.failure(IOException("HTTP $code from $urlString"))
            }
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            Result.success(body)
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            connection?.disconnect()
        }
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 8_000
        const val READ_TIMEOUT_MS = 10_000
        const val ITUNES_MIN_INTERVAL_MS = 400L
        const val MUSICBRAINZ_MIN_INTERVAL_MS = 1_100L
        const val SOURCE_ITUNES = "itunes"
        const val SOURCE_MUSICBRAINZ = "musicbrainz"
        const val USER_AGENT = "MusicPlayerAndroid/1.0 (https://github.com/pietrovalese/music-player)"
        val LUCENE_SPECIAL_CHARS = setOf('+', '-', '&', '|', '!', '(', ')', '{', '}', '[', ']', '^', '"', '~', '*', '?', ':', '\\', '/')
    }
}
