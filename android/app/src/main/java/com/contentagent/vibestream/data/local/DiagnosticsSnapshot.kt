package com.contentagent.vibestream.data.local

import com.contentagent.vibestream.data.model.Song
import com.contentagent.vibestream.data.recommendation.NonSongPolicy

/**
 * Counts-only picture of what Home fetched and filtered, sent with the play log so the
 * Home diagnostics need no screenshot. Never holds titles, artists, song IDs or queries.
 */
object DiagnosticsSnapshot {
    @Volatile var home: Map<String, Any>? = null

    /** Counts for one list of songs: how many the non-song rules would flag, and why. */
    fun poolCounts(songs: List<Song>): Map<String, Int> = mapOf(
        "songs" to songs.size,
        "flaggedNonSong" to songs.count { NonSongPolicy.isNonSong(it) },
        "flaggedByLength" to songs.count { it.durationSec >= 900L },
        "flaggedByTitle" to songs.count { it.durationSec < 900L && NonSongPolicy.isNonSong(it) },
        "unknownLength" to songs.count { it.durationSec == 0L },
        "uploads" to songs.count { it.kind == "video" }
    )

    fun build(
        musicOnly: Boolean, shelves: List<Pair<String, List<Song>>>, mix: List<Song>, topPicks: List<Song>,
        historyKeys: Int, librarySongs: Int, loading: Boolean, moodPlays: Int, moodName: String?, motionOn: Boolean, now: Long,
        languages: List<String> = emptyList(), blockedKeys: Int = 0
    ): Map<String, Any> = mapOf(
        "at" to now,
        "musicOnly" to musicOnly,
        "loading" to loading,
        "historyKeys" to historyKeys,
        "selectedLanguages" to languages,
        "familiarBlockedKeys" to blockedKeys,
        "librarySongs" to librarySongs,
        "mood" to mapOf("plays" to moodPlays, "mood" to (moodName ?: "not yet"), "walkingDetection" to motionOn),
        "mix" to poolCounts(mix),
        "topPicks" to poolCounts(topPicks),
        "shelves" to shelves.map { (label, pool) -> mapOf("shelf" to label) + poolCounts(pool) }
    )
}
