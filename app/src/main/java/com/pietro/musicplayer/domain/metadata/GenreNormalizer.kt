package com.pietro.musicplayer.domain.metadata

import java.util.Locale

/**
 * Normalizes fragmented, compound, or numeric ID3v1 genre tags into a compact set of
 * canonical Italian macro-genres so library browsing and smart recommendations stay coherent.
 */
object GenreNormalizer {

    const val ELETTRONICA = "Elettronica"
    const val ROCK = "Rock"
    const val POP = "Pop"
    const val HIP_HOP_RAP = "Hip-Hop & Rap"
    const val INDIE_ALT = "Indie & Alternative"
    const val METAL = "Metal"
    const val RNB_SOUL = "R&B & Soul"
    const val JAZZ_BLUES = "Jazz & Blues"
    const val LATINO = "Latino"
    const val FOLK_CANTAUTORI = "Folk & Cantautori"
    const val CLASSICA = "Classica"
    const val COLONNE_SONORE = "Colonne Sonore"
    const val REGGAE_SKA = "Reggae & Ska"
    const val COUNTRY = "Country"

    private val invalidTokens = setOf(
        "", "unknown", "<unknown>", "sconosciuto", "other", "altro", "misc",
        "miscellaneous", "none", "n/a", "na", "null", "genre", "music", "musica",
        "audio", "mp3", "download", "downloads", "track", "song", "general"
    )

    // Priority order used to break ties between equally scored tokens in compound genres.
    private val macroPriority = listOf(
        METAL,
        HIP_HOP_RAP,
        ROCK,
        ELETTRONICA,
        INDIE_ALT,
        JAZZ_BLUES,
        RNB_SOUL,
        LATINO,
        REGGAE_SKA,
        FOLK_CANTAUTORI,
        COUNTRY,
        COLONNE_SONORE,
        CLASSICA,
        POP
    )

    // Multi-word / compound phrases checked before splitting into individual tokens.
    private val phraseRules: List<Pair<String, String>> = listOf(
        // Indie & Alternative specific combinations
        "indie pop" to INDIE_ALT,
        "indie folk" to INDIE_ALT,
        "indie rock" to INDIE_ALT,
        "dream pop" to INDIE_ALT,
        "post rock" to INDIE_ALT,
        "post-rock" to INDIE_ALT,
        "math rock" to INDIE_ALT,
        "alternative rock" to ROCK,
        "alt rock" to ROCK,
        "alt-rock" to ROCK,
        // Electronic-rock hybrids -> Rock (unless primarily techno/edm)
        "electronic rock" to ROCK,
        "electric rock" to ROCK,
        "electro rock" to ROCK,
        "electro-rock" to ROCK,
        "synth rock" to ROCK,
        "classic rock" to ROCK,
        "hard rock" to ROCK,
        "soft rock" to ROCK,
        "progressive rock" to ROCK,
        "prog rock" to ROCK,
        "garage rock" to ROCK,
        "punk rock" to ROCK,
        "pop rock" to ROCK,
        "rock & roll" to ROCK,
        "rock and roll" to ROCK,
        // Metal subgenres
        "heavy metal" to METAL,
        "thrash metal" to METAL,
        "death metal" to METAL,
        "black metal" to METAL,
        "nu metal" to METAL,
        "power metal" to METAL,
        "doom metal" to METAL,
        "symphonic metal" to METAL,
        // Hip-Hop & Rap
        "hip hop" to HIP_HOP_RAP,
        "hip-hop" to HIP_HOP_RAP,
        "boom bap" to HIP_HOP_RAP,
        "rap italiano" to HIP_HOP_RAP,
        "italian hip hop" to HIP_HOP_RAP,
        "trap italiano" to HIP_HOP_RAP,
        // Elettronica
        "drum and bass" to ELETTRONICA,
        "drum & bass" to ELETTRONICA,
        "deep house" to ELETTRONICA,
        "tech house" to ELETTRONICA,
        "progressive house" to ELETTRONICA,
        "future bass" to ELETTRONICA,
        "trip hop" to ELETTRONICA,
        "trip-hop" to ELETTRONICA,
        "nu disco" to ELETTRONICA,
        "nu-disco" to ELETTRONICA,
        "chill out" to ELETTRONICA,
        "lo fi" to ELETTRONICA,
        "lo-fi" to ELETTRONICA,
        // Pop
        "synth pop" to POP,
        "synth-pop" to POP,
        "electro pop" to POP,
        "dance pop" to POP,
        "dance-pop" to POP,
        "teen pop" to POP,
        "k pop" to POP,
        "k-pop" to POP,
        "j pop" to POP,
        "j-pop" to POP,
        "italian pop" to POP,
        "pop italiano" to POP,
        "musica leggera" to POP,
        "top 40" to POP,
        // R&B & Soul
        "rhythm and blues" to RNB_SOUL,
        "rhythm & blues" to RNB_SOUL,
        "neo soul" to RNB_SOUL,
        "neo-soul" to RNB_SOUL,
        // Jazz & Blues
        "smooth jazz" to JAZZ_BLUES,
        "bossa nova" to JAZZ_BLUES,
        // Latino
        "urbano latino" to LATINO,
        "latin urban" to LATINO,
        // Folk & Cantautori
        "singer songwriter" to FOLK_CANTAUTORI,
        "singer-songwriter" to FOLK_CANTAUTORI,
        "canzone d'autore" to FOLK_CANTAUTORI,
        "cantautore italiano" to FOLK_CANTAUTORI,
        // Classica & Soundtracks & Country
        "piano solo" to CLASSICA,
        "colonna sonora" to COLONNE_SONORE,
        "colonne sonore" to COLONNE_SONORE,
        "film score" to COLONNE_SONORE,
        "video game" to COLONNE_SONORE,
        "honky tonk" to COUNTRY
    )

