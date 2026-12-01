package com.contentagent.vibestream

import com.contentagent.vibestream.data.local.DiagnosticsSnapshot
import com.contentagent.vibestream.data.model.Song
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsSnapshotTest {
    private fun song(id: String, title: String, sec: Long, kind: String = "video") =
        Song(id = id, title = title, artist = "Artist$id", durationSec = sec, kind = kind)

    private val pool = listOf(
        song("a1", "Pre Workout (Official Video)", 327),
        song("a2", "Chill Lofi Mix", 6291),
        song("a3", "2026 Tamil Top Hit Songs", 22257),
        song("a4", "Movie OFFICIAL TRAILER", 200),
        song("a5", "Unknown length upload", 0),
        song("a6", "Catalog song", 210, "song")
    )

    @Test fun countsSayWhyItemsAreFlagged() {
        val c = DiagnosticsSnapshot.poolCounts(pool)
        assertEquals(6, c["songs"]); assertEquals(3, c["flaggedNonSong"])
        assertEquals(2, c["flaggedByLength"]); assertEquals(1, c["flaggedByTitle"])
        assertEquals(1, c["unknownLength"]); assertEquals(5, c["uploads"])
    }

    @Test fun snapshotHasNoTitlesArtistsOrIds() {
        val m = DiagnosticsSnapshot.build(true, listOf("Tamil hits" to pool), pool, pool.take(5), 10, 20, false, 51, "Chill", true, 1L)
        val json = Gson().toJson(m)
        assertTrue(json.contains("flaggedByLength"))
        listOf("Lofi", "Workout", "Artista1", "a1", "TRAILER").forEach { assertFalse(it, json.contains(it)) }
    }
}
