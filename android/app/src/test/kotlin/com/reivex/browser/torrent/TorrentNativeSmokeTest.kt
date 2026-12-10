package com.reivex.browser.torrent

import com.frostwire.jlibtorrent.SessionManager
import com.frostwire.jlibtorrent.TorrentBuilder
import com.frostwire.jlibtorrent.TorrentInfo
import com.frostwire.jlibtorrent.swig.settings_pack
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in Linux/JNI test using the matching native .so; not an Android emulator. */
class TorrentNativeSmokeTest {
    @Test fun checksExactSelectedPayloadBeforeGrantingNativeTransfer() {
        assumeTrue(System.getenv("REIVEX_TORRENT_SMOKE") == "1")
        val root = Files.createTempDirectory("reivex-torrent-mobile-selection").toFile()
        try {
            val original = File(root, "bundle").apply { mkdir() }
            File(original, "selected.bin").writeBytes(ByteArray(9_001))
            File(original, "ignored.bin").writeBytes(ByteArray(50_001))
            val bytes = TorrentBuilder().path(original)
                .flags(TorrentBuilder.V1_ONLY).generate().entry().bencode()
            val file = File(root, "source").apply { writeBytes(bytes) }
            val staged = File(root, "staged")
            val selected = TorrentNativeRunner.descriptorManifest(bytes).files.single { it.path.endsWith("selected.bin") }
            var published = false
            val seen = runBlocking {
                runCatching {
                    TorrentNativeRunner.run(file, "file", staged, File(root, "metadata"), TorrentOptions(dht = false),
                        selectedFiles = setOf(selected.index), onMembers = { _, _ -> published = true },
                        startSession = { manager, params ->
                            params.getSettings().listenInterfaces("")
                            manager.start(params)
                        },
                        checkSelectedPayload = { payload, immediate ->
                            assertTrue(immediate)
                            throw TorrentMobilePayloadDeferred(TorrentMobilePayloadHold(payload))
                        },
                    ) { error("No payload progress expected before the gate") }
                }.exceptionOrNull()
            }
            assertTrue(seen is TorrentMobilePayloadDeferred)
            assertEquals(9_001L, (seen as TorrentMobilePayloadDeferred).hold.verifiedSelectedBytes)
            assertFalse(published)
            assertTrue(staged.walkTopDown().none { it.isFile })
        } finally { root.deleteRecursively() }
    }

    @Test fun appliesNativeNetworkSettingsAndReusesOneSessionForTwoLeases() {
        assumeTrue(System.getenv("REIVEX_TORRENT_SMOKE") == "1")
        val options = TorrentOptions(dht = false, globalConnections = 210, lsd = true, anonymous = true,
            incoming = false, utp = false, upnp = true, natPmp = true, encryption = TorrentEncryption.REQUIRE,
            encryptIncoming = false, randomPort = false, portStart = 37000, portEnd = 37010)
        val settings = options.networkSettings()
        assertEquals(210, settings.getInteger(settings_pack.int_types.connections_limit.swigValue()))
        assertEquals(10, settings.getInteger(settings_pack.int_types.max_retry_port_bind.swigValue()))
        assertEquals(settings_pack.enc_policy.pe_forced.swigValue(), settings.getInteger(settings_pack.int_types.out_enc_policy.swigValue()))
        assertEquals(settings_pack.enc_policy.pe_disabled.swigValue(), settings.getInteger(settings_pack.int_types.in_enc_policy.swigValue()))
        assertTrue(settings.getBoolean(settings_pack.bool_types.anonymous_mode.swigValue()))
        assertTrue(!settings.getBoolean(settings_pack.bool_types.enable_lsd.swigValue()))
        assertTrue(!settings.getBoolean(settings_pack.bool_types.enable_incoming_tcp.swigValue()))
        assertTrue(!settings.getBoolean(settings_pack.bool_types.enable_upnp.swigValue()))
        assertTrue(!settings.getBoolean(settings_pack.bool_types.listen_system_port_fallback.swigValue()))
        runBlocking {
            val pool = TorrentSessionPool()
            val first = pool.acquire(options.copy(randomPort = true), SessionManager::start)
            try {
                val second = pool.acquire(options.copy(randomPort = true)) { _, _ -> error("Started a second session") }
                assertTrue(first === second)
                pool.release(second)
                assertTrue(first.isRunning)
                assertEquals(210, first.maxConnections())
            } finally { pool.release(first) }
            assertTrue(!first.isRunning)
        }
    }

