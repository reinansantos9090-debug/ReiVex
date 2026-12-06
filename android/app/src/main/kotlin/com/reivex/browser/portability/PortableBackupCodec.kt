package com.reivex.browser.portability

import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import com.reivex.browser.portability.PortableBackupException.Reason
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.StringReader
import java.io.StringWriter
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

object PortableBackupCodec {
    const val VERSION = 1
    const val MAX_BYTES = 8 * 1024 * 1024
    const val MAX_PROJECTS = 1000
    const val MAX_ENTRIES = 5000
    const val MAX_PAGES = 3000
    private const val FORMAT = "reivex-portable-backup"

    fun encode(snapshot: PortableSnapshot): ByteArray {
        val payload = payload(snapshot)
        return json {
            fields("format" to FORMAT, "version" to VERSION.toLong(),
                "sha256" to sha256(payload.toByteArray(Charsets.UTF_8)), "payload" to payload)
        }.toByteArray(Charsets.UTF_8).also { requirePortable(it.size <= MAX_BYTES, Reason.SIZE) }
    }

    fun decode(input: InputStream): PortableSnapshot {
        val source = readLimited(input)
        return try {
            val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(source)).toString()
            val envelope = parse(text, envelope = true).obj("format", "version", "sha256", "payload")
            requirePortable(envelope.str("format") == FORMAT)
            requirePortable(envelope.long("version") == VERSION.toLong(), Reason.VERSION)
            val payload = envelope.str("payload")
            requirePortable(sha256(payload.toByteArray(Charsets.UTF_8)) == envelope.str("sha256"), Reason.CHECKSUM)
            readPayload(payload)
        } catch (e: PortableBackupException) {
            throw e
        } catch (_: IOException) {
            throw PortableBackupException(Reason.FORMAT)
        } catch (_: IllegalStateException) {
            throw PortableBackupException(Reason.FORMAT)
        }
    }

    internal fun fingerprint(snapshot: PortableSnapshot): String =
        sha256(payload(snapshot).toByteArray(Charsets.UTF_8))

    private fun payload(snapshot: PortableSnapshot): String {
        validate(snapshot)
        val canonical = snapshot.canonical()
        return json {
            beginObject()
            name("projects").beginArray()
            canonical.projects.forEach {
                fields("id" to it.id, "name" to it.name, "description" to it.description, "category" to it.category,
                    "language" to it.language, "technology" to it.technology, "repository" to it.repository,
                    "website" to it.website, "version" to it.version, "status" to it.status, "icon" to it.icon,
                    "favorite" to it.favorite, "archived" to it.archived, "created" to it.created,
                    "tags" to it.tags, "priority" to it.priority, "sortOrder" to it.sortOrder.toLong())
            }
            endArray()
            name("entries").beginArray()
            canonical.entries.forEach {
                fields("id" to it.id, "projectId" to it.projectId, "kind" to it.kind, "title" to it.title, "body" to it.body,
                    "url" to it.url, "priority" to it.priority, "status" to it.status, "deadline" to it.deadline,
                    "created" to it.created, "completedAt" to it.completedAt)
            }
            endArray()
            listOf("favorites" to canonical.favorites, "history" to canonical.history).forEach { (name, pages) ->
                name(name).beginArray()
                pages.forEach { fields("id" to it.id, "title" to it.title, "url" to it.url, "visited" to it.visited) }
                endArray()
            }
            name("preferences").apply { fields("browserProtection" to canonical.preferences.browserProtection) }
            endObject()
        }
    }

    internal fun validate(value: PortableSnapshot) {
        requirePortable(value.projects.size <= MAX_PROJECTS && value.entries.size <= MAX_ENTRIES &&
            value.favorites.size <= MAX_PAGES && value.history.size <= MAX_PAGES, Reason.SIZE)
        var total = 0L
        fun str(s: String, max: Int, required: Boolean = false) {
            requirePortable(s.length <= max, Reason.SIZE)
            requirePortable(!required || s.isNotBlank())
            requirePortable(Charsets.UTF_8.newEncoder().canEncode(s) && '\u0000' !in s)
            total += s.toByteArray(Charsets.UTF_8).size
            requirePortable(total <= MAX_BYTES / 2, Reason.SIZE)
        }
        fun id(s: String) {
            str(s, 80, true)
            requirePortable(s.matches(Regex("[A-Za-z0-9_-]+")))
        }
        fun url(s: String, originOnly: Boolean, required: Boolean = false) {
            str(s, 2048, required)
            requirePortable(s == portableWebUrl(s, originOnly))
        }
        val ids = hashSetOf<String>()
        value.projects.forEach {
            id(it.id); requirePortable(ids.add(it.id)); str(it.name, 120, true)
            str(it.description, 16000)
            listOf(it.category, it.language, it.technology, it.version, it.status, it.icon).forEach { s -> str(s, 240) }
            url(it.repository, false); url(it.website, true); requirePortable(it.created >= 0)
            requirePortable(it.tags.size <= 32, Reason.SIZE)
            it.tags.forEach { tag -> str(tag, 50, true) }
            requirePortable(it.sortOrder in 0..999999 && it.priority in setOf("LOW", "NORMAL", "HIGH"))
        }
        val entryIds = hashSetOf<String>()
        value.entries.forEach {
            id(it.id); id(it.projectId)
            requirePortable(entryIds.add(it.id) && it.projectId in ids)
            str(it.title, 240, true); str(it.body, 16000); url(it.url, true, it.kind == "LINK")
            requirePortable(it.kind in setOf("TASK", "NOTE", "DOC", "LINK"))
            requirePortable(it.priority in setOf("LOW", "NORMAL", "HIGH"))
            requirePortable(it.status in setOf("TODO", "DOING", "REVIEW", "DONE", "BLOCKED"))
            requirePortable(validPortableDate(it.deadline) && it.created >= 0)
            requirePortable(it.completedAt == null || (it.completedAt >= it.created && it.kind == "TASK" && it.status == "DONE"))
        }
        listOf(value.favorites, value.history).forEach { pages ->
            val pageIds = hashSetOf<String>()
            pages.forEach {
                id(it.id); requirePortable(pageIds.add(it.id)); str(it.title, 240)
                url(it.url, true, required = true); requirePortable(it.visited >= 0)
            }
        }
    }

    private fun readPayload(text: String): PortableSnapshot {
        val root = parse(text).obj("projects", "entries", "favorites", "history", "preferences")
        val projects = root.array("projects", MAX_PROJECTS).map { item ->
            val o = item.obj("id", "name", "description", "category", "language", "technology", "repository", "website",
                "version", "status", "icon", "favorite", "archived", "created", "tags", "priority", "sortOrder")
            PortableProject(o.str("id"), o.str("name"), o.str("description"), o.str("category"), o.str("language"),
                o.str("technology"), o.str("repository"), o.str("website"), o.str("version"), o.str("status"),
                o.str("icon"), o.bool("favorite"), o.bool("archived"), o.long("created"),
                o.array("tags", 32).map { it as? String ?: throw PortableBackupException(Reason.FORMAT) },
                o.str("priority"), o.long("sortOrder").also { requirePortable(it in 0..999999) }.toInt())
        }
        val entries = root.array("entries", MAX_ENTRIES).map { item ->
            val o = item.obj("id", "projectId", "kind", "title", "body", "url", "priority", "status", "deadline", "created", "completedAt")
            PortableEntry(o.str("id"), o.str("projectId"), o.str("kind"), o.str("title"), o.str("body"), o.str("url"),
                o.str("priority"), o.str("status"), o.str("deadline"), o.long("created"),
                o["completedAt"]?.let { it as? Long ?: throw PortableBackupException(Reason.FORMAT) })
        }
        fun pages(name: String) = root.array(name, MAX_PAGES).map { item ->
            val o = item.obj("id", "title", "url", "visited")
            PortablePage(o.str("id"), o.str("title"), o.str("url"), o.long("visited"))
        }
        val preferences = root["preferences"].obj("browserProtection")
        val protection = preferences["browserProtection"].let {
            if (it == null) null else it as? Boolean ?: throw PortableBackupException(Reason.FORMAT)
        }
        return PortableSnapshot(projects, entries, pages("favorites"), pages("history"), PortablePreferences(protection))
            .also(::validate)
    }

    private fun readLimited(input: InputStream): ByteArray {
        val sink = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (count == 0) {
                val next = input.read()
                if (next < 0) break
                requirePortable(sink.size() < MAX_BYTES, Reason.SIZE)
                sink.write(next)
                continue
            }
            requirePortable(sink.size() + count <= MAX_BYTES, Reason.SIZE)
            sink.write(buffer, 0, count)
        }
        return sink.toByteArray()
    }

    private fun parse(text: String, envelope: Boolean = false): Any? {
        var remaining = 170_000
        JsonReader(StringReader(text)).use { reader ->
            fun next(depth: Int): Any? {
                requirePortable(depth <= if (envelope) 1 else 5)
                requirePortable(remaining-- > 0, Reason.SIZE)
                return when (reader.peek()) {
                    JsonToken.BEGIN_OBJECT -> {
                        reader.beginObject()
                        val result = linkedMapOf<String, Any?>()
                        while (reader.hasNext()) {
                            val key = reader.nextName()
                            requirePortable(key.length <= 32 && result.size < 17 && key !in result)
                            result[key] = next(depth + 1)
                        }
                        reader.endObject()
                        result
                    }
                    JsonToken.BEGIN_ARRAY -> {
                        reader.beginArray()
                        val result = arrayListOf<Any?>()
                        while (reader.hasNext()) {
                            requirePortable(result.size < MAX_ENTRIES, Reason.SIZE)
                            result.add(next(depth + 1))
                        }
                        reader.endArray()
                        result
                    }
                    JsonToken.STRING -> reader.nextString().also {
                        requirePortable(it.length <= if (envelope) MAX_BYTES else 16000, Reason.SIZE)
                    }
                    JsonToken.NUMBER -> reader.nextString().toLongOrNull() ?: throw PortableBackupException(Reason.FORMAT)
                    JsonToken.BOOLEAN -> reader.nextBoolean()
                    JsonToken.NULL -> null.also { reader.nextNull() }
                    else -> throw PortableBackupException(Reason.FORMAT)
                }
            }
            val value = next(0)
            requirePortable(reader.peek() == JsonToken.END_DOCUMENT)
            return value
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun Any?.obj(vararg names: String): Map<String, Any?> {
        val values = this as? Map<String, Any?> ?: throw PortableBackupException(Reason.FORMAT)
        requirePortable(values.keys == names.toSet())
        return values
    }

    private fun Map<String, Any?>.array(key: String, max: Int): List<Any?> =
        (get(key) as? List<*>)?.also { requirePortable(it.size <= max, Reason.SIZE) }
            ?: throw PortableBackupException(Reason.FORMAT)

    private fun Map<String, Any?>.str(key: String) = get(key) as? String ?: throw PortableBackupException(Reason.FORMAT)
    private fun Map<String, Any?>.long(key: String) = get(key) as? Long ?: throw PortableBackupException(Reason.FORMAT)
    private fun Map<String, Any?>.bool(key: String) = get(key) as? Boolean ?: throw PortableBackupException(Reason.FORMAT)

    private inline fun json(block: JsonWriter.() -> Unit): String {
        val chars = StringWriter()
        JsonWriter(chars).use(block)
        return chars.toString()
    }

    private fun JsonWriter.fields(vararg values: Pair<String, Any?>) {
        beginObject()
        values.forEach { (key, value) ->
            name(key)
            when (value) {
                is String -> value(value)
                is Boolean -> value(value)
                is Long -> value(value)
                is List<*> -> { beginArray(); value.forEach { value(it as String) }; endArray() }
                null -> nullValue()
                else -> error("Unsupported internal JSON value")
            }
        }
        endObject()
    }
}
