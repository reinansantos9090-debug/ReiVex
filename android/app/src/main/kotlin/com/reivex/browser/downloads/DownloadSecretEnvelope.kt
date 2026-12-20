package com.reivex.browser.downloads

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.GeneralSecurityException
import java.security.InvalidKeyException
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * C-04 / P-01 / SEC-05 — envelope versionado para os segredos de download
 * (fila, perfis por link, proxy e regras de site), substituindo o codec
 * mínimo de `DownloadStore.kt:1519-1538`.
 *
 * Formatos aceitos na leitura (compatibilidade com dados já gravados):
 *  - v1 (legado, somente leitura): Base64( IV[12] || ciphertext+tag ), sem
 *    versão e sem AAD — exatamente o que o codec atual grava.
 *  - v2 (novo, único formato gravado): "rvx2:" + Base64(
 *        versão[1]=2 || tamanhoDoIv[1] || IV || ciphertext+tag ),
 *    com AAD fixo de domínio + contexto opcional do registro.
 *
 * Regras de segurança/recuperação:
 *  - Descriptografar NUNCA cria chave. Se o alias sumiu (restauração em
 *    outro aparelho, limpeza do Keystore, corrupção), o resultado é o erro
 *    tipado [SecretUnavailableException.Reason.KEY_MISSING], e os
 *    ciphertexts existentes permanecem intactos para um fluxo explícito de
 *    recuperação (reautenticar/reinserir), em vez de uma chave nova tornar
 *    tudo irrecuperável em silêncio e misturar gerações indistinguíveis.
 *  - Cifrar também não cria chave por padrão: a criação só acontece em
 *    [ensureKeyForFirstUse] (quando o chamador confirma que ainda não há
 *    nenhum segredo gravado) ou em [resetKeyExplicitly] (recuperação
 *    confirmada pelo usuário, após limpar/quarentenar os ciphertexts).
 *  - Ciphertext curto/corrompido é rejeitado antes de fatiar, com erro
 *    tipado; chave invalidada e tag inválida idem. Nenhuma exceção crua de
 *    índice/Base64/Keystore vaza para quem chama.
 */
internal class SecretUnavailableException(
    val reason: Reason,
    cause: Throwable? = null,
) : Exception("Segredo indisponível: $reason", cause) {

    enum class Reason {
        /** Alias não existe no Keystore e há (ou pode haver) segredos antigos. */
        KEY_MISSING,

        /** Chave permanentemente invalidada pela plataforma. */
        KEY_INVALIDATED,

        /** Ciphertext truncado, Base64 inválido ou versão desconhecida. */
        MALFORMED_CIPHERTEXT,

        /** Tag GCM não confere: dado adulterado/corrompido ou de outra chave. */
        AUTHENTICATION_FAILED,

        /** Outra falha do provedor criptográfico. */
        CRYPTO_FAILURE,
    }
}

internal object DownloadSecretEnvelope {
    const val PREFIX_V2 = "rvx2:"
    const val VERSION_V2: Byte = 2
    const val IV_BYTES = 12
    const val TAG_BYTES = 16

    /** Menor envelope v1 válido: IV + tag (plaintext vazio). */
    const val MIN_LEGACY_BYTES = IV_BYTES + TAG_BYTES

    /** Menor envelope v2 válido: versão + tamanho do IV + IV + tag. */
    const val MIN_V2_BYTES = 2 + IV_BYTES + TAG_BYTES

    sealed interface Parsed {
        val iv: ByteArray
        val ciphertext: ByteArray

        class Legacy(
            override val iv: ByteArray,
            override val ciphertext: ByteArray,
        ) : Parsed

        class V2(
            override val iv: ByteArray,
            override val ciphertext: ByteArray,
        ) : Parsed
    }

    /** Monta os bytes do envelope v2 (sem o prefixo/Base64). Puro, testável. */
    fun encodeV2(iv: ByteArray, ciphertext: ByteArray): ByteArray {
        require(iv.size in 1..255) { "IV com tamanho inválido: ${iv.size}" }
        require(ciphertext.size >= TAG_BYTES) { "Ciphertext menor que a tag GCM" }
        return byteArrayOf(VERSION_V2, iv.size.toByte()) + iv + ciphertext
    }

