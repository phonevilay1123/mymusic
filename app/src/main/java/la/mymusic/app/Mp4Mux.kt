package la.mymusic.app

import android.annotation.SuppressLint
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer

/**
 * Joins a picture-only MP4 and a sound-only M4A into one normal MP4 (or rewrites a single
 * M4A so every music player can open it). YouTube serves them as separate files.
 */
object Mp4Mux {

    @SuppressLint("WrongConstant")
    fun mux(inputs: List<File>, output: File) {
        val extractors = inputs.map { f -> MediaExtractor().apply { setDataSource(f.path) } }
        val muxer = MediaMuxer(output.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val tracks = mutableListOf<Pair<MediaExtractor, Int>>() // extractor -> muxer track
            var maxInput = 1024 * 1024
            for (ex in extractors) {
                for (t in 0 until ex.trackCount) {
                    val format = ex.getTrackFormat(t)
                    val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                    if (mime.startsWith("audio/") || mime.startsWith("video/")) {
                        ex.selectTrack(t)
                        if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                            maxInput = maxOf(maxInput, format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                        }
                        tracks += ex to muxer.addTrack(format)
                        break
                    }
                }
            }
            require(tracks.isNotEmpty()) { "No audio or video track found" }
            muxer.start()

            val buffer = ByteBuffer.allocate(maxInput * 2)
            val info = MediaCodec.BufferInfo()
            for ((ex, track) in tracks) {
                while (true) {
                    buffer.clear()
                    val size = ex.readSampleData(buffer, 0)
                    if (size < 0) break
                    val flags = if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0)
                        MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                    info.set(0, size, ex.sampleTime, flags)
                    muxer.writeSampleData(track, buffer, info)
                    ex.advance()
                }
            }
            muxer.stop()
        } finally {
            runCatching { muxer.release() }
            extractors.forEach { runCatching { it.release() } }
        }
    }
}
