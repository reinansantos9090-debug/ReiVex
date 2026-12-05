package com.reivex.browser.medialibrary.archive

import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.sevenz.SevenZMethod
import org.tukaani.xz.LZMA2InputStream
import org.tukaani.xz.LZMAInputStream
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.NonWritableChannelException
import java.nio.channels.SeekableByteChannel
import java.text.Normalizer
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32

/** Bounded 7z reader for an authorized, stable snapshot in the app's private cache. */
internal object SafeSevenZReader {
    const val MAX_ENTRIES = 1_500
    const val MAX_ENTRY_BYTES = 256L * 1024 * 1024
    const val MAX_TOTAL_BYTES = 1024L * 1024 * 1024
    const val MAX_SOURCE_BYTES = MAX_TOTAL_BYTES + 8L * 1024 * 1024
    private const val MAX_PATH_COMPONENTS = 16
    private const val MAX_HEADER_BYTES = 4L * 1024 * 1024
    private const val DECODER_MEMORY_KIB = 48 * 1024
    private const val CACHE_RESERVE_BYTES = 32L * 1024 * 1024
    private const val HEADER_SIZE = 32
    private const val COPY_BUFFER_BYTES = 64 * 1024
    private val supportedMethods = setOf(
        SevenZMethod.COPY, SevenZMethod.LZMA, SevenZMethod.LZMA2, SevenZMethod.DEFLATE, SevenZMethod.BZIP2,
    )

    data class Entry(
        val index: Int,
        val path: List<String>,
        val directory: Boolean,
        val size: Long,
        val crc32: Long?,
    ) {
        val name: String get() = path.joinToString("/")
    }

    data class StagedFile(val entry: Entry, val file: File)

    class StagedArchive internal constructor(
        val files: List<StagedFile>,
        private val directory: File,
    ) : Closeable {
        override fun close() {
            // Only these generated names and the private directory are owned by this operation.
            files.forEach { it.file.delete() }
            directory.delete()
        }
    }

    fun catalogue(source: File, check: () -> Unit = {}): List<Entry> =
        open(source, check) { archive, guard -> catalogue(archive, guard) }

    /**
     * Compare the full catalogue before writing, then drain the one sequential decoder, including
     * unselected solid members. Only selected regular files leave the decoder for private staging.
     * Use the exact same private snapshot for preview and staging; neither API trusts a mutable URI.
     */
    fun stage(
        source: File,
        reviewed: List<Entry>,
        selectedIndices: Set<Int>,
        cacheRoot: File,
        check: () -> Unit = {},
    ): StagedArchive {
        val selected = selectedIndices.toSet()
        require(selected.isNotEmpty() && selected.size <= MAX_ENTRIES)
        var staged: StagedArchive? = null
        var returned = false
        try {
            return open(source, check) { archive, guard ->
                val planned = catalogue(archive, guard)
                require(planned == reviewed) { "O arquivo 7Z mudou. Confira os itens novamente." }
                require(selected.all { index -> planned.getOrNull(index)?.directory == false }) {
                    "Escolha apenas arquivos do 7Z para extrair."
                }
                val selectedBytes = selected.sumOf { planned[it].size }
                require(cacheRoot.isDirectory && cacheRoot.usableSpace >= selectedBytes + CACHE_RESERVE_BYTES) {
                    "Não há espaço temporário suficiente para extrair os arquivos escolhidos."
                }
                val workspace = File(cacheRoot, "reivex-7z-" + UUID.randomUUID())
                if (!workspace.mkdir()) throw IOException("Não foi possível preparar arquivos temporários.")
                val owned = ArrayList<StagedFile>()
                var succeeded = false
                try {
                    val buffer = ByteArray(COPY_BUFFER_BYTES)
                    for (entry in planned) {
                        guard()
                        val actual = archive.nextEntry ?: throw EOFException("O 7Z terminou antes do esperado.")
                        if (actual.hasStream() && actual.contentMethods?.all { it.method in supportedMethods } != true) {
                            throw IOException("O método de compactação 7Z não é compatível.")
                        }
                        if (!entry.directory && entry.index in selected) {
                            val path = File(workspace, "part-${entry.index}.data")
                            if (!path.createNewFile()) throw IOException("O arquivo temporário não pôde ser criado.")
                            owned += StagedFile(entry, path)
                            FileOutputStream(path).use { output ->
                                drain(archive, entry, buffer, output, guard)
                                output.fd.sync()
                            }
                        } else {
                            drain(archive, entry, buffer, null, guard)
                        }
                    }
                    guard()
                    require(owned.size == selected.size && owned.all { it.file.length() == it.entry.size }) {
                        "Os arquivos extraídos não correspondem aos tamanhos revisados."
                    }
                    if (archive.nextEntry != null) throw IOException("O 7Z contém itens em excesso.")
                    StagedArchive(owned.toList(), workspace).also {
                        staged = it
                        succeeded = true
                    }
                } finally {
                    if (!succeeded) {
                        owned.forEach { it.file.delete() }
                        workspace.delete()
                    }
                }
            }.also { returned = true }
        } finally {
            if (!returned) staged?.close() // Also covers a failed decoder/descriptor close.
        }
    }

