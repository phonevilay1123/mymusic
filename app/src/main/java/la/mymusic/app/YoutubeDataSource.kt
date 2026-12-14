package la.mymusic.app

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import java.io.IOException
import java.io.InputStream
import kotlin.math.min

/** Streams a YouTube `videoplayback` URL to the player in chunks (see [YtHttp]). */
@UnstableApi
class YoutubeDataSource : BaseDataSource(true) {

    class Factory : DataSource.Factory {
        override fun createDataSource(): DataSource = YoutubeDataSource()
    }

    private var dataSpec: DataSpec? = null
    private var response: okhttp3.Response? = null
    private var stream: InputStream? = null
    private var opened = false

    private var position = 0L          // absolute offset of the next byte to return
    private var endPosition = -1L      // exclusive end, or -1 when unbounded
    private var chunkRequested = 0L
    private var chunkRead = 0L
    private var requestNumber = 0

    override fun open(dataSpec: DataSpec): Long {
        this.dataSpec = dataSpec
        transferInitializing(dataSpec)
        position = dataSpec.position
        endPosition = if (dataSpec.length == C.LENGTH_UNSET.toLong()) -1
        else dataSpec.position + dataSpec.length

        if (!openChunk(dataSpec)) {
            throw HttpDataSource.InvalidResponseCodeException(
                416, "Range not satisfiable", null, emptyMap(), dataSpec, ByteArray(0)
            )
        }
        opened = true
        transferStarted(dataSpec)
        return dataSpec.length
    }

    /** Returns false when the server says there is nothing left (HTTP 416). */
    private fun openChunk(spec: DataSpec): Boolean {
        val chunkEnd = if (endPosition < 0) position + CHUNK_SIZE - 1
        else min(position + CHUNK_SIZE, endPosition) - 1
        chunkRequested = chunkEnd - position + 1
        chunkRead = 0

        val request = YtHttp.rangeRequest(spec.uri.toString(), position, chunkEnd, requestNumber++)
        val resp = try {
            YtHttp.client.newCall(request).execute()
        } catch (e: IOException) {
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                e, spec, HttpDataSource.HttpDataSourceException.TYPE_OPEN
            )
        }
        if (resp.code == 416) {
            resp.close()
            return false
        }
        if (!resp.isSuccessful) {
            val code = resp.code
            val message = resp.message
            val headers = resp.headers.toMultimap()
            resp.close()
            throw HttpDataSource.InvalidResponseCodeException(
                code, message, null, headers, spec, ByteArray(0)
            )
        }
        response = resp
        stream = resp.body?.byteStream()
        return true
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val spec = dataSpec ?: return C.RESULT_END_OF_INPUT
        while (true) {
            if (endPosition >= 0 && position >= endPosition) return C.RESULT_END_OF_INPUT
            val input = stream ?: return C.RESULT_END_OF_INPUT
            val toRead = if (endPosition >= 0) min(length.toLong(), endPosition - position).toInt()
            else length
            val n = try {
                input.read(buffer, offset, toRead)
            } catch (e: IOException) {
                throw HttpDataSource.HttpDataSourceException.createForIOException(
                    e, spec, HttpDataSource.HttpDataSourceException.TYPE_READ
                )
            }
            if (n > 0) {
                position += n
                chunkRead += n
                bytesTransferred(n)
                return n
            }
            // This chunk is done. A short chunk means we reached the end of the file.
            val chunkWasFull = chunkRead >= chunkRequested
            closeResponse()
            if (!chunkWasFull || !openChunk(spec)) return C.RESULT_END_OF_INPUT
        }
    }

    override fun getUri(): Uri? = dataSpec?.uri

    override fun close() {
        closeResponse()
        if (opened) {
            opened = false
            transferEnded()
        }
        dataSpec = null
    }

    private fun closeResponse() {
        runCatching { stream?.close() }
        runCatching { response?.close() }
        stream = null
        response = null
    }

    private companion object {
        const val CHUNK_SIZE = 1024L * 1024
    }
}
