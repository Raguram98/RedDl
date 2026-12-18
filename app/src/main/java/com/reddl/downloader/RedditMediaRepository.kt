package com.reddl.downloader

import android.content.ContentValues
import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.jsoup.Jsoup
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.util.concurrent.TimeUnit

data class DownloadResult(
    val title: String,
    val fileName: String,
    val message: String
)

class RedditMediaRepository(private val context: Context) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    suspend fun downloadPost(postUrl: String): DownloadResult = withContext(Dispatchers.IO) {
        // Try RapidSave first because Reddit's unauthenticated .json endpoint may return HTTP 403.
        val rapidSaveUrl = resolveRapidSaveDownloadUrl(postUrl)
        if (!rapidSaveUrl.isNullOrBlank()) {
            val temp = downloadToTemp(rapidSaveUrl, ".mp4")
            val name = "RedDl_${System.currentTimeMillis()}.mp4"
            saveToDownloads(temp, name, "video/mp4")
            return@withContext DownloadResult("Reddit video", name, "Video downloaded through RapidSave and saved to Downloads/RedDl.")
        }

        val post = resolvePost(postUrl)
        val video = post.optJSONObject("secure_media")?.optJSONObject("reddit_video")
            ?: post.optJSONObject("media")?.optJSONObject("reddit_video")

