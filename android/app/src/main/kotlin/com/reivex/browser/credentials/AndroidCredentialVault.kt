package com.reivex.browser.credentials

import android.content.Context
import android.app.KeyguardManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.reivex.browser.profiles.BrowserProfileRepository
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Android crypto adapter. The only scope accepted is an existing profile ID supplied by the active
 * normal browser; UI selection of arbitrary IDs is never part of this class.
 *
 * The platform prompt authorizes a short 30-second Keystore operation window. The UI still prompts
 * before every requested operation and clears its view state on pause/cancel.
 */
internal class AndroidCredentialVault(context: Context, private val profileId: String) {
    private val app = context.applicationContext
    private val directory = File(
        File(app.noBackupFilesDir, "reivex-credential-vault-v1"),
        profileId,
    )
    private val files = CredentialVaultFileStore(directory)

    private fun requireProfile() {
        require(Build.VERSION.SDK_INT >= 30 && CredentialVaultPolicy.isProfileId(profileId) &&
            BrowserProfileRepository(app).selectedProfileOrNull()?.id == profileId
        ) { "The active browser profile is unavailable." }
    }

    fun ensureReady() = synchronized(vaultLock) {
        requireProfile()
        val keyguard = app.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        require(keyguard?.isDeviceSecure == true) { "A secure Android screen lock is required." }
        check(directory.isDirectory || directory.mkdirs() || directory.isDirectory)
        key(AES_SUFFIX)
        key(HMAC_SUFFIX)
        Unit
    }

    fun contains(origin: String): Boolean = synchronized(vaultLock) {
        requireProfile()
        val normalized = requireOrigin(origin)
        return@synchronized files.contains(recordId(normalized))
    }

    fun save(origin: String, username: CharArray, password: CharArray): Boolean = synchronized(vaultLock) {
        requireProfile()
        val normalized = requireOrigin(origin)
        require(username.any { !it.isWhitespace() } && password.isNotEmpty())
        val id = recordId(normalized)
        if (files.contains(id)) {
            username.fill('\u0000')
            password.fill('\u0000')
            return@synchronized false
        }
        val clear = try {
            CredentialVaultPolicy.encodeSecret(normalized, username, password)
        } catch (error: Exception) {
            username.fill('\u0000')
            password.fill('\u0000')
            throw error
        }
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.ENCRYPT_MODE, key(AES_SUFFIX))
                updateAAD(CredentialVaultPolicy.associatedData(profileId, normalized))
            }
            val encrypted = cipher.doFinal(clear)
            try {
                val envelope = CredentialVaultPolicy.encodeEnvelope(cipher.iv, encrypted)
                try { return@synchronized files.writeNew(id, envelope) } finally { envelope.fill(0) }
            } finally {
                encrypted.fill(0)
            }
        } finally {
            clear.fill(0)
            username.fill('\u0000')
            password.fill('\u0000')
        }
    }

    fun reveal(origin: String): CredentialVaultPolicy.Secret? = synchronized(vaultLock) {
        requireProfile()
        val normalized = requireOrigin(origin)
        val envelopeBytes = files.read(recordId(normalized)) ?: return@synchronized null
        try {
            val envelope = CredentialVaultPolicy.decodeEnvelope(envelopeBytes) ?: return@synchronized null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, key(AES_SUFFIX), GCMParameterSpec(128, envelope.iv))
                updateAAD(CredentialVaultPolicy.associatedData(profileId, normalized))
            }
            val clear = cipher.doFinal(envelope.ciphertext)
            try {
                return@synchronized CredentialVaultPolicy.decodeSecret(clear)
                    ?.takeIf { it.origin == normalized }
            } finally {
                clear.fill(0)
                envelope.ciphertext.fill(0)
            }
        } finally {
            envelopeBytes.fill(0)
        }
    }

    /** Caller invokes this only after platform authentication and an explicit confirmation. */
    fun remove(origin: String): Boolean = synchronized(vaultLock) {
        requireProfile()
        val normalized = requireOrigin(origin)
        return@synchronized files.remove(recordId(normalized))
    }

    private fun recordId(origin: String): String {
        val mac = Mac.getInstance("HmacSHA256", "AndroidKeyStore")
        mac.init(key(HMAC_SUFFIX))
        val input = (profileId + "\u0000" + origin).toByteArray(Charsets.UTF_8)
        val digest = mac.doFinal(input)
        input.fill(0)
        return digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }.also { digest.fill(0) }
    }

    private fun requireOrigin(value: String): String =
        CredentialVaultPolicy.normalizeHttpsOrigin(value)
            ?: throw IllegalArgumentException("A valid HTTPS origin is required.")

    private fun key(suffix: String): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val alias = alias(suffix)
        (keyStore.getKey(alias, null) as? SecretKey)?.let { return it }
        val algorithm = if (suffix == AES_SUFFIX) KeyProperties.KEY_ALGORITHM_AES else "HmacSHA256"
        val generator = KeyGenerator.getInstance(algorithm, "AndroidKeyStore")
        val purposes = if (suffix == AES_SUFFIX) {
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        } else {
            KeyProperties.PURPOSE_SIGN
        }
        val spec = KeyGenParameterSpec.Builder(alias, purposes)
            .setUserAuthenticationRequired(true)
            .setUserAuthenticationParameters(
                AUTH_WINDOW_SECONDS,
                KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL,
            )
            .setInvalidatedByBiometricEnrollment(true)
            .apply {
                if (suffix == AES_SUFFIX) {
                    setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    setRandomizedEncryptionRequired(true)
                } else {
                    setDigests(KeyProperties.DIGEST_SHA256)
                }
            }
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    private fun alias(suffix: String): String {
        val profileHash = MessageDigest.getInstance("SHA-256")
            .digest(profileId.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        return "com.reivex.credentials.v1." + profileHash + "." + suffix
    }

    companion object {
        private const val AES_SUFFIX = "aes"
        private const val HMAC_SUFFIX = "index"
        private const val AUTH_WINDOW_SECONDS = 30
        private val vaultLock = Any()

        /** Called by the existing profile-deletion cleanup hook, on its IO dispatcher. */
        fun deleteProfileData(context: Context, profileId: String) = synchronized(vaultLock) {
            if (!CredentialVaultPolicy.isProfileId(profileId) || profileId == "default") return@synchronized
            val adapter = AndroidCredentialVault(context, profileId)
            if (!adapter.directory.exists()) return@synchronized
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            store.deleteEntry(adapter.alias(AES_SUFFIX))
            store.deleteEntry(adapter.alias(HMAC_SUFFIX))
            check(adapter.directory.deleteRecursively()) { "Credential profile cleanup deferred." }
        }
    }
}