    @Test fun descriptorIdentityCoversBothHashesAndIgnoresTrackers() {
        assumeTrue(System.getenv("REIVEX_TORRENT_SMOKE") == "1")
        val root = Files.createTempDirectory("reivex-torrent-identities").toFile()
        try {
            val payload = File(root, "fixture.txt").apply { writeBytes(ByteArray(30_001) { 42 }) }
            fun descriptor(tracker: String) = TorrentBuilder().path(payload).addTracker(tracker).generate().entry().bencode()
            val first = descriptor("https://first.invalid/announce")
            val second = descriptor("https://second.invalid/announce")
            assertTrue(!first.contentEquals(second))
            val identities = TorrentNativeRunner.descriptorIdentities(first)
            assertEquals(identities, TorrentNativeRunner.descriptorIdentities(second))
            assertEquals(setOf("btih", "btmh"), identities.map { it.algorithm }.toSet())
            val topics = identities.joinToString("&") {
                "xt=urn:${it.algorithm}:${if (it.algorithm == "btmh") "1220" else ""}${it.hex}"
            }
            assertEquals(identities, checkNotNull(torrentMagnetInput("magnet:?$topics")).identities)

            payload.writeBytes(ByteArray(30_001) { 43 })
            val different = TorrentNativeRunner.descriptorIdentities(descriptor("https://first.invalid/announce"))
            assertTrue(identities.intersect(different).isEmpty())
            assertTrue(runCatching { TorrentNativeRunner.descriptorIdentities("invalid".toByteArray()) }.isFailure)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun readsPrivacyAndEmbeddedTrackersOnlyFromLocalDescriptorMetadata() {
        assumeTrue(System.getenv("REIVEX_TORRENT_SMOKE") == "1")
        val root = Files.createTempDirectory("reivex-tracker-metadata").toFile()
        try {
            val payload = File(root, "fixture.txt").apply { writeBytes(ByteArray(128) { it.toByte() }) }
            val publicBytes = TorrentBuilder().path(payload)
                .addTracker("https://tracker.example/announce?key=source-secret")
                .generate().entry().bencode()
            val privateBytes = TorrentBuilder().path(payload).setPrivate(true)
                .addTracker("udp://private.example:6969/announce")
                .generate().entry().bencode()

            val public = TorrentNativeRunner.descriptorTrackerMetadata(publicBytes)
            val private = TorrentNativeRunner.descriptorTrackerMetadata(privateBytes)
            assertFalse(public.isPrivate)
            assertTrue(private.isPrivate)
            assertEquals(listOf("https://tracker.example/announce?key=source-secret"), public.trackers)
            assertEquals(listOf("udp://private.example:6969/announce"), private.trackers)
            assertEquals(public.identities, TorrentNativeRunner.descriptorIdentities(publicBytes))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun metadataPreviewRacesOnlyExplicitTrackersWithoutChangingDhtOrAnonymousMode() {
        assumeTrue(System.getenv("REIVEX_TORRENT_SMOKE") == "1")
        val topic = "magnet:?xt=urn:btih:" + "a".repeat(40)
        val first = "&tr=https%3A%2F%2Ffirst.invalid%2Fannounce"
        val second = "&tr=udp%3A%2F%2Fsecond.invalid%3A6969%2Fannounce"
        for (anonymous in listOf(false, true)) for (suffix in listOf("", first, first + second)) {
            val input = checkNotNull(torrentMagnetInput(topic + suffix))
            val options = TorrentOptions(dht = false, anonymous = anonymous)
            val settings = options.networkSettings()
            configureMagnetPreviewTrackerRace(settings, input, options)
            val expected = !anonymous && input.trackers.size > 1
            assertEquals(expected, settings.getBoolean(settings_pack.bool_types.announce_to_all_trackers.swigValue()))
            assertEquals(expected, settings.getBoolean(settings_pack.bool_types.announce_to_all_tiers.swigValue()))
            assertFalse(settings.isEnableDht)
            assertEquals(anonymous, settings.anonymousMode())
        }
    }

    @Test fun v1PreviewDescriptorHasExactlyOneOuterKeyAndPreservesVerifiedIdentity() {
        assumeTrue(System.getenv("REIVEX_TORRENT_SMOKE") == "1")
        val root = Files.createTempDirectory("reivex-v1-preview-descriptor").toFile()
        try {
            val file = File(root, "source.bin").apply { writeBytes(ByteArray(809) { it.toByte() }) }
            for (variant in listOf("public-v1", "private-v1", "hybrid")) {
                val builder = TorrentBuilder().path(file)
                    .addTracker("https://tracker.invalid/announce?credential=fixture")
                    .setPrivate(variant == "private-v1")
                if (variant != "hybrid") builder.flags(TorrentBuilder.V1_ONLY)
                val source = builder.generate().entry().bencode()
                val manifest = TorrentNativeRunner.descriptorManifest(source)
                val info = TorrentInfo(source)
                try {
                    val preview = TorrentNativeRunner.verifiedV1PreviewDescriptor(info, manifest.identities, manifest.files)
                    if (variant != "public-v1") assertNull(variant, preview)
                    else {
                        val bytes = checkNotNull(preview)
                        val sanitized = TorrentNativeRunner.descriptorManifest(bytes)
                        assertEquals(manifest.identities, sanitized.identities)
                        assertEquals(manifest.files, sanitized.files)
                        assertTrue(TorrentNativeRunner.descriptorTrackerMetadata(bytes).trackers.isEmpty())
                        val rootEntry = com.frostwire.jlibtorrent.Entry.bdecode(bytes)
                        try {
                            assertEquals(listOf("info"), rootEntry.dictionaryKeys().map { it.toString(Charsets.UTF_8) })
                        } finally { rootEntry.swig().delete() }
                    }
                } finally { info.swigParams().delete() }
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun manualV1VerificationUsesNativeDescriptorHashesWithoutSessions() {
        assumeTrue(System.getenv("REIVEX_TORRENT_SMOKE") == "1")
        val root = Files.createTempDirectory("reivex-local-torrent-check").toFile()
        try {
            val count = TorrentCreateMetainfo.PIECE_LENGTH_BYTES + 9
            val content = ByteArray(count) { (it * 29 + 13).toByte() }
            val staged = File(root, "movie.bin").apply { writeBytes(content) }
            val output = java.io.ByteArrayOutputStream()
            val built = TorrentCreateMetainfo.create(content.inputStream(), count.toLong(), staged.name, output)
            val identity = checkNotNull(TorrentIdentity.parse("btih:${built.infoHashHex}"))
            runBlocking {
                suspend fun scan() = TorrentNativeRunner.verifyLocalV1(output.toByteArray(), setOf(identity), setOf(0),
                    root) { _, _ -> }
                assertEquals(TorrentLocalReport(2, 0, 0), scan())
                assertArrayEquals(content, staged.readBytes())
                val changed = content.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 0xff).toByte() }
                staged.writeBytes(changed)
                assertEquals(TorrentLocalReport(1, 1, 0), scan())
                assertArrayEquals(changed, staged.readBytes())
                val wrongIdentity = checkNotNull(TorrentIdentity.parse("btih:" + "1".repeat(40)))
                assertTrue(runCatching {
                    TorrentNativeRunner.verifyLocalV1(output.toByteArray(), setOf(wrongIdentity), null, root) { _, _ -> }
                }.exceptionOrNull() is TorrentLocalCheckUnavailable)
                assertTrue(runCatching {
                    TorrentNativeRunner.verifyLocalV1(output.toByteArray(), setOf(identity), emptySet(), root) { _, _ -> }
                }.exceptionOrNull() is TorrentLocalCheckUnavailable)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun verifiesPreviouslyStagedPiecesAndRejectsCorruption() {
        assumeTrue(System.getenv("REIVEX_TORRENT_SMOKE") == "1")
        val root = Files.createTempDirectory("reivex-native-torrent").toFile()
        try {
            val data = ByteArray(119_023) { (it * 11 xor (it ushr 4)).toByte() }
            val src = File(root, "source").apply { mkdir() }
            val fixture = File(src, "fixture.txt").apply { writeBytes(data) }
            val descriptor = File(root, "fixture.torrent").apply {
                writeBytes(TorrentBuilder().path(fixture).setPrivate(true).generate().entry().bencode())
            }
            val staged = File(root, "staging").apply { mkdir() }
            val stagedFile = File(staged, fixture.name).apply { writeBytes(data) }
            val metadata = File(root, "metadata")
            val options = TorrentOptions(dht = false, sequentialDownload = true)
            runBlocking {
                val result = withTimeout(12_000) {
                    TorrentNativeRunner.run(descriptor, "file", staged, metadata, options) {}
                }
                assertEquals(listOf(TorrentMember(fixture.name, data.size.toLong(), index = 0)), result.files)
                assertArrayEquals(data, stagedFile.readBytes())
                val corrupted = data.clone().apply { this[0] = (this[0].toInt() xor 0xff).toByte() }
                stagedFile.writeBytes(corrupted)
                assertNull(withTimeoutOrNull(3_000) {
                    TorrentNativeRunner.run(descriptor, "file", staged, metadata, options) {}
                })
            }
        } finally {
            root.deleteRecursively()
        }
    }
}
