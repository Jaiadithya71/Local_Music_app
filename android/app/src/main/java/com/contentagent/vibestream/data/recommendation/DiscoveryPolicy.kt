package com.contentagent.vibestream.data.recommendation

import com.contentagent.vibestream.data.model.Song
import java.text.Normalizer
import java.util.Locale

/** Discovery is separate from replay. Never pad an exhausted feed with known songs. */
object DiscoveryPolicy {
    fun titleKey(title: String): String = Normalizer.normalize(title, Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT).substringBefore('|')
        .replace(Regex("\\([^)]*\\)|\\[[^]]*]"), " ")
        .replace(Regex("\\b(official|music video|lyric video|lyrics|lyrical|audio|video|hd|4k|remastered)\\b"), " ")
        .replace(Regex("[^\\p{L}\\p{M}\\p{N}]+"), " ").trim().replace(Regex("\\s+"), " ")

    fun keys(song: Song): Set<String> = buildSet {
        if (song.id.isNotBlank()) add("id:${song.id}")
        val title = titleKey(song.title)
        if (title.isNotBlank()) add("title:$title")
    }

    /**
     * New-to-him songs first. With [blocked] set, familiar songs that are not in [blocked] may fill
     * every third slot (and the rest when there are not enough new ones), so the list is not empty
     * or tiny just because he has heard most of what the feed returns.
     */
    fun fresh(candidates: List<Song>, known: Set<String>, skippedArtists: Set<String> = emptySet(), limit: Int = 50, musicOnly: Boolean = true, blocked: Set<String>? = null): List<Song> {
        val strict = freshStrict(candidates, known, skippedArtists, limit, musicOnly)
        if (blocked == null) return strict
        val strictKeys = strict.flatMap { keys(it) }.toSet()
        val familiar = freshStrict(candidates, blocked, skippedArtists, limit, musicOnly)
            .filter { song -> keys(song).none { it in strictKeys } }
        if (familiar.isEmpty()) return strict
        val out = ArrayList<Song>()
        var i = 0
        var j = 0
        while (out.size < limit && (i < strict.size || j < familiar.size)) {
            val takeFamiliar = j < familiar.size && (i >= strict.size || out.size % 3 == 2)
            if (takeFamiliar) out.add(familiar[j++]) else out.add(strict[i++])
        }
        return out
    }

    private fun freshStrict(candidates: List<Song>, known: Set<String>, skippedArtists: Set<String>, limit: Int, musicOnly: Boolean): List<Song> {
        val seen = known.toMutableSet()
        val candidatesUnique = candidates.filter { song ->
            LanguagePolicy.allowed(song) &&
            (!musicOnly || (!NonSongPolicy.isNonSong(song) && MusicSearchPolicy.discoveryTracks(listOf(song)).isNotEmpty())) &&
                keys(song).none { it in seen } && keys(song).also { seen.addAll(it) }.isNotEmpty()
        }
        // Artists he skipped repeatedly are dropped, not just moved down, as long as
        // enough other songs remain to fill the list.
        val skipSet = skippedArtists.map { a -> a.trim().lowercase(Locale.ROOT) }.toSet()
        val (bad, good) = candidatesUnique.partition { it.artist.trim().lowercase(Locale.ROOT) in skipSet }
        val unique = if (good.size >= minOf(limit, 12)) good else good + bad
        val pending = unique.toMutableList()
        val out = mutableListOf<Song>()
        while (pending.isNotEmpty() && out.size < limit.coerceAtLeast(0)) {
            val last = out.lastOrNull()?.artist
            val i = pending.indexOfFirst { it.artist != last }.takeIf { it >= 0 } ?: 0
            out.add(pending.removeAt(i))
        }
        return out
    }

    /** Counts only, suitable for a screenshot without exposing titles, IDs or tokens. */
    fun diagnostic(candidates: List<Song>, known: Set<String>, musicOnly: Boolean): String {
        val qualified = if (musicOnly) MusicSearchPolicy.discoveryTracks(candidates) else candidates
        val hidden = qualified.count { song -> keys(song).any { it in known } }
        val visible = fresh(candidates, known, limit = candidates.size, musicOnly = musicOnly).size
        return "Fetched ${candidates.size} | catalog ${candidates.count { it.kind != "video" }} | uploads ${candidates.count { it.kind == "video" }} | filtered ${candidates.size - qualified.size} | known $hidden | duplicates ${qualified.size - hidden - visible} | visible $visible"
    }

    fun queries(languages: List<String>, moods: List<String>, artists: List<String>, round: Int): List<String> {
        val langs = languages.filter { it.isNotBlank() }.ifEmpty { listOf("Tamil", "Hindi") }
        val variant = listOf("new releases", "indie songs", "melody songs", "hidden gems songs")[Math.floorMod(round, 4)]
        return (langs.map { "$it $variant" } +
            moods.filter { it.isNotBlank() }.take(2).flatMap { m -> langs.map { "$it $m songs" } } +
            artists.filter { it.isNotBlank() }.take(3).map { "$it songs" }).distinct()
    }
}
