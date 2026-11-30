package com.muhammedasadn.mediaconverter.download.extractor.newpipe

import com.muhammedasadn.mediaconverter.download.MediaInfo
import com.muhammedasadn.mediaconverter.download.extractor.LinkContents
import com.muhammedasadn.mediaconverter.download.extractor.LinkEntry
import com.muhammedasadn.mediaconverter.download.playback.AudioWish
import com.muhammedasadn.mediaconverter.download.playback.PlayableStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Everything the app asks of NewPipe, in one place.
 *
 * Only this package touches the NewPipe library, so an update that changes its API is
 * fixed here and nowhere else. Every call returns null or an empty list on failure: NewPipe
 * is always the fast path, never the only one, and callers fall back to yt-dlp.
 */
object NewPipeEngine {

    fun warmUp() = NewPipeLister.ensureStarted()

    /** Whether NewPipe knows this address as a single item. Decided without a request. */
    fun handlesStream(url: String): Boolean = NewPipeLister.handlesStream(url)

    /** Whether NewPipe knows this address as a playlist or channel. Decided without a request. */
    fun handlesCollection(url: String): Boolean = NewPipeLister.handlesCollection(url)

    suspend fun list(url: String): LinkContents.Many? = NewPipeLister.list(url)

    suspend fun single(url: String): MediaInfo? = NewPipeLister.single(url)

    suspend fun search(serviceName: String, filter: String?, query: String, count: Int): List<LinkEntry> =
        withContext(Dispatchers.IO) {
            runCatching { NewPipeSearch.search(serviceName, filter, query, count) }
                .getOrDefault(emptyList())
        }

    suspend fun playable(url: String, maxHeight: Int, wish: AudioWish = AudioWish()): PlayableStream? =
        withContext(Dispatchers.IO) {
            if (!handlesStream(url)) return@withContext null
            runCatching { NewPipeStreams.playable(url, maxHeight, wish) }.getOrNull()
        }

    fun downloadDirect(
        url: String,
        requestedFormat: com.muhammedasadn.mediaconverter.download.MediaFormat,
        title: String,
        audioLanguage: String?,
        outputDir: java.io.File,
        isCancelled: () -> Boolean,
        onProgress: (fraction: Float, doneBytes: Long, totalBytes: Long, status: String) -> Unit
    ): java.io.File = NewPipeDirectDownloader.download(
        url = url,
        requestedFormat = requestedFormat,
        title = title,
        audioLanguage = audioLanguage,
        outputDir = outputDir,
        isCancelled = isCancelled,
        onProgress = onProgress
    )
}
