package com.reivex.browser.github

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal data class GithubAccount(val id: Long, val login: String)

private data class GithubCredential(
    val bearer: String,
    val expiry: Long,
    val refresh: String?,
    val refreshExpiry: Long,
    val owner: GithubAccount,
) {
    fun json() = JSONObject().put("bearer", bearer).put("expiry", expiry).put("refresh", refresh)
        .put("refreshExpiry", refreshExpiry).put("id", owner.id).put("login", owner.login)

    companion object {
        fun decode(value: JSONObject) = GithubCredential(
            value.getString("bearer"), value.getLong("expiry"),
            value.optString("refresh").takeIf { !value.isNull("refresh") && it.isNotBlank() },
            value.optLong("refreshExpiry"),
            GithubAccount(value.getLong("id"), value.getString("login")),
        )
        fun fromResponse(value: JSONObject, account: GithubAccount): GithubCredential {
            val now = System.currentTimeMillis()
            val expiry = value.optLong("expires_in")
            val refreshExpiry = value.optLong("refresh_token_expires_in")
            val bearer = value.getString("access_token").takeIf(String::isNotBlank)
                ?: throw GithubOAuthFailure("invalid_token", "O GitHub não retornou uma credencial válida.")
            return GithubCredential(
                bearer, if (expiry <= 0) Long.MAX_VALUE else now + expiry * 1000,
                value.optString("refresh_token").takeIf { !value.isNull("refresh_token") && it.isNotBlank() },
                if (refreshExpiry <= 0) Long.MAX_VALUE else now + refreshExpiry * 1000, account
            )
        }
    }
}

private class GithubCredentialVault(context: Context) {
    private val alias = "com.reivex.browser.github.credential.v1"
    private val file = AtomicFile(File(context.noBackupFilesDir, "reivex-github-account.v1"))
    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun key(create: Boolean): SecretKey {
        val store = keyStore()
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        check(create)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    fun load(): JSONObject? {
        val encoded = try { file.readFully() } catch (_: FileNotFoundException) { return null }
        check(encoded.size in 29..32768 && encoded[0] == 1.toByte())
        return JSONObject(Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, encoded, 1, 12))
            doFinal(encoded, 13, encoded.size - 13).decodeToString()
        })
    }

    fun save(value: JSONObject) {
        val encrypted = Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, key(true))
            check(iv.size == 12)
            byteArrayOf(1) + iv + doFinal(value.toString().encodeToByteArray())
        }
        val output = file.startWrite()
        try {
            output.write(encrypted)
            file.finishWrite(output)
        } catch (e: Exception) {
            file.failWrite(output)
            throw e
        }
    }

    fun clear() {
        // Destroy the encryption key as well as the ciphertext.
        keyStore().deleteEntry(alias)
        file.delete()
    }
}

internal class GithubSession(context: Context, private val clientId: String, private val api: GithubApi) {
    private val vault = GithubCredentialVault(context.applicationContext)

    suspend fun storedAccount(): GithubAccount? = guarded { stored()?.owner }

    suspend fun login(device: GithubDeviceCode): GithubAccount {
        val json = api.await(clientId, device)
        val account = with(api.json(GithubUrls.api("user"), json.getString("access_token"))) {
            GithubAccount(getLong("id"), getString("login"))
        }
        return guarded {
            vault.save(GithubCredential.fromResponse(json, account).json().put("clientId", clientId))
            account
        }
    }

    suspend fun token(): String = guarded {
        val current = stored() ?: throw GithubFailure(401, "Conecte a conta GitHub primeiro.")
        if (current.expiry > System.currentTimeMillis() + 30_000) return@guarded current.bearer
        val refresh = current.refresh
        if (refresh == null || current.refreshExpiry <= System.currentTimeMillis()) {
            vault.clear()
            throw GithubFailure(401, "A sessão expirou. Conecte a conta novamente.")
        }
        try {
            val rotated = GithubCredential.fromResponse(api.refresh(clientId, refresh), current.owner)
            vault.save(rotated.json().put("clientId", clientId))
            rotated.bearer
        } catch (e: GithubOAuthFailure) {
            if (e.code == "bad_refresh_token" || e.code == "expired_token") {
                vault.clear()
                throw GithubFailure(401, "A sessão expirou. Conecte a conta novamente.")
            }
            throw e
        }
    }

    suspend fun disconnect() = guarded { vault.clear() }

    private fun stored(): GithubCredential? {
        if (clientId.isBlank()) return null
        val json = vault.load() ?: return null
        if (json.optString("clientId") != clientId) {
            vault.clear()
            return null
        }
        return GithubCredential.decode(json)
    }

    private suspend fun <T> guarded(block: suspend () -> T): T =
        withContext(Dispatchers.IO) { credentialLock.withLock { block() } }

    companion object { private val credentialLock = Mutex() }
}
