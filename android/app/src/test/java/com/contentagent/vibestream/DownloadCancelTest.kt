package com.contentagent.vibestream

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.material3.Surface
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.contentagent.vibestream.data.extractor.YouTubeExtractor
import com.contentagent.vibestream.data.local.*
import com.contentagent.vibestream.data.model.Song
import com.contentagent.vibestream.ui.screens.DownloadsPane
import com.contentagent.vibestream.ui.theme.*
import java.net.ServerSocket
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w390dp-h844dp")
class DownloadCancelTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val first = Song("c1", "90s Bollywood All Time Hit Songs", "Tips Official")
    private val second = Song("c2", "Second queued song", "Artist")

    @Test fun cancelButtonsAskThenCancelOneOrAll() {
        var cancelled = emptyList<String>(); var all = false
        val transfers = listOf(DownloadTransfer(first, "Downloading", 3, 100, 2260), DownloadTransfer(second))
        compose.setContent { VibeStreamTheme { Surface(color = DarkBackground) {
            DownloadsPane(emptyList(), transfers, null, false, {}, {}, {}, onCancel = { cancelled = cancelled + it.id }, onCancelAll = { all = true })
        } } }
        compose.waitForIdle()
        compose.runOnIdle {
            val view = compose.activity.window.decorView
            val bmp = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
            view.draw(android.graphics.Canvas(bmp))
            val f = java.io.File(System.getProperty("user.home"), "renders/download-cancel-list.png"); f.parentFile?.mkdirs()
            f.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        }
        compose.onAllNodesWithText("Cancel")[0].performClick()
        compose.onNodeWithText("Cancel download?").assertIsDisplayed()
        compose.onNodeWithText("Keep").performClick()
        compose.runOnIdle { assertTrue(cancelled.isEmpty()) }
        compose.onAllNodesWithText("Cancel")[0].performClick()
        compose.onNodeWithText("Cancel download").performClick()
        compose.runOnIdle { assertEquals(listOf("c1"), cancelled) }
        compose.onNodeWithText("Cancel all").performClick()
        compose.onNodeWithText("Cancel all downloads?").assertIsDisplayed()
        compose.onAllNodesWithText("Cancel all")[1].performClick()
        compose.runOnIdle { assertTrue(all) }
    }

    @Test fun cancellingMidDownloadStopsTransferLeavesNoFileAndRetapWorks() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storage = OfflineStorage(context)
        val server = ServerSocket(0, 5, java.net.InetAddress.getByName("127.0.0.1"))
        val acceptor = Thread {
            while (!server.isClosed) {
                val sock = try { server.accept() } catch (_: Exception) { break }
                Thread {
                    try {
                        val input = sock.getInputStream().bufferedReader()
                        while (true) { val line = input.readLine() ?: break; if (line.isEmpty()) break }
                        val out = sock.getOutputStream()
                        out.write("HTTP/1.1 200 OK\r\nContent-Type: audio/mp4\r\nContent-Length: 50000000\r\n\r\n".toByteArray())
                        val chunk = ByteArray(8192)
                        repeat(6000) { out.write(chunk); out.flush(); Thread.sleep(5) }
                    } catch (_: Exception) {}
                    try { sock.close() } catch (_: Exception) {}
                }.start()
            }
        }
        acceptor.isDaemon = true
        acceptor.start()
        try {
            val url = "http://127.0.0.1:${server.localPort}/a"
            val manager = DownloadManager(context, YouTubeExtractor(), storage) { url }
            val song = first.copy(streamUrl = null)
            manager.enqueueTracks(listOf(song, second))
            withTimeout(5000) { while (manager.downloadTransfers.value[song.id]?.phase != "Downloading") delay(20) }
            delay(300)
            assertEquals("Downloading", manager.downloadTransfers.value[song.id]!!.phase)
            manager.cancelDownload(song.id)
            withTimeout(5000) { while (manager.isDownloading(song.id) || manager.downloadTransfers.value.containsKey(song.id)) delay(20) }
            assertFalse(storage.isDownloaded(song.id))
            val dir = context.getExternalFilesDir(android.os.Environment.DIRECTORY_MUSIC) ?: context.filesDir
            assertTrue(dir.listFiles().orEmpty().none { it.name.startsWith("c1_") })
            assertNull(manager.downloadErrors.value[song.id])
            // The queue moved on to the next song, which can be cancelled while it runs.
            withTimeout(5000) { while (manager.downloadTransfers.value[second.id]?.phase != "Downloading") delay(20) }
            manager.cancelAllDownloads()
            withTimeout(5000) { while (manager.downloadTransfers.value.isNotEmpty() || manager.isDownloading(second.id)) delay(20) }
            // Tapping Download again after a cancel starts a fresh transfer.
            manager.enqueueTracks(listOf(song))
            withTimeout(5000) { while (manager.downloadTransfers.value[song.id]?.phase != "Downloading") delay(20) }
            manager.cancelDownload(song.id)
            withTimeout(5000) { while (manager.downloadTransfers.value.isNotEmpty()) delay(20) }
        } finally { server.close() }
    }
}
