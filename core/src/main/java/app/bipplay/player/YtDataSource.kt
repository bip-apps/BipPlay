package app.bipplay.player

import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import app.bipplay.data.Http
import okhttp3.Response
import java.io.IOException
import java.io.InputStream

/**
 * Media3 DataSource for YouTube media. Large reads are split into bounded chunks
 * (YouTube throttles or rejects huge open-ended requests), and the request style
 * matches whichever engine produced the URL (see [Http.openStream]).
 */
@UnstableApi
class YtDataSource : BaseDataSource(/* isNetwork = */ true) {

    private var response: Response? = null
    private var input: InputStream? = null
    private var uri: Uri? = null
    private var url: String = ""
    private var position = 0L          // next byte to fetch from the server
    private var end = -1L              // exclusive end, or -1 if unknown
    private var bytesRemaining = UNSET
    private var opened = false
    private var requestNumber = 0
    private var chunkStartedMs = 0L
    private var chunkBytes = 0L

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        url = dataSpec.uri.toString()
        transferInitializing(dataSpec)

        position = dataSpec.position
        end = when {
            dataSpec.length != UNSET -> dataSpec.position + dataSpec.length
            else -> Http.knownLength(url).takeIf { it > 0 } ?: -1L
        }
        if (end in 0..position) {
            // Nothing left to read.
            bytesRemaining = 0
            opened = true
            transferStarted(dataSpec)
            return 0
        }
        openChunk()

        bytesRemaining = if (end >= 0) end - dataSpec.position else UNSET
        opened = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    private fun openChunk() {
        closeResponse()
        val length = if (end >= 0) minOf(CHUNK, end - position) else -1L
        val started = SystemClock.elapsedRealtime()
        val resp = try {
            Http.openStream(url, position, length, requestNumber++)
        } catch (failure: Exception) {
            PlaybackStats.httpRequest(-1, SystemClock.elapsedRealtime() - started, length)
            throw failure
        }
        PlaybackStats.httpRequest(resp.code, SystemClock.elapsedRealtime() - started, length)
        chunkStartedMs = started
        chunkBytes = 0L
        if (!resp.isSuccessful) {
            val code = resp.code
            resp.close()
            throw IOException("HTTP $code while loading media")
        }
        val stream = resp.body.byteStream()
        // A server that ignores Range sends the whole file (200); skip to where we need to be.
        val ignoredRange = resp.code == 200 && position > 0 &&
            resp.header("Content-Range") == null && !resp.request.url.toString().contains("&range=")
        if (ignoredRange) {
            var toSkip = position
            while (toSkip > 0) {
                val skipped = stream.skip(toSkip)
                if (skipped <= 0) throw IOException("Could not skip to requested position")
                toSkip -= skipped
            }
        }
        response = resp
        input = stream
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        val want = if (bytesRemaining == UNSET) length else minOf(length.toLong(), bytesRemaining).toInt()

        var read = input?.read(buffer, offset, want) ?: -1
        if (read == -1 && end >= 0 && position < end) {
            // Current chunk finished; fetch the next one.
            openChunk()
            read = input?.read(buffer, offset, want) ?: -1
        }
        if (read == -1) {
            if (bytesRemaining != UNSET && bytesRemaining > 0) {
                throw IOException("Connection closed early ($bytesRemaining bytes missing)")
            }
            return C.RESULT_END_OF_INPUT
        }
        position += read
        chunkBytes += read
        if (bytesRemaining != UNSET) bytesRemaining -= read
        bytesTransferred(read)
        return read
    }

    override fun getUri(): Uri? = uri

    override fun getResponseHeaders(): Map<String, List<String>> =
        response?.headers?.toMultimap() ?: emptyMap()

    private fun closeResponse() {
        if (response != null && chunkStartedMs > 0) {
            PlaybackStats.httpRead(SystemClock.elapsedRealtime() - chunkStartedMs, chunkBytes)
        }
        chunkStartedMs = 0L
        chunkBytes = 0L
        try {
            input?.close()
            response?.close()
        } catch (_: IOException) {
        }
        input = null
        response = null
    }

    override fun close() {
        closeResponse()
        uri = null
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    class Factory : DataSource.Factory {
        override fun createDataSource(): DataSource = YtDataSource()
    }

    private companion object {
        const val UNSET = -1L // C.LENGTH_UNSET
        const val CHUNK = 8L * 1024 * 1024
    }
}