    private val keywordToMacro: Map<String, String> = mapOf(
        // Elettronica
        "electronic" to ELETTRONICA,
        "elettronica" to ELETTRONICA,
        "electric" to ELETTRONICA,
        "electro" to ELETTRONICA,
        "techno" to ELETTRONICA,
        "house" to ELETTRONICA,
        "trance" to ELETTRONICA,
        "psytrance" to ELETTRONICA,
        "edm" to ELETTRONICA,
        "dance" to ELETTRONICA,
        "club" to ELETTRONICA,
        "dubstep" to ELETTRONICA,
        "dnb" to ELETTRONICA,
        "synthwave" to ELETTRONICA,
        "vaporwave" to ELETTRONICA,
        "hardstyle" to ELETTRONICA,
        "hardcore" to ELETTRONICA,
        "minimal" to ELETTRONICA,
        "idm" to ELETTRONICA,
        "ambient" to ELETTRONICA,
        "chillout" to ELETTRONICA,
        "chillwave" to ELETTRONICA,
        "downtempo" to ELETTRONICA,
        "breakbeat" to ELETTRONICA,
        "garage" to ELETTRONICA,
        "disco" to ELETTRONICA,
        "eurodance" to ELETTRONICA,
        "lofi" to ELETTRONICA,
        "chill" to ELETTRONICA,
        "electronica" to ELETTRONICA,
        "bigroom" to ELETTRONICA,
        // Rock
        "rock" to ROCK,
        "punk" to ROCK,
        "postpunk" to ROCK,
        "grunge" to ROCK,
        "britpop" to ROCK,
        "psychedelic" to ROCK,
        "prog" to ROCK,
        "rockabilly" to ROCK,
        "rocknroll" to ROCK,
        "krautrock" to ROCK,
        // Pop
        "pop" to POP,
        "synthpop" to POP,
        "electropop" to POP,
        "europop" to POP,
        "kpop" to POP,
        "jpop" to POP,
        "chart" to POP,
        "mainstream" to POP,
        "hyperpop" to POP,
        "italodisco" to POP,
        // Hip-Hop & Rap
        "hiphop" to HIP_HOP_RAP,
        "rap" to HIP_HOP_RAP,
        "trap" to HIP_HOP_RAP,
        "drill" to HIP_HOP_RAP,
        "grime" to HIP_HOP_RAP,
        "urban" to HIP_HOP_RAP,
        "gangsta" to HIP_HOP_RAP,
        "turntablism" to HIP_HOP_RAP,
        // Indie & Alternative
        "indie" to INDIE_ALT,
        "alternative" to INDIE_ALT,
        "alt" to INDIE_ALT,
        "shoegaze" to INDIE_ALT,
        "emo" to INDIE_ALT,
        // Metal
        "metal" to METAL,
        "thrash" to METAL,
        "metalcore" to METAL,
        "doom" to METAL,
        "djent" to METAL,
        "deathcore" to METAL,
        // R&B & Soul
        "rnb" to RNB_SOUL,
        "r&b" to RNB_SOUL,
        "soul" to RNB_SOUL,
        "funk" to RNB_SOUL,
        "neosoul" to RNB_SOUL,
        "motown" to RNB_SOUL,
        "gospel" to RNB_SOUL,
        // Jazz & Blues
        "jazz" to JAZZ_BLUES,
        "blues" to JAZZ_BLUES,
        "swing" to JAZZ_BLUES,
        "bebop" to JAZZ_BLUES,
        "fusion" to JAZZ_BLUES,
        "lounge" to JAZZ_BLUES,
        // Latino
        "latin" to LATINO,
        "latino" to LATINO,
        "reggaeton" to LATINO,
        "salsa" to LATINO,
        "bachata" to LATINO,
        "cumbia" to LATINO,
        "merengue" to LATINO,
        "flamenco" to LATINO,
        "samba" to LATINO,
        "tango" to LATINO,
        // Folk & Cantautori
        "folk" to FOLK_CANTAUTORI,
        "acoustic" to FOLK_CANTAUTORI,
        "cantautore" to FOLK_CANTAUTORI,
        "cantautori" to FOLK_CANTAUTORI,
        "americana" to FOLK_CANTAUTORI,
        "chanson" to FOLK_CANTAUTORI,
        "celtic" to FOLK_CANTAUTORI,
        // Classica
        "classical" to CLASSICA,
        "classica" to CLASSICA,
        "opera" to CLASSICA,
        "orchestral" to CLASSICA,
        "symphony" to CLASSICA,
        "baroque" to CLASSICA,
        "chamber" to CLASSICA,
        "instrumental" to CLASSICA,
        // Colonne Sonore
        "soundtrack" to COLONNE_SONORE,
        "ost" to COLONNE_SONORE,
        "score" to COLONNE_SONORE,
        "film" to COLONNE_SONORE,
        "cinema" to COLONNE_SONORE,
        "anime" to COLONNE_SONORE,
        "musical" to COLONNE_SONORE,
        // Reggae & Ska
        "reggae" to REGGAE_SKA,
        "dub" to REGGAE_SKA,
        "ska" to REGGAE_SKA,
        "dancehall" to REGGAE_SKA,
        "ragga" to REGGAE_SKA,
        // Country
        "country" to COUNTRY,
        "bluegrass" to COUNTRY
    )

