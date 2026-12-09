package com.reivex.browser.portability

import com.reivex.browser.downloads.DOWNLOAD_GLOBAL_RATE
import com.reivex.browser.downloads.DOWNLOAD_HTTP_PART_MIB
import com.reivex.browser.downloads.DOWNLOAD_MINIMUM_SPLIT_MIB
import com.reivex.browser.downloads.DOWNLOAD_RETRY_LIMIT
import com.reivex.browser.downloads.DOWNLOAD_RETRY_MINIMUM_SECONDS
import com.reivex.browser.downloads.DOWNLOAD_RETRY_INTERVALS_SECONDS
import com.reivex.browser.downloads.MAX_QUEUE_SIMULTANEOUS
import com.reivex.browser.downloads.downloadConnectionChoices
import com.reivex.browser.downloads.downloadHttpPartChoices
import com.reivex.browser.downloads.downloadMinimumSplitChoices
import java.io.InputStream
import java.security.MessageDigest
import org.json.JSONObject

/** Intentionally not a dump of SharedPreferences: only explicit transfer-performance fields. */
internal object TransferPreferencesBackup {
    internal data class Setting(val key: String, val label: String, val fallback: String, val options: Set<String>)
    private fun numbers(vararg values: Int) = values.map(Int::toString).toSet()
    val settings = listOf(
        Setting("downloads.parallel", "Downloads simultâneos", "2",
            (1..MAX_QUEUE_SIMULTANEOUS).map(Int::toString).toSet()),
        Setting("downloads.connections", "Conexões HTTP por arquivo", "4", downloadConnectionChoices.map(Int::toString).toSet()),
        Setting(DOWNLOAD_HTTP_PART_MIB, "Tamanho das partes (MiB)", "1", downloadHttpPartChoices.toSet()),
        Setting(DOWNLOAD_MINIMUM_SPLIT_MIB, "Tamanho mínimo para dividir (MiB)", "4", downloadMinimumSplitChoices.toSet()),
        Setting("downloads.buffer_kb", "Buffer da conexão única (KiB)", "256", numbers(64, 128, 256, 512)),
        Setting(DOWNLOAD_GLOBAL_RATE, "Limite de velocidade (KiB/s; 0 = sem limite)", "0", numbers(0, 256, 512, 1024, 2048, 4096)),
        Setting(DOWNLOAD_RETRY_LIMIT, "Tentativas automáticas (0 = sem limite)", "0", numbers(0, 3, 5, 10)),
        Setting(DOWNLOAD_RETRY_MINIMUM_SECONDS, "Espera entre tentativas (segundos)", "0",
            DOWNLOAD_RETRY_INTERVALS_SECONDS.map(Int::toString).toSet()),
    )
    private val keys = settings.map(Setting::key).toSet()
    private const val FORMAT = "reivex-transfer-preset"
    private const val MAX_SIZE = 8192

    fun encode(current: Map<String, String>): ByteArray {
        val selected = settings.associate { it.key to (current[it.key]?.takeIf(it.options::contains) ?: it.fallback) }
        return JSONObject().put("format", FORMAT).put("version", 1)
            .put("parameters", JSONObject(selected)).put("sha256", signature(selected))
            .toString(2).toByteArray(Charsets.UTF_8)
    }

    fun decode(input: InputStream): Map<String, String> {
        val bytes = ByteArray(MAX_SIZE + 1)
        var count = 0
        while (count < bytes.size) {
            val next = input.read(bytes, count, bytes.size - count)
            if (next <= 0) break
            count += next
        }
        require(count in 1..MAX_SIZE) { "Arquivo vazio ou acima de 8 KiB." }
        val document = JSONObject(String(bytes, 0, count, Charsets.UTF_8))
        require(document.keys().asSequence().toSet() == setOf("format", "version", "parameters", "sha256"))
        require(document.get("format") == FORMAT && document.get("version") == 1) { "Formato de preset incompatível." }
        val parameters = document.getJSONObject("parameters")
        require(parameters.keys().asSequence().toSet() == keys)
        val values = settings.associate { field ->
            val value = parameters.get(field.key) as? String
            require(value != null && value in field.options) { "Valor incompatível: ${field.label}." }
            field.key to value
        }
        require(document.get("sha256") == signature(values)) { "A verificação de integridade falhou." }
        return values
    }

    private fun signature(values: Map<String, String>): String {
        val canonical = settings.joinToString("\n") { "${it.key}=${values.getValue(it.key)}" }
        return MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
