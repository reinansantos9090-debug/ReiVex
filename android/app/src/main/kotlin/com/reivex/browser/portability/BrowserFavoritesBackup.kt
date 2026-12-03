package com.reivex.browser.portability

import com.reivex.browser.downloads.BROWSER_FAVORITE_LIMIT
import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import com.reivex.browser.portability.PortableBackupException.Reason
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.StringReader
import java.io.StringWriter
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction


/** A separate interchange format. No raw browser URL, title, visit, or preference enters the file. */
internal object BrowserFavoritesBackup {
    private const val FORMAT = "reivex-browser-favorite-sites"
    private const val VERSION = 1L
    internal const val MAX_BYTES = 24 * 1024

    fun safeOrigin(url: String): String {
        val origin = portableWebUrl(url, originOnly = true)
        if (origin.length > 270 || origin.isEmpty()) return ""
        val uri = URI(origin)
        return when {
            uri.scheme == "https" && uri.port == 443 -> origin.removeSuffix(":443")
            uri.scheme == "http" && uri.port == 80 -> origin.removeSuffix(":80")
            else -> origin
        }
    }

    fun originsFromFavorites(urls: Iterable<String>): List<String> = urls
        .map(::safeOrigin).filter(String::isNotEmpty).distinct()
        .take(BROWSER_FAVORITE_LIMIT)

    fun encode(origins: List<String>): ByteArray {
        validate(origins)
        val payload = json {
            beginArray()
            origins.forEach { value(it) }
            endArray()
        }
        return json {
            beginObject().name("format").value(FORMAT).name("version").value(VERSION)
                .name("sha256").value(sha256(payload.toByteArray(Charsets.UTF_8)))
                .name("sites").value(payload).endObject()
        }.toByteArray(Charsets.UTF_8).also { requirePortable(it.size <= MAX_BYTES, Reason.SIZE) }
    }

    fun decode(input: InputStream): List<String> {
        val bytes = readLimited(input)
        return try {
            val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
            val fields = JsonReader(StringReader(text)).use { reader ->
                reader.beginObject()
                val fields = linkedMapOf<String, String>()
                while (reader.hasNext()) {
                    val key = reader.nextName()
                    requirePortable(key in setOf("format", "version", "sha256", "sites") && key !in fields)
                    requirePortable(reader.peek() == (if (key == "version") JsonToken.NUMBER else JsonToken.STRING))
                    fields[key] = reader.nextString()
                }
                reader.endObject()
                requirePortable(reader.peek() == JsonToken.END_DOCUMENT && fields.size == 4)
                fields
            }
            requirePortable(fields["format"] == FORMAT)
            requirePortable(fields["version"] == VERSION.toString(), Reason.VERSION)
            val payload = checkNotNull(fields["sites"])
            requirePortable(fields["sha256"] == sha256(payload.toByteArray(Charsets.UTF_8)), Reason.CHECKSUM)
            JsonReader(StringReader(payload)).use { reader ->
                reader.beginArray()
                val origins = mutableListOf<String>()
                while (reader.hasNext()) {
                    requirePortable(origins.size < BROWSER_FAVORITE_LIMIT, Reason.SIZE)
                    requirePortable(reader.peek() == JsonToken.STRING)
                    origins.add(reader.nextString())
                }
                reader.endArray()
                requirePortable(reader.peek() == JsonToken.END_DOCUMENT)
                origins.also(::validate)
            }
        } catch (e: PortableBackupException) {
            throw e
        } catch (_: IOException) {
            throw PortableBackupException(Reason.FORMAT)
        } catch (_: IllegalStateException) {
            throw PortableBackupException(Reason.FORMAT)
        }
    }

    private fun validate(origins: List<String>) {
        requirePortable(origins.size <= BROWSER_FAVORITE_LIMIT, Reason.SIZE)
        requirePortable(origins.toSet().size == origins.size)
        origins.forEach {
            requirePortable(it.length <= 270, Reason.SIZE)
            requirePortable(it.isNotEmpty() && it == safeOrigin(it))
        }
    }

    private fun readLimited(input: InputStream): ByteArray {
        val result = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) return result.toByteArray()
            if (count == 0) {
                val next = input.read()
                if (next < 0) return result.toByteArray()
                requirePortable(result.size() < MAX_BYTES, Reason.SIZE)
                result.write(next)
            } else {
                requirePortable(result.size() + count <= MAX_BYTES, Reason.SIZE)
                result.write(buffer, 0, count)
            }
        }
    }

    private inline fun json(write: JsonWriter.() -> Unit): String {
        val out = StringWriter()
        JsonWriter(out).use(write)
        return out.toString()
    }
}