    /**
     * Interpreta os bytes já decodificados de Base64. [isV2] vem do prefixo
     * textual, para que um envelope legado cujo primeiro byte do IV seja 2
     * nunca seja confundido com v2. Lança [SecretUnavailableException] com
     * [SecretUnavailableException.Reason.MALFORMED_CIPHERTEXT] se inválido.
     */
    fun parse(bytes: ByteArray, isV2: Boolean): Parsed {
        if (!isV2) {
            if (bytes.size < MIN_LEGACY_BYTES) throw malformed()
            return Parsed.Legacy(
                iv = bytes.copyOfRange(0, IV_BYTES),
                ciphertext = bytes.copyOfRange(IV_BYTES, bytes.size),
            )
        }
        if (bytes.size < MIN_V2_BYTES || bytes[0] != VERSION_V2) throw malformed()
        val ivLength = bytes[1].toInt() and 0xFF
        // IV fora do padrão ou envelope que não comporta IV+tag: rejeita
        // antes de qualquer fatiamento.
        if (ivLength != IV_BYTES || bytes.size < 2 + ivLength + TAG_BYTES) throw malformed()
        return Parsed.V2(
            iv = bytes.copyOfRange(2, 2 + ivLength),
            ciphertext = bytes.copyOfRange(2 + ivLength, bytes.size),
        )
    }

    fun malformed(cause: Throwable? = null) = SecretUnavailableException(
        SecretUnavailableException.Reason.MALFORMED_CIPHERTEXT,
        cause,
    )
}

/**
 * Codec com a chave do AndroidKeyStore. Mantém o MESMO alias do codec atual
 * ("reivex.downloads"), portanto segredos v1 já gravados continuam legíveis
 * com a chave existente; nada é regravado nem migrado à força.
 *
 * [context] é um identificador estável do registro (ex.: id do download,
 * id do perfil, "proxy") usado como AAD no formato v2, ligando o ciphertext
 * ao registro. Na leitura v1 o contexto é ignorado (o formato antigo não
 * tinha AAD); ao regravar, o segredo passa a v2 já ligado ao contexto.
 * Quem chama deve usar o mesmo contexto para gravar e ler o mesmo registro.
 */
