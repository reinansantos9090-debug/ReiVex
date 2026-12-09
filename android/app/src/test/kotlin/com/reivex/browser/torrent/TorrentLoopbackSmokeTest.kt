package com.reivex.browser.torrent

import com.frostwire.jlibtorrent.AddTorrentParams
import com.frostwire.jlibtorrent.SessionManager
import com.frostwire.jlibtorrent.SessionParams
import com.frostwire.jlibtorrent.SettingsPack
import com.frostwire.jlibtorrent.TorrentBuilder
import com.frostwire.jlibtorrent.TorrentFlags
import com.frostwire.jlibtorrent.TorrentInfo
import com.frostwire.jlibtorrent.swig.settings_pack
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLEncoder
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Requires normal Linux network-interface enumeration; no emulator or external peers. */
class TorrentLoopbackSmokeTest {
    private enum class Input { DESCRIPTOR, HYBRID_MAGNET, V2_MAGNET, APP_SEED, SELECTED_DESCRIPTOR, SELECTED_MAGNET, PREVIEW_TRACKER_RACE }

    @Test fun downloadsAndChecksACompleteFileFromALocalPeer() = download(Input.DESCRIPTOR)

    @Test fun downloadsAHybridTorrentFromItsV1Magnet() = download(Input.HYBRID_MAGNET)

    @Test fun downloadsAV2MagnetWithVirtualPadding() = download(Input.V2_MAGNET)

    @Test fun uploadsVerifiedStagedDataUsingTheAppSeedRunner() = download(Input.APP_SEED)

    @Test fun downloadsAndReturnsOnlySelectedFilesFromALocalMultiFileTorrent() = download(Input.SELECTED_DESCRIPTOR)

    @Test fun inspectsMagnetWithoutPayloadThenDownloadsOnlyTheReviewedMember() = download(Input.SELECTED_MAGNET)

    @Test fun magnetPreviewFindsPeersWhileTheFirstTrackerIsStillWaiting() = download(Input.PREVIEW_TRACKER_RACE)

