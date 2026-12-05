package com.reivex.browser.credentials

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CredentialVaultFileStoreTest {
    @Test fun cancellationClearsOnlyUnclaimedPasswordBuffers() {
        val user = charArrayOf('u')
        val password = charArrayOf('p')
        val cancelled = CredentialVaultPendingInput(user, password)
        cancelled.clear()
        assertEquals('\u0000', user[0])
        assertEquals('\u0000', password[0])
        assertEquals(null, cancelled.claim())
        val pending = CredentialVaultPendingInput(charArrayOf('a'), charArrayOf('b'))
        val claimed = requireNotNull(pending.claim())
        pending.clear()
        assertEquals('a', claimed.first[0])
        assertEquals('b', claimed.second[0])
        assertEquals(null, pending.claim())
    }

    @get:Rule val temporary = TemporaryFolder()

    @Test fun createsDirectoryWritesOpaqueFixtureAndReopensIt() {
        val profileDir = File(temporary.root, "normal-profile/credentials")
        assertFalse(profileDir.exists())
        val id = "a".repeat(64)
        // An opaque fixture proves disk serialization only; it is not an encrypted/Keystore test.
        val fixtureBytes = byteArrayOf(0x52, 0x56, 0x45, 0x31, 1, 2, 3, 4)
        assertTrue(CredentialVaultFileStore(profileDir).writeNew(id, fixtureBytes))
        assertTrue(profileDir.isDirectory)
        assertArrayEquals(fixtureBytes, CredentialVaultFileStore(profileDir).read(id))
        assertEquals(listOf(id), CredentialVaultFileStore(profileDir).recordIds())
    }

    @Test fun refusingOverwriteAndRemovingIsExplicit() {
        val store = CredentialVaultFileStore(File(temporary.root, "credentials"))
        val id = "b".repeat(64)
        assertTrue(store.writeNew(id, byteArrayOf(1, 2, 3)))
        assertFalse(store.writeNew(id, byteArrayOf(4, 5, 6)))
        assertArrayEquals(byteArrayOf(1, 2, 3), store.read(id))
        assertTrue(store.remove(id))
        assertNull(store.read(id))
    }

    @Test fun rejectsPathLikeRecordIds() {
        val store = CredentialVaultFileStore(File(temporary.root, "credentials"))
        assertThrows(IllegalArgumentException::class.java) { store.read("../outside") }
    }

    @Test fun policyBindsProfileAndNormalizedOriginAndRejectsHttp() {
        val profile = "123e4567-e89b-12d3-a456-426614174000"
        val origin = CredentialVaultPolicy.normalizeHttpsOrigin("HTTPS://Example.com:443/login?from=mail")!!
        assertEquals("https://example.com", origin)
        val secret = CredentialVaultPolicy.Secret(origin, "alice", "sëcret")
        assertEquals(secret, CredentialVaultPolicy.decodeSecret(CredentialVaultPolicy.encodeSecret(secret)))
        assertFalse(CredentialVaultPolicy.associatedData(profile, origin).contentEquals(
            CredentialVaultPolicy.associatedData(
                "123e4567-e89b-12d3-a456-426614174001", origin,
            ),
        ))
        assertFalse(CredentialVaultPolicy.associatedData(profile, origin).contentEquals(
            CredentialVaultPolicy.associatedData(profile, "https://other.example"),
        ))
        assertNull(CredentialVaultPolicy.normalizeHttpsOrigin("http://example.com"))
    }

    @Test fun envelopeSerializesIvAndOpaqueCiphertextWithoutTestingCrypto() {
        val ivFixture = ByteArray(12) { it.toByte() }
        val opaqueCiphertextFixture = ByteArray(16) { (it + 3).toByte() }
        val wire = CredentialVaultPolicy.encodeEnvelope(ivFixture, opaqueCiphertextFixture)
        val decoded = CredentialVaultPolicy.decodeEnvelope(wire)!!
        assertArrayEquals(ivFixture, decoded.iv)
        assertArrayEquals(opaqueCiphertextFixture, decoded.ciphertext)
        assertNull(CredentialVaultPolicy.decodeEnvelope(wire.copyOf(wire.size - 1)))
    }
}