    private fun drain(
        archive: SevenZFile,
        entry: Entry,
        buffer: ByteArray,
        destination: FileOutputStream?,
        check: () -> Unit,
    ) {
        var remaining = entry.size
        val crc = if (entry.crc32 == null) null else CRC32()
        while (remaining != 0L) {
            check()
            val count = archive.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (count <= 0) throw EOFException("Um arquivo 7Z terminou antes do tamanho declarado.")
            remaining -= count.toLong()
            crc?.update(buffer, 0, count)
            destination?.write(buffer, 0, count)
        }
        check()
        if (archive.read() != -1 || (crc != null && crc.value != entry.crc32)) {
            throw IOException("Um arquivo 7Z não corresponde ao tamanho ou CRC declarado.")
        }
    }

    private data class SeenPath(val sourcePart: String, val directory: Boolean, var explicit: Boolean)
    private class PathNode(val path: SeenPath) {
        val children = mutableMapOf<String, PathNode>()
    }

    private fun catalogue(archive: SevenZFile, check: () -> Unit): List<Entry> {
        val entries = ArrayList<Entry>()
        val roots = mutableMapOf<String, PathNode>()
        var total = 0L
        for (item in archive.entries) {
            check()
            require(entries.size < MAX_ENTRIES) { "O 7Z contém itens demais." }
            requireSafeType(item)
            val size = item.size
            require(size in 0..MAX_ENTRY_BYTES && total <= MAX_TOTAL_BYTES - size) {
                "O conteúdo do 7Z excede o limite permitido."
            }
            require(!item.isDirectory || size == 0L && !item.hasStream()) { "Uma pasta 7Z não pode conter dados." }
            val crc = item.crcValue.takeIf { item.hasCrc && it in 0L..0xffff_ffffL }
            require(size == 0L || item.hasStream()) { "Um arquivo 7Z não tem dados para o tamanho declarado." }
            val names = safePath(item.name, item.isDirectory)
            var nodes = roots
            names.forEachIndexed { i, (source, normalized) ->
                val key = normalized.uppercase(Locale.ROOT).lowercase(Locale.ROOT)
                val leaf = i == names.lastIndex
                val isDirectory = !leaf || item.isDirectory
                val existing = nodes[key]
                if (existing != null) {
                    require(existing.path.directory && isDirectory &&
                        existing.path.sourcePart == source && (!leaf || !existing.path.explicit)) {
                        "O 7Z contém nomes duplicados ou conflitantes."
                    }
                    if (leaf) existing.path.explicit = true
                    nodes = existing.children
                } else {
                    val node = PathNode(SeenPath(source, isDirectory, leaf))
                    nodes[key] = node
                    nodes = node.children
                }
            }
            total += size
            entries += Entry(entries.size, names.map { it.second }, item.isDirectory, size, crc)
        }
        require(entries.isNotEmpty()) { "O 7Z está vazio." }
        return entries
    }