    private fun download(input: Input) {
        assumeTrue(System.getenv("REIVEX_TORRENT_LOOPBACK") == "1")
        val raceTrackers = input == Input.PREVIEW_TRACKER_RACE
        val selectedMagnet = input == Input.SELECTED_MAGNET
        val fromMagnet = input == Input.HYBRID_MAGNET || input == Input.V2_MAGNET || selectedMagnet || raceTrackers
        val selective = input == Input.SELECTED_DESCRIPTOR || selectedMagnet
        val root = Files.createTempDirectory("reivex-torrent-loopback").toFile()
        val address = InetAddress.getByName("127.0.0.1")
        val seedPort = ServerSocket(0, 1, address).use { it.localPort }
        val seeder = SessionManager()
        val tracker = ServerSocket(0, 8, address)
        val stalled = if (raceTrackers) ServerSocket(0, 8, address) else null
        val firstTrackerAnnounces = AtomicInteger()
        val stalledWorker = stalled?.let { server ->
            thread(name = "torrent-stalled-tracker", isDaemon = true) {
                try {
                    server.accept().use { socket ->
                        socket.soTimeout = 2_000
                        val reader = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                        val request = reader.readLine().orEmpty()
                        while (!reader.readLine().isNullOrEmpty()) { /* consume request headers */ }
                        if (request.startsWith("GET /announce?")) firstTrackerAnnounces.incrementAndGet()
                        // Deliberately don't respond until the fixture is shutting down.
                        while (!server.isClosed) Thread.sleep(10)
                    }
                } catch (error: SocketException) {
                    if (!server.isClosed) throw error
                }
            }
        }
        val content = ByteArray(119_023) { (it * 11 xor (it ushr 4)).toByte() }
        val downloadAnnounces = AtomicInteger()
        val trackerThread = thread(name = "torrent-loopback-tracker", isDaemon = true) {
            val peer = byteArrayOf(127, 0, 0, 1, (seedPort shr 8).toByte(), seedPort.toByte())
            try {
                while (!tracker.isClosed) {
                    tracker.accept().use { socket ->
                        socket.soTimeout = 2_000
                        val reader = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                        val request = reader.readLine().orEmpty()
                        while (!reader.readLine().isNullOrEmpty()) { /* consume request headers */ }
                        if (!request.startsWith("GET /announce?")) return@use
                        val query = request.substringAfter('?').substringBefore(' ').split('&')
                        // Returning the seeder's own address makes it dial itself and reject
                        // the downloader as a duplicate peer from the same loopback address.
                        val peers = if ("port=$seedPort" in query) byteArrayOf() else {
                            if ("event=started" in query) downloadAnnounces.incrementAndGet()
                            peer
                        }
                        val body = "d8:intervali60e5:peers${peers.size}:".toByteArray() + peers + "e".toByteArray()
                        val headers = "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n" +
                            "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                        socket.getOutputStream().apply {
                            write(headers.toByteArray(Charsets.US_ASCII))
                            write(body)
                            flush()
                        }
                    }
                }
            } catch (error: SocketException) {
                if (!tracker.isClosed) throw error
            }
        }
        try {
            val seedDir = File(root, "seed").apply { mkdir() }
            val multiFileRoot = File(seedDir, "bundle").apply { mkdir() }
            val fixture = File(if (selective) multiFileRoot else seedDir, if (selective) "selected.bin" else "fixture.txt")
                .apply { writeBytes(content) }
            if (selective) File(multiFileRoot, "omitted.bin").apply {
                writeBytes(ByteArray(70_011) { (it xor (it ushr 5)).toByte() })
            }
            val trackerUrl = "http://127.0.0.1:${tracker.localPort}/announce"
            // Libtorrent does not serve ut_metadata for private torrents.
            val builder = TorrentBuilder().path(if (selective) multiFileRoot else fixture)
                .setPrivate(!fromMagnet).addTracker(trackerUrl)
            if (input == Input.V2_MAGNET) builder.flags(TorrentBuilder.V2_ONLY)
            if (raceTrackers) builder.flags(TorrentBuilder.V1_ONLY)
            val bytes = builder.generate().entry().bencode()
            val torrent = TorrentInfo(bytes)
            val source = if (fromMagnet) {
                val trackerParam = URLEncoder.encode(trackerUrl, Charsets.UTF_8.name())
                val topic = if (input == Input.V2_MAGNET) {
                    "btmh:1220${checkNotNull(torrent.infoHashV2()).toHex()}"
                } else {
                    if (!raceTrackers) checkNotNull(torrent.infoHashV2())
                    "btih:${checkNotNull(torrent.infoHashV1()).toHex()}"
                }
                File(root, "magnet").apply {
                    val slowParam = stalled?.let {
                        "&tr=" + URLEncoder.encode("http://127.0.0.1:${it.localPort}/announce", Charsets.UTF_8.name())
                    }.orEmpty()
                    writeText("magnet:?xt=urn:$topic$slowParam&tr=$trackerParam")
                }
            } else {
                File(root, "fixture.torrent").apply { writeBytes(bytes) }
            }
            val seedSettings = SettingsPack().listenInterfaces("127.0.0.1:$seedPort").apply {
                setEnableDht(false)
                setEnableLsd(false)
                setBoolean(settings_pack.bool_types.enable_upnp.swigValue(), false)
                setBoolean(settings_pack.bool_types.enable_natpmp.swigValue(), false)
            }
            runBlocking {
                val sent = AtomicLong()
                val activeSeed = if (input == Input.APP_SEED) launch {
                    TorrentNativeRunner.run(source, "file", seedDir, File(root, "seed-metadata"),
                        TorrentOptions(dht = false),
                        startSession = { session, _ -> session.start(SessionParams(seedSettings)) },
                        seed = { progress -> sent.set(progress.bytes); 0 },
                    ) {}
                } else {
                    seeder.start(SessionParams(seedSettings))
                    seeder.resume()
                    seeder.swig().async_add_torrent(AddTorrentParams().apply {
                        torrentInfo(torrent)
                        savePath(seedDir.absolutePath)
                        flags(flags().and_(TorrentFlags.AUTO_MANAGED.inv()).and_(TorrentFlags.PAUSED.inv()).or_(TorrentFlags.SEED_MODE))
                    }.swig())
                    null
                }
                try {
                    val seederStarted = kotlinx.coroutines.withTimeoutOrNull(8_000) {
                        while (true) {
                            val listening = runCatching {
                                Socket().use { it.connect(InetSocketAddress(address, seedPort), 150) }
                            }.isSuccess
                            if (listening && (activeSeed != null || seeder.find(torrent)?.status()?.isSeeding == true)) break
                            delay(100)
                        }
                        true
                    }
                    check(seederStarted == true) { "Loopback seeder could not bind or did not become ready." }
                    val output = File(root, "received")
                    val metadata = File(root, "metadata")
                    val manifest = if (selectedMagnet || raceTrackers) {
                        val temp = File(root, "preview").apply { mkdir() }
                        val latency = if (raceTrackers) TorrentMetadataLatency() else null
                        val preview = try {
                            withTimeout(if (raceTrackers) 8_000L else 48_000L) {
                                TorrentNativeRunner.inspectMagnet(
                                    requireNotNull(torrentMagnetInput(source.readText())), temp, TorrentOptions(dht = false),
                                    startSession = { session, params ->
                                        params.getSettings().listenInterfaces("127.0.0.1:0")
                                        session.start(params)
                                    },
                                    latency = latency,
                                )
                            }
                        } finally {
                            latency?.let { println("Loopback metadata lookup phases: ${it.timings()}") }
                        }
                        assertEquals(0L, checkNotNull(seeder.find(torrent)).status().totalPayloadUpload())
                        assertTrue(temp.walkTopDown().none { it.isFile && it.length() > 0L })
                        assertEquals(TorrentNativeRunner.descriptorManifest(bytes).files, preview.files)
                        if (raceTrackers) {
                            val exported = checkNotNull(preview.verifiedV1PreviewDescriptor)
                            val exportedMetadata = TorrentNativeRunner.descriptorTrackerMetadata(exported)
                            assertTrue(exportedMetadata.trackers.isEmpty())
                            assertEquals(preview.identities, exportedMetadata.identities)
                            assertEquals(preview.files, TorrentNativeRunner.descriptorManifest(exported).files)
                            assertTrue("the supplied alternate tracker was not used", downloadAnnounces.get() > 0)
                            assertTrue("the first tracker did not actually stall", firstTrackerAnnounces.get() > 0)
                            val timings = checkNotNull(latency).timings()
                            val sessionReady = checkNotNull(timings.sessionReadyMs)
                            val started = checkNotNull(timings.discoveryStartedMs)
                            val received = checkNotNull(timings.nativeMetadataAlertMs)
                            val verified = checkNotNull(timings.verifiedMetadataMs)
                            val cleanup = checkNotNull(timings.cleanupStartedMs)
                            val finished = checkNotNull(timings.completedMs)
                            assertTrue(sessionReady <= started && started <= received && received <= verified && verified <= cleanup && cleanup <= finished)
                            assertTrue("Metadata validation exceeded 8 s: $timings", verified < 8_000L)
                            return@runBlocking
                        }
                        assertNull("hybrid preview must not be cached without v2 piece layers",
                            preview.verifiedV1PreviewDescriptor)
                        preview
                    } else TorrentNativeRunner.descriptorManifest(bytes)
                    val selected = if (selective) manifest.files.single { it.path.endsWith("selected.bin") } else null
                    val omittedMember = if (selective) manifest.files.single { it.path.endsWith("omitted.bin") } else null
                    var learned = emptySet<TorrentIdentity>()
                    val result = withTimeout(55_000) {
                        TorrentNativeRunner.run(
                            source, if (fromMagnet) "magnet" else "file", output, metadata, TorrentOptions(dht = false),
                            startSession = { session, params ->
                                params.getSettings().listenInterfaces("127.0.0.1:0")
                                session.start(params)
                            },
                            onMetadata = { learned = it },
                            selectedFiles = selected?.let { setOf(it.index) },
                            highPriorityFiles = selected?.let { setOf(it.index) }.orEmpty(),
                            expectedMagnetRevision = manifest.descriptorRevision.takeIf { selectedMagnet },
                        ) {}
                    }
                    assertTrue("the downloader did not announce to the local tracker", downloadAnnounces.get() > 0)
                    assertEquals(TorrentNativeRunner.descriptorIdentities(bytes), learned)
                    if (selected == null) {
                        assertEquals(listOf(TorrentMember(fixture.name, content.size.toLong(), index = 0)), result.files)
                        assertArrayEquals(content, File(output, fixture.name).readBytes())
                    } else {
                        assertEquals(listOf(selected), result.files)
                        assertArrayEquals(content, File(output, selected.path).readBytes())
                        assertTrue("an unselected file must not be staged", !File(output, omittedMember!!.path).exists())
                    }
                    if (activeSeed != null) withTimeout(5_000) {
                        while (sent.get() < content.size) delay(100)
                    }
                } finally {
                    activeSeed?.cancelAndJoin()
                }
            }
        } finally {
            seeder.stop()
            tracker.close()
            stalled?.close()
            trackerThread.join(3_000)
            stalledWorker?.join(3_000)
            root.deleteRecursively()
        }
    }
}
