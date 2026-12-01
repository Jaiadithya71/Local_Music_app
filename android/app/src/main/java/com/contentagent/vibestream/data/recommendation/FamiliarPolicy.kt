package com.contentagent.vibestream.data.recommendation

/**
 * Songs that stay blocked from the mix even though familiar songs may return: anything
 * played in the last three days, anything he marked "Not for me", and anything he skipped
 * early in the last two weeks. Everything else he knows (older plays, likes, playlists)
 * may come back, at most one in three slots.
 */
object FamiliarPolicy {
    private const val RECENT_MS = 3L * 86_400_000L
    private const val EARLY_SKIP_MS = 14L * 86_400_000L

    fun blockedKeys(events: List<PlayEvent>, now: Long): Set<String> {
        val out = HashSet<String>()
        for (e in events) {
            val age = now - e.startMs
            val blockIt = e.source == "not_for_me" || age < RECENT_MS ||
                (e.outcome == MoodEngine.SKIP_EARLY && age < EARLY_SKIP_MS)
            if (!blockIt) continue
            if (e.songId.isNotBlank()) out.add("id:${e.songId}")
            val title = DiscoveryPolicy.titleKey(e.title)
            if (title.isNotBlank()) out.add("title:$title")
        }
        return out
    }
}