    private fun safePath(name: String?, directory: Boolean): List<Pair<String, String>> {
        require(name != null && name.length <= 1_024) { "O 7Z contém um caminho inválido." }
        val parts = (if (directory) name.removeSuffix("/") else name).split('/')
        require(parts.size in 1..MAX_PATH_COMPONENTS && parts.all { it.isNotBlank() })
        val normalized = parts.map { part ->
            val nfc = Normalizer.normalize(part, Normalizer.Form.NFC)
            require(nfc.isNotBlank() && nfc == nfc.trim() && !nfc.endsWith('.') &&
                nfc.toByteArray(Charsets.UTF_8).size <= 200 && safeCharacters(nfc)) {
                "O 7Z contém um caminho inválido."
            }
            part to nfc
        }
        require(normalized.sumOf { it.second.toByteArray(Charsets.UTF_8).size + 1 } <= 1_024) {
            "O 7Z contém um caminho longo demais."
        }
        return normalized
    }

    private fun safeCharacters(name: String): Boolean {
        var at = 0
        while (at < name.length) {
            val code = name.codePointAt(at)
            if (code in 0xd800..0xdfff || Character.isISOControl(code) ||
                Character.getType(code) == Character.FORMAT.toInt() || code in forbiddenCharacters
            ) return false
            at += Character.charCount(code)
        }
        return true
    }

    private val forbiddenCharacters = "\\:<>\"|?*".map(Char::code).toSet()

    private fun requireSafeType(entry: SevenZArchiveEntry) {
        require(!entry.isAntiItem) { "Itens especiais de backup 7Z não são aceitos." }
        if (!entry.hasWindowsAttributes) return
        val attributes = entry.windowsAttributes
        val unixType = (attributes ushr 16) and 0xf000
        val expectedType = if (entry.isDirectory) 0x4000 else 0x8000
        // Do not materialize Windows device/reparse points or Unix symlinks/special nodes.
        require((attributes and 0x0440) == 0 && (unixType == 0 || unixType == expectedType)) {
            "Links e arquivos especiais em 7Z não são aceitos."
        }
    }

    private fun <T> open(source: File, check: () -> Unit, block: (SevenZFile, () -> Unit) -> T): T {
        val started = System.nanoTime()
        val guard = {
            check()
            if (System.nanoTime() - started >= TimeUnit.MINUTES.toNanos(2)) {
                throw IOException("A leitura do 7Z excedeu o tempo permitido.")
            }
        }
        guard()
        require(source.isFile) { "O arquivo 7Z local não está disponível." }
        return FileInputStream(source).use { input ->
            val channel = GuardedChannel(input.channel, guard)
            preflight(channel, guard)
            channel.position(0)
            SevenZFile.builder()
                .setSeekableByteChannel(channel)
                .setMaxMemoryLimitKiB(DECODER_MEMORY_KIB)
                .setTryToRecoverBrokenArchives(false)
                .setUseDefaultNameForUnnamedEntries(false)
                .get()
                .use { archive -> block(archive, guard) }
        }
    }

    private const val UNSUPPORTED_HEADER = "O 7Z usa um cabeçalho ou método não compatível."

