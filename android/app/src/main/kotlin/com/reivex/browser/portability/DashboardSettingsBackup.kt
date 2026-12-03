package com.reivex.browser.portability

import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import com.reivex.browser.dashboard.DashboardCard
import com.reivex.browser.dashboard.DashboardLayout
import com.reivex.browser.portability.PortableBackupException.Reason
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.StringReader
import java.io.StringWriter
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** Only the explicitly named layout preference leaves the device. */
internal object DashboardSettingsBackup {
    private const val FORMAT = "reivex-dashboard-layout"
    private const val VERSION = "1"
    internal const val MAX_BYTES = 4096

    // Keep v1 stable if future dashboard cards are added; a later format can opt them in.
    private val cardsV1 = setOf(
        DashboardCard.DOWNLOADS, DashboardCard.PROJECTS, DashboardCard.ACTIVITY,
        DashboardCard.UPDATES, DashboardCard.GITHUB_COUNTS,
    )
    private val cardIds = cardsV1.associateBy(DashboardCard::id)

    fun encode(layout: DashboardLayout): ByteArray {
        val order = layout.order.filter(cardsV1::contains)
        val hidden = order.filter(layout.hidden::contains)
        validate(order, hidden)
        val payload = writeJson {
            beginObject().name("order").beginArray()
            order.forEach { value(it.id) }
            endArray().name("hidden").beginArray()
            hidden.forEach { value(it.id) }
            endArray().endObject()
        }
        return writeJson {
            beginObject().name("format").value(FORMAT).name("version").value(VERSION.toLong())
                .name("sha256").value(sha256(payload.toByteArray(Charsets.UTF_8)))
                .name("layout").value(payload).endObject()
        }.toByteArray(Charsets.UTF_8).also { requirePortable(it.size <= MAX_BYTES, Reason.SIZE) }
    }

    fun decode(input: InputStream): DashboardLayout {
        val bytes = readLimited(input)
        return try {
            val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
            val envelope = JsonReader(StringReader(text)).use { reader ->
                reader.beginObject()
                val fields = linkedMapOf<String, String>()
                while (reader.hasNext()) {
                    val key = reader.nextName()
                    requirePortable(key in setOf("format", "version", "sha256", "layout") && key !in fields)
                    requirePortable(reader.peek() == (if (key == "version") JsonToken.NUMBER else JsonToken.STRING))
                    fields[key] = reader.nextString()
                }
                reader.endObject()
                requirePortable(reader.peek() == JsonToken.END_DOCUMENT && fields.size == 4)
                fields
            }
            requirePortable(envelope["format"] == FORMAT)
            requirePortable(envelope["version"] == VERSION, Reason.VERSION)
            val payload = checkNotNull(envelope["layout"])
            requirePortable(envelope["sha256"] == sha256(payload.toByteArray(Charsets.UTF_8)), Reason.CHECKSUM)
            JsonReader(StringReader(payload)).use { reader ->
                reader.beginObject()
                val layout = mutableMapOf<String, List<DashboardCard>>()
                while (reader.hasNext()) {
                    val key = reader.nextName()
                    requirePortable(key in setOf("order", "hidden") && key !in layout)
                    reader.beginArray()
                    val cards = mutableListOf<DashboardCard>()
                    while (reader.hasNext()) {
                        requirePortable(cards.size < cardsV1.size, Reason.SIZE)
                        requirePortable(reader.peek() == JsonToken.STRING)
                        cards += cardIds[reader.nextString()] ?: throw PortableBackupException(Reason.FORMAT)
                    }
                    reader.endArray()
                    layout[key] = cards
                }
                reader.endObject()
                requirePortable(reader.peek() == JsonToken.END_DOCUMENT && layout.size == 2)
                val order = layout.getValue("order")
                val hidden = layout.getValue("hidden")
                validate(order, hidden)
                DashboardLayout(order, hidden.toSet())
            }
        } catch (e: PortableBackupException) {
            throw e
        } catch (_: IOException) {
            throw PortableBackupException(Reason.FORMAT)
        } catch (_: IllegalStateException) {
            throw PortableBackupException(Reason.FORMAT)
        }
    }

    /**
     * V1 can move and replace visibility only for its own cards. If a future app adds
     * cards, keep those local settings and their relative positions.
     */
    fun applyTo(current: DashboardLayout, incoming: DashboardLayout): DashboardLayout {
        validate(incoming.order, incoming.hidden.toList())
        val replacement = incoming.order.iterator()
        return DashboardLayout(
            order = current.order.map { if (it in cardsV1) replacement.next() else it },
            hidden = current.hidden.filterNot(cardsV1::contains).toSet() + incoming.hidden,
        )
    }

    private fun validate(order: List<DashboardCard>, hidden: List<DashboardCard>) {
        requirePortable(order.size == cardsV1.size && order.toSet() == cardsV1)
        requirePortable(hidden.size == hidden.toSet().size && hidden.all(cardsV1::contains))
    }

    private fun readLimited(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) return out.toByteArray()
            if (n == 0) {
                val b = input.read()
                if (b < 0) return out.toByteArray()
                requirePortable(out.size() < MAX_BYTES, Reason.SIZE)
                out.write(b)
            } else {
                requirePortable(out.size() + n <= MAX_BYTES, Reason.SIZE)
                out.write(buffer, 0, n)
            }
        }
    }

    private inline fun writeJson(write: JsonWriter.() -> Unit): String {
        val out = StringWriter()
        JsonWriter(out).use(write)
        return out.toString()
    }
}
