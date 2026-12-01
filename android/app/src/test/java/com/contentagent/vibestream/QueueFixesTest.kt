package com.contentagent.vibestream

import com.contentagent.vibestream.data.model.Song
import com.contentagent.vibestream.data.recommendation.*
import com.contentagent.vibestream.player.LiveQueueSession
import org.junit.Assert.*
import org.junit.Test

class QueueFixesTest {
    private fun s(id: String, title: String, artist: String = "Singer $id", sec: Long = 240) = Song(id, title, artist, durationSec = sec)

    @Test fun languageIsEnforcedFromTitleEvidenceOnlyAndUnknownStaysUnknown() {
        val tamil = listOf("Tamil")
        assertTrue(LanguagePolicy.allowed(s("1", "Vaseegara Tamil Lyric"), tamil))
        assertTrue(LanguagePolicy.allowed(s("2", "வசீகரா பாடல்"), tamil))
        assertFalse(LanguagePolicy.allowed(s("3", "Dil Chori Hindi Video Song"), tamil))
        assertFalse(LanguagePolicy.allowed(s("4", "जेलर 2 वीडियो सॉन्ग"), tamil))
        assertTrue(LanguagePolicy.allowed(s("5", "Tamil | Telugu | Hindi Full Song"), tamil))
        assertFalse(LanguagePolicy.allowed(s("6", "Some title", "Saregama Telugu"), tamil))
        // No evidence: allowed, but evidence() is empty so nothing claims it is Tamil.
        val unknown = s("7", "Monica Lyric Video COOLIE")
        assertTrue(LanguagePolicy.allowed(unknown, tamil)); assertTrue(LanguagePolicy.evidence(unknown).isEmpty())
        assertTrue(LanguagePolicy.allowed(s("3", "Dil Chori Hindi Video Song"), emptyList()))
    }

    @Test fun languageFilterAppliesInsideFresh() {
        LanguagePolicy.selected = listOf("Tamil")
        try {
            val out = DiscoveryPolicy.fresh(listOf(s("a", "Anbe Tamil Song"), s("b", "Hindi Romantic Song"), s("c", "Plain title")), emptySet())
            assertEquals(listOf("a", "c"), out.map { it.id })
        } finally { LanguagePolicy.selected = emptyList() }
    }

    @Test fun familiarSongsReturnEveryThirdSlotButBlockedOnesNever() {
        val fresh = (1..4).map { s("n$it", "New song $it") }
        val familiar = (1..3).map { s("f$it", "Familiar song $it") }
        val known = (familiar).flatMap { DiscoveryPolicy.keys(it) }.toSet()
        val strictOnly = DiscoveryPolicy.fresh(fresh + familiar, known)
        assertEquals(4, strictOnly.size)
        val blocked = DiscoveryPolicy.keys(familiar[1])
        val out = DiscoveryPolicy.fresh(fresh + familiar, known, blocked = blocked)
        assertTrue(out.none { it.id == "f2" })
        assertEquals(listOf("n1", "n2", "f1", "n3", "n4", "f3"), out.map { it.id })
        // Not enough new songs: familiar ones fill the list instead of leaving it short.
        val short = DiscoveryPolicy.fresh(listOf(fresh[0]) + familiar, known, blocked = emptySet())
        assertEquals(setOf("n1", "f1", "f2", "f3"), short.map { it.id }.toSet())
    }

    @Test fun blockedKeysCoverRecentPlaysNotForMeAndRecentEarlySkipsOnly() {
        val now = 100L * 86_400_000L
        val day = 86_400_000L
        fun ev(id: String, ageDays: Double, outcome: String = MoodEngine.FINISHED, src: String = "queue") =
            PlayEvent(songId = id, title = "Title $id", artist = "A", startMs = now - (ageDays * day).toLong(), outcome = outcome, source = src)
        val b = FamiliarPolicy.blockedKeys(listOf(
            ev("recent", 1.0), ev("old", 20.0), ev("skipRecent", 5.0, MoodEngine.SKIP_EARLY), ev("skipOld", 30.0, MoodEngine.SKIP_EARLY),
            ev("nfm", 60.0, MoodEngine.SKIP_EARLY, "not_for_me")), now)
        assertTrue("id:recent" in b); assertTrue("id:skipRecent" in b); assertTrue("id:nfm" in b)
        assertFalse("id:old" in b); assertFalse("id:skipOld" in b)
    }

    @Test fun oneSkipNeverAvoidsAChannelAndTwoSkipsAvoidOnlyRealArtists() {
        assertTrue(ArtistPolicy.isChannelLike("Sony Music South"))
        assertTrue(ArtistPolicy.isChannelLike("Saregama Tamil"))
        assertTrue(ArtistPolicy.isChannelLike("Think Music India and 2 more"))
        assertFalse(ArtistPolicy.isChannelLike("Anirudh Ravichander"))
        val session = LiveQueueSession(); session.begin(true)
        val a1 = s("1", "One", "Sony Music South"); val a2 = s("2", "Two", "Sony Music South")
        assertTrue(session.acceptEarlySkip(a1, 5000)); session.notePlaying(a2); assertTrue(session.acceptEarlySkip(a2, 5000))
        assertTrue(session.avoidedArtists.isEmpty())
        val r1 = s("3", "Three", "Anirudh Ravichander"); val r2 = s("4", "Four", "Anirudh Ravichander")
        assertTrue(session.acceptEarlySkip(r1, 5000)); assertTrue(session.avoidedArtists.isEmpty())
        session.notePlaying(r2); assertTrue(session.acceptEarlySkip(r2, 5000))
        assertEquals(setOf("Anirudh Ravichander"), session.avoidedArtists)
    }

    @Test fun skipKeepsSameChannelSongsInTailWhenConfirmationRequired() {
        val past = s("past", "Past"); val skipped = s("cur", "Current", "Sony Music South")
        val tail = listOf(s("same", "Same channel song", "Sony Music South"), s("other", "Other song"))
        val out = LiveQueuePolicy.update(listOf(past, skipped) + tail, 1, emptyList(), LiveQueuePolicy.Feedback(skipped, LiveQueuePolicy.Signal.SKIP),
            emptySet(), emptySet(), emptyList(), emptyList(), requireConfirmedSkip = true)
        assertTrue(out.any { it.id == "same" })
    }

    @Test fun refillAddsUpToThirtyWhenAsked() {
        val past = s("past", "Past"); val cur = s("cur", "Current")
        val cands = (1..60).map { s("c$it", "Candidate $it") }
        val out = LiveQueuePolicy.update(listOf(past, cur), 1, cands, LiveQueuePolicy.Feedback(cur, LiveQueuePolicy.Signal.PLAY),
            emptySet(), emptySet(), emptyList(), emptyList(), additionsLimit = 30)
        assertEquals(32, out.size)
    }
}