    /**
     * Commons' memory estimate does not bound its raw/decoded header allocations or the
     * total dictionary memory of a coder chain. Check both before asking Commons to open
     * the same snapshot. The documented single-coder layout covers normal single and solid
     * LZMA/LZMA2 archives; complex filters, encryption, and multipart aren't supported here.
     */
    private fun preflight(channel: SeekableByteChannel, check: () -> Unit) {
        val sourceSize = channel.size()
        require(sourceSize in HEADER_SIZE + 1L..MAX_SOURCE_BYTES) { "O arquivo 7Z excede o limite ou está incompleto." }
        val envelope = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        readFully(channel, envelope)
        require(SevenZFile.matches(envelope.array(), HEADER_SIZE) && envelope.get(6).toInt() == 0) {
            "O arquivo não usa um cabeçalho 7Z compatível."
        }
        val envelopeCrc = envelope.getInt(8).toLong() and 0xffff_ffffL
        require(CRC32().apply { update(envelope.array(), 12, 20) }.value == envelopeCrc) {
            "O cabeçalho do 7Z está danificado."
        }
        val offset = envelope.getLong(12)
        val length = envelope.getLong(20)
        val maximum = sourceSize - HEADER_SIZE
        require(offset in 0..maximum && length in 1..MAX_HEADER_BYTES && length == maximum - offset) {
            "O cabeçalho do 7Z está fora dos limites ou o arquivo não está completo."
        }
        channel.position(HEADER_SIZE + offset)
        val raw = ByteArray(length.toInt())
        readFully(channel, ByteBuffer.wrap(raw))
        val rawCrc = envelope.getInt(28).toLong() and 0xffff_ffffL
        require(CRC32().apply { update(raw) }.value == rawCrc) {
            "O cabeçalho do 7Z está danificado."
        }
        val data = HeaderCursor(raw)
        var payloadEnd = offset
        val mainHeader = when (data.peek()) {
            0x01 -> data
            0x17 -> {
                data.byte()
                val encoded = data.streams(offset, MAX_HEADER_BYTES, foldersMax = 1, encodedHeader = true)
                require(!data.hasRemaining() && encoded.folders.size == 1 && encoded.packedSizes.size == 1) {
                    UNSUPPORTED_HEADER
                }
                val folder = encoded.folders.single()
                payloadEnd = encoded.packedOffset
                val expectedSize = folder.unpacked.toInt()
                require(expectedSize > 0) { UNSUPPORTED_HEADER }
                val packed = ByteArray(encoded.packedSizes.single().toInt())
                channel.position(HEADER_SIZE + encoded.packedOffset)
                readFully(channel, ByteBuffer.wrap(packed))
                val decoded = ByteArray(expectedSize)
                folder.coder.headerDecoder(packed, expectedSize.toLong()).use { stream ->
                    var decodedBytes = 0
                    while (decodedBytes < decoded.size) {
                        check()
                        val count = stream.read(decoded, decodedBytes, minOf(COPY_BUFFER_BYTES, decoded.size - decodedBytes))
                        if (count <= 0) throw EOFException("O cabeçalho do 7Z está incompleto.")
                        decodedBytes += count
                    }
                    check()
                    if (stream.read() != -1) throw IOException("O tamanho do cabeçalho compactado diverge.")
                }
                require(folder.crc == null || CRC32().apply { update(decoded) }.value == folder.crc) {
                    "O cabeçalho do 7Z está danificado."
                }
                HeaderCursor(decoded)
            }
            else -> throw IOException(UNSUPPORTED_HEADER)
        }
        mainHeader.expect(0x01)
        if (mainHeader.peek() == 0x02) { // Optional ArchiveProperties: skip precisely bounded properties.
            mainHeader.byte()
            var propertyCount = 0
            while (mainHeader.byte() != 0) {
                require(++propertyCount <= 32) { UNSUPPORTED_HEADER }
                mainHeader.skip(mainHeader.number())
            }
        }
        if (mainHeader.peek() == 0x04) {
            mainHeader.byte()
            mainHeader.streams(payloadEnd, MAX_TOTAL_BYTES, foldersMax = MAX_ENTRIES, encodedHeader = false)
        }
        // File names, directory flags, CRC and associations come from Commons' bounded parser.
        require(mainHeader.peek() in setOf(0x05, 0x00)) { UNSUPPORTED_HEADER }
    }

    private fun readFully(channel: SeekableByteChannel, destination: ByteBuffer) {
        while (destination.hasRemaining()) {
            val count = channel.read(destination)
            if (count <= 0) throw EOFException("O 7Z terminou antes do cabeçalho completo.")
        }
    }

