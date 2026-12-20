package com.reivex.browser.credentials

import android.security.keystore.KeyPermanentlyInvalidatedException
import java.io.File
import java.security.InvalidKeyException
import java.security.KeyStore

/**
 * P-07 — cofre de credenciais: exclusão parcial e chave invalidada sem
 * deixar órfãos nem recriar chave silenciosamente na leitura.
 *
 * Hoje `AndroidCredentialVault.deleteProfileData` retorna cedo se o
 * diretório não existir, sem apagar as chaves do Keystore; e `key()` recria
 * chave ausente, mudando o HMAC e órfãoando envelopes antigos. Este helper
 * concentra a limpeza para o chamador passar os aliases do perfil (AES e
 * HMAC) explicitamente, sem depender de o diretório existir.
 */
internal object VaultOrphanCleanup {

    data class CleanupResult(
        val directoryRemoved: Boolean,
        val deletedAliases: List<String>,
        val failedAliases: List<String>,
    ) {
        val fullyRemoved: Boolean
            get() = directoryRemoved && failedAliases.isEmpty()
    }

    /**
     * Apaga diretório (se existir) E chaves (sempre, mesmo sem diretório).
     * Idempotente: chamar de novo após exclusão parcial completa o resto.
     */
    fun deleteProfileData(directory: File, aliases: Collection<String>): CleanupResult {
        val directoryRemoved = !directory.exists() ||
            (runCatching { directory.deleteRecursively() }.getOrDefault(false) &&
                !directory.exists())

        val deleted = mutableListOf<String>()
        val failed = mutableListOf<String>()
        val keyStore = runCatching {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        }.getOrNull()
        for (alias in aliases) {
            val ok = keyStore != null && runCatching {
                if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
                !keyStore.containsAlias(alias)
            }.getOrDefault(false)
            if (ok) deleted += alias else failed += alias
        }
        return CleanupResult(directoryRemoved, deleted, failed)
    }

    /** true se algum alias do perfil ainda existe (órfão detectável). */
    fun hasOrphanKeys(aliases: Collection<String>): Boolean {
        val keyStore = runCatching {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        }.getOrNull() ?: return false
        return aliases.any { runCatching { keyStore.containsAlias(it) }.getOrDefault(false) }
    }

    /**
     * Classifica a falha de uso da chave do cofre: invalidação permanente
     * (ex.: novo cadastro biométrico, `setInvalidatedByBiometricEnrollment`)
     * significa "cofre precisa ser recriado" — fluxo explícito de apagar e
     * recadastrar, nunca recriar a chave na leitura e órfãoar os envelopes.
     */
    fun isPermanentlyInvalidated(error: Throwable): Boolean {
        var current: Throwable? = error
        while (current != null) {
            if (current is KeyPermanentlyInvalidatedException) return true
            // Alguns provedores embrulham a invalidação em InvalidKeyException
            // com a causa original; a cadeia acima cobre esse caso.
            current = current.cause
        }
        return error is InvalidKeyException &&
            error.message?.contains("invalidated", ignoreCase = true) == true
    }
}
