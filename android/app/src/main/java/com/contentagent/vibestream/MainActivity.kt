package com.contentagent.vibestream

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import com.contentagent.vibestream.data.extractor.YouTubeExtractor
import com.contentagent.vibestream.data.local.DownloadManager
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.contentagent.vibestream.data.local.LibraryStore
import com.contentagent.vibestream.data.local.TasteStore
import com.contentagent.vibestream.ui.screens.OnboardingScreen
import com.contentagent.vibestream.data.local.OfflineStorage
import com.contentagent.vibestream.data.local.QueueStore
import com.contentagent.vibestream.player.MusicPlayerController
import com.contentagent.vibestream.player.PlaybackService
import com.contentagent.vibestream.ui.screens.HomeScreen
import com.contentagent.vibestream.ui.theme.DarkBackground
import com.contentagent.vibestream.ui.theme.VibeStreamTheme

/**
 * Main Activity for VibeStream:
 * Completely autonomous, on-device YouTube music player and offline downloader.
 */
class MainActivity : ComponentActivity() {

    private lateinit var extractor: YouTubeExtractor
    private lateinit var offlineStorage: OfflineStorage
    private lateinit var library: LibraryStore
    private lateinit var downloadManager: DownloadManager
    private lateinit var playerController: MusicPlayerController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Route the hardware volume keys to the media stream while VibeStream is
        // open, so they always drive music (and a connected Bluetooth device's
        // volume) instead of the ringtone stream.
        volumeControlStream = android.media.AudioManager.STREAM_MUSIC

        // Initialize on-device components (zero external server required)
        extractor = YouTubeExtractor()
        extractor.searchCache = com.contentagent.vibestream.data.local.SearchCacheStore(applicationContext)
        com.contentagent.vibestream.data.auth.YtMusicAuth.init(applicationContext)
        extractor.authTokenProvider = { com.contentagent.vibestream.data.auth.YtMusicAuth.accessTokenOrRefresh() }
        extractor.onAuthRejected = { com.contentagent.vibestream.data.auth.YtMusicAuth.invalidateAccessToken() }
        offlineStorage = OfflineStorage(applicationContext)
        com.contentagent.vibestream.data.local.MoodRuntime.init(applicationContext)
        library = LibraryStore(applicationContext)
        downloadManager = DownloadManager(applicationContext, extractor, offlineStorage, resolveAll = { extractor.resolveAudioCandidates(it) },
            streamStore = com.contentagent.vibestream.data.local.StreamUrlStore(applicationContext))
        playerController = MusicPlayerController(
            applicationContext, extractor, QueueStore(applicationContext),
            com.contentagent.vibestream.data.local.StreamUrlStore(applicationContext)
        )

        playerController.knownSongsProvider = {
            library.playedKeys.value + (library.liked.value + library.playlists.value.flatMap { it.songs })
                .flatMap { com.contentagent.vibestream.data.recommendation.DiscoveryPolicy.keys(it) }
        }
        com.contentagent.vibestream.data.recommendation.LanguagePolicy.selected =
            com.contentagent.vibestream.data.local.TasteStore(applicationContext).load().languages
        playerController.blockedSongsProvider = {
            com.contentagent.vibestream.data.local.MoodRuntime.init(applicationContext)
            com.contentagent.vibestream.data.recommendation.FamiliarPolicy.blockedKeys(
                com.contentagent.vibestream.data.local.MoodRuntime.store()?.all().orEmpty(), System.currentTimeMillis())
        }
        playerController.likedSongsProvider = { library.liked.value }
        playerController.onEarlySkip = { library.recordSkip(it) }
        playerController.isLikedProvider = { id -> library.liked.value.any { it.id == id } }
        library.onLikeChanged = { song, liked -> playerController.onLikeChanged(song, liked) }

        // Spotify-style media-notification actions (like / shuffle), handled app-side.
        PlaybackService.likeHandler = {
            val s = playerController.currentSong.value
            if (s != null) library.toggleLike(s)
        }
        PlaybackService.shuffleHandler = { playerController.toggleShuffle() }
        PlaybackService.isLikedProvider = {
            val s = playerController.currentSong.value
            s != null && library.liked.value.any { it.id == s.id }
        }
        PlaybackService.isShuffleProvider = { playerController.shuffle.value }

        setContent {
            VibeStreamTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = DarkBackground
                ) {
                    val tasteStore = remember { TasteStore(applicationContext) }
                    var showOnboarding by remember { mutableStateOf(!tasteStore.isDone()) }
                    if (showOnboarding) {
                        OnboardingScreen(store = tasteStore, onDone = { showOnboarding = false })
                    } else {
                        HomeScreen(
                            extractor = extractor,
                            offlineStorage = offlineStorage,
                            downloadManager = downloadManager,
                            playerController = playerController,
                            library = library,
                            onEditTaste = { showOnboarding = true }
                        )
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        playerController.release()
    }
}
