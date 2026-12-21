package com.muhammedasadn.mediaconverter.gallery

import com.muhammedasadn.mediaconverter.download.NetworkProxy.throughProxy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/**
 * Pure-JVM Instagram photo and carousel extractor/downloader.
 *
 * Provides a fast (~300-600ms), zero-Python fallback for Instagram photo posts (`/p/<code>/`)
 * and multi-photo carousels when `yt-dlp` reports no video formats or when `gallery-dl`
 * is unavailable, hits a cold-start binary error, or is rate-limited anonymously.
 */
object InstagramImageExtractor {

    const val MAX_IMAGE_BYTES = 25L * 1024L * 1024L
    private const val MAX_HTML_BYTES = 4 * 1024 * 1024
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    private val ALLOWED_POST_HOSTS = setOf(
        "instagram.com",
        "www.instagram.com",
        "m.instagram.com",
        "instagr.am",
        "www.instagr.am"
    )

    private val ALLOWED_CDN_SUFFIXES = listOf(
        ".cdninstagram.com",
        ".fbcdn.net",
        ".instagram.com"
    )

    private val ALLOWED_CDN_EXACT = setOf(
        "cdninstagram.com",
        "fbcdn.net",
        "instagram.com",
        "www.instagram.com"
    )

    private val SHORTCODE_PATTERN =
        Regex("""^/(?:[^/]+/)?(?:p|reel|reels|tv)/([A-Za-z0-9_-]{5,30})(?:/|$)""")

    private val IMAGE_FAILURE_MARKERS = listOf(
        "there is no video in this post",
        "no video formats found",
        "no video could be found",
        "no media found",
        "unable to extract video",
        "no downloadable media"
    )

