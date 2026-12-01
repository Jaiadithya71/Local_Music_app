package com.contentagent.vibestream.data.local

import com.contentagent.vibestream.data.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/** One transfer at a time; repeated taps never add a second copy. */
class TrackDownloadQueue(
    scope: CoroutineScope,
    private val isSaved: (String) -> Boolean,
    private val onQueued: (Song) -> Unit,
    private val transfer: suspend (Song) -> Unit
) {
    private val pending = mutableSetOf<String>()
    private val dropped = mutableSetOf<String>()
    private var running: String? = null
    private val channel = Channel<Song>(Channel.UNLIMITED)
    init {
        scope.launch {
            for (song in channel) {
                // A song cancelled while it waited is skipped, never started.
                if (synchronized(pending) { dropped.remove(song.id) }) continue
                synchronized(pending) { running = song.id }
                try { transfer(song) }
                finally { synchronized(pending) { pending.remove(song.id); running = null } }
            }
        }
    }
    fun enqueue(songs: List<Song>) = synchronized(pending) {
        songs.forEach { song ->
            if (!isSaved(song.id) && pending.add(song.id)) {
                onQueued(song)
                channel.trySend(song)
            }
        }
    }

    /** True while this song is the one being transferred. */
    fun isRunning(id: String): Boolean = synchronized(pending) { running == id }

    /** Removes a song that is still waiting. False when it is running or not queued. */
    fun cancelQueued(id: String): Boolean = synchronized(pending) {
        if (running == id || !pending.remove(id)) false else { dropped.add(id); true }
    }

    /** Removes every waiting song; returns their IDs. The running one is not touched. */
    fun cancelAllQueued(): List<String> = synchronized(pending) {
        val ids = pending.filter { it != running }
        ids.forEach { pending.remove(it); dropped.add(it) }
        ids
    }
}