        if (video != null) {
            val dashUrl = video.optString("dash_url")
            if (dashUrl.isNotBlank()) {
                downloadRedditVideo(post, dashUrl)
            } else {
                val fallback = video.optString("fallback_url")
                if (fallback.isBlank()) throw IllegalStateException("Reddit did not provide a video URL.")
                val temp = downloadToTemp(fallback, ".mp4")
                saveToDownloads(temp, safeName(post.optString("title")) + ".mp4", "video/mp4")
                DownloadResult(post.optString("title"), temp.name, "Video saved. Reddit provided a single video stream.")
            }
        } else {
            val mediaUrl = findImageUrl(post)
            val extension = extensionFromUrl(mediaUrl)
            val mime = when (extension) {
                "png" -> "image/png"
                "webp" -> "image/webp"
                "gif" -> "image/gif"
                else -> "image/jpeg"
            }
            val temp = downloadToTemp(mediaUrl, ".$extension")
            val name = safeName(post.optString("title")) + ".$extension"
            saveToDownloads(temp, name, mime)
            DownloadResult(post.optString("title"), name, "Image saved to your Downloads folder.")
        }
    }

    private fun resolveRapidSaveDownloadUrl(postUrl: String): String? {
        val rapidSavePage = "https://rapidsave.com/info?url=" +
            java.net.URLEncoder.encode(postUrl.trim(), "UTF-8")
        val request = Request.Builder()
            .url(rapidSavePage)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36")
            .header("Accept", "text/html,application/xhtml+xml")
            .header("Referer", "https://rapidsave.com/")
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("RapidSave returned HTTP ${response.code}.")
            }
            val html = response.body?.string().orEmpty()
            if (html.isBlank()) return null

            val document = Jsoup.parse(html, response.request.url.toString())
            val buttons = document.select(
                ".download-button[href*='rapidsave.com/download.php'], " +
                    ".download-button[href*='download.php'], " +
                    "a[href*='rapidsave.com/download.php']"
            )
            if (buttons.isEmpty()) return null

            val preferred = buttons.firstOrNull {
                it.text().contains("HD", ignoreCase = true)
            } ?: buttons.first()
            val downloadUrl = preferred.absUrl("href")
            return downloadUrl.takeIf { it.startsWith("https://") }
        }
    }

    private fun resolvePost(input: String): JSONObject {
        val clean = input.trim().substringBefore("?").trimEnd('/')
        val uri = Uri.parse(clean)
        val host = uri.host?.lowercase()
        if (host !in setOf("reddit.com", "www.reddit.com", "old.reddit.com", "redd.it")) {
            throw IllegalArgumentException("Please enter a valid Reddit post URL.")
        }

        val jsonUrl = "$clean.json?raw_json=1"
        val request = Request.Builder()
            .url(jsonUrl)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36 RedDl/0.2")
            .header("Accept", "application/json")
            .header("Referer", "https://www.reddit.com/")
            .build()

        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException(
                    "Reddit returned HTTP ${response.code}. It may be rate-limiting this request, or the post may be private or removed. Please try again later."
                )
            }

            val trimmedBody = body.trimStart()
            if (trimmedBody.isEmpty()) {
                throw IllegalStateException("Reddit returned an empty response. Please try again.")
            }
            if (!trimmedBody.startsWith("[")) {
                val contentType = response.header("Content-Type").orEmpty()
                if (trimmedBody.startsWith("<") || contentType.contains("text/html", ignoreCase = true)) {
                    throw IllegalStateException(
                        "Reddit returned a web page instead of post data. Reddit may be temporarily blocking automated requests. Try again later, or check that the post opens in your browser."
                    )
                }
                throw IllegalStateException("Reddit returned an unexpected response instead of post data. Please check the link and try again.")
            }

            val listing = try {
                org.json.JSONArray(body)
            } catch (error: Exception) {
                throw IllegalStateException("Reddit's post data could not be read. Please try again later.")
            }

            if (listing.length() == 0) {
                throw IllegalStateException("Reddit did not return a post. The link may be invalid, private, or removed.")
            }

            val children = listing.optJSONObject(0)
                ?.optJSONObject("data")
                ?.optJSONArray("children")
            if (children == null || children.length() == 0) {
                throw IllegalStateException("No post was found at this Reddit link.")
            }

            return children.optJSONObject(0)
                ?.optJSONObject("data")
                ?: throw IllegalStateException("Reddit returned incomplete post data.")
        }
    }

    private fun findImageUrl(post: JSONObject): String {
        val direct = post.optString("url_overridden_by_dest").ifBlank {
            post.optString("url")
        }
        if (direct.startsWith("https://") &&
            (direct.contains("i.redd.it") || direct.contains("preview.redd.it") ||
                direct.matches(Regex(".*\\.(jpg|jpeg|png|webp|gif)(\\?.*)?$", RegexOption.IGNORE_CASE)))
        ) {
            return direct.replace("&amp;", "&")
        }

        val metadata = post.optJSONObject("media_metadata")
        if (metadata != null) {
            val keys = metadata.keys()
            while (keys.hasNext()) {
                val item = metadata.optJSONObject(keys.next()) ?: continue
                val source = item.optJSONObject("s") ?: continue
                val image = source.optString("u").replace("&amp;", "&")
                if (image.startsWith("https://")) return image
            }
        }

        throw IllegalStateException("No downloadable image or video was found in this Reddit post.")
    }

    private fun downloadRedditVideo(post: JSONObject, dashUrl: String): DownloadResult {
        val manifestFile = downloadToTemp(dashUrl, ".mpd")
        val streams = readDashStreams(manifestFile, dashUrl)
        val videoUrl = streams.first
            ?: throw IllegalStateException("Could not find the video stream in Reddit's DASH manifest.")
        val audioUrl = streams.second

        val videoFile = downloadToTemp(videoUrl, ".mp4")
        val outputFile = File.createTempFile("reddl-merged-", ".mp4", context.cacheDir)

        if (audioUrl == null) {
            videoFile.copyTo(outputFile, overwrite = true)
        } else {
            val audioFile = downloadToTemp(audioUrl, ".m4a")
            muxVideoAndAudio(videoFile, audioFile, outputFile)
        }

        val name = safeName(post.optString("title")) + ".mp4"
        saveToDownloads(outputFile, name, "video/mp4")
        return DownloadResult(
            post.optString("title"),
            name,
            if (audioUrl == null) "Video saved. This post did not expose a separate audio stream."
            else "Video and audio merged and saved to your Downloads folder."
        )
    }

    private fun readDashStreams(manifest: File, manifestUrl: String): Pair<String?, String?> {
        val parser = Xml.newPullParser()
        manifest.inputStream().use { parser.setInput(it, "UTF-8") }
        var inheritedMime = ""
        var currentMime = ""
        var videoUrl: String? = null
        var audioUrl: String? = null

        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            when (parser.eventType) {
                XmlPullParser.START_TAG -> {
                    when (parser.name) {
                        "AdaptationSet" -> inheritedMime = parser.getAttributeValue(null, "mimeType") ?: ""
                        "Representation" -> currentMime = parser.getAttributeValue(null, "mimeType") ?: inheritedMime
                        "BaseURL" -> {
                            val base = parser.nextText().trim()
                            if (base.isNotBlank()) {
                                val resolved = URI(manifestUrl).resolve(base).toString()
                                val kind = currentMime.ifBlank { inheritedMime }
                                if (kind.startsWith("audio") && audioUrl == null) audioUrl = resolved
                                if (kind.startsWith("video") && videoUrl == null) videoUrl = resolved
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name == "Representation") currentMime = ""
                    if (parser.name == "AdaptationSet") inheritedMime = ""
                }
            }
        }
        return Pair(videoUrl, audioUrl)
    }

    private fun muxVideoAndAudio(video: File, audio: File, output: File) {
        val videoExtractor = MediaExtractor()
        val audioExtractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        try {
            videoExtractor.setDataSource(video.absolutePath)
            audioExtractor.setDataSource(audio.absolutePath)
            val videoTrack = findTrack(videoExtractor, "video/")
                ?: throw IllegalStateException("The downloaded video stream is not playable.")
            val audioTrack = findTrack(audioExtractor, "audio/")
                ?: throw IllegalStateException("The downloaded audio stream is not playable.")

            muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val outputVideoTrack = muxer.addTrack(videoExtractor.getTrackFormat(videoTrack))
            val outputAudioTrack = muxer.addTrack(audioExtractor.getTrackFormat(audioTrack))
            muxer.start()

            copyTrack(videoExtractor, videoTrack, muxer, outputVideoTrack)
            copyTrack(audioExtractor, audioTrack, muxer, outputAudioTrack)
            muxer.stop()
        } finally {
            runCatching { videoExtractor.release() }
            runCatching { audioExtractor.release() }
            runCatching { muxer?.release() }
        }
    }

    private fun findTrack(extractor: MediaExtractor, prefix: String): Int? {
        for (index in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith(prefix)) return index
        }
        return null
    }

    private fun copyTrack(
        extractor: MediaExtractor,
        sourceTrack: Int,
        muxer: MediaMuxer,
        targetTrack: Int
    ) {
        extractor.selectTrack(sourceTrack)
        val buffer = java.nio.ByteBuffer.allocate(1024 * 1024)
        val info = android.media.MediaCodec.BufferInfo()
        while (true) {
            val size = extractor.readSampleData(buffer, 0)
            if (size < 0) break
            info.offset = 0
            info.size = size
            info.presentationTimeUs = extractor.sampleTime
            info.flags = extractor.sampleFlags
            muxer.writeSampleData(targetTrack, buffer, info)
            extractor.advance()
        }
    }

    private fun downloadToTemp(url: String, suffix: String): File {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "RedDl/0.1 Android Reddit media downloader")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("Media download failed with HTTP ${response.code}.")
            }
            val body = response.body ?: throw IllegalStateException("Reddit returned an empty media file.")
            val file = File.createTempFile("reddl-", suffix, context.cacheDir)
            body.byteStream().use { input ->
                FileOutputStream(file).use { output -> input.copyTo(output) }
            }
            return file
        }
    }

    private fun saveToDownloads(source: File, displayName: String, mimeType: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/RedDl")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
            val destination = resolver.insert(collection, values)
                ?: throw IllegalStateException("Could not create a file in Downloads.")
            try {
                resolver.openOutputStream(destination)?.use { output ->
                    source.inputStream().use { input -> input.copyTo(output) }
                } ?: throw IllegalStateException("Could not write the downloaded file.")
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                resolver.update(destination, values, null, null)
            } catch (error: Exception) {
                resolver.delete(destination, null, null)
                throw error
            }
        } else {
            val folder = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "RedDl")
            if (!folder.exists()) folder.mkdirs()
            source.copyTo(File(folder, displayName), overwrite = true)
        }
    }

    private fun extensionFromUrl(url: String): String {
        val path = Uri.parse(url).lastPathSegment.orEmpty()
        val extension = path.substringAfterLast('.', "jpg").lowercase()
        return if (extension in setOf("jpg", "jpeg", "png", "webp", "gif")) {
            if (extension == "jpeg") "jpg" else extension
        } else "jpg"
    }

    private fun safeName(title: String): String {
        val cleaned = title.replace(Regex("[^A-Za-z0-9 _-]"), "")
            .trim()
            .replace(Regex("\\s+"), "_")
            .take(60)
        return cleaned.ifBlank { "RedDl_download" }
    }
}
