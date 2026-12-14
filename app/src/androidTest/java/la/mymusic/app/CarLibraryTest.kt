package la.mymusic.app

import android.content.ComponentName
import androidx.media3.common.Player
import androidx.media3.session.MediaBrowser
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/**
 * Browses the app the way Android Auto does: root -> folders -> songs, then plays one.
 * Needs the network (it searches YouTube).
 */
@RunWith(AndroidJUnit4::class)
class CarLibraryTest {

    @Test
    fun browseAndPlay() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val token = SessionToken(ctx, ComponentName(ctx, PlaybackService::class.java))
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        lateinit var browser: MediaBrowser
        val done = java.util.concurrent.CountDownLatch(1)
        main.post {
            val f = MediaBrowser.Builder(ctx, token).buildAsync()
            f.addListener({ browser = f.get(); done.countDown() }, main::post)
        }
        assertTrue(done.await(20, TimeUnit.SECONDS))

        fun <T> onMain(block: () -> com.google.common.util.concurrent.ListenableFuture<T>): T {
            var future: com.google.common.util.concurrent.ListenableFuture<T>? = null
            InstrumentationRegistry.getInstrumentation().runOnMainSync { future = block() }
            return future!!.get(60, TimeUnit.SECONDS)
        }

        val root = onMain { browser.getLibraryRoot(null) }.value!!
        val folders = onMain { browser.getChildren(root.mediaId, 0, 50, null) }.value!!
        android.util.Log.i("CarLibraryTest", "folders: " + folders.map { it.mediaMetadata.title })
        assertEquals(4, folders.size)

        val lao = folders.first()
        val songs = onMain { browser.getChildren(lao.mediaId, 0, 50, null) }.value!!
        android.util.Log.i("CarLibraryTest", "songs: ${songs.size}, first: ${songs.firstOrNull()?.mediaMetadata?.title}")
        assertTrue(songs.isNotEmpty())
        assertTrue(songs.all { it.mediaMetadata.isPlayable == true })

        // covers: content:// addresses that open to a real image
        val art = songs.first().mediaMetadata.artworkUri!!
        assertEquals("content", art.scheme)
        val bytes = ctx.contentResolver.openInputStream(art)!!.use { it.readBytes() }
        val bmp = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        android.util.Log.i("CarLibraryTest", "cover: ${bytes.size} bytes, ${bmp?.width}x${bmp?.height}")
        assertTrue(bmp != null && bmp.width > 0)

        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            browser.setMediaItem(songs.first())
            browser.prepare()
            browser.play()
        }
        var state = 0
        repeat(40) {
            Thread.sleep(500)
            InstrumentationRegistry.getInstrumentation().runOnMainSync { state = if (browser.isPlaying) 99 else browser.playbackState }
            if (state == 99) return@repeat
        }
        android.util.Log.i("CarLibraryTest", "playing state: $state")
        assertEquals(99, state)
        InstrumentationRegistry.getInstrumentation().runOnMainSync { browser.stop(); browser.release() }
    }
}