    // Common ID3v1 numeric genre codes (0..147)
    private val id3v1CodeMap: Map<Int, String> = mapOf(
        0 to JAZZ_BLUES,   // Blues
        1 to ROCK,         // Classic Rock
        2 to COUNTRY,      // Country
        3 to ELETTRONICA,  // Dance
        4 to ELETTRONICA,  // Disco
        5 to RNB_SOUL,     // Funk
        6 to ROCK,         // Grunge
        7 to HIP_HOP_RAP,  // Hip-Hop
        8 to JAZZ_BLUES,   // Jazz
        9 to METAL,        // Metal
        10 to ELETTRONICA, // New Age
        13 to POP,         // Pop
        14 to RNB_SOUL,    // R&B
        15 to HIP_HOP_RAP, // Rap
        16 to REGGAE_SKA,  // Reggae
        17 to ROCK,        // Rock
        18 to ELETTRONICA, // Techno
        20 to INDIE_ALT,   // Alternative
        21 to REGGAE_SKA,  // Ska
        22 to METAL,       // Death Metal
        24 to COLONNE_SONORE, // Soundtrack
        26 to ELETTRONICA, // Ambient
        27 to ELETTRONICA, // Trip-Hop
        30 to JAZZ_BLUES,  // Fusion
        31 to ELETTRONICA, // Trance
        32 to CLASSICA,    // Classical
        33 to CLASSICA,    // Instrumental
        34 to ELETTRONICA, // Acid
        35 to ELETTRONICA, // House
        36 to COLONNE_SONORE, // Game
        37 to COLONNE_SONORE, // Sound Clip
        38 to RNB_SOUL,    // Gospel
        40 to ROCK,        // Alternative Rock
        42 to RNB_SOUL,    // Soul
        43 to ROCK,        // Punk
        47 to ROCK,        // Instrumental Rock
        52 to ELETTRONICA, // Electronic
        53 to POP,         // Pop-Folk
        54 to ELETTRONICA, // Eurodance
        55 to INDIE_ALT,   // Dream
        56 to ROCK,        // Southern Rock
        59 to HIP_HOP_RAP, // Gangsta
        60 to POP,         // Top 40
        69 to POP,         // Showtunes / Pop
        75 to CLASSICA,    // Polka / Traditional
        79 to ROCK,        // Hard Rock
        80 to FOLK_CANTAUTORI, // Folk
        81 to ROCK,        // Folk-Rock
        84 to ELETTRONICA, // Fast Fusion / Beat
        86 to LATINO,      // Latin
        90 to INDIE_ALT,   // Avantgarde
        91 to ROCK,        // Gothic Rock
        92 to ROCK,        // Progressive Rock
        93 to ROCK,        // Psychedelic Rock
        94 to ROCK,        // Symphonic Rock
        98 to INDIE_ALT,   // Easy Listening / Acoustic
        100 to FOLK_CANTAUTORI, // Humour / Acoustic
        103 to CLASSICA,   // Opera
        104 to CLASSICA,   // Chamber Music
        105 to CLASSICA,   // Sonata
        106 to CLASSICA,   // Symphony
        118 to POP,        // Synthpop
        121 to ROCK,       // Punk Rock
        125 to ELETTRONICA,// Dance Hall / Club
        126 to ELETTRONICA,// GoA
        127 to ELETTRONICA,// Drum & Bass
        128 to ELETTRONICA,// Club-House
        129 to ELETTRONICA,// Hardcore Techno
        130 to ROCK,       // Terror / Industrial
        131 to INDIE_ALT,  // Indie
        132 to ROCK,       // BritPop
        137 to METAL,      // Heavy Metal
        138 to METAL,      // Black Metal
        140 to CLASSICA,   // Contemporary Christian / Classical
        141 to FOLK_CANTAUTORI,
        143 to LATINO,     // Salsa
        144 to METAL,      // Thrash Metal
        145 to COLONNE_SONORE, // Anime
        146 to POP,        // Jpop
        147 to POP         // Synthpop
    )

