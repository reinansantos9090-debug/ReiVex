package com.reivex.browser.filehub.sftp

import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class SftpQueuedSourceTest {
    private val scope = UUID.fromString("2b7a0e11-52b0-49d2-8f9c-47566a749d35")
    private val otherScope = UUID.fromString("3b7a0e11-52b0-49d2-8f9c-47566a749d35")
    private val root = path("/share/sub")
    private val file = SftpEntry(path("/share/sub/dia/Arquivo é.bin"), false, 42L, Int.MIN_VALUE)

    @Test fun roundTripsCanonicalPinnedSnapshotAndKeepsCredentialsRedacted() {
        val source = requireNotNull(SftpQueuedSource.review(
            endpoint("[::1]", "0022", keyType = SftpHostKeyType.RSA), root, file, scope,
        ))
        val request = requireNotNull(SftpQueuedSecret.create(source, "fake-user", "fixture password ç"))
        var payload: JSONObject? = null
        val ciphertext = request.encryptForStorage {
            payload = JSONObject(it)
            "ciphertext-fixture"
        }
        assertEquals("ciphertext-fixture", ciphertext)
        val restored = requireNotNull(SftpQueuedSecret.decode(requireNotNull(payload)))
        assertEquals("[::1]:22", restored.source.endpoint.pinScope)
        assertEquals(SftpHostKeyType.RSA, restored.source.endpoint.keyType)
        assertEquals(PIN, restored.source.endpoint.fingerprintSha256)
        assertEquals(source.queueSignature(), restored.source.queueSignature())
        assertEquals(source.credentialScope, restored.source.credentialScope)
        assertEquals(root, restored.source.root)
        assertEquals(file, restored.source.reviewed)
        assertEquals("fake-user", restored.username)
        val expected = "fixture password ç".toByteArray(Charsets.UTF_8)
        val returned = restored.passwordBytes()
        assertArrayEquals(expected, returned)
        returned.fill(0)
        assertArrayEquals(expected, restored.passwordBytes())
        for (fragment in listOf("fake-user", "fixture password", "/share", "::1", PIN)) {
            assertFalse(source.toString().contains(fragment))
            assertFalse(request.toString().contains(fragment))
            assertFalse(restored.toString().contains(fragment))
        }
    }

    @Test fun signatureIdentifiesSnapshotAndScopeWithoutDependingOnCredentials() {
        val source = review()
        val signature = source.queueSignature()
        assertTrue(signature.matches(Regex("[0-9a-f]{64}")))
        assertEquals(signature, review(endpoint("Fixture.Example", "0022")).queueSignature())
        for (other in listOf(
            review(endpoint("other.example")),
            review(endpoint(port = "2200")),
            review(endpoint(pin = OTHER_PIN)),
            review(endpoint(keyType = SftpHostKeyType.RSA)),
            review(anchor = path("/share")),
            review(entry = file.copy(path = path("/share/sub/Dia/Arquivo é.bin"))),
            review(entry = file.copy(size = 41L)),
            review(entry = file.copy(modified = 24)),
            review(credentialScope = otherScope),
        )) {
            assertNotEquals(signature, other.queueSignature())
        }
        val first = requireNotNull(SftpQueuedSecret.create(source, "one", "password-1"))
        val second = requireNotNull(SftpQueuedSecret.create(source, "two", "password-2"))
        assertEquals(first.source.queueSignature(), second.source.queueSignature())
    }

    @Test fun snapshotsDoNotShareTheCallersOrAccessorsMutablePathLists() {
        val inputRoot = path("/share/sub")
        val inputFile = file.copy(path = path(file.path.absolute))
        val source = review(anchor = inputRoot, entry = inputFile)
        val signature = source.queueSignature()
        (inputRoot.parts as MutableList<String>)[0] = "mutated-input"
        (inputFile.path.parts as MutableList<String>)[0] = "mutated-input"
        (source.root.parts as MutableList<String>)[0] = "mutated-getter"
        (source.reviewed.path.parts as MutableList<String>)[0] = "mutated-getter"
        assertEquals(root, source.root)
        assertEquals(file, source.reviewed)
        assertEquals(signature, source.queueSignature())
    }

    @Test fun reviewRequiresTheExactAnchorAProperChildAndBoundedFileFacts() {
        for (unreviewed in listOf(
            file.copy(path = root),
            file.copy(path = path("/share/sub-other/Arquivo é.bin")),
            file.copy(path = path("/share/SUB/Arquivo é.bin")),
            file.copy(path = path("/share/sub/" + "x".repeat(201))),
            file.copy(isDirectory = true),
            file.copy(size = null),
            file.copy(size = 0L),
            file.copy(size = SFTP_QUEUE_MAX_FILE_BYTES + 1L),
            file.copy(modified = null),
        )) assertNull(SftpQueuedSource.review(endpoint(), root, unreviewed, scope))
        assertNull(SftpQueuedSource.review(endpoint(), root, file, UUID(0, 0)))
        assertEquals(1L, review(entry = file.copy(size = 1L)).reviewed.size)
        assertEquals(SFTP_QUEUE_MAX_FILE_BYTES, review(entry = file.copy(size = SFTP_QUEUE_MAX_FILE_BYTES)).reviewed.size)
        assertEquals(path("/"), review(anchor = path("/")).root)
    }

    @Test fun decodingRejectsUnknownVersionsTypesTraversalPinAliasesAndMalformedCredentials() {
        for ((key, value) in listOf(
            "type" to "explicit-ftps",
            "version" to 2,
            "version" to "1",
            "host" to "sftp://fake:password@fixture.example",
            "host" to "Fixture.Example",
            "port" to "22",
            "port" to 65_536,
            "keyType" to "ssh-rsa",
            "pinSha256" to "SHA256:$PIN",
            "pinSha256" to "A".repeat(42) + "B",
            "root" to "/share/sub/",
            "root" to "/share/../sub",
            "path" to "/share/sub-other/Arquivo é.bin",
            "path" to "/share/sub/./Arquivo é.bin",
            "path" to "/share/sub/*.bin",
            "size" to "42",
            "size" to 42.5,
            "size" to (SFTP_QUEUE_MAX_FILE_BYTES + 1L),
            "modified" to JSONObject.NULL,
            "modified" to (Int.MAX_VALUE.toLong() + 1L),
            "credentialScope" to scope.toString().uppercase(),
            "credentialScope" to "00000000-0000-0000-0000-000000000000",
            "username" to "alice\u0000",
            "username" to "é".repeat(129),
            "password" to "é".repeat(513),
            "password" to "invalid\uD800",
        )) {
            assertNull("noncanonical $key", SftpQueuedSecret.decode(payload().put(key, value)))
        }
        assertNull(SftpQueuedSecret.decode(payload().put("url", "sftp://fixture.example")))
        assertNull(SftpQueuedSecret.decode(payload().also { it.remove("pinSha256") }))
    }

    private fun review(
        endpoint: SftpEndpoint = endpoint(),
        anchor: SftpPath = root,
        entry: SftpEntry = file,
        credentialScope: UUID = scope,
    ): SftpQueuedSource = requireNotNull(SftpQueuedSource.review(endpoint, anchor, entry, credentialScope))

    private fun payload(): JSONObject {
        var fixture: JSONObject? = null
        requireNotNull(SftpQueuedSecret.create(review(), "fake-user", "fake-pass")).encryptForStorage {
            fixture = JSONObject(it)
            "ciphertext-fixture"
        }
        return requireNotNull(fixture)
    }

    private fun endpoint(
        host: String = "fixture.example",
        port: String = "22",
        pin: String = PIN,
        keyType: SftpHostKeyType = SftpHostKeyType.ECDSA,
    ): SftpEndpoint = requireNotNull(SftpEndpoint.parse(host, port, pin, keyType))

    private fun path(value: String) = requireNotNull(SftpPath.parse(value))

    private companion object {
        val PIN = "A".repeat(43)
        val OTHER_PIN = "B" + "A".repeat(42)
    }
}
