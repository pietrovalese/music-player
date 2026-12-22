package com.pietro.musicplayer.domain.recommendation

import android.net.Uri
import androidx.compose.runtime.Immutable
import com.pietro.musicplayer.data.db.PlayHistoryEntity
import com.pietro.musicplayer.domain.metadata.GenreNormalizer
import com.pietro.musicplayer.domain.metadata.LocalMetadataCleaner
import com.pietro.musicplayer.domain.model.Song
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt

@Immutable
enum class StatsPreviewRange(val label: String) {
    CURRENT_MONTH("Questo mese"),
    CURRENT_YEAR("Quest'anno"),
    ALL_TIME("Di sempre")
}

@Immutable
sealed interface WrappedAvailability {
    data object Hidden : WrappedAvailability

    data class Monthly(
        val title: String,
        val periodLabel: String,
        val fromTimestamp: Long,
        val toTimestamp: Long
    ) : WrappedAvailability

    data class Yearly(
        val title: String,
        val periodLabel: String,
        val fromTimestamp: Long,
        val toTimestamp: Long
    ) : WrappedAvailability

    data class LivePreview(
        val title: String,
        val periodLabel: String,
        val fromTimestamp: Long,
        val toTimestamp: Long,
        val range: StatsPreviewRange
    ) : WrappedAvailability
}

@Immutable
data class RecommendationSnapshot(
    val recentSongs: List<Song> = emptyList(),
    val topSongs: List<Song> = emptyList(),
    val dailyMixes: List<SmartPlaylist> = emptyList(),
    val madeForYou: List<SmartPlaylist> = emptyList(),
    val becauseYouListened: Pair<String, List<Song>>? = null
)

@Immutable
data class SmartPlaylist(
    val id: String,
    val title: String,
    val subtitle: String,
    val description: String,
    val badgeText: String,
    val accentColor: Long,
    val songs: List<Song>,
    val artworkUri: Uri? = songs.firstOrNull { it.albumArtUri != null }?.albumArtUri
)

@Immutable
data class ArtistStat(
    val name: String,
    val playCount: Int,
    val minutesListened: Long,
    val songCount: Int,
    val topSong: Song?,
    val artworkUri: Uri?
)

@Immutable
data class SongStat(
    val song: Song,
    val playCount: Int,
    val minutesListened: Long
)

@Immutable
data class GenreStat(
    val name: String,
    val playCount: Int,
    val percentage: Float
)

@Immutable
data class AlbumStat(
    val name: String,
    val artist: String,
    val playCount: Int,
    val minutesListened: Long,
    val artworkUri: Uri?
)

@Immutable
data class WeekdayStat(
    val shortLabel: String,
    val fullLabel: String,
    val playCount: Int,
    val ratio: Float
)

@Immutable
data class TimeSlotStat(
    val label: String,
    val rangeLabel: String,
    val playCount: Int,
    val percentage: Float
)

@Immutable
data class WrappedFunFact(
    val tag: String,
    val title: String,
    val detail: String,
    val accentColor: Long
)

@Immutable
data class WrappedStats(
    val totalMinutes: Long,
    val totalPlays: Int,
    val uniqueSongsExplored: Int,
    val uniqueArtistsExplored: Int,
    val favoriteSongsCount: Int,
    val topArtists: List<ArtistStat>,
    val topSongs: List<SongStat>,
    val topGenres: List<GenreStat>,
    val peakPeriodTitle: String,
    val peakPeriodSubtitle: String,
    val personalityTitle: String,
    val personalityDescription: String,
    val totalHours: Float = 0f,
    val activeDays: Int = 0,
    val avgMinutesPerActiveDay: Int = 0,
    val longestStreakDays: Int = 0,
    val peakDayLabel: String = "",
    val peakDayPlays: Int = 0,
    val peakDayMinutes: Long = 0L,
    val peakHour: Int? = null,
    val favoriteWeekday: String = "",
    val weekdayDistribution: List<WeekdayStat> = emptyList(),
    val timeOfDayDistribution: List<TimeSlotStat> = emptyList(),
    val topAlbums: List<AlbumStat> = emptyList(),
    val topArtistSharePercent: Int = 0,
    val topArtistFanBadge: String = "",
    val mostRepeatedDaySongTitle: String? = null,
    val mostRepeatedDaySongArtist: String? = null,
    val mostRepeatedDayCount: Int = 0,
    val longestArtistBingeName: String? = null,
    val longestArtistBingeCount: Int = 0,
    val averageReleaseYear: Int? = null,
    val dominantDecade: String? = null,
    val eraBadge: String = "",
    val averageCompletionPercent: Int = 0,
    val libraryCoveragePercent: Int = 0,
    val diversityScore: Int = 0,
    val funTimeComparison: String = "",
    val musicAuraLabel: String = "",
    val musicAuraColors: List<Long> = listOf(0xFF450AF5L, 0xFF1ED760L),
    val funFacts: List<WrappedFunFact> = emptyList()
)

object RecommendationEngine {

    private val mixColors = listOf(
        0xFF1ED760L,
        0xFF7358FFL,
        0xFFE8115BL,
        0xFF0D73ECL,
        0xFFBC5900L,
        0xFF148A08L
    )

    private val italianMonths = listOf(
        "Gennaio", "Febbraio", "Marzo", "Aprile", "Maggio", "Giugno",
        "Luglio", "Agosto", "Settembre", "Ottobre", "Novembre", "Dicembre"
    )

    private data class UserAffinityProfile(
        val playCountBySongId: Map<Long, Int>,
        val lastPlayedBySongId: Map<Long, Long>,
        val recentlyPlayedIds: Set<Long>,
        val artistScore: Map<String, Double>,
        val genreScore: Map<String, Double>,
        val coPlayAffinity: Map<Long, Map<Long, Int>>
    )

    private fun artistKey(artist: String): String = artist.trim().lowercase(Locale.ROOT)