    private val OG_IMAGE_REGEX = Regex(
        """<meta[^>]+property=["']og:image["'][^>]+content=["']([^"']+)["']""",
        RegexOption.IGNORE_CASE
    )
    private val OG_IMAGE_REV_REGEX = Regex(
        """<meta[^>]+content=["']([^"']+)["'][^>]+property=["']og:image["']""",
        RegexOption.IGNORE_CASE
    )
    private val OG_TITLE_REGEX = Regex(
        """<meta[^>]+property=["']og:title["'][^>]+content=["']([^"']+)["']""",
        RegexOption.IGNORE_CASE
    )
    private val OG_DESC_REGEX = Regex(
        """<meta[^>]+property=["']og:description["'][^>]+content=["']([^"']+)["']""",
        RegexOption.IGNORE_CASE
    )
    private val EMBED_IMAGE_REGEX = Regex(
        """class=["']EmbeddedMediaImage["'][^>]+src=["']([^"']+)["']""",
        RegexOption.IGNORE_CASE
    )
    private val DISPLAY_URL_JSON_REGEX = Regex(
        """"display_url"\s*:\s*"(https?:[^"\\]*(?:\\.[^"\\]*)*)""""
    )
    private val EMBED_USERNAME_REGEX = Regex(
        """class=["']UsernameText["'][^>]*>([^<]+)<""",
        RegexOption.IGNORE_CASE
    )
    private val EMBED_CAPTION_REGEX = Regex(
        """class=["']Caption["'][^>]*>(.*?)</div>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val HTML_TAG_REGEX = Regex("""<[^>]+>""")

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .throughProxy()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    /** Returns true when [url] is an HTTPS Instagram post/reel/tv URL. */
    fun isInstagramPostUrl(url: String): Boolean = extractShortcode(url) != null

    /** Extracts the Instagram shortcode from `/p/<code>/`, `/reel/<code>/`, `/<user>/p/<code>/`. */
    fun extractShortcode(url: String): String? {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "https" && scheme != "http") return null
        val host = uri.host?.lowercase() ?: return null
        if (host !in ALLOWED_POST_HOSTS) return null
        val path = uri.rawPath ?: return null
        return SHORTCODE_PATTERN.find(path)?.groupValues?.getOrNull(1)
    }

    /** Returns true when a yt-dlp failure message indicates an image/photo-only Instagram post. */
    fun isImageOnlyFailure(url: String, errorMessage: String): Boolean {
        if (!isInstagramPostUrl(url)) return false
        val lower = errorMessage.lowercase()
        return IMAGE_FAILURE_MARKERS.any { it in lower }
    }

    /** Strict HTTPS + Meta/Instagram CDN allowlist check to prevent SSRF. */
    fun isAllowedCdnUrl(url: String): Boolean {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        if (uri.scheme?.lowercase() != "https") return false
        val host = uri.host?.lowercase() ?: return false
        if (host in ALLOWED_CDN_EXACT) return true
        return ALLOWED_CDN_SUFFIXES.any { host.endsWith(it) }
    }

    /** Decodes JSON and HTML entity escapes in extracted image URLs. */
    internal fun unescapeUrl(raw: String): String {
        val jsonFixed = raw
            .replace("\\/", "/")
            .replace("\\u0026", "&")
            .replace("\\u002F", "/")
            .replace("\\u003d", "=")
            .replace("\\u003D", "=")
        return unescapeHtml(jsonFixed).trim()
    }

    internal fun unescapeHtml(raw: String): String = raw
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&#x27;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&#x2F;", "/")
        .replace("&#x3D;", "=")

    internal fun detectExtension(url: String, contentType: String? = null): String {
        val ct = contentType?.lowercase()?.substringBefore(';')?.trim().orEmpty()
        when (ct) {
            "image/png" -> return "png"
            "image/webp" -> return "webp"
            "image/gif" -> return "gif"
            "image/avif" -> return "avif"
            "image/jpeg", "image/jpg" -> return "jpg"
        }
        val path = runCatching { URI(url).rawPath?.lowercase().orEmpty() }.getOrDefault("")
        return when {
            path.endsWith(".png") -> "png"
            path.endsWith(".webp") -> "webp"
            path.endsWith(".gif") -> "gif"
            path.endsWith(".avif") -> "avif"
            else -> "jpg"
        }
    }

    /**
     * Parses photo/carousel items from Instagram embed HTML, full page HTML, or embedded JSON.
     * Deduplicates URLs and filters strictly through [isAllowedCdnUrl].
     */
    internal fun parseHtml(postUrl: String, shortcode: String, html: String): GalleryListing {
        val imageUrls = LinkedHashSet<String>()

        // 1) Sidecar/display_url entries inside embedded JSON carry full-resolution carousel photos.
        val scriptJson = extractShortcodeMediaJson(html)
        if (scriptJson != null) {
            val sidecar = scriptJson.optJSONObject("edge_sidecar_to_children")
                ?.optJSONArray("edges")
            if (sidecar != null && sidecar.length() > 0) {
                for (i in 0 until sidecar.length()) {
                    val node = sidecar.optJSONObject(i)?.optJSONObject("node") ?: continue
                    val isVideo = node.optBoolean("is_video", false)
                    val candidate = if (isVideo) null else pickLargestDisplayUrl(node)
                    if (candidate != null && isAllowedCdnUrl(candidate)) {
                        imageUrls.add(candidate)
                    }
                }
            } else if (!scriptJson.optBoolean("is_video", false)) {
                pickLargestDisplayUrl(scriptJson)
                    ?.takeIf(::isAllowedCdnUrl)
                    ?.let(imageUrls::add)
            }
        }

        // 2) Fallback regex over display_url fields if structured JSON was wrapped differently.
        if (imageUrls.isEmpty()) {
            DISPLAY_URL_JSON_REGEX.findAll(html).forEach { match ->
                val cleaned = unescapeUrl(match.groupValues[1])
                if (isAllowedCdnUrl(cleaned) && !cleaned.contains("s150x150") && !cleaned.contains("p150x150")) {
                    imageUrls.add(cleaned)
                }
            }
        }

        // 3) Embed HTML image tag fallback.
        if (imageUrls.isEmpty()) {
            EMBED_IMAGE_REGEX.findAll(html).forEach { match ->
                val cleaned = unescapeUrl(match.groupValues[1])
                if (isAllowedCdnUrl(cleaned)) imageUrls.add(cleaned)
            }
        }

        // 4) OpenGraph og:image fallback (single cover/photo).
        if (imageUrls.isEmpty()) {
            (OG_IMAGE_REGEX.find(html) ?: OG_IMAGE_REV_REGEX.find(html))?.groupValues?.getOrNull(1)
                ?.let(::unescapeUrl)
                ?.takeIf(::isAllowedCdnUrl)
                ?.let(imageUrls::add)
        }

        val author = EMBED_USERNAME_REGEX.find(html)?.groupValues?.getOrNull(1)
            ?.let(::unescapeHtml)?.trim().orEmpty()
            .ifBlank {
                scriptJson?.optJSONObject("owner")?.optString("username")?.trim().orEmpty()
            }

        val caption = EMBED_CAPTION_REGEX.find(html)?.groupValues?.getOrNull(1)
            ?.replace(HTML_TAG_REGEX, " ")
            ?.let(::unescapeHtml)
            ?.replace(Regex("\\s+"), " ")
            ?.trim()
            .orEmpty()
            .ifBlank {
                OG_DESC_REGEX.find(html)?.groupValues?.getOrNull(1)?.let(::unescapeHtml)?.trim().orEmpty()
            }

        val title = OG_TITLE_REGEX.find(html)?.groupValues?.getOrNull(1)
            ?.let(::unescapeHtml)?.trim().orEmpty()
            .ifBlank {
                caption.take(120).ifBlank { "Instagram post $shortcode" }
            }

        val canonicalPostUrl = "https://www.instagram.com/p/$shortcode/"
        val items = imageUrls.toList().mapIndexed { index, imgUrl ->
            val ext = detectExtension(imgUrl)
            GalleryItem(
                index = index + 1,
                url = imgUrl,
                extension = ext,
                title = title,
                author = author,
                site = "instagram",
                width = 0,
                height = 0,
                thumbnail = imgUrl,
                postKey = "instagram:shortcode:$shortcode",
                postUrl = canonicalPostUrl.ifBlank { postUrl },
                caption = caption
            )
        }
        return GalleryListing(items = items, posts = emptyList())
    }

    private fun extractShortcodeMediaJson(html: String): JSONObject? {
        val marker = "\"shortcode_media\":"
        val idx = html.indexOf(marker)
        if (idx < 0) return null
        val start = html.indexOf('{', idx + marker.length)
        if (start < 0) return null
        var depth = 0
        var inString = false
        var escape = false
        for (i in start until html.length) {
            val ch = html[i]
            if (escape) {
                escape = false
                continue
            }
            if (ch == '\\' && inString) {
                escape = true
                continue
            }
            if (ch == '"') {
                inString = !inString
                continue
            }
            if (!inString) {
                when (ch) {
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) {
                            return runCatching { JSONObject(html.substring(start, i + 1)) }.getOrNull()
                        }
                    }
                }
            }
        }
        return null
    }

    private fun pickLargestDisplayUrl(node: JSONObject): String? {
        val resources: JSONArray? = node.optJSONArray("display_resources")
        if (resources != null && resources.length() > 0) {
            var bestUrl: String? = null
            var bestWidth = -1
            for (i in 0 until resources.length()) {
                val r = resources.optJSONObject(i) ?: continue
                val src = r.optString("src").takeIf { it.startsWith("https://") }?.let(::unescapeUrl) ?: continue
                val w = r.optInt("config_width", 0)
                if (w > bestWidth) {
                    bestWidth = w
                    bestUrl = src
                }
            }
            if (bestUrl != null) return bestUrl
        }
        return node.optString("display_url")
            .takeIf { it.startsWith("https://") }
            ?.let(::unescapeUrl)
    }

    /** Fetches an Instagram photo/carousel listing directly over HTTPS. */
    suspend fun list(url: String): GalleryListing = withContext(Dispatchers.IO) {
        val shortcode = extractShortcode(url)
            ?: throw GalleryDlException(GalleryDlException.Kind.OTHER, "Not a valid Instagram post URL")

        val endpoints = listOf(
            "https://www.instagram.com/p/$shortcode/embed/captioned/",
            "https://www.instagram.com/p/$shortcode/"
        )
        var lastError: Exception? = null
        for (endpoint in endpoints) {
            coroutineContext.ensureActive()
            try {
                val html = fetchText(endpoint)
                val parsed = parseHtml(url, shortcode, html)
                if (parsed.items.isNotEmpty()) return@withContext parsed
            } catch (e: Exception) {
                lastError = e
            }
        }
        val msg = lastError?.message ?: "Instagram photo could not be read without signing in"
        throw GalleryDlException(GalleryDlException.Kind.LOGIN_REQUIRED, msg, lastError)
    }

    /**
     * Downloads verified Instagram CDN image URLs directly into [workDir] with atomic writes,
     * strict HTTPS CDN allowlist enforcement, Content-Type validation, and a 25 MB per-image cap.
     */
    suspend fun downloadImages(
        urls: List<String>,
        workDir: File,
        stem: String = "instagram",
        onFetched: (Int) -> Unit = {}
    ): Int = withContext(Dispatchers.IO) {
        val safeStem = stem.replace(Regex("[^A-Za-z0-9_-]"), "_").take(40).ifBlank { "instagram" }
        var savedCount = 0
        urls.forEachIndexed { idx, imgUrl ->
            coroutineContext.ensureActive()
            if (!isAllowedCdnUrl(imgUrl)) {
                throw SecurityException("Blocked disallowed image host")
            }
            val req = Request.Builder()
                .url(imgUrl)
                .header("User-Agent", USER_AGENT)
                .header("Referer", "https://www.instagram.com/")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw GalleryDlException(
                        GalleryDlException.Kind.OTHER,
                        "Image download failed with HTTP ${resp.code}"
                    )
                }
                val body = resp.body ?: error("Empty image response")
                val contentType = resp.header("Content-Type")
                if (contentType != null && !contentType.lowercase().startsWith("image/")) {
                    throw GalleryDlException(
                        GalleryDlException.Kind.OTHER,
                        "Unexpected content type: $contentType"
                    )
                }
                val ext = detectExtension(imgUrl, contentType)
                val suffix = if (urls.size > 1) "_${String.format("%02d", idx + 1)}" else ""
                val outFile = File(workDir, "$safeStem$suffix.$ext")
                val partFile = File(workDir, "$safeStem$suffix.$ext.part")
                try {
                    var total = 0L
                    body.byteStream().use { input ->
                        FileOutputStream(partFile).use { output ->
                            val buf = ByteArray(16 * 1024)
                            while (true) {
                                coroutineContext.ensureActive()
                                val read = input.read(buf)
                                if (read == -1) break
                                total += read
                                if (total > MAX_IMAGE_BYTES) {
                                    throw GalleryDlException(
                                        GalleryDlException.Kind.OTHER,
                                        "Image exceeded 25 MB safety limit"
                                    )
                                }
                                output.write(buf, 0, read)
                            }
                        }
                    }
                    if (!partFile.renameTo(outFile)) {
                        partFile.copyTo(outFile, overwrite = true)
                        partFile.delete()
                    }
                    savedCount++
                    onFetched(savedCount)
                } finally {
                    partFile.delete()
                }
            }
        }
        savedCount
    }

    private fun fetchText(url: String): String {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "en-US,en;q=0.9")
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val body = resp.body ?: error("Empty response body")
            val bytes = body.source().use { source ->
                source.request(MAX_HTML_BYTES.toLong() + 1)
                val size = minOf(source.buffer.size, MAX_HTML_BYTES.toLong())
                source.buffer.readByteArray(size)
            }
            return String(bytes, Charsets.UTF_8)
        }
    }
}
