package com.example.msgguard.ui.activities

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.text.Html
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

data class LinkPreviewData(
    val title: String,
    val description: String,
    val site: String,
    val image: Bitmap?
)

/** Small, bounded Open Graph fetcher for Google Messages-style link cards. */
object LinkPreviewLoader {
    fun load(address: String): LinkPreviewData? {
        val parsed = runCatching { URL(address) }.getOrNull() ?: return null
        if (parsed.protocol !in setOf("http", "https")) return null
        val connection = runCatching { parsed.openConnection() as? HttpURLConnection }.getOrNull() ?: return null
        val html = try {
            connection.connectTimeout = 4500
            connection.readTimeout = 4500
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36")
            connection.setRequestProperty("Accept", "text/html,application/xhtml+xml")
            if (connection.responseCode !in 200..299) return null
            connection.inputStream.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var total = 0
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > MAX_HTML_BYTES) break
                    output.write(buffer, 0, count)
                }
                output.toString(Charsets.UTF_8.name())
            }
        } catch (_: Exception) {
            return null
        } finally {
            connection.disconnect()
        }

        val metadata = mutableMapOf<String, String>()
        META.findAll(html).forEach { match ->
            val tag = match.value
            val attrs = ATTRIBUTE.findAll(tag).associate {
                it.groupValues[1].lowercase(Locale.ROOT) to decode(it.groupValues[2].ifBlank { it.groupValues[3] }.ifBlank { it.groupValues[4] })
            }
            val key = (attrs["property"] ?: attrs["name"] ?: "").lowercase(Locale.ROOT)
            val value = attrs["content"].orEmpty()
            if (key.isNotBlank() && value.isNotBlank()) metadata.putIfAbsent(key, value)
        }
        val title = metadata["og:title"] ?: metadata["twitter:title"] ?: TITLE.find(html)?.groupValues?.get(1)?.let(::decode)
        val description = metadata["og:description"] ?: metadata["description"] ?: metadata["twitter:description"].orEmpty()
        val imageAddress = metadata["og:image"] ?: metadata["twitter:image"]
        val imageUrl = imageAddress?.let { runCatching { URL(parsed, it).toString() }.getOrNull() }
        val image = imageUrl?.let(::loadImage)
        val site = metadata["og:site_name"] ?: parsed.host.removePrefix("www.")
        val cleanTitle = title?.takeIf { it.isNotBlank() } ?: site
        return LinkPreviewData(cleanTitle.take(180), decode(description).take(280), site.take(80), image)
    }

    private fun loadImage(address: String): Bitmap? {
        val connection = runCatching { URL(address).openConnection() as? HttpURLConnection }.getOrNull() ?: return null
        return try {
            connection.connectTimeout = 3500
            connection.readTimeout = 3500
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36")
            if (connection.responseCode !in 200..299) return null
            val bytes = connection.inputStream.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var total = 0
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > MAX_IMAGE_BYTES) return null
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Exception) {
            null
        } finally {
            connection.disconnect()
        }
    }

    private fun decode(value: String): String =
        Html.fromHtml(value, Html.FROM_HTML_MODE_LEGACY).toString().trim()

    private val META = Regex("<meta\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val ATTRIBUTE = Regex("""([\\w:-]+)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))""")
    private val TITLE = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private const val MAX_HTML_BYTES = 1024 * 1024
    private const val MAX_IMAGE_BYTES = 2 * 1024 * 1024
}