internal class VersionedDownloadSecretCodec(
    private val alias: String = DEFAULT_ALIAS,
) {
    companion object {
        const val DEFAULT_ALIAS = "reivex.downloads"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val AAD_DOMAIN = "reivex.download-secret.v2"
    }

    /** true se a chave já existe. Nunca cria chave. */
    @Synchronized
    fun hasKey(): Boolean = existingKey() != null

    /**
     * Cria a chave somente no primeiro uso comprovado: o chamador deve
     * passar [hasStoredSecrets] = false apenas depois de verificar que não
     * existe nenhum ciphertext gravado (fila, perfis, proxy, regras). Se já
     * há segredos e a chave sumiu, falha fechado em vez de destruí-los.
     */
    @Synchronized
    fun ensureKeyForFirstUse(hasStoredSecrets: Boolean) {
        if (existingKey() != null) return
        if (hasStoredSecrets) {
            throw SecretUnavailableException(
                SecretUnavailableException.Reason.KEY_MISSING,
            )
        }
        generateKey()
    }

    /**
     * Recuperação explícita, para ser chamada SOMENTE após confirmação do
     * usuário e depois que os ciphertexts antigos foram limpos ou postos em
     * quarentena pelo chamador. Apaga a chave atual (se houver) e gera uma
     * nova; segredos antigos não limpos tornam-se ilegíveis por decisão
     * explícita, nunca por efeito colateral silencioso.
     */
    @Synchronized
    fun resetKeyExplicitly() {
        val keyStore = keyStore()
        if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
        generateKey()
    }

    /** Cifra em v2. Exige chave existente (ver [ensureKeyForFirstUse]). */
    @Synchronized
    fun encrypt(plaintext: String, context: String? = null): String {
        val key = existingKey() ?: throw SecretUnavailableException(
            SecretUnavailableException.Reason.KEY_MISSING,
        )
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            cipher.updateAAD(aad(context))
            val iv = cipher.iv
            val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
            DownloadSecretEnvelope.PREFIX_V2 + Base64.encodeToString(
                DownloadSecretEnvelope.encodeV2(iv, ciphertext),
                Base64.NO_WRAP,
            )
        } catch (e: KeyPermanentlyInvalidatedException) {
            throw SecretUnavailableException(
                SecretUnavailableException.Reason.KEY_INVALIDATED, e,
            )
        } catch (e: InvalidKeyException) {
            throw SecretUnavailableException(
                SecretUnavailableException.Reason.KEY_INVALIDATED, e,
            )
        } catch (e: GeneralSecurityException) {
            throw SecretUnavailableException(
                SecretUnavailableException.Reason.CRYPTO_FAILURE, e,
            )
        }
    }

    /**
     * Decifra v2 ou v1 legado. Nunca cria chave e nunca apaga/altera o
     * ciphertext: em qualquer falha lança [SecretUnavailableException] e o
     * registro permanece preservado para recuperação.
     */
    @Synchronized
    fun decrypt(encoded: String, context: String? = null): String {
        val isV2 = encoded.startsWith(DownloadSecretEnvelope.PREFIX_V2)
        val payload = if (isV2) {
            encoded.removePrefix(DownloadSecretEnvelope.PREFIX_V2)
        } else {
            encoded
        }
        val bytes = try {
            Base64.decode(payload, Base64.NO_WRAP)
        } catch (e: IllegalArgumentException) {
            throw DownloadSecretEnvelope.malformed(e)
        }
        val parsed = DownloadSecretEnvelope.parse(bytes, isV2)
        val key = existingKey() ?: throw SecretUnavailableException(
            SecretUnavailableException.Reason.KEY_MISSING,
        )
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                key,
                GCMParameterSpec(DownloadSecretEnvelope.TAG_BYTES * 8, parsed.iv),
            )
            if (parsed is DownloadSecretEnvelope.Parsed.V2) {
                cipher.updateAAD(aad(context))
            }
            String(cipher.doFinal(parsed.ciphertext), Charsets.UTF_8)
        } catch (e: KeyPermanentlyInvalidatedException) {
            throw SecretUnavailableException(
                SecretUnavailableException.Reason.KEY_INVALIDATED, e,
            )
        } catch (e: AEADBadTagException) {
            throw SecretUnavailableException(
                SecretUnavailableException.Reason.AUTHENTICATION_FAILED, e,
            )
        } catch (e: InvalidKeyException) {
            throw SecretUnavailableException(
                SecretUnavailableException.Reason.KEY_INVALIDATED, e,
            )
        } catch (e: GeneralSecurityException) {
            throw SecretUnavailableException(
                SecretUnavailableException.Reason.CRYPTO_FAILURE, e,
            )
        }
    }

    /** Resultado sem exceção, para a UI mapear para estado recuperável. */
    sealed interface DecryptResult {
        class Ok(val plaintext: String) : DecryptResult
        class Unavailable(
            val reason: SecretUnavailableException.Reason,
        ) : DecryptResult
    }

    fun decryptOrUnavailable(
        encoded: String,
        context: String? = null,
    ): DecryptResult = try {
        DecryptResult.Ok(decrypt(encoded, context))
    } catch (e: SecretUnavailableException) {
        DecryptResult.Unavailable(e.reason)
    }

    /** true se [encoded] já está no formato v2 (para migração oportunista). */
    fun isCurrentFormat(encoded: String): Boolean =
        encoded.startsWith(DownloadSecretEnvelope.PREFIX_V2)

    private fun aad(context: String?): ByteArray =
        if (context.isNullOrEmpty()) {
            AAD_DOMAIN.toByteArray(Charsets.UTF_8)
        } else {
            "$AAD_DOMAIN\u0000$context".toByteArray(Charsets.UTF_8)
        }

    private fun keyStore(): KeyStore =
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun existingKey(): SecretKey? =
        keyStore().getKey(alias, null) as? SecretKey

    private fun generateKey() {
        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            "AndroidKeyStore",
        )
        generator.init(
            KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                // Sem autenticação do usuário: downloads em segundo plano
                // precisam decifrar sem biometria (decisão atual mantida).
                .build(),
        )
        generator.generateKey()
    }
}
