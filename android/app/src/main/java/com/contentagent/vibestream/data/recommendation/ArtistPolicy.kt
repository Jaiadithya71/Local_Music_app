package com.contentagent.vibestream.data.recommendation

import java.util.Locale

/**
 * YouTube often gives the uploading channel or label as the "artist". Skipping one song from a
 * channel says nothing about every song it uploads, so channel-like names never count as a
 * rejected artist. This is a name heuristic and can miss channels with plain-looking names.
 */
object ArtistPolicy {
    private val channelWords = Regex(
        "\\b(music|records?|vevo|tv|entertainment|entertainments|studio|studios|films?|cinema|cinemas|official|" +
            "channel|media|company|label|saregama|t-series|tips|lahari|think|divo|sony|zee|jukebox|network|productions?|" +
            "originals?|devotional|bhakti|hits|songs)\\b"
    )
    private val multiCredit = Regex("\\band \\d+ more\\b")

    fun isChannelLike(artist: String): Boolean {
        val a = artist.lowercase(Locale.ROOT)
        return channelWords.containsMatchIn(a) || multiCredit.containsMatchIn(a)
    }
}