    private val urlRegex = Regex("(https?://|www\\.)", RegexOption.IGNORE_CASE)
    private val id3ParenRegex = Regex("^\\((\\d{1,3})\\)\\s*(.*)$")
    private val id3BareNumberRegex = Regex("^(\\d{1,3})$")
    private val separatorRegex = Regex("[/;|,&+\\\\]+")

    fun normalize(rawGenre: String?): String? {
        val trimmed = rawGenre?.trim().orEmpty()
        if (trimmed.length <= 1) return null
        if (urlRegex.containsMatchIn(trimmed)) return null

        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower in invalidTokens) return null

        // Handle numeric ID3v1 codes such as "(17)", "52", or "(52)Electronic"
        id3ParenRegex.matchEntire(trimmed)?.let { match ->
            val code = match.groupValues[1].toIntOrNull()
            val trailing = match.groupValues[2].trim()
            if (trailing.isNotEmpty()) {
                normalize(trailing)?.let { return it }
            }
            return code?.let { id3v1CodeMap[it] }
        }
        id3BareNumberRegex.matchEntire(trimmed)?.let { match ->
            val code = match.groupValues[1].toIntOrNull()
            return code?.let { id3v1CodeMap[it] }
        }

        val spaceNormalized = lower
            .replace(separatorRegex, " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        if (spaceNormalized in invalidTokens) return null

        // Check multi-word / compound phrases first ("electric/rock" -> "electric rock" -> Rock)
        for ((phrase, macro) in phraseRules) {
            if (containsWholePhrase(spaceNormalized, phrase) || containsWholePhrase(lower, phrase)) {
                return macro
            }
        }

        // Split compound strings ("electric/techno", "House; EDM") into scored tokens
        val parts = lower.split(separatorRegex).flatMap { segment ->
            val cleanSeg = segment.trim()
            if (cleanSeg.isEmpty()) emptyList() else listOf(cleanSeg) + cleanSeg.split(Regex("[\\s_-]+"))
        }

        val counts = LinkedHashMap<String, Int>()
        for (part in parts) {
            val token = part.replace(Regex("[^a-z0-9&]"), "")
            if (token.isEmpty() || token in invalidTokens) continue
            val direct = keywordToMacro[token]
            if (direct != null) {
                counts[direct] = (counts[direct] ?: 0) + 1
            }
        }

        if (counts.isEmpty()) return null

        // Return most frequent macro-genre, breaking ties by priority order
        return counts.entries.maxWithOrNull { a, b ->
            val countCmp = a.value.compareTo(b.value)
            if (countCmp != 0) countCmp
            else priorityIndex(b.key).compareTo(priorityIndex(a.key))
        }?.key
    }