    fun evaluateWrappedAvailability(nowMs: Long = System.currentTimeMillis()): WrappedAvailability {
        val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
        val month = cal.get(Calendar.MONTH)
        val day = cal.get(Calendar.DAY_OF_MONTH)
        val year = cal.get(Calendar.YEAR)
        val maxDay = cal.getActualMaximum(Calendar.DAY_OF_MONTH)

        // Fine anno: 25-31 Dicembre (anno corrente) o 1-7 Gennaio (anno appena concluso)
        if ((month == Calendar.DECEMBER && day >= 25) || (month == Calendar.JANUARY && day <= 7)) {
            val targetYear = if (month == Calendar.JANUARY) year - 1 else year
            val startCal = Calendar.getInstance().apply {
                set(targetYear, Calendar.JANUARY, 1, 0, 0, 0)
                set(Calendar.MILLISECOND, 0)
            }
            val endCal = Calendar.getInstance().apply {
                set(targetYear, Calendar.DECEMBER, 31, 23, 59, 59)
                set(Calendar.MILLISECOND, 999)
            }
            return WrappedAvailability.Yearly(
                title = "Il tuo Wrapped $targetYear",
                periodLabel = "Anno $targetYear",
                fromTimestamp = startCal.timeInMillis,
                toTimestamp = endCal.timeInMillis
            )
        }

        // Fine mese (ultimi 3 giorni del mese o primi 5 giorni del mese successivo):
        // mostra il recap del mese precedente completo
        if (day >= maxDay - 2 || day <= 5) {
            val prevCal = Calendar.getInstance().apply {
                timeInMillis = nowMs
                set(Calendar.DAY_OF_MONTH, 1)
                add(Calendar.MONTH, -1)
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            val fromMs = prevCal.timeInMillis
            val prevMonthIndex = prevCal.get(Calendar.MONTH)
            val prevYear = prevCal.get(Calendar.YEAR)
            val prevMaxDay = prevCal.getActualMaximum(Calendar.DAY_OF_MONTH)

            prevCal.set(Calendar.DAY_OF_MONTH, prevMaxDay)
            prevCal.set(Calendar.HOUR_OF_DAY, 23)
            prevCal.set(Calendar.MINUTE, 59)
            prevCal.set(Calendar.SECOND, 59)
            prevCal.set(Calendar.MILLISECOND, 999)
            val toMs = prevCal.timeInMillis

            val monthName = italianMonths.getOrElse(prevMonthIndex) { "Mese" }
            return WrappedAvailability.Monthly(
                title = "Wrapped di $monthName",
                periodLabel = "$monthName $prevYear",
                fromTimestamp = fromMs,
                toTimestamp = toMs
            )
        }

        return WrappedAvailability.Hidden
    }

    fun buildLivePreviewAvailability(
        range: StatsPreviewRange,
        nowMs: Long = System.currentTimeMillis()
    ): WrappedAvailability.LivePreview {
        val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
        val year = cal.get(Calendar.YEAR)
        val month = cal.get(Calendar.MONTH)
        val monthName = italianMonths.getOrElse(month) { "Mese" }

        return when (range) {
            StatsPreviewRange.CURRENT_MONTH -> {
                val startCal = Calendar.getInstance().apply {
                    timeInMillis = nowMs
                    set(Calendar.DAY_OF_MONTH, 1)
                    set(Calendar.HOUR_OF_DAY, 0)
                    set(Calendar.MINUTE, 0)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                WrappedAvailability.LivePreview(
                    title = "Statistiche di $monthName",
                    periodLabel = "$monthName $year (in corso)",
                    fromTimestamp = startCal.timeInMillis,
                    toTimestamp = nowMs,
                    range = range
                )
            }
            StatsPreviewRange.CURRENT_YEAR -> {
                val startCal = Calendar.getInstance().apply {
                    set(year, Calendar.JANUARY, 1, 0, 0, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                WrappedAvailability.LivePreview(
                    title = "Statistiche $year",
                    periodLabel = "Anno $year (in corso)",
                    fromTimestamp = startCal.timeInMillis,
                    toTimestamp = nowMs,
                    range = range
                )
            }
            StatsPreviewRange.ALL_TIME -> WrappedAvailability.LivePreview(
                title = "Statistiche di sempre",
                periodLabel = "Tutto lo storico",
                fromTimestamp = 0L,
                toTimestamp = nowMs,
                range = range
            )
        }
    }

    fun emptyWrappedStats(): WrappedStats = WrappedStats(
        totalMinutes = 0L,
        totalPlays = 0,
        uniqueSongsExplored = 0,
        uniqueArtistsExplored = 0,
        favoriteSongsCount = 0,
        topArtists = emptyList(),
        topSongs = emptyList(),
        topGenres = emptyList(),
        peakPeriodTitle = "",
        peakPeriodSubtitle = "",
        personalityTitle = "",
        personalityDescription = ""
    )

    fun computeSnapshot(
        allSongs: List<Song>,
        history: List<PlayHistoryEntity>
    ): RecommendationSnapshot {
        if (allSongs.isEmpty()) return RecommendationSnapshot()

        val now = System.currentTimeMillis()
        val songMap = HashMap<Long, Song>(allSongs.size)
        for (song in allSongs) {
            songMap[song.id] = song
        }

        val profile = buildAffinityProfile(allSongs, songMap, history, now)

        val seenRecent = HashSet<Long>(16)
        val recentSongs = ArrayList<Song>(15)
        for (entry in history) {
            if (seenRecent.add(entry.songId)) {
                val song = songMap[entry.songId]
                if (song != null) {
                    recentSongs.add(song)
                    if (recentSongs.size >= 15) break
                }
            }
        }

        val topSongs = if (profile.playCountBySongId.isEmpty()) {
            emptyList()
        } else {
            profile.playCountBySongId.entries
                .sortedByDescending { it.value }
                .asSequence()
                .mapNotNull { songMap[it.key] }
                .take(10)
                .toList()
        }

        val dailyMixes = buildDailyMixesInternal(allSongs, profile)
        val madeForYou = buildMadeForYouInternal(allSongs, history, profile, now)
        val becauseYouListened = buildBecauseYouListenedToInternal(allSongs, songMap, history, profile)

        return RecommendationSnapshot(
            recentSongs = recentSongs,
            topSongs = topSongs,
            dailyMixes = dailyMixes,
            madeForYou = madeForYou,
            becauseYouListened = becauseYouListened
        )
    }

    private fun buildAffinityProfile(
        allSongs: List<Song>,
        songMap: Map<Long, Song>,
        history: List<PlayHistoryEntity>,
        nowMs: Long = System.currentTimeMillis()
    ): UserAffinityProfile {
        val playCountBySongId = HashMap<Long, Int>()
        val lastPlayedBySongId = HashMap<Long, Long>()
        val recentlyPlayedIds = HashSet<Long>()
        val artistScore = HashMap<String, Double>()
        val genreScore = HashMap<String, Double>()
        val coPlayAffinity = HashMap<Long, HashMap<Long, Int>>()

        val thirtyDaysMs = 30L * 24L * 60L * 60L * 1000L
        val sixHoursMs = 6L * 60L * 60L * 1000L
        val sessionGapMs = 30L * 60L * 1000L

        for (entry in history) {
            playCountBySongId[entry.songId] = (playCountBySongId[entry.songId] ?: 0) + 1
            val prevLast = lastPlayedBySongId[entry.songId] ?: 0L
            if (entry.playedAt > prevLast) {
                lastPlayedBySongId[entry.songId] = entry.playedAt
            }
            if (nowMs - entry.playedAt <= sixHoursMs) {
                recentlyPlayedIds.add(entry.songId)
            }

            val song = songMap[entry.songId] ?: continue
            val ageMs = (nowMs - entry.playedAt).coerceAtLeast(0L)
            val recencyWeight = 1.0 + (1.0 - (ageMs.toDouble() / thirtyDaysMs).coerceIn(0.0, 1.0))
            val completionWeight = if (entry.completionPercent < 30) {
                0.15
            } else {
                entry.completionPercent.coerceIn(30, 100) / 100.0
            }
            val score = recencyWeight * completionWeight

            val aKey = artistKey(song.artist)
            artistScore[aKey] = (artistScore[aKey] ?: 0.0) + score
            val macroGenre = GenreNormalizer.normalize(song.genre)
            if (macroGenre != null) {
                genreScore[macroGenre] = (genreScore[macroGenre] ?: 0.0) + score
            }
        }

        if (history.size >= 2) {
            val ordered = history.sortedBy { it.playedAt }
            for (i in ordered.indices) {
                val base = ordered[i]
                var j = i + 1
                while (j < ordered.size && (ordered[j].playedAt - base.playedAt) <= sessionGapMs) {
                    val peer = ordered[j]
                    if (peer.songId != base.songId) {
                        val mapA = coPlayAffinity.getOrPut(base.songId) { HashMap() }
                        mapA[peer.songId] = (mapA[peer.songId] ?: 0) + 1
                        val mapB = coPlayAffinity.getOrPut(peer.songId) { HashMap() }
                        mapB[base.songId] = (mapB[base.songId] ?: 0) + 1
                    }
                    j++
                }
            }
        }

        for (song in allSongs) {
            if (song.isFavorite) {
                val aKey = artistKey(song.artist)
                artistScore[aKey] = (artistScore[aKey] ?: 0.0) + 3.0
                val macroGenre = GenreNormalizer.normalize(song.genre)
                if (macroGenre != null) {
                    genreScore[macroGenre] = (genreScore[macroGenre] ?: 0.0) + 2.5
                }
            }
        }

        return UserAffinityProfile(
            playCountBySongId = playCountBySongId,
            lastPlayedBySongId = lastPlayedBySongId,
            recentlyPlayedIds = recentlyPlayedIds,
            artistScore = artistScore,
            genreScore = genreScore,
            coPlayAffinity = coPlayAffinity
        )
    }

    private fun scoreSong(
        song: Song,
        profile: UserAffinityProfile,
        favorDiscovery: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): Double {
        val plays = profile.playCountBySongId[song.id] ?: 0
        val favBoost = if (song.isFavorite) 6.0 else 0.0
        val artistAffinity = (profile.artistScore[artistKey(song.artist)] ?: 0.0) * 1.4
        val macroGenre = GenreNormalizer.normalize(song.genre)
        val genreAffinity = macroGenre?.let { profile.genreScore[it] ?: 0.0 } ?: 0.0
        val playScore = if (favorDiscovery) {
            val baseDiscovery = if (plays == 0) 5.5 else 2.0 / (plays + 1)
            val fourteenDaysMs = 14L * 24L * 60L * 60L * 1000L
            val freshnessBoost = if (song.dateAdded > 0L && (nowMs - song.dateAdded) <= fourteenDaysMs) 3.5 else 0.0
            val recentPenalty = if (song.id in profile.recentlyPlayedIds) -2.0 else 0.0
            baseDiscovery + freshnessBoost + recentPenalty
        } else {
            plays * 2.2
        }
        return favBoost + artistAffinity + genreAffinity + playScore
    }

    private fun interleaveByArtist(
        songs: List<Song>,
        maxTracks: Int = 25,
        maxPerArtist: Int = 4
    ): List<Song> {
        if (songs.isEmpty() || maxTracks <= 0) return emptyList()
        val remaining = songs.toMutableList()
        val picked = ArrayList<Song>(minOf(maxTracks, songs.size))
        val artistCounts = HashMap<String, Int>()
        var lastArtistKey: String? = null

        while (picked.size < maxTracks && remaining.isNotEmpty()) {
            var chosenIndex = -1
            for (i in remaining.indices) {
                val key = artistKey(remaining[i].artist)
                val count = artistCounts[key] ?: 0
                if (count < maxPerArtist && key != lastArtistKey) {
                    chosenIndex = i
                    break
                }
            }
            if (chosenIndex == -1) {
                for (i in remaining.indices) {
                    val key = artistKey(remaining[i].artist)
                    if ((artistCounts[key] ?: 0) < maxPerArtist) {
                        chosenIndex = i
                        break
                    }
                }
            }
            if (chosenIndex == -1) break

            val song = remaining.removeAt(chosenIndex)
            val key = artistKey(song.artist)
            artistCounts[key] = (artistCounts[key] ?: 0) + 1
            lastArtistKey = key
            picked.add(song)
        }
        return picked
    }

    private fun buildDailyMixesInternal(
        allSongs: List<Song>,
        profile: UserAffinityProfile
    ): List<SmartPlaylist> {
        if (allSongs.isEmpty()) return emptyList()

        val mixes = mutableListOf<SmartPlaylist>()
        val usedSongIds = HashSet<Long>()

        val genreGroups = HashMap<String, MutableList<Song>>()
        for (song in allSongs) {
            val macroGenre = GenreNormalizer.normalize(song.genre) ?: continue
            genreGroups.getOrPut(macroGenre) { mutableListOf() }.add(song)
        }

        val totalGenreTagged = genreGroups.values.sumOf { it.size }
        val validGenres = genreGroups.entries
            .filter { (_, list) -> list.size >= 3 }
            .sortedByDescending { (genre, list) ->
                (profile.genreScore[genre] ?: 0.0) * 10.0 + list.size
            }

        var mixNumber = 1
        for (index in validGenres.indices) {
            if (mixNumber > 4) break
            val (genre, genreSongs) = validGenres[index]

            // Max 1 mix per canonical macro-genre
            val rankedCandidates = genreSongs
                .sortedByDescending { song ->
                    val plays = profile.playCountBySongId[song.id] ?: 0
                    val discoveryBalance = if (plays == 0) 2.5 else plays * 1.5
                    scoreSong(song, profile) + discoveryBalance
                }
            val primaryMixSongs = interleaveByArtist(rankedCandidates, maxTracks = 25, maxPerArtist = 4)

            if (primaryMixSongs.isNotEmpty()) {
                val artistsPreview = primaryMixSongs
                    .asSequence()
                    .map { it.artist }
                    .distinctBy { artistKey(it) }
                    .take(3)
                    .joinToString(", ")
                mixes.add(
                    SmartPlaylist(
                        id = "daily_mix_$mixNumber",
                        title = "Mix $genre",
                        subtitle = artistsPreview,
                        description = "Un mix di $genre selezionato su misura per te: $artistsPreview e altro.",
                        badgeText = "DAILY MIX 0$mixNumber",
                        accentColor = mixColors[(mixNumber - 1) % mixColors.size],
                        songs = primaryMixSongs
                    )
                )
                for (song in primaryMixSongs) usedSongIds.add(song.id)
                mixNumber++
            }

            // Second mix for the top macro-genre only if it dominates (>= 55%) and has >= 24 tracks
            if (
                index == 0 &&
                mixNumber <= 4 &&
                totalGenreTagged > 0 &&
                genreSongs.size >= 24 &&
                (genreSongs.size.toDouble() / totalGenreTagged.toDouble()) >= 0.55
            ) {
                val discoveryPool = genreSongs
                    .filter { it.id !in usedSongIds }
                    .sortedByDescending { song -> scoreSong(song, profile, favorDiscovery = true) }
                val discoveryMixSongs = interleaveByArtist(discoveryPool, maxTracks = 25, maxPerArtist = 4)
                if (discoveryMixSongs.size >= 5) {
                    val artistsPreview = discoveryMixSongs
                        .asSequence()
                        .map { it.artist }
                        .distinctBy { artistKey(it) }
                        .take(3)
                        .joinToString(", ")
                    mixes.add(
                        SmartPlaylist(
                            id = "daily_mix_$mixNumber",
                            title = "Mix $genre • Scoperte",
                            subtitle = artistsPreview,
                            description = "Nuove tracce e gemme di $genre dalla tua libreria: $artistsPreview e altro.",
                            badgeText = "DAILY MIX 0$mixNumber",
                            accentColor = mixColors[(mixNumber - 1) % mixColors.size],
                            songs = discoveryMixSongs
                        )
                    )
                    for (song in discoveryMixSongs) usedSongIds.add(song.id)
                    mixNumber++
                }
            }
        }

        if (mixNumber <= 4) {
            val remainingSongs = allSongs.filter { it.id !in usedSongIds }
            val pool = if (remainingSongs.size >= 4) remainingSongs else allSongs
            val knownArtistsOnly = pool.filter {
                !it.artist.equals(LocalMetadataCleaner.UNKNOWN_ARTIST, ignoreCase = true)
            }
            val clusterSource = if (knownArtistsOnly.size >= 4) knownArtistsOnly else pool

            val byArtist = clusterSource
                .groupBy { artistKey(it.artist) }
                .entries
                .sortedByDescending { (aKey, list) ->
                    (profile.artistScore[aKey] ?: 0.0) * 10.0 + list.size
                }

            val chunkCount = (4 - mixNumber + 1).coerceAtLeast(1)
            val chunkSize = (byArtist.size.coerceAtLeast(1) + chunkCount - 1) / chunkCount
            val artistGroups = byArtist.chunked(chunkSize)

            for (group in artistGroups) {
                if (mixNumber > 4) break
                val clusterCandidates = group.asSequence()
                    .flatMap { it.value.asSequence() }
                    .distinctBy { it.id }
                    .sortedByDescending { scoreSong(it, profile) }
                    .toList()
                val clusterSongs = interleaveByArtist(clusterCandidates, maxTracks = 25, maxPerArtist = 4)

                if (clusterSongs.isNotEmpty()) {
                    val artistsPreview = clusterSongs
                        .asSequence()
                        .map { it.artist }
                        .distinctBy { artistKey(it) }
                        .take(3)
                        .joinToString(", ")
                    mixes.add(
                        SmartPlaylist(
                            id = "daily_mix_$mixNumber",
                            title = "Daily Mix $mixNumber",
                            subtitle = artistsPreview,
                            description = "Mix creato per te con $artistsPreview e brani della tua libreria.",
                            badgeText = "DAILY MIX 0$mixNumber",
                            accentColor = mixColors[(mixNumber - 1) % mixColors.size],
                            songs = clusterSongs
                        )
                    )
                    mixNumber++
                }
            }
        }

        return mixes
    }

    private fun buildMadeForYouInternal(
        allSongs: List<Song>,
        history: List<PlayHistoryEntity>,
        profile: UserAffinityProfile,
        now: Long
    ): List<SmartPlaylist> {
        if (allSongs.isEmpty()) return emptyList()

        val thirtyDaysAgo = now - 30L * 24L * 60L * 60L * 1000L
        val result = mutableListOf<SmartPlaylist>()

        // 1. In ripetizione
        val recentCounts = HashMap<Long, Int>()
        for (entry in history) {
            if (entry.playedAt >= thirtyDaysAgo) {
                recentCounts[entry.songId] = (recentCounts[entry.songId] ?: 0) + 1
            }
        }

        val onRepeatSongs = allSongs
            .asSequence()
            .filter { (recentCounts[it.id] ?: 0) > 0 || (profile.playCountBySongId[it.id] ?: 0) > 0 || it.isFavorite }
            .sortedWith(
                compareByDescending<Song> { recentCounts[it.id] ?: 0 }
                    .thenByDescending { profile.playCountBySongId[it.id] ?: 0 }
                    .thenByDescending { if (it.isFavorite) 1 else 0 }
            )
            .take(25)
            .toList()
            .ifEmpty { allSongs.take(15) }

        result.add(
            SmartPlaylist(
                id = "on_repeat",
                title = "In ripetizione",
                subtitle = "I brani che stai ascoltando di più",
                description = "Le tracce che hai messo in loop negli ultimi 30 giorni.",
                badgeText = "ON REPEAT",
                accentColor = 0xFF148A08L,
                songs = onRepeatSongs
            )
        )

        // 2. Gemme nascoste
        val hiddenGemCandidates = allSongs
            .asSequence()
            .filter { (profile.playCountBySongId[it.id] ?: 0) <= 1 }
            .sortedByDescending { song -> scoreSong(song, profile, favorDiscovery = true, nowMs = now) }
            .toList()
        val hiddenGems = interleaveByArtist(hiddenGemCandidates, maxTracks = 25, maxPerArtist = 3)
            .ifEmpty { allSongs.reversed().take(20) }

        result.add(
            SmartPlaylist(
                id = "hidden_gems",
                title = "Gemme nascoste",
                subtitle = "Brani poco ascoltati in base ai tuoi gusti",
                description = "Tracce della tua libreria affini ai tuoi artisti e generi preferiti.",
                badgeText = "SCOPERTE",
                accentColor = 0xFF7358FFL,
                songs = hiddenGems
            )
        )

        // 3. Torna ad ascoltare
        val previouslyPlayed = allSongs.filter { it.id in profile.lastPlayedBySongId }
        val rewindSource = if (previouslyPlayed.isNotEmpty()) previouslyPlayed else allSongs
        val rewindCandidates = rewindSource
            .sortedWith(
                compareByDescending<Song> { song ->
                    val lastPlayed = profile.lastPlayedBySongId[song.id] ?: now
                    val ageDays = ((now - lastPlayed).coerceAtLeast(0L) / (24L * 60L * 60L * 1000L)).toDouble()
                    val plays = profile.playCountBySongId[song.id] ?: 0
                    (ageDays * 0.4) + (plays * 1.5)
                }.thenByDescending { if (it.isFavorite) 1 else 0 }
            )
        val rewindSongs = interleaveByArtist(rewindCandidates, maxTracks = 25, maxPerArtist = 4)

        result.add(
            SmartPlaylist(
                id = "repeat_rewind",
                title = "Torna ad ascoltare",
                subtitle = "I tuoi classici passati da riscoprire",
                description = "Brani che hai apprezzato in passato e che meritano un altro ascolto.",
                badgeText = "REWIND",
                accentColor = 0xFF0D73ECL,
                songs = rewindSongs
            )
        )

        // 4. Time Capsule / Sessione Lunga
        val songsWithYear = allSongs.filter { (it.year ?: 0) > 0 }
        val flashbackSongs = if (songsWithYear.isNotEmpty()) {
            songsWithYear.sortedBy { it.year }.take(25)
        } else {
            allSongs.sortedByDescending { it.duration }.take(25)
        }

        result.add(
            SmartPlaylist(
                id = "flashback_mix",
                title = if (songsWithYear.isNotEmpty()) "Time Capsule" else "Sessione Lunga",
                subtitle = if (songsWithYear.isNotEmpty()) {
                    "Un tuffo nel passato dai tuoi archivi"
                } else {
                    "I brani perfetti per un ascolto continuo"
                },
                description = "Selezione curata automaticamente dalla tua collezione locale.",
                badgeText = "CAPSULE",
                accentColor = 0xFFE8115BL,
                songs = flashbackSongs
            )
        )

        return result
    }

    private fun buildBecauseYouListenedToInternal(
        allSongs: List<Song>,
        songMap: Map<Long, Song>,
        history: List<PlayHistoryEntity>,
        profile: UserAffinityProfile
    ): Pair<String, List<Song>>? {
        if (allSongs.isEmpty()) return null

        val targetArtist = history
            .asSequence()
            .mapNotNull { songMap[it.songId]?.artist }
            .firstOrNull { !it.equals(LocalMetadataCleaner.UNKNOWN_ARTIST, ignoreCase = true) }
            ?: allSongs.firstOrNull {
                it.isFavorite && !it.artist.equals(LocalMetadataCleaner.UNKNOWN_ARTIST, ignoreCase = true)
            }?.artist
            ?: allSongs
                .filter { !it.artist.equals(LocalMetadataCleaner.UNKNOWN_ARTIST, ignoreCase = true) }
                .groupBy { artistKey(it.artist) }
                .maxByOrNull { it.value.size }
                ?.value?.firstOrNull()?.artist
            ?: return null

        val targetKey = artistKey(targetArtist)
        val targetArtistSongs = allSongs.filter { artistKey(it.artist) == targetKey }

        val artistGenres = targetArtistSongs
            .asSequence()
            .mapNotNull { GenreNormalizer.normalize(it.genre) }
            .toSet()

        val artistYears = targetArtistSongs.mapNotNull { it.year?.takeIf { y -> y > 0 } }
        val avgArtistYear = if (artistYears.isNotEmpty()) artistYears.average().toInt() else null

        val topTargetTracks = targetArtistSongs
            .sortedByDescending { scoreSong(it, profile) }
            .take(4)

        val relatedOtherArtists = allSongs
            .asSequence()
            .filter { song ->
                if (artistKey(song.artist) == targetKey) return@filter false
                val songGenre = GenreNormalizer.normalize(song.genre)
                val genreMatch = artistGenres.isNotEmpty() && songGenre in artistGenres
                val eraMatch = avgArtistYear != null && song.year != null && abs(song.year - avgArtistYear) <= 5
                genreMatch || eraMatch
            }
            .sortedByDescending { candidate ->
                var score = scoreSong(candidate, profile)
                val songGenre = GenreNormalizer.normalize(candidate.genre)
                if (artistGenres.isNotEmpty() && songGenre in artistGenres) score += 8.0
                if (avgArtistYear != null && candidate.year != null) {
                    val diff = abs(candidate.year - avgArtistYear)
                    score += (4.0 - diff * 0.6).coerceAtLeast(0.0)
                }
                score
            }
            .toList()

        val combined = interleaveByArtist(
            topTargetTracks + relatedOtherArtists,
            maxTracks = 15,
            maxPerArtist = 4
        )

        if (combined.isEmpty()) return null
        return targetArtist to combined
    }

    fun buildSongRadio(
        seed: Song,
        allSongs: List<Song>,
        history: List<PlayHistoryEntity>
    ): List<Song> {
        if (allSongs.isEmpty()) return listOf(seed)
        val songMap = allSongs.associateBy { it.id }
        val profile = buildAffinityProfile(allSongs, songMap, history)
        val seedArtistKey = artistKey(seed.artist)
        val seedGenre = GenreNormalizer.normalize(seed.genre)
        val seedCoPlays = profile.coPlayAffinity[seed.id] ?: emptyMap()

        val rankedCandidates = allSongs
            .asSequence()
            .filter { it.id != seed.id }
            .sortedByDescending { candidate ->
                var score = 0.0
                if (artistKey(candidate.artist) == seedArtistKey) score += 12.0
                val candidateGenre = GenreNormalizer.normalize(candidate.genre)
                if (seedGenre != null && candidateGenre == seedGenre) score += 8.0
                val coPlays = seedCoPlays[candidate.id] ?: 0
                if (coPlays > 0) score += (coPlays * 2.5).coerceAtMost(10.0)
                if (seed.albumId > 0L && candidate.albumId == seed.albumId) score += 3.0
                if (seed.year != null && candidate.year != null) {
                    val yearDiff = abs(seed.year - candidate.year)
                    score += (5.0 - yearDiff * 0.5).coerceAtLeast(0.0)
                }
                score += scoreSong(candidate, profile) * 0.4
                score
            }
            .toList()

        val diverseCandidates = interleaveByArtist(rankedCandidates, maxTracks = 24, maxPerArtist = 3)
        return listOf(seed) + diverseCandidates
    }

    fun computeWrappedStats(
        allSongs: List<Song>,
        history: List<PlayHistoryEntity>,
        fromTimestamp: Long,
        toTimestamp: Long = Long.MAX_VALUE
    ): WrappedStats {
        val songMap = allSongs.associateBy { it.id }
        val effectiveEntries = history
            .asSequence()
            .filter { it.playedAt in fromTimestamp..toTimestamp }
            .mapNotNull { entry ->
                val song = songMap[entry.songId] ?: return@mapNotNull null
                Triple(song, entry.playedAt, entry.completionPercent)
            }
            .sortedBy { it.second }
            .toList()

        val totalPlays = effectiveEntries.size
        val totalDurationMs = effectiveEntries.sumOf { (song, _, _) -> song.duration }
        val totalMinutes = (totalDurationMs / 60_000L).coerceAtLeast(
            if (totalPlays > 0) 1L else 0L
        )
        val totalHours = totalMinutes / 60f

        val uniqueSongsExplored = effectiveEntries.asSequence().map { it.first.id }.distinct().count()
        val uniqueArtistsExplored = effectiveEntries.asSequence().map { artistKey(it.first.artist) }.distinct().count()
        val favoriteSongsCount = allSongs.count { it.isFavorite }

        val songPlayCounts = effectiveEntries.groupingBy { it.first.id }.eachCount()
        val topSongs = if (songPlayCounts.isNotEmpty()) {
            songPlayCounts.entries
                .sortedByDescending { it.value }
                .take(5)
                .mapNotNull { (songId, count) ->
                    val song = songMap[songId] ?: return@mapNotNull null
                    SongStat(
                        song = song,
                        playCount = count,
                        minutesListened = ((song.duration * count) / 60_000L).coerceAtLeast(1L)
                    )
                }
        } else {
            allSongs
                .sortedByDescending { if (it.isFavorite) 1 else 0 }
                .take(5)
                .map { song ->
                    SongStat(song = song, playCount = 0, minutesListened = 0L)
                }
        }

        val playsByArtistKey = effectiveEntries.groupBy { artistKey(it.first.artist) }
        val topArtists = if (playsByArtistKey.isNotEmpty()) {
            playsByArtistKey.entries
                .sortedByDescending { it.value.size }
                .take(5)
                .map { (aKey, artistPlays) ->
                    val displayName = artistPlays
                        .groupingBy { it.first.artist.trim() }
                        .eachCount()
                        .maxByOrNull { it.value }
                        ?.key
                        ?: artistPlays.first().first.artist
                    val minutes = (artistPlays.sumOf { it.first.duration } / 60_000L).coerceAtLeast(1L)
                    val topSong = artistPlays
                        .groupingBy { it.first }
                        .eachCount()
                        .maxByOrNull { it.value }
                        ?.key
                    val libraryArtistSongs = allSongs.filter { artistKey(it.artist) == aKey }
                    ArtistStat(
                        name = displayName,
                        playCount = artistPlays.size,
                        minutesListened = minutes,
                        songCount = libraryArtistSongs.size,
                        topSong = topSong ?: libraryArtistSongs.firstOrNull(),
                        artworkUri = topSong?.albumArtUri
                            ?: libraryArtistSongs.firstNotNullOfOrNull { it.albumArtUri }
                    )
                }
        } else {
            allSongs
                .groupBy { artistKey(it.artist) }
                .entries
                .sortedByDescending { it.value.size }
                .take(5)
                .map { (_, artistSongs) ->
                    val displayName = artistSongs
                        .groupingBy { it.artist.trim() }
                        .eachCount()
                        .maxByOrNull { it.value }
                        ?.key
                        ?: artistSongs.first().artist
                    ArtistStat(
                        name = displayName,
                        playCount = 0,
                        minutesListened = 0L,
                        songCount = artistSongs.size,
                        topSong = artistSongs.firstOrNull(),
                        artworkUri = artistSongs.firstNotNullOfOrNull { it.albumArtUri }
                    )
                }
        }

        // Top Albums (escludendo "Album sconosciuto" se presenti album reali)
        val validAlbumEntries = effectiveEntries.filter {
            !it.first.album.equals(LocalMetadataCleaner.UNKNOWN_ALBUM, ignoreCase = true)
        }
        val topAlbums = if (validAlbumEntries.isNotEmpty()) {
            validAlbumEntries
                .groupBy { "${it.first.album.trim().lowercase(Locale.ROOT)}|${artistKey(it.first.artist)}" }
                .entries
                .sortedByDescending { it.value.size }
                .take(3)
                .map { (_, plays) ->
                    val sample = plays.first().first
                    AlbumStat(
                        name = sample.album,
                        artist = sample.artist,
                        playCount = plays.size,
                        minutesListened = (plays.sumOf { it.first.duration } / 60_000L).coerceAtLeast(1L),
                        artworkUri = plays.firstNotNullOfOrNull { it.first.albumArtUri }
                    )
                }
        } else {
            allSongs
                .filter { !it.album.equals(LocalMetadataCleaner.UNKNOWN_ALBUM, ignoreCase = true) }
                .groupBy { "${it.album.trim().lowercase(Locale.ROOT)}|${artistKey(it.artist)}" }
                .entries
                .sortedByDescending { it.value.size }
                .take(3)
                .map { (_, songsInAlbum) ->
                    val sample = songsInAlbum.first()
                    AlbumStat(
                        name = sample.album,
                        artist = sample.artist,
                        playCount = 0,
                        minutesListened = (songsInAlbum.sumOf { it.duration } / 60_000L).coerceAtLeast(1L),
                        artworkUri = songsInAlbum.firstNotNullOfOrNull { it.albumArtUri }
                    )
                }
        }

        val genreSource = if (effectiveEntries.isNotEmpty()) {
            effectiveEntries.mapNotNull { GenreNormalizer.normalize(it.first.genre) }
        } else {
            allSongs.mapNotNull { GenreNormalizer.normalize(it.genre) }
        }

        val genreCounts = genreSource.groupingBy { it }.eachCount()
        val totalGenreEntries = genreCounts.values.sum().coerceAtLeast(1)
        val topGenres = genreCounts.entries
            .sortedByDescending { it.value }
            .take(5)
            .map { (genre, count) ->
                GenreStat(
                    name = genre,
                    playCount = count,
                    percentage = (count.toFloat() / totalGenreEntries.toFloat())
                )
            }

        val timestamps = effectiveEntries.map { it.second }
        val (timeOfDayDistribution, peakHour, peakPeriodPair) = computeTimeOfDayDistribution(timestamps)
        val (peakTitle, peakSubtitle) = peakPeriodPair
        val (favoriteWeekday, weekdayDistribution) = computeWeekdayDistribution(timestamps)
        val longestStreakDays = computeLongestStreakDays(timestamps)

        // Giorni attivi & Giorno record
        val cal = Calendar.getInstance()
        val playsByDay = HashMap<Long, MutableList<Pair<Song, Long>>>()
        for ((song, ts, _) in effectiveEntries) {
            val dayIdx = localEpochDay(cal, ts)
            playsByDay.getOrPut(dayIdx) { mutableListOf() }.add(song to ts)
        }
        val activeDays = playsByDay.size
        val avgMinutesPerActiveDay = if (activeDays > 0) (totalMinutes / activeDays).toInt().coerceAtLeast(1) else 0
        var peakDayLabel = ""
        var peakDayPlays = 0
        var peakDayMinutes = 0L
        var mostRepeatedDaySongTitle: String? = null
        var mostRepeatedDaySongArtist: String? = null
        var mostRepeatedDayCount = 0

        for ((_, dayList) in playsByDay) {
            if (dayList.size > peakDayPlays) {
                peakDayPlays = dayList.size
                peakDayMinutes = (dayList.sumOf { it.first.duration } / 60_000L).coerceAtLeast(1L)
                cal.timeInMillis = dayList.first().second
                val dayOfMonth = cal.get(Calendar.DAY_OF_MONTH)
                val shortMonth = italianMonths.getOrElse(cal.get(Calendar.MONTH)) { "" }.take(3)
                peakDayLabel = "$dayOfMonth $shortMonth"
            }
            val topSongInDay = dayList.groupingBy { it.first.id }.eachCount().maxByOrNull { it.value }
            if (topSongInDay != null && topSongInDay.value > mostRepeatedDayCount) {
                mostRepeatedDayCount = topSongInDay.value
                val songObj = songMap[topSongInDay.key]
                mostRepeatedDaySongTitle = songObj?.title
                mostRepeatedDaySongArtist = songObj?.artist
            }
        }
        if (mostRepeatedDayCount < 2) {
            mostRepeatedDaySongTitle = null
            mostRepeatedDaySongArtist = null
            mostRepeatedDayCount = 0
        }

        // Binge artist consecutivo
        var longestBingeName: String? = null
        var longestBingeCount = 0
        var currentBingeKey = ""
        var currentBingeDisplay = ""
        var currentBingeCount = 0
        for ((song, _, _) in effectiveEntries) {
            val key = artistKey(song.artist)
            if (key == currentBingeKey) {
                currentBingeCount++
            } else {
                currentBingeKey = key
                currentBingeDisplay = song.artist
                currentBingeCount = 1
            }
            if (currentBingeCount > longestBingeCount &&
                !currentBingeDisplay.equals(LocalMetadataCleaner.UNKNOWN_ARTIST, ignoreCase = true)
            ) {
                longestBingeCount = currentBingeCount
                longestBingeName = currentBingeDisplay
            }
        }
        if (longestBingeCount < 3) {
            longestBingeName = null
            longestBingeCount = 0
        }

        val topArtistShare = if (totalPlays > 0 && topArtists.isNotEmpty()) {
            topArtists.first().playCount.toFloat() / totalPlays.toFloat()
        } else 0f
        val topArtistSharePercent = (topArtistShare * 100f).roundToInt()
        val topArtistFanBadge = when {
            topArtists.isEmpty() || totalPlays == 0 -> ""
            topArtistSharePercent >= 35 -> "Top 0,5% Superfan"
            topArtistSharePercent >= 20 -> "Top 1% Fan"
            topArtistSharePercent >= 12 -> "Top 5% Fan"
            else -> "Ascoltatore Fedele"
        }

        val weightedYears = if (effectiveEntries.isNotEmpty()) {
            effectiveEntries.mapNotNull { it.first.year?.takeIf { y -> y in 1900..2100 } }
        } else {
            allSongs.mapNotNull { it.year?.takeIf { y -> y in 1900..2100 } }
        }
        val (averageReleaseYear, dominantDecade, eraBadge) = computeMusicalEra(weightedYears)

        val averageCompletionPercent = if (effectiveEntries.isNotEmpty()) {
            effectiveEntries.map { it.third.coerceIn(0, 100) }.average().roundToInt()
        } else 0

        val libraryCoveragePercent = if (allSongs.isNotEmpty()) {
            ((uniqueSongsExplored.toFloat() / allSongs.size.toFloat()) * 100f)
                .roundToInt()
                .coerceIn(0, 100)
        } else 0

        val diversityScore = computeDiversityScore(
            totalPlays = totalPlays,
            uniqueSongs = uniqueSongsExplored,
            uniqueArtists = uniqueArtistsExplored,
            genrePercentages = topGenres.map { it.percentage }
        )

        val funTimeComparison = computeFunTimeComparison(totalMinutes)
        val (musicAuraLabel, musicAuraColors) = computeMusicAura(
            topGenres = topGenres.map { it.name },
            peakHour = peakHour
        )

        val (personalityTitle, personalityDesc) = computePersonality(
            totalPlays = totalPlays,
            uniqueSongs = uniqueSongsExplored,
            uniqueArtists = uniqueArtistsExplored,
            favoriteCount = favoriteSongsCount,
            topArtistShare = topArtistShare
        )

        val funFacts = buildWrappedFunFacts(
            totalPlays = totalPlays,
            totalMinutes = totalMinutes,
            longestStreakDays = longestStreakDays,
            peakDayLabel = peakDayLabel,
            peakDayPlays = peakDayPlays,
            favoriteWeekday = favoriteWeekday,
            mostRepeatedDaySongTitle = mostRepeatedDaySongTitle,
            mostRepeatedDayCount = mostRepeatedDayCount,
            longestBingeName = longestBingeName,
            longestBingeCount = longestBingeCount,
            dominantDecade = dominantDecade,
            averageReleaseYear = averageReleaseYear,
            libraryCoveragePercent = libraryCoveragePercent,
            uniqueSongsExplored = uniqueSongsExplored,
            libraryTotalSongs = allSongs.size,
            averageCompletionPercent = averageCompletionPercent,
            topArtistName = topArtists.firstOrNull()?.name,
            topArtistSharePercent = topArtistSharePercent
        )

        return WrappedStats(
            totalMinutes = totalMinutes,
            totalPlays = totalPlays,
            uniqueSongsExplored = uniqueSongsExplored,
            uniqueArtistsExplored = uniqueArtistsExplored,
            favoriteSongsCount = favoriteSongsCount,
            topArtists = topArtists,
            topSongs = topSongs,
            topGenres = topGenres,
            peakPeriodTitle = peakTitle,
            peakPeriodSubtitle = peakSubtitle,
            personalityTitle = personalityTitle,
            personalityDescription = personalityDesc,
            totalHours = totalHours,
            activeDays = activeDays,
            avgMinutesPerActiveDay = avgMinutesPerActiveDay,
            longestStreakDays = longestStreakDays,
            peakDayLabel = peakDayLabel,
            peakDayPlays = peakDayPlays,
            peakDayMinutes = peakDayMinutes,
            peakHour = peakHour,
            favoriteWeekday = favoriteWeekday,
            weekdayDistribution = weekdayDistribution,
            timeOfDayDistribution = timeOfDayDistribution,
            topAlbums = topAlbums,
            topArtistSharePercent = topArtistSharePercent,
            topArtistFanBadge = topArtistFanBadge,
            mostRepeatedDaySongTitle = mostRepeatedDaySongTitle,
            mostRepeatedDaySongArtist = mostRepeatedDaySongArtist,
            mostRepeatedDayCount = mostRepeatedDayCount,
            longestArtistBingeName = longestBingeName,
            longestArtistBingeCount = longestBingeCount,
            averageReleaseYear = averageReleaseYear,
            dominantDecade = dominantDecade,
            eraBadge = eraBadge,
            averageCompletionPercent = averageCompletionPercent,
            libraryCoveragePercent = libraryCoveragePercent,
            diversityScore = diversityScore,
            funTimeComparison = funTimeComparison,
            musicAuraLabel = musicAuraLabel,
            musicAuraColors = musicAuraColors,
            funFacts = funFacts
        )
    }

    internal fun computeLongestStreakDays(timestamps: List<Long>): Int {
        if (timestamps.isEmpty()) return 0
        val cal = Calendar.getInstance()
        val uniqueDays = timestamps
            .map { localEpochDay(cal, it) }
            .distinct()
            .sorted()
        var best = 1
        var current = 1
        for (i in 1 until uniqueDays.size) {
            if (uniqueDays[i] == uniqueDays[i - 1] + 1L) {
                current++
                if (current > best) best = current
            } else {
                current = 1
            }
        }
        return best
    }

    internal fun computeWeekdayDistribution(timestamps: List<Long>): Pair<String, List<WeekdayStat>> {
        val dayMeta = listOf(
            Calendar.MONDAY to ("Lun" to "Lunedì"),
            Calendar.TUESDAY to ("Mar" to "Martedì"),
            Calendar.WEDNESDAY to ("Mer" to "Mercoledì"),
            Calendar.THURSDAY to ("Gio" to "Giovedì"),
            Calendar.FRIDAY to ("Ven" to "Venerdì"),
            Calendar.SATURDAY to ("Sab" to "Sabato"),
            Calendar.SUNDAY to ("Dom" to "Domenica")
        )
        val counts = IntArray(7)
        val cal = Calendar.getInstance()
        for (ts in timestamps) {
            cal.timeInMillis = ts
            val idx = when (cal.get(Calendar.DAY_OF_WEEK)) {
                Calendar.MONDAY -> 0
                Calendar.TUESDAY -> 1
                Calendar.WEDNESDAY -> 2
                Calendar.THURSDAY -> 3
                Calendar.FRIDAY -> 4
                Calendar.SATURDAY -> 5
                else -> 6
            }
            counts[idx]++
        }
        val maxCount = counts.maxOrNull()?.coerceAtLeast(1) ?: 1
        val list = dayMeta.mapIndexed { idx, (_, labels) ->
            WeekdayStat(
                shortLabel = labels.first,
                fullLabel = labels.second,
                playCount = counts[idx],
                ratio = if (timestamps.isEmpty()) 0f else counts[idx].toFloat() / maxCount.toFloat()
            )
        }
        val fav = if (timestamps.isEmpty()) {
            ""
        } else {
            val bestIdx = counts.indices.maxByOrNull { counts[it] } ?: 0
            dayMeta[bestIdx].second.second
        }
        return fav to list
    }

    internal fun computeTimeOfDayDistribution(
        timestamps: List<Long>
    ): Triple<List<TimeSlotStat>, Int?, Pair<String, String>> {
        if (timestamps.isEmpty()) {
            val emptySlots = listOf(
                TimeSlotStat("Mattina", "06-12", 0, 0f),
                TimeSlotStat("Pomeriggio", "12-18", 0, 0f),
                TimeSlotStat("Sera", "18-23", 0, 0f),
                TimeSlotStat("Notte", "23-06", 0, 0f)
            )
            return Triple(
                emptySlots,
                null,
                "Pronto per iniziare" to "Ascolta qualche brano per scoprire i tuoi orari preferiti"
            )
        }

        var morning = 0
        var afternoon = 0
        var evening = 0
        var night = 0
        val hourCounts = IntArray(24)
        val cal = Calendar.getInstance()

        for (ts in timestamps) {
            cal.timeInMillis = ts
            val hour = cal.get(Calendar.HOUR_OF_DAY)
            hourCounts[hour]++
            when (hour) {
                in 6..11 -> morning++
                in 12..17 -> afternoon++
                in 18..22 -> evening++
                else -> night++
            }
        }

        val total = timestamps.size.toFloat().coerceAtLeast(1f)
        val slots = listOf(
            TimeSlotStat("Mattina", "06-12", morning, morning / total),
            TimeSlotStat("Pomeriggio", "12-18", afternoon, afternoon / total),
            TimeSlotStat("Sera", "18-23", evening, evening / total),
            TimeSlotStat("Notte", "23-06", night, night / total)
        )
        val peakHour = hourCounts.indices.maxByOrNull { hourCounts[it] }
        val peakPair = when (maxOf(morning, afternoon, evening, night)) {
            morning -> "Mattiniero Sonoro" to "Dai il meglio tra le 06:00 e le 12:00 ($morning ascolti)"
            afternoon -> "Ritmo Pomeridiano" to "La tua fascia d'oro è il pomeriggio ($afternoon ascolti)"
            evening -> "Aura Serale" to "Ami rilassarti con la musica di sera ($evening ascolti)"
            else -> "Nottambulo della Musica" to "Le tue sessioni migliori avengono di notte ($night ascolti)"
        }
        return Triple(slots, peakHour, peakPair)
    }

    internal fun computeFunTimeComparison(totalMinutes: Long): String = when {
        totalMinutes <= 0L -> "Premi play per iniziare la tua storia sonora"
        totalMinutes < 45L -> "Come l'ascolto completo di un disco da vinile"
        totalMinutes < 120L -> "Più lungo di una partita di calcio o di un live set"
        totalMinutes < 360L -> {
            val movies = (totalMinutes / 110L).coerceAtLeast(1L)
            "Equivale a $movies film interi al cinema senza pause"
        }
        totalMinutes < 1440L -> {
            val hours = (totalMinutes / 60L).coerceAtLeast(1L)
            "Come un volo intercontinentale di $hours ore con le cuffie"
        }
        else -> {
            val days = (totalMinutes / 1440L).coerceAtLeast(1L)
            "Oltre $days giorni interi di musica non-stop"
        }
    }

    internal fun computeDiversityScore(
        totalPlays: Int,
        uniqueSongs: Int,
        uniqueArtists: Int,
        genrePercentages: List<Float>
    ): Int {
        if (totalPlays <= 0) return 0
        val songRatio = (uniqueSongs.toDouble() / totalPlays.toDouble()).coerceIn(0.0, 1.0)
        val artistVariety = ((uniqueArtists.toDouble() / maxOf(1, uniqueSongs).toDouble()) * 0.5 +
            (uniqueArtists.toDouble() / 15.0).coerceAtMost(1.0) * 0.5).coerceIn(0.0, 1.0)

        val genreEntropy = when {
            genrePercentages.size <= 1 -> if (genrePercentages.size == 1) 0.2 else 0.0
            else -> {
                val sumP = genrePercentages.sum().coerceAtLeast(0.0001f)
                var h = 0.0
                for (rawP in genrePercentages) {
                    val p = (rawP / sumP).toDouble()
                    if (p > 0.0) h -= p * ln(p)
                }
                (h / ln(genrePercentages.size.toDouble())).coerceIn(0.0, 1.0)
            }
        }

        val combined = (songRatio * 30.0) + (artistVariety * 35.0) + (genreEntropy * 35.0)
        return combined.roundToInt().coerceIn(5, 100)
    }

    internal fun computeMusicAura(
        topGenres: List<String>,
        peakHour: Int?
    ): Pair<String, List<Long>> {
        val isNight = peakHour != null && (peakHour >= 22 || peakHour < 6)
        val primary = topGenres.firstOrNull()
        return when (primary) {
            GenreNormalizer.ELETTRONICA -> if (isNight) {
                "Neon Sintetico" to listOf(0xFF00E5FFL, 0xFF7358FFL, 0xFFE8115BL)
            } else {
                "Pulsazione Elettrica" to listOf(0xFF1ED760L, 0xFF00B4D8L, 0xFF7358FFL)
            }
            GenreNormalizer.ROCK, GenreNormalizer.METAL ->
                "Fiamma Ribelle" to listOf(0xFFE13300L, 0xFFE8115BL, 0xFF7358FFL)
            GenreNormalizer.HIP_HOP_RAP ->
                "Vibrazione Urbana" to listOf(0xFFBC5900L, 0xFFFFB703L, 0xFF7358FFL)
            GenreNormalizer.POP ->
                "Luce Cristallina" to listOf(0xFFE8115BL, 0xFFFF6B9DL, 0xFF1ED760L)
            GenreNormalizer.INDIE_ALT ->
                "Nebulosa Indie" to listOf(0xFF7358FFL, 0xFF4CC9F0L, 0xFF1ED760L)
            GenreNormalizer.JAZZ_BLUES, GenreNormalizer.RNB_SOUL ->
                "Velluto Notturno" to listOf(0xFF9D4EDDL, 0xFFE0AAFFL, 0xFF0D73ECL)
            GenreNormalizer.LATINO, GenreNormalizer.REGGAE_SKA ->
                "Onda Solare" to listOf(0xFFFB8500L, 0xFF1ED760L, 0xFFE8115BL)
            GenreNormalizer.CLASSICA, GenreNormalizer.FOLK_CANTAUTORI, GenreNormalizer.COLONNE_SONORE ->
                "Armonia Dorata" to listOf(0xFF0D73ECL, 0xFF56CFE1L, 0xFF7358FFL)
            else -> if (isNight) {
                "Frequenza Notturna" to listOf(0xFF450AF5L, 0xFF7358FFL, 0xFF1ED760L)
            } else {
                "Spettro Smeraldo" to listOf(0xFF1ED760L, 0xFF0D73ECL, 0xFF7358FFL)
            }
        }
    }

    internal fun computeMusicalEra(weightedYears: List<Int>): Triple<Int?, String?, String> {
        val valid = weightedYears.filter { it in 1900..2100 }
        if (valid.isEmpty()) return Triple(null, null, "Esploratore Senza Tempo")

        val avgYear = valid.average().roundToInt()
        val topDecade = valid
            .groupingBy { (it / 10) * 10 }
            .eachCount()
            .maxByOrNull { it.value }
            ?.key
        val decadeLabel = topDecade?.let { "Anni $it" }

        val badge = when {
            avgYear < 1985 -> "Anima Vintage"
            avgYear < 2000 -> "Nostalgico '90"
            avgYear < 2010 -> "Generazione 2000"
            avgYear < 2020 -> "Sound Moderno"
            else -> "Sulla Cresta dell'Onda"
        }
        return Triple(avgYear, decadeLabel, badge)
    }

    private fun localEpochDay(cal: Calendar, timestampMs: Long): Long {
        cal.timeInMillis = timestampMs
        val offset = cal.timeZone.getOffset(timestampMs)
        return (timestampMs + offset) / 86_400_000L
    }

    private fun buildWrappedFunFacts(
        totalPlays: Int,
        totalMinutes: Long,
        longestStreakDays: Int,
        peakDayLabel: String,
        peakDayPlays: Int,
        favoriteWeekday: String,
        mostRepeatedDaySongTitle: String?,
        mostRepeatedDayCount: Int,
        longestBingeName: String?,
        longestBingeCount: Int,
        dominantDecade: String?,
        averageReleaseYear: Int?,
        libraryCoveragePercent: Int,
        uniqueSongsExplored: Int,
        libraryTotalSongs: Int,
        averageCompletionPercent: Int,
        topArtistName: String?,
        topArtistSharePercent: Int
    ): List<WrappedFunFact> {
        val facts = mutableListOf<WrappedFunFact>()
        if (longestStreakDays >= 2) {
            facts.add(
                WrappedFunFact(
                    tag = "COSTANZA",
                    title = "$longestStreakDays giorni di fila senza saltarne uno",
                    detail = "La tua striscia musicale più lunga in questo periodo.",
                    accentColor = 0xFF1ED760L
                )
            )
        }
        if (mostRepeatedDaySongTitle != null && mostRepeatedDayCount >= 2) {
            facts.add(
                WrappedFunFact(
                    tag = "IN LOOP",
                    title = "\"$mostRepeatedDaySongTitle\" per $mostRepeatedDayCount volte in un giorno",
                    detail = "Quando una traccia ti prende, il tasto repeat non ha tregua.",
                    accentColor = 0xFFE8115BL
                )
            )
        }
        if (longestBingeName != null && longestBingeCount >= 3) {
            facts.add(
                WrappedFunFact(
                    tag = "MARATONA ARTISTA",
                    title = "$longestBingeCount brani consecutivi di $longestBingeName",
                    detail = "La tua immersione più profonda in un singolo artista.",
                    accentColor = 0xFF7358FFL
                )
            )
        }
        if (peakDayLabel.isNotBlank() && peakDayPlays > 0) {
            facts.add(
                WrappedFunFact(
                    tag = "GIORNO RECORD",
                    title = "Il $peakDayLabel hai toccato $peakDayPlays ascolti",
                    detail = if (favoriteWeekday.isNotBlank()) {
                        "Il tuo giorno settimanale preferito in assoluto è il $favoriteWeekday."
                    } else {
                        "La giornata con l'intensità sonora più alta ($totalMinutes min totali nel periodo)."
                    },
                    accentColor = 0xFF0D73ECL
                )
            )
        }
        if (dominantDecade != null && averageReleaseYear != null) {
            facts.add(
                WrappedFunFact(
                    tag = "CAPSULA TEMPORALE",
                    title = "Il tuo cuore batte per gli $dominantDecade",
                    detail = "L'anno medio dei tuoi brani è il $averageReleaseYear.",
                    accentColor = 0xFFBC5900L
                )
            )
        }
        if (totalPlays > 0 && libraryTotalSongs > 0) {
            val detail = if (!topArtistName.isNullOrBlank() && topArtistSharePercent > 0) {
                "Hai esplorato $uniqueSongsExplored/$libraryTotalSongs brani locali ($libraryCoveragePercent%) • Completamento medio $averageCompletionPercent%."
            } else {
                "Hai ascoltato il $libraryCoveragePercent% della tua libreria con completamento medio del $averageCompletionPercent%."
            }
            facts.add(
                WrappedFunFact(
                    tag = "ESPLORAZIONE & FEDELTÀ",
                    title = "$libraryCoveragePercent% della libreria esplorata",
                    detail = detail,
                    accentColor = 0xFF148A08L
                )
            )
        }
        return facts.take(6)
    }

    private fun computePersonality(
        totalPlays: Int,
        uniqueSongs: Int,
        uniqueArtists: Int,
        favoriteCount: Int,
        topArtistShare: Float
    ): Pair<String, String> {
        return when {
            totalPlays == 0 ->
                "Nuovo Viaggiatore" to "Nessun ascolto registrato in questo periodo: scopri la tua libreria!"
            topArtistShare >= 0.45f ->
                "Fan Devoto" to "Quando trovi l'artista giusto, non lo molli più."
            uniqueArtists >= 12 && uniqueSongs >= 20 ->
                "Esploratore Sonoro" to "Spazi continuamente tra generi, album e nuovi artisti."
            totalPlays > uniqueSongs * 2 ->
                "Collezionista di Hit" to "Ami mandare in loop i tuoi brani del cuore."
            favoriteCount >= 10 ->
                "Curatore Selettivo" to "Sai esattamente cosa ami e costruisci una collezione impeccabile."
            else ->
                "Audiofilo Equilibrato" to "Alterni con naturalezza grandi classici e nuove scoperte."
        }
    }
}
