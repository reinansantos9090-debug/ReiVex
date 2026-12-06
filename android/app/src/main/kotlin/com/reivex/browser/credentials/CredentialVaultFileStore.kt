package com.reivex.browser.credentials

import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/**
 * Opaque encrypted-record file storage. It has no Android or Keystore dependency so disk creation,
 * atomic writes, re-opening and deletion can be tested on the JVM without pretending to test crypto.
 */
internal class CredentialVaultFileStore(private val directory: File) {
    @Synchronized
    fun recordIds(): List<String> {
        ensureDirectory()
        return directory.listFiles().orEmpty()
            .filter { it.isFile && isRecordId(it.name.removeSuffix(".rvc")) && it.name.endsWith(".rvc") }
            .map { it.name.removeSuffix(".rvc") }
            .sorted()
    }

    @Synchronized
    fun contains(recordId: String): Boolean {
        require(isRecordId(recordId))
        ensureDirectory()
        return File(directory, recordId + ".rvc").isFile
    }

    /** Never overwrites an existing entry. The caller must first explicitly remove it. */
    @Synchronized
    fun writeNew(recordId: String, opaqueCiphertextEnvelope: ByteArray): Boolean {
        require(isRecordId(recordId))
        require(opaqueCiphertextEnvelope.isNotEmpty() &&
            opaqueCiphertextEnvelope.size <= CredentialVaultPolicy.MAX_ENVELOPE_BYTES + 32)
        ensureDirectory()
        val target = File(directory, recordId + ".rvc")
        if (target.exists()) return false
        val temporary = File(directory, "." + UUID.randomUUID() + ".tmp")
        try {
            FileOutputStream(temporary).use { output ->
                output.write(opaqueCiphertextEnvelope)
                output.fd.sync()
            }
            if (target.exists()) return false
            return temporary.renameTo(target)
        } finally {
            temporary.delete()
        }
    }

    @Synchronized
    fun read(recordId: String): ByteArray? {
        require(isRecordId(recordId))
        ensureDirectory()
        val file = File(directory, recordId + ".rvc")
        if (!file.isFile || file.length() !in 1..(CredentialVaultPolicy.MAX_ENVELOPE_BYTES + 32L)) return null
        return file.readBytes()
    }

    @Synchronized
    fun remove(recordId: String): Boolean {
        require(isRecordId(recordId))
        ensureDirectory()
        val file = File(directory, recordId + ".rvc")
        return !file.exists() || file.delete()
    }

    private fun ensureDirectory() {
        check(directory.isDirectory || directory.mkdirs() || directory.isDirectory) {
            "Could not create the private credential directory."
        }
        check(directory.canonicalFile.isDirectory) { "Credential directory is unavailable." }
    }

    private fun isRecordId(value: String): Boolean = value.matches(Regex("[0-9a-f]{64}"))
}
