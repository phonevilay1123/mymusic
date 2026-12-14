package la.mymusic.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

/** Downloads videos or their sound in the background, one at a time. */
class DownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val oneAtATime = Mutex()
    private var pending = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createChannel()
        ServiceCompat.startForeground(
            this, NOTIFICATION_ID, notification(getString(R.string.downloading), null, 0),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )
        val entryId = intent?.getStringExtra(EXTRA_ENTRY)
        val entry = entryId?.let(DownloadStore::get)
        if (entry == null) {
            if (pending == 0) stopSelf()
            return START_NOT_STICKY
        }
        pending++
        val job = scope.launch {
            oneAtATime.withLock { run(entry) }
            synchronized(this@DownloadService) {
                pending--
                if (pending == 0) {
                    ServiceCompat.stopForeground(this@DownloadService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
        jobs[entry.id] = job
        job.invokeOnCompletion { jobs.remove(entry.id) }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun run(entry: DownloadEntry) {
        val id = entry.id
        DownloadStore.update(id) { it.copy(status = DownloadEntry.Status.RUNNING, progress = 0) }
        val tmpFiles = mutableListOf<File>()
        try {
            val info = YtRepository.streamInfo(entry.videoId)
            val audio = YtRepository.bestAudio(info, m4aOnly = true)
                ?: throw IOException("No M4A audio")

            // What to fetch: (url, size) pairs
            val parts = mutableListOf(audio.content to (audio.itagItem?.contentLength ?: -1L))
            var muxedVideo = false
            if (!entry.audioOnly) {
                val video = YtRepository.videoFor(info, entry.height)
                if (video != null && video.format == MediaFormat.MPEG_4) {
                    parts.add(0, video.content to (video.itagItem?.contentLength ?: -1L))
                } else {
                    // No H.264 picture-only stream: take the file that already has sound.
                    val m = info.videoStreams.filter {
                        it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP &&
                            it.format == MediaFormat.MPEG_4
                    }.maxByOrNull { it.height } ?: throw IOException("No MP4 video")
                    parts.clear()
                    parts += m.content to (m.itagItem?.contentLength ?: -1L)
                    muxedVideo = true
                }
            }

            val total = parts.sumOf { maxOf(it.second, 0L) }.coerceAtLeast(1L)
            var done = 0L
            var lastPercent = -1
            for ((i, part) in parts.withIndex()) {
                val tmp = File(DownloadStore.dir, "$id.part$i")
                tmpFiles += tmp
                fetch(part.first, tmp) { bytes ->
                    done += bytes
                    val percent = ((done * 100) / total).toInt().coerceIn(0, 99)
                    if (percent != lastPercent) {
                        lastPercent = percent
                        DownloadStore.update(id) { it.copy(progress = percent) }
                        notify(entry.title, percent)
                    }
                }
            }

            val out = File(entry.path)
            if (muxedVideo) {
                tmpFiles[0].renameTo(out)
            } else {
                Mp4Mux.mux(tmpFiles, out)
            }
            DownloadStore.update(id) {
                it.copy(status = DownloadEntry.Status.DONE, progress = 100, sizeBytes = out.length())
            }
        } catch (e: Throwable) {
            if (DownloadStore.get(id) != null) {
                DownloadStore.update(id) {
                    it.copy(status = DownloadEntry.Status.FAILED, error = e.message ?: e.javaClass.simpleName)
                }
            }
            if (e is kotlinx.coroutines.CancellationException) throw e
        } finally {
            tmpFiles.forEach { it.delete() }
        }
    }

    /** Download one YouTube URL in chunks. */
    private suspend fun fetch(url: String, file: File, onBytes: (Long) -> Unit) {
        var position = 0L
        var requestNumber = 0
        val buffer = ByteArray(64 * 1024)
        file.outputStream().use { out ->
            while (true) {
                coroutineContext.ensureActive()
                val end = position + CHUNK - 1
                YtHttp.client.newCall(YtHttp.rangeRequest(url, position, end, requestNumber++))
                    .execute().use { r ->
                        if (r.code == 416) return
                        if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                        val input = r.body?.byteStream() ?: throw IOException("Empty response")
                        var chunkBytes = 0L
                        while (true) {
                            coroutineContext.ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            chunkBytes += n
                            onBytes(n.toLong())
                        }
                        position += chunkBytes
                        if (chunkBytes < CHUNK) return
                    }
            }
        }
    }

    // ---------------------------------------------------------------- notification

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.downloads), NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun notification(title: String, text: String?, percent: Int) =
        NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(100, percent, percent == 0)
            .setContentIntent(
                PendingIntent.getActivity(
                    this, 1,
                    Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, MainActivity.TAB_LIBRARY),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
            )
            .build()

    private fun notify(title: String, percent: Int) {
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, notification(title, "$percent%", percent))
    }

    companion object {
        private const val CHANNEL = "downloads"
        private const val NOTIFICATION_ID = 42
        private const val EXTRA_ENTRY = "entry"
        private const val CHUNK = 4L * 1024 * 1024

        private val jobs = ConcurrentHashMap<String, Job>()

        fun start(context: Context, item: VideoItem, audioOnly: Boolean, height: Int) {
            val entry = DownloadStore.create(
                item.id, item.title, item.channel, item.thumbnail, audioOnly, height
            )
            val intent = Intent(context, DownloadService::class.java).putExtra(EXTRA_ENTRY, entry.id)
            androidx.core.content.ContextCompat.startForegroundService(context, intent)
        }

        fun cancelAndDelete(id: String) {
            jobs.remove(id)?.cancel()
            DownloadStore.remove(id)
        }
    }
}
