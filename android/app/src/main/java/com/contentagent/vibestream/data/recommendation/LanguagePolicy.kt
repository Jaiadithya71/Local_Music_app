package com.contentagent.vibestream.data.recommendation

import com.contentagent.vibestream.data.model.Song
import java.util.Locale

/**
 * Enforces the languages he picked, using only evidence in the title or upload name:
 * an explicit language word, or the script the title is written in. A song with no such
 * evidence is "unknown": it stays eligible and is NOT treated as verified in any language.
 * A song whose evidence names only other languages is excluded.
 */
object LanguagePolicy {
    /** The languages he picked in taste setup; empty means no enforcement. */
    @Volatile var selected: List<String> = emptyList()

    private val labels = listOf("Tamil", "Hindi", "Telugu", "Malayalam", "Kannada", "Punjabi", "English", "Japanese", "Korean", "Bengali", "Marathi", "Gujarati")
    private val labelRegex = labels.associateWith { Regex("\\b${it.lowercase(Locale.ROOT)}\\b") }

    /** Languages the title/upload name explicitly points to; empty = no evidence. */
    fun evidence(song: Song): Set<String> {
        val text = (song.title + " " + song.artist).lowercase(Locale.ROOT)
        val out = linkedSetOf<String>()
        labelRegex.forEach { (name, rx) -> if (rx.containsMatchIn(text)) out.add(name) }
        for (c in song.title) {
            when (c) {
                in '\u0B80'..'\u0BFF' -> out.add("Tamil")
                in '\u0C00'..'\u0C7F' -> out.add("Telugu")
                in '\u0D00'..'\u0D7F' -> out.add("Malayalam")
                in '\u0C80'..'\u0CFF' -> out.add("Kannada")
                in '\u0900'..'\u097F' -> out.add("Hindi")
                in '\u0A00'..'\u0A7F' -> out.add("Punjabi")
                in '\u0980'..'\u09FF' -> out.add("Bengali")
                in '\u3040'..'\u30FF' -> out.add("Japanese")
                in '\uAC00'..'\uD7AF' -> out.add("Korean")
            }
        }
        return out
    }

    fun allowed(song: Song, languages: List<String> = selected): Boolean {
        if (languages.isEmpty()) return true
        val e = evidence(song)
        if (e.isEmpty()) return true
        return e.any { found -> languages.any { it.equals(found, ignoreCase = true) } }
    }
}