    private data class Coder(val method: SevenZMethod, val properties: ByteArray) {
        fun headerDecoder(packed: ByteArray, expected: Long): java.io.InputStream {
            val input = ByteArrayInputStream(packed)
            return when (method) {
                SevenZMethod.COPY -> input
                SevenZMethod.LZMA -> {
                    val props = properties[0]
                    val dictionary = ByteBuffer.wrap(properties).order(ByteOrder.LITTLE_ENDIAN).getInt(1)
                    require(dictionary >= 0 && LZMAInputStream.getMemoryUsage(dictionary, props) <= DECODER_MEMORY_KIB) {
                        UNSUPPORTED_HEADER
                    }
                    LZMAInputStream(input, expected, props, dictionary).apply { enableRelaxedEndCondition() }
                }
                SevenZMethod.LZMA2 -> {
                    val bits = properties[0].toInt() and 255
                    require(bits in 0..32) { UNSUPPORTED_HEADER }
                    val dictionary = (2 or (bits and 1)) shl (bits / 2 + 11)
                    require(LZMA2InputStream.getMemoryUsage(dictionary) <= DECODER_MEMORY_KIB) { UNSUPPORTED_HEADER }
                    LZMA2InputStream(input, dictionary)
                }
                else -> throw IOException(UNSUPPORTED_HEADER)
            }
        }
    }

    private data class Folder(val coder: Coder, val unpacked: Long, val crc: Long?)
    private data class Streams(val packedOffset: Long, val packedSizes: List<Long>, val folders: List<Folder>)

    /** Preflight only the documented stream envelope; Commons still parses and validates the full metadata. */
    private class HeaderCursor(bytes: ByteArray) {
        private val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

        fun hasRemaining(): Boolean = buffer.hasRemaining()
        fun peek(): Int {
            if (!buffer.hasRemaining()) throw EOFException("O cabeçalho do 7Z está incompleto.")
            return buffer.get(buffer.position()).toInt() and 255
        }

        fun byte(): Int = peek().also { buffer.get() }

        fun number(): Long {
            val first = byte()
            var mask = 128
            var result = 0L
            for (i in 0 until 8) {
                if (first and mask == 0) return result or ((first and (mask - 1)).toLong() shl (i * 8))
                val low = byte().toLong()
                require(i < 7 || low < 128) { UNSUPPORTED_HEADER }
                result = result or (low shl (i * 8))
                mask = mask ushr 1
            }
            return result
        }

        fun expect(id: Int) { require(byte() == id) { UNSUPPORTED_HEADER } }

        fun skip(size: Long) {
            require(size in 0L..buffer.remaining().toLong()) { UNSUPPORTED_HEADER }
            buffer.position(buffer.position() + size.toInt())
        }

        fun streams(
            dataLimit: Long,
            unpackLimit: Long,
            foldersMax: Int,
            encodedHeader: Boolean,
        ): Streams {
            var packedOffset = 0L
            val packed = if (peek() == 0x06) {
                byte()
                packedOffset = number()
                require(packedOffset in 0..dataLimit) { UNSUPPORTED_HEADER }
                val count = count(foldersMax)
                var remaining = dataLimit - packedOffset
                expect(0x09)
                val sizes = List(count) {
                    val size = number()
                    require(size in 1..remaining && (!encodedHeader || size <= MAX_HEADER_BYTES)) { UNSUPPORTED_HEADER }
                    remaining -= size
                    size
                }
                optionalDigests(count)
                expect(0)
                sizes
            } else emptyList()
            val folders = if (peek() == 0x07) {
                byte()
                expect(0x0b)
                val count = count(foldersMax)
                require(count == packed.size) { UNSUPPORTED_HEADER }
                expect(0) // External coding descriptors are not supported.
                val coders = List(count) { coder(encodedHeader) }
                expect(0x0c)
                var total = 0L
                val sizes = List(count) {
                    val size = number()
                    require(size in 1..unpackLimit - total) { UNSUPPORTED_HEADER }
                    total += size
                    size
                }
                val crc = optionalDigests(count)
                expect(0)
                coders.indices.map { Folder(coders[it], sizes[it], crc[it]) }
            } else emptyList()
            require(packed.size == folders.size) { UNSUPPORTED_HEADER }
            if (peek() == 0x08) {
                byte()
                val members = if (peek() == 0x0d) {
                    byte()
                    var available = MAX_ENTRIES
                    List(folders.size) { count(available).also { available -= it } }
                } else List(folders.size) { 1 }
                if (peek() == 0x09) {
                    byte()
                    members.forEachIndexed { i, count ->
                        var remaining = folders[i].unpacked
                        repeat((count - 1).coerceAtLeast(0)) {
                            val size = number()
                            require(size in 0..remaining) { UNSUPPORTED_HEADER }
                            remaining -= size
                        }
                    }
                } else require(members.none { it > 1 }) { UNSUPPORTED_HEADER }
                optionalDigests(members.indices.sumOf { i -> if (folders[i].crc != null && members[i] == 1) 0 else members[i] })
                expect(0)
            }
            expect(0)
            return Streams(packedOffset, packed, folders)
        }