    /**
     * Aggregates weighted raw genre/folksonomy tags (e.g. from MusicBrainz) into the strongest
     * matching canonical macro-genre, ignoring non-genre descriptive tags.
     */
    fun pickBestGenre(weightedTags: List<Pair<String, Int>>): String? {
        if (weightedTags.isEmpty()) return null
        val scores = LinkedHashMap<String, Int>()
        for ((rawTag, rawWeight) in weightedTags) {
            if (rawWeight <= 0) continue
            val macro = normalize(rawTag) ?: continue
            scores[macro] = (scores[macro] ?: 0) + rawWeight
        }
        if (scores.isEmpty()) return null
        return scores.entries.maxWithOrNull { a, b ->
            val scoreCmp = a.value.compareTo(b.value)
            if (scoreCmp != 0) scoreCmp
            else priorityIndex(b.key).compareTo(priorityIndex(a.key))
        }?.key
    }

    private fun priorityIndex(macro: String): Int {
        val idx = macroPriority.indexOf(macro)
        return if (idx >= 0) idx else Int.MAX_VALUE
    }

    private fun containsWholePhrase(haystack: String, phrase: String): Boolean {
        val idx = haystack.indexOf(phrase)
        if (idx < 0) return false
        val beforeOk = idx == 0 || !haystack[idx - 1].isLetterOrDigit()
        val endIdx = idx + phrase.length
        val afterOk = endIdx == haystack.length || !haystack[endIdx].isLetterOrDigit()
        return beforeOk && afterOk
    }
}
