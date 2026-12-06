package com.reivex.browser.filehub.ftps

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class FtpsQueuedSourceTest {
    private val scope = UUID.fromString("2b7a0e11-52b0-49d2-8f9c-47566a749d35")
    private val entry = FtpsFile("Arquivo é.bin", 42L, "20261201151050.1")

    @Test fun digestUsesNormalizedEndpointAndTheExactReviewedPathWithinOneScope() {
        val baseline = reviewed("FTP.Example.TEST.", "021", "/share", listOf("a"), entry)
        val samePath = reviewed("ftp.example.test", "21", "/share/a", emptyList(), entry)
        val changedListedFacts = reviewed("ftp.example.test", "21", "/share/a", emptyList(), entry.copy(size = 9))
        assertEquals(baseline.queueSignature(), samePath.queueSignature())
        assertEquals(baseline.queueSignature(), changedListedFacts.queueSignature())
        assertTrue(baseline.queueSignature().matches(Regex("[0-9a-f]{64}")))
        assertNotEquals(baseline.queueSignature(), reviewed("ftp.example.test", "22", "/share/a", emptyList(), entry).queueSignature())
        assertNotEquals(baseline.queueSignature(), reviewed("ftp.example.test", "21", "/share", listOf("A"), entry).queueSignature())
        val otherContext = FtpsQueuedSource.review(baseline.endpoint, baseline.children, entry, UUID.randomUUID())!!
        assertNotEquals(baseline.queueSignature(), otherContext.queueSignature())
    }

    @Test fun reviewedChildrenCannotBeChangedThroughCallerOrAccessor() {
        val children = mutableListOf("a", "b")
        val original = reviewed(children = children)
        val originalSignature = original.queueSignature()
        children[0] = "different"
        (original.children as MutableList<String>)[0] = "different"
        assertEquals(listOf("a", "b"), original.children)
        assertEquals(originalSignature, original.queueSignature())
    }

    @Test fun validatedSecretOnlySerializesAtTheEncryptionBoundaryAndRoundTrips() {
        val original = reviewed(children = listOf("subpasta"))
        val secret = FtpsQueuedSecret.create(original, "fake-user", "fixture password")!!
        var decryptedFixture: JSONObject? = null
        val encoded = secret.encryptForStorage {
            decryptedFixture = JSONObject(it)
            "fixture-ciphertext"
        }
        assertEquals("fixture-ciphertext", encoded)
        val decoded = requireNotNull(FtpsQueuedSecret.decode(requireNotNull(decryptedFixture)))
        assertEquals(original.queueSignature(), decoded.source.queueSignature())
        assertEquals(original.children, decoded.source.children)
        assertEquals(entry, decoded.source.reviewed)
        assertEquals("fake-user", decoded.username)
        assertEquals("fixture password", decoded.password)
        assertFalse(secret.toString().contains("fixture password"))
        assertFalse(secret.toString().contains("fake-user"))
        assertFalse(original.toString().contains("ftp.example"))
        assertFalse(original.toString().contains("Arquivo"))
    }

    @Test fun rejectsUnknownVersionsAndMalformedOrOverlongFieldsWithoutCoercion() {
        val replacements = listOf(
            "type" to "implicit-ftps",
            "version" to "1",
            "port" to "21",
            "port" to 65_536,
            "root" to "/share/../new",
            "host" to "ftps://fake:credential@example.test",
            "children" to org.json.JSONArray().put(4),
            "children" to org.json.JSONArray(List(33) { "a" }),
            "name" to "a/b.bin",
            "size" to "42",
            "size" to FTPS_MAX_FILE + 1,
            "modified" to "tomorrow",
            "credentialScope" to "0-0-0-0-0",
            "username" to "alice\r\nPASS rejected",
            "password" to "é".repeat(129),
        )
        for ((key, invalid) in replacements) {
            assertNull("reject invalid parameter: $key", FtpsQueuedSecret.decode(fixturePayload().put(key, invalid)))
        }
        assertNull(FtpsQueuedSecret.decode(fixturePayload().put("extra", true)))
        assertNull(FtpsQueuedSecret.decode(fixturePayload().also { it.remove("modified") }))
    }

    @Test fun reviewRevalidatesCopiedEndpointAndRejectsIllFormedUtf8() {
        val endpoint = reviewed().endpoint
        assertNull(FtpsQueuedSource.review(endpoint.copy(directory = "/outside/.."), emptyList(), entry, scope))
        assertNull(FtpsQueuedSource.review(endpoint.copy(host = "https://example.test"), emptyList(), entry, scope))
        assertNull(FtpsQueuedSource.review(endpoint, listOf("safe\uD800"), entry, scope))
        assertNull(FtpsQueuedSource.review(endpoint, emptyList(), entry.copy(name = "safe\uD800"), scope))
        assertNull(FtpsQueuedSource.review(endpoint, emptyList(), entry, UUID(0, 0)))
        assertNull(FtpsQueuedSecret.create(reviewed(), "user", "pass\uD800"))
    }

    @Test fun unknownModifyFactRoundTripsWithoutInventingAValue() {
        val original = reviewed(file = entry.copy(modified = null))
        var payload: JSONObject? = null
        FtpsQueuedSecret.create(original, "fake-user", "fake-pass")!!.encryptForStorage {
            payload = JSONObject(it)
            "fixture-ciphertext"
        }
        val reread = requireNotNull(FtpsQueuedSecret.decode(requireNotNull(payload)))
        assertNull(reread.source.reviewed.modified)
    }

    private fun reviewed(
        host: String = "ftp.example.test",
        port: String = "21",
        root: String = "/share",
        children: List<String> = listOf("a"),
        file: FtpsFile = entry,
    ): FtpsQueuedSource =
        requireNotNull(FtpsQueuedSource.review(requireNotNull(FtpsEndpoint.parse(host, port, root)), children, file, scope))

    private fun fixturePayload(): JSONObject {
        var fixture: JSONObject? = null
        FtpsQueuedSecret.create(reviewed(), "fake-user", "fake-pass")!!.encryptForStorage {
            fixture = JSONObject(it)
            "fixture-ciphertext"
        }
        return requireNotNull(fixture)
    }
}