        private fun count(limit: Int): Int = number().also { require(it in 0L..limit.toLong()) { UNSUPPORTED_HEADER } }.toInt()

        private fun coder(header: Boolean): Coder {
            require(number() == 1L) { UNSUPPORTED_HEADER }
            val flags = byte()
            val idLength = flags and 15
            require(flags and 0xd0 == 0 && idLength in 1..3) { UNSUPPORTED_HEADER }
            val method = when (List(idLength) { byte() }) {
                listOf(0x00) -> SevenZMethod.COPY
                listOf(0x21) -> SevenZMethod.LZMA2
                listOf(0x03, 0x01, 0x01) -> SevenZMethod.LZMA
                listOf(0x04, 0x01, 0x08) -> SevenZMethod.DEFLATE
                listOf(0x04, 0x02, 0x02) -> SevenZMethod.BZIP2
                else -> throw IOException(UNSUPPORTED_HEADER)
            }
            require(!header || method in setOf(SevenZMethod.COPY, SevenZMethod.LZMA, SevenZMethod.LZMA2)) { UNSUPPORTED_HEADER }
            val requiredProperties = when (method) {
                SevenZMethod.LZMA -> 5
                SevenZMethod.LZMA2 -> 1
                else -> 0
            }
            val properties = if (flags and 0x20 != 0) number() else 0L
            require(properties == requiredProperties.toLong()) { UNSUPPORTED_HEADER }
            return Coder(method, ByteArray(requiredProperties) { byte().toByte() })
        }

        private fun optionalDigests(count: Int): List<Long?> {
            if (peek() != 0x0a) return List(count) { null }
            byte()
            val all = byte()
            require(all in 0..1) { UNSUPPORTED_HEADER }
            val bits = if (all == 0) ByteArray((count + 7) / 8) { byte().toByte() } else byteArrayOf()
            return List(count) { i ->
                if (all == 1 || bits[i / 8].toInt() and (128 shr (i % 8)) != 0) {
                    require(buffer.remaining() >= 4) { UNSUPPORTED_HEADER }
                    buffer.int.toLong() and 0xffff_ffffL
                } else null
            }
        }
    }

    private class GuardedChannel(
        private val source: SeekableByteChannel,
        private val check: () -> Unit,
    ) : SeekableByteChannel {
        override fun read(destination: ByteBuffer): Int {
            check()
            val original = destination.limit()
            val count = minOf(destination.remaining(), COPY_BUFFER_BYTES)
            destination.limit(destination.position() + count)
            return try {
                source.read(destination)
            } finally {
                destination.limit(original)
            }
        }

        override fun position(): Long = source.position()

        override fun position(newPosition: Long): SeekableByteChannel {
            check()
            require(newPosition in 0..source.size()) { "O 7Z tentou ler fora do arquivo local." }
            source.position(newPosition)
            return this
        }

        override fun size(): Long = source.size()
        override fun close() = source.close()
        override fun isOpen(): Boolean = source.isOpen
        override fun truncate(size: Long): SeekableByteChannel = throw NonWritableChannelException()
        override fun write(p0: ByteBuffer): Int = throw NonWritableChannelException()
    }
}
